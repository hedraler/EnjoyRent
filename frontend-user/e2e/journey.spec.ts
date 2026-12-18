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
    if (path === '/api/owner/workspace/offers' || path === '/api/owner/workspace/offers/3') {
      const row = { quote:{...coop, feePerMille:6, expiresAt:new Date(Date.now()+86400000).toISOString()}, createdAt:time,
        creator:'合作创作者', home:{propertyId:1, unitId:11, title:'虚构测试好房', unit:'测试卧室', mode:'ROOM', area:20, photoId:null} }
      return path.endsWith('/3') ? send(row) : list([row])
    }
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
    if (path === '/api/properties/1/units/11/posts') return list([{
      id: postItem.id, title: postItem.title, excerpt: postItem.body, createdAt: time,
      authorUsername: tenant.username, coverFileId: null,
    }])
    if (path === '/api/properties/1/units/11') return send({
      propertyId: 1, rentalMode: 'ROOM', city: '测试市', district: '测试区', community: '测试社区',
      unit: { id: 11, name:'测试卧室', area:20, monthlyRentFen:100000, details:null }, otherRooms: [],
    })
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
    if (path === '/api/rewards' || path === '/api/creator/rewards') {
      const reward = {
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
      }
      if (path === '/api/rewards') return list([reward])
      return send({
        summary: { settledNetFen: 0, waitingNetFen: reward.netFen, disputedNetFen: 0 },
        counts: { all: 1, WAITING: 1 },
        rewards: { items: [{ ...reward, propertyTitle: booking.title, propertyId: 1, unitId: 11,
          settledAt: null, reversedAt: null, reversalReason: null }], total: 1, page: 1, size: 6 },
      })
    }
    const businessNotice = { id: 1, title: '看房预约有新进度', intro: '您有来自【虚构房源预约】的预约进度提醒', kind: 'BOOKING', workspace: null, readAt: noticeRead ? time : null, createdAt: time }
    if (path === '/api/me/business-notices')
      return send({ items: [businessNotice], page: 1, size: 10, total: 1, unreadTotal: noticeRead ? 0 : 1 })
    if (path === '/api/me/business-notices/1')
      return send({ notice: businessNotice, body: '预约进度已更新。', home: { title: booking.title, unit: '一居', owner: '房东' }, booking, contract: null, intent: null, billId: null, deposits: [], depositFen: 5000, paymentsEnabled: true })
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
    if (path === '/api/me/deposit-transactions') return list([])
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
  await expect(page.getByRole('link', { name: /^预约(整套看房|这间房)$/ })).toHaveAttribute('href', '/orders?kind=bookings&new=1&propertyId=1&unitId=11')
})
test('房东能看清两种独立奖励后接受报价', async ({ page }) => {
  const state = await fixture(page, owner)
  state.setPending()
  await page.goto('/owner/cooperations')
  await page.getByRole('button', { name: /合作创作者/ }).click()
  await expect(page.getByRole('row', { name:/有效到场/ })).toContainText('¥19.88')
  await expect(page.getByRole('row', { name:/租赁成交/ })).toContainText('¥994.00')
  await page.getByRole('button', { name: '接受报价' }).click()
  expect(state.calls.find((c) => c.path === '/api/cooperations/3/decision')).toBeUndefined()
  await page.getByRole('button', { name: '确认授权' }).click()
  await expect(page.locator('.ow-record-row')).toContainText('已授权')
  expect(state.calls.find((c) => c.path === '/api/cooperations/3/decision')?.body).toMatchObject({
    version: 0,
    approve: true,
  })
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
test('订单意向切换保持当前房间、凭证和合同账单一致', async ({ page }) => {
  const { calls } = await fixture(page)
  const deadline = new Date(Date.now() + 86_400_000).toISOString()
  const offline = {
    ...intentItem, deadline,
    home: { community: '溪畔庭院', unitName: '南次卧', city: '杭州市', district: '拱墅区' },
  }
  const online = {
    ...offline, id: 10, unitId: 12, bookingId: 18, contractId: 65, contractStatus: 'SIGNED',
    firstBillId: 101, ownerSignedAt: time, tenantSignedAt: time,
    home: { ...offline.home, community: '青禾里', unitName: '整套' },
  }
  const queried: string[] = []
  await page.route('**/api/intents?**', (route) => {
    const url = new URL(route.request().url())
    queried.push(url.search)
    return route.fulfill({json:{code:0,data:{items:[online,offline],total:2,page:1,size:10}}})
  })
  await page.goto('/orders?kind=intents&id=10')
  const detail = page.locator('.oi-detail')
  await expect(detail.getByRole('heading')).toContainText('青禾里')
  await expect(detail.getByRole('link', { name: '查看首期账单' })).toHaveAttribute('href', /kind=leases&id=65&view=bill&billId=101/)
  await expect(detail.getByRole('button',{name:'提交成交凭证'})).toHaveCount(0)
  await page.getByRole('button', {name: /线下成交.*溪畔庭院/}).click()
  await expect(detail.getByRole('heading')).toContainText('溪畔庭院')
  await detail.getByRole('button',{name:'提交成交凭证'}).click()
  await expect(page).toHaveURL(/id=9.*action=evidence/)
  const submit = page.getByRole('button',{name:'提交本人确认'})
  await page.getByLabel('添加本人合同或首租凭证').setInputFiles({
    name:'fixture.png',mimeType:'image/png',buffer:Buffer.from('fixture'),
  })
  await page.getByLabel('已完成线下签约').check()
  await expect(submit).toBeDisabled()
  await page.getByLabel('已支付首笔租金').check()
  await submit.click()
  await expect(page.getByRole('status')).toContainText('本人确认已提交')
  await expect(detail.getByRole('button',{name:'查看材料 #91'})).toBeVisible()
  expect(calls.find(c => c.path === '/api/intents/9/confirm')?.body).toEqual({
    version:0,signed:true,firstRentPaid:true,evidenceFileIds:[91],
  })
  expect(queried.some(query => query.includes('perspective=tenant') && query.includes('focusId=10'))).toBe(true)
})

test('站内通知与文字咨询可刷新并幂等携带消息UUID', async ({ page }) => {
  const state = await fixture(page)
  await page.goto('/service')
  await page.getByRole('button', { name: /看房预约有新进度/ }).click()
  await expect(page.getByRole('dialog')).toBeVisible()
  await page.getByRole('button', { name: '返回列表' }).click()
  await expect(page.getByText('0 条未读', { exact: true })).toBeVisible()
  await page.getByRole('link', { name: '消息', exact: true }).click()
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
  await page.screenshot({ path: test.info().outputPath('journey-desktop-1280.png'), fullPage: true })
})
test('桌面奖励完整显示总额费用和创作者实得', async ({ page }) => {
  await fixture(page)
  await page.goto('/creator/rewards')
  const reward = page.getByRole('row').filter({ hasText: '奖励 #10' })
  for (const amount of ['¥20.00', '¥0.12', '¥19.88'])
    await expect(reward.getByRole('cell', { name: amount, exact: true })).toBeVisible()
  await page.screenshot({ path: test.info().outputPath('journey-desktop.png'), fullPage: true })
})
