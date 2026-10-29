package com.energy.alert.lf;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.alert.entity.AlertRecord;
import com.energy.alert.mapper.AlertRecordMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * 去重收敛节点（责任链第 2 步）。
 *
 * <p>查 alert_record 是否已有同 ruleId 的 active 记录；
 * 有则 shouldRun 返回 false，避免重复告警风暴。</p>
 */
@Slf4j
@Component
@Order(20)
@RequiredArgsConstructor
public class DedupNode implements AlertRuleNode {

    private final AlertRecordMapper alertRecordMapper;

    /**
     * 同规则已有 active 告警则中断。
     *
     * @param ctx 告警上下文
     * @return true 无重复可继续；false 已存在 active 记录
     */
    @Override
    public boolean shouldRun(AlertContext ctx) {
        if (ctx.getRuleId() == null) {
            return false;
        }
        Long cnt = alertRecordMapper.selectCount(new LambdaQueryWrapper<AlertRecord>()
                .eq(AlertRecord::getRuleId, ctx.getRuleId())
                .eq(AlertRecord::getStatus, "active"));
        if (cnt != null && cnt > 0) {
            log.debug("alert dedup: ruleId={} already active, skip", ctx.getRuleId());
            return false;
        }
        return true;
    }

    /**
     * 本节点在 shouldRun 阶段完成判定，run 为空实现。
     *
     * @param ctx 告警上下文
     */
    @Override
    public void run(AlertContext ctx) {
        // no-op
    }
}
