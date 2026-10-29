package com.energy.alert.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.energy.alert.dto.AlertRecordVO;
import com.energy.alert.entity.AlertRecord;
import com.energy.alert.service.AlertRecordService;
import com.energy.common.result.Result;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 告警记录接口。
 */
@RestController
@RequestMapping("/api/alert/records")
@RequiredArgsConstructor
public class AlertRecordController {

    private final AlertRecordService alertRecordService;

    /**
     * 分页查询。
     *
     * @param siteId 站点ID
     * @param level  级别
     * @param status 状态
     * @param page   页码
     * @param size   每页大小
     * @return 分页
     */
    @GetMapping
    public Result<Page<AlertRecordVO>> page(@RequestParam(required = false) Long siteId,
                                            @RequestParam(required = false) String level,
                                            @RequestParam(required = false) String status,
                                            @RequestParam(defaultValue = "1") long page,
                                            @RequestParam(defaultValue = "20") long size) {
        return Result.success(alertRecordService.page(siteId, level, status, page, size));
    }

    /**
     * 确认告警。
     *
     * @param id 记录ID
     * @return 记录
     */
    @PostMapping("/{id}/ack")
    public Result<AlertRecord> ack(@PathVariable Long id) {
        return Result.success(alertRecordService.ack(id));
    }

    /**
     * 恢复告警。
     *
     * @param id 记录ID
     * @return 记录
     */
    @PostMapping("/{id}/recover")
    public Result<AlertRecord> recover(@PathVariable Long id) {
        return Result.success(alertRecordService.recover(id));
    }
}
