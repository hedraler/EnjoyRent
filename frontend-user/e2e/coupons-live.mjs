// Browser, real JWTs, real Spring HTTP, isolated MySQL and Redis. No responses are synthesized.
import { chromium, expect } from '@playwright/test'
import { preview } from 'vite'
import { resolve } from 'node:path'
const serverBase = 'http://127.0.0.1:' + Number(process.argv[2])
const lab = serverBase === 'http://127.0.0.1:24200' ? await (await import('./lab-live.mjs')).supervised('coupons') : null
const server = lab ? null : await preview({
  root: resolve('frontend-user'),
  configFile: false,
  logLevel: 'error',
  preview: {
    host: '127.0.0.1',
    port: 0,
    proxy: { '/api': serverBase, '/ws': { target: serverBase, ws: true } },
  },
})
const base = lab?.base ?? 'http://127.0.0.1:' + server.httpServer.address().port
const search = '[role="search"],input[type="search"],input[placeholder*="搜索"]'
let browser
async function login(page, name, path) {
  await page.goto(base + '/login?redirect=' + encodeURIComponent(path))
  await page.getByLabel('用户名', { exact: true }).fill(name)
  await page.getByLabel('密码', { exact: true }).fill(process.env.COUPON_PASSWORD)
  await page.getByRole('button', { name: '登录', exact: true }).click()
  await expect(page).toHaveURL(base + path)
}
async function layout(page) {
  await expect(page.locator(search)).toHaveCount(0)
  expect(
    await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1),
    'page fits viewport',
  ).toBe(true)
}
const button = (p, name) => p.getByRole('button', { name, exact: true })
try {
  browser = await chromium.launch({
    headless: true,
    channel: process.platform === 'win32' ? 'msedge' : undefined,
  })
  for (const f of JSON.parse(process.env.COUPON_FIXTURES)) {
    const viewport = { width: f.width, height: f.width === 390 ? 844 : 960 },
      owner = await browser.newPage({ viewport, timezoneId: 'Asia/Shanghai' }),
      tenant = await browser.newPage({ viewport, timezoneId: 'Asia/Shanghai' })
    lab?.observe(owner)
    lab?.observe(tenant)
    const errors = []
    for (const p of [owner, tenant]) p.on('pageerror', (e) => errors.push(e.message))
    const name = '明月里首租礼遇',
      home = '/homes/' + f.home + '?unitId=' + f.unit
    await login(owner, f.owner, '/owner/coupons')
    await button(owner, '创建活动').click()
    await owner.getByLabel('活动名称').fill('首租草稿')
    await owner.getByLabel('原账单门槛（元）').fill('3000')
    await owner.getByLabel('优惠面额（元）').fill('200')
    await owner.getByLabel('发行量（张）').fill('1')
    const field = (delta) => new Date(Date.now() + delta * 86400000 + 8 * 3600000).toISOString().slice(0, 16)
    await owner.getByLabel('领券开始').fill(field(-30))
    await owner.getByLabel('领券结束').fill(field(30))
    await owner.getByLabel('用券截止').fill(field(45))
    await button(owner, '保存草稿').click()
    await button(owner, '编辑草稿').click()
    await owner.getByLabel('活动名称').fill(name)
    await button(owner, '保存草稿').click()
    await expect(owner.getByRole('heading', { name })).toBeVisible()
    await button(owner, '预览并发布').click()
    const confirmation = owner.getByRole('dialog', { name:'确认发布活动' })
    await expect(confirmation).toContainText(name)
    await button(confirmation, '确认发布').click()
    await expect(owner.getByText('活动已发布。', { exact: true })).toBeVisible()
    await expect(owner.locator('.coupon-card .badge')).toHaveText('进行中')
    const publicOffer = await owner.request.get(base + '/api/properties/' + f.home + '/coupons')
    expect(publicOffer.status()).toBe(200)
    expect((await publicOffer.json()).data[0]).toMatchObject({ name, state: 'AVAILABLE', claimId: null })
    await layout(owner)
    await login(tenant, f.tenant, home)
    await expect(tenant.getByRole('region', { name: '房东优惠券' })).toContainText(name)
    // Simulate one lost HTTP response. Subsequent polling must read the real persisted result.
    const seen = []
    tenant.on('request', r => {
      if (/\/api\/coupon-campaigns\/\d+\/claims(\/|$)/.test(r.url())) seen.push([r.method(),r.url()])
    })
    await tenant.route(/\/api\/coupon-campaigns\/\d+\/claims\/[\da-f-]+$/, (r) => r.abort('failed'), {
      times: 1,
    })
    await button(tenant, '领取优惠券').click()
    const receipt = tenant.getByRole('link', { name:'已领取 · 查看我的优惠券' })
    await expect(tenant.locator('.unit-coupon .unit-warning')).toBeVisible()
    await expect(button(tenant, '查询进度')).toBeEnabled()
    await button(tenant, '查询进度').click()
    await expect(receipt).toBeVisible()
    expect(seen.filter(([method]) => method === 'POST')).toHaveLength(1)
    expect(seen.filter(([method]) => method === 'GET').length).toBeGreaterThanOrEqual(2)
    expect(new Set(seen.filter(([method]) => method === 'GET').map(([,url]) => url)).size).toBe(1)
    await tenant.reload()
    await expect(receipt).toBeVisible()
    await layout(tenant)
    await receipt.click()
    await expect(tenant.locator('.ticket-card')).toContainText(f.owner)
    await layout(tenant)
    await button(owner, '停止发放').click()
    await button(owner, '确认停止').click()
    await expect(owner.getByText('提前停止', { exact: true })).toBeVisible()
    await tenant.goto(base + '/orders?kind=leases&id=' + f.contract + '&view=bill&billId=' + f.bill)
    const picker = tenant.locator('.bill-toggle')
    await expect(picker).toContainText('1 张可用')
    await picker.click()
    const match = tenant.locator('.bill-pick').filter({hasText: name})
    await expect(match).toBeEnabled()
    await match.click()
    await picker.click()
    await expect(tenant.locator('.ol-transaction')).toContainText(/预约款抵扣.*50\.00/s)
    await expect(tenant.locator('.ol-transaction')).toContainText(/优惠券抵扣.*200\.00/s)
    await expect(tenant.getByRole('button', { name: /确认模拟支付.*2,750\.00/ })).toBeEnabled()
    await layout(tenant)
    await tenant.getByRole('button', { name: /确认模拟支付.*2,750\.00/ }).scrollIntoViewIfNeeded()
    await tenant.screenshot({
      ...lab?.shield(tenant),
      path: resolve(lab?.out ?? resolve('.local/it-browser'), 'owner-coupons-' + (f.width === 390 ? 'mobile' : 'desktop') + '.png'),
      animations: 'disabled',
    })
    await tenant.getByRole('button', { name: /确认模拟支付.*2,750\.00/ }).click()
    await expect(tenant.getByText('本期租金已模拟支付。', { exact: true })).toBeVisible()
    await tenant.goto(base + '/me/coupons')
    await button(tenant, '已使用').click()
    await expect(tenant.locator('.ticket-card')).toContainText(name)
    await button(owner, '刷新统计').click()
    await expect(owner.locator('.coupon-stats div').filter({ hasText: '已用' }).locator('dd')).toHaveText('1')
    expect(errors).toEqual([])
    console.log(
      'COUPON_BROWSER width=' +
        f.width +
        ' published=true claimRetry=true stopped=true walletUsed=true gross=300000 credit=5000 discount=20000 paid=275000',
    )
    await tenant.close()
    await owner.close()
  }
} finally {
  await browser?.close()
  if (server) await server.close()
  await lab?.finish()
}
