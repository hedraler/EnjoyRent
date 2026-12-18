import { ApiError, refreshTokens, saveTokens, storedTokens } from './api'

/** 本人参与的文字会话，只包含对方公开昵称和当前上下文内的最近消息摘要。 */
export interface ChatContext {
  type: 'PROPERTY' | 'POST' | 'COOPERATION'
  id: number
}
export interface ChatParty {
  userId: number
  chatScope: 'PERSONAL' | 'OWNER'
  hasCreatorRole: boolean
  hasOwnerRole: boolean
}
export interface Conversation {
  self?: ChatParty
  other?: ChatParty
  contexts?: ChatContext[]
  unread?: boolean
  id: number
  otherUserId: number
  contextType: string
  contextId: number
  otherDisplayName?: string | null
  lastMessage?: string | null
  lastMessageAt?: string | null
}

export interface ConversationMessage {
  id: number
  senderUserId: number
  body: string
  createdAt: string
  context?: ChatContext | null
  kind?: 'TEXT' | 'POST_SHARE'
  sharedPost?: import('./sharing').SharedPost | null
}

export interface ConversationEvent {
  type: string
  requestId: string | null
  conversationId: number | null
  message: ConversationMessage | null
}

export type ConnectionState = 'connecting' | 'connected' | 'reconnecting' | 'offline'

interface Callbacks {
  state: (state: ConnectionState) => void
  ready: () => void
  event: (event: ConversationEvent) => void
  error: (message: string) => void
}

interface PendingMessage {
  frame: {
    type: 'SEND_MESSAGE'
    requestId: string
    conversationId: number
    body: string
  }
  resolve: (message: ConversationMessage) => void
  reject: (error: Error) => void
  timer: ReturnType<typeof setTimeout>
}

/** 管理单个咨询页的鉴权连接、发送确认、心跳和断线重连，不定时查询业务消息。 */
export class ConversationSocket {
  private socket: WebSocket | null = null
  private stopped = true
  private suspended = false
  private lifecycle = 0
  private authenticated = false
  private access = ''
  private ownerId: number | undefined
  private attempts = 0
  private refreshedForAuth = false
  private lastPong = 0
  private reconnectTimer?: ReturnType<typeof setTimeout>
  private cancelledNavigationTimer?: ReturnType<typeof setTimeout>
  private connectTimer?: ReturnType<typeof setTimeout>
  private heartbeatTimer?: ReturnType<typeof setInterval>
  private pending = new Map<string, PendingMessage>()

  constructor(
    private callbacks: Callbacks,
    private workspace: import('./chat-workspace').ChatWorkspace = 'PERSONAL',
  ) {}

  /** 绑定当前账号并建立同源WebSocket，凭证通过首条AUTH消息提交。 */
  start() {
    if (!this.stopped) return
    this.ownerId = storedTokens()?.user.id
    this.stopped = false
    this.suspended = false
    window.addEventListener('beforeunload', this.depart)
    window.addEventListener('pagehide', this.suspend)
    window.addEventListener('pageshow', this.resume)
    this.connect()
  }

  /** 关闭连接并拒绝尚未确认的发送，组件卸载后不再自动重连。 */
  stop() {
    this.stopped = true
    clearTimeout(this.cancelledNavigationTimer)
    window.removeEventListener('beforeunload', this.depart)
    window.removeEventListener('pagehide', this.suspend)
    window.removeEventListener('pageshow', this.resume)
    this.disconnect()
  }

  /** 给空闲连接留出完成关闭握手的时间。导航被取消、没有收到 pagehide 时恢复连接。 */
  private depart = (event: Event) => {
    if (this.stopped || this.suspended || event.defaultPrevented || this.pending.size) return
    this.suspend()
    this.cancelledNavigationTimer = setTimeout(this.resume, 5000)
  }

  /** 整页导航不保证执行组件卸载。主动关闭连接，不让浏览器缓存的页面继续收取消息。 */
  private suspend = () => {
    clearTimeout(this.cancelledNavigationTimer)
    if (this.stopped || this.suspended) return
    this.suspended = true
    this.disconnect()
  }

  /** 返回历史页面时沿用原账号和工作区，重新鉴权成功后由 ready 补齐未读。 */
  private resume = () => {
    clearTimeout(this.cancelledNavigationTimer)
    if (this.stopped || !this.suspended) return
    this.suspended = false
    this.connect()
  }

  private disconnect() {
    this.lifecycle++
    this.authenticated = false
    this.clearConnectionTimers()
    clearTimeout(this.reconnectTimer)
    const socket = this.socket
    this.socket = null
    socket?.close(1000, 'PAGE_CLOSED')
    for (const requestId of this.pending.keys()) {
      this.reject(requestId, new ApiError(0, '连接已关闭，消息尚未确认'))
    }
    this.callbacks.state('offline')
  }

  /** 以不可变UUID和正文发送消息，确认丢失时仍由调用方使用同一UUID重试。 */
  sendMessage(conversationId: number, body: string, requestId: string): Promise<ConversationMessage> {
    if (!this.authenticated || this.socket?.readyState !== WebSocket.OPEN) {
      return Promise.reject(new ApiError(0, '连接尚未就绪，请等待重连后重试'))
    }
    if (this.pending.has(requestId)) {
      return Promise.reject(new ApiError(409, '该消息正在等待确认'))
    }
    return new Promise((resolve, reject) => {
      const frame = {
        type: 'SEND_MESSAGE' as const,
        conversationId,
        body,
        requestId,
      }
      const timer = setTimeout(() => {
        this.reject(requestId, new ApiError(0, '消息暂未确认，请点击重试'))
      }, 15000)
      this.pending.set(requestId, { frame, resolve, reject, timer })
      this.transmit(frame)
    })
  }

