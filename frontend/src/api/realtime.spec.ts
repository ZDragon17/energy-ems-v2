import { describe, expect, it } from 'vitest'
import { backoffMillis, parseSseChunk } from './realtime'

/** SSE 帧解析：多帧、半帧、注释心跳、data 多行（fetch-SSE 客户端的纯函数部分） */
describe('parseSseChunk', () => {
  it('解析完整帧：event + data', () => {
    const { frames, rest } = parseSseChunk('event:alert.fired\ndata:{"id":1}\n\n')
    expect(frames).toEqual([{ event: 'alert.fired', data: '{"id":1}' }])
    expect(rest).toBe('')
  })

  it('半帧留在缓冲区，与下一块拼接后解析', () => {
    const first = parseSseChunk('event:alert.fired\ndata:{"id"')
    expect(first.frames).toEqual([])
    expect(first.rest).toBe('event:alert.fired\ndata:{"id"')

    const second = parseSseChunk(first.rest + ':2}\n\n')
    expect(second.frames).toEqual([{ event: 'alert.fired', data: '{"id":2}' }])
  })

  it('注释行（心跳 :ping）不产生事件', () => {
    const { frames } = parseSseChunk(':ping\n\n')
    expect(frames).toEqual([])
  })

  it('事件间夹杂心跳注释不影响帧边界', () => {
    const { frames } = parseSseChunk(':ping\n\nevent:telemetry.tick\ndata:{"frames":3}\n\n')
    expect(frames).toEqual([{ event: 'telemetry.tick', data: '{"frames":3}' }])
  })

  it('data 多行拼接为完整载荷', () => {
    const { frames } = parseSseChunk('event:connected\ndata:"ok"\n\nevent:connected\ndata:"a"\ndata:"b"\n\n')
    expect(frames).toEqual([
      { event: 'connected', data: '"ok"' },
      { event: 'connected', data: '"a"\n"b"' }
    ])
  })

  it('无 event 行的帧按 message 处理（规范默认）', () => {
    const { frames } = parseSseChunk('data:1\n\n')
    expect(frames).toEqual([{ event: 'message', data: '1' }])
  })
})

describe('backoffMillis 重连退避', () => {
  it('1s 起步、指数递增、30s 封顶', () => {
    expect(backoffMillis(0)).toBe(1000)
    expect(backoffMillis(1)).toBe(2000)
    expect(backoffMillis(4)).toBe(16000)
    expect(backoffMillis(5)).toBe(30000)
    expect(backoffMillis(20)).toBe(30000)
  })
})
