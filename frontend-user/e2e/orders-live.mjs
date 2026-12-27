// OrdersDesktopLiveIT supplies a fresh database, temporary media and short-lived accounts.
import { chromium, expect } from '@playwright/test'
import { preview } from 'vite'
import { resolve } from 'node:path'
import { mkdir } from 'node:fs/promises'

const apiBase = 'http://127.0.0.1:' + Number(process.argv[2])
const fixture = JSON.parse(process.env.ORDERS_FIXTURE)
const { accepted, paid, vacant, contract, offline, visitDay } = fixture
const lab = apiBase === 'http://127.0.0.1:24200' ? await (await import('./lab-live.mjs')).supervised('orders') : null
const server = lab ? null : await preview({
  root: resolve('frontend-user'), configFile: false, logLevel: 'error',
  preview: { host: '127.0.0.1', port: 0, proxy: { '/api': apiBase, '/ws': { target: apiBase, ws: true } } },
})
const base = lab?.base ?? 'http://127.0.0.1:' + server.httpServer.address().port
const output = lab?.out ?? resolve('.local/it-browser/orders')
let browser
try {
  await mkdir(output, { recursive: true })
  browser = await chromium.launch({ headless: true, channel: process.platform === 'win32' ? 'msedge' : undefined })
  const page = await browser.newPage({ viewport: { width: 1440, height: 960 }, timezoneId: 'Asia/Shanghai' })
  lab?.observe(page)
  const errors = []
  page.on('pageerror', error => errors.push(error.message))
  const go = path => page.goto(base + path)
  const btn = name => page.getByRole('button', { name, exact: typeof name === 'string' })
  const digits = new Intl.NumberFormat('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
  const amount = fen => '¥' + digits.format(fen / 100)
  async function shot(name) {
    await page.evaluate(async () => {
      await document.fonts.ready
      await Promise.all([...document.querySelectorAll('.orders-content img')].map(img => img.decode()))
      document.getElementById('main')?.scrollTo(0, 0)
    })
    await page.screenshot({ path: resolve(output, name + '.png'), animations: 'disabled', ...lab?.shield(page) })
  }
  async function login(username) {
    const response = await fetch(apiBase + '/api/auth/login', {
      method: 'POST', headers: { 'Content-Type':'application/json' },
      body: JSON.stringify({ username, password: process.env.ORDERS_PASSWORD }),
    })
    expect(response.status).toBe(200)
    const auth = (await response.json()).data
    lab?.sessions.add(auth.refreshToken)
    return auth.accessToken
  }
  const token = await login(process.env.ORDERS_USERNAME)
  const owner = await login(process.env.ORDERS_OWNER)
  async function get(path, authorization = token) {
    const response = await fetch(apiBase + path, { headers: { Authorization:'Bearer ' + authorization } })
    expect(response.status, path).toBe(200)
    return (await response.json()).data
  }
  async function readMutation(path, action) {
    const pending = page.waitForResponse(r => r.request().method() === 'POST' && new URL(r.url()).pathname === path)
    await action()
    const res = await pending
    expect(res.status(), path).toBe(200)
    return (await res.json()).data
  }
  const calendar = await get('/api/bookings/calendar?month=' + visitDay.slice(0,7))
  expect(calendar.map(b => b.id)).toEqual(expect.arrayContaining([accepted.id, paid.id]))
  expect(await get('/api/bookings/calendar?month=' + visitDay.slice(0,7), owner)).toEqual([])
  const detail = page.getByRole('article', { name:'选中预约详情' })
  await go('/service/notices/' + fixture.notice + '/booking/' + accepted.id)
  await page.getByLabel('用户名', {exact:true}).fill(process.env.ORDERS_USERNAME)
  await page.getByLabel('密码', {exact:true}).fill(process.env.ORDERS_PASSWORD)
  await btn('登录').click()
  await page.getByRole('link', {name:'在我的订单中查看'}).click()
  await expect(detail).toContainText('晴川里')
  await expect(detail).not.toContainText('3 幢 201 室')
  await btn(new RegExp('16:30.*栖湖公寓')).click()
  await expect(detail).toContainText('南向两居')
  await expect(detail).toContainText('栖湖公寓 3 幢 201 室')
  await expect(detail).toContainText('16:30')
  await shot('bookings')
  await page.setViewportSize({width:1280,height:900})
  await expect(detail).toBeInViewport()
  await shot('bookings-1280')
  await page.setViewportSize({width:1440,height:960})
  await btn('下个月').click()
  const visitMonth = Number(visitDay.slice(5,7))
  await expect(page.locator('.ob-month-title > strong')).toHaveText(String(visitMonth % 12 + 1))
  await btn('上个月').click()
  await expect(page.locator('.ob-month-title > strong')).toHaveText(String(visitMonth))
  await btn(new RegExp('10:00.*晴川里')).click()
  await expect(detail).toContainText('东庭一居')
  await btn('支付预约款').click()
  await expect(page.locator('.ob-amount')).toContainText(amount(5000))
  await shot('deposit')
  const payment = await readMutation('/api/demo/bookings/' + accepted.id + '/pay', () => btn(/^确认模拟支付/).click())
  expect(payment.paymentStatus).toBe('PAID')
  await expect(detail).toContainText('晴川里 3 幢 201 室')
  await btn('出示到场码').click()
  const code = page.locator('.ob-code')
  await expect(code).toHaveText(/^[\da-f]{32}$/)
  const previousCode = await code.textContent()
  await shot('arrival')
  const regenerated = await readMutation('/api/bookings/' + accepted.id + '/arrival-code', () => btn('重新生成').click())
  expect(regenerated.code).toMatch(/^[\da-f]{32}$/)
  expect(regenerated.code).not.toBe(previousCode)
  await expect(code).toHaveText(regenerated.code)
  await btn('返回看房预约').click()
  await btn('取消预约').click()
  await page.getByRole('textbox',{name:'取消原因'}).fill('我的行程发生变动，申请取消此次看房预约。')
  await shot('cancel')
  const cancelled = await readMutation('/api/bookings/' + accepted.id + '/cancel', () => btn('确认取消预约').click())
  expect(cancelled.status).toBe('CANCELLED')
  expect(cancelled.paymentStatus).toBe('REFUNDED')
  await expect(detail).toContainText('已取消')

  await page.getByRole('link',{name:'预约看房', exact:true}).click()
  const units = page.getByRole('combobox', {name:'出租单元'})
  await expect(units).toBeEnabled()
  while (!(await units.locator('option[value="'+vacant.unitId+'"]').count())) {
    const next = page.locator('.ob-unit-picker').getByRole('button', {name:'下一页'})
    await expect(next).toBeEnabled()
    await Promise.all([page.waitForResponse(r => r.url().includes('/api/properties?')), next.click()])
    await expect(units).toBeEnabled()
  }
  await page.getByRole('combobox',{name:'出租单元'}).selectOption(String(vacant.unitId))
  await page.getByLabel('希望看房日期').fill(visitDay)
  await page.getByLabel('希望看房时间',{exact:true}).fill('15:20')
  await expect(btn('提交预约')).toBeEnabled()
  await btn('放弃填写').click()
  await go('/homes/' + vacant.propertyId + '?unitId=' + vacant.unitId)
  await page.getByRole('link',{name:'预约整套看房'}).click()
  await expect(page.locator('.ob-unit-fixed')).toContainText(vacant.name)
  await page.getByLabel('希望看房日期').fill(visitDay)
  await page.getByLabel('希望看房时间',{exact:true}).fill('15:20')
  await shot('new-booking')
  const created = await readMutation('/api/bookings', () => btn('提交预约').click())
  expect(created.unitId).toBe(vacant.unitId)
  await expect(detail).toContainText(vacant.name)

  await go('/orders?kind=intents&id=' + offline.id)
  await expect(page.locator('.oi-detail')).toContainText('花溪坊')
  await expect(page.locator('.oi-detail')).toContainText('未提交凭证')
  await shot('intents')
  await btn('提交成交凭证').click()
  await page.getByLabel('已完成线下签约').check()
  await page.getByLabel('已支付首笔租金').check()
  await expect(btn('提交本人确认')).toBeDisabled()
  await page.locator('input[type=file]').setInputFiles(resolve('docs/designs/creator-workspace-assets/interior.jpg'))
  await expect(btn('提交本人确认')).toBeEnabled()
  await shot('evidence')
  const review = await readMutation('/api/intents/' + offline.id + '/confirm', () => btn('提交本人确认').click())
  expect(review.status).toBe('REVIEW')
  expect(review.tenantConfirmed).toBe(true)
  const ownerResult = await get('/api/intents/' + offline.id,owner)
  expect(ownerResult.tenantEvidence ?? []).toHaveLength(0)
  await expect(page.locator('.oi-detail')).toContainText('已确认')

  await go('/orders?kind=intents&id=' + contract.intentId)
  await expect(btn('提交成交凭证')).toHaveCount(0)
  await page.getByRole('link',{name:'查看线上合同与租金账单'}).click()
  await btn('查看并签署合同').click()
  await expect(page.getByLabel('合同原文')).toContainText(process.env.ORDERS_USERNAME)
  await expect(btn('确认签署合同')).toBeDisabled()
  await page.getByRole('checkbox').check()
  await shot('sign')
  const signed = await readMutation('/api/contracts/' + contract.id + '/sign', () => btn('确认签署合同').click())
  expect(signed.tenantSignature).toBe(process.env.ORDERS_USERNAME)
  await expect(btn('模拟支付首期租金')).toBeVisible()
  await shot('leases')
  const [first, second] = signed.bills
  const net = first.amountFen - signed.availableCreditFen
  expect(first.amountFen).toBe(318000)
  expect(signed.availableCreditFen).toBe(5000)
  await go('/orders?kind=leases&billId=' + second.id)
  await expect(page.locator('.ol-transaction')).toContainText('请先支付前一期账单')
  await expect(btn(/^确认模拟支付/)).toHaveCount(0)
  await go('/orders?kind=leases&billId=' + first.id)
  await expect(btn(/^确认模拟支付/)).toContainText(amount(net))
  await expect(btn(/^确认模拟支付/)).toBeEnabled()
  await expect(page.locator('.ol-transaction')).toContainText('优惠券抵扣')
  await shot('bill')
  const settled = await readMutation('/api/demo/rent-bills/' + first.id + '/pay', () => btn(/^确认模拟支付/).click())
  expect(settled.status).toBe('ACTIVE')
  expect(settled.bills[0]).toMatchObject({ status:'PAID', paidFen:net, creditFen:5000 })
  await expect(page.locator('.ol-detail')).toContainText('已支付')
  await page.reload()
  await expect(page.locator('.ol-detail')).toContainText('已支付')
  expect((await get('/api/contracts/' + contract.id)).bills[0].paidFen).toBe(313000)
  await go('/orders?kind=leases&billId=' + second.id)
  await expect(btn(/^确认模拟支付/)).toContainText(amount(second.amountFen))
  const next = await readMutation('/api/demo/rent-bills/' + second.id + '/pay', () => btn(/^确认模拟支付/).click())
  expect(next.bills[1]).toMatchObject({ status:'PAID', paidFen:second.amountFen, creditFen:0 })
  await expect(page.locator('.ol-detail')).toContainText('已支付')
  expect(errors).toEqual([])
  console.log('ORDERS_DESKTOP_OK screenshots=11 calendar=same-day-two visits=new,paid,code-regenerated,cancelled-refunded offline=REVIEW online=ACTIVE first=318000-5000=313000')
} finally {
  if (browser) await browser.close()
  await server?.close()
  await lab?.finish()
}
