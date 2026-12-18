import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { ConversationSocket } from './conversations'

const auth = vi.hoisted(() => ({
  tokens: { accessToken: 'access-old', user: { id: 42 } } as {
    accessToken: string
    user: { id: number }
  } | null,
  refresh: vi.fn(),
  save: vi.fn(),
}))
vi.mock('./api', () => ({
  ApiError: class extends Error {
    constructor(
      public status: number,
      message: string,
    ) {
      super(message)
    }
  },
  storedTokens: () => auth.tokens,
  refreshTokens: (...args: unknown[]) => auth.refresh(...args),
  saveTokens: (tokens: typeof auth.tokens) => {
    auth.tokens = tokens
    auth.save(tokens)
  },
}))

class FakeSocket {
  static OPEN = 1
  static instances: FakeSocket[] = []
  readyState = 0
  sent: Record<string, unknown>[] = []
  onopen: (() => void) | null = null
  onmessage: ((event: { data: string }) => void) | null = null
  onclose: ((event: { code: number }) => void) | null = null
  onerror: (() => void) | null = null
  constructor(public url: URL) {
    FakeSocket.instances.push(this)
  }
  open() {
    this.readyState = 1
    this.onopen?.()
  }
  send(value: string) {
    this.sent.push(JSON.parse(value))
  }
  close(code = 1006) {
    this.readyState = 3
    this.onclose?.({ code })
  }
  receive(type: string, data: Record<string, unknown> = {}, code = 0) {
    this.onmessage?.({
      data: JSON.stringify({ code, message: code ? '请求失败' : '成功', data: { type, ...data } }),
    })
  }
}

const saved = { id: 10, senderUserId: 42, body: '你好', createdAt: '2026-11-23T08:00:00Z' }
let callbacks: ConstructorParameters<typeof ConversationSocket>[0]
let client: ConversationSocket

beforeEach(() => {
  vi.useFakeTimers()
  auth.tokens = { accessToken: 'access-old', user: { id: 42 } }
  auth.refresh.mockReset().mockImplementation(async () => {
    auth.tokens = { accessToken: 'access-new', user: { id: 42 } }
  })
  auth.save.mockReset()
  FakeSocket.instances = []
  vi.stubGlobal('WebSocket', FakeSocket)
  vi.stubGlobal('window', Object.assign(new EventTarget(), {
    location: { href: 'http://127.0.0.1:5173/service?tab=conversations' },
  }))
  callbacks = { state: vi.fn(), ready: vi.fn(), event: vi.fn(), error: vi.fn() }
  client = new ConversationSocket(callbacks)
})
afterEach(() => {
  client.stop()
  vi.useRealTimers()
  vi.unstubAllGlobals()
})

function connected() {
  client.start()
  const socket = FakeSocket.instances.at(-1)!
  socket.open()
  socket.receive('AUTHENTICATED')
  return socket
}

