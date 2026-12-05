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
  vi.stubGlobal('window', { location: { href: 'http://127.0.0.1:5173/service?tab=conversations' } })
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
})
