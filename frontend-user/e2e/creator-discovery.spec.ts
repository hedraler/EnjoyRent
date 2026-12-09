import { test, expect, type Page } from '@playwright/test'
import { readFileSync } from 'node:fs'
import type { DiscoveryProperty } from '../src/creator-discovery'

const viewer = { id: 42, username: '小林同学', roles: ['TENANT', 'CREATOR'] }
const pictures = ['living-room.jpg', 'bedroom.jpg', 'interior.jpg'].map((name) =>
  readFileSync(`../docs/designs/creator-workspace-assets/${name}`),
)
const sample: DiscoveryProperty[] = [
  {
    propertyId: 7,
    title: '湖畔里',
    city: '杭州',
    district: '西湖区',
    community: '湖畔里',
    rentalMode: 'WHOLE',
    photoFileIds: [11],
    ownerName: '许女士',
    updatedAt: '2026-11-26T06:00:00Z',
    units: [{ unitId: 71, name: '整套住房', area: 45, monthlyRentFen: 260000, previouslyCooperated: false }],
  },
  {
    propertyId: 8,
    title: '梧桐公寓',
    city: '杭州',
    district: '西湖区',
    community: '梧桐公寓',
    rentalMode: 'ROOM',
    photoFileIds: [12],
    ownerName: '周先生',
    updatedAt: '2026-11-25T06:00:00Z',
    units: [
      { unitId: 81, name: '朝南主卧', area: 22, monthlyRentFen: 220000, previouslyCooperated: false },
      { unitId: 82, name: '北向次卧', area: 18, monthlyRentFen: 180000, previouslyCooperated: false },
    ],
  },
  {
    propertyId: 9,
    title: '云栖小筑',
    city: '杭州',
    district: '滨江区',
    community: '云栖小筑',
    rentalMode: 'WHOLE',
    photoFileIds: [13],
    ownerName: '陈女士',
    updatedAt: '2026-11-24T06:00:00Z',
    units: [{ unitId: 91, name: '整套住房', area: 58, monthlyRentFen: 320000, previouslyCooperated: false }],
  },
]
async function fixture(
  page: Page,
  options: {
    many?: boolean
    failList?: boolean
    failOffer?: boolean
    stale?: boolean
    failPhoto?: boolean
    delayFilter?: boolean
  } = {},
) {
  await page.addInitScript(
    (person) =>
      localStorage.setItem(
        'enjoy-rent.tokens',
        JSON.stringify({ accessToken: 'fixture', refreshToken: 'fixture', user: person }),
      ),
    viewer,
  )
  await page.routeWebSocket('**/ws/**', (socket) => socket.close())
  let properties = structuredClone(sample)
  if (options.many)
    properties = Array.from({ length: 15 }, (_, i) => ({
      ...structuredClone(sample[i % 3]!),
      propertyId: 100 + i,
      title: `${sample[i % 3]!.title} ${i + 1}`,
      units: sample[i % 3]!.units.map((unit, n) => ({ ...unit, unitId: 1000 + i * 10 + n })),
    }))
  const history = {
    ...structuredClone(sample[0]!),
    propertyId: 10,
    title: '西溪小筑',
    units: [{ ...sample[0]!.units[0]!, unitId: 101, previouslyCooperated: true }],
  }
  const calls: { path: string; query: URLSearchParams; method: string; body: any }[] = [],
    errors: string[] = []
  const pending: any[] = []
  page.on('pageerror', (error) => errors.push(error.message))
  await page.route('**/api/**', async (route) => {
    const req = route.request(),
      url = new URL(req.url()),
      path = url.pathname,
      q = url.searchParams
    const body = req.method() === 'POST' ? req.postDataJSON() : null
    calls.push({ path, query: q, method: req.method(), body })
    const send = (data: unknown, status = 200, message = '服务暂不可用，请重试') =>
      route.fulfill({
        status,
        json: { code: status === 200 ? 0 : status, message: status === 200 ? '成功' : message, data },
      })
    if (path === '/api/me') return send(viewer)
    if (path === '/api/profile') return send({ displayName: viewer.username })
    if (path === '/api/me/unread-counts') return send({ notifications: 0, messages: 0 })
    if (path.startsWith('/api/files/'))
      return options.failPhoto
        ? send(null, 404)
        : route.fulfill({ contentType: 'image/jpeg', body: pictures[(Number(path.split('/')[3]) - 11) % 3]! })
    if (path === '/api/creator/discovery/regions')
      return send([
        { city: '杭州', district: '西湖区' },
        { city: '杭州', district: '滨江区' },
      ])
    if (path === '/api/creator/discovery/properties') {
      if (options.failList) {
        options.failList = false
        return send(null, 503)
      }
      if (options.delayFilter && q.get('district') === '滨江区')
        await new Promise((resolve) => setTimeout(resolve, 450))
      let items = (q.get('includePast') === 'true' ? [...properties, history] : properties)
        .filter(
          (p) =>
            (!q.get('city') || q.get('city') === p.city) &&
            (!q.get('district') || q.get('district') === p.district) &&
            (!q.get('mode') || q.get('mode') === p.rentalMode) &&
            p.title.includes(q.get('keyword') || ''),
        )
        .map((p) => ({
          ...p,
          units: p.units.filter(
            (u) =>
              (!q.has('minRentFen') || u.monthlyRentFen >= Number(q.get('minRentFen'))) &&
              (!q.has('maxRentFen') || u.monthlyRentFen <= Number(q.get('maxRentFen'))),
          ),
        }))
        .filter((p) => p.units.length)
      if (q.get('sort') === 'rent')
        items.sort(
          (a, b) =>
            Math.min(...a.units.map((u) => u.monthlyRentFen)) -
            Math.min(...b.units.map((u) => u.monthlyRentFen)),
        )
      const current = Number(q.get('page')),
        size = Number(q.get('size'))
      return send({
        items: items.slice((current - 1) * size, current * size),
        total: items.length,
        page: current,
        size,
      })
    }
    if (/^\/api\/creator\/discovery\/properties\/\d+$/.test(path)) {
      const value = [...properties, history].find((p) => p.propertyId === Number(path.split('/').at(-1)))
      return value?.units.length ? send(value) : send(null, 404)
    }
    if (path === '/api/creator/units/81') return send({ propertyId: 8, unitId: 81 })
    if (path === '/api/cooperations' && req.method() === 'POST') {
      if (options.failOffer) {
        options.failOffer = false
        return send(null, 503)
      }
      if (options.stale) {
        options.stale = false
        properties = properties.map((p) => ({ ...p, units: p.units.filter((u) => u.unitId !== body.unitId) }))
        return send(null, 409, '该出租对象已经出租')
      }
      const selected = properties.find((p) => p.units.some((u) => u.unitId === body.unitId))!
      const unit = selected.units.find((u) => u.unitId === body.unitId)!
      pending.push({
        property: {
          ...selected,
          unitId: unit.unitId,
          unitName: unit.name,
          area: unit.area,
          photoFileId: selected.photoFileIds[0],
          monthlyRentFen: unit.monthlyRentFen,
          available: true,
        },
        publishable: false,
        cooperation: {
          id: 301,
          ...body,
          status: 'PENDING',
          arrivalFeeFen: 12,
          arrivalNetFen: body.arrivalFen - 12,
          dealFeeFen: 600,
          dealNetFen: body.dealFen - 600,
          version: 0,
        },
      })
      properties = properties
        .map((p) => ({ ...p, units: p.units.filter((u) => u.unitId !== body.unitId) }))
        .filter((p) => p.units.length)
      return send({ id: 301 })
    }
    if (path === '/api/creator/cooperations')
      return send({
        counts: { all: pending.length, PENDING: pending.length },
        expiringCount: 0,
        cooperations: { items: pending, total: pending.length, page: 1, size: 8 },
      })
    if (path === '/api/creator/content')
      return send({ counts: {}, posts: { items: [], total: 0, page: 1, size: 8 } })
    return send(null)
  })
  return { calls, errors }
}

