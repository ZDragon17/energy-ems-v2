package com.energy.enterprise.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 总账科目（gl_account，V97）。 */
@Data
@TableName("gl_account")
public class GlAccount {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    private String code;

    private String name;

    private String accountType;

    private String normalBalance;

    private String currency;

    private Boolean enabled;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
