# 体验循环 R81-R90 进度日志

- R81 告警规则模板删除联动：无缺陷。后端 copyFromTemplate 为纯复制（AlertRule 实体无 templateId 引用字段），deleteTemplate 仅删模板行无级联；API 实证：建模板→一键引用→删模板→引用规则(id=219)仍存在且 enabled=1；前端模板卡片为实时列表渲染无悬挂引用。测试数据（模板 id=218、引用规则 id=219）已清理，规则数恢复基线 7 条。
- R82 EVCS 定价抽屉 loading 期间表单可编辑：无缺陷。openPricing 打开抽屉前先清空 pricingForm（Sites.vue 明确注释防上一站点价格闪现），表单挂 v-loading="pricingLoading"（el-loading 遮罩拦截指针事件），加载期间输入框为空且不可编辑，无旧值闪烁路径。
- R83 工单详情时间线状态中文映射：发现缺陷（P2）。StatusTag 已覆盖工单全状态（open/processing/resolved/closed），但时间线事件 action 为后端英文动词（create/start/resolve/close）原样渲染。浏览器复现截图 logs/r83-before.png；修复：List.vue 增加 ACTION_LABELS 中文映射（未知动作原样兜底）；复验 logs/r83-after.png 显示「创建工单/开始处理/处理完毕/关闭工单」，vue-tsc + 54 用例绿。测试工单 #8 及留痕已清理（JDBC，无删除端点）。
