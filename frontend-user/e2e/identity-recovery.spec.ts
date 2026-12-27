import { test, expect } from '@playwright/test'
import { mockConversationSocket } from './conversation-fixture'

for (const status of [503, 403, 0, 401]) {
  test('用户端身份查询 ' + status + ' 不挂载未核验的订单，区分重试与重新登录', async ({ page }) => {
    const user = { id: 42, username: 'tenant', roles: ['TENANT'] }
    await mockConversationSocket(page, user.id)
    await page.addInitScript(user => localStorage.setItem('enjoy-rent.tokens', JSON.stringify({
      user, accessToken: 'a', refreshToken: 'r.sample',
    })), user)
    let first = true, business = 0, me = 0
    await page.route('**/api/**', async route => {
      const path = new URL(route.request().url()).pathname
      const success = (data: unknown) => route.fulfill({ json: { code: 0, data } })
      if (path === '/api/me') {
        me++
        if (!first) return success(user)
        first = false
        if (status === 0) return route.abort()
        return route.fulfill({ status, json: { code: status, message: '模拟身份查询失败' } })
      }
      if (path === '/api/auth/refresh') return route.fulfill({ status: 401, json: { code: 401 } })
      if (path === '/api/me/unread-counts') return success({ messages: 0, notifications: 0 })
      business++
      return success({ page: 1, total: 0, size: 10, items: [] })
    })
    await page.goto('/orders?kind=bookings')
    if (status === 401) {
      await expect(page).toHaveURL(/\/login\?redirect=/)
      expect(await page.evaluate(() => localStorage.getItem('enjoy-rent.tokens'))).toBeNull()
      return
    }
    await expect(page.getByRole('alert')).toContainText(status === 403 ? '没有权限' : '暂时无法确认登录状态')
    expect(business).toBe(0)
    expect(me).toBe(1)
    await expect(page).toHaveURL('/orders?kind=bookings')
    await expect(page.locator('input[type="password"]')).toHaveCount(0)
    await page.getByRole('button', { name: '重新验证' }).click()
    await expect.poll(() => business).toBeGreaterThan(0)
    await expect(page).toHaveURL('/orders?kind=bookings')
    expect(me).toBe(2)
  })
}
