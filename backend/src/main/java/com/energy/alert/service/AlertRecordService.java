package com.energy.alert.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.energy.alert.dto.AlertRecordVO;
import com.energy.alert.entity.AlertRecord;
import com.energy.alert.mapper.AlertRecordMapper;
import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import com.energy.common.observability.BusinessMetrics;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

/**
 * 告警记录服务。
 */
@Slf4j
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
     * 确认告警（仅 active 可确认；ack 表示人已知晓，故障未恢复）。
     *
     * <p>状态机防护：条件更新仅在数据库当前仍为 active 且 recoverTime 为空时生效，
     * 影响行数为 0 说明记录已被并发值回落恢复成 recovered，返回 409——而不是拿
     * 旧对象整实体回写把 recovered 改回 ack。确认后的记录仍属未恢复，继续参与
     * 去重（DedupNode）与数值回落恢复（恢复时保留 ackTime）。重复确认同一条
     * 已 ack 记录返回 409，不改 ackTime。</p>
     *
     * @param id 记录ID
     * @return 更新后记录
     */
    public AlertRecord ack(Long id) {
        mustGet(id);
        long updated = alertRecordMapper.update(null, new LambdaUpdateWrapper<AlertRecord>()
                .set(AlertRecord::getStatus, "ack")
                .set(AlertRecord::getAckTime, LocalDateTime.now())
                .eq(AlertRecord::getId, id)
                .eq(AlertRecord::getStatus, "active")
                .isNull(AlertRecord::getRecoverTime));
        if (updated == 0) {
            AlertRecord current = alertRecordMapper.selectById(id);
            throw new BusinessException(409, "仅 active 告警可确认，当前状态: "
                    + (current == null ? "deleted" : current.getStatus()));
        }
        return alertRecordMapper.selectById(id);
    }

    /**
     * 恢复告警（幂等）：active/ack 均可恢复；已 recovered 的重复恢复不重写首次
     * recoverTime、不重复计数。条件更新只写 status/recoverTime，并发确认留下的
     * ackTime 不会被整实体回写覆盖。
     *
     * @param id 记录ID
     * @return 更新后记录
     */
    public AlertRecord recover(Long id) {
        AlertRecord r = mustGet(id);
        if ("recovered".equals(r.getStatus())) {
            return r;
        }
        long updated = alertRecordMapper.update(null, new LambdaUpdateWrapper<AlertRecord>()
                .set(AlertRecord::getStatus, "recovered")
                .set(AlertRecord::getRecoverTime, LocalDateTime.now())
                .set(AlertRecord::getRecoverReason, "manual")
                .eq(AlertRecord::getId, id)
                .in(AlertRecord::getStatus, "active", "ack"));
        if (updated > 0) {
            metrics.alertRecovered();
        }
        return alertRecordMapper.selectById(id);
    }

    /**
     * 批量恢复（值班批量操作）：逐条走 {@link #recover} 的守卫与幂等语义，
     * 单条失败（404/越权/状态冲突）跳过并计数，不中断整批。
     *
     * @param ids 记录ID集合
     * @return 实际恢复条数
     */
    public int recoverBatch(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return 0;
        }
        int ok = 0;
        for (Long id : ids) {
            try {
                recover(id);
                ok++;
            } catch (BusinessException e) {
                // 单条越权/不存在/状态冲突跳过——批量操作不应被一条脏数据拖垮
                log.warn("batch recover skip id={}: {}", id, e.getMessage());
            }
        }
        return ok;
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
