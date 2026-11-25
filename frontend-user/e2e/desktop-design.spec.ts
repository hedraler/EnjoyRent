import { test, expect, type Page } from '@playwright/test'
import { existsSync, readFileSync } from 'node:fs'
import { mockConversationSocket } from './conversation-fixture'

const user = { id: 99, username: 'desktop_review', roles: ['TENANT', 'OWNER', 'ADMIN', 'CREATOR'] }
const time = '2026-11-19T04:00:00Z'
const tinyPng = Buffer.from(
  'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=',
  'base64',
)
const photos = ['home-a-photo.jpg', 'home-a-bedroom.jpg', 'home-a-interior.jpg'].map((name) => {
  const path = `../.local/${name}`
  return {
    body: existsSync(path) ? readFileSync(path) : tinyPng,
    contentType: existsSync(path) ? 'image/jpeg' : 'image/png',
  }
})
const property = {
  id: 7,
  version: 2,
  revisionNumber: 1,
  rentalMode: 'ROOM',
  status: 'APPROVED',
  published: true,
  title: '阳光花园，明亮舒适的独立房间',
  province: '浙江省',
  city: '杭州',
  district: '西湖区',
  community: '阳光花园',
  address: null,
  description: '客厅采光充足，生活空间整洁。\n房间独立出租，共享客厅与厨房，可直接与房东沟通看房时间。',
  ownershipFileId: null,
  photoFileIds: [11, 21, 31],
  units: [
    { id: 101, code: 'ROOM_A', name: '朝南主卧', area: 22, monthlyRentFen: 180000 },
    { id: 102, code: 'ROOM_B', name: '安静次卧', area: 14.5, monthlyRentFen: 150000 },
  ],
  history: [],
  updatedAt: time,
}
const owned = { ...property, address: '示例街道3号2单元（虚构）', ownershipFileId: 91 }
const application = {
  id: 3,
  applicantUserId: 42,
  legalName: '林女士（示例）',
  identityFileIds: [91],
  status: 'PENDING',
  reviewReason: null,
  createdAt: time,
  history: [],
}
const coop = {
  id: 3,
  unitId: 101,
  ownerUserId: 99,
  creatorUserId: 42,
  arrivalFen: 2000,
  dealFen: 100000,
  arrivalFeeFen: 12,
  arrivalNetFen: 1988,
  dealFeeFen: 600,
  dealNetFen: 99400,
  expiresAt: time,
  status: 'PENDING',
  version: 1,
  reason: '待房东确认合作',
  rulesVersion: 'v1',
}
const post = {
  id: 5,
  authorUserId: 42,
  title: '在城西找到一处安静的住处',
  body: '采光、公共空间和日常生活便利，是我看房时最关心的事。\n分享这次看房的体验，也欢迎留言交流。',
  photoFileIds: [11, 21],
  cooperationId: 3,
  unitId: 101,
  propertyId: 7,
  cardActive: true,
  status: 'PUBLIC',
  version: 0,
  createdAt: time,
}
const booking = {
  id: 8,
  unitId: 101,
  propertyId: 7,
  tenantUserId: 99,
  ownerUserId: 77,
  title: property.title,
  address: null,
  startsAt: '2026-11-20T06:00:00Z',
  status: 'ACCEPTED',
  version: 1,
  source: null,
  arrivalReservationId: 1,
  paymentDeadline: time,
  paymentStatus: 'NONE',
  arrivedAt: null,
  reviewReason: '',
  createdAt: time,
}

