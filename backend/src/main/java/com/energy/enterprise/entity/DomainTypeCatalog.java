package com.energy.enterprise.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;

/**
 * 领域类型字典条目（domain_type_catalog，V96）。
 */
@Data
@TableName("domain_type_catalog")
public class DomainTypeCatalog implements Serializable {

    /** 联合主键中的领域码（MyBatis-Plus 仅作标识，读写走业务唯一键） */
    private String domain;

    private String kind;

    private String typeCode;

    private String description;
}
