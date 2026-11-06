package com.energy.alert.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.energy.alert.dto.AlertRecordVO;
import com.energy.alert.entity.AlertRecord;
import com.energy.alert.mapper.AlertRecordMapper;
import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import com.energy.common.observability.BusinessMetrics;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.Set;

/**
 * 告警记录服务。
 */
@Service
@RequiredArgsConstructor
public class AlertRecordService {

    private final AlertRecordMapper alertRecordMapper;
    private final BusinessMetrics metrics;

    /**
     * 分页查询告警记录。
     *
     * @param siteId  站点ID
     * @param level   级别
     * @param status  状态
     * @param page    页码
     * @param size    每页大小
     * @return 分页 VO
     */
    public Page<AlertRecordVO> page(Long siteId, String level, String status, long page, long size) {
        TenantContext.assertSiteVisible(siteId);
        LambdaQueryWrapper<AlertRecord> q = new LambdaQueryWrapper<>();
        q.eq(AlertRecord::getTenantId, currentTenantId());
        if (siteId != null) {
            q.eq(AlertRecord::getSiteId, siteId);
        } else {
            Set<Long> visible = TenantContext.getVisibleSiteIds();
            if (visible != null) {
                // 可见集为空（未绑定任何站点）时 IN (-1) 返回空：fail-closed，与设备/账单列表同口径
                q.in(AlertRecord::getSiteId, visible.isEmpty() ? Set.of(-1L) : visible);
            }
        }
        if (level != null && !level.isBlank()) {
            q.eq(AlertRecord::getLevel, level);
        }
        if (status != null && !status.isBlank()) {
            q.eq(AlertRecord::getStatus, status);
        }
        q.orderByDesc(AlertRecord::getOccurTime);
        Page<AlertRecord> raw = alertRecordMapper.selectPage(new Page<>(page, size), q);
        Page<AlertRecordVO> vo = new Page<>(raw.getCurrent(), raw.getSize(), raw.getTotal());
        vo.setRecords(raw.getRecords().stream().map(AlertRecordVO::of).toList());
        return vo;
    }

    /**
     * 确认告警（仅 active 可确认）。
     *
     * <p>状态机防护：recovered 记录（含超时任务自动恢复）被改回 ack 会带着
     * recoverTime 重新进入未恢复统计，违背 active/ack/recovered 三态语义。</p>
     *
     * @param id 记录ID
     * @return 更新后记录
     */
    public AlertRecord ack(Long id) {
        AlertRecord r = mustGet(id);
        if (!"active".equals(r.getStatus())) {
            throw new BusinessException(409, "仅 active 告警可确认，当前状态: " + r.getStatus());
        }
        r.setStatus("ack");
        r.setAckTime(LocalDateTime.now());
        alertRecordMapper.updateById(r);
        return r;
    }

    /**
     * 恢复告警。
     *
     * @param id 记录ID
     * @return 更新后记录
     */
    public AlertRecord recover(Long id) {
        AlertRecord r = mustGet(id);
        r.setStatus("recovered");
        r.setRecoverTime(LocalDateTime.now());
        alertRecordMapper.updateById(r);
        metrics.alertRecovered();
        return r;
    }

    private AlertRecord mustGet(Long id) {
        AlertRecord r = alertRecordMapper.selectById(id);
        // 他租户记录按不存在处理（不泄露存在性，与 AlertRuleService 同口径）；
        // 无站点记录 assertSiteVisible(null) 不设防，租户校验是它唯一的护栏
        if (r == null || (r.getTenantId() != null && !r.getTenantId().equals(currentTenantId()))) {
            throw new BusinessException(404, "告警记录不存在");
        }
        TenantContext.assertSiteVisible(r.getSiteId());
        return r;
    }

    /** 当前租户（未登录/系统调度上下文兜底默认租户，与 AlertRuleService 同口径） */
    private static Long currentTenantId() {
        Long t = TenantContext.getTenantId();
        return t == null ? 1L : t;
    }
}
