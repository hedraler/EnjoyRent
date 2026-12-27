import { expect, test } from '@playwright/test'
import { mockConversationSocket } from './conversation-fixture'

test('站内 AI 找房的未发内容仅在本标签恢复，其他标签切换账号或退出即清除', async ({ page, context }) => {
  const tokens = (id: number) => ({
    accessToken: 'a' + id, refreshToken: `10000000-0000-4000-8000-${String(id).padStart(12, '0')}.${'r'.repeat(43)}`,
    user: { id, username: 'tenant' + id, roles: ['TENANT'] },
  })
  await mockConversationSocket(context, 42)
  let runs = 0
  await context.route('**/api/**', route => {
    const path = new URL(route.request().url()).pathname
    const success = (data: unknown) => route.fulfill({ json: { code: 0, data } })
    if (path === '/api/me') return success(tokens(route.request().headers().authorization?.endsWith('43') ? 43 : 42).user)
    if (path === '/api/me/unread-counts') return success({ messages: 0, notifications: 0 })
    if (path === '/api/agent/v1/health') return route.fulfill({ json: { parser: 'local', mode: 'enjoyrent' } })
    if (path.endsWith('/runs')) runs++
    return success({ items: [], page: 1, size: 12, total: 0 })
  })
  await page.goto('/login')
  await page.evaluate(t => localStorage.setItem('enjoy-rent.tokens', JSON.stringify(t)), tokens(42))
  await page.goto('/agent')
  const field = page.getByRole('textbox', { name: '找房条件' })
  const saved = () => page.evaluate(() => Object.keys(sessionStorage).filter(k => k.startsWith('ra:unsent:')))
  await field.fill('账号甲自用合成草稿')
  await page.reload()
  await expect(field).toHaveValue('账号甲自用合成草稿')
  await expect(page).toHaveTitle(/AI 找房/)
  expect((await saved()).length).toBe(1)
  const another = await context.newPage()
  await another.goto('/agent')
  const other = another.getByRole('textbox', { name: '找房条件' })
  await expect(other).toBeEnabled()
  await expect(other).toHaveValue('')
  await another.evaluate(t => localStorage.setItem('enjoy-rent.tokens', JSON.stringify(t)), tokens(43))
  await expect(field).toHaveValue('')
  await expect.poll(saved).toEqual([])
  await field.fill('账号乙自用合成草稿')
  await another.evaluate(() => localStorage.removeItem('enjoy-rent.tokens'))
  await expect(page).toHaveURL(/\/login\?redirect=/)
  expect(await saved()).toEqual([])
  expect(runs).toBe(0)
  await another.close()
})

test('离开网站期间在另一标签续期可继续编辑，同号重新登录不读旧草稿', async ({ page, context }) => {
  const user = { id: 42, username: 'tenant42', roles: ['TENANT'] }
  const login = (id: number, secret: string) => ({
    user, accessToken: 'synthetic-access', refreshToken: `10000000-0000-4000-8000-00000000000${id}.${secret.repeat(43)}`,
  })
  let runs = 0
  await mockConversationSocket(context, 42)
  await context.route('**/api/**', route => {
    const path = new URL(route.request().url()).pathname
    if (path === '/api/agent/v1/health') return route.fulfill({ json: { parser: 'local', mode: 'enjoyrent' } })
    if (path.endsWith('/runs')) runs++
    const data = path === '/api/me' ? user : { items: [], total: 0, page: 1, size: 12, notifications: 0, messages: 0 }
    return route.fulfill({ json: { code: 0, data } })
  })
  const another = await context.newPage()
  await another.goto('/login')
  const replace = (id: number, secret: string) =>
    another.evaluate(t => localStorage.setItem('enjoy-rent.tokens', JSON.stringify(t)), login(id, secret))
  await replace(1, 'r')
  await page.goto('/agent')
  const field = page.getByRole('textbox', { name: '找房条件' })
  await field.fill('测试同号重登的合成草稿')
  const restored = () => page.evaluate(() => JSON.stringify(sessionStorage))
  expect(await restored()).not.toContain('r'.repeat(43))
  expect(await restored()).not.toContain('synthetic-access')
  await page.goto('about:blank')
  await replace(1, 's')
  await page.goto('/agent')
  await expect(field).toHaveValue('测试同号重登的合成草稿')
  await page.goto('about:blank')
  await replace(2, 't')
  await page.goto('/agent')
  await expect(field).toBeEnabled()
  await expect(field).toHaveValue('')
  expect(await restored()).not.toContain('测试同号重登的合成草稿')
  expect(runs).toBe(0)
  await another.close()
})