async function fixture(
  page: Page,
  { login = true, contactFailure = false, availabilityFailure = false } = {},
) {
  await page.setViewportSize({ width: 1440, height: 1000 })
  if (login)
    await page.addInitScript(
      (person) =>
        localStorage.setItem(
          'enjoy-rent.tokens',
          JSON.stringify({
            accessToken: 'design-access',
            refreshToken: 'design-refresh',
            tokenType: 'Bearer',
            expiresIn: 900,
            user: person,
          }),
        ),
      user,
    )
  const calls: { path: string; method: string; body: unknown }[] = []
  await mockConversationSocket(page, user.id, (body) =>
    calls.push({ path: '/ws/conversations', method: 'WS', body }),
  )
  await page.route('**/api/**', async (route) => {
    const req = route.request(),
      url = new URL(req.url()),
      path = url.pathname
    const send = (data: unknown, status = 200) =>
      route.fulfill({
        status,
        contentType: 'application/json',
        body: JSON.stringify({
          code: status === 200 ? 0 : 50301,
          message: status === 200 ? '成功' : '服务暂不可用',
          data,
        }),
      })
    const list = (items: unknown[]) =>
      send({ items, page: Number(url.searchParams.get('page') ?? 1), size: 10, total: items.length })
    if (req.method() !== 'GET')
      calls.push({ path, method: req.method(), body: req.postData() ? req.postDataJSON() : null })
    if (/^\/api\/files\/\d+\/content$/.test(path))
      return route.fulfill({
        status: 200,
        ...(photos[Math.floor(Number(path.split('/')[3]) / 10) - 1] ?? photos[0]!),
      })
    if (path === '/api/me') return send(user)
    if (path === '/api/me/posts') return list([])
    if (path === '/api/me/unread-counts') return send({ notifications: 0, messages: 0 })
    if (path === '/api/auth/login')
      return send({
        accessToken: 'design-access',
        refreshToken: 'design-refresh',
        tokenType: 'Bearer',
        expiresIn: 900,
        user,
      })
    if (path === '/api/auth/register' || path === '/api/auth/logout') return send(null)
    if (path === '/api/properties/7/availability')
      return availabilityFailure
        ? send(null, 503)
        : send([
            { unitId: 101, status: 'AVAILABLE' },
            { unitId: 102, status: 'RENTED' },
          ])
    if (path === '/api/properties/7') return send(property)
    if (path === '/api/properties') return list([property])
    if (path === '/api/owner/properties/7') return send(owned)
    if (path.endsWith('/revisions'))
      return list([
        { revisionNumber: 1, snapshot: { input: { ...owned }, units: property.units }, createdAt: time },
      ])
    if (path === '/api/owner/properties')
      return list([
        owned,
        {
          ...owned,
          id: 8,
          title: '城西小筑，整套住房待提交',
          status: 'DRAFT',
          published: false,
          rentalMode: 'WHOLE',
          units: [{ id: 201, code: 'WHOLE', name: '整套房屋', area: 60, monthlyRentFen: 320000 }],
        },
      ])
    if (path === '/api/admin/owner-applications')
      return list([application, { ...application, id: 4, applicantUserId: 43, legalName: '周先生（示例）' }])
    if (path === '/api/owner-applications') return list([])
    if (path === '/api/admin/properties')
      return list([
        { ...owned, status: 'PENDING', published: false },
        {
          ...owned,
          id: 8,
          title: '城西小筑，安静的整套住房',
          status: 'PENDING',
          published: false,
          rentalMode: 'WHOLE',
        },
      ])
    if (path === '/api/posts' || path === '/api/favorites') return list([post])
    if (path === '/api/cooperations') return list([coop])
    if (path === '/api/bookings') return list([booking])
    if (path === '/api/intents') return list([])
    if (path === '/api/rewards') return list([])
    if (path === '/api/wallet')
      return send({ accountId: 11, currency: 'CNY', availableFen: 800000, frozenFen: 200000, version: 2 })
    if (path === '/api/wallet/top-up-options') return send({ enabled: false, packages: [] })
    if (path === '/api/wallet/transactions')
      return list([
        {
          id: 1,
          kind: 'RESERVE',
          businessType: 'ARRIVAL_REWARD',
          businessKey: 'booking:8',
          amountFen: 200000,
          availableAfter: 800000,
          frozenAfter: 200000,
          note: '预约对应的推广奖励资金预留',
          createdAt: time,
          entries: [
            { bucket: 'AVAILABLE', deltaFen: -200000, balanceAfter: 800000 },
            { bucket: 'FROZEN', deltaFen: 200000, balanceAfter: 200000 },
          ],
        },
      ])
    if (path === '/api/wallet/reservations')
      return list([
        {
          id: 3,
          purpose: 'ARRIVAL_REWARD',
          businessKey: 'booking:8',
          amountFen: 200000,
          status: 'RESERVED',
          reserveTransactionId: 1,
          releaseTransactionId: null,
          createdAt: time,
          releasedAt: null,
        },
      ])
    if (path === '/api/notifications')
      return list([
        {
          id: 1,
          title: '房东已接受你的看房预约',
          subjectType: 'BOOKING',
          subjectId: 8,
          createdAt: time,
          readAt: null,
        },
        {
          id: 2,
          title: '你的房源资料审核已通过',
          subjectType: 'PROPERTY',
          subjectId: 7,
          createdAt: time,
          readAt: time,
        },
      ])
    if (path === '/api/conversations' && req.method() === 'POST')
      return contactFailure ? send(null, 503) : send({ id: 2 })
    if (path === '/api/conversations')
      return list([{ id: 2, otherUserId: 42, contextType: 'PROPERTY', contextId: 7, createdAt: time }])
    if (path === '/api/conversations/2/messages')
      return list([
        { id: 2, senderUserId: 99, body: '可以，我们可以在预约中确认具体时间。', createdAt: time },
        { id: 1, senderUserId: 42, body: '你好，这周六下午方便看房吗？', createdAt: time },
      ])
    if (path === '/api/support-cases')
      return list([
        {
          id: 4,
          reporterUserId: 99,
          subjectType: 'BOOKING',
          subjectId: 8,
          reason: '希望核对预约时间与房东沟通记录。',
          evidenceFileIds: [],
          status: 'OPEN',
          version: 0,
          resolution: '',
          createdAt: time,
        },
      ])
    if (path === '/api/deposit-transactions')
      return list([
        { id: 1, bookingId: 8, kind: 'PAY', amountFen: 5000, reason: '预约款模拟付款', createdAt: time },
      ])
    if (path === '/api/profile') return send({ displayName: '城西租客', bio: '记录我的租房生活。' })
    if (path === '/api/admin/operation-events')
      return list([
        {
          id: 1,
          actorUserId: 99,
          actorKind: 'USER',
          subjectType: 'PROPERTY',
          subjectId: 7,
          action: 'REVIEW',
          detail: '房源材料审核通过',
          createdAt: time,
        },
      ])
    return req.method() === 'GET' ? list([]) : send(null)
  })
  return calls
}

