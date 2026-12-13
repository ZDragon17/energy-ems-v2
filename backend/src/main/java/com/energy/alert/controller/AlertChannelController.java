package com.energy.alert.controller;

import cn.dev33.satoken.annotation.SaCheckRole;
import cn.dev33.satoken.annotation.SaMode;
import com.energy.alert.dto.AlertChannelRequest;
import com.energy.alert.dto.AlertChannelVO;
import com.energy.alert.service.AlertChannelService;
import com.energy.common.result.Result;
import com.energy.system.aop.OpLog;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 告警站外通知渠道接口（租户管理员配置本租户的 webhook 渠道）。
 *
 * <p>列表也限管理员：地址与渠道名属于运维接入信息。密钥永不回显。</p>
 */
@RestController
@RequestMapping("/api/alert/channels")
@SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
@RequiredArgsConstructor
public class AlertChannelController {

    private final AlertChannelService channelService;

    @GetMapping
    public Result<List<AlertChannelVO>> list() {
        return Result.success(channelService.list());
    }

    @OpLog(module = "告警", action = "新增通知渠道")
    @PostMapping
    public Result<AlertChannelVO> create(@RequestBody AlertChannelRequest req) {
        return Result.success(channelService.create(req));
    }

    @OpLog(module = "告警", action = "修改通知渠道")
    @PutMapping("/{id}")
    public Result<AlertChannelVO> update(@PathVariable Long id, @RequestBody AlertChannelRequest req) {
        return Result.success(channelService.update(id, req));
    }

    @OpLog(module = "告警", action = "删除通知渠道")
    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable Long id) {
        channelService.delete(id);
        return Result.success();
    }

    /** 发送测试通知（同步返回对端结果：{ok,status,message}）。 */
    @PostMapping("/{id}/test")
    public Result<Map<String, Object>> test(@PathVariable Long id) {
        return Result.success(channelService.test(id));
    }
}
