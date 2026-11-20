package com.energy.alert.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import org.springframework.transaction.annotation.Transactional;
import com.energy.alert.dto.AlertRuleRequest;
import com.energy.alert.entity.AlertRule;
import com.energy.alert.mapper.AlertRuleMapper;
import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import com.energy.common.support.ClusterSignals;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 告警规则服务。
 */
@Service
@RequiredArgsConstructor
public class AlertRuleService {

    private final AlertRuleMapper alertRuleMapper;
    /** 停用/删除规则时级联恢复其存量 active 告警（否则永久挂 active，见 update/delete） */
    private final AlertDedupService alertDedupService;
    /** 设备归属校验用：alert 不能依赖 device 包（device→alert 已存在，反向会成环），按表带租户条件直查 */
    private final JdbcTemplate jdbcTemplate;
    private final ClusterSignals clusterSignals;

    /**
     * 创建规则。
     *
     * @param req 请求
     * @return 新规则
     */
    public AlertRule create(AlertRuleRequest req) {
        validate(req);
        // 告警阈值是设备安全面：站点必须可见，防跨站写规则
        TenantContext.assertSiteVisible(req.getSiteId());
        assertDeviceInScope(req.getDeviceId(), req.getSiteId());
        AlertRule r = new AlertRule();
        apply(r, req);
        r.setTenantId(currentTenantId());
        r.setIsTemplate(0);
        // 查重：同租户同站点同指标同阈值同启用态的规则禁止重复创建（第三轮走查 C3）
        assertNoDuplicate(r.getTenantId(), r.getSiteId(), r.getDeviceId(), r.getMetric(), r.getOp(), r.getThreshold());
        // 新规则默认排到当前租户末尾（画板顺序稳定追加；基线只看本租户，不含平台模板行）
        LambdaQueryWrapper<AlertRule> maxQ = new LambdaQueryWrapper<>();
        maxQ.eq(AlertRule::getTenantId, r.getTenantId())
                .eq(AlertRule::getIsTemplate, 0)
                .orderByDesc(AlertRule::getSort).last("limit 1");
        AlertRule tail = alertRuleMapper.selectOne(maxQ);
        r.setSort(tail == null || tail.getSort() == null ? 0 : tail.getSort() + 1);
        alertRuleMapper.insert(r);
        invalidateRules();
        return r;
    }

    /**
     * 更新规则（多租户收口：站点守卫 + 租户归属校验，防改他租户规则）。
     *
     * @param id  规则ID
     * @param req 请求
     * @return 更新后规则
     */
    @Transactional(rollbackFor = Exception.class)
    public AlertRule update(Long id, AlertRuleRequest req) {
        AlertRule r = alertRuleMapper.selectById(id);
        if (r == null) {
            throw new BusinessException(404, "规则不存在");
        }
        assertOwnedByCurrentTenant(r);
        assertNotTemplate(r);
        // 旧值防行枚举；新值防"改挂他站点"绕过（与 VppSigningService 同族修复）
        TenantContext.assertSiteVisible(r.getSiteId());
        if (req.getSiteId() != null) {
            TenantContext.assertSiteVisible(req.getSiteId());
        }
        assertDeviceInScope(req.getDeviceId(), req.getSiteId());
        boolean wasEnabled = r.getEnabled() != null && r.getEnabled() == 1;
        apply(r, req);
        alertRuleMapper.updateById(r);
        // updateById 默认跳过 null 字段：站点/设备/文案的「清空」（改为全部站点/全部设备/默认文案）
        // 必须显式 SET，否则静默不生效；非空列仍走上面的跳过 null 语义，残缺请求体不会抹掉它们
        alertRuleMapper.update(null, new LambdaUpdateWrapper<AlertRule>()
                .eq(AlertRule::getId, id)
                .set(AlertRule::getSiteId, r.getSiteId())
                .set(AlertRule::getDeviceId, r.getDeviceId())
                .set(AlertRule::getMessageTpl, r.getMessageTpl()));
        // 停用规则级联恢复其存量 active 告警：rulesFor 只查 enabled=1，停用后
        // recoverOnMiss 不再触达该规则，设备正常上报时这些告警会永久挂 active
        boolean nowEnabled = r.getEnabled() != null && r.getEnabled() == 1;
        if (wasEnabled && !nowEnabled) {
            alertDedupService.recoverForRules(List.of(id), null);
        }
        invalidateRules();
        return r;
    }

