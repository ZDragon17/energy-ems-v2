package com.energy.system.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;

/**
 * 白标配置（sys_white_label）：每个租户一行。
 */
@Data
@TableName("sys_white_label")
public class SysWhiteLabel implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 主键 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 租户ID */
    private Long tenantId;

    /** 系统名称 */
    private String systemName;

    /** Logo地址 */
    private String logoUrl;

    /** 登录页背景图地址 */
    private String loginBgUrl;

    /** Favicon地址 */
    private String faviconUrl;
}
