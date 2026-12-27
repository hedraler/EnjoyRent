import { expect, test, type Page } from '@playwright/test'
import { readFileSync } from 'node:fs'
import type { Booking, Intent, Reward } from '../src/journey'
import type { OwnerNotice } from '../src/owner-workspace'

test.use({ viewport: { width: 1440, height: 960 }, timezoneId: 'Asia/Shanghai', colorScheme: 'dark' })

const today = '2026-12-03'
const tomorrow = '2026-12-04'
const at = (day: string, time: string) => new Date(day + 'T' + time + ':00+08:00').toISOString()
const now = at(today, '14:20')
const owner = { id: 89, username: 'qishan', roles: ['TENANT', 'OWNER'] }
const code = '21a8f09578a34b72b2fe60f53a481e93'
const covers = ['living-room.jpg', 'interior.jpg', 'bedroom.jpg'].map((name) =>
  readFileSync('../docs/designs/creator-workspace-assets/' + name),
)
const homes = ['临溪公寓', '松云里', '桂庭雅居']
const rooms = ['3 幢 502 室', '1 幢 602 室', '2 幢 301 室']
const tenants = ['陈同学', '程女士', '于先生', '许同学']
const requested = 7104
const paid = 7102
const arrivalSource = {
  touchId: 3,
  postId: 21,
  cooperationId: 9,
  creatorUserId: 111,
  arrivalFen: 7600,
  dealFen: 80000,
  feePerMille: 6,
  rulesVersion: 'v1',
}

function booking(id: number, home: number, day: string, time: string, status: string): Booking {
  return {
    id,
    propertyId: home + 31,
    unitId: home + 71,
    title: homes[home]!,
    community: homes[home]!,
    unitName: rooms[home]!,
    coverFileId: home + 1,
    city: '杭州',
    district: '西湖区',
    address: '杭州市西湖区翠苑路 ' + (136 + home * 3) + ' 号',
    ownerUserId: owner.id,
    tenantUserId: 100 + id - 7101,
    startsAt: at(day, time),
    status,
    version: 3,
    source: id === requested ? arrivalSource : null,
    depositFen: 5000,
    paymentDeadline: status === 'ACCEPTED' ? at(today, '14:31') : null,
    arrivalReservationId: null,
    paymentStatus: ['PAID', 'ARRIVED'].includes(status) ? 'PAID' : 'NONE',
    acceptedAt: status === 'REQUESTED' ? null : at('2026-12-02', '15:12'),
    arrivedAt: status === 'ARRIVED' ? at(day, time) : null,
    reviewReason: '',
    createdAt: at('2026-12-02', '09:18'),
  }
}