test('桌面三列房源与申请抽屉设计落地，二级导航正确高亮', async ({ page }) => {
  const state = await fixture(page)
  await page.setViewportSize({ width: 1600, height: 1040 })
  await page.goto('/creator/discover')
  await expect(page.locator('.cd-card')).toHaveCount(3)
  await expect(page.locator('.cw-submenu a.active')).toHaveText('寻找合作')
  await expect(page.locator('.cd-card').nth(1)).toContainText('1,800')
  await page
    .locator('.cd-photo img')
    .evaluateAll((imgs) => Promise.all(imgs.map((img) => (img as HTMLImageElement).decode())))
  await page.screenshot({ path: '../docs/designs/enjoy-rent-creator-discovery-a-implemented.png' })
  await page.getByRole('article', { name: '梧桐公寓' }).getByRole('button', { name: '申请合作' }).click()
  const drawer = page.getByRole('dialog', { name: '申请合作', exact: true })
  await expect(drawer.getByRole('radio')).toHaveCount(2)
  await expect(drawer.locator('.cm-estimate')).toContainText('994.00')
  await page.screenshot({ path: '../docs/designs/enjoy-rent-creator-discovery-apply-a-implemented.png' })
  await page.keyboard.press('Escape')
  await expect(page.getByRole('article', { name: '梧桐公寓' }).getByRole('button')).toBeFocused()
  expect(state.errors).toEqual([])
})