describe('原生WebSocket咨询连接', () => {
  it('Token只出现在首条AUTH消息，收到鉴权确认后才允许发送', async () => {
    client.start()
    const socket = FakeSocket.instances[0]
    expect(socket.url.href).toBe('ws://127.0.0.1:5173/ws/conversations')
    await expect(client.sendMessage(7, '你好', 'request')).rejects.toThrow('连接尚未就绪')
    socket.open()
    expect(socket.sent).toEqual([{ type: 'AUTH', accessToken: 'access-old', workspace: 'PERSONAL' }])
    socket.receive('AUTHENTICATED')
    expect(callbacks.ready).toHaveBeenCalledTimes(1)
    expect(callbacks.state).toHaveBeenLastCalledWith('connected')
  })

  it('保存确认返回原消息，心跳不触发历史查询', async () => {
    const socket = connected()
    const pending = client.sendMessage(7, '你好', 'id-1')
    expect(socket.sent.at(-1)).toEqual({
      type: 'SEND_MESSAGE',
      requestId: 'id-1',
      conversationId: 7,
      body: '你好',
    })
    socket.receive('MESSAGE_ACK', { requestId: 'id-1', conversationId: 7, message: saved })
    await expect(pending).resolves.toEqual(saved)
    await vi.advanceTimersByTimeAsync(40000)
    expect(socket.sent.filter((frame) => frame.type === 'PING')).toHaveLength(2)
    expect(callbacks.ready).toHaveBeenCalledTimes(1)
  })

  it('确认丢失后重连使用相同UUID重发，收到推送也能确认保存成功', async () => {
    const first = connected()
    const pending = client.sendMessage(7, '你好', 'stable-id')
    first.close()
    await vi.advanceTimersByTimeAsync(1000)
    const second = FakeSocket.instances[1]
    second.open()
    second.receive('AUTHENTICATED')
    expect(second.sent.at(-1)).toEqual({
      type: 'SEND_MESSAGE',
      requestId: 'stable-id',
      conversationId: 7,
      body: '你好',
    })
    second.receive('NEW_MESSAGE', { requestId: 'stable-id', conversationId: 7, message: saved })
    await expect(pending).resolves.toEqual(saved)
    first.receive('NEW_MESSAGE', { message: { ...saved, body: '旧连接迟到消息' } })
    expect(callbacks.event).toHaveBeenCalledTimes(1)
    expect(callbacks.ready).toHaveBeenCalledTimes(2)
  })

  it('发送确认超时会失败，业务错误按请求UUID关联', async () => {
    const socket = connected()
    const timeout = expect(client.sendMessage(7, '你好', 'timeout')).rejects.toThrow('消息暂未确认')
    await vi.advanceTimersByTimeAsync(15000)
    await timeout
    const denied = expect(client.sendMessage(8, '你好', 'denied')).rejects.toThrow('请求失败')
    socket.receive('ERROR', { requestId: 'denied', conversationId: 8 }, 40401)
    await denied
  })

  it('房东重连按原会话发送正文，重放只用原 UUID', async () => {
    client = new ConversationSocket(callbacks, 'OWNER')
    const first = connected()
    expect(first.sent[0]).toMatchObject({ workspace: 'OWNER' })
    const pending = client.sendMessage(8, '合作安排', 'owner-id')
    first.close()
    await vi.advanceTimersByTimeAsync(1000)
    const second = FakeSocket.instances.at(-1)!
    second.open()
    second.receive('AUTHENTICATED')
    expect(second.sent[0]).toMatchObject({ workspace: 'OWNER' })
    expect(second.sent[1]).toEqual({
      type: 'SEND_MESSAGE',
      conversationId: 8,
      requestId: 'owner-id',
      body: '合作安排',
    })
    second.receive('MESSAGE_ACK', { conversationId: 8, requestId: 'owner-id', message: saved })
    await expect(pending).resolves.toEqual(saved)
    second.close(4004)
    await vi.advanceTimersByTimeAsync(20000)
    expect(FakeSocket.instances).toHaveLength(2)
    expect(auth.save).not.toHaveBeenCalled()
  })
  it('访问凭证到期复用刷新接口，登录撤销后停止连接', async () => {
    connected().close(4001)
    await vi.advanceTimersByTimeAsync(0)
    expect(auth.refresh).toHaveBeenCalledWith('access-old')
    const refreshed = FakeSocket.instances[1]
    refreshed.open()
    expect(refreshed.sent[0]).toEqual({ type: 'AUTH', accessToken: 'access-new', workspace: 'PERSONAL' })
    refreshed.receive('AUTHENTICATED')
    refreshed.close(4003)
    await vi.advanceTimersByTimeAsync(30000)
    expect(auth.save).toHaveBeenCalledWith(null)
    expect(FakeSocket.instances).toHaveLength(2)
  })

  it('离开页面后取消重连和待确认请求', async () => {
    const socket = connected()
    const pending = expect(client.sendMessage(7, '你好', 'pending')).rejects.toThrow('连接已关闭')
    socket.close()
    client.stop()
    await pending
    await vi.advanceTimersByTimeAsync(60000)
    expect(FakeSocket.instances).toHaveLength(1)
  })

  it('整页跳转先发送正常关闭帧，导航取消后自动恢复', async () => {
    const socket = connected()
    const close = vi.spyOn(socket, 'close')
    window.dispatchEvent(new Event('beforeunload'))
    expect(close).toHaveBeenCalledWith(1000, 'PAGE_CLOSED')
    await vi.advanceTimersByTimeAsync(6000)
    expect(FakeSocket.instances).toHaveLength(2)
    const resumed = FakeSocket.instances[1]
    resumed.open()
    resumed.receive('AUTHENTICATED')
    expect(callbacks.ready).toHaveBeenCalledTimes(2)
    expect(resumed.readyState).toBe(FakeSocket.OPEN)
  })

  it('离开时的延迟恢复不会在已隐藏或已卸载的页面重连', async () => {
    const socket = connected()
    window.dispatchEvent(new Event('beforeunload'))
    expect(socket.readyState).toBe(3)
    window.dispatchEvent(new Event('pagehide'))
    await vi.advanceTimersByTimeAsync(60000)
    expect(FakeSocket.instances).toHaveLength(1)
    window.dispatchEvent(new Event('pageshow'))
    expect(FakeSocket.instances).toHaveLength(2)
    window.dispatchEvent(new Event('beforeunload'))
    client.stop()
    await vi.advanceTimersByTimeAsync(60000)
    expect(FakeSocket.instances).toHaveLength(2)
  })

  it('有消息等待确认或导航已取消时，不提前断开正常会话', async () => {
    const socket = connected()
    const cancelled = new Event('beforeunload', { cancelable: true })
    cancelled.preventDefault()
    window.dispatchEvent(cancelled)
    expect(socket.readyState).toBe(FakeSocket.OPEN)
    const pending = client.sendMessage(8, '你好', 'pending')
    window.dispatchEvent(new Event('beforeunload'))
    expect(socket.readyState).toBe(FakeSocket.OPEN)
    socket.receive('MESSAGE_ACK', { requestId: 'pending', conversationId: 8, message: saved })
    await expect(pending).resolves.toEqual(saved)
    expect(FakeSocket.instances).toHaveLength(1)
  })

  it('整页离开时主动关闭连接，返回时只恢复一次原工作台', async () => {
    client = new ConversationSocket(callbacks, 'OWNER')
    const first = connected()
    const close = vi.spyOn(first, 'close')
    const pending = expect(client.sendMessage(8, '未确认的留言', 'pending')).rejects.toThrow('连接已关闭')
    window.dispatchEvent(new Event('pagehide'))
    expect(close).toHaveBeenCalledWith(1000, 'PAGE_CLOSED')
    await pending
    await vi.advanceTimersByTimeAsync(60000)
    expect(FakeSocket.instances).toHaveLength(1)
    window.dispatchEvent(new Event('pageshow'))
    window.dispatchEvent(new Event('pageshow'))
    expect(FakeSocket.instances).toHaveLength(2)
    const second = FakeSocket.instances[1]
    second.open()
    second.receive('AUTHENTICATED')
    expect(second.sent).toEqual([{ type: 'AUTH', accessToken: 'access-old', workspace: 'OWNER' }])
    expect(callbacks.ready).toHaveBeenCalledTimes(2)
  })

  it('恢复页面时只允许原用户重连，卸载后不会被浏览器事件唤醒', async () => {
    const first = connected()
    window.dispatchEvent(new Event('pagehide'))
    auth.tokens = { accessToken: 'other-user', user: { id: 86 } }
    window.dispatchEvent(new Event('pageshow'))
    expect(first.readyState).toBe(3)
    expect(FakeSocket.instances).toHaveLength(1)
    client.stop()
    window.dispatchEvent(new Event('pagehide'))
    window.dispatchEvent(new Event('pageshow'))
    await vi.advanceTimersByTimeAsync(60000)
    expect(FakeSocket.instances).toHaveLength(1)
    expect(auth.save).not.toHaveBeenCalled()
  })

  it('旧页面的刷新请求迟到不能再次创建连接或关闭已经恢复的连接', async () => {
    let finish!: () => void
    auth.refresh.mockImplementationOnce(() => new Promise<void>(resolve => { finish = resolve }))
    connected().close(4001)
    window.dispatchEvent(new Event('pagehide'))
    auth.tokens = { accessToken: 'access-new', user: { id: 42 } }
    window.dispatchEvent(new Event('pageshow'))
    expect(FakeSocket.instances).toHaveLength(2)
    const restored = FakeSocket.instances[1]
    restored.open()
    restored.receive('AUTHENTICATED')
    finish()
    await vi.advanceTimersByTimeAsync(10000)
    expect(FakeSocket.instances).toHaveLength(2)
    expect(restored.readyState).toBe(FakeSocket.OPEN)
    expect(restored.sent[0]).toMatchObject({ type: 'AUTH', accessToken: 'access-new' })
  })
})