async function fixture(page: Page) {
  await page.clock.setFixedTime(new Date(now))
  await page.addInitScript((who) => {
    localStorage.setItem('enjoy-rent.theme', 'dark')
    localStorage.setItem(
      'enjoy-rent.tokens',
      JSON.stringify({ user: who, accessToken: 'reception-test', refreshToken: 'test-refresh' }),
    )
  }, owner)
  const rows = [
    booking(7101, 2, today, '09:30', 'ARRIVED'),
    booking(paid, 1, today, '14:30', 'PAID'),
    booking(7103, 0, today, '16:00', 'ACCEPTED'),
    booking(requested, 1, tomorrow, '10:00', 'REQUESTED'),
  ]
  const writes: { id: number; action: string; version: number; code?: string; reason?: string }[] = []
  const notices: OwnerNotice[] = [
    {
      id: 913,
      kind: 'BOOKING',
      recordId: paid,
      title: '请核验本次看房预约',
      bookingId: paid,
      contractId: null,
      createdAt: now,
      readAt: null,
    },
    {
      id: 914,
      kind: 'INTENT',
      recordId: 601,
      title: '线下成交意向待确认',
      bookingId: 7101,
      contractId: null,
      createdAt: now,
      readAt: null,
    },
    {
      id: 915,
      kind: 'REWARD',
      recordId: 602,
      title: '到场奖励进入异议期',
      bookingId: 7101,
      contractId: null,
      createdAt: now,
      readAt: null,
    },
  ]
  const intent: Intent = {
    id: 601,
    bookingId: 7101,
    unitId: 73,
    ownerUserId: owner.id,
    tenantUserId: 100,
    status: 'DRAFT',
    version: 2,
    deadline: at('2026-12-09', '14:30'),
    ownerConfirmed: false,
    tenantConfirmed: true,
    ownerEvidence: [],
    tenantEvidence: [],
    source: null,
    reviewReason: '',
  }
  const reward: Reward = {
    id: 602,
    version: 0,
    bookingId: 7101,
    intentId: null,
    ownerUserId: owner.id,
    creatorUserId: 111,
    kind: 'ARRIVAL_REWARD',
    grossFen: 7600,
    netFen: 7554,
    feeFen: 46,
    eligibleAt: at('2026-12-06', '14:30'),
    status: 'WAITING',
    reversed: false,
    reason: '',
  }
  await page.route('**/api/**', async (route) => {
    const req = route.request()
    const url = new URL(req.url())
    const path = url.pathname
    const send = (data: unknown, status = 200, message = '成功') =>
      route.fulfill({ status, json: { code: status === 200 ? 0 : status, message, data } })
    function paged<T>(items: T[]) {
      const page = Number(url.searchParams.get('page') || 1)
      const size = Number(url.searchParams.get('size') || 10)
      return { items: items.slice((page - 1) * size, page * size), total: items.length, page, size }
    }
    if (path === '/api/me') return send(owner)
    if (path === '/api/profile') return send({ displayName: '齐杉' })
    if (path === '/api/me/unread-counts') return send({ notifications: 0, messages: 0 })
    if (path === '/api/owner/workspace/notices')
      return send({ notices: paged(notices), unreadTotal: notices.filter((n) => !n.readAt).length })
    if (path.startsWith('/api/notifications/') && path.endsWith('/read')) {
      notices.find((n) => n.id === Number(path.split('/')[3]))!.readAt = now
      return send(null)
    }
    const userHome = path.match(/^\/api\/users\/(\d+)\/home$/)
    if (userHome) {
      const id = Number(userHome[1])
      return send({ userId: id, displayName: tenants[id - 100], username: 'tenant_' + id })
    }
    if (path === '/api/bookings') {
      if (url.searchParams.get('perspective') !== 'owner') return send(null, 403, '需要房东视角')
      return send(paged(rows))
    }
    if (path === '/api/wallet/top-up-options') return send({ enabled: true, packages: [] })
    if (path === '/api/contracts' || path === '/api/intents' || path === '/api/rewards') {
      if (path === '/api/intents') return send(paged([intent]))
      if (path === '/api/rewards') return send(paged([reward]))
      return send(paged([]))
    }
    if (path === '/api/owner/workspace/intents/601') return send(intent)
    if (path === '/api/owner/workspace/rewards/602') return send(reward)
    const id = Number(path.split('/').at(-1))
    const record = rows.find((r) => r.id === id)
    if (path.startsWith('/api/owner/workspace/bookings/')) return record ? send(record) : send(null, 404)
    if (path.startsWith('/api/owner/workspace/visits/') && record) {
      return send({
        id,
        home: {
          propertyId: record.propertyId,
          unitId: record.unitId,
          title: record.title,
          unit: record.unitName,
          photoId: record.coverFileId,
          address: record.address,
          city: record.city,
          district: record.district,
          units: 1,
          mode: 'ROOM',
          rentFen: 220000,
          area: 21,
        },
        tenant: tenants[record.tenantUserId - 100],
        startsAt: record.startsAt,
        status: record.status,
        version: record.version,
        paymentDeadline: record.paymentDeadline,
        arrivalFen: record.source?.arrivalFen ?? 0,
      })
    }
    if (path.startsWith('/api/files/')) {
      return route.fulfill({ contentType: 'image/jpeg', body: covers[Number(path.split('/')[3]) - 1] })
    }
    const action = path.match(/^\/api\/bookings\/(\d+)\/(accept|verify|cancel|explanations)$/)
    if (action && req.method() === 'POST') {
      const row = rows.find((r) => r.id === Number(action[1]))!
      const body = req.postDataJSON()
      writes.push({ id: row.id, action: action[2]!, ...body })
      if (body.version !== row.version) return send(null, 409, '预约版本已变化')
      switch (action[2]) {
        case 'accept':
          if (row.status !== 'REQUESTED' || !body.reason?.trim()) return send(null, 409, '不能接受此预约')
          row.status = 'ACCEPTED'
          row.acceptedAt = now
          row.paymentDeadline = at(today, '14:35')
          if (row.source) row.arrivalReservationId = 801
          break
        case 'verify':
          if (row.status !== 'PAID' || body.code !== code)
            return send(null, 409, '核验码不存在、已过期或不匹配')
          row.status = 'ARRIVED'
          row.arrivedAt = now
          break
        case 'cancel':
          if (!['REQUESTED', 'ACCEPTED', 'PAID'].includes(row.status) || !body.reason?.trim())
            return send(null, 409)
          row.status = 'CANCELLED'
          if (row.paymentStatus === 'PAID') row.paymentStatus = 'REFUNDED'
          break
        case 'explanations':
          if (!body.reason?.trim()) return send(null, 400)
          row.status = 'REVIEW'
          row.reviewReason = body.reason
          break
      }
      row.version++
      return send(row)
    }
    return send(null, 404, '测试场景未配置此接口：' + path)
  })
  return { rows, writes, notices }
}

