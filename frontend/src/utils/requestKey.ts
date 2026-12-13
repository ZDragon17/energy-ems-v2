/**
 * 写请求去重键（纯函数，便于单测）。
 *
 * 吸收自云捷EMS 前端拦截器的防重复提交（api/interceptor.ts），修正其缺陷：
 * 其实现把「1 秒内的相同请求」整体拒绝——连响应都不返回；这里改为
 * 「在途共用 + 完成后 1s 窗口」语义由 request.ts 落地，本函数只负责生成稳定的键。
 */
export function buildDedupKey(
  method: string,
  url: string,
  params: unknown,
  data: unknown
): string {
  return `${method.toUpperCase()} ${url} ${stable(params)} ${stable(data)}`
}

/** 对象按键排序后序列化：{a:1,b:2} 与 {b:2,a:1} 视为同一请求（Map/JSON 迭代序差异不产生假不同） */
function stable(value: unknown): string {
  if (value == null) return '-'
  if (typeof value !== 'object') return String(value)
  if (Array.isArray(value)) return `[${value.map(stable).join(',')}]`
  const entries = Object.entries(value as Record<string, unknown>)
    .filter(([, v]) => v !== undefined)
    .sort(([a], [b]) => (a < b ? -1 : a > b ? 1 : 0))
  return `{${entries.map(([k, v]) => `${k}:${stable(v)}`).join(',')}}`
}
