package com.energy.system.aop;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 操作日志注解：标注在 Controller 方法上，由切面记录到 sys_operation_log。
 */
@Documented
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface OpLog {

    /**
     * 业务模块，如 认证 / 用户管理 / 站点管理。
     *
     * @return 模块名
     */
    String module();

    /**
     * 动作描述，如 用户登录 / 新增站点。
     *
     * @return 动作描述
     */
    String action();
}
