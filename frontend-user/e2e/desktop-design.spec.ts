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
    { id: 101, code: 'ROOM_A', name: '朝南主卧', area: 22, monthlyRentFen: 180000,
      details: { orientation: '朝南', photoFileIds: [11, 21], description: '卧室带独立阳台。', toilet: 'PRIVATE', wifi: true } },
    { id: 102, code: 'ROOM_B', name: '安静次卧', area: 14.5, monthlyRentFen: 150000,
      details: { orientation: '朝西', photoFileIds: [31], description: '窗边有一张书桌。', toilet: 'SHARED', wifi: false } },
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
    if (path === '/api/properties/7/coupons') return send([])
    if (path === '/api/properties/7') return send(property)
    if (path === '/api/properties/7/social') return send({
      owner: { userId: 42, displayName: '西湖小筑', username: 'xihu_owner', bio: '' },
      likeCount: 0, favoriteCount: 0, commentCount: 0, liked: false, favorited: false,
    })
    if (/^\/api\/properties\/7\/units\/\d+\/posts$/.test(path)) {
      const items = path.includes('/101/') ? [{
        id: post.id, title: post.title, excerpt: post.body, authorUsername: '阳光看房记',
        createdAt: time, coverFileId: post.photoFileIds[0],
      }] : []
      return send({ items, page: 1, size: 6, total: items.length })
    }
    if (path.startsWith('/api/properties/7/units/')) {
      const unit = property.units.find(u => u.id === Number(path.split('/').at(-1)))
      if (!unit) return send(null, 404)
      return send({ ...property, propertyId: 7, unit, otherRooms: property.units.filter(u => u !== unit)
        .map(u => ({ ...u, coverFileId: u.details.photoFileIds[0] })) })
    }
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
    if (path === '/api/owner/housing-applications') return list([{id:9,certificateFileIds:[91],certificateNumber:'虚构证号',propertyLocation:owned.address}])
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
    if (path === '/api/posts/5') return send(post)
    if (path === '/api/posts/5/touch') return send({ recorded: true })
    if (path === '/api/cooperations') return list([coop])
    if (path === '/api/owner/workspace/offers' || path === '/api/owner/workspace/offers/3') {
      const row = {quote:{...coop, feePerMille:6, expiresAt:new Date(Date.now()+86400000).toISOString()},createdAt:time,creator:'阳光看房记',
        home:{propertyId:property.id,unitId:101,title:property.title,unit:'朝南主卧',district:property.district,mode:'ROOM',area:22,photoId:11}}
      return path.endsWith('/3') ? send(row) : list([row])
    }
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
    if (path === '/api/me/business-notices')
      return send({ items: [
        { id: 1, title: '看房预约已确认', intro: '您有来自【阳光花园】的预约成功提示', kind: 'BOOKING', workspace: null, createdAt: time, readAt: null },
        { id: 2, title: '来自【房东工作台】的业务消息提示', intro: '请前往【房东工作台】进行查看', kind: 'WORKSPACE', workspace: '房东工作台', createdAt: time, readAt: time },
      ], page: 1, size: 10, total: 2, unreadTotal: 1 })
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
    if (path === '/api/me/deposit-transactions')
      return list([
        { id: 1, bookingId: 8, kind: 'PAY', amountFen: 5000, reason: '预约款模拟付款', createdAt: time },
      ])
    if (path === '/api/profile')
      return send({
        userId: user.id,
        username: user.username,
        displayName: '城西租客',
        bio: '记录我的租房生活。',
        email: null,
        contact: null,
        avatarFileId: null,
        joinedOn: '2026-01-10',
        membershipYears: 0,
      })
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

