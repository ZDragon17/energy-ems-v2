package com.energy.alert.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.util.Comparator;

/**
 * 告警规则实体（alert_rule）。
 */
@Data
@TableName("alert_rule")
public class AlertRule {

    /**
     * 匹配顺序（唯一事实源：阈值节点命中即停、列表展示、告警规则画板自上而下三者一致）：
     * 站点专属规则优先、「全部站点」规则兜底；同一范围内按 sort 升序（画板拖拽排序），sort 相同按 id 倒序。
     *
     * <p>注意：deviceId 不参与排序——设备级规则与站点级规则在 sort 维度竞争，
     * 「谁优先」由画板 sort 决定（命中即停），并非「设备级必然优先于站点级」。</p>
     */
    public static final Comparator<AlertRule> MATCH_ORDER = Comparator
            .comparing((AlertRule r) -> r.getSiteId() == null)
            .thenComparing(AlertRule::getSort, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(AlertRule::getId, Comparator.nullsLast(Comparator.reverseOrder()));

    /** 主键 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 租户ID */
    private Long tenantId;

    /** 站点ID（可空，表示站点级规则） */
    private Long siteId;

    /** 设备ID（可空，表示设备级规则优先于站点级） */
    private Long deviceId;

    /** 指标名 */
    private String metric;

    /** 比较符：gt / lt / eq */
    private String op;

    /** 阈值 */
    private BigDecimal threshold;

    /** 级别：urgent / important / info */
    private String level;

    /** 消息模板，支持 {metric} {value} {threshold} 占位 */
    private String messageTpl;

    /** 名称（平台告警规则模板必填；租户规则可空） */
    private String name;

    /** 1=平台告警规则模板（tenant_id=1 平台行、site_id/device_id 为空，仅平台维护）；0=租户规则 */
    private Integer isTemplate;

    /** 展示/评估顺序（画板拖拽排序持久化；小者在前） */
    private Integer sort;

    /** 是否启用：1 启用 / 0 停用 */
    private Integer enabled;

    /** 新告警落库时自动建立待派单工单。 */
    private Boolean autoWorkOrder;

    /**
     * 指标数据源标注（非持久化列，list 时按租户指标空间计算，复审 P1-11）：
     * true=近 30 天遥测/物模型属性/寄存器映射至少一处可供给；
     * false=当前范围内无任何来源，规则可能永不触发（设备尚未上报/新装设备属正常态，
     * 数据到达后翻正）；null=未计算（模板行）。
     */
    @TableField(exist = false)
    private Boolean metricSourced;
}
