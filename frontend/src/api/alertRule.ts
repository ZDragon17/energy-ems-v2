import request from './request'

/** 告警规则（后端 AlertRule，接口 /api/alert/rules） */
export interface AlertRule {
  id: number
  siteId?: number
  deviceId?: number
  /** 监控指标，如 soc / activePower */
  metric: string
  /** 比较符：gt / lt / eq（后端 AlertEvaluator 仅支持这三种） */
  op: string
  threshold: number
  /** urgent / important / info */
  level: string
  messageTpl?: string
  /** 规则/模板名称（平台模板必填） */
  name?: string
  /** 1=平台模板 0=租户规则（后端 Integer） */
  isTemplate?: number
  /** 1=启用 0=停用（后端 Integer） */
  enabled: number
  autoWorkOrder?: boolean
  /** 展示/评估顺序（画板拖拽排序持久化，小者在前） */
  sort?: number
  /** 指标数据源标注（列表返回，非提交字段）：null=未计算（模板行）；false=当前无遥测/物模型/寄存器来源（设备上报前不触发） */
  metricSourced?: boolean | null
}

export function listAlertRules(siteId?: number) {
  return request.get<unknown, AlertRule[]>('/alert/rules', { params: { siteId } })
}

export function createAlertRule(data: Partial<AlertRule>) {
  return request.post<unknown, AlertRule>('/alert/rules', data)
}

export function updateAlertRule(id: number, data: Partial<AlertRule>) {
  return request.put<unknown, AlertRule>(`/alert/rules/${id}`, data)
}

export function deleteAlertRule(id: number) {
  return request.delete(`/alert/rules/${id}`)
}

/** 画板拖拽排序持久化：ids 顺序即目标顺序 */
export function reorderRules(ids: number[]) {
  return request.put<unknown, void>('/alert/rules/sort', { ids })
}

// ==================== 平台告警规则模板（平台维护，客户参考 + 一键引用） ====================

/** 平台模板列表（登录可读——模板是平台发布的权威配置参考） */
export function listAlertRuleTemplates() {
  return request.get<unknown, AlertRule[]>('/alert/rules/templates')
}

/** 新建平台模板（仅平台方） */
export function createAlertRuleTemplate(data: Partial<AlertRule>) {
  return request.post<unknown, AlertRule>('/alert/rules/templates', data)
}

/** 更新平台模板（仅平台方） */
export function updateAlertRuleTemplate(id: number, data: Partial<AlertRule>) {
  return request.put<unknown, AlertRule>(`/alert/rules/templates/${id}`, data)
}

/** 删除平台模板（仅平台方） */
export function deleteAlertRuleTemplate(id: number) {
  return request.delete(`/alert/rules/templates/${id}`)
}

/** 一键引用：从平台模板复制为当前租户规则（siteId 可选——留空=全部站点兜底） */
export function copyAlertRuleTemplate(templateId: number, siteId?: number) {
  return request.post<unknown, AlertRule>(
    `/alert/rules/templates/${templateId}/copy`,
    undefined,
    { params: { siteId } }
  )
}
