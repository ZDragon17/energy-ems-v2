# 体验循环 R81-R90 进度日志

- R81 告警规则模板删除联动：无缺陷。后端 copyFromTemplate 为纯复制（AlertRule 实体无 templateId 引用字段），deleteTemplate 仅删模板行无级联；API 实证：建模板→一键引用→删模板→引用规则(id=219)仍存在且 enabled=1；前端模板卡片为实时列表渲染无悬挂引用。测试数据（模板 id=218、引用规则 id=219）已清理，规则数恢复基线 7 条。
