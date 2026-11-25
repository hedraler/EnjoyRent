import { test, expect, type Page } from '@playwright/test'
import { existsSync, readFileSync } from 'node:fs'
const png = Buffer.from(
  'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=',
  'base64',
)
const time = '2026-11-24T08:00:00Z'
const photo = '../.local/home-a-photo.jpg'
const ordinary = {
  id: 50,
  authorUserId: 42,
  title: '把日常写进生活里',
  body: '租住的日子也有值得记录的小事，窗边的阳光和楼下的花店都很温柔。'.repeat(40),
  photoFileIds: [] as number[],
  cooperationId: null,
  propertyId: null,
  unitId: null,
  cardActive: false,
  province: '浙江省',
  city: '杭州市',
  district: '西湖区',
  status: 'PUBLIC',
  version: 0,
  createdAt: time,
}
const promos = Array.from({ length: 13 }, (_, index) => ({
  ...ordinary,
  id: index + 1,
  title: `阳光里的家 ${index + 1}`,
  photoFileIds: [11],
  cooperationId: 3,
  unitId: 71,
  propertyId: index < 2 ? 7 : 8,
  cardActive: true,
  rentalMode: 'WHOLE',
  monthlyRentFen: 320000,
}))
const viewer = { id: 42, username: '小林同学', roles: ['TENANT', 'CREATOR'] }
const tokens = (id: number) => ({
  accessToken: `access-${id}`,
  refreshToken: `refresh-${id}`,
  user: { ...viewer, id },
})

async function fixture(page: Page, { login = false, location = false } = {}) {
  const queries: URL[] = [],
    writes: { path: string; body: any; method: string }[] = []
  const postReads = new Map<string, Set<number>>(),
    homeReads = new Map<string, Set<number>>()
  let failed = false
  if (login)
    await page.addInitScript(
      (data) => localStorage.setItem('enjoy-rent.tokens', JSON.stringify(data)),
      tokens(42),
    )
  await page.route('**/api/**', (route) => {
    const req = route.request(),
      url = new URL(req.url()),
      path = url.pathname,
      account = req.headers().authorization ?? 'anonymous'
    const send = (data: unknown, status = 200) =>
      route.fulfill({
        status,
        json: { code: status === 200 ? 0 : status, message: status === 200 ? '成功' : '暂时不可用', data },
      })
    if (req.method() === 'GET') queries.push(url)
    else
      writes.push({
        path,
        body: req.postData() && req.headers()['content-type']?.includes('json') ? req.postDataJSON() : null,
        method: req.method(),
      })
    if (path.includes('/files/') && path.endsWith('/content'))
      return route.fulfill({
        contentType: existsSync(photo) ? 'image/jpeg' : 'image/png',
        body: existsSync(photo) ? readFileSync(photo) : png,
      })
    if (path === '/api/files') return send({ id: 55 })
    if (path === '/api/me') return send({ ...viewer, id: account.includes('99') ? 99 : 42 })
    if (path === '/api/me/unread-counts') return send({ notifications: 0, messages: 0 })
    if (path === '/api/discovery/location/status') return send({ enabled: location })
    if (path === '/api/discovery/location')
      return send({ province: '浙江省', city: '杭州市', district: '西湖区' })
    if (path.endsWith('/view')) {
      const map = path.startsWith('/api/posts/') ? postReads : homeReads
      const ids = map.get(account) ?? new Set<number>()
      ids.add(Number(path.split('/')[3]))
      map.set(account, ids)
      return send(null)
    }
    if (path === '/api/posts' && req.method() === 'POST') return send(ordinary)
    if (path === '/api/posts')
      return send({
        items: [
          ordinary,
          { ...ordinary, id: 51, title: '窗边的周末', photoFileIds: [11] },
          ...promos.slice(0, 10),
        ],
        page: 1,
        size: 12,
        total: 12,
      })
    if (path === '/api/discovery/posts') {
      if (url.searchParams.get('q') === '重试' && !failed) {
        failed = true
        return send(null, 503)
      }
      const number = Number(url.searchParams.get('page') || 1)
      const items =
        url.searchParams.get('q') === '不存在'
          ? []
          : promos.slice((number - 1) * 12, number * 12).map((p) => ({
              ...p,
              postViewed: postReads.get(account)?.has(p.id) ?? false,
              propertyViewed: homeReads.get(account)?.has(p.propertyId) ?? false,
            }))
      return send({ items, page: number, size: 12, total: items.length ? 13 : 0 })
    }
    if (/^\/api\/posts\/\d+$/.test(path))
      return send(promos.find((p) => p.id === Number(path.split('/').at(-1))) ?? ordinary)
    if (/^\/api\/properties\/\d+$/.test(path))
      return send({
        id: Number(path.split('/').at(-1)),
        title: '阳光里的家',
        city: '杭州市',
        district: '西湖区',
        community: '向阳里',
        rentalMode: 'WHOLE',
        description: '安静舒适',
        photoFileIds: [11],
        units: [],
      })
    if (path.endsWith('/availability')) return send([])
    if (path === '/api/cooperations')
      return send({
        items: [
          { id: 3, unitId: 71, creatorUserId: 42, status: 'ACTIVE', expiresAt: '2099-12-01T00:00:00Z' },
        ],
        page: 1,
        size: 100,
        total: 1,
      })
    return send(null)
  })
  return { queries, writes }
}
const card = (page: Page, n = 1) =>
  page.getByRole('button', { name: `阅读帖子：阳光里的家 ${n}`, exact: true })