    /**
     * 删除规则（多租户收口：租户归属校验，防删他租户规则）。
     *
     * @param id 规则ID
     */
    public void delete(Long id) {
        AlertRule r = alertRuleMapper.selectById(id);
        if (r == null) {
            throw new BusinessException(404, "规则不存在");
        }
        assertOwnedByCurrentTenant(r);
        assertNotTemplate(r);
        TenantContext.assertSiteVisible(r.getSiteId());
        alertRuleMapper.deleteById(id);
        invalidateRules();
        // 删除规则级联恢复其存量 active 告警（规则已不存在，值回落路径永远不会触达它们）
        alertDedupService.recoverForRules(List.of(id), null);
    }

    /**
     * 列表查询（多租户收口：本租户过滤 + 站点过滤；站点级规则还需站点可见）。
     *
     * @param siteId 站点ID
     * @return 规则列表
     */
    public List<AlertRule> list(Long siteId) {
        LambdaQueryWrapper<AlertRule> q = new LambdaQueryWrapper<>();
        q.eq(AlertRule::getTenantId, currentTenantId()).eq(AlertRule::getIsTemplate, 0);
        if (siteId != null) {
            TenantContext.assertSiteVisible(siteId);
            q.eq(AlertRule::getSiteId, siteId);
        } else {
            Set<Long> visible = TenantContext.getVisibleSiteIds();
            if (visible != null) {
                // 站点级规则须可见；"全部站点"兜底规则（siteId null）保留（租户级配置）。
                // 可见集为空 = 未绑定任何站点：只剩兜底规则（fail-closed，与设备/账单列表同口径）
                if (visible.isEmpty()) {
                    q.isNull(AlertRule::getSiteId);
                } else {
                    q.and(w -> w.isNull(AlertRule::getSiteId)
                            .or().in(AlertRule::getSiteId, visible));
                }
            }
        }
        // 与阈值节点同一匹配顺序（站点优先 → 全部站点兜底 → sort → id 倒序）：列表 = 画板 = 实际命中顺序
        List<AlertRule> rules = new ArrayList<>(alertRuleMapper.selectList(q));
        rules.sort(AlertRule.MATCH_ORDER);
        return rules;
    }

