import { expect } from '@playwright/test'

/** 只记录连接次数、工作区与认证结果，不保留帧内容或登录凭证。 */
export function observeConversationAuth(page, report) {
  let attempts = 0
  let latest
  page.on('websocket', socket => {
    if (new URL(socket.url()).pathname !== '/ws/conversations') return
    const state = { workspace: '', ready: false }
    latest = state
    attempts++
    socket.on('socketerror', () => report('咨询连接异常'))
    socket.on('framesent', ({ payload }) => {
      if (state.workspace) return
      try {
        const { type, workspace } = JSON.parse(String(payload))
        if (type === 'AUTH' && ['PERSONAL', 'OWNER', 'CREATOR'].includes(workspace))
          state.workspace = workspace
      } catch { report('无法解析咨询认证请求') }
    })
    socket.on('framereceived', ({ payload }) => {
      if (state.ready) return
      try {
        const { code, data } = JSON.parse(String(payload))
        if (code === 0 && data?.type === 'AUTHENTICATED') state.ready = true
      } catch { report('无法解析咨询认证结果') }
    })
  })
  return () => {
    const before = attempts
    return async (workspace = 'PERSONAL') => {
      await expect.poll(() => attempts > before && latest?.ready, {
        message: '咨询连接在导航后完成认证', timeout: 10000,
      }).toBe(true)
      expect(attempts - before, '同一次完整导航只建立一条咨询连接').toBe(1)
      expect(latest.workspace, '咨询连接与当前页面身份一致').toBe(workspace)
    }
  }
}
