package com.energy.alert.event;

import com.energy.alert.entity.AlertRecord;

/**
 * 「告警已落库」领域事件。
 *
 * <p>由 {@code NotifyNode} 在 {@code alert_record} 成功插入后、<b>同一事务内</b>同步发布。
 * 订阅方（workorder 自动建单）必须在事务提交前完成写入，才能满足「建单与告警落库
 * 同事务」的强一致语义；因此这是进程内同步事件，不是 Kafka 总线事件——总线是最终一致，
 * 无法承载同事务约束。</p>
 *
 * <p>存在的意义是解耦 {@code alert → workorder} 的编译期依赖：workorder 早已依赖 alert
 * （转单要读 alert_record），alert 再反向依赖 workorder 就形成模块循环。改为 alert 只发布
 * 自己包内的事件、workorder 自行订阅后，依赖方向收敛为 {@code workorder → alert} 单向。</p>
 *
 * <p>监听方若声明 {@code Propagation.MANDATORY}，Spring 会在无事务时直接拒绝调用，
 * 等价于原来 {@code createForNewAlert} 的 MANDATORY 保证。</p>
 *
 * @param alertRecord 已插入的告警记录（含自增 id）
 * @author backend
 */
public record AlertPersistedEvent(AlertRecord alertRecord) {
}