test.describe('批次一：详情与登录', () => {
  test('关联帖子随房间切换，访客在原位置打开和关闭帖子浮窗', async ({ page }) => {
    const calls = await fixture(page, { login: false })
    await page.goto('/homes/7?unitId=101')
    const related = page.getByRole('region', { name: '关联帖子' })
    const trigger = related.getByRole('button', { name: `阅读帖子：${post.title}` })
    await expect(trigger).toContainText('阳光看房记')
    await expect(trigger).toHaveAttribute('aria-haspopup', 'dialog')
    await page.getByRole('link', { name: '查看详情：安静次卧' }).click()
    await expect(related).toContainText('这个出租单元暂时没有公开的关联帖子')
    await expect(trigger).toHaveCount(0)
    await page.getByRole('link', { name: '查看详情：朝南主卧' }).click()
    await trigger.scrollIntoViewIfNeeded()
    const scroll = await page.evaluate(() => window.scrollY)
    const dialog = page.getByRole('dialog', { name: '帖子详情' })
    await trigger.click()
    await expect(dialog.getByRole('heading', { level: 1, name: post.title })).toBeVisible()
    await expect(page).toHaveURL('/homes/7?unitId=101')
    await page.keyboard.press('Escape')
    await expect(dialog).toHaveCount(0)
    await expect(trigger).toBeFocused()
    expect(await page.evaluate(() => window.scrollY)).toBe(scroll)
    await trigger.press('Enter')
    await dialog.getByRole('button', { name: '关闭帖子详情' }).click()
    await expect(trigger).toBeFocused()
    await expect(page).toHaveURL('/homes/7?unitId=101')
    expect(calls.some(call => call.path.endsWith('/touch'))).toBe(false)
  })

  test('在帖子浮窗主动查看当前房间后收起浮窗', async ({ page }) => {
    const calls = await fixture(page)
    await page.goto('/homes/7?unitId=101')
    await page.getByRole('button', { name: `阅读帖子：${post.title}` }).click()
    const dialog = page.getByRole('dialog', { name: '帖子详情' })
    const viewUnit = dialog.getByRole('button', { name: '查看关联好房' })
    await expect(viewUnit).toBeVisible()
    expect(calls.filter(call => call.path.endsWith('/touch'))).toHaveLength(0)
    await viewUnit.click()
    await expect(dialog).toHaveCount(0)
    await expect(page).toHaveURL('/homes/7?unitId=101')
    expect(calls.filter(call => call.path === '/api/posts/5/touch')).toHaveLength(1)
  })

  test('关联帖子翻页出错时可在原页重试，手机上仍可预约房间', async ({ page }) => {
    await fixture(page, { login: false })
    await page.setViewportSize({ width: 390, height: 844 })
    let failed = false
    await page.route('**/api/posts/7', route => route.fulfill({
      json: { code: 0, data: { ...post, id: 7, title: '看房笔记 7', photoFileIds: [] } },
    }))
    await page.route('**/api/properties/7/units/101/posts?**', async route => {
      const n = Number(new URL(route.request().url()).searchParams.get('page'))
      if (n === 2 && !failed) {
        failed = true
        return route.fulfill({ status: 503, json: { code: 50301, message: '服务暂不可用' } })
      }
      const items = Array.from({ length: n === 1 ? 6 : 1 }, (_, i) => ({
        id: 6 * (n - 1) + i + 1, title: `看房笔记 ${6 * (n - 1) + i + 1}`, excerpt: '窗边的采光记录。',
        authorUsername: '阳光看房记', createdAt: time, coverFileId: null,
      }))
      return route.fulfill({ json: { code: 0, data: { items, total: 7, page: n, size: 6 } } })
    })
    await page.goto('/homes/7?unitId=101')
    const related = page.getByRole('region', { name: '关联帖子' })
    const readers = related.getByRole('button', { name: /^阅读帖子：/ })
    await expect(readers).toHaveCount(6)
    await related.getByRole('button', { name: '下一页' }).click()
    await expect(related.getByRole('alert')).toContainText('关联帖子加载失败')
    await expect(page.getByRole('link', { name: '预约这间房' })).toHaveAttribute('href', /unitId=101/)
    await related.getByRole('button', { name: '重新加载帖子' }).click()
    await expect(readers).toHaveCount(1)
    await readers.click()
    const dialog = page.getByRole('dialog', { name: '帖子详情' })
    await expect(dialog.getByRole('heading', { level: 1, name: '看房笔记 7' })).toBeVisible()
    await expect(dialog.getByRole('button', { name: '关闭帖子详情' })).toBeInViewport()
    await dialog.getByRole('button', { name: '关闭帖子详情' }).click()
    await expect(related).toContainText('第 2 页')
    await expect(readers).toBeFocused()
    await expect(page).toHaveURL('/homes/7?unitId=101')
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
  })

  test('详情图片切换与已出租房间的预约状态', async ({ page }) => {
    await fixture(page, { login: false })
    await page.goto('/homes/7')
    await expect(page).toHaveURL('/homes/7?unitId=101')
    await expect(page.getByRole('heading', { name: '朝南主卧' })).toBeVisible()
    const landlord = page.getByRole('group', { name: '房东名片' })
    await expect(landlord.getByText('西湖小筑', { exact: true })).toBeVisible()
    await expect(landlord.getByRole('link')).toHaveAttribute('href', '/users/42')
    await expect(landlord.getByRole('button', { name: '咨询房东' })).toBeVisible()
    const bounds = await page.locator('.unit-mast, .unit-hero, .unit-spec, .unit-siblings').evaluateAll(els =>
      els.map(el => {
        const { left, right } = el.getBoundingClientRect()
        return { left, right, centerOffset: Math.abs(left - (document.documentElement.clientWidth - right)) }
      }),
    )
    expect(bounds).toHaveLength(4)
    for (const box of bounds) {
      expect(box.centerOffset).toBeLessThanOrEqual(2)
      expect(Math.abs(box.left - bounds[0]!.left)).toBeLessThanOrEqual(1)
      expect(Math.abs(box.right - bounds[0]!.right)).toBeLessThanOrEqual(1)
    }
    const gallery = await page.locator('.unit-gallery').boundingBox()
    const ownerRow = await landlord.boundingBox()
    const book = await page.getByRole('link', { name: '预约这间房' }).boundingBox()
    expect(gallery!.x + gallery!.width).toBeLessThanOrEqual(ownerRow!.x)
    expect(book!.y).toBeGreaterThanOrEqual(ownerRow!.y + ownerRow!.height)
    expect(Math.abs(book!.width - ownerRow!.width)).toBeLessThanOrEqual(2)
    await page.getByRole('button', { name: '查看大图' }).click()
    await page.keyboard.press('ArrowRight')
    await expect(page.getByRole('dialog').locator('img')).toHaveAttribute('src', '/api/files/21/content')
    await page.keyboard.press('Escape')
    await expect(page.getByRole('link', { name: '预约这间房' })).toHaveAttribute('href', '/orders?kind=bookings&new=1&propertyId=7&unitId=101')
    await expect(page.locator('.unit-price')).toContainText('1,800')
    const sibling = page.getByRole('link', { name: '查看详情：安静次卧' })
    await expect(sibling).toContainText('已出租')
    await sibling.click()
    await page.reload()
    await expect(page).toHaveURL('/homes/7?unitId=102')
    await expect(page.getByRole('heading', { name: '安静次卧' })).toBeVisible()
    await expect(page.locator('.unit-price')).toContainText('1,500')
    await expect(page.locator('.unit-photo-open img')).toHaveAttribute('src', '/api/files/31/content')
    await expect(page.locator('.unit-facilities')).toContainText('未接入')
    await expect(page.getByRole('button', { name: '已出租，暂不可预约' })).toBeDisabled()
    await expect(page.getByRole('link', { name: '查看详情：安静次卧' })).toHaveCount(0)
    await page.goBack()
    await expect(page.getByRole('heading', { name: '朝南主卧' })).toBeVisible()
    await screenshot(page, 'detail')
    await page.getByRole('button', { name: '咨询房东' }).click()
    await expect(page.getByRole('heading', { name: '登录享租客', exact: true })).toBeVisible()
    expect(new URL(page.url()).pathname).toBe('/login')
    expect(new URL(page.url()).searchParams.get('redirect')).toBe('/homes/7?unitId=101')
  })
  test('出租状态读取失败时保留房源内容且不开放预约', async ({ page }) => {
    await fixture(page, { availabilityFailure: true })
    await page.goto('/homes/7')
    await expect(page.getByRole('button', { name: '重新读取出租状态' })).toBeVisible()
    await expect(page.getByRole('heading', { name: '朝南主卧' })).toBeVisible()
    await expect(page.getByRole('button', { name: '暂不可预约' })).toBeDisabled()
  })
  test('手机详情缺图和缺少房东资料时仍可咨询和预约', async ({ page }) => {
    const calls = await fixture(page)
    await page.setViewportSize({ width: 390, height: 844 })
    await page.route('**/api/properties/7/units/101', route => route.fulfill({ json: {
      code: 0, data: { ...property, propertyId: 7, unit: { ...property.units[0], details: { photoFileIds: [] } },
        otherRooms: [{ ...property.units[1], coverFileId: null }] },
    } }))
    await page.route('**/api/properties/7/social', route => route.fulfill({ status: 503, json: { code: 50301 } }))
    await page.goto('/homes/7?unitId=101')
    await expect(page.getByText('房间照片待补充', { exact: true })).toBeVisible()
    await expect(page.locator('.unit-photo-empty')).toHaveCSS('background-image', /url\(/)
    await expect(page.getByRole('button', { name: '查看大图' })).toHaveCount(0)
    const owner = page.getByRole('group', { name: '房东名片' })
    await expect(owner.getByText('该房源房东', { exact: true })).toBeVisible()
    await expect(owner.getByRole('link')).toHaveCount(0)
    const gallery = await page.locator('.unit-gallery').boundingBox()
    const title = await page.getByRole('heading', { name: '朝南主卧' }).boundingBox()
    expect(gallery!.height).toBeGreaterThan(100)
    expect(gallery!.y + gallery!.height).toBeLessThanOrEqual(title!.y)
    const ask = owner.getByRole('button', { name: '咨询房东' })
    const avatar = await owner.locator('.unit-landlord-avatar').boundingBox()
    const contact = await ask.boundingBox()
    expect(avatar!.x + avatar!.width).toBeLessThan(contact!.x)
    expect(Math.abs(avatar!.y + avatar!.height / 2 - (contact!.y + contact!.height / 2))).toBeLessThan(2)
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
    await expect(page.getByRole('link', { name: '预约这间房' })).toHaveAttribute('href', '/orders?kind=bookings&new=1&propertyId=7&unitId=101')
    await ask.click()
    await expect(page).toHaveURL('/messages?conversation=2')
    expect(calls).toContainEqual({ path: '/api/conversations', method: 'POST', body: { contextType: 'PROPERTY', contextId: 7 } })
  })
  test('房源券接口返回异常结构时保留房源，刷新可恢复', async ({ page }) => {
    await fixture(page)
    await page.route('**/api/properties/7/coupons', r => r.fulfill({ json: { code: 0, data: {} }}), { times: 1 })
    await page.goto('/homes/7')
    const area = page.getByRole('region', {name:'房东优惠券'})
    await expect(area.getByRole('alert')).toContainText('暂时无法读取房东优惠券')
    await expect(page.locator('.unit-photo-open img')).toBeVisible()
    await area.getByRole('button', { name:'刷新状态' }).click()
    await expect(area).toHaveCount(0)
    await expect(page.getByRole('heading', {name:'朝南主卧'})).toBeVisible()
  })
  test('咨询失败保留详情与房源照片', async ({ page }) => {
    await fixture(page, { contactFailure: true })
    await page.goto('/homes/7')
    await page.getByRole('button', { name: '咨询房东' }).click()
    await expect(page.getByRole('alert')).toContainText('服务暂不可用')
    await expect(page.getByRole('heading', { name: '朝南主卧' })).toBeVisible()
    await expect(page.locator('.unit-photo-open img')).toBeVisible()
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
    await expect(page).toHaveURL('/homes/7?unitId=101')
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
    await expect(page.getByText('原地区：浙江省 / 杭州 / 西湖区')).toBeVisible()
    await page.getByRole('button', { name: '保存草稿', exact: true }).click()
    await expect(page.getByRole('alert')).toHaveText('请选择完整的省、市和区县')
    expect(calls.some((call) => call.method === 'PUT')).toBe(false)
    await page.getByRole('checkbox', { name: '确认沿用原地区' }).check()
    await page.getByLabel('月租金（元）', { exact: true }).first().fill('1900.50')
    await page.getByRole('combobox', { name: '洗衣机', exact: true }).first().selectOption('PRIVATE')
    await page.getByRole('button', { name: '保存草稿', exact: true }).click()
    await expect(page).toHaveURL('/owner/properties')
    const saved = calls.find((call) => call.path === '/api/owner/properties/7' && call.method === 'PUT')!
    expect(saved.body).toMatchObject({
      version: 2,
      content: {
        province: '浙江省',
        city: '杭州',
        district: '西湖区',
        units: [
          { code: 'ROOM_A', name: '朝南主卧', area: 22, monthlyRentFen: 190050, details: { wifi: true, washer: 'PRIVATE', photoFileIds: [11, 21] } },
          { code: 'ROOM_B', name: '安静次卧', area: 14.5, monthlyRentFen: 150000, details: { wifi: false, washer: null, photoFileIds: [31] } },
        ],
      },
    })
  })
  test('房东可补全缺省份的旧地区，再次编辑时回显三级和证载地址', async ({ page }) => {
    const calls = await fixture(page)
    let savedRegion = { province: '', city: '杭州市', district: '西湖区' }
    await page.route('**/api/owner/properties/7', async (route) => {
      if (route.request().method() === 'PUT') {
        const { province, city, district } = route.request().postDataJSON().content
        savedRegion = { province, city, district }
        return route.fallback()
      }
      return route.fulfill({ json: { code: 0, data: { ...owned, ...savedRegion, housingApplicationId: 9 } } })
    })
    await page.goto('/owner/properties/7/edit')
    await expect(page.getByText('原地区：未填写省份 / 杭州市 / 西湖区')).toBeVisible()
    await expect(page.getByLabel('城市', { exact: true })).toBeDisabled()
    await expect(page.getByLabel('详细地址')).toHaveAttribute('readonly', '')
    await page.getByLabel('省份', { exact: true }).selectOption({ label: '浙江省' })
    await page.getByLabel('城市', { exact: true }).selectOption({ label: '杭州市' })
    await page.getByLabel('区县', { exact: true }).selectOption({ label: '上城区' })
    await page.getByRole('button', { name: '保存草稿', exact: true }).click()
    await expect(page).toHaveURL('/owner/properties')
    expect(calls.find((call) => call.method === 'PUT')?.body).toMatchObject({
      content: { province: '浙江省', city: '杭州市', district: '上城区', address: owned.address },
    })
    await page.goto('/owner/properties/7/edit')
    await expect(page.getByLabel('省份', { exact: true })).toHaveValue('330000')
    await expect(page.getByLabel('城市', { exact: true })).toHaveValue('330100')
    await expect(page.getByLabel('区县', { exact: true })).toHaveValue('330102')
    await expect(page.getByLabel('详细地址')).toHaveValue(owned.address)
    await expect(page.getByRole('checkbox', { name: '确认沿用原地区' })).toHaveCount(0)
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
    await expect(page.getByRole('heading', { name: '合作申请', exact: true })).toBeVisible()
    await page.getByRole('button', { name: /阳光看房记/ }).click()
    await expect(page.getByRole('row', {name:/有效到场/})).toContainText('¥19.88')
    await screenshot(page, 'cooperations')
    await page.getByRole('button', { name: '接受报价', exact: true }).click()
    await page.getByRole('button', { name: '确认授权', exact: true }).click()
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
    await expect(page.getByRole('button', { name: /看房预约已确认/ })).toBeVisible()
    await screenshot(page, 'service')
    await page.getByRole('link', { name: '消息', exact: true }).click()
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
    await expect(page).toHaveURL('/me/profile')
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

test('房源详情优先读取出租状态和房东名片，状态返回后查券不等待历史写入', async ({ page }) => {
  await fixture(page)
  function gate() {
    let release!: () => void
    const waiting = new Promise<void>(resolve => { release = resolve })
    return { release, waiting }
  }
  const owner = gate(), availability = gate(), history = gate()
  const calls: string[] = []
  page.on('request', request => {
    const path = new URL(request.url()).pathname
    if (path.startsWith('/api/properties/7/')) calls.push(path.slice('/api/properties/7/'.length))
  })
  await page.route('**/api/properties/7/social', async route => {
    await owner.waiting
    await route.fallback()
  })
  await page.route('**/api/properties/7/availability', async route => {
    await availability.waiting
    await route.fallback()
  })
  await page.route('**/api/properties/7/view', async route => {
    await history.waiting
    await route.fulfill({ json: { code: 0, data: null } })
  })
  await page.route('**/api/properties/7/coupons', route => route.fulfill({ json: { code: 0, data: [] } }))
  try {
    await page.goto('/homes/7?unitId=101')
    await expect(page.getByRole('heading', { name: '朝南主卧' })).toBeVisible()
    await expect.poll(() => calls).toEqual(expect.arrayContaining(['availability', 'social']))
    expect(calls).not.toContain('view')
    expect(calls).not.toContain('coupons')
    expect(calls).not.toContain('units/101/posts')
    availability.release()
    await expect(page.getByRole('link', { name: '预约这间房' })).toBeVisible()
    // 状态读完后仍只有名片和查券两条读取，写入历史不占用读取的名额。
    await expect.poll(() => calls).toEqual(expect.arrayContaining(['view', 'coupons']))
    expect(calls).not.toContain('units/101/posts')
    owner.release()
    await expect.poll(() => calls).toContain('units/101/posts')
    history.release()
    for (const request of ['view', 'availability', 'social', 'units/101/posts', 'coupons'])
      expect(calls.filter(path => path === request)).toHaveLength(1)
  } finally {
    availability.release()
    owner.release()
    history.release()
  }
})

for (const width of [1440, 390, 320]) {
  test(`出租单元补充资料按房间保存，保留未知、否和零值 ${width}`, async ({ page }, testInfo) => {
    const calls = await fixture(page)
    await page.setViewportSize({ width, height: width < 400 ? 844 : 1040 })
    await page.goto('/owner/properties/7/edit')
    expect(await page.evaluate(() => window.innerWidth)).toBe(width)
    const section = page.locator('.unit-attributes').first()
    await expect.poll(() => section.evaluate(el => el.getBoundingClientRect().width)).toBeLessThan(width)
    const summary = section.locator('summary')
    await summary.focus()
    await page.keyboard.press('Enter')
    await expect(section.getByLabel('卧室数')).toBeVisible()
    await page.keyboard.press('Tab')
    await expect(section.getByLabel('卧室数')).toBeFocused()
    await section.getByLabel('卧室数').selectOption({ label: '2 室' })
    await section.getByLabel('客厅数').selectOption({ label: '0 厅' })
    await section.getByLabel('养宠政策').selectOption('NO_CATS')
    await section.getByLabel('书桌').selectOption({ label: '无书桌' })
    await section.getByLabel('阳台').selectOption({ label: '有阳台' })
    await expect(section.getByLabel('电梯').locator('option:checked')).toHaveText('待补充')
    await expect(page.locator('.unit-attributes').last().getByLabel('阳台')).not.toBeVisible()
    await expect.poll(() => section.evaluate(el => el.scrollWidth - el.clientWidth)).toBeLessThanOrEqual(1)
    await expect.poll(() => page.evaluate(() => document.documentElement.scrollWidth - innerWidth)).toBeLessThanOrEqual(1)
    await summary.focus()
    await summary.evaluate(el => el.scrollIntoView({ block: 'start', behavior: 'instant' }))
    const all = section.getByRole('combobox')
    await expect(all).toHaveCount(10)
    for (let i = 0; i < 10; i++) {
      await page.keyboard.press('Tab')
      const field = all.nth(i)
      await expect(field).toBeFocused()
      await expect.poll(() => field.evaluate(el => {
        const box = el.getBoundingClientRect()
        return document.elementFromPoint(box.x + box.width / 2, box.y + box.height / 2) === el
      })).toBe(true)
    }
    await summary.focus()
    await summary.evaluate(el => el.scrollIntoView({ block: 'start', behavior: 'instant' }))
    await page.screenshot({ path: testInfo.outputPath('declarations-' + width + '.png') })
    await page.getByRole('checkbox', { name: '确认沿用原地区' }).check()
    await page.getByRole('button', { name: '保存草稿', exact: true }).click()
    await expect(page).toHaveURL('/owner/properties')
    const saved = calls.find(call => call.method === 'PUT' && call.path === '/api/owner/properties/7')!
    const units = (saved.body as { content: { units: { details: Record<string, unknown> }[] } }).content.units
    expect(units[0]!.details.attributes).toEqual({ rooms: 2, halls: 0, petPolicy: 'NO_CATS', desk: false, balcony: true })
    expect(units[1]!.details).not.toHaveProperty('attributes')
  })
}

test('已审核资料只属于选中的房间，未填资料的旧房间不显示声明', async ({ page }) => {
  await fixture(page)
  const a = property.units[0]!
  const unit = { ...a, details: { ...a.details, attributes: { rooms: 1, halls: 0, desk: false, petPolicy: 'NO_CATS' } } }
  await page.route('**/api/properties/7/units/101', route => route.fulfill({
    json: { code: 0, data: { ...property, propertyId: 7, unit, otherRooms: [] } },
  }))
  await page.goto('/homes/7?unitId=101')
  await expect(page.locator('.unit-declarations p')).toHaveText('1室0厅 · 不允许养猫 · 无书桌')
  await page.goto('/homes/7?unitId=102')
  await expect(page.locator('.unit-facilities')).toBeVisible()
  await expect(page.locator('.unit-declarations')).toHaveCount(0)
})

test('再次编辑保留所见资料，清除最后一项时省略空字段', async ({page}) => {
  const calls = await fixture(page)
  const units = owned.units.map((u, i) => ({ ...u, details: { ...u.details, attributes: i ? { quiet: false } : { halls: 0 } } }))
  await page.route('**/api/owner/properties/7', route => route.request().method() === 'PUT' ? route.fallback()
    : route.fulfill({ json: { code: 0, data: { ...owned, units } } }))
  await page.goto('/owner/properties/7/edit')
  const section = page.locator('.unit-attributes').first()
  await section.locator('summary').click()
  await expect(section.getByLabel('客厅数').locator('option:checked')).toHaveText('0 厅')
  await section.getByLabel('客厅数').selectOption({label: '待补充'})
  await page.getByRole('checkbox', { name: '确认沿用原地区' }).check()
  await page.getByRole('button', { name: '保存草稿', exact: true }).click()
  await expect(page).toHaveURL('/owner/properties')
  const saved = calls.find(call => call.method === 'PUT' && call.path === '/api/owner/properties/7')!
  const sent = (saved.body as { content: { units: { details: Record<string, unknown> }[] } }).content.units
  expect(sent[0]!.details).not.toHaveProperty('attributes')
  expect(sent[1]!.details.attributes).toEqual({quiet: false})
})