async function screenshot(page: Page, name: string) {
  await page.evaluate(() => document.fonts.ready)
  await page.screenshot({ path: `../.local/desktop-${name}.png`, fullPage: true })
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
}

test.describe('批次一：详情与登录', () => {
  test('详情图片切换与已出租房间的预约状态', async ({ page }) => {
    await fixture(page, { login: false })
    await page.goto('/homes/7')
    await expect(page.getByRole('heading', { name: '房间与租金' })).toBeVisible()
    await page.getByRole('button', { name: '查看第 2 张房源照片' }).click()
    await expect(page.locator('.gallery-main img')).toHaveAttribute('src', '/api/files/21/content')
    await expect(page.getByRole('button', { name: '查看第 2 张房源照片' })).toHaveAttribute(
      'aria-pressed',
      'true',
    )
    await expect(page.getByRole('link', { name: '预约看房', exact: true })).toHaveCount(1)
    await expect(page.locator('.summary-rent')).toContainText('1,800')
    await expect(page.getByRole('row').filter({ hasText: '安静次卧' })).toContainText('已出租')
    await screenshot(page, 'detail')
    await page.getByRole('button', { name: '留言咨询房东' }).click()
    await expect(page).toHaveURL('/login?redirect=/homes/7')
  })
  test('出租状态读取失败时保留房源内容且不开放预约', async ({ page }) => {
    await fixture(page, { availabilityFailure: true })
    await page.goto('/homes/7')
    await expect(page.getByRole('button', { name: '重新读取出租状态' })).toBeVisible()
    await expect(page.getByRole('heading', { name: property.title })).toBeVisible()
    await expect(page.getByRole('link', { name: '预约看房', exact: true })).toHaveCount(0)
  })
  test('咨询失败保留详情与房源照片', async ({ page }) => {
    await fixture(page, { contactFailure: true })
    await page.goto('/homes/7')
    await page.getByRole('button', { name: '留言咨询房东' }).click()
    await expect(page.getByRole('alert')).toContainText('服务暂不可用')
    await expect(page.getByRole('heading', { name: property.title })).toBeVisible()
    await expect(page.locator('.gallery-main img')).toBeVisible()
  })
  test('登录注册入口与返回原房源', async ({ page }) => {
    await fixture(page, { login: false })
    await page.goto('/login?redirect=/homes/7')
    await expect(page.getByRole('heading', { name: '登录享租客' })).toBeVisible()
    await screenshot(page, 'login')
    await page.getByRole('button', { name: '注册账号', exact: true }).click()
    await expect(page.getByLabel('密码', { exact: true })).toHaveAttribute('autocomplete', 'new-password')
    await page.getByRole('button', { name: '账号登录', exact: true }).click()
    await page.getByLabel('用户名', { exact: true }).fill('design_user')
    await page.getByLabel('密码', { exact: true }).fill('TestRent123!')
    await page.getByRole('button', { name: '登录', exact: true }).click()
    await expect(page).toHaveURL('/homes/7')
  })
})