const dayButton = (page: Page, day: string) => page.locator('button[data-date="' + day + '"]')
const row = (page: Page, id: number) => page.locator('[data-booking-id="' + id + '"]')
const queueButton = (page: Page, id: number) => page.locator('button[data-booking-id="' + id + '"]')
const desk = (page: Page) => page.getByRole('button', { name: '集中处理', exact: true })
const schedule = (page: Page) => page.getByRole('button', { name: '日程视图', exact: true })
async function picture(page: Page, view: 'desk' | 'schedule') {
  await page.evaluate(() => document.fonts.ready)
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'dark')
  await page.screenshot({
    path: test.info().outputPath(`implemented-${view}.png`),
    animations: 'disabled',
  })
}

test('明天的预约在集中处理核对并接受，返回同一天显示待付款', async ({ page }) => {
  const { writes } = await fixture(page)
  await page.goto('/owner/bookings')
  await expect(row(page, paid)).toContainText('松云里')
  await expect(row(page, paid)).toContainText('程女士')
  await picture(page, 'schedule')
  await dayButton(page, tomorrow).click()
  await expect(row(page, requested)).toContainText('10:00')
  await desk(page).click()
  await queueButton(page, requested).click()
  await expect(page.locator('.ob-todo-count')).toHaveText('2')
  await picture(page, 'desk')
  await page.getByRole('button', { name: '核对并接受预约' }).click()
  await page.getByLabel('接待确认依据').fill('已经与租客核对房源与看房时间，可以按时接待。')
  await page.getByRole('button', { name: /接受并预留/ }).click()
  await expect(page.locator('.ob-todo-count')).toHaveText('1')
  await page.getByRole('button', { name: '返回日程' }).click()
  await expect(dayButton(page, tomorrow)).toHaveAttribute('aria-pressed', 'true')
  await expect(row(page, requested)).toContainText(/待付/)
  await expect(row(page, paid)).toHaveCount(0)
  await desk(page).click()
  await expect(queueButton(page, requested)).toHaveAttribute('aria-pressed', 'true')
  await expect(queueButton(page, requested)).toContainText(/待付/)
  expect(writes).toEqual([expect.objectContaining({ id: requested, action: 'accept', version: 3 })])
})

