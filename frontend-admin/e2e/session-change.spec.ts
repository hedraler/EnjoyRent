import { test, expect } from '@playwright/test'

const key = 'enjoy-rent.admin.tokens'
const pagePath = '/overview'
const login = (id: number, sid: string) => ({
  user: { id, username: 'account' + id, roles: ['ADMIN'] },
  accessToken: 'token-' + id,
  refreshToken: sid + '.sample',
})

for (const nextId of [42, 43]) {
  test('跨标签登录变更后先核验再读取受保护数据 · ' + nextId, async ({ page }) => {
    await page.addInitScript(({ key, data }) => localStorage.setItem(key, JSON.stringify(data)),
      { key, data: login(42, 'first') })
    let second = false, identities = 0, businessAfterChange = 0
    let release!: () => void
    const waiting = new Promise<void>(resolve => { release = resolve })
    await page.route('**/api/**', async route => {
      const path = new URL(route.request().url()).pathname
      const success = (data: unknown) => route.fulfill({ json: { code: 0, data } })
      if (path === '/api/me') {
        identities++
        if (second) {
          await waiting
          return route.fulfill({ status: 503, json: { code: 503, message: '暂时无法核验' } })
        }
        return success(login(42, 'first').user)
      }
      if (path === '/api/me/unread-counts') return success({ messages: 0, notifications: 0 })
      if (second) businessAfterChange++
      if (path === '/api/admin/overview') return success({
        asOf: '2026-12-01T00:00:00Z', owners: 2, housing: 3, properties: 0, creators: 0,
        bookingReviews: 0, intentReviews: 0, rewardDisputes: 0, openCases: 0, accounts: 8,
        published: 5, publicPosts: 10, activeCooperations: 0, bookings: 1, contracts: 0, waitingRewards: 0,
      })
      return success({ items: [], page: 1, size: 10, total: 0 })
    })
    await page.goto(pagePath)
    const view = page.locator('.queue-summary')
    await expect(view).toBeVisible()
    second = true
    try {
      await page.evaluate(({ key, data }) => {
        localStorage.setItem(key, JSON.stringify(data))
        dispatchEvent(new StorageEvent('storage', { key }))
      }, { key, data: login(nextId, 'second') })
      await expect.poll(() => identities, { timeout: 3000 }).toBe(2)
      await expect(view).toHaveCount(0)
      expect(businessAfterChange).toBe(0)
    } finally { release() }
    await expect(page.getByRole('alert')).toContainText('暂时无法确认登录状态')
    await expect(page).toHaveURL(pagePath)
    await expect(view).toHaveCount(0)
    expect(businessAfterChange).toBe(0)
  })
}

