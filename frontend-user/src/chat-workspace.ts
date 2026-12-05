import { reactive, watch } from 'vue'
import type { RouteLocationNormalizedLoaded } from 'vue-router'
import { request, user } from './api'
import type { Conversation, ChatContext } from './conversations'

export type ChatWorkspace = 'PERSONAL' | 'CREATOR' | 'OWNER'
export function workspaceOf(route: Pick<RouteLocationNormalizedLoaded, 'meta'>): ChatWorkspace {
  return route.meta.ownerWorkspace ? 'OWNER' : route.meta.creatorWorkspace ? 'CREATOR' : 'PERSONAL'
}
export function workspacePath(workspace: ChatWorkspace, path: string) {
  return (workspace === 'OWNER' ? '/owner' : workspace === 'CREATOR' ? '/creator' : '') + path
}
export function chatRequest<T>(workspace: ChatWorkspace, path: string, body?: unknown) {
  return request<T>(path, {
    headers: { 'X-Chat-Workspace': workspace },
    method: body === undefined ? 'GET' : 'POST',
    body: body === undefined ? undefined : JSON.stringify(body),
  })
}
export async function contactLocation(
  workspace: ChatWorkspace,
  type: 'USER' | ChatContext['type'],
  id: number,
) {
  const chat = await chatRequest<Conversation>(workspace, '/api/conversations', {
    contextType: type,
    contextId: id,
  })
  return {
    path: workspacePath(workspace, '/messages'),
    query: { conversation: chat.id },
  }
}
export interface OutgoingMessage {
  requestId: string
  conversationId: number
  body: string
  status: 'sending' | 'unconfirmed'
  error: string
}
const sessions = new Map<string, ReturnType<typeof newSession>>()
function newSession() {
  return reactive({
    drafts: {} as Record<number, string>,
    outgoing: [] as OutgoingMessage[],
  })
}
watch(
  () => user.value?.id,
  () => sessions.clear(),
  { flush: 'sync' },
)
export function chatSession(workspace: ChatWorkspace) {
  const key = JSON.stringify([user.value?.id, workspace === 'OWNER' ? 'OWNER' : 'PERSONAL'])
  if (!sessions.has(key)) sessions.set(key, newSession())
  return sessions.get(key)!
}