async function ready(page: Page) {
  await expect(page.locator('.post-tile')).toHaveCount(12)
}

test('迟到的定位结果不能覆盖手动地区，定位超时及供应商错误可回退', async ({ page }) => {
  await fixture(page, { location: true })
  await page.addInitScript(() => {
    Object.defineProperty(navigator, 'geolocation', {
      configurable: true,
      value: {
        getCurrentPosition(ok: (position: unknown) => void) {
          ;(window as any).finishPosition = () =>
            ok({ coords: { latitude: 30, longitude: 120, accuracy: 100 } })
        },
      },
    })
  })
  await page.goto('/find')
  await expect.poll(() => page.evaluate(() => typeof (window as any).finishPosition)).toBe('function')
  await page.getByLabel('城市', { exact: true }).fill('苏州市')
  await page.getByRole('button', { name: '应用筛选' }).click()
  await page.evaluate(() => (window as any).finishPosition())
  await expect(page.getByRole('button', { name: '移除城市条件：苏州市' })).toBeVisible()
  await expect(page.getByLabel('城市', { exact: true })).toHaveValue('苏州市')
  await page.evaluate(() => {
    Object.defineProperty(navigator, 'geolocation', {
      configurable: true,
      value: { getCurrentPosition: (_ok: unknown, fail: (e: unknown) => void) => fail({ code: 3 }) },
    })
  })
  await page.getByRole('button', { name: '使用当前位置' }).click()
  await expect(page.getByText('定位超时，请重试或手动填写省市区。')).toBeVisible()
  await page.evaluate(() => {
    Object.defineProperty(navigator, 'geolocation', {
      configurable: true,
      value: {
        getCurrentPosition: (ok: (e: unknown) => void) =>
          ok({ coords: { latitude: 30, longitude: 120, accuracy: 100 } }),
      },
    })
  })
  await page.route('**/api/discovery/location', (route) =>
    route.fulfill({
      status: 503,
      json: { code: 503, message: '地图服务暂不可用，请手动填写省市区。', data: null },
    }),
  )
  await page.getByRole('button', { name: '使用当前位置' }).click()
  await expect(page.getByText('地图服务暂不可用，请手动填写省市区。')).toBeVisible()
  await expect(page.getByLabel('城市', { exact: true })).toHaveValue('苏州市')
})