test('原时间行处理无效码后重新核验，到场后可继续发送签约邀请', async ({ page }) => {
  const { writes } = await fixture(page)
  await page.goto('/owner/bookings')
  await row(page, paid).getByRole('button', { name: '核验到场码' }).click()
  await expect(page.locator('.ob-todo-count')).toHaveText('2')
  await page.getByLabel('租客到场码').fill('0123456789abcdef0123456789abcdef')
  await page.getByRole('button', { name: '核验到场', exact: true }).click()
  await expect(page.getByRole('alert')).toContainText(/过期|不匹配/)
  await expect(page.locator('.ob-todo-count')).toHaveText('2')
  await page.getByLabel('租客到场码').fill(code)
  await page.getByRole('button', { name: '核验到场', exact: true }).click()
  await expect(page.locator('.ob-todo-count')).toHaveText('1')
  await page.getByRole('button', { name: '返回日程' }).click()
  await expect(dayButton(page, today)).toHaveAttribute('aria-pressed', 'true')
  await expect(row(page, paid)).toContainText('14:30')
  await expect(row(page, paid)).toContainText('已到场')
  await row(page, paid).getByRole('button', { name: '查看到场记录' }).click()
  const contract = page.getByRole('link', { name: '发送合同签约邀请' })
  await expect(contract).toHaveAttribute('href', '/owner/contracts?bookingId=' + paid + '&version=4')
  await contract.click()
  await expect(page.getByRole('button', { name: '确认条款并发送签约邀请' })).toBeVisible()
  expect(writes.map((w) => [w.action, w.id, w.version])).toEqual([
    ['verify', paid, 3],
    ['verify', paid, 3],
  ])
})

test('取消已付款预约按服务端回执显示退款，日程和队列同步', async ({ page }) => {
  const { writes } = await fixture(page)
  await page.goto('/owner/bookings')
  await desk(page).click()
  await queueButton(page, paid).click()
  await page.getByRole('button', { name: '取消预约', exact: true }).click()
  await page.getByLabel('取消原因').fill('接待人临时无法按约到场，已提前联系租客取消。')
  await page.getByRole('button', { name: /确认取消并退/ }).click()
  await expect(page.getByText(/已全额退款|已退款/).first()).toBeVisible()
  await expect(page.locator('.ob-todo-count')).toHaveText('1')
  await schedule(page).click()
  await expect(row(page, paid)).toContainText('已取消')
  expect(writes).toHaveLength(1)
  expect(writes[0]).toMatchObject({ id: paid, action: 'cancel', version: 3 })
})

test('超出核验时间可提交说明，预约进入核查后接着办理下一条', async ({ page }) => {
  const { rows, writes } = await fixture(page)
  rows.find((booking) => booking.id === paid)!.startsAt = at(today, '12:30')
  await page.goto('/owner/bookings')
  await desk(page).click()
  await queueButton(page, paid).click()
  await page.getByRole('button', { name: '提交到场说明' }).click()
  await page.getByLabel('事实说明').fill('我在房间门口等待三十分钟，租客没有按约到场，已尝试电话联系。')
  await page.getByRole('button', { name: '提交说明', exact: true }).click()
  await expect(page.getByRole('status')).toContainText('等待人工核查')
  await expect(page.locator('.ob-todo-count')).toHaveText('1')
  await page.getByRole('button', { name: '下一条待办' }).click()
  await expect(queueButton(page, requested)).toHaveAttribute('aria-pressed', 'true')
  await schedule(page).click()
  await dayButton(page, today).click()
  await expect(row(page, paid)).toContainText(/核查/)
  expect(writes).toEqual([expect.objectContaining({ id: paid, action: 'explanations', version: 3 })])
})

