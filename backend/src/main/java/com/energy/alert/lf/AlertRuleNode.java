package com.energy.alert.lf;

/**
 * 告警责任链节点 SPI。
 *
 * <p>实现类注册为 Spring Bean，由 {@code ChainAlertEvaluator} 按 {@code @Order} 顺序注入。
 * 任一节点 {@link #shouldRun} 返回 {@code false} 即中断整条链。</p>
 */
public interface AlertRuleNode {

    /**
     * 判断本节点是否需要执行；返回 {@code false} 时中断责任链。
     *
     * @param ctx 告警上下文
     * @return true 继续向下执行；false 中断
     */
    boolean shouldRun(AlertContext ctx);

    /**
     * 执行节点逻辑。
     *
     * @param ctx 告警上下文
     */
    void run(AlertContext ctx);
}
