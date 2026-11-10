package com.energy.alert.dto;

import com.energy.alert.entity.AlertRecord;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 告警记录 VO：附带中文级别标签。
 */
@Data
@EqualsAndHashCode(callSuper = true)
public class AlertRecordVO extends AlertRecord {

    /** 级别中文标签：紧急 / 重要 / 提示 */
    private String levelLabel;

    /**
     * 从实体构造 VO。
     *
     * @param r 实体
     * @return VO
     */
    public static AlertRecordVO of(AlertRecord r) {
        AlertRecordVO vo = new AlertRecordVO();
        org.springframework.beans.BeanUtils.copyProperties(r, vo);
        vo.setLevelLabel(label(r.getLevel()));
        return vo;
    }

    /**
     * 级别中文标签。
     *
     * @param level 级别编码
     * @return 中文
     */
    public static String label(String level) {
        if (level == null) {
            return "";
        }
        return switch (level) {
            case "urgent" -> "紧急";
            case "important" -> "重要";
            case "info" -> "提示";
            default -> level;
        };
    }
}
