package com.energy.enterprise.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.energy.common.mybatis.JsonbTypeHandler;
import lombok.Data;

import java.time.LocalDateTime;

/** 外部系统同步作业（integration_sync_job，V97）。 */
@Data
@TableName(value = "integration_sync_job", autoResultMap = true)
public class IntegrationSyncJob {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    private Long siteId;

    private String systemCode;

    private String direction;

    private String resource;

    private String idempotencyKey;

    private String status;

    private Integer attempts;

    private LocalDateTime nextRetryAt;

    private String lastError;

    private String requestDigest;

    private String responseDigest;

    @TableField(typeHandler = JsonbTypeHandler.class)
    private String policySnapshot;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
