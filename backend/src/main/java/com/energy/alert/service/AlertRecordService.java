package com.energy.alert.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.energy.alert.dto.AlertRecordVO;
import com.energy.alert.entity.AlertRecord;
import com.energy.alert.mapper.AlertRecordMapper;
import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

/**
 * 告警记录服务。
 */
@Service
@RequiredArgsConstructor
public class AlertRecordService {

    private final AlertRecordMapper alertRecordMapper;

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
        if (siteId != null) {
            q.eq(AlertRecord::getSiteId, siteId);
        } else {
            java.util.Set<Long> visible = TenantContext.getVisibleSiteIds();
            if (visible != null && !visible.isEmpty()) {
                q.in(AlertRecord::getSiteId, visible);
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
     * 确认告警。
     *
     * @param id 记录ID
     * @return 更新后记录
     */
    public AlertRecord ack(Long id) {
        AlertRecord r = mustGet(id);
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
        return r;
    }

    private AlertRecord mustGet(Long id) {
        AlertRecord r = alertRecordMapper.selectById(id);
        if (r == null) {
            throw new BusinessException(404, "告警记录不存在");
        }
        TenantContext.assertSiteVisible(r.getSiteId());
        return r;
    }
}