  /** 建立新连接，所有回调检查连接实例以忽略已关闭连接的迟到事件。 */
  private connect() {
    const tokens = storedTokens()
    if (this.stopped || this.suspended || this.socket) return
    if (!tokens || tokens.user.id !== this.ownerId) {
      this.stop()
      return
    }
    this.access = tokens.accessToken
    this.callbacks.state(this.attempts ? 'reconnecting' : 'connecting')
    const url = new URL('/ws/conversations', window.location.href)
    url.protocol = url.protocol === 'https:' ? 'wss:' : 'ws:'
    const socket = new WebSocket(url)
    this.socket = socket
    this.connectTimer = setTimeout(() => {
      if (socket === this.socket) socket.close()
    }, 10000)
    socket.onopen = () => {
      if (socket === this.socket)
        this.transmit({ type: 'AUTH', accessToken: this.access, workspace: this.workspace })
    }
    socket.onmessage = (event) => {
      if (socket === this.socket && !this.stopped) this.receive(event.data)
    }
    socket.onclose = (event) => {
      if (socket !== this.socket || this.stopped) return
      this.socket = null
      this.authenticated = false
      this.clearConnectionTimers()
      void this.disconnected(event.code)
    }
    socket.onerror = () => {
      if (socket === this.socket) this.callbacks.state('reconnecting')
    }
  }

  /** 解析ApiResponse事件，先完成发送确认再更新页面中的持久消息。 */
  private receive(raw: unknown) {
    let envelope: { code: number; message: string; data: ConversationEvent }
    try {
      envelope = JSON.parse(String(raw))
      if (!envelope.data?.type || typeof envelope.code !== 'number') throw new Error()
    } catch {
      this.callbacks.error('收到无法识别的消息，请重新连接')
      this.socket?.close()
      return
    }
    const event = envelope.data
    if (envelope.code !== 0) {
      if (event.requestId) {
        this.reject(event.requestId, new ApiError(Math.floor(envelope.code / 100), envelope.message))
      }
      this.callbacks.error(envelope.message)
      return
    }
    if (event.type === 'AUTHENTICATED') {
      clearTimeout(this.connectTimer)
      this.authenticated = true
      this.attempts = 0
      this.refreshedForAuth = false
      this.lastPong = Date.now()
      this.callbacks.state('connected')
      this.callbacks.ready()
      for (const pending of this.pending.values()) this.transmit(pending.frame)
      this.heartbeatTimer = setInterval(() => {
        if (Date.now() - this.lastPong > 50000) this.socket?.close()
        else this.transmit({ type: 'PING' })
      }, 20000)
      return
    }
    if (event.type === 'PONG') {
      this.lastPong = Date.now()
      return
    }
    if ((event.type === 'MESSAGE_ACK' || event.type === 'NEW_MESSAGE') && event.requestId && event.message) {
      const pending = this.pending.get(event.requestId)
      if (
        pending &&
        pending.frame.conversationId === event.conversationId &&
        event.message.senderUserId === this.ownerId
      ) {
        clearTimeout(pending.timer)
        this.pending.delete(event.requestId)
        pending.resolve(event.message)
      }
    }
    this.callbacks.event(event)
  }

  /** 仅在访问凭证失效时复用跨标签页刷新机制，网络故障使用指数退避重连。 */
  private async disconnected(code: number) {
    const lifecycle = this.lifecycle
    this.callbacks.state('reconnecting')
    if (code === 4004) {
      this.stop()
      this.callbacks.error('当前账号无权使用这个聊天工作区')
      return
    }
    if (code === 4003) {
      if (storedTokens()?.accessToken === this.access) saveTokens(null)
      if (!storedTokens() || storedTokens()?.user.id !== this.ownerId) {
        this.stop()
        this.callbacks.error('登录已失效，请重新登录')
        return
      }
    }
    if (code === 4001) {
      if (this.refreshedForAuth && storedTokens()?.accessToken === this.access) {
        saveTokens(null)
        this.stop()
        this.callbacks.error('无法验证登录，请重新登录')
        return
      }
      try {
        this.refreshedForAuth = true
        await refreshTokens(this.access)
      } catch (error) {
        if (this.lifecycle !== lifecycle) return
        this.stop()
        this.callbacks.error((error as Error).message)
        return
      }
    }
    if (this.stopped || this.suspended || this.lifecycle !== lifecycle) return
    const delay = code === 4001 ? 0 : Math.min(1000 * 2 ** this.attempts++, 15000)
    this.reconnectTimer = setTimeout(() => this.connect(), delay)
  }

  /** 写出文本帧，传输异常交给连接关闭后的重连流程恢复。 */
  private transmit(frame: unknown) {
    try {
      if (this.socket?.readyState === WebSocket.OPEN) this.socket.send(JSON.stringify(frame))
    } catch {
      this.socket?.close()
    }
  }

  /** 结束单次待确认请求，并清理超时计时器。 */
  private reject(requestId: string, error: Error) {
    const pending = this.pending.get(requestId)
    if (!pending) return
    clearTimeout(pending.timer)
    this.pending.delete(requestId)
    pending.reject(error)
  }

  /** 清除当前连接的鉴权和心跳计时器。 */
  private clearConnectionTimers() {
    clearTimeout(this.connectTimer)
    clearInterval(this.heartbeatTimer)
  }
}
