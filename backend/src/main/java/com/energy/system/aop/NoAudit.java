package com.energy.system.aop;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 显式豁免写请求的默认审计（高频设备上报、鉴权回调等不适合逐条入库的接口）。
 */
@Documented
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface NoAudit {

    /**
     * 豁免原因，强制填写以便评审。
     *
     * @return 原因
     */
    String value();
}
