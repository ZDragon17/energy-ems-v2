import { listOneLineDiagrams } from '@/api/oneLine'
import request from '@/api/request'

/** 首屏最多探测多少个站点（多站租户不至于为了挑默认站点打一串请求） */
const MAX_PROBE = 8
/** 单站点最多检查多少台设备的状态，用于判断该站是否真有实时数据 */
const MAX_DEVICES = 10

interface DeviceLite {
  id: number
}

/**
 * 站点是否真有实时数据：查该站设备列表，再并发取状态，任一设备有指标即算有。
 *
 * 为什么不能只看「有没有已发布图」：实测龙岗站有一张已发布的主接线图，但它名下
 * 设备从未上报数据，图能画出来却每个数值都是「--」，看起来比空态更让人困惑。
 */
async function siteHasLiveData(siteId: number): Promise<boolean> {
  try {
    const devices = await request.get<unknown, DeviceLite[]>('/devices', { params: { siteId } })
    const rows = (Array.isArray(devices) ? devices : []).slice(0, MAX_DEVICES)
    if (!rows.length) return false
    const states = await Promise.all(
      rows.map((d) =>
        request
          .get<unknown, Record<string, number | null>>(`/devices/${d.id}/state`)
          .catch(() => null)
      )
    )
    return states.some((s) => s && Object.keys(s).length > 0)
  } catch {
    return false
  }
}

/**
 * 挑默认站点：优先级 ①有已发布图且有实时数据 ②有已发布图 ③列表第一个站点。
 *
 * 原因（运行时实证）：站点列表按创建时间倒序，最新建的往往是没接设备的空白测试站；
 * 首屏落在这种站点上，一次图运行/设计器就只剩一句「暂无一次图」，用户会以为这是
 * 两个空壳菜单。这里只决定「首次进入时选哪个」，用户手动选站点后不再干预。
 *
 * 单个站点查询失败（无权限、站点已停用）不阻断，继续看下一个。
 */
export async function pickPreferredSiteId(siteIds: number[]): Promise<number | undefined> {
  if (!siteIds.length) return undefined
  const probeLimit = Math.min(siteIds.length, MAX_PROBE)
  let firstPublishedSite: number | undefined
  for (let i = 0; i < probeLimit; i++) {
    const id = siteIds[i]
    try {
      const list = (await listOneLineDiagrams(id)) ?? []
      if (!list.some((d) => d.publishedJson)) continue
      if (firstPublishedSite === undefined) firstPublishedSite = id
      if (await siteHasLiveData(id)) return id
    } catch {
      /* 忽略单站点失败，继续探测下一个 */
    }
  }
  return firstPublishedSite ?? siteIds[0]
}
