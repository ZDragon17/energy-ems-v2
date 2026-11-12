/**
 * SSE 实时事件客户端（fetch 流式实现，单例连接）。
 *
 * <p>为什么不用原生 EventSource：它无法携带 Authorization 头（token 会退化为
 * URL 参数）。fetch 流式读取可以带 Bearer，且帧解析是纯函数可单测。</p>
 *
 * <p>可靠性设计（吸收云捷EMS 全局 WebSocket 单例的心跳/重连思路，修正其无退避缺陷）：
 * 指数退避重连（1s 起、30s 封顶、成功即复位）；90s 无任何字节判定假死强制重连；
 * 401 停止重连（会话已失效，交给 request.ts 的统一跳登录）。</p>
 *
 * <p>事件（后端 com.energy.common.realtime）：connected / alert.fired /
 * telemetry.tick / workorder.changed；服务端每 30s 发一行 `:ping` 注释作心跳。</p>
 */

export type RealtimeEventName =
  | 'connected'
  | 'alert.fired'
  | 'telemetry.tick'
  | 'workorder.changed'

export interface RealtimeFrame {
  event: RealtimeEventName
  data: string
}

type Handler = (event: RealtimeEventName, data: unknown) => void

const handlers = new Set<Handler>()
let controller: AbortController | null = null
let running = false
/** 重连代际：stop/start 快速切换时旧 loop 醒来发现代际不符即退出（复审 P1-7 双 loop 竞态） */
let generation = 0
let retryCount = 0
let lastByteAt = 0
let watchdogTimer: number | undefined
/** 页面卸载标记：卸载引发的 SSE fetch 断开不告警（R100 去噪） */
let unloading = false

/** 帧缓冲解析（纯函数，导出供单测）：按空行切帧，注释行(:)丢弃，event/data 行累积 */
export function parseSseChunk(buffer: string): { frames: RealtimeFrame[]; rest: string } {
  const frames: RealtimeFrame[] = []
  let rest = buffer
  let idx: number
  while ((idx = rest.indexOf('\n\n')) >= 0) {
    const raw = rest.slice(0, idx)
    rest = rest.slice(idx + 2)
    let event = 'message'
    const dataLines: string[] = []
    for (const line of raw.split('\n')) {
      if (line.startsWith(':') || line === '') {
        continue
      }
      if (line.startsWith('event:')) {
        event = line.slice(6).trim()
      } else if (line.startsWith('data:')) {
        dataLines.push(line.slice(5).trimStart())
      }
      // 其余字段（id:/retry:）本项目未用，忽略
    }
    if (dataLines.length) {
      frames.push({ event: event as RealtimeEventName, data: dataLines.join('\n') })
    }
  }
  return { frames, rest }
}

/** 重连间隔（纯函数，导出供单测）：1s 起 ×2 退避，30s 封顶 */
export function backoffMillis(retry: number): number {
  return Math.min(30_000, 1000 * 2 ** Math.max(0, retry))
}

/** 订阅实时事件；返回退订函数。最后一个订阅者退订后关闭连接 */
export function subscribeRealtime(handler: Handler): () => void {
  handlers.add(handler)
  if (!running) {
    start()
  }
  return () => {
    handlers.delete(handler)
    if (!handlers.size) {
      stop()
    }
  }
}

function dispatch(frame: RealtimeFrame) {
  let data: unknown = frame.data
  try {
    data = JSON.parse(frame.data)
  } catch {
    /* 非 JSON 载荷按原文透传 */
  }
  for (const h of handlers) {
    try {
      h(frame.event, data)
    } catch (e) {
      // 单个订阅者异常不拖垮分发
      console.error('[realtime] handler error', e)
    }
  }
}

function start() {
  running = true
  retryCount = 0
  const gen = generation
  void loop(gen)
  // 心跳看门狗：90s 无字节（服务端 30s 一跳）判定假死，断开由循环重连
  watchdogTimer = window.setInterval(() => {
    if (running && lastByteAt > 0 && Date.now() - lastByteAt > 90_000) {
      controller?.abort()
    }
  }, 5_000)
  // 页面卸载（刷新/整页跳转/关闭）时浏览器掐断在途 SSE fetch，与真实网络断开
  // 同样表现为 TypeError: network error——R100 全站扫描证实这是每页唯一的 console 噪声源。
  // 用 pagehide 标记去噪：卸载引发的断开不再告警（真实断连在存活页面上仍如实告警）
  unloading = false
  window.addEventListener('pagehide', () => { unloading = true }, { once: true })
}

function stop() {
  running = false
  generation++ // 使一切在途 loop 失效
  if (watchdogTimer !== undefined) {
    window.clearInterval(watchdogTimer)
    watchdogTimer = undefined
  }
  controller?.abort()
  controller = null
}

async function loop(gen: number): Promise<void> {
  while (running && gen === generation) {
    controller = new AbortController()
    lastByteAt = Date.now()
    try {
      const token = localStorage.getItem('ems_token') || ''
      const resp = await fetch('/api/realtime/stream', {
        headers: { Authorization: `Bearer ${token}` },
        signal: controller.signal
      })
      if (gen !== generation) return
      if (resp.status === 401) {
        // 会话失效：停止重连（其他 API 调用会触发统一跳登录）
        stop()
        return
      }
      if (!resp.ok || !resp.body) {
        throw new Error(`SSE HTTP ${resp.status}`)
      }
      retryCount = 0
      const reader = resp.body.getReader()
      const decoder = new TextDecoder()
      let buffer = ''
      for (;;) {
        const { done, value } = await reader.read()
        if (gen !== generation || done) break
        lastByteAt = Date.now()
        buffer += decoder.decode(value, { stream: true })
        const { frames, rest } = parseSseChunk(buffer)
        buffer = rest
        for (const f of frames) {
          dispatch(f)
        }
      }
      // 服务端正常关闭（重启/超时）：走重连
    } catch (e) {
      if (gen !== generation) {
        return // 被 stop() 作废的旧 loop：静默退出
      }
      if (unloading) {
        return // 页面卸载掐断的连接：不再重连也不再告警（R100 去噪）
      }
      console.warn('[realtime] 连接断开，准备重连', e)
    }
    if (gen !== generation) {
      return
    }
    await new Promise((r) => setTimeout(r, backoffMillis(retryCount++)))
  }
}

// bfcache 恢复（后退/前进回到本页，pageshow persisted=true）时页面内存原样复活：
// 卸载时 loop 已因 unloading 早退、watchdog 已清，但 running/handlers 仍为真——
// 若不重启，订阅者永久收不到实时事件（静默失联，直到整页刷新）。
// stop() 复位代际并清掉残留 watchdog，start() 以新代际拉起 loop；非 bfcache 恢复不触发。
// 模块级只注册一次（放 start() 里会随每次重连堆积 listener）。
window.addEventListener('pageshow', (e: PageTransitionEvent) => {
  if (!e.persisted || !running || !handlers.size) {
    return
  }
  unloading = false
  stop()
  start()
})
