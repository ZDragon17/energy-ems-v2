package com.energy.iot.auth;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 设备 API-Key 实体（device_api_key 表）。
 */
@Data
@TableName("device_api_key")
public class DeviceApiKey {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    private Long deviceId;

    /** SHA-256 哈希，明文不落库（不回传前端：哈希值无展示用途） */
    @com.fasterxml.jackson.annotation.JsonIgnore
    private String keyHash;

    /** 展示用尾 4 位 */
    private String keySuffix;

    /** active / revoked */
    private String status;

    private LocalDateTime expireAt;

    private LocalDateTime lastUsedAt;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