test.describe('批次二：房源管理与编辑', () => {
  test('房源列表集中展示状态和操作，历史版本按需展开', async ({ page }) => {
    await fixture(page)
    await page.goto('/my-properties')
    await expect(page.getByRole('heading', { name: '我的房源', exact: true })).toBeVisible()
    await expect(page.getByRole('table')).toBeVisible()
    await expect(page.getByRole('button', { name: '提交审核', exact: true })).toHaveCount(1)
    await screenshot(page, 'owner-properties')
    await page.getByRole('button', { name: '审核与版本记录', exact: true }).first().click()
    await page.getByRole('button', { name: '查看内容版本', exact: true }).click()
    await expect(page.getByText('内容版本 1 ·')).toBeVisible()
  })
  test('创建房源分区与材料完成状态', async ({ page }) => {
    await fixture(page)
    await page.goto('/my-properties/new')
    await expect(page.getByRole('heading', { name: '创建房源', exact: true })).toBeVisible()
    await expect(page.getByLabel('月租金（元）', { exact: true })).toHaveValue('3000')
    await expect(page.getByRole('navigation', { name: '房源资料分区' })).toBeVisible()
    await screenshot(page, 'property-create')
  })
  test('编辑房源以元输入，保存仍提交整数分及原版本', async ({ page }) => {
    const calls = await fixture(page)
    await page.goto('/my-properties/7/edit')
    await expect(page.getByRole('heading', { name: '编辑房源', exact: true })).toBeVisible()
    await expect(page.getByLabel('出租方式', { exact: true })).toBeDisabled()
    await screenshot(page, 'property-edit')
    await page.getByLabel('月租金（元）', { exact: true }).first().fill('1900.50')
    await page.getByRole('button', { name: '保存草稿', exact: true }).click()
    await expect(page).toHaveURL('/owner/properties')
    const saved = calls.find((call) => call.path === '/api/owner/properties/7' && call.method === 'PUT')!
    expect(saved.body).toMatchObject({
      version: 2,
      content: {
        units: [
          { code: 'ROOM_A', name: '朝南主卧', area: 22, monthlyRentFen: 190050 },
          { code: 'ROOM_B', name: '安静次卧', area: 14.5, monthlyRentFen: 150000 },
        ],
      },
    })
  })
})

