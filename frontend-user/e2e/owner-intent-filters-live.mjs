// Driven by OrdersDesktopLiveIT against its isolated Spring server and database.
import { chromium, expect } from '@playwright/test'
import { preview } from 'vite'
import { resolve } from 'node:path'
import { randomUUID } from 'node:crypto'

const target = 'http://127.0.0.1:' + Number(process.argv[2])
const lab = target === 'http://127.0.0.1:24200' ? await (await import('./lab-live.mjs')).supervised('owner-intents') : null
const protocol = []
const f = JSON.parse(process.env.INTENT_FIXTURE)
async function api(path, token, body, expected = 200, method = body === undefined ? 'GET' : 'POST', workspace = 'PERSONAL') {
  const response = await fetch(target + path, {
    method,
    headers: {
      'X-Chat-Workspace': workspace,
      ...(token ? { Authorization: 'Bearer ' + token } : {}),
      ...(body !== undefined ? { 'Content-Type': 'application/json' } : {}),
    },
    body: body === undefined ? undefined : JSON.stringify(body),
  })
  const result = await response.json()
  if (lab) protocol.push({method,path:path.split('?')[0],expected,status:response.status,request:response.headers.get('x-request-id')})
  if (result.data?.refreshToken) lab?.sessions.add(result.data.refreshToken)
  expect(response.status, path + ' ' + result.message).toBe(expected)
  return result.data
}
async function login(account) {
  return (
    await api('/api/auth/login', null, {
      username: account.username,
      password: process.env.INTENT_TEST_PASSWORD,
    })
  ).accessToken
}
let browser, server
try {
const owner = await login(f.owner),
  other = await login(f.other),
  tenant = await login(f.tenants[1])
const path = (kind) => '/api/owner/workspace/intents/' + kind + '-options?'
const options = (kind, args = '', token = owner) => api(path(kind) + args, token)
const list = (args) => api('/api/intents?perspective=owner&size=4&' + args, owner)
const pid = f.homes[0].propertyId,
  tid = f.tenants[0].id,
  pair = 'propertyId=' + pid + '&tenantUserId=' + tid
expect((await list('propertyId=' + pid)).total).toBe(2)
expect((await list('tenantUserId=' + tid)).total).toBe(2)
expect((await list(pair)).items.map((i) => i.id)).toEqual([f.first])
expect((await list('propertyId=' + f.homes[5].propertyId + '&tenantUserId=' + tid)).total).toBe(0)
expect((await list('keyword=' + encodeURIComponent('青禾'))).total).toBe(2)
expect((await list('keyword=' + encodeURIComponent('#' + f.first))).items[0].id).toBe(f.first)
await api('/api/intents?perspective=owner&propertyId=' + f.foreign.propertyId, owner, undefined, 404)
await api('/api/intents?perspective=owner&tenantUserId=' + f.stranger.id, owner, undefined, 404)
await api(path('tenant'), tenant, undefined, 403)
const allHomes = await options('property', 'size=50')
expect(allHomes.total).toBe(7)
expect(new Set(allHomes.items.map((o) => o.id)).size).toBe(7)
expect(Date.parse(allHomes.items.find((o) => o.id === pid).activityAt)).toBe(Date.parse('2025-02-10T10:00:00Z'))
expect((await list('propertyId=' + pid)).items.map((i) => i.home.unitName)).toEqual(['东向次卧', '东向主卧'])
expect(allHomes.items.slice(0, 4).map((o) => o.id)).toEqual(
  f.homes
    .slice(0, 4)
    .map((o) => o.propertyId)
    .reverse(),
)
expect(allHomes.items.slice(-2).map((o) => o.id)).toEqual([f.homes[6].propertyId, f.homes[5].propertyId])
expect((await options('property', 'q=' + encodeURIComponent('文新街道梧桐里'))).total).toBe(1)
expect((await options('property', 'q=' + encodeURIComponent('东向次卧'))).items.map((o) => o.id)).toEqual([
  pid,
])
const historicalHome = '/api/owner/properties/' + f.homes[4].propertyId
const current = await api(historicalHome, owner)
const history = await api(historicalHome + '/revisions', owner)
const revised = { ...history.items[0].snapshot.input, title: '河景北岸阳台', ownershipFileId: f.proof }
await api(historicalHome, owner, { version: current.version, content: revised }, 200, 'PUT')
expect((await options('property', 'q=' + encodeURIComponent('北岸阳台'))).items.map((o) => o.id)).toEqual([
  current.id,
])
const afterEdit = await options('property', 'size=50')
expect(afterEdit.items.map((o) => [o.id, o.activityAt])).toEqual(
  allHomes.items.map((o) => [o.id, o.activityAt]),
)
const people = await options('tenant', 'size=50')
expect(people.total).toBe(6)
expect(Date.parse(people.items.find(t=>t.id===tid).activityAt)).toBe(Date.parse('2025-04-02T08:00:00Z'))
expect(people.items.slice(0, 4).map((o) => o.id)).toEqual([
  tid,
  f.tenants[3].id,
  f.tenants[2].id,
  f.tenants[1].id,
])
expect(people.items.slice(4).every((o) => o.activityAt === null)).toBe(true)
expect(JSON.stringify(people)).not.toContain('不返回给筛选接口的正文')
await api(path('property') + 'snapshotToken=' + allHomes.snapshotToken, other, undefined, 410)
await api(path('tenant') + 'snapshotToken=' + allHomes.snapshotToken, owner, undefined, 410)

// A new message and a booking change the next opening, not pages of the current snapshot.
const chat = await api('/api/conversations', tenant, { contextType: 'PROPERTY', contextId: pid })
await api('/api/conversations/' + chat.id + '/messages', owner, {
  body: '可以约周末看房。',
  requestId: randomUUID(),
}, 200, 'POST', 'OWNER')
expect(
  (await options('tenant', 'snapshotToken=' + people.snapshotToken + '&page=2&size=2')).items.map(
    (o) => o.id,
  ),
).toEqual(people.items.slice(2, 4).map((o) => o.id))
expect((await options('tenant')).items[0].id).toBe(f.tenants[1].id)
const freshHome = f.homes[6]
const currentUnit = lab ? (await api('/api/rent-assistant/units/check', tenant, [freshHome.unitId]))[0].unit : null
const visit = await api('/api/bookings', tenant, {
  unitId: freshHome.unitId,
  ...(lab && {propertyId:currentUnit.propertyId, revision:currentUnit.revision, monthlyRentFen:currentUnit.monthlyRentFen}),
  startsAt: new Date(Date.now() + 7200000).toISOString(),
  requestId: randomUUID(),
})
const created = (await options('property')).items[0]
expect(created.id).toBe(freshHome.propertyId)
expect(created.bookingStatus).toBe('REQUESTED')
await api('/api/bookings/' + visit.id + '/accept', owner, { version: visit.version, reason: '确认接待时间' })
const accepted = (await options('property')).items[0]
expect(accepted.bookingStatus).toBe('ACCEPTED')
expect(Date.parse(accepted.activityAt)).toBeGreaterThan(Date.parse(created.activityAt))
await api('/api/demo/bookings/' + visit.id + '/pay', tenant, {})
const paid = (await options('property')).items[0]
expect(paid.bookingStatus).toBe('PAID')
await api('/api/bookings/' + visit.id + '/arrival-code', tenant, {})
await api('/api/demo/bookings/' + visit.id + '/pay', tenant, {})
expect((await options('property')).items[0].activityAt).toBe(paid.activityAt)
expect(
  (await options('property', 'snapshotToken=' + allHomes.snapshotToken + '&page=2&size=4')).items.map(
    (o) => o.id,
  ),
).toEqual(allHomes.items.slice(4).map((o) => o.id))
console.log(
  'HTTP verified: property=7 tenant=6 property-only=2 tenant-only=2 intersection=1 empty=0, role isolation, stable snapshots and status transitions.',
)

if (!lab) server = await preview({
  root: resolve('frontend-user'),
  configFile: false,
  preview: { host: '127.0.0.1', port: 0, proxy: { '/api': target, '/ws': { target, ws: true } } },
})
  browser = await chromium.launch({ channel: process.platform === 'win32' ? 'msedge' : undefined })
  const page = await browser.newPage({ viewport: { width: 1440, height: 960 }, colorScheme: 'dark' })
  lab?.observe(page)
  const base = lab?.base ?? 'http://127.0.0.1:' + server.httpServer.address().port
  const errors = []
  page.on('pageerror', (e) => errors.push(e.message))
  await page.goto(base + '/owner/bookings?tab=intents')
  await page.getByLabel('用户名', { exact: true }).fill(f.owner.username)
  await page.getByLabel('密码', { exact: true }).fill(process.env.INTENT_TEST_PASSWORD)
  await page.getByRole('button', { name: '登录', exact: true }).click()
  await page.waitForURL(
    (url) => url.pathname === '/owner/bookings' && url.searchParams.get('tab') === 'intents',
  )
  const reg = page.getByRole('complementary', { name: '意向记录' }),
    dialog = page.getByRole('dialog')
  const detail = page.locator('.oi-layout .fu-detail')
  const btn = (scope, name) => scope.getByRole('button', { name, exact: true })
  const open = async (label) => {
    await reg.getByRole('button', { name: new RegExp('^选择' + label) }).click()
    await expect(dialog.getByRole('radio').first()).toBeVisible()
  }
  const selectOption = async (name) => {
    const item = dialog.getByRole('radio', { name, exact: true })
    while (!(await item.count())) {
      const next = btn(dialog, '下一页')
      await expect(next).toBeEnabled()
      await Promise.all([page.waitForResponse(r => r.url().includes('-options?')), next.click()])
      await expect(dialog.locator('.oi-columns')).toBeVisible()
      await expect(dialog.getByRole('radio').first()).toBeEnabled()
    }
    await item.check()
  }
  const choose = async (label, name) => {
    await open(label)
    await selectOption(name)
    await btn(dialog, '应用筛选').click()
  }
  const total = async (n) => expect(reg.locator('header small')).toHaveText(n + ' 笔')
  const capture = async (name) => {
    await page.screenshot({
      ...lab?.shield(page),
      path: resolve(lab?.out ?? resolve('.local/it-browser'), 'owner-intents-' + name + '.png'),
      animations: 'disabled',
    })
  }
  async function checkLayout() {
    await expect(reg.getByRole('searchbox')).toHaveCount(0)
    const left = await detail.boundingBox(),
      right = await reg.boundingBox()
    expect(left.x + left.width).toBeLessThan(right.x)
    expect(
      await detail.locator('.oi-cover-copy h3').evaluate((el) => parseFloat(getComputedStyle(el).fontSize)),
    ).toBeGreaterThanOrEqual(32)
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true)
  }
  await total(7)
  await expect(detail).toContainText('梧桐里')
  await checkLayout()
  await capture('overview-1440')
  await btn(reg, '下一页').click()
  await expect(reg.locator('.oi-page-nav')).toContainText('第 2 / 2 页')
  await open('房源')
  await expect(dialog).toContainText('共 7 套')
  await capture('properties-1440')
  await btn(dialog, '下一页').click()
  await dialog.getByRole('radio', { name: '梧桐里', exact: true }).check()
  await capture('property-page-1440')
  await btn(dialog, '上一页').click()
  await expect(dialog.locator('footer')).toContainText('梧桐里')
  await btn(dialog, '应用筛选').click()
  await total(2)
  await expect(reg.locator('.oi-page-nav')).toHaveCount(0)
  await capture('property-only-1440')
  await open('租客')
  await expect(dialog).toContainText('共 6 位')
  await btn(dialog, '下一页').click()
  await dialog.getByRole('radio', { name: '何先生' }).check()
  await expect(dialog).toContainText('暂无聊天记录')
  await capture('tenant-page-1440')
  await page.keyboard.press('Escape')
  await total(2)
  await open('租客')
  await capture('tenants-1440')
  await dialog.getByRole('radio', { name: '沈女士' }).check()
  await btn(dialog, '应用筛选').click()
  await total(1)
  await expect(detail).toContainText('沈女士')
  await capture('intersection-1440')
  await open('房源')
  await selectOption('南园新里')
  await btn(dialog, '取消').click()
  await total(1)
  await choose('房源', '南园新里')
  await total(0)
  await expect(page.getByText('该房源与租客暂无成交意向')).toBeVisible()
  await expect(detail).toHaveCount(0)
  await expect(btn(reg, '移除租客条件')).toBeVisible()
  await capture('empty-1440')
  await btn(page.locator('.oi-empty-detail'), '移除租客条件').click()
  await total(0)
  await btn(page.locator('.oi-empty-detail'), '清空筛选').click()
  await total(7)
  await choose('租客', '沈女士')
  await total(2)
  await choose('房源', '南园新里')
  await total(0)
  await btn(reg, '移除房源条件').click()
  await total(2)
  await capture('tenant-only-1440')
  await choose('房源', '梧桐里')
  await total(1)
  await page.setViewportSize({ width: 1280, height: 900 })
  await checkLayout()
  await capture('intersection-1280')
  await btn(reg, '清空筛选').click()
  await total(7)
  await expect(reg.getByRole('searchbox')).toHaveCount(0)
  await page.goto(base + '/owner/bookings?tab=intents&id=' + f.first)
  await expect(page.getByRole('heading', { name: new RegExp('成交意向 #' + f.first) })).toBeVisible()
  await expect(page.getByRole('button', { name: '确认签约与首租凭证' })).toBeVisible()
  expect(errors).toEqual([])
  if (lab) {
    const current = await api('/api/bookings/' + visit.id, tenant)
    const cancelled = await api('/api/bookings/' + visit.id + '/cancel',tenant,{version:current.version,reason:'完成筛选核对，申请取消并退款。'})
    // The visit was scheduled exactly two hours out. After navigation, cancellation always needs review.
    expect(cancelled).toMatchObject({status:'REVIEW',paymentStatus:'PAID'})
  }
  console.log(
    'Browser verified: both filter orders, paging + apply/cancel/Esc, independent removal, empty recovery, deep link, 1440/1280.',
  )
} finally {
  await browser?.close()
  await server?.close()
  if (lab) {
    const {writeFile} = await import('node:fs/promises')
    await writeFile(resolve(lab.out,'protocol.json'),JSON.stringify(protocol,null,2))
    await lab.finish()
  }
}
