import { test, expect, type Page } from '@playwright/test'
import { mockConversationSocket } from './conversation-fixture'

const account = { id: 57, username: 'service_fixture', roles: ['TENANT', 'ADMIN'] }
const report = {
  id: 13,
  reporterUserId: account.id,
  reason: '请核对该套房源所示租金与描述差异。',
  subjectType: 'POST',
  subjectId: 79,
  evidenceFileIds: [] as number[],
  resolution: null as string | null,
  status: 'OPEN',
  createdAt: '2026-11-15T01:30:00Z',
}
const now = new Date('2026-12-23T03:00:00Z')
function initialBooking(status = 'REQUESTED') {
  return {
    id: 111,
    status,
    version: 7,
    startsAt: '2026-12-27T06:00:00Z',
    paymentStatus: status === 'PAID' ? 'PAID' : 'NONE',
    tenantUserId: account.id,
    ownerUserId: 93,
    propertyId: 16,
    unitId: 28,
    community: '风和里',
    unitName: '南向两居',
    depositFen: 5000,
    reschedule: null as { startsAt: string; reason: string; proposedByUserId: number } | null,
  }
}
async function fixture(page: Page, booking = initialBooking()) {
  const requests: string[] = []
  const writes: { path: string; body: Record<string, unknown> }[] = []
  const records: typeof report[] = []
  await mockConversationSocket(page, account.id)
  await page.addInitScript((user) => {
    localStorage.setItem('enjoy-rent.tokens', JSON.stringify({
      user, accessToken: 'fixture-only', refreshToken: 'fixture-only',
    }))
  }, account)
  await page.route('**/api/**', async (route) => {
    const q = route.request()
    const path = new URL(q.url()).pathname
    const send = (data: unknown, status = 200) =>
      route.fulfill({ status, json: { code: status === 200 ? 0 : status, message: status === 200 ? '成功' : '无权查看', data } })
    const body = q.headers()['content-type']?.includes('json') ? q.postDataJSON() : {}
    if (q.method() !== 'GET') writes.push({ path, body })
    requests.push(path)
    if (path === '/api/me') return send(account)
    if (path === '/api/posts/79') return send({
      id: 79, title: '风和里的房源', body: '周末可看房', authorUserId: 93, status: 'PUBLIC',
      photoFileIds: [], createdAt: report.createdAt,
    })
    if (path === '/api/posts/79/social') return send({ liked: false, favorited: false, likeCount: 0, favoriteCount: 0 })
    if (path === '/api/posts/79/view') return send(null)
    if (path === '/api/posts/79/comments') return send({ items: [], total: 0, page: 1, size: 10 })
    if (path === '/api/me/unread-counts') return send({ notifications: 1, messages: 0 })
    if (path === '/api/me/support-cases') return send({ items: records, total: records.length, page: 1, size: 8 })
    if (path === '/api/me/support-cases/13') return send({ ...report, status: 'CLOSED', resolution: '已核对两份报价并通知发布人。' })
    if (path === '/api/support-cases' && q.method() === 'POST') {
      records.push({ ...report, ...body })
      return send(records[0])
    }
    if (path === '/api/me/business-notices') return send({
      items: [{
        id: 676, kind: 'CASE', caseId: 13, title: '投诉已有处理结论', intro: '点击查看',
        createdAt: report.createdAt, workspace: null, readAt: null,
      }],
      total: 1, unreadTotal: 1, page: 1, size: 10,
    })
    if (path === '/api/notifications/676/read') return send(null)
    if (path === '/api/me/transactions') {
      expect(new URL(q.url()).searchParams.get('origin')).toBe('DEPOSIT')
      return send({
        items: [{
          id: 25, bookingId: 111, kind: 'PAY', origin: 'DEPOSIT', perspective: 'TENANT',
          amountFen: -5000, grossFen: 5000, name: '预约款支付', at: report.createdAt, reference: 'T25',
        }],
        walletReady: true, incomeFen: 0, expenseFen: 5000, netFen: -5000, total: 1, page: 1, size: 12,
      })
    }
    if (path === '/api/wallet/top-up-options') return send({ enabled: true, packages: [] })
    if (path === '/api/bookings/calendar') return send([booking])
    if (path === '/api/bookings/111') return send(booking)
    if (path === '/api/bookings/111/reschedule') {
      if (booking.status === 'REQUESTED') booking.startsAt = body.startsAt
      else booking.reschedule = { startsAt: body.startsAt, proposedByUserId: account.id, reason: body.reason }
      booking.version++
      return send(booking)
    }
    if (path.startsWith('/api/bookings/111/reschedule/')) {
      if (path.endsWith('/accept')) booking.startsAt = booking.reschedule!.startsAt
      booking.reschedule = null
      booking.version++
      return send(booking)
    }
    return send(null, 404)
  })
  return { requests, writes, records }
}

