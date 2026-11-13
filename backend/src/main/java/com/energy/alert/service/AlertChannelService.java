package com.energy.alert.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.alert.dto.AlertChannelRequest;
import com.energy.alert.dto.AlertChannelVO;
import com.energy.alert.entity.AlertChannel;
import com.energy.alert.lf.WebhookNotifier;
import com.energy.alert.mapper.AlertChannelMapper;
import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import com.energy.common.observability.BusinessMetrics;
import com.energy.common.security.OutboundUrlGuard;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 告警站外通知渠道（租户级 webhook）。
 *
 * <p><b>安全</b>：回调地址由租户自配、服务端发起请求，存在 SSRF 面——保存和每次发送前都过
 * {@link OutboundUrlGuard}（仅公网 http/https，拒绝本机/内网/元数据地址），且禁用重定向；
 * 密钥不回显（VO 只给 secretSet）。</p>
 *
 * <p><b>可靠性边界</b>与全局 webhook 一致：尽力而为，失败不重试、不阻断告警主链路，
 * 结果计 energy.notify.webhook。每租户最多 {@value #MAX_PER_TENANT} 个渠道，防配置滥用放大出站流量。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AlertChannelService {

    static final int MAX_PER_TENANT = 10;
    private static final Map<String, Integer> LEVEL_RANK = Map.of("info", 0, "important", 1, "urgent", 2);

    private final AlertChannelMapper mapper;
    private final OutboundUrlGuard urlGuard;
    private final ObjectMapper objectMapper;
    private final BusinessMetrics metrics;

    /** 禁用重定向：重定向可把已校验的公网地址引到内网，绕过守卫 */
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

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

    public AlertChannelVO update(Long id, AlertChannelRequest req) {
        AlertChannel c = mustOwn(id);
        apply(c, req);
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
        Map<String, Object> result = new LinkedHashMap<>();
        try {
            URI uri = urlGuard.assertAllowed(c.getUrl());
            Map<String, Object> payload = WebhookNotifier.buildPayload("alert.test", c.getTenantId(), null,
                    null, null, "info", "test", null, "这是一条来自能源管理平台的测试通知");
            HttpResponse<String> resp = http.send(request(uri, c.getSecret(), payload),
                    HttpResponse.BodyHandlers.ofString());
            boolean ok = resp.statusCode() >= 200 && resp.statusCode() < 300;
            result.put("ok", ok);
            result.put("status", resp.statusCode());
            result.put("message", ok ? "ok" : "对端返回 HTTP " + resp.statusCode());
        } catch (BusinessException e) {
            result.put("ok", false);
            result.put("status", null);
            result.put("message", e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            result.put("ok", false);
            result.put("status", null);
            result.put("message", "发送被中断");
        } catch (Exception e) {
            result.put("ok", false);
            result.put("status", null);
            result.put("message", "发送失败：" + e.getClass().getSimpleName());
        }
        return result;
    }

    // ==================== 分发 ====================

    /**
     * 告警触发后向该租户已启用且级别达标的渠道异步推送。任何异常只记录，不外抛。
     */
    public void dispatch(Long tenantId, Long siteId, Long recordId, Long ruleId,
                         String level, String metric, Object value, String message) {
        if (tenantId == null) {
            return;
        }
        int rank = LEVEL_RANK.getOrDefault(level, 0);
        List<AlertChannel> channels = mapper.selectList(new LambdaQueryWrapper<AlertChannel>()
                .eq(AlertChannel::getTenantId, tenantId)
                .eq(AlertChannel::getEnabled, 1));
        for (AlertChannel c : channels) {
            if (rank < LEVEL_RANK.getOrDefault(c.getMinLevel(), 0)) {
                continue;
            }
            try {
                // 发送前再校验一次：缓解保存后 DNS 被改指内网（重绑定）
                URI uri = urlGuard.assertAllowed(c.getUrl());
                Map<String, Object> payload = WebhookNotifier.buildPayload("alert.fired", tenantId, siteId,
                        recordId, ruleId, level, metric, value, message);
                http.sendAsync(request(uri, c.getSecret(), payload), HttpResponse.BodyHandlers.ofString())
                        .whenComplete((resp, err) -> {
                            boolean ok = err == null && resp.statusCode() >= 200 && resp.statusCode() < 300;
                            metrics.notifyWebhook(ok ? "success" : "failed");
                            if (!ok) {
                                log.warn("告警渠道推送失败: channelId={} {}", c.getId(),
                                        err != null ? err.getClass().getSimpleName() : "HTTP " + resp.statusCode());
                            }
                        });
            } catch (Exception e) {
                metrics.notifyWebhook("failed");
                log.warn("告警渠道推送异常: channelId={} {}", c.getId(), e.getMessage());
            }
        }
    }

    // ==================== 内部 ====================

    private HttpRequest request(URI uri, String secret, Map<String, Object> payload) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(5))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(payload)));
        if (secret != null && !secret.isBlank()) {
            b.header("X-Webhook-Secret", secret);
        }
        return b.build();
    }

    private void apply(AlertChannel c, AlertChannelRequest r) {
        String name = r.getName() == null ? "" : r.getName().trim();
        if (name.isEmpty() || name.length() > 64) {
            throw new BusinessException(400, "渠道名称须为 1-64 字");
        }
        String url = r.getUrl() == null ? "" : r.getUrl().trim();
        if (url.length() > 512) {
            throw new BusinessException(400, "地址过长（最多 512 字符）");
        }
        urlGuard.assertAllowed(url);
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
