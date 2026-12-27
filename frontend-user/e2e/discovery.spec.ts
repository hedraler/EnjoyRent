import { test, expect, type Page } from '@playwright/test'
import { mockConversationSocket } from './conversation-fixture'
import { existsSync, readFileSync } from 'node:fs'
const png = Buffer.from(
  'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=',
  'base64',
)
const time = '2026-11-24T08:00:00Z'
// srcset 会按选中的像素密度修正 naturalWidth，1 像素占位图在手机上可能被取整为 0。
const photo = readFileSync('../infra/scripts/database/images/living.jpg')
const ordinary = {
  id: 50,
  authorUserId: 42,
  authorUsername: '小林同学',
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
  title: index === 4 ? '从客厅的窗边可以看见小区花园，'.repeat(5) : `阳光里的家 ${index + 1}`,
  photoFileIds: [11],
  cooperationId: 3,
  unitId: 71,
  propertyId: index < 2 ? 7 : 8,
  cardActive: true,
  rentalMode: 'WHOLE',
  community: index === 4 ? '湖畔花园'.repeat(12) : '向阳里',
  unitName: index === 4 ? '带独立阳台的南向主卧'.repeat(4) : '南向两居',
  unitArea: 61.75,
  authorUsername: index === 4 ? '记录租住日常'.repeat(5) : ordinary.authorUsername,
  monthlyRentFen: 320000,
}))
const viewer = { id: 42, username: '小林同学', roles: ['TENANT', 'CREATOR'] }
const tokens = (id: number) => ({
  accessToken: `access-${id}`,
  refreshToken: `10000000-0000-4000-8000-${String(id).padStart(12, '0')}.${'r'.repeat(43)}`,
  user: { ...viewer, id },
})