test('从工作台业务通知定位预约、意向和奖励记录', async ({ page }) => {
  const { notices } = await fixture(page)
  await page.goto('/owner/bookings')
  const inbox = page.getByRole('button', { name: '查看房东业务通知' })
  const dialog = page.getByRole('dialog')
  await inbox.click()
  await dialog.getByRole('button', { name: /请核验本次看房预约/ }).click()
  await expect(page).toHaveURL('/owner/bookings?id=' + paid)
  await expect(page.getByLabel('租客到场码')).toBeVisible()
  await schedule(page).click()
  await dayButton(page, tomorrow).click()
  await inbox.click()
  await dialog.getByRole('button', { name: /请核验本次看房预约/ }).click()
  await expect(page.getByLabel('租客到场码')).toBeVisible()
  await expect(queueButton(page, paid)).toHaveAttribute('aria-pressed', 'true')
  await inbox.click()
  await dialog.getByRole('button', { name: /线下成交意向待确认/ }).click()
  await expect(page).toHaveURL('/owner/bookings?tab=intents&id=601')
  await expect(page.getByRole('button', { name: '确认签约与首租凭证' })).toBeVisible()
  await inbox.click()
  await dialog.getByRole('button', { name: /到场奖励进入异议期/ }).click()
  await expect(page).toHaveURL('/owner/bookings?tab=rewards&id=602')
  await expect(page.getByRole('button', { name: '提出异议，冻结结算' })).toBeVisible()
  expect(notices.every((n) => n.readAt)).toBe(true)
})

test('离开业务标签并刷新后保留日期与手动选中的预约', async ({ page }) => {
  await fixture(page)
  await page.goto('/owner/bookings')
  await dayButton(page, tomorrow).click()
  await desk(page).click()
  await queueButton(page, 7103).click()
  await page.getByRole('button', { name: '成交意向', exact: true }).click()
  await page.getByRole('button', { name: '看房预约', exact: true }).click()
  await expect(queueButton(page, 7103)).toHaveAttribute('aria-pressed', 'true')
  await page.reload()
  await expect(queueButton(page, 7103)).toHaveAttribute('aria-pressed', 'true')
  await schedule(page).click()
  await expect(dayButton(page, tomorrow)).toHaveAttribute('aria-pressed', 'true')
})

test('窄屏下可以从月历进入房东核验表单', async ({ page }) => {
  await fixture(page)
  await page.setViewportSize({ width: 390, height: 844 })
  await page.goto('/owner/bookings')
  await dayButton(page, today).click()
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(390)
  await row(page, paid).getByRole('button', { name: '核验到场码' }).click()
  await expect(page.getByLabel('租客到场码')).toBeVisible()
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(390)
})

const offlineOpen = (page: Page) => page.getByRole('button', { name: '发起线下成交意向' })
const offlineDialog = (page: Page) => page.getByRole('dialog', { name: '核对线下成交意向' })
const intentBasis = '已约定签约时间，双方将分别上传凭证。'

async function offlineFixture(page: Page) {
  const { rows, writes } = await fixture(page)
  const current = rows.find((r) => r.id === paid)!
  current.status = 'ARRIVED'
  current.arrivedAt = now
  const created: Intent = {
    id: 660,
    bookingId: paid,
    unitId: current.unitId,
    ownerUserId: owner.id,
    tenantUserId: current.tenantUserId,
    status: 'DRAFT',
    version: 0,
    deadline: at(tomorrow, '14:20'),
    ownerConfirmed: false,
    tenantConfirmed: false,
    ownerEvidence: [],
    tenantEvidence: [],
    source: null,
    reviewReason: '',
  }
  const persisted: Intent[] = []
  await page.route('**/api/intents?**', (route) =>
    route.fulfill({
      json: { code: 0, data: { items: persisted, page: 1, size: 50, total: persisted.length } },
    }),
  )
  await page.route('**/api/owner/workspace/intents/660', (route) =>
    route.fulfill({ json: { code: 0, data: created } }),
  )
  return { rows, writes, current, created, persisted }
}

