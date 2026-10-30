package com.energy.device.lifecycle;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 设备资产档案记录（M2.5）：采购/安装/维保/巡检/更换/报废的业务留痕。
 */
@Data
@TableName("device_asset_record")
public class DeviceAssetRecord {

    public static final String PROCURE = "procure";
    public static final String INSTALL = "install";
    public static final String MAINTAIN = "maintain";
    public static final String INSPECT = "inspect";
    public static final String REPLACE = "replace";
    public static final String SCRAP = "scrap";

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    private Long deviceId;

    /** procure/install/maintain/inspect/replace/scrap */
    private String recordType;

    /** 记录正文（供应商/工单/巡检结论等） */
    private String content;

    /** 经办人 */
    private String operator;

    private LocalDateTime recordTime;

    private LocalDateTime createTime;
}