    /**
     * 重排序（画板拖拽排序持久化）：ids 顺序即目标顺序，逐条写 sort=index。
     * 仅允许操作本租户的规则：update 条件带 tenant_id，跨租户 id 静默跳过（行数 0）。
     *
     * @param ids 有序规则 ID 列表
     */
    @Transactional(rollbackFor = Exception.class)
    public void reorder(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            throw new BusinessException("ids 不能为空");
        }
        Long tenantId = currentTenantId();
        for (int i = 0; i < ids.size(); i++) {
            LambdaQueryWrapper<AlertRule> qw = new LambdaQueryWrapper<>();
            qw.eq(AlertRule::getId, ids.get(i)).eq(AlertRule::getTenantId, tenantId)
                    .eq(AlertRule::getIsTemplate, 0);
            AlertRule patch = new AlertRule();
            patch.setSort(i);
            alertRuleMapper.update(patch, qw);
        }
        invalidateRules();
    }

    private void invalidateRules() {
        clusterSignals.evictAfterCommit(ClusterSignals.Cache.ALERT_RULE, "*");
    }

    /** 租户归属校验：规则属于他租户时按不存在处理（不泄露存在性） */
    private void assertOwnedByCurrentTenant(AlertRule r) {
        Long tid = r.getTenantId();
        if (tid != null && !tid.equals(currentTenantId())) {
            throw new BusinessException(404, "规则不存在");
        }
    }

    /**
     * 重复规则校验：同租户 + 同站点（含全部站点兜底）+ 同设备 + 同指标/操作符/阈值 +
     * 启用态的规则已存在时拒绝新建/引用，防止重复规则污染规则流图与命中顺序。
     *
     * @param tenantId  租户 ID
     * @param siteId    站点 ID（null=全部站点兜底）
     * @param deviceId  设备 ID（null=全部设备）
     * @param metric    指标
     * @param op        操作符
     * @param threshold 阈值
     */
    private void assertNoDuplicate(Long tenantId, Long siteId, Long deviceId,
                                   String metric, String op, BigDecimal threshold) {
        LambdaQueryWrapper<AlertRule> dup = new LambdaQueryWrapper<>();
        dup.eq(AlertRule::getTenantId, tenantId)
                .eq(AlertRule::getIsTemplate, 0)
                .eq(AlertRule::getMetric, metric)
                .eq(AlertRule::getOp, op)
                .eq(AlertRule::getThreshold, threshold)
                .eq(AlertRule::getEnabled, 1);
        if (siteId == null) {
            dup.isNull(AlertRule::getSiteId);
        } else {
            dup.eq(AlertRule::getSiteId, siteId);
        }
        if (deviceId == null) {
            dup.isNull(AlertRule::getDeviceId);
        } else {
            dup.eq(AlertRule::getDeviceId, deviceId);
        }
        AlertRule exist = alertRuleMapper.selectOne(dup.last("limit 1"));
        if (exist != null) {
            throw new BusinessException(400, "已存在相同条件的启用中告警规则（id=" + exist.getId()
                    + "，指标 " + metric + " " + op + " " + threshold + "），请勿重复创建/引用");
        }
    }

    /** 平台模板行禁止被租户规则操作（更新/删除/排序）命中：按不存在处理 */
    private void assertNotTemplate(AlertRule r) {
        if (r.getIsTemplate() != null && r.getIsTemplate() == 1) {
            throw new BusinessException(404, "规则不存在");
        }
    }

    // ==================== 平台告警规则模板（平台维护，客户参考+一键引用） ====================

    /** 平台告警规则模板列表（is_template=1 平台行；登录即可读） */
    public List<AlertRule> listTemplates() {
        return alertRuleMapper.selectList(new LambdaQueryWrapper<AlertRule>()
                .eq(AlertRule::getIsTemplate, 1)
                .orderByDesc(AlertRule::getId));
    }

    /** 新建平台告警规则模板（仅超管调用；site/device 绑定置空——模板是通用配置） */
    public AlertRule createTemplate(AlertRuleRequest req) {
        validate(req);
        AlertRule t = new AlertRule();
        apply(t, req);
        t.setTenantId(1L);
        t.setSiteId(null);
        t.setDeviceId(null);
        t.setIsTemplate(1);
        t.setSort(0);
        t.setEnabled(req.getEnabled() == null ? 1 : req.getEnabled());
        alertRuleMapper.insert(t);
        return t;
    }

    /** 更新平台告警规则模板（仅超管调用；site/device 绑定保持置空） */
    public AlertRule updateTemplate(Long id, AlertRuleRequest req) {
        AlertRule t = alertRuleMapper.selectById(id);
        if (t == null || t.getIsTemplate() == null || t.getIsTemplate() != 1) {
            throw new BusinessException(404, "告警规则模板不存在");
        }
        validate(req);
        apply(t, req);
        t.setSiteId(null);
        t.setDeviceId(null);
        t.setIsTemplate(1);
        alertRuleMapper.updateById(t);
        return t;
    }

    /** 删除平台告警规则模板（仅超管调用） */
    public void deleteTemplate(Long id) {
        AlertRule t = alertRuleMapper.selectById(id);
        if (t == null || t.getIsTemplate() == null || t.getIsTemplate() != 1) {
            throw new BusinessException(404, "告警规则模板不存在");
        }
        alertRuleMapper.deleteById(id);
    }

    /**
     * 一键引用：从平台模板复制为当前租户规则（默认绑定全部站点 siteId=null；
     * 可选指定站点——站点须当前会话可见）。
     */
    public AlertRule copyFromTemplate(Long templateId, Long siteId) {
        AlertRule t = alertRuleMapper.selectById(templateId);
        if (t == null || t.getIsTemplate() == null || t.getIsTemplate() != 1) {
            throw new BusinessException(404, "告警规则模板不存在");
        }
        if (siteId != null) {
            TenantContext.assertSiteVisible(siteId);
        }
        AlertRule r = new AlertRule();
        r.setTenantId(currentTenantId());
        r.setSiteId(siteId);
        r.setDeviceId(null);
        r.setMetric(t.getMetric());
        r.setOp(t.getOp());
        r.setThreshold(t.getThreshold());
        r.setLevel(t.getLevel());
        r.setMessageTpl(t.getMessageTpl());
        r.setName(t.getName());
        r.setEnabled(1);
        r.setIsTemplate(0);
        // 模板引用查重：同条件启用规则已存在时禁止重复引用（第三轮走查 C3）
        assertNoDuplicate(r.getTenantId(), r.getSiteId(), r.getDeviceId(), r.getMetric(), r.getOp(), r.getThreshold());
        LambdaQueryWrapper<AlertRule> maxQ = new LambdaQueryWrapper<>();
        maxQ.eq(AlertRule::getTenantId, r.getTenantId())
                .eq(AlertRule::getIsTemplate, 0)
                .orderByDesc(AlertRule::getSort).last("limit 1");
        AlertRule tail = alertRuleMapper.selectOne(maxQ);
        r.setSort(tail == null || tail.getSort() == null ? 0 : tail.getSort() + 1);
        alertRuleMapper.insert(r);
        invalidateRules();
        return r;
    }

    /**
     * 规则绑定的设备必须属于当前租户、其站点对会话可见，且与规则站点一致（规则站点为空则不比对）。
     * 否则规则永远匹配不到该设备（评估按租户隔离），却能保存成功并占用「已配置」的假象，
     * 也让他租户设备 ID 的存在性可被探测。
     */
    private void assertDeviceInScope(Long deviceId, Long ruleSiteId) {
        if (deviceId == null) {
            return;
        }
        List<Long> rows = jdbcTemplate.queryForList(
                "SELECT site_id FROM device_instance WHERE id = ? AND tenant_id = ? AND deleted = 0",
                Long.class, deviceId, currentTenantId());
        if (rows.isEmpty()) {
            throw new BusinessException(404, "设备不存在");
        }
        Long deviceSite = rows.get(0);
        TenantContext.assertSiteVisible(deviceSite);
        if (ruleSiteId != null && !ruleSiteId.equals(deviceSite)) {
            throw new BusinessException("规则站点与设备所属站点不一致");
        }
    }

    private void validate(AlertRuleRequest req) {
        if (req.getMetric() == null || req.getThreshold() == null) {
            throw new BusinessException("metric / threshold 不能为空");
        }
        // 枚举守卫：非法 op 静默永不触发（ThresholdNode default false）、非法 level 会把
        // "null"/原文推给 SSE/Webhook 并显示在告警中心，保存时就拒绝
        String op = req.getOp();
        if (op == null || !java.util.Set.of("gt", "lt", "eq").contains(op)) {
            throw new BusinessException("op 仅支持 gt / lt / eq: " + op);
        }
        String level = req.getLevel();
        if (level == null || !java.util.Set.of("urgent", "important", "info").contains(level)) {
            throw new BusinessException("level 仅支持 urgent / important / info: " + level);
        }
    }

    private void apply(AlertRule r, AlertRuleRequest req) {
        r.setSiteId(req.getSiteId());
        r.setDeviceId(req.getDeviceId());
        r.setMetric(req.getMetric());
        r.setOp(req.getOp());
        r.setThreshold(req.getThreshold());
        r.setLevel(req.getLevel());
        r.setMessageTpl(req.getMessageTpl());
        r.setName(req.getName());
        r.setEnabled(req.getEnabled() == null ? 1 : req.getEnabled());
    }

    private static Long currentTenantId() {
        Long t = TenantContext.getTenantId();
        return t == null ? 1L : t;
    }
}
