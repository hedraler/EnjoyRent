import { reactive } from 'vue'
import { user } from './api'
import { chatRequest, type ChatWorkspace } from './chat-workspace'
let activeWorkspace: ChatWorkspace = 'PERSONAL'
export function unreadWorkspace(workspace: ChatWorkspace) {
  if (workspace !== activeWorkspace) {
    generation++
    unread.notifications = 0
    if ((workspace === 'OWNER') !== (activeWorkspace === 'OWNER')) unread.messages = 0
  }
  activeWorkspace = workspace
}
export const unread = reactive({ notifications: 0, messages: 0 })
let generation = 0
let ownerId: number | undefined
/** 失败时不伪造计数，也不阻止主体页面。 */
export async function refreshUnread() {
  const current = ++generation,
    id = user.value?.id
  if (id !== ownerId) {
    unread.notifications = 0
    unread.messages = 0
    ownerId = id
  }
  if (!id) {
    unread.notifications = 0
    unread.messages = 0
    return
  }
  try {
    const value = await chatRequest<{ notifications: number; messages: number }>(
      activeWorkspace,
      '/api/me/unread-counts',
    )
    if (current === generation && user.value?.id === id && value) {
      unread.notifications = value.notifications
      unread.messages = value.messages
    }
  } catch {
    /* 下次进入页面重新查询。 */
  }
}
/** 只在后端确认本人参与的会话后刷新角标。 */
export async function readConversation(id: number, workspace: ChatWorkspace = activeWorkspace, throughMessageId?: number) {
  try {
    await chatRequest(workspace, `/api/me/conversations/${id}/read`, { throughMessageId })
    await refreshUnread()
  } catch {
    /* 不干扰发送和草稿。 */
  }
}