test.describe('批次四：预约社区资金与服务', () => {
  test('预约进度与取消依据在同一工作区，保持原版本提交', async ({ page }) => {
    const calls = await fixture(page)
    await page.goto('/bookings?unitId=101')
    await expect(page.getByRole('heading', { name: property.title })).toBeVisible()
    await expect(page.getByLabel('出租对象编号', { exact: true })).toHaveValue('101')
    await screenshot(page, 'bookings')
    await page.getByLabel('操作 / 核查依据', { exact: true }).fill('因工作时间调整，希望重新安排看房。')
    await page.getByRole('button', { name: '取消预约', exact: true }).click()
    await expect.poll(() => calls.filter((call) => call.path === '/api/bookings/8/cancel').length).toBe(1)
    expect(calls.find((call) => call.path === '/api/bookings/8/cancel')!.body).toMatchObject({
      version: 1,
      reason: '因工作时间调整，希望重新安排看房。',
    })
  })
  test('社区分享与推广合作分区，接受报价保留原费率与版本', async ({ page }) => {
    const calls = await fixture(page)
    await page.goto('/')
    await expect(page.getByRole('heading', { name: post.title, exact: true })).toBeVisible()
    await screenshot(page, 'community')
    await page.goto('/owner/cooperations')
    await expect(page.getByRole('heading', { name: '我的合作', exact: true })).toBeVisible()
    await expect(page.getByText(/实得 19.88/)).toBeVisible()
    await screenshot(page, 'cooperations')
    await page.getByRole('button', { name: '接受报价', exact: true }).click()
    await expect
      .poll(() => calls.filter((call) => call.path === '/api/cooperations/3/decision').length)
      .toBe(1)
    expect(calls.find((call) => call.path === '/api/cooperations/3/decision')!.body).toMatchObject({
      version: 1,
      approve: true,
    })
  })
  test('资金余额与流水、业务预留分类均可读取', async ({ page }) => {
    await fixture(page)
    await page.goto('/wallet')
    await expect(page.getByText('可用余额', { exact: true })).toBeVisible()
    await expect(page.locator('.wallet-balances')).toContainText('8,000')
    await expect(page.locator('.wallet-balances')).toContainText('2,000')
    await screenshot(page, 'wallet')
    await page.getByRole('button', { name: '业务预留', exact: true }).click()
    await expect(page.getByText('业务 booking:8')).toBeVisible()
    await expect(page.getByText('预留中', { exact: true })).toBeVisible()
    await page.getByRole('button', { name: '资金流水', exact: true }).click()
    await expect(page.getByText('预约对应的推广奖励资金预留', { exact: true })).toBeVisible()
  })
  test('服务栏目、通知、咨询与个人资料保持可操作', async ({ page }) => {
    const calls = await fixture(page)
    await page.goto('/service')
    await expect(page.getByRole('heading', { name: '房东已接受你的看房预约', exact: true })).toBeVisible()
    await screenshot(page, 'service')
    await page.getByRole('button', { name: '文字咨询', exact: true }).click()
    await page.getByRole('button', { name: '查看留言', exact: true }).click()
    await expect(page.getByText('你好，这周六下午方便看房吗？', { exact: true })).toBeVisible()
    await screenshot(page, 'conversation')
    await page.getByLabel('文字留言', { exact: true }).fill('谢谢，我会通过预约确认具体时间。')
    await page.getByRole('button', { name: '发送', exact: true }).click()
    await expect
      .poll(() => calls.filter((call) => call.path === '/ws/conversations' && call.method === 'WS').length)
      .toBe(1)
    expect(
      calls.find((call) => call.path === '/ws/conversations' && call.method === 'WS')!.body,
    ).toMatchObject({
      body: '谢谢，我会通过预约确认具体时间。',
      type: 'SEND_MESSAGE',
      conversationId: 2,
      requestId: expect.stringMatching(/^[0-9a-f-]{36}$/),
    })
    await page.goto('/me/settings')
    await expect(page.getByLabel('展示名称', { exact: true })).toHaveValue('城西租客')
    await screenshot(page, 'profile')
  })
  test('WebSocket实时推送新留言，重复事件去重且保留正在编辑的草稿', async ({ page }) => {
    const calls = await fixture(page)
    const socket = await mockConversationSocket(page, user.id)
    await page.clock.install()
    await page.goto('/service?tab=conversations')
    await expect(page.getByText('已连接', { exact: true })).toBeVisible()
    await page.getByRole('button', { name: '查看留言', exact: true }).click()
    await expect(page.getByText('你好，这周六下午方便看房吗？', { exact: true })).toBeVisible()
    const draft = page.getByRole('textbox', { name: '文字留言', exact: true })
    await draft.fill('这是一份尚未发送的草稿')
    const event = {
      type: 'NEW_MESSAGE',
      conversationId: 2,
      requestId: '00000000-0000-4000-8000-000000000001',
      message: { id: 25, senderUserId: 42, body: '刚确认，明天下午可以看房。', createdAt: time },
    }
    socket.push(event)
    socket.push(event)
    await expect(page.getByRole('log').getByText(event.message.body, { exact: true })).toHaveCount(1)
    await expect(draft).toHaveValue('这是一份尚未发送的草稿')
    await expect(draft).toBeFocused()
    const reads = calls.filter((call) => call.path === '/api/conversations/2/messages').length
    await page.clock.fastForward(9000)
    expect(calls.filter((call) => call.path === '/api/conversations/2/messages')).toHaveLength(reads)
  })
  test('留言确认超时后使用同一个UUID重试，确认和推送不产生重复气泡', async ({ page }) => {
    const calls = await fixture(page)
    const socket = await mockConversationSocket(page, user.id)
    socket.reply(false)
    await page.clock.install()
    await page.goto('/service?tab=conversations')
    await expect(page.getByText('已连接', { exact: true })).toBeVisible()
    await page.getByRole('button', { name: '查看留言', exact: true }).click()
    await page.getByRole('textbox', { name: '文字留言', exact: true }).fill('请确认我刚发送的这条留言。')
    await page.getByRole('button', { name: '发送', exact: true }).click()
    await expect(page.getByText('发送中…', { exact: true })).toBeVisible()
    await page.clock.fastForward(15010)
    await expect(page.getByRole('button', { name: '重试发送', exact: true })).toBeVisible()
    socket.reply(true)
    await page.getByRole('button', { name: '重试发送', exact: true }).click()
    await expect.poll(() => socket.commands.length).toBe(2)
    expect(socket.commands[1]).toEqual(socket.commands[0])
    await expect(page.getByRole('log').getByText('请确认我刚发送的这条留言。', { exact: true })).toHaveCount(
      1,
    )
    await expect(page.getByRole('button', { name: '重试发送', exact: true })).toHaveCount(0)
    expect(
      calls.filter((call) => call.path === '/api/conversations/2/messages' && call.method === 'POST'),
    ).toHaveLength(0)
  })
  test('WebSocket重连后补查断线期间的留言并保留草稿', async ({ page }) => {
    await fixture(page)
    const socket = await mockConversationSocket(page, user.id)
    let recovered = false
    await page.route('**/api/conversations/2/messages?**', (route) =>
      route.fulfill({
        json: {
          code: 0,
          message: '成功',
          data: {
            items: [
              {
                id: recovered ? 31 : 1,
                senderUserId: 42,
                body: recovered ? '断线期间保存的留言' : '连接前的留言',
                createdAt: time,
              },
            ],
            page: 1,
            size: 20,
            total: 1,
          },
        },
      }),
    )
    await page.goto('/service?tab=conversations')
    await expect(page.getByText('已连接', { exact: true })).toBeVisible()
    await page.getByRole('button', { name: '查看留言', exact: true }).click()
    await expect(page.getByRole('log').getByText('连接前的留言', { exact: true })).toBeVisible()
    await page.getByRole('textbox', { name: '文字留言', exact: true }).fill('我的草稿仍在')
    recovered = true
    socket.disconnect()
    await expect.poll(() => socket.authentications).toBe(2)
    await expect(page.getByRole('log').getByText('断线期间保存的留言', { exact: true })).toBeVisible()
    await expect(page.getByRole('textbox', { name: '文字留言', exact: true })).toHaveValue('我的草稿仍在')
  })
  test('WebSocket新消息保留当前历史页，用户可选择进入最新留言', async ({ page }) => {
    await fixture(page)
    const socket = await mockConversationSocket(page, user.id)
    let updated = false
    await page.route('**/api/conversations/2/messages?**', (route) => {
      const pageNumber = Number(new URL(route.request().url()).searchParams.get('page'))
      const body = pageNumber === 2 ? '正在查看的历史留言' : updated ? '刚推送的最新留言' : '原来的最新留言'
      return route.fulfill({
        json: {
          code: 0,
          message: '成功',
          data: {
            items: [{ id: pageNumber === 2 ? 1 : updated ? 3 : 2, senderUserId: 42, body, createdAt: time }],
            page: pageNumber,
            size: 1,
            total: updated ? 3 : 2,
          },
        },
      })
    })
    await page.goto('/service?tab=conversations')
    await expect(page.getByText('已连接', { exact: true })).toBeVisible()
    await page.getByRole('button', { name: '查看留言', exact: true }).click()
    await expect(page.getByRole('log').getByText('原来的最新留言', { exact: true })).toBeVisible()
    await page.getByRole('button', { name: '下一页', exact: true }).click()
    await expect(page.getByRole('log').getByText('正在查看的历史留言', { exact: true })).toBeVisible()
    updated = true
    socket.push({
      type: 'NEW_MESSAGE',
      conversationId: 2,
      requestId: 'history-test',
      message: { id: 3, senderUserId: 42, body: '刚推送的最新留言', createdAt: time },
    })
    await expect(page.getByRole('log').getByText('正在查看的历史留言', { exact: true })).toBeVisible()
    await expect(page.getByRole('log').getByText('刚推送的最新留言', { exact: true })).toHaveCount(0)
    await page.getByRole('button', { name: '有新留言，查看最新', exact: true }).click()
    await expect(page.getByRole('log').getByText('刚推送的最新留言', { exact: true })).toBeVisible()
  })
  test('切换咨询会话时忽略上一会话迟到的响应', async ({ page }) => {
    await fixture(page)
    const send = (route: any, data: unknown) =>
      route.fulfill({
        contentType: 'application/json',
        body: JSON.stringify({ code: 0, message: '成功', data }),
      })
    await page.route('**/api/conversations?**', (route) =>
      send(route, {
        items: [
          { id: 2, otherUserId: 42, contextType: 'PROPERTY', contextId: 7 },
          { id: 3, otherUserId: 43, contextType: 'PROPERTY', contextId: 8 },
        ],
        page: 1,
        size: 10,
        total: 2,
      }),
    )
    let release!: () => void
    const pending = new Promise<void>((resolve) => {
      release = resolve
    })
    await page.route('**/api/conversations/2/messages?**', async (route) => {
      await pending
      return send(route, {
        items: [{ id: 1, senderUserId: 42, body: '第一个会话的旧留言', createdAt: time }],
        page: 1,
        size: 10,
        total: 1,
      })
    })
    await page.route('**/api/conversations/3/messages?**', (route) =>
      send(route, {
        items: [{ id: 2, senderUserId: 43, body: '第二个会话的留言', createdAt: time }],
        page: 1,
        size: 10,
        total: 1,
      }),
    )
    try {
      await page.goto('/service?tab=conversations')
      await page.getByRole('button', { name: '查看留言', exact: true }).first().click()
      await page.getByRole('button', { name: '查看留言', exact: true }).last().click()
      await expect(page.getByRole('log').getByText('第二个会话的留言', { exact: true })).toBeVisible()
      const finished = page.waitForResponse('**/api/conversations/2/messages?**')
      release()
      await finished
      await expect(page.getByRole('heading', { name: '用户 #43', exact: true })).toBeVisible()
      await expect(page.getByRole('log').getByText('第一个会话的旧留言', { exact: true })).toHaveCount(0)
    } finally {
      release()
    }
  })
})