test('首页区分用户帖和推广帖，文字卡真实截断且省市区标签位于底部', async ({ page }) => {
  await fixture(page)
  await page.goto('/')
  const text = page.getByRole('button', { name: `阅读帖子：${ordinary.title}` })
  await expect(text.locator('img')).toHaveCount(0)
  await expect(text).toContainText('用户帖')
  await expect(text.locator('.post-region')).toHaveText('浙江省杭州市西湖区')
  expect(await text.locator('.post-tile-excerpt').evaluate((el) => el.scrollHeight > el.clientHeight)).toBe(
    true,
  )
  await expect(card(page)).toContainText('推广帖')
  await expect(card(page).locator('img')).toHaveAttribute('src', '/api/files/11/content')
  const body = await text.locator('.post-tile-excerpt').boundingBox(),
    badge = await text.locator('.post-region').boundingBox()
  expect(badge!.y).toBeGreaterThan(body!.y + body!.height)
  await page.screenshot({ path: '../docs/designs/enjoy-rent-home-post-types-desktop.png' })
})

test('定位成功默认按当前城市，筛选及翻页沿用已应用条件', async ({ page, context }) => {
  await context.grantPermissions(['geolocation'])
  await context.setGeolocation({ latitude: 30.27, longitude: 120.15, accuracy: 100 })
  const api = await fixture(page, { location: true })
  await page.goto('/find')
  await expect(page.getByLabel('城市', { exact: true })).toHaveValue('杭州市')
  await expect(page.getByRole('button', { name: '移除城市条件：杭州市' })).toBeVisible()
  await page.getByLabel('区县', { exact: true }).fill('西湖区')
  await page.getByRole('combobox', { name: '租赁方式', exact: true }).selectOption('WHOLE')
  await page.getByLabel('最低月租（元）', { exact: true }).fill('2000.50')
  await page.getByRole('button', { name: '应用筛选' }).click()
  await expect
    .poll(() =>
      api.queries
        .filter((q) => q.pathname === '/api/discovery/posts')
        .at(-1)
        ?.searchParams.get('minRentFen'),
    )
    .toBe('200050')
  await page.getByRole('button', { name: '下一页', exact: true }).click()
  await expect(page.locator('.post-tile')).toHaveCount(1)
  expect(
    Object.fromEntries(api.queries.filter((q) => q.pathname === '/api/discovery/posts').at(-1)!.searchParams),
  ).toMatchObject({
    city: '杭州市',
    district: '西湖区',
    province: '浙江省',
    rentalMode: 'WHOLE',
    page: '2',
    minRentFen: '200050',
  })
})

test('定位拒绝和服务未配置均保留手动筛选', async ({ page }) => {
  await fixture(page, { location: true })
  await page.addInitScript(() =>
    Object.defineProperty(navigator, 'geolocation', {
      value: {
        getCurrentPosition: (_ok: unknown, fail: (error: { code: number }) => void) => fail({ code: 1 }),
      },
    }),
  )
  await page.goto('/find')
  await expect(page.getByText('定位权限未开启，请手动填写省市区。')).toBeVisible()
  await page.getByLabel('城市', { exact: true }).fill('上海市')
  await page.getByRole('button', { name: '应用筛选' }).click()
  await expect(page.getByRole('button', { name: '移除城市条件：上海市' })).toBeVisible()
  await page.route('**/api/discovery/location/status', (route) =>
    route.fulfill({ json: { code: 0, message: '', data: { enabled: false } } }),
  )
  await page.getByRole('button', { name: '使用当前位置' }).click()
  await expect(page.getByText('自动定位尚未配置，请手动填写省市区。')).toBeVisible()
  await expect(page.getByLabel('城市', { exact: true })).toHaveValue('上海市')
})

test('文字搜索失败只重试原条件，空结果可以清除，桌面侧栏和搜索保持固定', async ({ page }) => {
  const api = await fixture(page)
  await page.goto('/find')
  await ready(page)
  await page.getByLabel('帖子关键词').fill('重试')
  await page.getByRole('button', { name: '搜索房源', exact: true }).click()
  await expect(page.getByRole('alert')).toContainText('暂时不可用')
  await page.getByLabel('帖子关键词').fill('未提交')
  await page.getByRole('button', { name: '重新加载', exact: true }).click()
  await ready(page)
  expect(
    api.queries
      .filter((q) => q.pathname === '/api/discovery/posts')
      .at(-1)!
      .searchParams.get('q'),
  ).toBe('重试')
  const header = page.locator('.discovery-top'),
    sidebar = page.locator('.discovery-sidebar')
  const before = [await header.boundingBox(), await sidebar.boundingBox()]
  await page.getByRole('region', { name: '推荐内容', exact: true }).evaluate((el) => {
    el.scrollTop = 550
  })
  expect([await header.boundingBox(), await sidebar.boundingBox()]).toEqual(before)
  await page.getByLabel('帖子关键词').fill('不存在')
  await page.getByRole('button', { name: '搜索房源', exact: true }).click()
  await expect(page.getByRole('heading', { name: '没有符合条件的推广帖' })).toBeVisible()
  await page.getByRole('button', { name: '清除搜索条件' }).click()
  await ready(page)
  await page.setViewportSize({ width: 1280, height: 800 })
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
})

