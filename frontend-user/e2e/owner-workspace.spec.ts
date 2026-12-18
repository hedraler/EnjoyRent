import { expect, test, type BrowserContext, type Page } from '@playwright/test'
import { expectRecordLayout } from './record-layout'
import { readFileSync } from 'node:fs'
import { mockConversationSocket } from './conversation-fixture'
import type { OwnerHome, OwnerOffer, OwnerVisit, OwnerNotice } from '../src/owner-workspace'

const owner = { id: 41, username: 'linqing', roles: ['TENANT', 'CREATOR', 'OWNER'] }
const today = '2026-11-27'
const at = (clock: string, day = today) => new Date(day + 'T' + clock + ':00+08:00').toISOString()
const now = at('13:00')
const images = ['living-room.jpg', 'interior.jpg', 'bedroom.jpg'].map((name) =>
  readFileSync('../docs/designs/creator-workspace-assets/' + name),
)
const homes: OwnerHome[] = [
  ['桂雨里', '南向一居', '西湖区', '2 幢 402 室', 'WHOLE', 48, 280000],
  ['青禾里', '阳光两居', '拱墅区', '3 幢 501 室', 'WHOLE', 76, 360000],
  ['云栖公寓', '朝南主卧', '滨江区', '1 幢 302 室', 'ROOM', 22, 185000],
].map(([title, unit, district, address, mode, area, rentFen], i) => ({
  propertyId: i + 1,
  unitId: i + 11,
  title: String(title),
  unit: String(unit),
  city: '杭州',
  district: String(district),
  address: String(address),
  mode: String(mode),
  area: Number(area),
  rentFen: Number(rentFen),
  units: 1,
  photoId: 21 + i,
}))
const visit = (
  id: number,
  i: number,
  tenant: string,
  clock: string,
  status: string,
  day = today,
): OwnerVisit => ({
  id,
  home: homes[i]!,
  tenant,
  startsAt: at(clock, day),
  status,
  version: 4,
  paymentDeadline: null,
  arrivalFen: id === 83 ? 2000 : 0,
})
function offer(id: number, i: number, creator: string): OwnerOffer {
  return {
    creator,
    home: homes[i]!,
    createdAt: at('10:45'),
    quote: {
      id,
      unitId: i + 11,
      ownerUserId: 41,
      creatorUserId: id + 100,
      arrivalFen: 2000,
      arrivalFeeFen: 12,
      arrivalNetFen: 1988,
      dealFen: 100000,
      dealFeeFen: 600,
      dealNetFen: 99400,
      feePerMille: 6,
      expiresAt: '2026-12-31T15:59:00Z',
      status: 'PENDING',
      version: 7,
      reason: '',
    },
  }
}
async function fixture(
  context: BrowserContext,
  { roles = owner.roles, guest = false, pending = false, empty = false } = {},
) {
  const person = { ...owner, roles },
    tokens = { user: person, accessToken: 'owner-test', refreshToken: 'refresh-owner-test' }
  await mockConversationSocket(context, person.id)
  if (!guest)
    await context.addInitScript(
      (tokens) => localStorage.setItem('enjoy-rent.tokens', JSON.stringify(tokens)),
      tokens,
    )
  const visits = empty
    ? []
    : [
        visit(81, 1, '许同学', '10:00', 'ARRIVED'),
        visit(82, 0, '周同学', '14:30', 'PAID'),
        visit(83, 2, '陈同学', '16:00', 'REQUESTED'),
        visit(84, 1, '叶同学', '11:00', 'PAID', '2026-11-28'),
      ]
  const offers = empty ? [] : [offer(12, 0, '林间手记'), offer(14, 1, '住进杭州')]
  const notices: OwnerNotice[] = empty
    ? []
    : [
        {
          id: 811,
          title: '林间手记提交了推广申请',
          kind: 'COOPERATION',
          recordId: 12,
          bookingId: null,
          contractId: null,
          createdAt: now,
          readAt: null,
        },
      ]
  const budget = { accountId: 9, currency: 'CNY', availableFen: 240000, frozenFen: 12000, version: 1 }
  const writes: { path: string; body: Record<string, unknown> }[] = [],
    reads: string[] = []
  const state = { failNextOverview: false, conflictNext: false, brokenPhoto: false }
  await context.route('**/api/**', async (route) => {
    const u = new URL(route.request().url()),
      path = u.pathname,
      q = u.searchParams,
      method = route.request().method()
    const p = Number(q.get('page') || 1),
      size = Number(q.get('size') || 8)
    const paged = <T>(items: T[]) => ({
      items: items.slice((p - 1) * size, p * size),
      total: items.length,
      page: p,
      size,
    })
    const send = (data: unknown, status = 200, message = '成功') =>
      route.fulfill({ status, json: { code: status === 200 ? 0 : status, message, data } })
    if (method === 'POST') writes.push({ path, body: route.request().postDataJSON() })
    else reads.push(path + u.search)
    if (path === '/api/me') return send(person)
    if (path === '/api/profile') return send({ displayName: '林青' })
    if (path === '/api/auth/login') return send(tokens)
    if (path === '/api/me/unread-counts') return send({ notifications: 0, messages: 0 })
    if (path === '/api/owner-applications')
      return send(
        paged(
          pending
            ? [
                {
                  id: 2,
                  status: 'PENDING',
                  legalName: '林青',
                  firstHousing: {id:3,status:'PENDING'},
                  identityFileIds: [],
                  createdAt: now,
                  history: [],
                },
              ]
            : [],
        ),
      )
    if (path === '/api/owner/workspace/overview') {
      if (state.failNextOverview) {
        state.failNextOverview = false
        return send(null, 503, '工作台暂不可用')
      }
      const waiting = offers.filter((x) => x.quote.status === 'PENDING'),
        requested = visits.filter((x) => x.status === 'REQUESTED')
      const tomorrow = q.get('day') === '1',
        next = visits.find((v) => v.status === 'PAID')
      return send({
        today,
        nextVisit: next ?? null,
        schedule: paged(visits.filter((v) => v.startsAt.startsWith(tomorrow ? '2026-11-28' : today))),
        homes: empty ? [] : homes,
        pendingOffers: waiting.length,
        firstOffer: waiting[0] ?? null,
        pendingVisits: requested.length,
        firstRequest: requested[0] ?? null,
        bills: { pendingCount: 2, pendingFen: 480000 },
        budget,
      })
    }
    if (path === '/api/owner/workspace/offers')
      return send(
        paged(offers.filter((x) => q.get('status') === 'all' || x.quote.status === q.get('status'))),
      )
    const id = Number(path.split('/').pop())
    if (path.startsWith('/api/owner/workspace/offers/')) return send(offers.find((x) => x.quote.id === id))
    if (path === '/api/owner/workspace/requests')
      return send(paged(visits.filter((x) => x.status === 'REQUESTED')))
    if (path.startsWith('/api/owner/workspace/visits/')) return send(visits.find((x) => x.id === id))
    if (path === '/api/owner/workspace/notices')
      return send({ notices: paged(notices), unreadTotal: notices.filter((n) => !n.readAt).length })
    if (path.startsWith('/api/notifications/') && path.endsWith('/read')) {
      const n = notices.find((n) => n.id === Number(path.split('/')[3]))!
      n.readAt = now
      return send(null)
    }
    if (path.startsWith('/api/cooperations/') && method === 'POST') {
      const o = offers.find((x) => x.quote.id === Number(path.split('/')[3]))!
      if (state.conflictNext) {
        state.conflictNext = false
        o.quote.version++
        return send(null, 409, '报价版本已变化，请重新核对')
      }
      const body = route.request().postDataJSON()
      if (body.version !== o.quote.version) return send(null, 409, '版本已变化')
      o.quote.status = path.endsWith('/revoke') ? 'REVOKED' : body.approve ? 'ACTIVE' : 'REJECTED'
      o.quote.version++
      return send(o.quote)
    }
    if (path === '/api/bookings/83/accept') {
      const v = visits.find((v) => v.id === 83)!
      v.status = 'ACCEPTED'
      v.version++
      budget.availableFen -= v.arrivalFen
      budget.frozenFen += v.arrivalFen
      return send(v)
    }
    if (path === '/api/owner/workspace/bookings/82')
      return send({
        ...visits[1],
        title: homes[0]!.title,
        unitId: 11,
        ownerUserId: 41,
        tenantUserId: 52,
        paymentStatus: 'PAID',
        source: null,
      })
    if (path === '/api/wallet/top-up-options') return send({ enabled: false, packages: [] })
    if (path === '/api/owner/workspace/contracts/95')
      return send({
        id: 95,
        intentId: 31,
        bookingId: 82,
        ownerUserId: 41,
        tenantUserId: 52,
        ownerUsername: '林青',
        tenantUsername: '周同学',
        monthlyRentFen: 280000,
        startDate: today,
        endDate: '2027-01-27',
        termMonths: 2,
        paymentCycleMonths: 1,
        bodyText: '合同条款',
        status: 'ACTIVE',
        ownerSignedAt: now,
        tenantSignedAt: now,
        tenantSignature: '周同学',
        availableCreditFen: 0,
        bills: [
          {
            id: 91,
            periodNo: 2,
            periodStart: '2026-12-27',
            periodEnd: '2027-01-27',
            dueAt: now,
            amountFen: 280000,
            status: 'PENDING',
          },
        ],
      })
    if (path === '/api/owner/workspace/intents/31')
      return send({
        id: 31,
        bookingId: 82,
        unitId: 11,
        ownerUserId: 41,
        tenantUserId: 52,
        status: 'ACTIVE',
        version: 1,
        deadline: now,
        ownerConfirmed: true,
        tenantConfirmed: true,
        contractId: 95,
        ownerEvidence: [],
        tenantEvidence: [],
      })
    if (path === '/api/owner/workspace/rewards/92')
      return send({
        id: 92,
        bookingId: 82,
        intentId: 31,
        kind: 'DEAL_REWARD',
        ownerUserId: 41,
        creatorUserId: 61,
        grossFen: 100000,
        feeFen: 600,
        netFen: 99400,
        status: 'SETTLED',
        eligibleAt: now,
        reason: '',
        reversed: false,
      })
    if (path.startsWith('/api/files/')) {
      if (state.brokenPhoto) return route.fulfill({ status: 404, body: '' })
      return route.fulfill({ contentType: 'image/jpeg', body: images[Number(path.split('/')[3]) - 21] })
    }
    if (path === '/api/discovery/location/status') return send({ enabled: false })
    if (path === '/api/discovery/posts') return send(paged([]))
    return send(paged([]))
  })
  return { state, visits, offers, notices, writes, reads }
}
async function enter(page: Page) {
  await page.clock.install({ time: new Date(now) })
  await page.goto('/owner')
  await expect(page.locator('.ow-budget-strip')).toBeVisible()
}
async function selectOffer(page: Page, name: string) {
  await page.getByRole('button', { name: /创作者报价待确认/ }).click()
  await page
    .getByRole('dialog')
    .getByRole('button', { name: new RegExp(name) })
    .click()
  await expect(page.getByRole('heading', { name: '奖励报价' })).toBeVisible()
}
test('双角色从更多在新标签页打开房东首页，租客页保留', async ({ page, context }) => {
  await fixture(context)
  await page.goto('/')
  await page.getByRole('button', { name: '更多', exact: true }).hover()
  await expect(page.getByRole('link', { name: '创作者工作台', exact: true })).toHaveAttribute(
    'target',
    '_blank',
  )
  const link = page.getByRole('link', { name: '房东工作台', exact: true })
  const popup = context.waitForEvent('page')
  await link.click()
  const work = await popup
  await expect(work).toHaveURL('/owner')
  const links = work.getByRole('navigation', { name: '房东工作台导航' }).getByRole('link')
  await expect(links).toHaveCount(7)
  await expect(links).toHaveText(['工作台首页', '房源管理', '接待预约', '租赁合同', '推广合作', '推广预算', '优惠券活动'])
  await expect(links.filter({ hasText: '优惠券活动' })).toHaveAttribute('href', '/owner/coupons')
  await expect(work.locator('.discovery-sidebar')).toHaveCount(0)
  await expect(page).toHaveURL('/')
})
test('未登录深链接登录后回到原栏目', async ({ page, context }) => {
  await fixture(context, { guest: true })
  await page.goto('/owner/cooperations?status=PENDING')
  await expect(page.getByRole('heading', { name: '登录享租客' })).toBeVisible()
  expect(new URL(page.url()).searchParams.get('redirect')).toBe('/owner/cooperations?status=PENDING')
  await page.getByLabel('用户名', { exact: true }).fill('owner_fixture')
  await page.getByLabel('密码', { exact: true }).fill('FakePassword123!')
  await page.getByRole('button', { name: '登录', exact: true }).click()
  await expect(page).toHaveURL('/owner/cooperations?status=PENDING')
  await expect(page.getByRole('button', { name: '待确认', exact: true })).toHaveAttribute(
    'aria-pressed',
    'true',
  )
})
test('认证待审账号进入进度页，没有访问房东业务数据', async ({ page, context }) => {
  const api = await fixture(context, { roles: ['TENANT', 'CREATOR'], pending: true })
  await page.goto('/owner/bookings?id=82')
  await expect(page).toHaveURL('/owner-application')
  await expect(page.getByRole('heading', { name: '材料已收到，请等待审核' })).toBeVisible()
  expect(api.reads.some((url) => url.startsWith('/api/owner/workspace'))).toBe(false)
})
test('日程、真实房源照片和报价抽屉适配桌面，通知已读保持待办', async ({ page, context }) => {
  const api = await fixture(context)
  await page.setViewportSize({ width: 1600, height: 960 })
  await enter(page)
  await expect(page.locator('.ow-hero-time')).toHaveText('14:30')
  await expect(page.locator('.ow-home-row')).toHaveCount(3)
  await expect(page.locator('.ow-task-count')).toHaveText('3 项')
  await expect(page.getByText(/待收租金 2 期/)).toContainText('4,800.00')
  await expect(page.locator('.ow-next-visit figure img')).toBeVisible()
  await page.screenshot({
    path: test.info().outputPath('overview-implemented.png'),
    animations: 'disabled',
  })
  await page.getByRole('button', { name: '明天', exact: true }).click()
  await expect(page.locator('.ow-visit-row')).toHaveCount(1)
  await expect(page.locator('.ow-visit-row')).toContainText('叶同学')
  await page.getByRole('button', { name: '今天', exact: true }).click()
  await expect(page.locator('.ow-visit-row')).toHaveCount(3)
  await page.getByRole('button', { name: '查看房东业务通知' }).click()
  await page.getByRole('button', { name: /林间手记提交了推广申请/ }).click()
  await expect(page.getByRole('dialog').getByRole('row', { name: /有效到场/ })).toContainText('¥19.88')
  await expect(page.locator('.ow-quote-total')).toContainText('¥1,020.00')
  await page.screenshot({
    path: test.info().outputPath('cooperation-implemented.png'),
    animations: 'disabled',
  })
  await page.keyboard.press('Escape')
  await expect(page.locator('.ow-task-count')).toHaveText('3 项')
  expect(api.writes.map((w) => w.path)).toEqual(['/api/notifications/811/read'])
  await expect(page.locator('.ow-icon-btn i')).toHaveCount(0)
  for (const width of [1280, 1440, 1600]) {
    await page.setViewportSize({ width, height: 900 })
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
  }
  await page.getByRole('button', { name: '查看接待安排', exact: true }).click()
  await page.getByRole('link', { name: '打开预约记录' }).click()
  await expect(page).toHaveURL('/owner/bookings?id=82')
  await expect(page.getByRole('button', { name: '核验到场' })).toBeVisible()
  expect(api.reads).toContain('/api/owner/workspace/bookings/82')
})
test('选择创作者并核对原报价，二次确认授权或拒绝后待办同步，授权可撤销', async ({ page, context }) => {
  const api = await fixture(context)
  await enter(page)
  await selectOffer(page, '住进杭州')
  await page.getByRole('button', { name: '接受报价' }).click()
  await expect(page.getByRole('heading', { name: '确认授予推广权限？' })).toBeVisible()
  expect(api.writes).toHaveLength(0)
  await page.getByRole('button', { name: '确认授权' }).click()
  await expect(page.locator('.ow-task-count')).toHaveText('2 项')
  expect(api.writes[0]).toMatchObject({
    path: '/api/cooperations/14/decision',
    body: { approve: true, version: 7 },
  })
  await expect(page.locator('.ow-budget-strip')).toContainText('¥2,400.00')
  await selectOffer(page, '林间手记')
  await page.getByRole('button', { name: '拒绝申请' }).click()
  await page.getByRole('button', { name: '返回核对' }).click()
  await page.getByRole('button', { name: '拒绝申请' }).click()
  await page.getByRole('button', { name: '确认拒绝' }).click()
  await expect(page.locator('.ow-task-count')).toHaveText('1 项')
  expect(api.writes[1]).toMatchObject({
    path: '/api/cooperations/12/decision',
    body: { approve: false, version: 7 },
  })
  await page.getByRole('link', { name: '推广合作', exact: true }).click()
  await page.getByRole('button', { name: '已授权', exact: true }).click()
  await page.getByRole('button', { name: /住进杭州/ }).click()
  await page.getByRole('button', { name: '撤销授权', exact: true }).click()
  await page.getByRole('button', { name: '确认撤销', exact: true }).click()
  await expect(page.getByText('该状态下暂无合作申请。')).toBeVisible()
  expect(api.writes[2]).toMatchObject({ path: '/api/cooperations/14/revoke', body: { version: 8 } })
})
test('版本冲突重新读取报价，确认接待才预留到场奖励', async ({ page, context }) => {
  const api = await fixture(context)
  api.state.conflictNext = true
  await enter(page)
  await selectOffer(page, '林间手记')
  await page.getByRole('button', { name: '接受报价' }).click()
  await page.getByRole('button', { name: '确认授权' }).click()
  await expect(page.getByRole('alert')).toContainText('报价版本已变化')
  await expect(page.getByRole('button', { name: '确认授权' })).toHaveCount(0)
  await page.getByRole('button', { name: '接受报价' }).click()
  await page.getByRole('button', { name: '确认授权' }).click()
  await expect(page.getByRole('dialog')).toHaveCount(0)
  expect(api.writes.map((w) => w.body.version)).toEqual([7, 8])
  await page.getByRole('button', { name: /看房预约待确认/ }).click()
  await expect(page.getByRole('dialog')).toContainText('租客预约款¥50.00')
  await expect(page.getByRole('dialog')).toContainText('本次接待需预留到场奖励¥20.00')
  await page.getByRole('button', { name: '确认接待' }).click()
  await expect(page.locator('.ow-budget-strip')).toContainText('¥2,380.00')
  await expect(page.locator('.ow-budget-strip')).toContainText('¥140.00')
  expect(api.writes[2]).toMatchObject({ path: '/api/bookings/83/accept', body: { version: 4 } })
})
test('加载失败可重试，空态保留进入房源和预约的入口', async ({ page, context }) => {
  const api = await fixture(context, { empty: true })
  api.state.failNextOverview = true
  await page.goto('/owner')
  await expect(page.getByRole('alert')).toContainText('工作台暂不可用')
  await expect(page.getByText('当前待办已处理完。')).toHaveCount(0)
  await page.getByRole('button', { name: '重新加载工作台' }).click()
  await expect(page.getByRole('heading', { name: '暂无待到场的预约' })).toBeVisible()
  await expect(page.getByText('今天暂无接待安排。')).toBeVisible()
  await expect(page.getByRole('link', { name: '发布第一套房源' })).toHaveAttribute(
    'href',
    '/owner/properties/new',
  )
})
test('未来日期和照片失败时仍能查看准确的接待', async ({ page, context }) => {
  const api = await fixture(context)
  api.visits[1]!.status = 'CANCELLED'
  api.state.brokenPhoto = true
  await enter(page)
  await expect(page.locator('.ow-next-label')).toContainText('11月28日')
  await expect(page.locator('.ow-next-visit .ow-photo-fallback')).toBeVisible()
  await page.getByRole('button', { name: '查看接待安排' }).click()
  await expect(page.getByRole('dialog')).toContainText('预约 #84')
})
test('首页日程与待处理清单分页后仍选中指定记录', async ({ page, context }) => {
  const api = await fixture(context)
  for (let i = 0; i < 8; i++) {
    api.offers.push(offer(40 + i, 1, '创作者' + i))
    api.visits.push(visit(90 + i, 2, '看房租客' + i, '17:00', 'REQUESTED'))
  }
  await enter(page)
  await expect(page.locator('.ow-task-count')).toHaveText('19 项')
  await page.locator('.ow-schedule').getByRole('button', { name: '下一页' }).click()
  await expect(page.locator('.ow-visit-row').first()).toContainText('看房租客0')
  await page.getByRole('button', { name: /看房预约待确认/ }).click()
  const drawer = page.getByRole('dialog')
  await drawer.getByRole('button', { name: '下一页' }).click()
  await drawer.getByRole('button', { name: /看房租客7/ }).click()
  await expect(drawer).toContainText('预约 #97')
  await page.keyboard.press('Escape')
  await page.getByRole('button', { name: /创作者报价待确认/ }).click()
  await drawer.getByRole('button', { name: '下一页' }).click()
  await drawer.getByRole('button', { name: /创作者7/ }).click()
  await expect(drawer).toContainText('合作申请 #47')
})
test('从房东通知定位具体账单、意向和奖励，处理动作留在房东工作台', async ({ page, context }) => {
  const api = await fixture(context)
  const base = api.notices[0]!
  api.notices.push(
    { ...base, id: 812, title: '第二期租金账单', kind: 'RENT_BILL', recordId: 91, contractId: 95 },
    { ...base, id: 813, title: '成交意向已确认', kind: 'INTENT', recordId: 31 },
    { ...base, id: 814, title: '成交奖励已结算', kind: 'REWARD', recordId: 92 },
  )
  await enter(page)
  const inbox = page.getByRole('button', { name: '查看房东业务通知' }),
    drawer = page.getByRole('dialog')
  await inbox.click()
  await drawer.getByRole('button', { name: /第二期租金账单/ }).click()
  await expect(page).toHaveURL('/owner/contracts?id=95&bill=91')
  await expect(page.locator('#rent-bill-91')).toBeFocused()
  await inbox.click()
  await drawer.getByRole('button', { name: /成交意向已确认/ }).click()
  await expect(page.getByRole('heading', { name: /成交意向 #31/ })).toBeVisible()
  await expect(page.getByRole('link', { name: '查看线上合同与租金账单' })).toHaveAttribute(
    'href',
    '/owner/contracts?id=95',
  )
  await inbox.click()
  await drawer.getByRole('button', { name: /成交奖励已结算/ }).click()
  await expect(page).toHaveURL('/owner/bookings?tab=rewards&id=92')
  await expect(page.getByRole('heading', { name: /独立成交奖励/ })).toBeVisible()
  expect(api.writes.map((x) => x.path)).toEqual([
    '/api/notifications/812/read',
    '/api/notifications/813/read',
    '/api/notifications/814/read',
  ])
})

test('房东提交本人的签约凭证后保留当前意向，可就同一意向提出争议', async ({ page, context }) => {
  await fixture(context)
  await page.clock.install({ time: new Date(now) })
  const target = {
    id: 36, bookingId: 82, unitId: 11, ownerUserId: owner.id, tenantUserId: 52,
    status: 'DRAFT', version: 2, deadline: at('11:00', '2026-11-28'),
    ownerConfirmed: false, tenantConfirmed: false, ownerEvidence: [] as number[], tenantEvidence: [],
    source: null, reviewReason: '',
  }
  const writes: unknown[] = []
  await page.route('**/api/intents?**', route => route.fulfill({
    json: { code: 0, data: { items: [{ ...target, id: 35 }, target], total: 2, size: 10, page: 1 } },
  }))
  await page.route('**/api/files', route => route.fulfill({ json: { code: 0, data: { id: 87 } } }))
  await page.route('**/api/intents/36/*', route => {
    const body = route.request().postDataJSON()
    writes.push(body)
    if (route.request().url().endsWith('/confirm')) {
      target.ownerConfirmed = true
      target.ownerEvidence = body.evidenceFileIds
    } else {
      target.status = 'DISPUTED'
      target.reviewReason = body.reason
    }
    target.version++
    return route.fulfill({ json: { code: 0, data: target } })
  })
  await page.goto('/owner/bookings?tab=intents')
  await page.getByRole('button', { name: /成交意向 #36/ }).click()
  await page.getByRole('button', { name: '确认签约与首租凭证' }).click()
  await page.getByLabel('已完成线下签约').check()
  await page.getByLabel('首笔租金已完成线下支付').check()
  await page.locator('input[type=file]').setInputFiles({ name: 'receipt.jpg', mimeType: 'image/jpeg', buffer: images[0]! })
  await page.getByRole('button', { name: '提交本人确认' }).click()
  await expect(page.getByRole('heading', { name: '成交意向 #36 · 待租客确认' })).toBeVisible()
  await expect(page.getByRole('button', { name: '确认签约与首租凭证' })).toHaveCount(0)
  await page.getByRole('button', { name: '提出争议' }).click()
  const reason = '需要核对线下合同所记录的首租金额'
  await page.getByLabel('核查依据').fill(reason)
  await page.getByRole('button', { name: '提交争议' }).click()
  await expect(page.getByRole('heading', { name: '成交意向 #36 · 争议冻结' })).toBeVisible()
  expect(writes).toEqual([{ version: 2, signed: true, firstRentPaid: true, evidenceFileIds: [87] }, { version: 3, reason }])
})

test('房东奖励异议根据回读更新结算状态，身份不符及无效深链都不能办理', async ({ page, context }) => {
  await fixture(context)
  const reward = { id: 94, bookingId: 82, intentId: 36, kind: 'DEAL_REWARD', ownerUserId: owner.id, creatorUserId: 61,
    grossFen: 100000, feeFen: 600, netFen: 99400, status: 'WAITING', eligibleAt: now, reason: '', reversed: false }
  const writes: unknown[] = []
  await page.route('**/api/owner/workspace/rewards/94', route => route.fulfill({ json: { code: 0, data: reward } }))
  await page.route('**/api/rewards/94/dispute', route => {
    const body = route.request().postDataJSON()
    writes.push(body)
    reward.status = 'DISPUTED'
    reward.reason = body.reason
    return route.fulfill({ json: { code: 0, data: null } })
  })
  await page.goto('/owner/bookings?tab=rewards&id=94')
  await page.getByRole('button', { name: '提出异议，冻结结算' }).click()
  const reason = '成交奖励应按签约时确认的合作约定核查'
  await page.getByLabel('核查依据').fill(reason)
  await page.getByRole('button', { name: '提交异议，冻结结算' }).click()
  await expect(page.getByText('争议冻结', { exact: true })).toBeVisible()
  await expect(page.getByText(reason)).toBeVisible()
  expect(writes).toEqual([{ version: 0, reason }])
  reward.ownerUserId = 43
  await page.reload()
  await expect(page.getByRole('alert')).toContainText('无法查看这条奖励')
  await page.goto('/owner/bookings?tab=rewards&id=abc')
  await expect(page.getByRole('alert')).toContainText('无法查看这条奖励')
  await expect(page.getByText('房东出资金额')).toHaveCount(0)
})

test('刷新时已移除的意向不会把取消操作转给另一条记录', async ({ page, context }) => {
  await fixture(context)
  const item = (id: number) => ({
    id, bookingId: 82, unitId: 11, ownerUserId: owner.id, tenantUserId: 52, status: 'DRAFT',
    version: 1, deadline: at('11:00', '2026-11-28'), ownerConfirmed: false, tenantConfirmed: false,
    ownerEvidence: [], tenantEvidence: [],
  })
  let items = [item(35), item(36)]
  const cancelled: string[] = []
  await page.route('**/api/intents?**', route => route.fulfill({
    json: { code: 0, data: { items, total: items.length, size: 10, page: 1 } },
  }))
  await page.route('**/api/intents/*/cancel', route => {
    cancelled.push(new URL(route.request().url()).pathname)
    items[0]!.status = 'CANCELLED'
    items[0]!.version++
    return route.fulfill({ json: { code: 0, data: items[0] } })
  })
  await page.goto('/owner/bookings?tab=intents')
  await page.getByRole('button', { name: /成交意向 #36/ }).click()
  await page.getByRole('button', { name: '取消意向', exact: true }).click()
  await page.getByLabel('取消原因').fill('预约双方已协商决定取消本次线下成交意向')
  items = [items[0]!]
  await page.evaluate(() => document.dispatchEvent(new Event('visibilitychange')))
  await expect(page.getByRole('alert')).toContainText('记录已变化')
  await expect(page.getByRole('button', { name: '确认取消意向' })).toHaveCount(0)
  expect(cancelled).toEqual([])
  await page.getByRole('button', { name: '取消意向', exact: true }).click()
  await expect(page.getByLabel('取消原因')).toHaveValue('')
  await page.getByLabel('取消原因').fill('房东与租客已确认无需保留当前成交意向')
  await page.getByRole('button', { name: '确认取消意向' }).click()
  await expect(page.getByRole('heading', { name: '成交意向 #35 · 已取消' })).toBeVisible()
  expect(cancelled).toEqual(['/api/intents/35/cancel'])
})

test.describe('手机房东工作台', () => {
  test.use({ viewport: { width: 390, height: 844 }, hasTouch: true })
  test('同一房源的不同房间可从报价列表和待办区分，打开原报价', async ({ page, context }) => {
    const api = await fixture(context)
    const title = '听雨西庭 · 阳台主卧与安静次卧'
    const names = ['朝南主卧带阳台', '北向次卧带书桌']
    api.offers.forEach((offer, i) => {
      offer.home = { ...offer.home, propertyId: 3, title, mode: 'ROOM', unit: names[i]! }
    })
    await enter(page)
    await page.getByRole('button', { name: /创作者报价待确认/ }).tap()
    const inbox = page.locator('.ow-inbox-items')
    await expect(inbox.locator('.ow-inbox-item')).toHaveCount(2)
    for (const width of [320, 390, 1024]) {
      await page.setViewportSize({ width, height: 844 })
      await expectRecordLayout(inbox, '.ow-row-copy small', '房东待办 ' + width)
    }
    await page.keyboard.press('Escape')
    await page.goto('/owner/cooperations')
    const panel = page.locator('.ow-records-panel')
    const records = panel.locator('.ow-record-row')
    await expect(records).toHaveCount(2)
    for (const [index, name] of names.entries()) {
      await expect(records.nth(index)).toContainText(title)
      await expect(records.nth(index)).toContainText(name)
    }
    for (const width of [320, 390, 700, 701, 768, 1024, 1440]) {
      await page.setViewportSize({ width, height: 844 })
      await expectRecordLayout(panel, '.ow-row-copy > *, .ow-record-row > span', '同一套房的报价 ' + width)
    }
    await page.setViewportSize({ width: 320, height: 844 })
    await records.filter({ hasText: names[1] }).tap()
    const drawer = page.getByRole('dialog')
    await expect(drawer).toContainText('合作申请 #14')
    await expect(drawer).toContainText(names[1]!)
    await expect(drawer).not.toContainText(names[0]!)
    await expect(drawer.getByRole('button', { name: '接受报价' })).toBeVisible()
    expect(api.writes).toEqual([])
  })

  test('报价详情的分隔点与短房间名保持同行', async ({ page, context }) => {
    const api = await fixture(context)
    const row = api.offers[0]!
    row.home = { ...row.home, title: '云栖南苑 · 带生活阳台的三居', unit: '整套三居' }
    await page.clock.install({ time: new Date(now) })
    await page.goto('/owner/cooperations')
    await page.getByRole('button', { name: /报价 #12/ }).tap()
    const title = page.getByRole('dialog').locator('.ow-detail-property strong')
    await expect(title).toContainText('整套三居')
    for (const width of [320, 375, 390, 400, 420, 521, 768, 1440]) {
      await page.setViewportSize({ width, height: 844 })
      const lines = await title.evaluate((node) => {
        const walker = document.createTreeWalker(node, NodeFilter.SHOW_TEXT)
        let text: Node | null
        while ((text = walker.nextNode())) {
          const value = text.textContent || ''
          if (!/·\s*整套三居/.test(value)) continue
          const range = document.createRange()
          range.setStart(text, value.lastIndexOf('·'))
          range.setEnd(text, value.trimEnd().length)
          return range.getClientRects().length
        }
        return 0
      })
      expect.soft(lines, '报价详情房间名 ' + width).toBe(1)
    }
    expect(api.writes).toEqual([])
  })

  for (const maximum of [false, true]) {
    test('房东报价的承担金额、平台服务费和实得不用横向拖动 ' + (maximum ? '上限' : '常规'), async ({ page, context }) => {
      const api = await fixture(context)
      if (maximum) {
        const row = api.offers[0]!
        row.home = { ...row.home, title: '长标题住宅'.repeat(16), unit: 'A'.repeat(40) }
        Object.assign(row.quote, {
          arrivalFen: 100000000, arrivalFeeFen: 600000, arrivalNetFen: 99400000,
          dealFen: 100000000, dealFeeFen: 600000, dealNetFen: 99400000,
        })
      }
      await page.clock.install({ time: new Date(now) })
      await page.goto('/owner/cooperations')
      const panel = page.locator('.ow-records-panel')
      await expect(panel.locator('.ow-record-row')).toHaveCount(2)
      await page.setViewportSize({ width: 320, height: 844 })
      await expectRecordLayout(panel, '.ow-row-copy > *, .ow-record-row > span', '报价摘要')
      await page.getByRole('button', { name: /报价 #12/ }).tap()
      const drawer = page.getByRole('dialog')
      const body = drawer.locator('.ow-drawer-body')
      const table = drawer.locator('.ow-rewards')
      await expect(table.getByRole('columnheader')).toHaveText(['达成条件', '房东承担', '平台服务费', '创作者实得'])
      await expect(table.getByRole('rowheader')).toHaveText(['有效到场', '租赁成交'])
      const amounts = maximum
        ? ['¥1,000,000.00', '¥6,000.00', '¥994,000.00', '¥1,000,000.00', '¥6,000.00', '¥994,000.00']
        : ['¥20.00', '¥0.12', '¥19.88', '¥1,000.00', '¥6.00', '¥994.00']
      await expect(table.getByRole('cell')).toHaveText(amounts)
      await expect(drawer.locator('.ow-quote-total strong')).toHaveText(maximum ? '¥2,000,000.00' : '¥1,020.00')
      for (const width of [320, 390, 520, 521, 700, 768, 1440]) {
        await page.setViewportSize({ width, height: 844 })
        await expectRecordLayout(body, '.ow-detail-property strong, .ow-rewards, tbody td, .ow-quote-total > *', '报价详情 ' + width)
        if (width === 320 || width === 390) {
          await table.screenshot({ path: test.info().outputPath('reward-split-' + width + '.png'), animations: 'disabled' })
        }
      }
      await page.setViewportSize({ width: 320, height: 844 })
      await drawer.getByRole('button', { name: '接受报价' }).tap()
      await expect(drawer.getByRole('heading', { name: '确认授予推广权限？' })).toBeVisible()
      await expectRecordLayout(body, '.ow-intro, .ow-decision-note, .ow-detail-property strong', '授权二次确认')
      await expect(drawer.getByRole('button', { name: '确认授权' })).toBeVisible()
      expect(api.writes).toEqual([])
    })
  }

  test('菜单可触屏开合，点选路由后关闭，对话框打开时转回大屏恢复侧栏', async ({ page, context }) => {
    await fixture(context)
    await page.goto('/owner')
    const trigger = page.getByRole('button', { name: '打开房东工作台菜单' })
    await trigger.tap()
    const menu = page.getByRole('dialog', { name: '房东工作台菜单' })
    await expect(menu).toBeInViewport()
    await menu.getByRole('link', { name: '推广合作' }).tap()
    await expect(page).toHaveURL(/\/owner\/cooperations/)
    await expect(menu).toBeHidden()
    await trigger.tap()
    await page.setViewportSize({ width: 1360, height: 880 })
    await expect(menu).toBeHidden()
    await expect(trigger).toBeHidden()
    await expect(page.getByRole('navigation', { name: '房东工作台导航' })).toBeInViewport()
    await page.setViewportSize({ width: 390, height: 844 })
    await expect(trigger).toHaveAttribute('aria-expanded', 'false')
  })
})
