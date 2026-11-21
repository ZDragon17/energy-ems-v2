package com.energy.workorder;

import cn.dev33.satoken.annotation.SaCheckRole;
import cn.dev33.satoken.annotation.SaMode;
import com.energy.common.result.Result;
import com.energy.system.aop.OpLog;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 运维工单接口：列表/详情/建单/告警转单/状态流转/派单。
 *
 * <p>读写都归 workorder 模块（ModuleAccessRules）；建单/转单/派单限管理员；
 * 状态流转中 start/resolve 开放给当前指派处理人（服务层校验），close/cancel/reopen 限管理员（服务层校验）。</p>
 */
@RestController
@RequestMapping("/api/work-orders")
@RequiredArgsConstructor
public class WorkOrderController {

    private final WorkOrderService service;

    /** 工单列表（siteId/status/assigneeId 均可选）。 */
    @GetMapping
    public Result<List<WorkOrder>> list(@RequestParam(required = false) Long siteId,
                                        @RequestParam(required = false) String status,
                                        @RequestParam(required = false) Long assigneeId) {
        return Result.success(service.list(siteId, status, assigneeId));
    }

    /** 工单详情（含流转留痕）。 */
    @GetMapping("/{id}")
    public Result<Map<String, Object>> detail(@PathVariable Long id) {
        return Result.success(service.detail(id));
    }

    /** 手工建单。 */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @OpLog(module = "工单", action = "手工建单")
    @PostMapping
    public Result<WorkOrder> create(@RequestBody WorkOrder req) {
        return Result.success(service.create(req.getSiteId(), req.getTitle(), req.getDescription(),
                req.getPriority(), req.getAssigneeId(), req.getDeadline()));
    }

    /** 告警一键转单（标题缺省取告警摘要）。 */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @OpLog(module = "工单", action = "告警转工单")
    @PostMapping("/from-alert/{alertRecordId}")
    public Result<WorkOrder> createFromAlert(@PathVariable Long alertRecordId,
                                             @RequestBody(required = false) Map<String, String> body) {
        String title = body == null ? null : body.get("title");
        String priority = body == null ? null : body.get("priority");
        return Result.success(service.createFromAlert(alertRecordId, title, priority));
    }

    /**
     * 状态流转：action=start（开始处理）/ resolve（处理完毕，须说明）/ close（验收关闭，管理员）/
     * cancel（取消关单，管理员，须原因）/ reopen（重开处理，管理员，须原因）。
     * start/resolve 由服务层限定为当前指派处理人本人（管理员执行时也须获指派）；
     * close/cancel/reopen 服务层限定管理员（此处不做 @SaCheckRole，避免误挡处理人）。
     */
    @OpLog(module = "工单", action = "工单状态流转")
    @PostMapping("/{id}/transition")
    public Result<WorkOrder> transition(@PathVariable Long id, @RequestBody Map<String, String> body) {
        return Result.success(service.transition(id, body.get("action"), body.get("note")));
    }

    /** 派单/改派。 */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @OpLog(module = "工单", action = "工单派单")
    @PostMapping("/{id}/assign")
    public Result<WorkOrder> assign(@PathVariable Long id, @RequestBody Map<String, Long> body) {
        return Result.success(service.assign(id, body.get("assigneeId")));
    }
}
