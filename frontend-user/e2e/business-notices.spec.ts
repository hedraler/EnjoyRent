import { expect, test, type Page } from '@playwright/test'
import { readFileSync } from 'node:fs'
import { mockConversationSocket } from './conversation-fixture'
import type { BusinessNotice, Letter } from '../src/business-notices'
import type { Booking } from '../src/journey'
import type { LeaseContract, RentBill } from '../src/contracts'

const clock = '2026-11-27T02:45:00Z'
const tenant = { id: 42, username: '林舟', roles: ['TENANT', 'OWNER', 'CREATOR'] }
const photos = ['living-room', 'interior', 'bedroom'].map((name) =>
  readFileSync(`../docs/designs/creator-workspace-assets/${name}.jpg`),
)
async function fixture(page: Page, enabled = true) {
  const socket = await mockConversationSocket(page, tenant.id)
  await page.clock.install({ time: new Date(clock) })
  await page.addInitScript(
    (person) =>
      localStorage.setItem(
        'enjoy-rent.tokens',
        JSON.stringify({ accessToken: 'test', refreshToken: 'test', user: person }),
      ),
    tenant,
  )
  const writes: { path: string; body: Record<string, unknown> }[] = [],
    details: number[] = []
  const booking: Booking = {
    id: 62081,
    unitId: 17,
    propertyId: 8,
    tenantUserId: 42,
    ownerUserId: 51,
    title: '桂雨里',
    address: null,
    startsAt: '2026-11-28T06:30:00Z',
    status: 'ACCEPTED',
    version: 1,
    source: null,
    arrivalReservationId: null,
    paymentDeadline: '2026-11-27T02:57:00Z',
    paymentStatus: 'NONE',
    arrivedAt: null,
    reviewReason: '',
    createdAt: clock,
  }
  const makeBill = (id: number, periodNo: number, amountFen: number): RentBill => ({
    id,
    periodNo,
    periodStart: '2026-12-01',
    periodEnd: '2027-01-01',
    dueAt: '2026-11-27T08:35:00Z',
    amountFen,
    status: 'PENDING',
    paidAt: null,
    creditFen: 0,
    paidFen: 0,
    paymentId: null,
  })
  const first = makeBill(7421, 1, 280000),
    sixth = makeBill(7396, 6, 185000)
  const contract: LeaseContract = {
    id: 5342,
    intentId: 48,
    bookingId: 61952,
    unitId: 11,
    ownerUserId: 52,
    tenantUserId: 42,
    ownerUsername: '许女士',
    tenantUsername: '林舟',
    monthlyRentFen: 280000,
    startDate: '2026-12-01',
    endDate: '2027-12-01',
    termMonths: 12,
    paymentCycleMonths: 1,
    bodyText: '出租方 许女士\n承租方 林舟\n青禾里，月租 2,800 元。',
    bodySha256: 'a'.repeat(64),
    status: 'PENDING_SIGNATURE',
    version: 3,
    deadline: '2026-11-27T08:35:00Z',
    ownerSignedAt: '2026-11-26T08:35:00Z',
    tenantSignedAt: null,
    tenantSignature: null,
    availableCreditFen: 5000,
    bills: [first],
  }
  for (let month = 1; month < 12; month++) {
    const entry = makeBill(7421 + month, 1 + month, 280000)
    entry.periodStart = new Date(Date.UTC(2026, 11 + month, 1)).toISOString().slice(0, 10)
    entry.periodEnd = new Date(Date.UTC(2026, 12 + month, 1)).toISOString().slice(0, 10)
    contract.bills.push(entry)
  }
  const billContract = {
    ...contract,
    id: 4912,
    status: 'ACTIVE',
    bills: [{ ...makeBill(7291, 1, 185000), status: 'PAID', paidAt: clock }, sixth],
  }
  const rows: BusinessNotice[] = [
    {
      id: 1,
      title: '看房预约已确认',
      intro: '您有来自【桂雨里】的预约成功提示',
      kind: 'BOOKING',
      workspace: null,
      createdAt: clock,
      readAt: null,
    },
    ...['房东工作台', '创作者工作台'].map((workspace, i) => ({
      id: 2 + i,
      title: `来自【${workspace}】的业务消息提示`,
      intro: `请前往【${workspace}】进行查看`,
      kind: 'WORKSPACE' as const,
      workspace,
      createdAt: clock,
      readAt: null,
    })),
    {
      id: 4,
      title: '收到租赁合同签署邀请',
      intro: '您有来自【青禾里】的合同签署邀请',
      kind: 'CONTRACT',
      workspace: null,
      createdAt: '2026-11-26T08:35:00Z',
      readAt: clock,
    },
    {
      id: 5,
      title: '本期租金已到付款日',
      intro: '您有来自【枫桥公寓】的租金缴纳提醒',
      kind: 'RENT_BILL',
      workspace: null,
      createdAt: '2026-11-26T02:00:00Z',
      readAt: clock,
    },
  ]
  await page.route('**/api/**', async (route) => {
    const req = route.request(),
      url = new URL(req.url()),
      path = url.pathname
    const send = (data: unknown, status = 200) =>
      route.fulfill({ status, json: { code: status === 200 ? 0 : status, message: '记录不可用', data } })
    if (req.method() === 'POST') writes.push({ path, body: req.postDataJSON() })
    if (path === '/api/me') return send(tenant)
    const unread = rows.filter((n) => !n.readAt)
    if (path === '/api/me/unread-counts') return send({ notifications: unread.length, messages: 0 })
    if (path === '/api/me/business-notices') {
      const items = url.searchParams.get('onlyUnread') === 'true' ? unread : rows
      return send({ items, page: 1, size: 10, total: items.length, unreadTotal: unread.length })
    }
    if (path.startsWith('/api/me/business-notices/')) {
      const id = Number(path.split('/').at(-1))
      details.push(id)
      const n = rows.find((row) => row.id === id)
      if (!n || n.workspace) return send(null, 404)
      const c = id === 4 ? contract : id === 5 ? billContract : null
      const home = {
        title: id === 4 ? '青禾里' : id === 5 ? '枫桥公寓' : '桂雨里',
        unit: id === 4 ? '阳光一居' : '南向一居',
        city: '杭州',
        district: id === 4 ? '拱墅区' : '西湖区',
        community: id === 4 ? '小河' : '文新',
        photoId: id === 4 ? 12 : id === 5 ? 13 : 11,
        owner: '周女士',
      }
      const body =
        id === 1
          ? '房东已确认您的看房时间。请在确认后的 15 分钟内支付预约款，以保留本次看房安排。'
          : id === 4
            ? '房东已签署合同并向您发出邀请。'
            : '本期租金已到约定付款日，请核对账期和应付金额后完成支付。'
      const result: Letter = {
        notice: n,
        home,
        body,
        booking: c ? { ...booking, id: c.bookingId, title: home.title } : booking,
        intent: null,
        contract: c,
        billId: id === 5 ? 7396 : null,
        depositFen: 5000,
        deposits:
          booking.status === 'PAID'
            ? [{ id: 61, kind: 'PAY', reason: '', amountFen: 5000, createdAt: clock }]
            : [],
        paymentsEnabled: enabled,
      }
      return send(result)
    }
    if (/^\/api\/notifications\/\d+\/read$/.test(path)) {
      rows.find((n) => n.id === Number(path.split('/')[3]))!.readAt = clock
      return send(null)
    }
    if (/^\/api\/files\/1[123]\/content$/.test(path))
      return route.fulfill({ contentType: 'image/jpeg', body: photos[Number(path.split('/')[3]) - 11] })
    if (path === '/api/demo/bookings/62081/pay') {
      Object.assign(booking, { status: 'PAID', paymentStatus: 'PAID', address: '桂雨里 2 幢一楼大堂' })
      return send(booking)
    }
    if (path === '/api/bookings/62081/arrival-code')
      return send({ code: '0123456789abcdef'.repeat(2), expiresAt: '2026-11-27T02:55:00Z' })
    if (path === '/api/contracts/5342/sign') {
      Object.assign(contract, {
        status: 'SIGNED',
        tenantSignature: '林舟',
        tenantSignedAt: clock,
        version: 4,
      })
      return send(contract)
    }
    if (path === '/api/demo/rent-bills/7421/pay') {
      Object.assign(first, { status: 'PAID', paidAt: clock, creditFen: 5000, paidFen: 275000 })
      contract.status = 'ACTIVE'
      contract.availableCreditFen = 0
      return send(contract)
    }
    if (path === '/api/me/rent-bills/7421/coupons') return send([])
    if (path === '/api/demo/rent-bills/7396/pay') {
      Object.assign(sixth, { status: 'PAID', paidAt: clock, paidFen: 185000 })
      return send(billContract)
    }
    return send(null, 404)
  })
  return { writes, details, booking, socket, rows }
}
test('预约按钮定位本单，明确确认后支付，返回旧通知可查看安排和十分钟到场码', async ({ page }) => {
  const f = await fixture(page)
  await page.setViewportSize({ width: 1440, height: 960 })
  await page.goto('/service')
  await page.getByRole('button', { name: /看房预约已确认/ }).click()
  const dialog = page.getByRole('dialog')
  const go = dialog.getByRole('link', { name: '去支付预约款 ¥50.00' })
  await expect(go).toHaveAttribute('href', '/service/notices/1/booking/62081')
  await page.screenshot({ path: '../.local/business-notice-implemented.png' })
  await go.click()
  await expect(page.getByRole('heading', { name: '支付预约款' })).toBeVisible()
  expect(f.writes.filter((w) => w.path.endsWith('/pay'))).toHaveLength(0)
  await page.getByRole('button', { name: '确认模拟支付 ¥50.00' }).click()
  await expect(page.getByText('桂雨里 2 幢一楼大堂')).toBeVisible()
  await page.getByRole('link', { name: '返回通知详情' }).click()
  await expect(dialog.getByRole('link', { name: '查看看房安排' })).toBeVisible()
  await dialog.getByRole('link', { name: '查看看房安排' }).click()
  await page.getByRole('button', { name: '出示到场码' }).click()
  await expect(page.locator('.bn-code code')).toHaveText('0123456789abcdef'.repeat(2))
  await page.clock.fastForward(601000)
  await expect(page.locator('.bn-code')).toHaveCount(0)
  expect(f.writes.filter((w) => w.path.endsWith('/pay'))).toHaveLength(1)
})
test('勾选后签署，首期账单展示抵扣，支付后原信跳已生效合同', async ({ page }) => {
  const f = await fixture(page)
  await page.goto('/service?notice=4')
  await page.getByRole('link', { name: '查看并签署合同' }).click()
  const sign = page.getByRole('button', { name: '确认签署合同' })
  await expect(sign).toBeDisabled()
  await page.getByRole('checkbox').check()
  await sign.click()
  await expect(page.getByRole('link', { name: '去支付首期租金' })).toBeVisible()
  expect(f.writes.find((w) => w.path.endsWith('/sign'))?.body).toEqual({
    version: 3,
    bodySha256: 'a'.repeat(64),
  })
  await page.getByRole('link', { name: '返回通知详情' }).click()
  await page.getByRole('link', { name: '去支付首期租金' }).click()
  await expect(page).toHaveURL(/\/4\/bill\/7421$/)
  await expect(page.getByText('−¥50.00')).toBeVisible()
  await page.screenshot({ path: '../.local/business-first-rent-implemented.png' })
  await page.getByRole('button', { name: '确认模拟支付 ¥2,750.00' }).click()
  await expect(page.getByRole('heading', { name: '账单已缴清' })).toBeVisible()
  expect(f.writes.find((w) => w.path.endsWith('/7421/pay'))?.body).toEqual({
    requestId: expect.stringMatching(/^[a-f0-9-]{36}$/),
    expectedDepositCredit: true,
    expectedPaidFen: 275000,
  })
  await page.getByRole('link', { name: '返回通知详情' }).click()
  await page.getByRole('link', { name: '查看租赁合同' }).click()
  await expect(page.getByRole('heading', { name: '租赁合同', exact: true })).toBeVisible()
  await page.locator('.bn-schedule summary').click()
  await expect(page.getByRole('link', { name: /查看第 01 期账单/ })).toBeVisible()
})
test('通知中的首期优惠变更后须重新核对，不自动按原价付款', async ({ page }) => {
  await fixture(page)
  let valid = true
  const attempts: Record<string, unknown>[] = []
  await page.route('**/api/me/rent-bills/7421/coupons', r => r.fulfill({json:{code:0,data:valid ? [
    {id:66,campaignId:1,ownerId:52,ownerName:'许女士',name:'首租礼遇',thresholdFen:200000,discountFen:20000,status:'AVAILABLE',useUntil:'2027-01-01T00:00:00Z'},
  ] : []}}))
  await page.route('**/api/demo/rent-bills/7421/pay', r => {
    attempts.push(r.request().postDataJSON()); valid=false
    return r.fulfill({status:409,json:{code:40901,message:'所选优惠券已变化或不适用于本账单，请重新核对'}})
  })
  await page.goto('/service?notice=4')
  await page.getByRole('link', {name:'查看并签署合同'}).click()
  await page.getByRole('checkbox').check()
  await page.getByRole('button',{name:'确认签署合同'}).click()
  await page.getByRole('link',{name:'去支付首期租金'}).click()
  await page.getByLabel('选择首期优惠券').selectOption('66')
  await page.getByRole('button',{name:'确认模拟支付 ¥2,550.00'}).click()
  await expect(page.getByText('所选优惠券已变化或不适用于本账单，请重新核对')).toBeVisible()
  await expect(page.getByRole('button',{name:'确认模拟支付 ¥2,750.00'})).toBeDisabled()
  await page.getByRole('button',{name:'重试读取优惠券'}).click()
  await expect(page.getByRole('button',{name:'确认模拟支付 ¥2,750.00'})).toBeEnabled()
  expect(attempts).toHaveLength(1)
  expect(attempts[0]).toMatchObject({couponId:66,expectedPaidFen:255000,expectedDepositCredit:true})
})
test('按期付款跳转通知绑定的期次，已付后只能查看该账单', async ({ page }) => {
  await fixture(page)
  await page.goto('/service?notice=5')
  await page.getByRole('link', { name: '去缴本期租金' }).click()
  await expect(page).toHaveURL(/\/5\/bill\/7396$/)
  await expect(page.getByText('第 06 期', { exact: true })).toBeVisible()
  await page.getByRole('button', { name: '确认模拟支付 ¥1,850.00' }).click()
  await expect(page.getByRole('heading', { name: '账单已缴清' })).toBeVisible()
  await page.goBack()
  await page.getByRole('link', { name: '查看账单明细' }).click()
  await expect(page.getByRole('button', { name: /确认模拟支付/ })).toHaveCount(0)
})
test('工作台仅有暗提示，支持未读筛选、键盘关闭与焦点返回', async ({ page }) => {
  const f = await fixture(page)
  await page.goto('/service')
  await page.getByRole('switch', { name: '只看未读' }).click()
  for (const name of ['房东工作台', '创作者工作台']) {
    await page.getByRole('button', { name: new RegExp(`来自【${name}】`) }).click()
    await expect(page.locator('.bn-tip')).toHaveText(`该内容需要前往【${name}】才可进行查看哦`)
    await expect(page.locator('.bn-tip a')).toHaveAttribute('href', name === '房东工作台' ? '/owner' : '/creator')
    await expect(page.getByRole('dialog')).toHaveCount(0)
    await page.keyboard.press('Escape')
  }
  expect(f.details).toEqual([])
  await page.getByRole('button', { name: /看房预约已确认/ }).focus()
  await page.keyboard.press('Enter')
  await expect(page.getByRole('dialog')).toBeVisible()
  await expect(page.getByText('0 条未读')).toBeAttached()
  await page.keyboard.press('Escape')
  await expect(page.getByRole('heading', { name: '未读通知已读完' })).toBeVisible()
  await expect(page.getByRole('switch', { name: '只看未读' })).toBeFocused()
})
test('付款超时及模拟支付关闭时只读，跨单链接无操作入口', async ({ page }) => {
  const f = await fixture(page, false)
  await page.setViewportSize({ width: 1024, height: 800 })
  await page.goto('/service?notice=1')
  await expect(page.getByText('当前环境未开放模拟支付')).toBeVisible()
  await page.clock.fastForward(13 * 60000)
  await expect(page.getByText('预约已超时', { exact: true })).toBeVisible()
  await page.getByRole('link', { name: '查看预约记录' }).click()
  await expect(page.getByRole('heading', { name: '查看预约记录' })).toBeVisible()
  await expect(page.getByRole('button', { name: /确认模拟支付/ })).toHaveCount(0)
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
  await page.goto('/service/notices/1/bill/7396')
  await expect(page.getByRole('heading', { name: '业务记录暂不可用' })).toBeVisible()
  expect(f.writes.filter((w) => w.path.endsWith('/pay'))).toHaveLength(0)
})

test('房东私信到达时租客收件箱原地更新，只给工作台入口', async ({ page }) => {
  const { rows, socket, details, writes } = await fixture(page)
  await page.setViewportSize({ width: 1440, height: 960 })
  await page.goto('/service')
  await expect(page.getByRole('button', { name: /看房预约已确认/ })).toBeVisible()
  await expect.poll(() => socket.authentications).toBeGreaterThan(0)
  rows.unshift({ id: 6, title: '房东工作台收到一条私信', intro: '请前往【房东工作台】查看私信',
    kind: 'WORKSPACE', workspace: '房东工作台', createdAt: clock, readAt: null })
  socket.push({ type: 'INBOX_UPDATED', message: null, conversationId: null })
  await page.getByRole('button', { name: /房东工作台收到一条私信/ }).click()
  await expect(page.locator('.bn-tip a')).toHaveAttribute('href', '/owner')
  await expect(page.getByRole('dialog')).toHaveCount(0)
  await expect.poll(() => writes.map(w => w.path)).toContain('/api/notifications/6/read')
  expect(details).toEqual([])
  expect(writes.some(w => w.path.startsWith('/api/me/conversations/'))).toBe(false)
  await page.screenshot({ path: '../.local/phase4-owner-message-hint.png' })
})
