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
const housing = {
  id: 6,
  identityApplicationId: 3,
  legalName: '林女士（示例）',
  certificateFileIds: [92],
  propertyLocation: '示例街道3号2单元',
  certificateNumber: '虚构证号',
  status: 'PENDING',
  createdAt: time,
}
const application = {
  firstHousing: housing,
  id: 3,
  applicantUserId: 42,
  legalName: '林女士（示例）',
  identityFileIds: [91, 93],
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
          'enjoy-rent.admin.tokens',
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
  const creatorApplications = [
    {
      id: 14,
      sampleType: 'DRAFT',
      postId: null,
      displayName: '城西手记',
      sampleTitle: '雨天看房',
      sampleBody: '下雨时再走一次上班路。',
      photoFileIds: [],
    },
    {
      id: 15,
      sampleType: 'POST',
      postId: 65,
      displayName: '木木',
      sampleTitle: '窗边的采光',
      sampleBody: '下午三点，房间仍有自然光。',
      photoFileIds: [11],
    },
  ].map((item) => ({
    ...item,
    username: `writer_${item.id}`,
    applicantUserId: item.id + 30,
    bio: '租房生活记录',
    status: 'PENDING',
    agreeRules: true,
    rulesVersion: 'v1',
    createdAt: time,
    reviewedAt: null as string | null,
    reviewReason: null as string | null,
  }))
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
    if (path === '/api/admin/overview')
      return send({
        asOf: time,
        owners: 2,
        housing: 1,
        properties: 2,
        creators: 2,
        bookingReviews: 0,
        intentReviews: 0,
        rewardDisputes: 0,
        openCases: 1,
        accounts: 4,
        published: 1,
        publicPosts: 1,
        activeCooperations: 0,
        bookings: 1,
        contracts: 0,
        waitingRewards: 0,
      })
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
    if (path === '/api/admin/housing-applications') return list([housing])
    if (path === '/api/admin/creator-applications')
      return list(creatorApplications.filter((item) => item.status === url.searchParams.get('status')))
    if (path.startsWith('/api/admin/creator-applications/') && path.endsWith('/review')) {
      const item = creatorApplications.find((application) => application.id === Number(path.split('/')[4]))!
      const { approve, reason } = req.postDataJSON()
      item.status = approve ? 'APPROVED' : 'REJECTED'
      item.reviewReason = reason ?? null
      item.reviewedAt = time
      return send(item)
    }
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
  await page.screenshot({ path: test.info().outputPath(`desktop-${name}.png`), fullPage: true })
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
}