test('房东在核验后根据最新有效到场发起线下意向，必填依据且双击只写一次', async ({ page }) => {
  const { rows, current, created } = await offlineFixture(page)
  const latest = { ...current, id: 7110, startsAt: at(today, '13:30'), source: arrivalSource }
  rows.push(latest, { ...latest, id: 7111, status: 'CANCELLED', source: null })
  created.bookingId = latest.id
  created.source = arrivalSource
  const attempts: unknown[] = []
  await page.route('**/api/bookings/7102/intent', async (route) => {
    expect(route.request().method()).toBe('POST')
    attempts.push(route.request().postDataJSON())
    await route.fulfill({ json: { code: 0, data: created } })
  })
  await page.goto('/owner/bookings?id=' + paid)
  await expect(page.getByRole('link', { name: '发送合同签约邀请' })).toBeVisible()
  await offlineOpen(page).click()
  const modal = offlineDialog(page)
  await expect(modal).toContainText('预约 #7110')
  await expect(modal).toContainText('¥800')
  await expect(modal).toContainText('不抵扣到场奖励')
  await expect(modal).toContainText('24 小时')
  await expect(modal).toContainText('松云里')
  await expect(modal).toContainText('1 幢 602 室')
  const send = modal.getByRole('button', { name: '确认发起' })
  await expect(send).toBeDisabled()
  await modal.getByLabel('发起依据').fill('    ')
  await expect(send).toBeDisabled()
  await modal.getByLabel('发起依据').fill('  ' + intentBasis + '  ')
  await expect(send).toBeEnabled()
  await send.evaluate((node: HTMLButtonElement) => {
    node.click()
    node.click()
  })
  await expect(page).toHaveURL('/owner/bookings?tab=intents&id=660')
  await expect(page.getByRole('button', { name: '确认签约与首租凭证' })).toBeVisible()
  expect(attempts).toEqual([{ version: 3, reason: intentBasis }])
})

