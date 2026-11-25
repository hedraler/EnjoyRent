import { test, expect, type Page } from '@playwright/test'
import { mockConversationSocket } from './conversation-fixture'
const time = '2026-11-15T04:00:00Z'
const tenant = { id: 42, username: 'journey_fixture', roles: ['TENANT', 'CREATOR'] }
const owner = { id: 77, username: 'owner_fixture', roles: ['TENANT', 'OWNER'] }
const cooperation = {
  id: 3,
  unitId: 11,
  ownerUserId: 77,
  creatorUserId: 42,
  arrivalFen: 2000,
  arrivalFeeFen: 12,
  arrivalNetFen: 1988,
  dealFen: 100000,
  dealFeeFen: 600,
  dealNetFen: 99400,
  expiresAt: time,
  status: 'ACTIVE',
  version: 1,
  reason: '测试合作',
}
const postItem = {
  id: 5,
  authorUserId: 42,
  title: '虚构社区好房分享',
  body: '这是一段用于浏览器测试的租房分享。',
  photoFileIds: [],
  cooperationId: 3,
  unitId: 11,
  propertyId: 1,
  cardActive: true,
  status: 'PUBLIC',
  version: 0,
  createdAt: time,
}
const bookingItem = {
  id: 8,
  unitId: 11,
  propertyId: 1,
  tenantUserId: 42,
  ownerUserId: 77,
  title: '虚构房源预约',
  address: null,
  startsAt: time,
  status: 'ACCEPTED',
  version: 1,
  source: {
    touchId: 1,
    postId: 5,
    cooperationId: 3,
    creatorUserId: 99,
    arrivalFen: 2000,
    dealFen: 100000,
    feePerMille: 6,
    rulesVersion: 'test',
  },
  arrivalReservationId: 1,
  paymentDeadline: time,
  paymentStatus: 'NONE',
  arrivedAt: null,
  reviewReason: '',
  createdAt: time,
}
const intentItem = {
  id: 9,
  bookingId: 8,
  unitId: 11,
  tenantUserId: 42,
  ownerUserId: 77,
  status: 'DRAFT',
  version: 0,
  deadline: time,
  ownerConfirmed: true,
  tenantConfirmed: false,
  ownerEvidence: [],
  tenantEvidence: [],
  source: bookingItem.source,
  reviewReason: '',
}
/** 新页面浏览器测试完全模拟API，验证交互契约与状态展示，不启动后端。 */
async function fixture(page: Page, person = tenant) {
  const calls: { path: string; body: any }[] = []
  await mockConversationSocket(page, person.id, (body) => calls.push({ path: '/ws/conversations', body }))
  let booking = { ...bookingItem },
    intent = { ...intentItem },
    coop = { ...cooperation },
    noticeRead = false
  await page.addInitScript(
    (person) =>
      localStorage.setItem(
        'enjoy-rent.tokens',
        JSON.stringify({
          accessToken: 'fixture-access',
          refreshToken: 'fixture-refresh',
          tokenType: 'Bearer',
          expiresIn: 900,
          user: person,
        }),
      ),
    person,
  )
  await page.route('**/api/**', async (route) => {
    const req = route.request(),
      path = new URL(req.url()).pathname,
      method = req.method()
    let body: any = null
    if (method === 'POST' && !path.startsWith('/api/files')) {
      body = req.postDataJSON()
      calls.push({ path, body })
    }
    const send = (data: unknown, status = 200) =>
      route.fulfill({
        status,
        contentType: 'application/json',
        body: JSON.stringify({
          code: status === 200 ? 0 : 40401,
          message: status === 200 ? '成功' : '不可访问',
          data,
        }),
      })
    const list = (items: unknown[]) => send({ items, page: 1, size: 10, total: items.length })
    if (path === '/api/me') return send(person)
    if (path === '/api/posts') return list([postItem])
    if (path === '/api/posts/5') return send(postItem)
    if (path === '/api/posts/5/touch') return send({ recorded: true })
    if (path === '/api/cooperations') return list([coop])
    if (path === '/api/cooperations/3/decision') {
      coop = { ...coop, status: 'ACTIVE', version: 2 }
      return send(coop)
    }
    if (path === '/api/properties/1')
      return send({
        id: 1,
        title: '虚构测试好房',
        rentalMode: 'ROOM',
        city: '测试市',
        district: '测试区',
        community: '测试社区',
        description: '虚构资料',
        photoFileIds: [],
        units: [{ id: 11, name: '测试卧室', area: 20, monthlyRentFen: 100000 }],
      })
    if (path === '/api/properties/1/availability') return send([{ unitId: 11, status: 'AVAILABLE' }])
    if (path === '/api/wallet/top-up-options') return send({ enabled: true, packages: [] })
    if (path === '/api/bookings') return list([booking])
    if (path === '/api/demo/bookings/8/pay') {
      booking = { ...booking, status: 'PAID', version: 2, paymentStatus: 'PAID' }
      return send(booking)
    }
    if (path === '/api/bookings/8/arrival-code') return send({ code: 'a'.repeat(32), expiresAt: time })
    if (path === '/api/bookings/8/verify') {
      booking = { ...booking, status: 'ARRIVED', version: 3 }
      return send(booking)
    }
    if (path === '/api/intents') return list([intent])
    if (path === '/api/intents/9/confirm') {
      intent = { ...intent, status: 'REVIEW', version: 1, tenantConfirmed: true, tenantEvidence: [91] }
      return send(intent)
    }
    if (path === '/api/files' && method === 'POST')
      return send({
        id: 91,
        contentUrl: '/api/files/91/content',
        originalFilename: 'fixture.png',
        purpose: 'LEASE_EVIDENCE',
        visibility: 'PRIVATE',
        status: 'READY',
      })
    if (path === '/api/rewards')
      return list([
        {
          id: 10,
          bookingId: 8,
          intentId: null,
          kind: 'ARRIVAL_REWARD',
          ownerUserId: 77,
          creatorUserId: 42,
          grossFen: 2000,
          feeFen: 12,
          netFen: 1988,
          status: 'WAITING',
          eligibleAt: time,
          reason: '',
          reversed: false,
        },
      ])
    if (path === '/api/notifications')
      return list([
        {
          id: 1,
          title: '看房预约有新进度',
          subjectType: 'BOOKING',
          subjectId: 8,
          readAt: noticeRead ? time : null,
          createdAt: time,
        },
      ])
    if (path === '/api/notifications/1/read') {
      noticeRead = true
      return send(null)
    }
    if (path === '/api/conversations')
      return list([{ id: 2, otherUserId: 77, contextType: 'PROPERTY', contextId: 1 }])
    if (path === '/api/conversations/2/messages')
      return method === 'POST'
        ? send(null)
        : list([{ id: 1, senderUserId: 77, body: '周末可以看房。', createdAt: time }])
    if (path === '/api/support-cases') return method === 'POST' ? send({ id: 1 }) : list([])
    if (path === '/api/favorites') return list([postItem])
    if (path === '/api/deposit-transactions') return list([])
    return send(null, 404)
  })
  return {
    calls,
    setPaid: () => {
      booking = { ...booking, status: 'PAID', version: 2, paymentStatus: 'PAID' }
    },
    setPending: () => {
      coop = { ...coop, status: 'PENDING', version: 0 }
    },
  }
}
test('房源卡先记录登录来源再打开公开房源', async ({ page }) => {
  const state = await fixture(page)
  await page.goto('/community')
  await expect(page.getByRole('heading', { name: '虚构社区好房分享' })).toBeVisible()
  await page.getByRole('button', { name: '阅读帖子：虚构社区好房分享' }).click()
  await page.getByRole('button', { name: '查看关联好房' }).click()
  await expect(page).toHaveURL(/\/homes\/1/)
  expect(state.calls.some((c) => c.path === '/api/posts/5/touch')).toBeTruthy()
  await expect(page.getByRole('link', { name: '预约看房' })).toHaveAttribute('href', '/bookings?unitId=11')
})
test('房东能看清两种独立奖励后接受报价', async ({ page }) => {
  const state = await fixture(page, owner)
  state.setPending()
  await page.goto('/owner/cooperations')
  await expect(page.getByText(/实得 19.88/)).toBeVisible()
  await expect(page.getByText(/实得 994/)).toBeVisible()
  await page.getByRole('button', { name: '接受报价' }).click()
  expect(state.calls.find((c) => c.path === '/api/cooperations/3/decision')?.body).toMatchObject({
    version: 0,
    approve: true,
  })
  await expect(page.getByText('生效中')).toBeVisible()
})
test('租客按预约支付固定50元并生成到场码', async ({ page }) => {
  const state = await fixture(page)
  await page.goto('/bookings')
  await page.getByRole('button', { name: '模拟支付 ¥50' }).click()
  await expect(page.getByRole('button', { name: '出示到场码' })).toBeVisible()
  await page.getByRole('button', { name: '出示到场码' }).click()
  await expect(page.locator('.arrival-code')).toHaveText('a'.repeat(32))
  expect(state.calls.find((c) => c.path === '/api/demo/bookings/8/pay')?.body).toEqual({})
})
test('房东提交租客一次性码后展示有效到场', async ({ page }) => {
  const state = await fixture(page, owner)
  state.setPaid()
  await page.goto('/bookings')
  await page.getByLabel('租客到场码').fill('a'.repeat(32))
  await page.getByRole('button', { name: '核验到场', exact: true }).click()
  await expect(page.getByText('有效到场', { exact: true })).toBeVisible()
  expect(state.calls.find((c) => c.path === '/api/bookings/8/verify')?.body).toEqual({
    version: 2,
    code: 'a'.repeat(32),
  })
})
test('租客分别确认签约与首租并上传私有凭证', async ({ page }) => {
  const state = await fixture(page)
  await page.goto('/bookings')
  await page.getByRole('button', { name: '成交意向', exact: true }).click()
  await page.getByRole('button', { name: '确认签约与首租凭证' }).click()
  await page.getByLabel('已完成线下签约').check()
  await page.getByLabel('首笔租金已完成线下支付').check()
  await page
    .locator('input[type=file]')
    .setInputFiles({ name: 'fixture.png', mimeType: 'image/png', buffer: Buffer.from('fixture') })
  await page.getByRole('button', { name: '提交本人确认' }).click()
  await expect(page.getByText('人工核查中', { exact: true })).toBeVisible()
  expect(state.calls.find((c) => c.path === '/api/intents/9/confirm')?.body).toMatchObject({
    signed: true,
    firstRentPaid: true,
    evidenceFileIds: [91],
  })
})
test('站内通知与文字咨询可刷新并幂等携带消息UUID', async ({ page }) => {
  const state = await fixture(page)
  await page.goto('/service')
  await page.getByRole('button', { name: '标记已读' }).click()
  await expect(page.getByText(/已读/)).toBeVisible()
  await page.getByRole('button', { name: '文字咨询' }).click()
  await page.getByRole('button', { name: '查看留言' }).click()
  await expect(page.getByText('周末可以看房。')).toBeVisible()
  await page.getByLabel('文字留言').fill('谢谢，我会提前联系您。')
  await page.getByRole('button', { name: '发送', exact: true }).click()
  expect(state.calls.find((c) => c.path === '/ws/conversations')?.body.requestId).toMatch(/^[a-f0-9-]{36}$/)
})
test('电脑端预约、社区与服务布局没有横向溢出', async ({ page }) => {
  await fixture(page)
  await page.setViewportSize({ width: 1280, height: 800 })
  for (const path of ['/bookings', '/community', '/service']) {
    await page.goto(path)
    await expect(page.locator('h1')).toBeVisible()
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBeTruthy()
  }
  await page.goto('/bookings')
  await page.screenshot({ path: '../.local/journey-desktop-1280.png', fullPage: true })
})
test('桌面奖励完整显示总额费用和创作者实得', async ({ page }) => {
  await fixture(page)
  await page.goto('/creator/rewards')
  await expect(page.getByText(/总额 ¥20.*平台费 ¥0.12.*实得 ¥19.88/)).toBeVisible()
  await page.screenshot({ path: '../.local/journey-desktop.png', fullPage: true })
})
