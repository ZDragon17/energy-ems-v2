package com.energy.iot.ota;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * OTA 固件档案（firmware 表）。
 */
@Data
@TableName("firmware")
public class Firmware {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    private Long productId;

    private String version;

    private String fileUrl;

    private String fileMd5;

    private Long fileSize;

    private String releaseNotes;

    /** draft / published / revoked */
    private String status;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
