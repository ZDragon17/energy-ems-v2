package com.energy.enterprise.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.energy.common.mybatis.JsonbTypeHandler;
import lombok.Data;

import java.time.LocalDateTime;

/** OTA 设备侧下载会话（ota_download_session，V97）。 */
@Data
@TableName(value = "ota_download_session", autoResultMap = true)
public class OtaDownloadSession {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    private Long siteId;

    private Long deviceId;

    private String sn;

    private String firmwareCode;

    private String version;

    private Long totalSize;

    private Long chunkSize;

    private Long transferredBytes;

    private Long resumeOffset;

    private String checksumSha256;

    private String signature;

    private String status;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String failureReason;

    @TableField(typeHandler = JsonbTypeHandler.class)
    private String healthSnapshot;

    private String algorithmVersion;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;

    private LocalDateTime completedTime;
}
