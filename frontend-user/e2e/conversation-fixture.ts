import type { BrowserContext, Page, WebSocketRoute } from '@playwright/test'

/** 使用浏览器原生WebSocket和模拟服务端帧验证咨询页面，不连接真实后端。 */
export async function mockConversationSocket(
  page: Page | BrowserContext,
  senderUserId: number,
  onSend: (frame: Record<string, any>) => void = () => undefined,
) {
  const connections = new Set<WebSocketRoute>()
  const workspaces: string[] = []
  let attempts = 0
  const commands: Record<string, any>[] = []
  const saved = new Map<string, Record<string, any>>()
  let nextId = 100
  let suppressReply = false
  let authentications = 0
  const envelope = (event: unknown) => JSON.stringify({ code: 0, message: '成功', data: event })
  await page.routeWebSocket('**/ws/conversations', (route) => {
    attempts++
    connections.add(route)
    route.onClose(() => {
      connections.delete(route)
    })
    route.onMessage((raw) => {
      const frame = JSON.parse(String(raw))
      if (frame.type === 'AUTH') {
        workspaces.push(frame.workspace)
        authentications++
        route.send(envelope({ type: 'AUTHENTICATED' }))
      } else if (frame.type === 'PING') {
        route.send(envelope({ type: 'PONG' }))
      } else if (frame.type === 'SEND_MESSAGE') {
        commands.push(frame)
        onSend(frame)
        let message = saved.get(frame.requestId)
        if (!message) {
          message = { id: nextId++, senderUserId, body: frame.body, createdAt: '2026-11-23T08:00:00Z' }
          saved.set(frame.requestId, message)
        }
        if (!suppressReply) {
          route.send(
            envelope({
              type: 'MESSAGE_ACK',
              requestId: frame.requestId,
              conversationId: frame.conversationId,
              message,
            }),
          )
          route.send(
            envelope({
              type: 'NEW_MESSAGE',
              requestId: frame.requestId,
              conversationId: frame.conversationId,
              message,
            }),
          )
        }
      }
    })
  })
  return {
    commands,
    workspaces,
    get attempts() {
      return attempts
    },
    get authentications() {
      return authentications
    },
    reply(enabled: boolean) {
      suppressReply = !enabled
    },
    push(event: unknown) {
      for (const route of connections) route.send(envelope(event))
    },
    disconnect() {
      for (const route of connections) route.close({ code: 1011, reason: 'test reconnect' })
    },
  }
}