test('投诉编号由帖子带入，去除空格后校验，快速双击只提交一次', async ({ page }) => {
  const api = await fixture(page)
  await page.goto('/reports?subjectType=POST&subjectId=79')
  await expect(page).toHaveURL('/posts/79')
  await page.getByRole('button', { name: '投诉', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '投诉社区帖子' })
  await expect(dialog).toContainText('社区帖子 #79')
  await expect(dialog).toContainText('风和里的房源')
  await expect(dialog.getByLabel('社区帖子编号')).toHaveCount(0)
  const reason = dialog.getByLabel('问题说明')
  const submit = dialog.getByRole('button', { name: '提交投诉' })
  await reason.fill('        短文本      ')
  await expect(submit).toBeDisabled()
  await reason.fill('  ' + report.reason + '  ')
  await submit.evaluate((button: HTMLButtonElement) => { button.click(); button.click() })
  const receipt = page.getByRole('dialog', { name: '投诉回执' })
  await expect(receipt.getByRole('status')).toContainText('工单 #13')
  await expect(page.getByText(/工单 #13/)).toHaveCount(1)
  await expect(page.getByLabel('问题说明')).toHaveCount(0)
  await expect(page).toHaveURL('/posts/79')
  expect(api.writes).toEqual([
    { path: '/api/posts/79/view', body: {} },
    { path: '/api/support-cases', body: {
      subjectType: 'POST', subjectId: 79, reason: report.reason, evidenceFileIds: [],
      requestId: expect.stringMatching(/^[a-f0-9-]{36}$/),
    } },
  ])
  await receipt.getByRole('link', { name: '查看处理进度' }).click()
  await expect(page).toHaveURL('/me/cases?id=13')
  await expect(page.locator('details[open]')).toContainText(report.reason)
  await page.getByRole('link', { name: '全部回执' }).click()
  await expect(page).toHaveURL('/me/cases')
  await page.reload()
  await page.locator('details summary').click()
  await expect(page.locator('details')).toContainText('待核查')
  expect(api.requests.some((path) => path.startsWith('/api/admin/'))).toBe(false)
})

test('个人业务来信先标为已读，再跳转本人工单，越权工单不可见', async ({ page }) => {
  const api = await fixture(page)
  await page.goto('/service')
  await page.getByRole('button', { name: /投诉已有处理结论/ }).click()
  await expect(page).toHaveURL('/me/cases?id=13')
  await expect(page.getByText('已核对两份报价并通知发布人。')).toBeVisible()
  expect(api.writes).toEqual([{ path: '/api/notifications/676/read', body: {} }])
  expect(api.requests).not.toContain('/api/me/business-notices/676')
  await page.goto('/reports?id=14')
  await expect(page.getByRole('alert')).toContainText('无权查看')
  await expect(page.getByText('已核对两份报价并通知发布人。')).toHaveCount(0)
  await page.getByRole('link', { name: '全部回执' }).click()
  await expect(page.getByText(/暂无回执/)).toBeVisible()
})

test('多角色账号仅请求本人预约款记录，切换账号即时卸载私有页面', async ({ page }) => {
  const api = await fixture(page)
  await page.goto('/service?tab=deposits')
  await expect(page.getByText('预约款支付')).toBeVisible()
  await expect(page).toHaveURL('/me/transactions?origin=DEPOSIT')
  await expect(page.locator('.statement-item')).toContainText('−¥50.00')
  expect(api.requests).toContain('/api/me/transactions')
  expect(api.requests).not.toContain('/api/me/deposit-transactions')
  expect(api.requests).not.toContain('/api/deposit-transactions')
  await page.evaluate(() => {
    localStorage.removeItem('enjoy-rent.tokens')
    window.dispatchEvent(new StorageEvent('storage', { key: 'enjoy-rent.tokens' }))
  })
  await expect(page).toHaveURL(/\/login\?redirect=/)
  await expect(page.getByText('预约款支付')).toHaveCount(0)
})

test('切回租客改约页保留草稿，关闭对话框后恢复自动刷新', async ({ page }) => {
  await page.clock.setFixedTime(now)
  const booking = initialBooking()
  const api = await fixture(page, booking)
  await page.goto('/orders?id=111')
  await page.getByRole('button', { name: '改约', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '更改看房时间' })
  await dialog.getByLabel('新看房时间').fill('2027-01-02T10:30')
  await dialog.getByLabel('改约说明').fill('需要核对日历，周末更方便')
  const reads = () => api.requests.filter((path) => path === '/api/bookings/calendar').length
  const before = reads()
  await page.evaluate(() => window.dispatchEvent(new Event('focus')))
  await expect(dialog.getByLabel('改约说明')).toHaveValue('需要核对日历，周末更方便')
  await expect(dialog.getByLabel('新看房时间')).toHaveValue('2027-01-02T10:30')
  expect(reads()).toBe(before)
  await page.keyboard.press('Escape')
  await expect(dialog).not.toBeVisible()
  booking.startsAt = '2026-12-27T08:30:00Z'
  booking.version++
  await page.evaluate(() => window.dispatchEvent(new Event('focus')))
  await expect(page.locator('.ob-when')).toContainText('16:30')
  expect(reads()).toBe(before + 1)
  expect(api.writes).toEqual([])
})

test('未接受的预约直接改到下个月，使用上海时间，响应刷新后定位新日期', async ({ page }) => {
  await page.clock.setFixedTime(now)
  const api = await fixture(page)
  await page.goto('/orders?id=111')
  await page.getByRole('button', { name: '改约', exact: true }).click()
  const dialog = page.getByRole('dialog')
  await expect(dialog.getByLabel('新看房时间')).toHaveAttribute('min', '2026-12-23T11:15')
  await expect(dialog.getByLabel('新看房时间')).toHaveAttribute('max', '2027-02-21T11:00')
  await dialog.getByLabel('新看房时间').fill('2026-12-23T11:10')
  await dialog.getByLabel('改约说明').fill('周末更方便')
  await expect(dialog.getByRole('button', { name: '确认更改时间' })).toBeDisabled()
  await expect(dialog.getByLabel('新看房时间')).toHaveAccessibleDescription(/2026-12-23 11:15.*2027-02-21 11:00/)
  await dialog.getByLabel('新看房时间').fill('2026-12-23T11:15')
  await expect(dialog.getByRole('button', { name: '确认更改时间' })).toBeEnabled()
  await dialog.getByLabel('新看房时间').fill('2027-01-02T10:30')
  await dialog.getByRole('button', { name: '确认更改时间' }).click()
  await expect(page.getByText('已改约，等待房东接受')).toBeVisible()
  await expect(page.locator('.ob-when')).toContainText('10:30')
  await expect(page).toHaveURL(/month=2027-01.*date=2027-01-02/)
  expect(api.writes).toEqual([{
    path: '/api/bookings/111/reschedule',
    body: { version: 7, reason: '周末更方便', startsAt: '2027-01-02T02:30:00.000Z' },
  }])
})

for (const decision of ['accept', 'reject', 'cancel'] as const) {
  test('已付款预约改约，仅允许本人对应的操作 ' + decision, async ({ page }) => {
    await page.clock.setFixedTime(now)
    const booking = initialBooking('PAID')
    const proposer = decision === 'cancel'
    booking.reschedule = { proposedByUserId: proposer ? account.id : booking.ownerUserId, startsAt: '2026-12-28T02:00:00Z', reason: '改到次日上午' }
    const api = await fixture(page, booking)
    await page.goto('/orders?id=111')
    await page.getByRole('button', { name: proposer ? '改约待对方确认' : '处理改约' }).click()
    const dialog = page.getByRole('dialog')
    await expect(dialog).toContainText('改到次日上午')
    await expect(dialog).toContainText('无需再次付款')
    await expect(dialog.getByText(proposer ? '接受改约' : '撤回改约', { exact: true })).toHaveCount(0)
    await dialog.getByRole('button', { name: { accept: '接受改约', reject: '拒绝改约', cancel: '撤回改约' }[decision] }).click()
    await expect(dialog).not.toBeVisible()
    await expect(page.locator('.ob-when')).toContainText(decision === 'accept' ? '10:00' : '14:00')
    expect(api.writes).toEqual([{ path: '/api/bookings/111/reschedule/' + decision, body: { version: 7 } }])
  })
}

test.describe('手机个人菜单与订单', () => {
  test.use({ viewport: { width: 390, height: 844 }, hasTouch: true })
  test('触屏菜单可点击关闭，预约日历可切换记录，移动端对话框不越界', async ({ page }) => {
    await fixture(page)
    await page.clock.setFixedTime(now)
    await page.goto('/reports')
    await expect(page).toHaveURL('/me/cases')
    await expect(page.getByRole('heading', { name: '我的工单' })).toBeVisible()
    await expect(page.getByLabel('社区帖子编号')).toHaveCount(0)
    const trigger = page.getByRole('button', { name: '我的', exact: true })
    const menu = page.getByRole('navigation', { name: '个人菜单' })
    await trigger.tap()
    await expect(menu).toBeInViewport()
    await trigger.tap()
    await expect(menu).toBeHidden()
    await trigger.tap()
    await menu.getByRole('link', { name: '我的订单' }).tap()
    await expect(menu).toBeHidden()
    await page.getByRole('button', { name: '2026-12-27', exact: true }).tap()
    await expect(page.getByRole('group', { name: '当日预约' })).toContainText('风和里')
    await page.getByRole('button', { name: '改约', exact: true }).tap()
    const dialog = page.getByRole('dialog', { name: '更改看房时间' })
    await expect(dialog).toBeInViewport({ ratio: 1 })
    await dialog.getByRole('button', { name: '关闭' }).tap()
    await expect(dialog).toBeHidden()
    expect(await page.locator('main').evaluate(element => element.scrollWidth - element.clientWidth)).toBe(0)
  })
})

test('空月份可折叠，用户主动翻月至空月份时保留导航并能翻回有预约的月份', async ({ page }) => {
  await fixture(page)
  await page.clock.setFixedTime(now)
  await page.route('**/api/bookings/calendar?month=2027-01', route =>
    route.fulfill({ json: { code: 0, message: '成功', data: [] } }))
  await page.goto('/orders?month=2027-01')
  const next = page.getByRole('button', { name: '下个月', exact: true })
  const previous = page.getByRole('button', { name: '上个月', exact: true })
  await expect(page.getByRole('heading', { name: '1 月暂无看房安排' })).toBeVisible()
  await expect(next).toBeHidden()
  await page.getByRole('button', { name: '展开看房日历' }).click()
  await previous.click()
  await expect(page.getByRole('article', { name: '选中预约详情' })).toContainText('风和里')
  await next.click()
  await expect(page.locator('.ob-month-title > strong')).toHaveText('1')
  await expect(page.getByRole('button', { name: '收起日历' })).toBeVisible()
  await previous.click()
  await expect(page.locator('.ob-month-title > strong')).toHaveText('12')
  await expect(page.getByRole('article', { name: '选中预约详情' })).toContainText('风和里')
})