test.describe('批次三：审核工作台', () => {
  test('创作者审核区分手写样稿和已发帖，退回原因随记录保留', async ({ page }) => {
    const calls = await fixture(page)
    await page.goto('/admin')
    await page.getByRole('button', { name: '创作者申请', exact: true }).click()
    await expect(page.getByRole('heading', { name: '雨天看房' })).toBeVisible()
    await expect(page.getByText('下雨时再走一次上班路。')).toBeVisible()
    await page.getByRole('button', { name: '退回修改' }).click()
    await expect(page.getByRole('alert')).toHaveText('请填写退回原因')
    await page.getByLabel('审核说明').fill('请补充步行时间和观察到的实际路况。')
    page.on('dialog', (dialog) => dialog.accept())
    await page.getByRole('button', { name: '退回修改' }).click()
    await expect(page.getByRole('heading', { name: '窗边的采光' })).toBeVisible()
    await expect(page.getByText('帖子 #65')).toBeVisible()
    await expect(page.getByAltText('普通帖配图 1')).toBeVisible()
    await page.getByRole('button', { name: '通过创作者申请' }).click()
    await expect(page.getByText('当前状态下没有创作者申请')).toBeVisible()
    await page.getByLabel('审核状态').selectOption('REJECTED')
    await expect(page.getByText('退回原因：请补充步行时间和观察到的实际路况。')).toBeVisible()
    await expect(page.getByRole('button', { name: '退回修改' })).toHaveCount(0)
    await page.getByLabel('审核状态').selectOption('APPROVED')
    await expect(page.getByRole('heading', { name: '窗边的采光' })).toBeVisible()
    expect(calls.filter((call) => call.path.startsWith('/api/admin/creator-applications/'))).toEqual([
      {
        method: 'POST',
        path: '/api/admin/creator-applications/14/review',
        body: { approve: false, reason: '请补充步行时间和观察到的实际路况。' },
      },
      { method: 'POST', path: '/api/admin/creator-applications/15/review', body: { approve: true } },
    ])
  })
  test('身份申请队列选择、材料预览与必填校验', async ({ page }) => {
    const calls = await fixture(page)
    await page.goto('/admin')
    await expect(page.getByRole('heading', { name: '林女士（示例）', exact: true })).toBeVisible()
    await screenshot(page, 'admin-identities')
    await page.getByRole('button', { name: '查看材料 #91' }).click()
    await expect(page.getByRole('dialog')).toBeVisible()
    await page.getByRole('button', { name: '关闭预览' }).click()
    await page.getByRole('button', { name: '通过身份审核' }).click()
    await expect(page.getByRole('alert')).toHaveText('请填写审核说明')
    await page.getByLabel('审核说明', { exact: true }).fill('材料姓名与申请姓名一致')
    await page.getByRole('button', { name: '通过身份审核' }).click()
    await expect(page.getByRole('alert')).toContainText('18位身份证号码')
    await page.getByRole('button', { name: /周先生（示例）/ }).click()
    await expect(page.getByRole('heading', { name: '周先生（示例）', exact: true })).toBeVisible()
    await expect(page.getByLabel('审核说明', { exact: true })).toHaveValue('')
    await page.getByRole('button', { name: /林女士（示例）/ }).click()
    await expect(page.getByLabel('审核说明', { exact: true })).toHaveValue('材料姓名与申请姓名一致')
    expect(calls.filter((call) => call.path.endsWith('/review'))).toHaveLength(0)
  })
  test('产权审核核对证载信息并独立提交决定', async ({ page }) => {
    const calls = await fixture(page)
    await page.goto('/admin')
    await page.getByRole('button', { name: '住房产权', exact: true }).click()
    await expect(page.getByText('不动产权证号 · 虚构证号')).toBeVisible()
    await expect(page.getByText('房屋坐落 · 示例街道3号2单元')).toBeVisible()
    await expect(page.getByRole('button', { name: '查看材料 #92' })).toBeVisible()
    await expect(page.getByLabel('已核实的身份证号码')).toHaveCount(0)
    await page.getByLabel('审核说明').fill('已核对权利人、证号和坐落')
    page.on('dialog', (dialog) => dialog.accept())
    await page.getByRole('button', { name: '通过产权审核' }).click()
    await expect
      .poll(() => calls.filter((call) => call.path === '/api/admin/housing-applications/6/review').length)
      .toBe(1)
    expect(calls.find((call) => call.path === '/api/admin/housing-applications/6/review')!.body).toEqual({
      approve: true,
      reason: '已核对权利人、证号和坐落',
    })
  })
  test('房源审核展示私有地址且提交所见版本与结论', async ({ page }) => {
    const calls = await fixture(page)
    await page.goto('/admin')
    await page.getByRole('button', { name: '房源资料', exact: true }).click()
    await expect(page.getByRole('heading', { name: property.title, exact: true })).toBeVisible()
    await expect(page.getByText('杭州 西湖区 阳光花园 示例街道3号2单元（虚构）')).toBeVisible()
    await screenshot(page, 'admin-properties')
    await page.getByLabel('审核说明', { exact: true }).fill('产权材料仍需补充，请房东补齐后重新提交。')
    page.on('dialog', (dialog) => dialog.accept())
    await page.getByRole('button', { name: '拒绝此版本', exact: true }).click()
    await expect
      .poll(() => calls.filter((call) => call.path === '/api/admin/properties/7/review').length)
      .toBe(1)
    expect(calls.find((call) => call.path === '/api/admin/properties/7/review')!.body).toMatchObject({
      version: 2,
      approve: false,
      reason: '产权材料仍需补充，请房东补齐后重新提交。',
    })
  })
})

for (const width of [1440, 390]) {
  test(`管理端全部路由没有关键词搜索框 ${width}px`, async ({ page }) => {
    await fixture(page)
    await page.setViewportSize({ width, height: 900 })
    const requests: URL[] = []
    page.on('request', (request) => {
      const url = new URL(request.url())
      if (url.pathname.startsWith('/api/')) requests.push(url)
    })
    for (const path of [
      '/overview',
      '/admin',
      '/bookings',
      '/contracts',
      '/service',
      '/wallet',
      '/accounts',
      '/cooperations',
      '/posts',
      '/login',
    ]) {
      await page.goto(path + '?q=旧词&keyword=旧词')
      await expect(page.locator('main h1').first()).toBeVisible()
      expect(new URL(page.url()).pathname).toBe(path)
      await expect(
        page.locator(
          '[role="search"],input[type="search"],input[placeholder*="搜索"],input[aria-label*="查找"]',
        ),
      ).toHaveCount(0)
    }
    expect(requests.every((url) => !url.searchParams.has('q') && !url.searchParams.has('keyword'))).toBe(true)
  })
}

test('房源审核按出租单元显示声明，只展示已填写的内容', async ({page}) => {
  await fixture(page)
  const units = owned.units.map((u, index) => index ? u :
    { ...u, details: { attributes: { halls: 0, rooms: 1, quiet: false, balcony: true, petPolicy: 'NO_CATS' } } })
  const item = { ...owned, units, status: 'PENDING', published: false }
  await page.route('**/api/admin/properties?**', route => route.fulfill({
    json: { code: 0, data: { items: [item], page: 1, size: 10, total: 1 } },
  }))
  await page.goto('/admin')
  await page.getByRole('button', { name: '房源资料', exact: true }).click()
  await expect(page.locator('.review-attributes')).toHaveCount(1)
  await expect(page.locator('.review-attributes')).toHaveText('1室0厅 · 不允许养猫 · 有阳台 · 环境不安静')
})