test('提交断网后回读已保存的同租客意向，320 像素对话框无横向溢出', async ({ page }) => {
  await page.setViewportSize({ width: 320, height: 600 })
  const { persisted, created, writes } = await offlineFixture(page)
  await page.route('**/api/bookings/7102/intent', (route) => {
    writes.push({ id: paid, action: 'intent', ...route.request().postDataJSON() })
    persisted.push(created)
    return route.abort('connectionreset')
  })
  await page.goto('/owner/bookings?id=' + paid)
  await offlineOpen(page).click()
  const modal = offlineDialog(page)
  await expect(modal).toBeVisible()
  await expect(modal).toContainText('¥0')
  expect(
    await modal.evaluate((d) => d.scrollWidth <= d.clientWidth && d.getBoundingClientRect().right <= 320),
  ).toBe(true)
  await modal.getByLabel('发起依据').fill(intentBasis)
  await modal.getByRole('button', { name: '确认发起' }).click()
  await expect(page).toHaveURL('/owner/bookings?tab=intents&id=660')
  await expect(page.getByRole('button', { name: '确认签约与首租凭证' })).toBeVisible()
  expect(writes).toHaveLength(1)
  await page.goto('/owner/bookings?id=' + paid)
  await expect(page.getByRole('link', { name: /成交意向 #660/ })).toBeVisible()
  await expect(offlineOpen(page)).toHaveCount(0)
})

test('旧预约版本冲突时只回读，不把其他租客的意向当作本次结果', async ({ page }) => {
  const { current, created, persisted, writes } = await offlineFixture(page)
  await page.route('**/api/bookings/7102/intent', (route) => {
    current.version++
    persisted.push({ ...created, tenantUserId: 201, bookingId: 7201 })
    writes.push({ id: paid, action: 'intent', ...route.request().postDataJSON() })
    return route.fulfill({ status: 409, json: { code: 409, message: '预约版本已变化' } })
  })
  await page.goto('/owner/bookings?id=' + paid)
  await offlineOpen(page).click()
  await offlineDialog(page).getByLabel('发起依据').fill(intentBasis)
  await offlineDialog(page).getByRole('button', { name: '确认发起' }).click()
  await expect(page.getByText(/预约版本已变化.*已重新读取/)).toBeVisible()
  await expect(page.getByText('该出租单元已有其他有效意向或租赁。')).toBeVisible()
  await expect(offlineOpen(page)).toHaveCount(0)
  await expect(page.getByRole('link', { name: /成交意向 #660/ })).toHaveCount(0)
  await expect(page).toHaveURL('/owner/bookings?id=7102')
  expect(writes).toEqual([{ id: paid, action: 'intent', version: 3, reason: intentBasis }])
})

test('写入与首次回读均中断时只能重读，关闭重开后也不重复发起', async ({ page }) => {
  const { created, persisted, writes } = await offlineFixture(page)
  await page.route('**/api/bookings/7102/intent', async (route) => {
    writes.push({ id: paid, action: 'intent', ...route.request().postDataJSON() })
    persisted.push(created)
    await page.route('**/api/owner/workspace/bookings/7102', (r) => r.abort('connectionreset'), { times: 1 })
    await route.abort('connectionreset')
  })
  await page.goto('/owner/bookings?id=7102')
  await offlineOpen(page).click()
  const modal = offlineDialog(page)
  await modal.getByLabel('发起依据').fill(intentBasis)
  await modal.getByRole('button', { name: '确认发起' }).click()
  await expect(modal.getByRole('alert')).toContainText('尚未核实提交结果')
  await modal.getByRole('button', { name: '关闭' }).click()
  await page.getByRole('button', { name: '核对线下成交结果' }).click()
  await expect(modal.getByLabel('发起依据')).toHaveCount(0)
  await modal.getByRole('button', { name: '重新读取预约和意向' }).click()
  await expect(page).toHaveURL('/owner/bookings?tab=intents&id=660')
  expect(writes).toHaveLength(1)
})

for (const state of ['对方已确认', '本人已确认', '逾期', '已产生成交奖励', '待双方确认'] as const) {
  test('同一到场记录不重复占用成交预留，线上转签条件核对 · ' + state, async ({ page }) => {
    const { current, created, persisted, writes } = await offlineFixture(page)
    if (state === '对方已确认') created.tenantConfirmed = true
    if (state === '本人已确认') created.ownerConfirmed = true
    if (state === '逾期') created.deadline = now
    if (state === '已产生成交奖励') {
      current.source = arrivalSource
      created.source = arrivalSource
      created.status = 'ENDED'
      created.tenantConfirmed = created.ownerConfirmed = true
    }
    persisted.push(created)
    await page.goto('/owner/bookings?id=' + paid)
    const existing = page.getByRole('link', { name: /成交意向 #660/ })
    await expect(existing).toBeVisible()
    await expect(offlineOpen(page)).toHaveCount(0)
    const invite = page.getByRole('link', { name: '发送合同签约邀请' })
    if (state === '待双方确认') {
      await expect(invite).toHaveAttribute('href', '/owner/contracts?bookingId=7102&version=3')
    } else {
      await expect(invite).toHaveCount(0)
    }
    if (state === '已产生成交奖励') {
      await expect(page.getByText('该预约已产生成交奖励，请在新的有效到场后发起意向。')).toBeVisible()
    }
    if (state === '逾期') {
      await existing.click()
      await expect(page).toHaveURL('/owner/bookings?tab=intents&id=660')
      await expect(page.getByText('出租对象 #' + current.unitId).first()).toBeVisible()
      await expect(page.getByRole('button', { name: '提出争议' })).toHaveCount(0)
      await expect(page.getByRole('button', { name: '确认签约与首租凭证' })).toHaveCount(0)
    }
    expect(writes).toHaveLength(0)
  })
}

for (const [status, expected] of [
  ['PENDING', '正在释放到场奖励预留'],
  ['REVIEW', '到场奖励预留还需人工核实'],
  ['DONE', '本次到场奖励预留已释放。'],
  [undefined, '请在推广钱包核对本次到场奖励预留'],
] as const) {
  test('关闭预约时依据实际钱包回执展示预留进度 ' + (status ?? '历史记录'), async ({ page }) => {
    const { rows } = await fixture(page)
    const record = rows.find(row => row.id === requested)!
    Object.assign(record, { status: 'EXPIRED', arrivalReservationId: 891, arrivalReleaseStatus: status })
    await page.goto('/owner/bookings?id=' + requested)
    await expect(page.getByText(expected)).toBeVisible()
    if (status !== 'DONE') await expect(page.getByText('本次到场奖励预留已释放。')).toHaveCount(0)
  })
}
