import { test, expect, type Page } from '@playwright/test'

const user = { id: 8, username: 'reviewer', roles: ['ADMIN'] }
const overview = {
  asOf: '2026-12-01T00:00:00Z', owners: 2, housing: 3, properties: 0, creators: 0,
  bookingReviews: 0, intentReviews: 0, rewardDisputes: 0, openCases: 0, accounts: 8,
  published: 5, publicPosts: 10, activeCooperations: 0, bookings: 1, contracts: 0, waitingRewards: 0,
}
async function fixture(page: Page) {
  await page.addInitScript(user => localStorage.setItem('enjoy-rent.admin.tokens', JSON.stringify({
    user, accessToken: 'a', refreshToken: 'login.test',
  })), user)
  const calls: string[] = []
  await page.route('**/api/**', route => {
    const path = new URL(route.request().url()).pathname
    calls.push(path)
    const data = path === '/api/me' ? user : path === '/api/admin/overview' ? overview :
      { items: [], page: 1, size: 10, total: 0 }
    return route.fulfill({ json: { code: 0, data } })
  })
  return calls
}

test('首次核验临时失败时保留目标页，重试成功才读取队列', async ({ page }) => {
  const calls = await fixture(page)
  await page.route('**/api/me', route => route.fulfill({ status: 503, json: { code: 503 } }), { times: 1 })
  await page.goto('/accounts?id=8')
  await expect(page.getByRole('alert')).toContainText('暂时无法确认登录状态')
  expect(calls).toEqual([])
  await expect(page).toHaveURL('/accounts?id=8')
  await page.getByRole('button', { name: '重新验证' }).click()
  await expect(page.getByRole('heading', { name: '用户与角色' })).toBeVisible()
  await expect.poll(() => calls).toEqual(['/api/me', '/api/admin/accounts'])
})

test('统计先完成即可显示，流水故障单独重试', async ({ page }) => {
  const calls = await fixture(page)
  let release!: () => void
  const pause = new Promise<void>(resolve => { release = resolve })
  await page.route('**/api/admin/operation-events?*', async route => {
    await pause
    await route.fulfill({ status: 503, json: { code: 503 } })
  }, { times: 1 })
  try {
    await page.goto('/overview')
    await expect(page.locator('.queue-summary strong')).toHaveText('5')
    await expect(page.locator('.recent-operations')).toContainText('正在加载最近操作')
  } finally { release() }
  await page.getByRole('button', { name: '重试最近操作' }).click()
  await expect(page.locator('.recent-operations')).toContainText('还没有操作记录')
  expect(calls.filter(v => v === '/api/admin/overview')).toHaveLength(1)
})

test('已验证的管理员切页可以并行读取，权限复核前不展示，复核失败丢弃数据', async ({ page }) => {
  const calls = await fixture(page)
  await page.goto('/accounts')
  await expect(page.getByRole('heading', { name: '用户与角色' })).toBeVisible()
  let release!: () => void
  const pause = new Promise<void>(resolve => { release = resolve })
  await page.route('**/api/me', async route => {
    await pause
    await route.fulfill({ status: 403, json: { code: 403 } })
  }, { times: 1 })
  try {
    await page.getByRole('link', { name: '业务概览' }).click()
    await expect.poll(() => calls.includes('/api/admin/overview')).toBe(true)
    await expect(page.locator('.queue-summary')).toHaveCount(0)
  } finally { release() }
  await expect(page.getByRole('alert')).toContainText('没有权限')
  await expect(page.locator('.queue-summary')).toHaveCount(0)
  await page.getByRole('button', { name: '重新验证' }).click()
  await expect(page.locator('.queue-summary strong')).toHaveText('5')
  expect(calls.filter(v => v === '/api/admin/overview')).toHaveLength(2)
  await page.getByRole('link', { name: '用户与角色' }).click()
  await expect(page.getByRole('heading', { name: '用户与角色' })).toBeVisible()
  expect(calls.filter(v => v === '/api/admin/accounts')).toHaveLength(2)
})
