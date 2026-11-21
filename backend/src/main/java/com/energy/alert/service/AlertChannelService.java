package com.energy.alert.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.alert.dto.AlertChannelRequest;
import com.energy.alert.dto.AlertChannelVO;
import com.energy.alert.entity.AlertChannel;
import com.energy.alert.mapper.AlertChannelMapper;
import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import com.energy.common.observability.BusinessMetrics;
import com.energy.common.security.OutboundUrlGuard;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 告警站外通知渠道（租户级，多类型：webhook / 企业微信 / 钉钉 / 飞书 / 邮件）。
 *
 * <p><b>分发</b>：按 alert_channel.type 经 {@link ChannelSender} 策略发送
 * （注册表见 {@link AlertChannelSenderRegistry}）；旧 webhook 行为零变化。</p>
 *
 * <p><b>安全</b>：回调地址由租户自配、服务端发起请求，存在 SSRF 面——保存和每次发送前都过
 * {@link OutboundUrlGuard}（仅公网 http/https，拒绝本机/内网/元数据地址），且禁用重定向；
 * 密钥不回显（VO 只给 secretSet）。email 类型无 HTTP 目标，不走过站守卫。</p>
 *
 * <p><b>可靠性边界</b>与全局 webhook 一致：尽力而为，失败不重试、不阻断告警主链路，
 * 结果计 energy.notify.webhook。每租户最多 {@value #MAX_PER_TENANT} 个渠道，防配置滥用放大出站流量。</p>
 */
@Slf4j
@Service
public class AlertChannelService {

    static final int MAX_PER_TENANT = 10;
    private static final Map<String, Integer> LEVEL_RANK = Map.of("info", 0, "important", 1, "urgent", 2);
    /** 渠道类型白名单（与 V78 CHECK 约束一致） */
    static final List<String> TYPES = List.of("webhook", "wechat_work", "dingtalk", "feishu", "email");
    private static final int MAX_CONFIG_CHARS = 512;
    /** VO 对机器人地址的回显文案：原样填回表单等同「保留地址」，不得当 URL 存库。 */
    private static final String MASKED_URL = "已配置（含凭据，不回显）";

    private final AlertChannelMapper mapper;
    private final OutboundUrlGuard urlGuard;
    private final ObjectMapper objectMapper;
    private final BusinessMetrics metrics;
    private final EmailChannelSender emailChannelSender;
    private final EmailSender emailSender;
    /** type → sender（门④blocker 修正：Spring 对 Map<String,T> 注入按 bean 名作 key，
     *  不会取注册表 Map bean——改为注入 List 后按 {@link ChannelSender#type()} 自建映射） */
    private final Map<String, ChannelSender> senders;

    public AlertChannelService(AlertChannelMapper mapper, OutboundUrlGuard urlGuard, ObjectMapper objectMapper,
                               BusinessMetrics metrics, EmailChannelSender emailChannelSender,
                               EmailSender emailSender, List<ChannelSender> senderList) {
        this.mapper = mapper;
        this.urlGuard = urlGuard;
        this.objectMapper = objectMapper;
        this.metrics = metrics;
        this.emailChannelSender = emailChannelSender;
        this.emailSender = emailSender;
        this.senders = senderList.stream()
                .collect(Collectors.toUnmodifiableMap(ChannelSender::type, Function.identity(), (a, b) -> a));
    }

    // ==================== 管理 ====================

    public List<AlertChannelVO> list() {
        return mapper.selectList(new LambdaQueryWrapper<AlertChannel>()
                        .eq(AlertChannel::getTenantId, currentTenantId())
                        .orderByAsc(AlertChannel::getId))
                .stream().map(AlertChannelVO::of).toList();
    }

    public AlertChannelVO create(AlertChannelRequest req) {
        Long tenantId = currentTenantId();
        Long count = mapper.selectCount(new LambdaQueryWrapper<AlertChannel>()
                .eq(AlertChannel::getTenantId, tenantId));
        if (count != null && count >= MAX_PER_TENANT) {
            throw new BusinessException(400, "每个租户最多配置 " + MAX_PER_TENANT + " 个通知渠道");
        }
        AlertChannel c = new AlertChannel();
        c.setTenantId(tenantId);
        apply(c, req);
        try {
            mapper.insert(c);
        } catch (org.springframework.dao.DuplicateKeyException e) {
            // V72 唯一索引（同租户渠道名唯一）：与一次图/报表模板同站重名 409 同口径（R132 走查）
            throw new BusinessException(409, "同名通知渠道已存在: " + req.getName());
        }
        return AlertChannelVO.of(c);
    }

    @Transactional
    public AlertChannelVO update(Long id, AlertChannelRequest req) {
        // 在同一行锁内决定底层目标与凭据是否保留，避免并发编辑基于旧目标计算。
        AlertChannel c = mapper.selectOne(new LambdaQueryWrapper<AlertChannel>()
                .eq(AlertChannel::getId, id)
                .eq(AlertChannel::getTenantId, currentTenantId())
                .last("FOR UPDATE"));
        if (c == null) {
            throw new BusinessException(404, "通知渠道不存在");
        }
        // 同类型编辑的空地址或脱敏占位文案表示保留原地址。
        // 切换类型时按新类型验证请求地址。
        String reqType = normalizeType(req.getType());
        String reqUrl = req.getUrl() == null ? "" : req.getUrl().trim();
        boolean sameType = c.getType() != null && c.getType().equals(reqType);
        boolean keepUrl = sameType && ("email".equals(c.getType()) || reqUrl.isEmpty()
                || MASKED_URL.equals(reqUrl));
        String prevUrl = c.getUrl();
        String prevConfig = c.getConfig();
        if (keepUrl && !"email".equals(c.getType())) {
            // 把库中真实地址代回请求再走 apply 常规校验（空串/占位文案过不了 assertAllowed）
            req.setUrl(prevUrl);
        }
        apply(c, req);
        // 目标发生变化（类型变化，或同类型但显式换了新的 URL/收件人）且请求未显式提供
        // 新 secret 时清除旧凭据：机器人地址本身含密钥，换目标仍沿用旧 secret 会把 A
        // 目标的凭据送到 B 目标（旧秘密泄漏）。blank = keep 语义仅对「没换目标」成立。
        // email 收件人变更判定用「请求是否显式带 config」而非更新后的值相等：config
        // 空白时保留原值，保留不算变更（不触发清密钥）。
        boolean targetChanged = !sameType || (!keepUrl && !"email".equals(c.getType())
                && prevUrl != null && !prevUrl.equals(c.getUrl()))
                || ("email".equals(c.getType()) && sameType
                    && req.getConfig() != null && !req.getConfig().isBlank()
                    && !java.util.Objects.equals(c.getConfig(), prevConfig));
        if (targetChanged && (req.getSecret() == null || req.getSecret().isBlank())) {
            c.setSecret(null);
        }
        // 凭据随目标在同一条 UPDATE 中保存。投运指纹通过 update_time 追踪编辑。
        c.setUpdateTime(java.time.LocalDateTime.now());
        try {
            mapper.updateById(c);
        } catch (org.springframework.dao.DuplicateKeyException e) {
            throw new BusinessException(409, "同名通知渠道已存在: " + req.getName());
        }
        return AlertChannelVO.of(c);
    }

    public void delete(Long id) {
        mapper.deleteById(mustOwn(id).getId());
    }

    /** 同步发送一条测试通知，返回对端结果，让管理员当场知道渠道通不通。 */
    public Map<String, Object> test(Long id) {
        AlertChannel c = mustOwn(id);
        String text = "【测试】能源管理平台通知渠道连通性测试 — 渠道「" + c.getName() + "」";
        Map<String, Object> fields = Map.of("type", "alert.test", "level", "info", "metric", "test",
                "message", "这是一条来自能源管理平台的测试通知");
        Map<String, Object> result;
        try {
            result = senderFor(c).send(c, guardedUri(c), text, fields);
        } catch (BusinessException e) {
            result = new LinkedHashMap<>();
            result.put("ok", false);
            result.put("status", null);
            result.put("message", e.getMessage());
        }
        if ("email".equals(c.getType()) && !emailSender.isOperational()) {
            result.put("message", result.get("message") + "（注意：SMTP 发送器未接线，当前仅落日志）");
        }
        return result;
    }


    // ==================== 分发 ====================

    /** 发送与告警触发解耦，有界队列限制对端不可用时的积压。 */
    private final ThreadPoolExecutor dispatchExecutor = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(256), r -> {
                Thread t = new Thread(r, "alert-channel-dispatch");
                t.setDaemon(true);
                return t;
            });

    /**
     * 告警触发后向该租户已启用且级别达标的渠道推送（各类型尽力而为）。任何异常只记录，不外抛；
     * 逐渠道发送在专用单线程池执行，不占用告警触发线程（与旧全局 webhook 的异步口径一致）。
     */
    public void dispatch(Long tenantId, Long siteId, Long recordId, Long ruleId,
                         String level, String metric, Object value, String message) {
        if (tenantId == null) {
            return;
        }
        // level 可空（门④R3 测试发现）：Map.of 的 getOrDefault 遇 null 键 NPE
        int rank = level == null ? 0 : LEVEL_RANK.getOrDefault(level, 0);
        List<AlertChannel> channels = mapper.selectList(new LambdaQueryWrapper<AlertChannel>()
                .eq(AlertChannel::getTenantId, tenantId)
                .eq(AlertChannel::getEnabled, 1));
        for (AlertChannel c : channels) {
            int minRank = c.getMinLevel() == null ? 0 : LEVEL_RANK.getOrDefault(c.getMinLevel(), 0);
            if (rank < minRank) {
                continue;
            }
            // 门④R2 major：siteId/recordId/ruleId/value 均可空（历史告警、模板规则等），
            // Map.of 遇 null 抛 NPE 会炸断后续渠道——用 HashMap 显式容忍 null 值。
            Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("type", "alert.fired");
            fields.put("siteId", siteId);
            fields.put("recordId", recordId);
            fields.put("ruleId", ruleId);
            fields.put("level", level == null ? "info" : level);
            fields.put("metric", metric == null ? "alert" : metric);
            fields.put("value", value);
            fields.put("message", message == null ? metric : message);
            String text = "【" + levelDisplayName(level) + "】" + (message == null ? metric : message)
                    + (value != null ? "（当前值 " + value + "）" : "");
            try {
                dispatchExecutor.execute(() -> deliver(c, text, fields));
            } catch (RejectedExecutionException e) {
                metrics.notifyWebhook("dropped");
                log.warn("event=alert.channel.dispatch.dropped channelId={} type={}", c.getId(), c.getType());
            }
        }
    }

    // ==================== 内部 ====================

    private void deliver(AlertChannel channel, String text, Map<String, Object> fields) {
        try {
            Map<String, Object> result = senderFor(channel).send(channel, guardedUri(channel), text, fields);
            boolean ok = Boolean.TRUE.equals(result.get("ok"));
            metrics.notifyWebhook(ok ? "success" : "failed");
            if (!ok) {
                log.warn("告警渠道推送失败: channelId={} type={} status={}",
                        channel.getId(), channel.getType(), result.get("status"));
            }
        } catch (Exception e) {
            metrics.notifyWebhook("failed");
            log.warn("告警渠道推送异常: channelId={} type={} cause={}",
                    channel.getId(), channel.getType(), e.getClass().getSimpleName());
        }
    }

    @jakarta.annotation.PreDestroy
    void shutdownExecutor() {
        dispatchExecutor.shutdownNow();
    }

    private ChannelSender senderFor(AlertChannel c) {
        String type = c.getType() == null ? "webhook" : c.getType();
        ChannelSender s = senders.get(type);
        if (s == null) {
            throw new BusinessException(400, "未知渠道类型: " + type);
        }
        return s;
    }

    /** email 无 HTTP 目标返回 null；其余类型发送前再校验一次（缓解保存后 DNS 改指内网的重绑定） */
    private URI guardedUri(AlertChannel c) {
        if ("email".equals(c.getType())) {
            return null;
        }
        return urlGuard.assertAllowed(c.getUrl());
    }

    private static String levelDisplayName(String level) {
        return switch (level == null ? "" : level) {
            case "urgent" -> "紧急告警";
            case "important" -> "重要告警";
            default -> "告警";
        };
    }

    private static String normalizeType(String type) {
        return type == null || type.isBlank() ? "webhook" : type.trim();
    }

    private void apply(AlertChannel c, AlertChannelRequest r) {
        String name = r.getName() == null ? "" : r.getName().trim();
        if (name.isEmpty() || name.length() > 64) {
            throw new BusinessException(400, "渠道名称须为 1-64 字");
        }
        String type = normalizeType(r.getType());
        if (!TYPES.contains(type)) {
            throw new BusinessException(400, "渠道类型仅支持 " + String.join(" / ", TYPES));
        }
        String url = r.getUrl() == null ? "" : r.getUrl().trim();
        if ("email".equals(type)) {
            // email 无 HTTP 目标：列非空约束用占位符，真实收件人在 config
            url = "-";
        } else {
            if (url.length() > 512) {
                throw new BusinessException(400, "地址过长（最多 512 字符）");
            }
            urlGuard.assertAllowed(url);
        }
        String config = r.getConfig() == null || r.getConfig().isBlank() ? "{}" : r.getConfig().trim();
        if (config.length() > MAX_CONFIG_CHARS) {
            throw new BusinessException(400, "扩展配置过长（最多 " + MAX_CONFIG_CHARS + " 字符）");
        }
        try {
            var cfg = objectMapper.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(config);
            if (cfg == null || !cfg.isObject()) {
                throw new BusinessException(400, "扩展配置须为 JSON 对象");
            }
        } catch (JsonProcessingException e) {
            throw new BusinessException(400, "扩展配置须为 JSON 对象");
        }
        // VO 只回显白名单键（email 的 recipients），其余键不外传——回显投影不是完整
        // config，不能作为覆盖来源。email 编辑时请求 config 为空/空白视为「保留现有
        // config」（收件人留空=不改动；未知键不丢）；显式提供则按显式值覆盖。
        // 非 email 类型不存在回显（echoConfig 返回 null），前端始终显式提交 config 或省略。
        if ("email".equals(type) && c.getId() != null
                && (r.getConfig() == null || r.getConfig().isBlank())) {
            config = c.getConfig() == null || c.getConfig().isBlank() ? "{}" : c.getConfig();
        }
        c.setConfig(config);
        if ("email".equals(type)) {
            try {
                emailChannelSender.recipients(c);
            } catch (IllegalArgumentException e) {
                throw new BusinessException(400, e.getMessage());
            }
        }
        String level = r.getMinLevel() == null || r.getMinLevel().isBlank() ? "important" : r.getMinLevel();
        if (!LEVEL_RANK.containsKey(level)) {
            throw new BusinessException(400, "最低级别仅支持 info / important / urgent");
        }
        Integer enabled = r.getEnabled() == null ? 1 : r.getEnabled();
        if (enabled != 0 && enabled != 1) {
            throw new BusinessException(400, "启用状态仅支持 0 / 1");
        }
        if (r.getSecret() != null && r.getSecret().length() > 128) {
            throw new BusinessException(400, "密钥过长（最多 128 字符）");
        }
        c.setName(name);
        c.setType(type);
        c.setUrl(url);
        c.setMinLevel(level);
        c.setEnabled(enabled);
        if (r.getSecret() != null && !r.getSecret().isBlank()) {
            c.setSecret(r.getSecret());
        }
    }

    private AlertChannel mustOwn(Long id) {
        AlertChannel c = mapper.selectById(id);
        if (c == null || !currentTenantId().equals(c.getTenantId())) {
            throw new BusinessException(404, "通知渠道不存在");
        }
        return c;
    }

    private static Long currentTenantId() {
        Long t = TenantContext.getTenantId();
        return t == null ? 1L : t;
    }
}