test('悬浮和键盘展开菜单，子页面保持展开，普通页面离开后收起', async ({ page }) => {
  await fixture(page)
  await page.goto('/creator/posts')
  const trigger = page.getByRole('button', { name: '推广合作', exact: true }),
    menu = page.locator('.cw-submenu')
  await expect(menu).not.toBeVisible()
  await trigger.hover()
  await expect(menu).toBeVisible()
  await menu.getByRole('link', { name: '寻找合作', exact: true }).hover()
  await expect(menu).toBeVisible()
  await page.getByRole('heading', { name: '内容管理' }).hover()
  await expect(menu).not.toBeVisible()
  await trigger.focus()
  await trigger.press('ArrowDown')
  await expect(menu.getByRole('link', { name: '合作房源', exact: true })).toBeFocused()
  await menu.getByRole('link', { name: '寻找合作', exact: true }).click()
  await page.getByRole('heading', { name: '寻找合作' }).hover()
  await expect(menu).toBeVisible()
  await expect(trigger).toHaveAttribute('aria-expanded', 'true')
})

test('筛选排序分页与返回保留，结构化筛选只接受最新结果', async ({ page }) => {
  const state = await fixture(page, { many: true, delayFilter: true })
  await page.goto('/creator/discover')
  await expect(page.locator('.cd-card')).toHaveCount(6)
  await page.getByRole('button', { name: '下一页', exact: true }).click()
  await expect(page.locator('.cm-pagination')).toContainText('第 2 / 3 页')
  await page.locator('.cw-main').evaluate((el) => {
    el.scrollTop = 300
  })
  await expect.poll(() => page.locator('.cw-main').evaluate((el) => el.scrollTop)).toBe(300)
  await page.locator('.cw-submenu').getByRole('link', { name: '合作房源', exact: true }).click()
  await page.getByRole('main').getByRole('link', { name: '寻找合作', exact: true }).click()
  await expect(page.locator('.cm-pagination')).toContainText('第 2 / 3 页')
  await expect.poll(() => page.locator('.cw-main').evaluate((el) => el.scrollTop)).toBe(300)
  await page.getByRole('combobox', { name: '出租方式', exact: true }).selectOption('ROOM')
  await expect(page.locator('.cm-pagination')).toContainText('第 1 / 1 页')
  await page.getByRole('button', { name: '租金从低到高' }).click()
  await expect
    .poll(() =>
      state.calls
        .filter((c) => c.path.endsWith('/properties'))
        .at(-1)
        ?.query.get('sort'),
    )
    .toBe('rent')
  await page.getByRole('button', { name: '重置', exact: true }).click()
  await page.getByRole('combobox', { name: '区域', exact: true }).selectOption('滨江区')
  await page.getByRole('combobox', { name: '区域', exact: true }).selectOption('西湖区')
  await expect(page.locator('.cd-card').first()).toContainText('西湖区')
  await expect(page.getByRole('searchbox')).toHaveCount(0)
  expect(state.calls.filter(c => c.path.endsWith('/properties')).every(c => !c.query.has('keyword'))).toBe(true)
  expect(state.errors).toEqual([])
})

test('提交选中房间，失败保留报价并复用 UUID，成功后仅移除该对象', async ({ page }) => {
  const state = await fixture(page, { failOffer: true })
  await page.goto('/creator/discover')
  await page.getByRole('article', { name: '梧桐公寓' }).getByRole('button').click()
  const drawer = page.getByRole('dialog', { name: '申请合作', exact: true })
  await drawer.getByRole('radio', { name: /北向次卧/ }).check()
  await drawer.getByLabel('到场奖励（元）').fill('30')
  await expect(drawer.locator('.cm-estimate')).toContainText('29.82')
  await drawer.getByRole('button', { name: '提交合作申请' }).click()
  await expect(drawer.getByRole('alert')).toContainText('服务暂不可用')
  await drawer.getByRole('button', { name: '提交合作申请' }).click()
  await expect(page.getByRole('dialog', { name: '申请已提交' })).toBeVisible()
  const writes = state.calls.filter((c) => c.method === 'POST')
  expect(writes).toHaveLength(2)
  expect(writes[0]?.body).toEqual(writes[1]?.body)
  expect(writes[0]?.body).toMatchObject({ unitId: 82, arrivalFen: 3000, dealFen: 100000 })
  await page.getByRole('button', { name: '继续寻找' }).click()
  await expect(page.getByRole('article', { name: '梧桐公寓' })).toContainText('1 间可申请')
  await expect(page.getByRole('article', { name: '梧桐公寓' })).toContainText('2,200')
  await page.getByRole('link', { name: '查看进度' }).click()
  await expect(page).toHaveURL('/creator/cooperations?status=PENDING')
  await expect(page.locator('.cm-cooperation-table')).toContainText('北向次卧')
  await expect(page.getByRole('link', { name: '发布推广帖', exact: true })).toHaveCount(1)
  expect(state.errors).toEqual([])
})