// 使用同一浏览器上下文的第二个真实标签页，覆盖首次导航还未完成的窗口。
for (const status of [200, 401, 503]) {
  test('首次核验期间换登录，旧会话迟到的 ' + status + ' 不应覆盖新登录', async ({ context, page }) => {
    const nextId = status === 401 ? 42 : 43
    const first = { ...login(42, 'first'), accessToken: 'first-access' }
    const next = { ...login(nextId, 'second'), accessToken: 'second-access' }
    const other = await context.newPage()
    await other.route('**/__switch', route => route.fulfill({ contentType: 'text/html', body: '<html></html>' }))
    await other.goto('/__switch')
    const change = async (data: typeof first) => other.evaluate(({ key, data }) =>
      localStorage.setItem(key, JSON.stringify(data)), { key, data })
    await change(first)
    const checks: string[] = [], early: string[] = [], writes: string[] = []
    let release!: () => void
    const blocked = new Promise<void>(resolve => { release = resolve })
    let confirmed = false
    await page.route('**/api/**', async route => {
      const req = route.request()
      const path = new URL(req.url()).pathname
      const auth = req.headers().authorization
      const success = (data: unknown) => route.fulfill({ json: { code: 0, data } })
      if (req.method() !== 'GET') writes.push(path)
      if (path === '/api/me') {
        checks.push(auth)
        if (auth === 'Bearer first-access') {
          await blocked
          if (status === 200) return success(first.user)
          return route.fulfill({ status, json: { code: status, message: '旧会话请求' } })
        }
        confirmed = auth === 'Bearer second-access'
        return success(next.user)
      }
      if (!confirmed || auth !== 'Bearer second-access') early.push(path)
      if (path === '/api/admin/overview') return success({
        asOf: '2026-12-01T00:00:00Z', owners: 2, housing: 3, properties: 0, creators: 0,
        bookingReviews: 0, intentReviews: 0, rewardDisputes: 0, openCases: 0, accounts: 8,
        published: 5, publicPosts: 10, activeCooperations: 0, bookings: 1, contracts: 0, waitingRewards: 0,
      })
      return success({ items: [], page: 1, size: 10, total: 0 })
    })
    try {
      await page.goto(pagePath)
      await expect.poll(() => checks).toEqual(['Bearer first-access'])
      await change(next)
      await expect.poll(() => checks, { timeout: 3200 }).toEqual(['Bearer first-access', 'Bearer second-access'])
    } finally { release() }
    await expect(page.locator('.queue-summary')).toBeVisible()
    await expect(page).toHaveURL(pagePath)
    await expect(page.getByRole('alert')).toHaveCount(0)
    expect(await other.evaluate(key => JSON.parse(localStorage.getItem(key)!).accessToken, key)).toBe('second-access')
    expect(writes).toEqual([])
    expect(early).toEqual([])
    expect(checks).toHaveLength(2)
  })
}

// 验证 /me 已成功、受保护组件的代码还在下载时，浏览器切换账号或退出。
for (const action of ['切换账号', '退出']) {
  test('页面模块加载期间' + action + '，不能使用旧核验结果', async ({ page, context }) => {
    const other = await context.newPage()
    await other.route('**/__storage', route => route.fulfill({ contentType: 'text/html', body: '<html></html>' }))
    await other.goto('/__storage')
    await other.evaluate(({ key, data }) => localStorage.setItem(key, JSON.stringify(data)),
      { key, data: login(42, 'first') })
    let release!: () => void
    const loaded = new Promise<void>(resolve => { release = resolve })
    let requested = false
    const checks: string[] = [], business: string[] = []
    await page.route('**/assets/OverviewPage-*.js', async route => {
      requested = true
      await loaded
      await route.continue()
    })
    await page.route('**/api/**', async route => {
      const req = route.request()
      if (new URL(req.url()).pathname === '/api/me') {
        const bearer = req.headers().authorization
        checks.push(bearer)
        if (bearer === 'Bearer token-42')
          return route.fulfill({ json: { code: 0, data: login(42, 'first').user } })
        return route.fulfill({ status: 403, json: { code: 403, message: '无权访问' } })
      }
      business.push(new URL(req.url()).pathname)
      return route.fulfill({ status: 503, json: { code: 503 } })
    })
    try {
      await page.goto(pagePath, { waitUntil: 'domcontentloaded' })
      await expect.poll(() => requested).toBe(true)
      expect(checks).toEqual(['Bearer token-42'])
      await other.evaluate(({ key, data }) => {
        if (data) localStorage.setItem(key, JSON.stringify(data))
        else localStorage.removeItem(key)
      }, { key, data: action === '退出' ? null : login(43, 'next') })
    } finally { release() }
    if (action === '退出') {
      await expect(page).toHaveURL(/\/login\?redirect=/)
      expect(new URL(page.url()).searchParams.get('redirect')).toBe(pagePath)
      expect(checks).toEqual(['Bearer token-42'])
    } else {
      await expect(page.getByRole('alert')).toContainText('当前账号没有权限')
      await expect(page).toHaveURL(pagePath)
      expect(checks).toEqual(['Bearer token-42', 'Bearer token-43'])
    }
    expect(business).toEqual([])
    await expect(page.locator('.queue-summary')).toHaveCount(0)
  })
}