test('帖子阅读呈现下沉灰层，实际房源阅读才显示同房徽标，退出账号隔离历史', async ({ page }) => {
  const api = await fixture(page, { login: true })
  await page.goto('/find?city=杭州市')
  await ready(page)
  await card(page).click()
  await expect(page.getByRole('dialog').getByRole('heading', { name: promos[0]!.title })).toBeVisible()
  await page.getByRole('button', { name: '关闭帖子详情' }).click()
  await expect(card(page)).toHaveClass(/post-tile-viewed/)
  await expect(page.getByText('浏览过此房', { exact: true })).toHaveCount(0)
  expect(api.writes.some((w) => w.path.endsWith('/touch'))).toBe(false)
  expect(await card(page).evaluate((el) => getComputedStyle(el, '::after').backgroundColor)).toContain('0.14')
  await page.goto('/homes/7')
  await expect(page.getByRole('heading', { name: '关于这个家' })).toBeVisible()
  await page.goto('/find?city=杭州市')
  await ready(page)
  await expect(card(page).getByText('浏览过此房')).toBeVisible()
  await expect(card(page, 2).getByText('浏览过此房')).toBeVisible()
  await expect(card(page, 2)).not.toHaveClass(/post-tile-viewed/)
  await page.screenshot({ path: '../docs/designs/enjoy-rent-find-promotions-desktop.png' })
  await page.evaluate((data) => {
    localStorage.setItem('enjoy-rent.tokens', JSON.stringify(data))
    dispatchEvent(new StorageEvent('storage', { key: 'enjoy-rent.tokens' }))
  }, tokens(99))
  await expect(card(page)).not.toHaveClass(/post-tile-viewed/)
  await expect(page.getByText('浏览过此房', { exact: true })).toHaveCount(0)
  expect(api.writes.filter((w) => w.path === '/api/posts/1/view')).toHaveLength(1)
})

test('普通帖子可以无图发布并提交地区，推广帖子未传图片时禁止发布', async ({ page }) => {
  const api = await fixture(page, { login: true })
  await page.goto('/posts/new')
  await page.getByLabel('标题', { exact: true }).fill('测试文字帖')
  await page.getByLabel('分享内容', { exact: true }).fill('记录生活')
  await page.getByLabel('省份', { exact: true }).fill('浙江省')
  await page.getByRole('main').getByLabel('城市', { exact: true }).fill('杭州市')
  await page.getByLabel('区县', { exact: true }).fill('西湖区')
  await page.getByRole('button', { name: '发布帖子', exact: true }).click()
  await expect(page).toHaveURL('/posts/50')
  expect(api.writes.find((w) => w.path === '/api/posts')!.body).toMatchObject({
    province: '浙江省',
    city: '杭州市',
    district: '西湖区',
    photoFileIds: [],
    cooperationId: null,
  })
  await page.goto('/posts/new')
  await page.getByLabel('标题', { exact: true }).fill('测试推广帖')
  await page.getByLabel('分享内容', { exact: true }).fill('房源体验')
  await page.getByLabel('关联推广房源').selectOption('3')
  await expect(page.getByRole('button', { name: '发布帖子', exact: true })).toBeDisabled()
  await page
    .getByLabel('公开帖子图片')
    .setInputFiles({ name: 'post.png', mimeType: 'image/png', buffer: png })
  await expect(page.getByRole('button', { name: '发布帖子', exact: true })).toBeEnabled()
})