test('房源在申请时失效会阻止旧对象重试，重新核对后可选择剩余房间', async ({ page }) => {
  const state = await fixture(page, { stale: true })
  await page.goto('/creator/discover')
  await page.getByRole('article', { name: '梧桐公寓' }).getByRole('button').click()
  const drawer = page.getByRole('dialog')
  await drawer.getByRole('button', { name: '提交合作申请' }).click()
  await expect(drawer.getByRole('alert')).toContainText('已经出租')
  await expect(drawer.getByRole('button', { name: '提交合作申请' })).toBeDisabled()
  await drawer.getByRole('button', { name: '重新核对房源' }).click()
  await expect(drawer.getByRole('radio')).toHaveCount(1)
  await expect(drawer.getByRole('radio', { name: /北向次卧/ })).toBeChecked()
  await drawer.getByRole('button', { name: '提交合作申请' }).click()
  expect(state.calls.filter((c) => c.method === 'POST').at(-1)?.body.unitId).toBe(82)
})

test('加载错误、空状态、曾合作开关与图片失败都有可操作回退', async ({ page }) => {
  await fixture(page, { failList: true, failPhoto: true })
  await page.goto('/creator/discover')
  await expect(page.getByRole('alert')).toContainText('服务暂不可用')
  await page.getByRole('button', { name: '重新加载房源' }).click()
  await expect(page.locator('.cd-photo-fallback')).toHaveCount(3)
  await expect(page.locator('.cd-card').getByRole('button', { name: '申请合作' })).toHaveCount(3)
  await page.getByLabel('包含曾合作房源').check()
  await expect(page.getByRole('article', { name: '西溪小筑' })).toContainText('曾合作')
  await page.getByRole('combobox', { name: '月租范围' }).selectOption('400000-')
  await expect(page.getByRole('heading', { name: '暂时没有符合条件的房源' })).toBeVisible()
  await page.getByRole('button', { name: '重置筛选' }).click()
  await expect(page.locator('.cd-card')).toHaveCount(3)
})

test('兼容旧对象链接，1280 和 1440 桌面无溢出且操作区可见', async ({ page }) => {
  await fixture(page)
  await page.goto('/creator/cooperations?unitId=81')
  await expect(page).toHaveURL('/creator/discover?unitId=81')
  await expect(page.getByRole('dialog')).toBeVisible()
  for (const width of [1440, 1280]) {
    await page.setViewportSize({ width, height: 1040 })
    expect(await page.locator('.cw-main').evaluate((el) => el.scrollWidth <= el.clientWidth)).toBe(true)
    expect(
      await page
        .locator('.cm-drawer-footer')
        .evaluate((el) => el.getBoundingClientRect().bottom <= innerHeight),
    ).toBe(true)
  }
  await page.keyboard.press('Escape')
  expect(
    await page
      .locator('.cd-grid')
      .evaluate((el) => getComputedStyle(el).gridTemplateColumns.split(' ').length),
  ).toBe(2)
})

test('窄屏合作发现恢复已存地区并忽略旧关键词', async ({page}) => {
  const state = await fixture(page)
  await page.setViewportSize({width:390,height:900})
  await page.addInitScript(id => sessionStorage.setItem('enjoy-rent.creator-discovery.'+id,JSON.stringify({
    filters:{ city:'杭州',district:'西湖区',mode:'',budget:'',sort:'recommended',includePast:false,keyword:'不存在' },page:1,scroll:0
  })),viewer.id)
  await page.goto('/creator/discover?q=旧词&keyword=旧词')
  await expect(page.locator('.cd-card')).toHaveCount(2)
  await page.getByRole('combobox',{name:'出租方式',exact:true}).selectOption('ROOM')
  await expect(page.locator('.cd-card')).toHaveCount(1)
  await expect(page.getByRole('searchbox')).toHaveCount(0)
  expect(state.calls.filter(c=>c.path.endsWith('/properties')).every(c=>!c.query.has('keyword') && !c.query.has('q'))).toBe(true)
  await expect(page.locator('.cd-card').first()).toBeInViewport()
})
