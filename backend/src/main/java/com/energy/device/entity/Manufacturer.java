package com.energy.device.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 厂商/品牌字典实体（平台共享目录），对应表 manufacturer。
 *
 * <p>product_template.manufacturer_id 外键指向本表；manufacturer 文本列冗余
 * 保留供历史展示。维护联系人/网址/备注，接入对接时有据可查。</p>
 */
@Data
@TableName("manufacturer")
public class Manufacturer {

    /** 主键 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 厂商名（唯一） */
    private String name;

    /** 联系人/联系方式 */
    private String contact;

    /** 官网地址 */
    private String website;

    /** 备注 */
    private String remark;

    /** 1=启用 0=停用 */
    private Integer enabled;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