async function fixture(page: Page, { login = false, location = false, distinctCovers = false } = {}) {
  await mockConversationSocket(page, viewer.id)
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
        contentType: 'image/jpeg',
        body: photo,
      })
    if (path === '/api/files') return send({ id: 55 })
    if (path.endsWith('/touch')) return send({ recorded: true })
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
    if (path === '/api/creator/posts' && req.method() === 'POST') return send(promos[0])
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
      if (url.searchParams.get('minRentFen') === '12300' && !failed) {
        failed = true
        return send(null, 503)
      }
      const number = Number(url.searchParams.get('page') || 1)
      const items =
        url.searchParams.get('minRentFen') === '9999900'
          ? []
          : promos.slice((number - 1) * 12, number * 12).map((p) => ({
              ...p,
              photoFileIds: distinctCovers ? [100 + p.id] : p.photoFileIds,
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
    if (path === '/api/properties/7/units/71/posts') {
      const items = promos.filter(p => p.propertyId === 7 && p.unitId === 71).map(p => ({
        id: p.id, title: p.title, excerpt: p.body.slice(0, 160), createdAt: p.createdAt,
        authorUsername: p.authorUsername, coverFileId: p.photoFileIds[0],
      }))
      return send({ items, total: items.length, page: 1, size: 6 })
    }
    if (path === '/api/properties/7/units/71')
      return send({ propertyId: 7, rentalMode: 'WHOLE', city: '杭州市', district: '西湖区', community: '向阳里',
        unit: { id: 71, name: '南向两居', area: 61.75, monthlyRentFen: 320000, details: { photoFileIds: [11] } }, otherRooms: [] })
    if (path.endsWith('/availability')) return send([{ unitId: 71, status: 'AVAILABLE' }])
    if (path === '/api/cooperations')
      return send({
        items: [
          { id: 3, unitId: 71, creatorUserId: 42, status: 'ACTIVE', expiresAt: '2099-12-01T00:00:00Z' },
          { id: 4, unitId: 72, creatorUserId: 42, status: 'PENDING', expiresAt: '2099-12-01T00:00:00Z' },
          { id: 5, unitId: 73, creatorUserId: 99, status: 'ACTIVE', expiresAt: '2099-12-01T00:00:00Z' },
          { id: 6, unitId: 74, creatorUserId: 42, status: 'ACTIVE', expiresAt: '2020-12-01T00:00:00Z' },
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
const unitCard = (page: Page, n = 1) => page.locator('.find-unit').filter({ has: card(page, n) })
const cityPicker = (page: Page) => page.getByRole('button', { name: '选择省份和城市' })
async function ready(page: Page) {
  await expect(page.locator('article.find-unit')).toHaveCount(12)
}

test.describe('找房封面按滚动位置加载', () => {
  test.use({ viewport: { width: 390, height: 844 }, deviceScaleFactor: 1 })

  test('首屏只预取附近封面，完整滚动后每张只下载一次且卡片不跳动', async ({ page }) => {
    const { queries } = await fixture(page, { distinctCovers: true })
    const images = () => queries.filter(query => /^\/api\/files\/1\d\d\/content$/.test(query.pathname))
    await page.goto('/find')
    await ready(page)
    const photos = page.locator('.find-unit-photo')
    const loaded = (index: number) => expect.poll(() =>
      photos.nth(index).evaluate(box => {
        const img = box.querySelector('img')
        return !!img && img.complete && img.naturalWidth > 1 && img.naturalHeight > 1
      }),
    ).toBe(true)
    await loaded(0)
    await loaded(1)
    await page.waitForLoadState('networkidle')
    const start = images()
    expect(start.length).toBeGreaterThanOrEqual(2)
    expect(start.length).toBeLessThanOrEqual(3)
    expect(start.some(url => url.pathname === '/api/files/112/content')).toBe(false)
    await expect(photos.last()).not.toContainText('图片暂不可用')
    const geometry = () => photos.evaluateAll(nodes =>
      nodes.map(node => [node.clientWidth, node.clientHeight, (node as HTMLElement).offsetTop]))
    const initial = await geometry()
    expect(initial.every(([w, h]) => w > 340 && h > 200)).toBe(true)
    // 直接跳到末尾，随后反向滚动，不能只加载从头顺序经过的图片。
    for (let i = 11; i >= 0; i--) {
      await photos.nth(i).scrollIntoViewIfNeeded()
      await loaded(i)
    }
    expect(await geometry()).toEqual(initial)
    expect(images().map(u => u.pathname).sort()).toEqual(
      Array.from({ length: 12 }, (_, i) => '/api/files/' + (101 + i) + '/content'),
    )
    expect(images().every(u => u.search === '?width=384')).toBe(true)
  })

  test('缺少 IntersectionObserver 时仍由浏览器原生延迟加载', async ({ page }) => {
    await page.addInitScript(() => Object.defineProperty(window, 'IntersectionObserver', { value: undefined }))
    await fixture(page, { distinctCovers: true })
    await page.goto('/find')
    await ready(page)
    const photos = page.locator('.find-unit-photo img[loading="lazy"]')
    await expect(photos).toHaveCount(12)
    await photos.last().scrollIntoViewIfNeeded()
    await expect.poll(() => photos.last().evaluate((img: HTMLImageElement) => img.naturalWidth)).toBeGreaterThan(1)
  })
})

for (const density of [1, 2]) {
  test.describe('找房手机图片像素比 ' + density, () => {
    test.use({ viewport: { width: 390, height: 844 }, deviceScaleFactor: density })
    test('按实际展示宽度选择封面，详情仍用原图', async ({ page }) => {
      await fixture(page)
      const loads: string[] = []
      page.on('request', request => {
        const url = new URL(request.url())
        if (url.pathname === '/api/files/11/content') loads.push(url.search)
      })
      await page.goto('/find')
      await ready(page)
      const cover = unitCard(page).locator('.find-unit-photo img')
      const expected = density === 1 ? '?width=384' : '?width=768'
      await expect.poll(() => cover.evaluate((img: HTMLImageElement) => img.currentSrc)).toContain(expected)
      await expect.poll(() => cover.evaluate((img: HTMLImageElement) => img.naturalWidth)).toBeGreaterThan(0)
      expect([...new Set(loads)]).toEqual([expected])
      const size = await cover.boundingBox()
      expect(size?.width).toBeGreaterThan(340)
      expect(size?.width).toBeLessThan(384)
      await unitCard(page).locator('.find-unit-open').click()
      await expect(page.locator('.unit-photo-open img')).toHaveAttribute('src', '/api/files/11/content')
      await expect.poll(() => loads).toContain('')
    })
  })
}

test('缩略图读取失败只回退一次原图，原图不可用则给出占位', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 })
  await fixture(page)
  const attempts: string[] = []
  await page.route('**/api/files/11/content*', route => {
    attempts.push(new URL(route.request().url()).search)
    return route.fulfill({ status: 503, body: 'unavailable' })
  })
  await page.goto('/find')
  await ready(page)
  await expect(unitCard(page).getByText('图片暂不可用')).toBeVisible()
  expect(attempts[0]).toBe('?width=384')
  expect(attempts).toContain('')
  expect(attempts.length).toBeLessThanOrEqual(24)
})
async function revisitFind(page: Page) {
  await page.getByRole('link', { name: '首页', exact: true }).click()
  await expect(page).toHaveURL('/')
  await page.getByRole('link', { name: '找房', exact: true }).click()
  await ready(page)
}
function locationCalls(api: Awaited<ReturnType<typeof fixture>>) {
  return {
    checks: api.queries.filter((url) => url.pathname === '/api/discovery/location/status').length,
    lookups: api.writes.filter((write) => write.path === '/api/discovery/location').length,
  }
}
function lastFindQuery(api: Awaited<ReturnType<typeof fixture>>) {
  const query = api.queries.filter((url) => url.pathname === '/api/discovery/posts').at(-1)
  return Object.fromEntries(query?.searchParams ?? [])
}

for (const kind of ['找房', '帖子搜索'] as const) {
  test(kind + '按核验后的下一页翻页，未知总数时只显示本页数量', async ({ page }) => {
    await fixture(page)
    await page.setViewportSize({ width: 390, height: 844 })
    const find = kind === '找房'
    const calls: number[] = []
    await page.route(find ? '**/api/discovery/posts?**' : '**/api/posts?**', route => {
      const query = new URL(route.request().url()).searchParams
      if (!find && !query.get('q')) {
        expect(query.has('exactTotal')).toBe(false)
        return route.fallback()
      }
      expect(query.get('exactTotal')).toBe('false')
      if (!find) expect(query.get('q')).toBe('阳光')
      const number = Number(query.get('page'))
      calls.push(number)
      const data = {
        items: promos.slice(12 * (number - 1), 12 * number), page: number, size: 12,
        hasNext: number === 1, ...(number === 1 ? {} : { total: 13 }),
      }
      return route.fulfill({ json: { code: 0, data } })
    })
    await page.goto(find ? '/find' : '/')
    if (!find) {
      const input = page.getByRole('searchbox', { name: '帖子关键词' })
      await input.fill('阳光')
      await input.press('Enter')
    }
    const count = page.locator(find ? '.find-count' : '.browse-count')
    await expect(count).toHaveText(find ? '本页 12 篇推广帖' : '本页 12 篇分享')
    await expect(page.locator('.pagination span')).toHaveText('第 1 页')
    await page.locator('.pagination').getByText('下一页').click()
    await expect(count).toHaveText(find ? '共 13 篇推广帖' : '共 13 篇分享')
    await expect(page.locator('.pagination').getByText('下一页')).toBeDisabled()
    await page.locator('.pagination').getByText('上一页').click()
    await expect(count).toContainText('本页 12')
    expect(calls).toEqual([1, 2, 1])
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
  })
}

test('过期找房页码可带原筛选返回首页，越界参数不会打到服务端', async ({ page }) => {
  const api = await fixture(page)
  await page.goto('/find?rentalMode=ROOM&page=3')
  await page.getByRole('button', { name: '返回第一页' }).click()
  await ready(page)
  expect(lastFindQuery(api)).toMatchObject({ page: '1', rentalMode: 'ROOM' })
  await expect(page).toHaveURL('/find?rentalMode=ROOM')
  await page.goto('/find?page=10001')
  await ready(page)
  expect(lastFindQuery(api).page).toBe('1')
})

for (const [query, issue] of [
  ['minRent=1200&maxRent=oops', '最高月租'],
  ['minRent=1000001', '最低月租'],
  ['minRent=3000&maxRent=1500', '最低月租不能大于最高月租'],
  ['maxRent=1500&maxRent=1800', '月租参数重复'],
]) {
  test('异常分享链接可以单独清除月租并保留其余条件 · ' + query, async ({ page }) => {
    const api = await fixture(page)
    const searches = () => api.queries.filter(url => url.pathname === '/api/discovery/posts')
    await page.goto('/find?city=杭州市&rentalMode=ROOM&sort=rentAsc&page=2&' + query)
    await expect(page.getByRole('alert')).toContainText(issue, { timeout: 2000 })
    await expect(page.getByRole('button', { name: '选择月租范围' })).not.toHaveText(/NaN|∞/)
    await expect(page.getByRole('button', { name: '重新加载' })).toHaveCount(0)
    expect(searches()).toHaveLength(0)
    await page.getByLabel('房源排序').selectOption('rentDesc')
    await expect(page).toHaveURL(/sort=rentDesc/)
    await expect(page.getByRole('alert')).toContainText(issue)
    expect(searches()).toHaveLength(0)
    await page.getByRole('button', { name: '清除月租条件' }).click()
    await ready(page)
    expect(searches()).toHaveLength(1)
    expect(lastFindQuery(api)).toMatchObject({ page: '1', rentalMode: 'ROOM', sort: 'rentDesc', city: '杭州市' })
    expect(lastFindQuery(api).minRentFen).toBeUndefined()
    expect(lastFindQuery(api).maxRentFen).toBeUndefined()
    expect(Object.fromEntries(new URL(page.url()).searchParams)).toEqual({
      city: '杭州市', rentalMode: 'ROOM', sort: 'rentDesc',
    })
  })
}

test('无效上限可在弹窗内重填，保留下限和精确到分的值', async ({ page }) => {
  const api = await fixture(page)
  await page.goto('/find?minRent=1200.05&maxRent=oops')
  const rent = page.getByRole('button', { name: '选择月租范围' })
  await expect(rent).toContainText('需修改', { timeout: 2000 })
  await rent.click()
  await expect(page.getByLabel('最低月租（元）', { exact: true })).toHaveValue('1200.05')
  const upper = page.getByLabel('最高月租（元）', { exact: true })
  await expect(upper).toHaveValue('')
  await upper.fill('2e3')
  await page.getByRole('button', { name: '应用筛选' }).click()
  await expect(page.locator('.find-rent-menu [role="alert"]')).toContainText('最高月租')
  expect(api.queries.filter(url => url.pathname === '/api/discovery/posts')).toHaveLength(0)
  await upper.fill('1500.01')
  await page.getByRole('button', { name: '应用筛选' }).click()
  await ready(page)
  await expect(page.getByRole('alert')).toHaveCount(0)
  expect(lastFindQuery(api)).toMatchObject({ minRentFen: '120005', maxRentFen: '150001' })
})

test('再次从侧栏进入找房时，沿用的地区也能随链接复制，只查询一次', async ({ page, context }) => {
  const api = await fixture(page)
  await page.goto('/find?city=杭州市&district=西湖区')
  await ready(page)
  await revisitFind(page)
  await ready(page)
  expect(new URL(page.url()).searchParams.get('city')).toBe('杭州市')
  expect(new URL(page.url()).searchParams.get('district')).toBe('西湖区')
  expect(api.queries.filter(url => url.pathname === '/api/discovery/posts')).toHaveLength(2)
  const tab = await context.newPage()
  const copy = await fixture(tab, { location: true })
  await tab.goto(page.url())
  await ready(tab)
  expect(lastFindQuery(copy)).toMatchObject({ city: '杭州市', district: '西湖区' })
  expect(locationCalls(copy)).toEqual({ checks: 0, lookups: 0 })
  await tab.close()
})

test('普通入口的筛选和页码可以刷新、复制和从详情返回，草稿不会写进链接', async ({ page, context }) => {
  const api = await fixture(page)
  await page.goto('/find')
  await ready(page)
  await page.getByLabel('租赁方式', { exact: true }).selectOption('ROOM')
  await page.getByRole('button', { name: '选择月租范围' }).click()
  await page.getByLabel('最高月租（元）', { exact: true }).fill('1500')
  expect(new URL(page.url()).searchParams.has('maxRent')).toBe(false)
  await page.getByRole('button', { name: '应用筛选' }).click()
  await page.getByLabel('房源排序').selectOption('rentAsc')
  await ready(page)
  const link = page.url()
  expect(Object.fromEntries(new URL(link).searchParams)).toEqual({
    rentalMode: 'ROOM', maxRent: '1500', sort: 'rentAsc',
  })
  await page.reload()
  await ready(page)
  expect(lastFindQuery(api)).toMatchObject({ rentalMode: 'ROOM', maxRentFen: '150000', sort: 'rentAsc' })
  await expect(page).toHaveTitle(/找房/)
  await unitCard(page).locator('.find-unit-open').click()
  await expect(page).toHaveTitle(/房源详情/)
  await page.getByRole('navigation', { name: '面包屑' }).getByRole('link', { name: '找房' }).click()
  await expect(page).toHaveURL(link)
  await page.getByRole('button', { name: '下一页', exact: true }).click()
  await expect(page.locator('article.find-unit')).toHaveCount(1)
  expect(new URL(page.url()).searchParams.get('page')).toBe('2')
  const tab = await context.newPage()
  const copy = await fixture(tab, { location: true })
  await tab.goto(page.url())
  await expect(tab.locator('article.find-unit')).toHaveCount(1)
  expect(lastFindQuery(copy)).toMatchObject({ page: '2', maxRentFen: '150000', rentalMode: 'ROOM' })
  expect(locationCalls(copy)).toEqual({ checks: 0, lookups: 0 })
  await tab.close()
  await page.getByRole('button', { name: '重置', exact: true }).click()
  await ready(page)
  await expect(page).toHaveURL('/find')
  expect(lastFindQuery(api).maxRentFen).toBeUndefined()
})

test('定位服务明确关闭后只提供重新检测，恢复配置后可再次定位', async ({ page }) => {
  const api = await fixture(page)
  await page.goto('/find')
  await expect(page.getByText('自动定位尚未配置，请手动选择省市区。')).toBeVisible()
  await expect(page.getByRole('button', { name: '使用当前位置' })).toHaveCount(0)
  await page.getByLabel('租赁方式', { exact: true }).selectOption('ROOM')
  await ready(page)
  expect(locationCalls(api)).toEqual({ checks: 1, lookups: 0 })
  await page.route('**/api/discovery/location/status', route =>
    route.fulfill({ json: { code: 0, data: { enabled: true } } }))
  await page.getByRole('button', { name: '重新检测定位' }).click()
  await expect(page.getByRole('button', { name: '使用当前位置' })).toBeEnabled()
  expect(locationCalls(api).lookups).toBe(0)
})

test('历史同步挂起不会推迟房东优惠券请求', async ({ page }) => {
  await fixture(page, { login: true })
  let resume!: () => void
  const paused = new Promise<void>(resolve => { resume = resolve })
  await page.route('**/api/properties/7/view', async route => {
    await paused
    await route.fulfill({ status: 503, json: { code: 503 } })
  })
  const history = page.waitForRequest('**/api/properties/7/view')
  const coupons = page.waitForRequest('**/api/properties/7/coupons', { timeout: 5000 })
  try {
    await page.goto('/homes/7?unitId=71')
    await Promise.all([history, coupons])
    await expect(page.getByRole('heading', { name: '南向两居' })).toBeVisible()
  } finally { resume() }
})

test('推广来源挂起与失败时仍能读详情，刷新后用同一个点击号重试再预约', async ({ page }) => {
  await fixture(page, { login: true })
  const ids: string[] = []
  let release!: () => void
  const wait = new Promise<void>(resolve => { release = resolve })
  await page.route('**/api/posts/1/touch', async route => {
    ids.push(route.request().postDataJSON().clickId)
    if (ids.length > 1) return route.fulfill({ json: { code: 0, data: { recorded: true } } })
    await wait
    return route.fulfill({ status: 503, json: { code: 503, message: '模拟来源暂时不可用' } })
  })
  try {
    await page.goto('/find')
    await ready(page)
    await unitCard(page).locator('.find-unit-open').click()
    await expect(page.getByRole('heading', { level: 1, name: '南向两居', exact: true })).toBeVisible()
    await expect(page.getByRole('button', { name: '正在确认预约来源…' })).toBeDisabled()
    expect(ids).toHaveLength(1)
    expect(ids[0]).toMatch(/^[0-9a-f-]{36}$/)
  } finally { release() }
  const retry = page.getByRole('button', { name: '重新确认来源' })
  await expect(retry).toBeVisible()
  await page.reload()
  await expect(retry).toBeVisible()
  expect(ids).toHaveLength(1)
  await retry.click()
  await expect(page.getByRole('link', { name: '预约整套看房' })).toBeVisible()
  expect(ids).toEqual([ids[0], ids[0]])
  expect(await page.evaluate(() => sessionStorage.getItem('enjoy-rent.pending-promotion-clicks'))).toBeNull()
})

test('写帖后可取消站内跳转，浏览器后退也必须明确放弃修改', async ({ page }) => {
  await fixture(page, { login: true })
  await page.goto('/find')
  await ready(page)
  await page.getByRole('link', { name: '发布帖子', exact: true }).click()
  await page.locator('#compose-body').fill('一段尚未发布的合成文字')
  await page.getByRole('link', { name: '管理我的帖子' }).click()
  const dialog = page.getByRole('dialog', { name: '要放弃未保存的修改吗？' })
  await dialog.getByRole('button', { name: '继续编辑' }).click()
  await expect(page.locator('#compose-body')).toHaveValue('一段尚未发布的合成文字')
  await page.goBack()
  await dialog.getByRole('button', { name: '放弃修改' }).click()
  await expect(page).toHaveURL('/find')
})

test('找房首次定位等待期间往返，最多请求一次并保留返回后选择的城市', async ({ page, context }) => {
  await context.grantPermissions(['geolocation'])
  await context.setGeolocation({ latitude: 30.27, longitude: 120.15 })
  const api = await fixture(page, { location: true })
  let release!: () => void
  const pending = new Promise<void>((resolve) => {
    release = resolve
  })
  await page.route('**/api/discovery/location', async (route) => {
    await pending
    await route.fallback()
  })
  const firstLookup = page.waitForRequest('**/api/discovery/location')
  await page.goto('/find')
  await firstLookup
  await revisitFind(page)
  await cityPicker(page).click()
  await page.getByLabel('省份', { exact: true }).selectOption({ label: '江苏省' })
  await page.getByLabel('城市', { exact: true }).selectOption({ label: '苏州市' })
  await page.getByRole('button', { name: '应用筛选' }).click()
  await expect(page.getByRole('heading', { name: '苏州可租房源' })).toBeVisible()
  const lateReply = page.waitForResponse('**/api/discovery/location')
  release()
  await lateReply
  await page.reload()
  await ready(page)
  await expect(cityPicker(page)).toHaveText('江苏省 / 苏州市')
  expect(lastFindQuery(api)).toMatchObject({ province: '江苏省', city: '苏州市', district: '' })
  expect(locationCalls(api)).toEqual({ checks: 1, lookups: 1 })
})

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
  await cityPicker(page).click()
  await page.getByLabel('省份', { exact: true }).selectOption({ label: '江苏省' })
  await page.getByLabel('城市', { exact: true }).selectOption({ label: '苏州市' })
  await page.getByRole('button', { name: '应用筛选' }).click()
  await page.evaluate(() => (window as any).finishPosition())
  await expect(cityPicker(page)).toHaveText('江苏省 / 苏州市')
  await expect(page.getByRole('heading', { name: '苏州可租房源' })).toBeVisible()
  await page.evaluate(() => {
    Object.defineProperty(navigator, 'geolocation', {
      configurable: true,
      value: { getCurrentPosition: (_ok: unknown, fail: (e: unknown) => void) => fail({ code: 3 }) },
    })
  })
  await page.getByRole('button', { name: '使用当前位置' }).click()
  await expect(page.getByText('定位超时，请重试或手动选择省市区。')).toBeVisible()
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
  await expect(cityPicker(page)).toHaveText('江苏省 / 苏州市')
})

test('首页区分用户帖和推广帖，文字卡真实截断且省市区标签位于底部', async ({ page }) => {
  await fixture(page)
  await page.goto('/')
  const authorRow = page.locator('.post-tile-byline').first()
  await expect(authorRow.locator('.feed-author')).toHaveText(ordinary.authorUsername)
  await expect(
    authorRow.getByRole('img', { name: `${ordinary.authorUsername}的头像`, exact: true }),
  ).toBeVisible()
  await expect(page.locator('.post-tile .feed-author').filter({ hasText: /用户 #\d+/ })).toHaveCount(0)
  await page.screenshot({ path: test.info().outputPath('post-card-author-home.png'), animations: 'disabled' })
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
  await page.screenshot({ path: test.info().outputPath('enjoy-rent-home-post-types-desktop.png') })
})

test('定位成功默认按当前城市，筛选及翻页沿用已应用条件', async ({ page, context }) => {
  await context.grantPermissions(['geolocation'])
  await context.setGeolocation({ latitude: 30.27, longitude: 120.15, accuracy: 100 })
  const api = await fixture(page, { login: true, location: true })
  await page.goto('/find')
  await expect(cityPicker(page)).toContainText('浙江省 / 杭州市')
  await expect(page.getByRole('heading', { name: '杭州可租房源' })).toBeVisible()
  await revisitFind(page)
  await expect(cityPicker(page)).toHaveText('浙江省 / 杭州市')
  await expect(page.getByRole('button', { name: '选择区县' })).toContainText('全部区县')
  expect(lastFindQuery(api)).toMatchObject({ province: '浙江省', city: '杭州市', district: '' })
  expect(locationCalls(api)).toEqual({ checks: 1, lookups: 1 })
  await page.getByRole('button', { name: '选择区县' }).click()
  await page.getByLabel('区县', { exact: true }).selectOption({ label: '西湖区' })
  await page.getByRole('button', { name: '应用筛选' }).click()
  await page.getByRole('combobox', { name: '租赁方式', exact: true }).selectOption('WHOLE')
  await page.getByRole('button', { name: '选择月租范围' }).click()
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
  await expect(page.locator('article.find-unit')).toHaveCount(1)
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
  await page.getByRole('link', { name: '发布帖子', exact: true }).click()
  await page.getByRole('button', { name: '使用当前位置' }).click()
  await expect(page.getByLabel('区县', { exact: true })).toHaveValue('330106')
  expect(locationCalls(api)).toEqual({ checks: 2, lookups: 2 })
})

test('月租排序在服务端分页前执行，换序回到首页，不提交颠倒的租金范围', async ({ page }) => {
  const api = await fixture(page)
  const queries = () => api.queries.filter((url) => url.pathname === '/api/discovery/posts')
  await page.goto('/find?city=杭州市')
  await ready(page)
  const sort = page.getByRole('combobox', { name: '房源排序' })
  await sort.selectOption('rentAsc')
  await expect.poll(() => queries().at(-1)?.searchParams.get('sort')).toBe('rentAsc')
  await page.getByRole('button', { name: '下一页', exact: true }).click()
  await expect(page.locator('article.find-unit')).toHaveCount(1)
  expect(Object.fromEntries(queries().at(-1)!.searchParams)).toMatchObject({ sort: 'rentAsc', page: '2', city: '杭州市' })
  await sort.selectOption('rentDesc')
  await expect(page.locator('article.find-unit')).toHaveCount(12)
  expect(Object.fromEntries(queries().at(-1)!.searchParams)).toMatchObject({ sort: 'rentDesc', page: '1', city: '杭州市' })
  const count = queries().length
  await page.getByRole('button', { name: '选择月租范围' }).click()
  await page.getByLabel('最低月租（元）', { exact: true }).fill('3000')
  await page.getByLabel('最高月租（元）', { exact: true }).fill('1000')
  await page.getByRole('button', { name: '应用筛选' }).click()
  await expect(page.getByRole('alert')).toContainText('最低月租不能大于最高月租')
  expect(queries()).toHaveLength(count)
  await expect(page.locator('article.find-unit')).toHaveCount(12)
})

test('地区逐级联动，取消保留原条件，应用后只按所选层级查询一次', async ({ page }) => {
  const api = await fixture(page)
  const searches = () => api.queries.filter((url) => url.pathname === '/api/discovery/posts')
  const province = page.getByRole('combobox', { name: '省份', exact: true })
  const city = page.getByRole('combobox', { name: '城市', exact: true })
  const district = page.getByRole('combobox', { name: '区县', exact: true })
  const apply = page.getByRole('button', { name: '应用筛选' })
  await page.goto('/find?city=杭州市&q=采光')
  await ready(page)
  await cityPicker(page).click()
  await expect(city).toBeDisabled()
  await expect(city.locator('option:checked')).toHaveText('杭州市')
  await expect(district).toBeDisabled()
  await province.selectOption({ label: '浙江省' })
  await expect(city).toHaveValue('')
  await expect(city.getByRole('option', { name: '南昌市' })).toHaveCount(0)
  await expect(district).toBeDisabled()
  await city.selectOption({ label: '杭州市' })
  await page.getByRole('button', { name: '选择区县' }).click()
  await expect(district).toBeFocused()
  await district.selectOption({ label: '西湖区' })
  await expect(district).toHaveValue('330106')
  await city.selectOption({ label: '宁波市' })
  await expect(district).toHaveValue('')
  await expect(district.getByRole('option', { name: '西湖区' })).toHaveCount(0)
  await page.keyboard.press('Escape')
  await expect(page.getByRole('button', { name: '选择区县' })).toBeFocused()
  await expect(cityPicker(page)).toHaveText('杭州市')
  expect(searches()).toHaveLength(1)

  await page.goto('/find?q=采光&keyword=旧词')
  await ready(page)
  await expect(cityPicker(page)).toHaveText('杭州市')
  expect(lastFindQuery(api)).toMatchObject({ province: '', city: '杭州市', district: '' })
  expect(lastFindQuery(api)).not.toHaveProperty('q')
  expect(lastFindQuery(api)).not.toHaveProperty('keyword')
  expect(locationCalls(api)).toEqual({ checks: 0, lookups: 0 })
  await cityPicker(page).click()
  await province.selectOption({ label: '江西省' })
  await expect(city).toHaveValue('')
  await expect(district).toHaveValue('')
  await apply.click()
  await ready(page)
  expect(searches()).toHaveLength(3)
  expect(lastFindQuery(api)).toMatchObject({
    province: '江西省',
    city: '',
    district: '',
  })
  await page.getByRole('button', { name: '选择区县' }).click()
  await expect(city).toBeFocused()
  await city.selectOption({ label: '南昌市' })
  await apply.click()
  await ready(page)
  expect(searches()).toHaveLength(4)
  expect(lastFindQuery(api)).toMatchObject({
    province: '江西省',
    city: '南昌市',
    district: '',
  })
  await page.getByRole('button', { name: '选择区县' }).click()
  await expect(district).toBeFocused()
  await district.selectOption({ label: '西湖区' })
  await expect(district).toHaveValue('360103')
  await apply.click()
  await ready(page)
  expect(searches()).toHaveLength(5)
  expect(lastFindQuery(api)).toMatchObject({
    province: '江西省',
    city: '南昌市',
    district: '西湖区',
  })
  await cityPicker(page).click()
  await province.selectOption({ label: '浙江省' })
  await expect(city).toHaveValue('')
  await expect(district).toBeDisabled()
  await page.getByRole('heading', { name: '找房', exact: true }).click()
  await expect(cityPicker(page)).toHaveText('江西省 / 南昌市')
  expect(searches()).toHaveLength(5)
  await revisitFind(page)
  await expect(cityPicker(page)).toHaveText('江西省 / 南昌市')
  await expect(page.getByRole('button', { name: '选择区县' })).toContainText('西湖区')
  expect(lastFindQuery(api)).toMatchObject({ province: '江西省', city: '南昌市', district: '西湖区' })

  await page.goto('/find?city=南京市&q=河畔')
  await ready(page)
  await expect(cityPicker(page)).toHaveText('南京市')
  expect(lastFindQuery(api)).toMatchObject({ province: '', city: '南京市', district: '' })
  await cityPicker(page).click()
  await province.selectOption({ label: '浙江省' })
  await city.selectOption({ label: '宁波市' })
  await apply.click()
  await expect(page.getByRole('heading', { name: '宁波可租房源' })).toBeVisible()
  await page.reload()
  await ready(page)
  await expect(cityPicker(page)).toHaveText('浙江省 / 宁波市')
  expect(lastFindQuery(api)).toMatchObject({ province: '浙江省', city: '宁波市', district: '' })

  await page.goto('/find?city=苏州市')
  await ready(page)
  await expect(cityPicker(page)).toHaveText('苏州市')
  await page.getByRole('button', { name: '重置', exact: true }).click()
  await expect(page.getByRole('heading', { name: '可租房源', exact: true })).toBeVisible()
  await page.reload()
  await ready(page)
  await expect(cityPicker(page)).toHaveText('选择城市')
  expect(lastFindQuery(api)).toMatchObject({ province: '', city: '', district: '' })
  await revisitFind(page)
  await expect(cityPicker(page)).toHaveText('选择城市')
  await expect(page.getByRole('button', { name: '选择区县' })).toContainText('全部区县')
  expect(lastFindQuery(api)).toMatchObject({ province: '', city: '', district: '' })
  expect(locationCalls(api)).toEqual({ checks: 0, lookups: 0 })
})

for (const [code, message] of [
  [1, '定位权限未开启，请手动选择省市区。'],
  [3, '定位超时，请重试或手动选择省市区。'],
] as const) {
  test(`找房自动定位${code === 1 ? '被拒绝' : '超时'}后刷新，只有主动点击才重试`, async ({ page }) => {
    const api = await fixture(page, { location: true })
    let attempts = 0
    await page.exposeFunction('nextPositionAttempt', () => ++attempts)
    await page.addInitScript((errorCode) => {
      Object.defineProperty(navigator, 'geolocation', {
        value: {
          async getCurrentPosition(ok: (pos: unknown) => void, fail: (err: { code: number }) => void) {
            if ((await (window as any).nextPositionAttempt()) === 1) fail({ code: errorCode })
            else ok({ coords: { latitude: 30.27, longitude: 120.15, accuracy: 100 } })
          },
        },
      })
    }, code)
    await page.goto('/find')
    await expect(page.getByText(message)).toBeVisible()
    await page.reload()
    await ready(page)
    await expect(cityPicker(page)).toHaveText('选择城市')
    expect(lastFindQuery(api)).toMatchObject({ province: '', city: '', district: '' })
    expect(locationCalls(api)).toEqual({ checks: 1, lookups: 0 })
    expect(attempts).toBe(1)
    await page.getByRole('button', { name: '使用当前位置' }).click()
    await expect(page.getByRole('heading', { name: '杭州可租房源' })).toBeVisible()
    await revisitFind(page)
    await expect(cityPicker(page)).toHaveText('浙江省 / 杭州市')
    expect(lastFindQuery(api)).toMatchObject({ province: '浙江省', city: '杭州市', district: '' })
    expect(locationCalls(api)).toEqual({ checks: 2, lookups: 1 })
    expect(attempts).toBe(2)
  })
}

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
  await expect(page.getByText('定位权限未开启，请手动选择省市区。')).toBeVisible()
  await cityPicker(page).click()
  await page.getByLabel('省份', { exact: true }).selectOption({ label: '上海市' })
  await page.getByLabel('城市', { exact: true }).selectOption({ label: '上海市' })
  await page.getByRole('button', { name: '应用筛选' }).click()
  await expect(cityPicker(page)).toHaveText('上海市')
  await page.route('**/api/discovery/location/status', (route) =>
    route.fulfill({ json: { code: 0, message: '', data: { enabled: false } } }),
  )
  await page.getByRole('button', { name: '使用当前位置' }).click()
  await expect(page.getByText('自动定位尚未配置，请手动选择省市区。')).toBeVisible()
  await expect(cityPicker(page)).toHaveText('上海市')
})

test('租金筛选失败可重试，空结果可清除，桌面侧栏和筛选保持固定', async ({ page }) => {
  const api = await fixture(page)
  await page.goto('/find')
  await ready(page)
  await page.getByRole('button', { name: '选择月租范围' }).click()
  await page.getByLabel('最低月租（元）', { exact: true }).fill('123')
  await page.getByRole('button', { name: '应用筛选' }).click()
  await expect(page.getByRole('alert')).toContainText('暂时不可用')
  await expect(page.getByRole('search')).toHaveCount(0)
  await page.getByRole('button', { name: '重新加载', exact: true }).click()
  await ready(page)
  expect(
    api.queries
      .filter((q) => q.pathname === '/api/discovery/posts')
      .at(-1)!
      .searchParams.get('minRentFen'),
  ).toBe('12300')
  const header = page.locator('.find-header'),
    sidebar = page.locator('.discovery-sidebar')
  const before = [await header.boundingBox(), await sidebar.boundingBox()]
  await page.getByRole('region', { name: '找房结果', exact: true }).evaluate((el) => {
    el.scrollTop = 550
  })
  expect([await header.boundingBox(), await sidebar.boundingBox()]).toEqual(before)
  await page.getByRole('button', { name: '选择月租范围' }).click()
  await page.getByLabel('最低月租（元）', { exact: true }).fill('99999')
  await page.getByRole('button', { name: '应用筛选' }).click()
  await expect(page.getByRole('heading', { name: '没有符合条件的推广帖' })).toBeVisible()
  await page.getByRole('button', { name: '清除筛选条件' }).click()
  await ready(page)
  await page.setViewportSize({ width: 1280, height: 800 })
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
})

test('阅读帖子、查看单元和推广触达分别记录，同房徽标按账号隔离', async ({ page }) => {
  const api = await fixture(page, { login: true })
  await page.goto('/find?city=杭州市')
  await ready(page)
  await expect(unitCard(page).locator('.find-byline > span:last-child')).toHaveText(ordinary.authorUsername)
  await expect(
    unitCard(page).getByRole('img', { name: `${ordinary.authorUsername}的头像`, exact: true }),
  ).toBeVisible()
  await card(page).click()
  await expect(page.getByRole('dialog').getByRole('heading', { name: promos[0]!.title })).toBeVisible()
  await page.getByRole('button', { name: '关闭帖子详情' }).click()
  await expect(unitCard(page)).toHaveClass(/find-unit-read/)
  await expect(page.getByText('浏览过此房', { exact: true })).toHaveCount(0)
  expect(api.writes.some((w) => w.path.endsWith('/touch'))).toBe(false)
  expect(await unitCard(page).evaluate((el) => getComputedStyle(el, '::after').backgroundColor)).toContain(
    '0.14',
  )
  const picture = await unitCard(page).locator('.find-unit-photo').boundingBox()
  await page.mouse.click(picture!.x + 25, picture!.y + 40)
  await expect(page).toHaveURL('/homes/7?unitId=71')
  await expect(page.getByRole('heading', { name: '房屋介绍' })).toBeVisible()
  await page.goBack()
  await card(page).click()
  await page.getByRole('button', { name: '查看关联好房' }).click()
  await expect(page).toHaveURL('/homes/7?unitId=71')
  expect(api.writes.filter((w) => w.path === '/api/posts/1/touch')).toHaveLength(2)
  await expect(page.getByRole('heading', { name: '南向两居' })).toBeVisible()
  await page.goto('/find?city=杭州市')
  await ready(page)
  await expect(unitCard(page).getByText('浏览过此房')).toBeVisible()
  await expect(unitCard(page, 2).getByText('浏览过此房')).toBeVisible()
  await expect(unitCard(page, 2)).not.toHaveClass(/find-unit-read/)
  await page.evaluate((data) => {
    localStorage.setItem('enjoy-rent.tokens', JSON.stringify(data))
    dispatchEvent(new StorageEvent('storage', { key: 'enjoy-rent.tokens' }))
  }, tokens(99))
  await expect(unitCard(page)).not.toHaveClass(/find-unit-read/)
  await expect(page.getByText('浏览过此房', { exact: true })).toHaveCount(0)
  expect(api.writes.filter((w) => w.path === '/api/posts/1/view')).toHaveLength(2)
})

for (const [width, height] of [
  [1440, 960],
  [1280, 900],
] as const) {
  test(`找房方格在 ${width} × ${height} 保持三列、同排租金对齐及长文字截断`, async ({ page }, testInfo) => {
    const api = await fixture(page)
    await page.setViewportSize({ width, height })
    await page.goto('/find?city=杭州市&minRent=1500&maxRent=5000')
    await ready(page)
    const boxes = await page.locator('article.find-unit').evaluateAll((cards) =>
      cards.slice(0, 6).map((card) => {
        const { x, y, width, height } = card.getBoundingClientRect()
        const price = card.querySelector('.find-price')!.getBoundingClientRect()
        const byline = card.querySelector('.find-byline')!.getBoundingClientRect()
        const title = card.querySelector('.find-post-title')!
        const titleBox = title.getBoundingClientRect()
        return {
          x,
          y,
          width,
          height,
          priceTop: price.top,
          priceRight: price.right,
          bylineLeft: byline.left,
          titleVisible: title.clientHeight + 1 >= title.scrollHeight && titleBox.bottom <= price.top,
          priceInset: price.left - titleBox.left,
          authorInset: titleBox.right - byline.right,
        }
      }),
    )
    const gap = width === 1440 ? 18 : 16
    for (const [i, box] of boxes.entries()) {
      const row = boxes[i < 3 ? 0 : 3]!
      expect(Math.abs(box.width - box.height)).toBeLessThan(1)
      expect(Math.abs(box.width - boxes[0]!.width)).toBeLessThan(1)
      expect(box.y).toBe(row.y)
      expect(Math.abs(box.priceTop - row.priceTop)).toBeLessThan(1)
      expect(box.bylineLeft).toBeGreaterThan(box.priceRight)
      expect(box.titleVisible).toBe(true)
      expect(Math.abs(box.priceInset)).toBeLessThan(1)
      expect(Math.abs(box.authorInset)).toBeLessThan(1)
      if (i % 3) expect(Math.abs(box.x - boxes[i - 1]!.x - boxes[i - 1]!.width - gap)).toBeLessThan(1)
    }
    expect(boxes[3]!.x).toBe(boxes[0]!.x)
    expect(Math.abs(boxes[3]!.y - boxes[0]!.y - boxes[0]!.height - gap)).toBeLessThan(1)
    for (const selector of [
      '.find-unit-open',
      '.find-unit-name',
      '.find-post-title',
      '.find-byline > span:last-child',
    ]) {
      const field = page.locator('article.find-unit').nth(4).locator(selector)
      expect(
        await field.evaluate(
          (el) => el.scrollWidth > el.clientWidth && getComputedStyle(el).textOverflow === 'ellipsis',
        ),
      ).toBe(true)
      await expect(field).toHaveAttribute('title', /.+/)
    }
    await expect(page.locator('.find-unit-area').first()).toHaveText('61.75 m²')
    await expect(page.locator('.find-price strong').first()).toHaveText('3,200')
    expect(api.queries.filter((u) => /^\/api\/properties\/\d+$/.test(u.pathname))).toHaveLength(0)
    await cityPicker(page).click()
    const regionMenu = page.getByRole('form', { name: '地区筛选' })
    await regionMenu.getByLabel('省份').selectOption({ label: '浙江省' })
    await regionMenu.getByLabel('城市').selectOption({ label: '杭州市' })
    await regionMenu.getByLabel('区县').selectOption({ label: '西湖区' })
    const fields = await regionMenu.getByRole('combobox').all()
    const [provinceBox, cityBox, districtBox] = await Promise.all(fields.map((field) => field.boundingBox()))
    expect(provinceBox!.y).toBe(cityBox!.y)
    expect(cityBox!.y).toBe(districtBox!.y)
    expect(districtBox!.x + districtBox!.width).toBeLessThan(width)
    await page.screenshot({ path: testInfo.outputPath(`find-region-${width}.png`), animations: 'disabled' })
    await page.keyboard.press('Escape')
    await page.getByRole('button', { name: '选择月租范围' }).click()
    await page.getByLabel('最低月租（元）').fill('9999')
    await page.keyboard.press('Escape')
    await expect(page.getByRole('button', { name: '选择月租范围' })).toContainText('1,500 – 5,000')
    await page.getByRole('button', { name: '重置', exact: true }).click()
    await expect(cityPicker(page)).toHaveText('选择城市')
    await expect(page.getByRole('button', { name: '选择月租范围' })).toContainText('不限')
  })
}

test('普通帖子保留无图和地区发布，推广帖子也可不上传图片', async ({ page }) => {
  const api = await fixture(page, { login: true })
  await page.goto('/posts/new')
  await page.getByLabel('标题', { exact: true }).fill('测试文字帖')
  await page.getByLabel('正文', { exact: true }).fill('记录生活')
  await page.getByLabel('省份', { exact: true }).selectOption({ label: '浙江省' })
  await page.getByRole('main').getByLabel('城市', { exact: true }).selectOption({ label: '杭州市' })
  await page.getByLabel('区县', { exact: true }).selectOption({ label: '西湖区' })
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
  await page.getByLabel('正文', { exact: true }).fill('房源体验')
  await page.getByLabel('关联推广房源').selectOption('3')
  await expect(page.getByRole('button', { name: '发布帖子', exact: true })).toBeEnabled()
  await page.getByRole('button', { name: '发布帖子', exact: true }).click()
  await expect(page).toHaveURL('/posts/50')
  expect(api.writes.filter((w) => w.path === '/api/posts').at(-1)!.body).toMatchObject({
    photoFileIds: [],
    cooperationId: 3,
  })
})

test('创作者中心只能关联本人已授权房源发布，图片可选', async ({ page }) => {
  const api = await fixture(page, { login: true })
  await page.goto('/creator')
  await page.getByRole('link', { name: '发布推广帖', exact: true }).click()
  await expect(page).toHaveURL('/creator/publish')
  await page.getByLabel('帖子标题', { exact: true }).fill('不上传图片的推广帖')
  await page.getByLabel('分享内容', { exact: true }).fill('分享房源体验')
  await expect(page.getByRole('button', { name: '发布推广帖', exact: true })).toBeDisabled()
  const select = page.getByLabel('关联推广房源')
  await expect(select.locator('option')).toHaveCount(2)
  await expect(select).toHaveAttribute('required', '')
  await expect(select).not.toContainText('普通用户帖')
  await expect(page.getByLabel('省份', { exact: true })).toHaveCount(0)
  await select.selectOption('3')
  await expect(page.getByText('未上传时，将使用已关联房源的照片')).toBeVisible()
  await expect(page.getByText(/地区使用关联房源的信息/)).toBeVisible()
  await page.getByRole('button', { name: '发布推广帖', exact: true }).click()
  await expect(page).toHaveURL('/creator/posts?published=1')
  expect(api.writes.find((w) => w.path === '/api/creator/posts')!.body).toMatchObject({
    photoFileIds: [],
    cooperationId: 3,
  })
  expect(api.writes.filter((w) => w.path === '/api/posts' || w.path === '/api/files')).toHaveLength(0)
})

test('没有已授权房源时不能发布推广帖，并提供合作入口', async ({ page }) => {
  const api = await fixture(page, { login: true })
  await page.route('**/api/cooperations?**', (route) =>
    route.fulfill({
      json: { code: 0, data: { items: [], page: 1, size: 50, total: 0 } },
    }),
  )
  await page.goto('/creator/publish')
  await page.getByLabel('帖子标题', { exact: true }).fill('推广帖')
  await page.getByLabel('分享内容', { exact: true }).fill('正文')
  await expect(page.getByRole('link', { name: '前往推广合作' })).toHaveAttribute(
    'href',
    '/creator/cooperations',
  )
  await expect(page.getByRole('button', { name: '发布推广帖', exact: true })).toBeDisabled()
  expect(api.writes.filter((w) => w.path === '/api/creator/posts')).toHaveLength(0)
})

test('首页按后端展示图片渲染推广图卡或文字卡', async ({ page }) => {
  await fixture(page)
  await page.route('**/api/posts?**', (route) =>
    route.fulfill({
      json: {
        code: 0,
        data: {
          items: [
            { ...promos[0], title: '使用房源图片的推广帖', photoFileIds: [88] },
            { ...promos[1], title: '没有任何图片的推广帖', photoFileIds: [] },
          ],
          page: 1,
          size: 12,
          total: 2,
        },
      },
    }),
  )
  await page.goto('/')
  const imageCard = page.getByRole('button', { name: '阅读帖子：使用房源图片的推广帖' })
  await expect(imageCard.locator('.feed-cover img')).toHaveAttribute('src', '/api/files/88/content')
  const textCard = page.getByRole('button', { name: '阅读帖子：没有任何图片的推广帖' })
  await expect(textCard).toHaveClass(/post-tile-text/)
  await expect(textCard.locator('.feed-cover')).toHaveCount(0)
  await expect(textCard).toContainText('推广帖')
})

test('发帖定位和授权房源预览使用各自的地区与封面', async ({ page, context }) => {
  const api = await fixture(page, { login: true, location: true })
  await context.grantPermissions(['geolocation'])
  await context.setGeolocation({ latitude: 30.25, longitude: 120.16 })
  await page.route('**/api/creator/units/71', (route) =>
    route.fulfill({ json: { code: 0, data: { propertyId: 7 } } }),
  )
  await page.goto('/posts/new')
  await expect(page.getByRole('link', { name: '管理我的帖子' })).toHaveAttribute('href', '/creator/posts')
  const card = page.locator('.compose-preview article')
  await page.getByRole('button', { name: '使用当前位置' }).click()
  await expect(page.getByLabel('省份', { exact: true })).toHaveValue('330000')
  await expect(page.getByLabel('城市', { exact: true })).toHaveValue('330100')
  await expect(page.getByLabel('区县', { exact: true })).toHaveValue('330106')
  await expect(card.locator('.post-region')).toHaveText('浙江省杭州市西湖区')
  let finishLocation!: () => void
  const waitLocation = new Promise<void>((resolve) => {
    finishLocation = resolve
  })
  await page.route('**/api/discovery/location', async (route) => {
    await waitLocation
    await route.fallback()
  })
  const locating = page.waitForRequest('**/api/discovery/location')
  await page.getByRole('button', { name: '使用当前位置' }).click()
  await locating
  await page.getByLabel('区县', { exact: true }).selectOption({ label: '上城区' })
  const lateLocation = page.waitForResponse('**/api/discovery/location')
  finishLocation()
  await lateLocation
  await expect(card.locator('.post-region')).toHaveText('浙江省杭州市上城区')
  const select = page.getByLabel('关联推广房源', { exact: true })
  await expect(select.locator('option')).toHaveCount(2)
  await select.selectOption('3')
  await expect(card.locator('.feed-promotion')).toHaveText('推广帖')
  await expect(card.locator('.post-region')).toHaveText('杭州市西湖区')
  await expect(card.locator('.feed-cover img')).toHaveAttribute('src', '/api/files/11/content')
  await page.getByLabel('添加图片').setInputFiles({ name: 'photo.png', mimeType: 'image/png', buffer: png })
  await expect(card.locator('.feed-cover img')).toHaveAttribute('src', '/api/files/55/content')
  await page.getByRole('button', { name: '移除第 1 张图片' }).click()
  await expect(card.locator('.feed-cover img')).toHaveAttribute('src', '/api/files/11/content')
  await select.selectOption({ index: 0 })
  await expect(card).toHaveClass(/post-tile-text/)
  await expect(card.locator('.post-region')).toHaveText('浙江省杭州市上城区')
  await select.selectOption('3')
  await page.getByLabel('标题', { exact: true }).fill('授权看房记录')
  await page.getByLabel('正文', { exact: true }).fill('这套房子下午采光很好。')
  await page.getByRole('button', { name: '发布帖子', exact: true }).click()
  await expect(page).toHaveURL('/posts/50')
  expect(api.writes.find((w) => w.path === '/api/posts')?.body).toMatchObject({
    photoFileIds: [],
    cooperationId: 3,
    province: '',
    city: '',
    district: '',
  })
})

test('桌面发帖校验上传限制，发布失败后可保留图文重试', async ({ page }) => {
  const api = await fixture(page, { login: true })
  await page.goto('/posts/new')
  const input = page.getByLabel('添加图片')
  const sample = { name: 'photo.png', mimeType: 'image/png', buffer: png }
  await input.setInputFiles(Array.from({ length: 10 }, () => sample))
  await expect(page.getByRole('alert')).toContainText('最多上传9张图片')
  await input.setInputFiles({ ...sample, buffer: Buffer.alloc(5 * 1024 * 1024 + 1) })
  await expect(page.getByRole('alert')).toContainText('不能超过5 MiB')
  expect(api.writes.filter((w) => w.path === '/api/files')).toHaveLength(0)
  await page.getByLabel('标题', { exact: true }).fill('  我的图文记录  ')
  await page.getByLabel('正文', { exact: true }).fill('正文内容')
  await page.getByLabel('省份', { exact: true }).selectOption({ label: '上海市' })
  await page.getByLabel('城市', { exact: true }).selectOption({ label: '上海市' })
  await page.getByLabel('区县', { exact: true }).selectOption({ label: '静安区' })
  await expect(page.locator('.compose-preview .post-region')).toHaveText('上海市静安区')
  const upload = page.waitForRequest('**/api/files')
  let resumeUpload!: () => void
  const waiting = new Promise<void>((resolve) => {
    resumeUpload = resolve
  })
  await page.route('**/api/files', async (route) => {
    await waiting
    await route.fallback()
  })
  await input.setInputFiles(sample)
  await upload
  const publish = page.getByRole('button', { name: '发布帖子', exact: true })
  await expect(publish).toBeDisabled()
  resumeUpload()
  await expect(publish).toBeEnabled()
  await page.route(
    '**/api/posts',
    (route) => route.fulfill({ status: 503, json: { code: 503, message: '发布服务暂时不可用' } }),
    { times: 1 },
  )
  await publish.click()
  await expect(page.getByRole('alert')).toHaveText('发布服务暂时不可用')
  await expect(page.locator('.compose-preview .feed-cover img')).toHaveAttribute(
    'src',
    '/api/files/55/content',
  )
  await publish.click()
  await expect(page).toHaveURL('/posts/50')
  expect(api.writes.find((w) => w.path === '/api/posts')?.body).toMatchObject({
    photoFileIds: [55],
    title: '我的图文记录',
  })
})

for (const viewport of [
  { width: 1440, height: 960 },
  { width: 1280, height: 900 },
]) {
  test(`桌面发帖在 ${viewport.width} 宽度下实时预览并公开发布`, async ({ page }, testInfo) => {
    await page.setViewportSize(viewport)
    const api = await fixture(page)
    const account = { id: 41, username: '林小满', roles: ['TENANT'] }
    // 与登录夹具使用同一个账号 ID，显示名称取自 /api/me。
    await page.addInitScript(
      (data) => localStorage.setItem('enjoy-rent.tokens', JSON.stringify(data)),
      tokens(account.id),
    )
    await page.route('**/api/me', (route) => route.fulfill({ json: { code: 0, data: account } }))
    const uploads = new Map<number, { body: Buffer; contentType: string }>()
    await page.route('**/api/files', async (route) => {
      const req = route.request()
      const parts = await new Response(new Uint8Array(req.postDataBuffer()!), {
        headers: { 'Content-Type': req.headers()['content-type']! },
      }).formData()
      expect(parts.get('purpose')).toBe('PUBLIC_IMAGE')
      expect(req.headers().authorization).toBe(`Bearer access-${account.id}`)
      const file = parts.get('file') as File
      const id = uploads.size + 61
      uploads.set(id, { body: Buffer.from(await file.arrayBuffer()), contentType: file.type })
      await route.fulfill({ json: { code: 0, data: { id } } })
    })
    await page.route('**/api/files/*/content', (route) => {
      const id = Number(new URL(route.request().url()).pathname.split('/')[3])
      const file = uploads.get(id)
      return file ? route.fulfill(file) : route.fallback()
    })
    // 首页保留唯一关键词搜索。发帖页只提供创作操作，不能复制首页搜索框。
    await page.goto('/')
    await expect(page.getByRole('search')).toHaveCount(1)
    await expect(page.getByRole('searchbox', { name: '帖子关键词' })).toBeVisible()
    await page.goto(viewport.width === 1440 ? '/posts/new' : '/posts/new/')
    await expect(page.getByRole('heading', { name: '帖子图片', exact: true })).toBeVisible()
    await expect(page.locator('[role="search"],input[type="search"]')).toHaveCount(0)
    await expect(page.getByRole('link', { name: '管理我的帖子' })).toHaveAttribute('href', '/me')
    const card = page.locator('.compose-preview article')
    const submit = page.getByRole('button', { name: '发布帖子', exact: true })
    const title = '看房时，我先去窗边坐一会儿'
    const body =
      '周末在西湖区看了三套房。每进一间，我都先把窗推开，听听楼下的声音，再看看阳光能照到哪儿。第一张是下午三点拍的，光从树叶间落下来，刚好铺在摊开的书上。\n\n看完另外两间，我惦记的还是窗边那张旧书桌。'
    await expect(submit).toBeDisabled()
    await expect(page.getByLabel('标题', { exact: true })).toBeEmpty()
    await expect(card).toHaveClass(/post-tile-text/)
    await expect(card.locator('.feed-author')).toHaveText(account.username)
    await page.getByLabel('标题', { exact: true }).fill(title)
    await page.getByLabel('正文', { exact: true }).fill(body)
    await page.getByLabel('省份', { exact: true }).selectOption({ label: '浙江省' })
    await page.getByLabel('城市', { exact: true }).selectOption({ label: '杭州市' })
    await expect(submit).toBeDisabled()
    await page.getByLabel('区县', { exact: true }).selectOption({ label: '西湖区' })
    await expect(card.locator('.post-region')).toHaveText('浙江省杭州市西湖区')
    await expect(submit).toBeEnabled()
    const pictures = [
      '../docs/designs/home-post-cards/window-desk.png',
      '../docs/designs/creator-workspace-assets/living-room.jpg',
      '../docs/designs/creator-workspace-assets/bedroom.jpg',
    ]
    const input = page.getByLabel('添加图片', { exact: true })
    await input.setInputFiles(
      pictures.map((path, i) => {
        const jpeg = existsSync(path) && path.endsWith('.jpg')
        return {
          name: `photo-${i}.${jpeg ? 'jpg' : 'png'}`,
          mimeType: jpeg ? 'image/jpeg' : 'image/png',
          buffer: existsSync(path) ? readFileSync(path) : png,
        }
      }),
    )
    await expect(page.locator('.compose-thumb')).toHaveCount(3)
    await expect(page.locator('.compose-thumb').first()).toContainText('封面')
    await expect(card.getByRole('heading')).toHaveText(title)
    await expect(card.locator('.post-tile-excerpt')).toHaveJSProperty('textContent', body)
    await expect(card.locator('.post-tile-cover img')).toHaveAttribute('src', '/api/files/61/content')
    const excerpt = card.locator('.post-tile-excerpt')
    expect(await excerpt.evaluate((el) => getComputedStyle(el).webkitLineClamp)).toBe('3')
    expect(await excerpt.evaluate((el) => el.scrollHeight > el.clientHeight)).toBe(true)
    await page.getByRole('heading', { name: '帖子图片', exact: true }).click()
    await page.evaluate(async () => {
      await document.fonts.ready
      await Promise.all([...document.images].map((image) => image.decode()))
    })
    const bounds = await submit.boundingBox()
    expect(bounds!.y + bounds!.height).toBeLessThanOrEqual(viewport.height)
    expect(
      await page
        .locator('.workspace-main')
        .evaluate((el) => el.scrollWidth <= el.clientWidth && el.scrollTop === 0),
    ).toBe(true)
    await page.screenshot({
      path: testInfo.outputPath(`post-compose-${viewport.width}.png`),
      animations: 'disabled',
      scale: 'css',
    })
    await page.getByRole('button', { name: '移除第 1 张图片' }).click()
    await expect(card.locator('.post-tile-cover img')).toHaveAttribute('src', '/api/files/62/content')
    await expect(page.locator('.compose-thumb').first()).toContainText('封面')
    await page.getByRole('button', { name: '移除第 1 张图片' }).click()
    await page.getByRole('button', { name: '移除第 1 张图片' }).click()
    await expect(card.locator('.feed-cover')).toHaveCount(0)
    expect(await excerpt.evaluate((el) => getComputedStyle(el).webkitLineClamp)).toBe('8')
    await page.getByLabel('标题', { exact: true }).fill('再看一次窗边的房间')
    await page.getByLabel('区县', { exact: true }).selectOption({ label: '拱墅区' })
    await expect(card.getByRole('heading')).toHaveText('再看一次窗边的房间')
    await expect(card.locator('.post-region')).toHaveText('浙江省杭州市拱墅区')
    await page.getByLabel('正文', { exact: true }).fill('傍晚的光线很柔和。')
    await expect(excerpt).toHaveText('傍晚的光线很柔和。')
    if (viewport.width === 1280) {
      await page.getByRole('heading', { name: '所在地区', exact: true }).click()
      await page.screenshot({
        path: testInfo.outputPath('post-compose-text-1280.png'),
        animations: 'disabled',
        scale: 'css',
      })
    }
    await submit.click()
    await expect(page).toHaveURL('/posts/50')
    expect(api.writes.find((w) => w.path === '/api/posts')?.body).toMatchObject({
      title: '再看一次窗边的房间',
      body: '傍晚的光线很柔和。',
      district: '拱墅区',
      photoFileIds: [],
      cooperationId: null,
    })
  })
}
