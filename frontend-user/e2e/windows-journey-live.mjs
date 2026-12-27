// 仅供本机隔离测试库。租客通过浏览器新注册。预约失败时取消本次记录，释放预留，不修改其他记录。
import { chromium, expect } from '@playwright/test'
import { observeConversationAuth } from './windows-conversation-live.mjs'
import { randomBytes } from 'node:crypto'
import { mkdir, writeFile } from 'node:fs/promises'
import { resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { baseURL, backend as api, demoPassword, takeMail, verifyEnvironment } from './lab-live.mjs'

const root = fileURLToPath(new URL('../../', import.meta.url))
const name = 'web_' + randomBytes(7).toString('hex')
const out = resolve(root, '../EnjoyRent微服务改造/证据/06/windows', name)
await mkdir(out, { recursive: true })
const evidence = { checks: [], identities: [], apiResponses: 0, failures: [], statuses: [], wallets: {} }
const startBrowser = () => chromium.launch({ channel: process.platform === 'win32' ? 'msedge' : undefined })
const expires = process.argv.includes('--expire')
const tenantPassword = randomBytes(15).toString('hex') + 'Qa8!'
let browser = await startBrowser()
const sessions = new Map()
const button = (area, name) => area.getByRole('button', { name, exact: typeof name === 'string' })
const link = (area, name) => area.getByRole('link', { name, exact: typeof name === 'string' })
const check = (valid, message) => {
  if (!valid) { evidence.failedCheck = message; throw new Error(message) }
  evidence.checks.push(message)
}
let step = ''
function phase(message) {
  step = message
  console.log('验证', message)
}
async function newPage(width, storageState) {
  const context = await browser.newContext({
    baseURL, storageState, viewport: { width, height: width > 700 ? 960 : 844 },
    locale: 'zh-CN', timezoneId: 'Asia/Shanghai', hasTouch: width <= 700,
  })
  const page = await context.newPage()
  page.setDefaultTimeout(9500)
  page.on('pageerror', () => evidence.failures.push('页面脚本异常 ' + step))
  page.on('console', message => {
    if (message.type() === 'error') evidence.failures.push('控制台错误 ' + step)
  })
  page.on('requestfailed', request => {
    if (request.failure()?.errorText !== 'net::ERR_ABORTED')
      evidence.failures.push('请求失败 ' + new URL(request.url()).pathname.replaceAll(/\d+/g, '#'))
  })
  page.on('response', response => {
    if (new URL(response.url()).pathname.startsWith('/api/')) evidence.apiResponses++
    if (response.status() >= 400 && !response.url().endsWith('favicon.ico')) {
      const path = new URL(response.url()).pathname.replaceAll(/\d+/g, '#')
      evidence.failures.push(response.status() + ' ' + path)
    }
  })
  return page
}
async function photo(page, file) {
  await page.screenshot({
    path: resolve(out, file + '.png'), animations: 'disabled',
    mask: [page.locator('input[type="password"], .ob-code, .ob-record-meta, .ob-address, .bn-code, .bn-contract-body, .bn-signatures, .bn-fields, input[type=email], [autocomplete=username], [autocomplete=one-time-code], [role=log], .messages-preview, .profile-name, .account-name, .case-receipts p, .user-name')],
    maskColor: '#e5eeee',
  })
}
async function submit(page, path, action, method = 'POST') {
  const [response] = await Promise.all([
    page.waitForResponse(r => new URL(r.url()).pathname === path && r.request().method() === method),
    action(),
  ])
  if (!response.ok()) throw new Error('请求失败 ' + method + ' ' + path)
  return (await response.json()).data
}
async function signIn(page, username, password, register = false) {
  const nextAuth = observeConversationAuth(page, label => evidence.failures.push(label + ' ' + step))
  const loginAuth = nextAuth()
  await page.goto('/login')
  const credentials = async () => {
    await page.getByLabel('用户名', { exact: true }).fill(username)
    await page.getByLabel('密码', { exact: true }).fill(password)
  }
  if (register) {
    await button(page, '注册账号').click()
    await credentials()
    const email = username + '@example.invalid'
    await page.getByLabel('邮箱', { exact: true }).fill(email)
    const issued = await submit(page, '/api/auth/register/email-code', () => button(page, '发送验证码').click())
    expect(issued.expiresIn).toBe(300)
    await page.getByLabel('邮箱验证码', { exact: true }).fill(await takeMail(page.request, email))
    await submit(page, '/api/auth/register', () => button(page, '创建账号').click())
    await expect(page.getByRole('status')).toContainText('注册成功')
  }
  await credentials()
  const result = await submit(page, '/api/auth/login', () => button(page, '登录').click())
  await page.waitForURL(baseURL + '/')
  sessions.set(page, result)
  await loginAuth()
  const current = await read(page, '/api/me')
  evidence.identities.push(current.id)
  check(current.username === username && current.id === result.user.id, '当前登录身份与隔离接口一致')
}
async function direct(page, path, data) {
  const response = await page.request.fetch(api + path, {
    method: data === undefined ? 'GET' : 'POST', data,
    headers: { Authorization: 'Bearer ' + sessions.get(page).accessToken },
  })
  if (!response.ok()) throw new Error('读取或恢复测试记录失败')
  return (await response.json()).data
}
const read = (page, path) => direct(page, path)
async function signOut(page) {
  await page.goto('/me')
  await expect(page.locator('.user-home-header')).toBeVisible()
  await button(page, '更多').click()
  await submit(page, '/api/auth/logout', () => button(page, '退出登录').click())
  await page.waitForURL(baseURL + '/')
  await expect(link(page, '登录 / 注册')).toBeVisible()
  sessions.delete(page)
}
async function wallet(page, key) {
  const { availableFen, frozenFen } = await read(page, '/api/wallet')
  return evidence.wallets[key] = { availableFen, frozenFen }
}
let owner = await newPage(1440)
let tenant = await newPage(390)
let booking, bookingPath, reason
function record(result) {
  const before = booking
  booking = result
  bookingPath = '/api/bookings/' + result.id
  check(result.tenantUserId === sessions.get(tenant).user.id &&
    result.ownerUserId === sessions.get(owner).user.id, '预约归属正确')
  if (before) check(result.id === before.id && result.version > before.version, '同一预约版本递增')
  evidence.statuses.push({
    id: result.id, version: result.version, status: result.status, paymentStatus: result.paymentStatus,
    confirmed: result.startsAt, proposed: result.reschedule?.startsAt || null,
  })
}
const time = (days, hour) => new Date(Date.now() + (days * 24 + 8) * 3600000).toISOString().slice(0,10) + 'T' + hour
const instant = value => Date.parse(value + ':00+08:00')
const detail = () => tenant.getByRole('article', { name: '选中预约详情' })
async function open(page) {
  const route = page === owner ? '/owner/bookings?id=' : '/orders?kind=bookings&id='
  await page.goto(route + booking.id)
  if (page === tenant) await expect(detail()).toContainText('预约单 #' + booking.id)
}
async function propose(page, value, directChange = false) {
  await open(page)
  await button(page, '改约').click()
  const modal = page.getByRole('dialog', { name: '更改看房时间' })
  await modal.getByLabel('新看房时间（北京时间）').fill(value)
  reason = '本次看房行程有变化，希望调整接待时段。' + name
  await modal.getByLabel('改约说明').fill(reason)
  if (page === tenant) await photo(page, 'change-time')
  const oldTime = booking.startsAt
  record(await submit(page, bookingPath + '/reschedule', () =>
    button(modal, directChange ? '确认更改时间' : '发起改约').click()))
  check(directChange
    ? !booking.reschedule && Date.parse(booking.startsAt) === instant(value)
    : booking.startsAt === oldTime && Date.parse(booking.reschedule.startsAt) === instant(value) &&
       booking.reschedule.proposedByUserId === sessions.get(page).user.id, '提议与已生效的时间分开')
}
async function decide(page, decision) {
  await open(page)
  await button(page, decision === 'cancel' ? '改约待对方确认' : '处理改约').click()
  const dialog = page.getByRole('dialog', { name: '核对改约' })
  await expect(dialog).toContainText(reason)
  if (decision === 'accept') await photo(page, 'check-change')
  const expected = decision === 'accept' ? booking.reschedule.startsAt : booking.startsAt
  const label = { cancel: '撤回改约', reject: '拒绝改约', accept: '接受改约' }[decision]
  record(await submit(page, bookingPath + '/reschedule/' + decision, () => button(dialog, label).click()))
  check(!booking.reschedule && Date.parse(booking.startsAt) === Date.parse(expected), label + '生效')
}
// 社区和私信只在这次新注册的两个测试账号之间进行。最后下架本次测试帖。
async function communityJourney() {
  const author = await newPage(1440)
  const title = '周末看房时怎样判断采光 ' + name.slice(-6)
  const profile = '安禾' + name.slice(-5)
  let published, hidden = false
  const frames = { sent: 0, received: 0 }
  const sent = '我想看看傍晚的采光，方便拍个窗边的角度吗？' + name.slice(-4)
  const reply = '可以，周日下午四点的光线比较柔和。'
  const commentText = '拉开窗帘后观察墙上的光线变化，这个办法很实用。'
  const input = page => page.getByLabel('文字留言', { exact: true })
  const counts = async () => (await read(author, '/api/me/unread-counts')).messages
  tenant.on('websocket', socket => {
    socket.on('framesent', () => { frames.sent++ })
    socket.on('framereceived', () => { frames.received++ })
  })
  try {
    phase('第二个测试账号发布并更新公开资料')
    await signIn(author, 'post_' + name.slice(-12), randomBytes(14).toString('hex') + 'B9x!', true)
    const authorId = sessions.get(author).user.id
    await author.goto('/me/profile')
    await author.getByLabel('展示名称', { exact: true }).fill(profile)
    await author.getByLabel('个人简介', { exact: true }).fill('在杭州记录看房时的光线、收纳和通勤。')
    await submit(author, '/api/profile', () => button(author, '保存修改').click(), 'PUT')
    await author.reload()
    await expect(author.getByLabel('展示名称', { exact: true })).toHaveValue(profile)
    await author.goto('/posts/new')
    await author.getByLabel('标题', { exact: true }).fill(title)
    await author.getByLabel('正文', { exact: true }).fill('朝南的屋子白天很亮，下午再看一遍，才能知道楼间距和窗外遮挡有多大影响。')
    for (const [key, label] of [['省份', '浙江省'], ['城市', '杭州市'], ['区县', '西湖区']])
      await author.getByLabel(key, { exact: true }).selectOption({ label })
    published = await submit(author, '/api/posts', () => button(author, '发布帖子').click())
    check(published.authorUserId === authorId && published.status === 'PUBLIC', '本人普通帖子已公开')
    const path = '/api/posts/' + published.id
    evidence.postId = published.id

    phase('访问个人主页、关注、建立私信会话')
    await tenant.goto('/users/' + authorId)
    await expect(tenant.locator('.user-home-header')).toContainText(profile)
    await expect(tenant.locator('main')).toContainText(title)
    const follow = '/api/users/' + authorId + '/follow'
    await submit(tenant, follow, () => button(tenant, '关注，点击关注').tap(), 'PUT')
    await tenant.reload()
    await expect(button(tenant, /点击取消关注/)).toBeVisible()
    const session = await submit(tenant, '/api/conversations', () => button(tenant, '私信联系').tap())
    await expect(input(tenant)).toBeEnabled()
    await author.goto('/messages')
    await expect(author.locator('.messages-rail')).toBeVisible()
    check(await counts() === 0, '发送前没有未读私信')
    const conversation = new URL(tenant.url()).searchParams.get('conversation')
    check(Number(conversation) > 0 && Number(conversation) === session.id, '页面进入新建会话')
    const row = page => page.locator('[data-conversation="' + conversation + '"]')
    evidence.conversationId = Number(conversation)

    phase('WebSocket 发送、接收、已读与手机草稿')
    const before = { ...frames }
    await input(tenant).fill(sent)
    await button(tenant, '发送').tap()
    await expect(row(author)).toContainText(sent)
    await expect(row(author).locator('.messages-unread')).toBeVisible()
    await expect.poll(counts).toBe(1)
    await row(author).click()
    await expect(author.getByRole('log')).toContainText(sent)
    await expect.poll(counts).toBe(0)
    await input(author).fill(reply)
    await button(author, '发送').click()
    await expect(tenant.getByRole('log')).toContainText(reply)
    evidence.socketEvents = { sent: frames.sent - before.sent, received: frames.received - before.received }
    check(evidence.socketEvents.sent > 0 && evidence.socketEvents.received > 0, '真实双向 WebSocket 有收发帧')
    await input(tenant).fill('准备回复的看房问题')
    await button(tenant, '返回会话列表').tap()
    await expect(row(tenant)).toBeVisible()
    await row(tenant).tap()
    await expect(input(tenant)).toHaveValue('准备回复的看房问题')
    await input(tenant).fill('')
    await photo(tenant, 'messages')
    await tenant.goto('/messages?conversation=' + conversation)
    for (const text of [sent, reply]) await expect(tenant.getByRole('log').getByText(text, { exact: true })).toHaveCount(1)
    check(await counts() === 0, '重进会话未读数为零')

    phase('点赞、收藏、评论与跨角色重读')
    await tenant.goto('/posts/' + published.id)
    await submit(tenant, path + '/like', () => button(tenant, '点赞帖子').tap(), 'PUT')
    await submit(tenant, '/api/favorites/' + published.id, () => button(tenant, '收藏帖子').tap(), 'PUT')
    await expect(button(tenant, '取消收藏帖子')).toBeVisible()
    await tenant.getByLabel('评论内容', { exact: true }).fill(commentText)
    const comment = await submit(tenant, path + '/comments', () => button(tenant, '发布评论').tap())
    await tenant.reload()
    await expect(button(tenant, '取消点赞帖子')).toBeVisible()
    await expect(button(tenant, '取消收藏帖子')).toBeVisible()
    await expect(tenant.getByText(commentText, { exact: true })).toHaveCount(1)
    await author.goto('/posts/' + published.id)
    await expect(author.getByText(commentText, { exact: true })).toHaveCount(1)
    const likeComment = path + '/comments/' + comment.id + '/like'
    await submit(author, likeComment, () => button(author, '点赞评论：' + commentText).click(), 'PUT')
    await submit(author, likeComment, () => button(author, '取消点赞评论：' + commentText).click(), 'DELETE')
    evidence.commentId = comment.id
    await photo(tenant, 'reactions')
    await tenant.goto('/favorites')
    await expect(tenant.locator('main')).toContainText(title)

    phase('通过私信分享帖子与附言')
    await tenant.goto('/posts/' + published.id)
    await button(tenant, '分享帖子').tap()
    const quick = tenant.getByRole('dialog', { name: '分享到', exact: true })
    const choices = button(quick, /^分享给/)
    await expect(choices).toHaveCount(1)
    await expect(choices).toContainText(profile)
    await choices.tap()
    const picker = tenant.getByRole('dialog', { name: '选择分享用户' })
    const note = '这是刚才提到的采光记录。'
    await picker.getByLabel('分享附言').fill(note)
    await submit(tenant, path + '/shares', () => button(picker, '发送').tap())
    await expect(picker).toBeHidden()
    await author.goto('/messages?conversation=' + conversation)
    const shared = author.locator('.shared-post-card')
    await expect(shared.getByRole('link', { name: '查看分享的帖子：' + title, exact: true }))
      .toHaveAttribute('href', '/posts/' + published.id)
    await expect(shared.locator('.shared-post-text')).toHaveText(published.body)
    await expect(author.getByRole('log')).toContainText(note)
    await photo(author, 'shared-card')
    check(await author.locator('.shared-post-card').count() === 1, '只收到一张帖子分享卡')

    phase('本人举报和取消互动')
    await button(tenant, '投诉').tap()
    await expect(tenant.locator('.case-target')).toContainText('社区帖子 #' + published.id)
    await tenant.locator('.case-form textarea').fill('请核对帖子所在地是否准确。本条是隔离环境演示反馈。' + name)
    const report = await submit(tenant, '/api/support-cases', () => button(tenant.locator('.case-form'), '提交投诉').tap())
    check(report.subjectType === 'POST' && report.subjectId === published.id &&
      report.reporterUserId === sessions.get(tenant).user.id, '真实帖子举报与本人身份匹配')
    evidence.caseId = report.id
    await tenant.getByText('查看处理进度').tap()
    await expect(tenant.locator('.case-receipts details[open]')).toContainText('请核对帖子所在地')
    await tenant.goto('/posts/' + published.id)
    await submit(tenant, path + '/comments/' + comment.id, () => button(tenant, '删除评论：' + commentText).tap(), 'DELETE')
    await submit(tenant, path + '/like', () => button(tenant, '取消点赞帖子').tap(), 'DELETE')
    await submit(tenant, '/api/favorites/' + published.id, () => button(tenant, '取消收藏帖子').tap(), 'DELETE')
    await expect(button(tenant, '收藏帖子')).toBeVisible()
    await tenant.goto('/users/' + authorId)
    await submit(tenant, follow, () => button(tenant, /点击取消关注/).tap(), 'DELETE')
    await expect(button(tenant, '关注，点击关注')).toBeVisible()
    await author.goto('/me')
    await submit(author, path + '/hide', () => button(author, '下架帖子').click())
    hidden = true
    await expect(author.locator('main')).toContainText('已下架')
    await expect(author.locator('main')).toContainText(title)
    await expect(button(author, '下架帖子')).toHaveCount(0)
    await tenant.reload()
    await expect(tenant.locator('.user-home-header')).toContainText(profile)
    await expect(tenant.locator('main')).not.toContainText(title)
    await tenant.goto('/messages?conversation=' + conversation)
    await expect(tenant.locator('.shared-post-card.is-unavailable')).toContainText('帖子已隐藏或暂不可查看')
    check(await tenant.locator('.shared-post-card a').count() === 0, '已下架帖不再出现在对方主页和私信链接中')
    await signOut(author)
  } catch (error) {
    if (sessions.has(author)) await photo(author, 'author-check').catch(() => {})
    throw error
  } finally {
    if (published && !hidden && sessions.get(author)?.user.id === published.authorUserId) {
      await direct(author, '/api/posts/' + published.id + '/hide', {
        version: published.version, reason: '本轮浏览器专项未完成，下架本次隔离测试帖。',
      }).then(() => { evidence.hiddenAfterFailure = true })
        .catch(() => { evidence.failures.push('未能下架本次新建测试帖子 #' + published.id) })
    }
  }
}
// 独立上下文只在内存里复用本次租客登录，页面时钟不影响正常预约或服务器。
async function verifyNightBooking(promoted) {
  phase('真实日历和房源跨年默认时间，只读')
  evidence.night = []
  const propertyPath = '/api/properties/' + promoted.propertyId
  const paths = new Map([[propertyPath, 'property'], [propertyPath + '/availability', 'availability'],
    ['/api/bookings/calendar', 'calendar']])
  for (const width of [1440, 390]) {
    const page = await newPage(width, await tenant.context().storageState())
    const reads = {}
    let writes = 0
    page.on('request', request => {
      if (new URL(request.url()).pathname.startsWith('/api/') && !['GET', 'HEAD', 'OPTIONS'].includes(request.method()))
        writes++
    })
    page.on('response', response => {
      const url = new URL(response.url())
      const key = paths.get(url.pathname)
      if (url.origin === baseURL && key && (key !== 'calendar' || url.searchParams.get('month') === '2026-12'))
        reads[key] = response.status()
    })
    try {
      await page.clock.setFixedTime(new Date('2026-12-31T15:22:38Z'))
      await page.goto('/orders?kind=bookings&new=1&propertyId=' + promoted.propertyId + '&unitId=' + promoted.unitId)
      await expect(page.locator('.ob-unit-fixed')).toContainText(promoted.unitName)
      await expect.poll(() => reads).toEqual({ property: 200, availability: 200, calendar: 200 })
      await expect(page.locator('.ob-alert')).toHaveCount(0)
      await expect(button(page, '提交预约')).toBeEnabled()
      const date = await page.getByLabel('希望看房日期').inputValue()
      const hour = await page.getByLabel('希望看房时间', { exact: true }).inputValue()
      const suggested = date + 'T' + hour
      expect(suggested).toBe('2027-01-01T00:22')
      await photo(page, 'night-booking-' + width)
      expect(writes).toBe(0)
      evidence.night.push({ width, reads, suggested, writes })
    } finally {
      await page.context().close()
    }
  }
}
async function verifyExpiry(deadline, initial) {
  phase('保留真实截止时间，改约后等待未付关闭')
  await propose(owner, time(7, '11:00'))
  await decide(tenant, 'accept')
  check(booking.paymentDeadline === deadline && booking.status === 'ACCEPTED', '改约确认后原付款时限不变')
  await open(tenant)
  await expect(button(tenant, '支付预约款')).toBeVisible()
  await photo(tenant, 'before-timeout')
  const target = Date.parse(deadline)
  evidence.expiry = { booking: booking.id, deadline, observedBefore: new Date().toISOString(), realTime: true }
  await writeFile(resolve(out, 'armed.json'), JSON.stringify(evidence.expiry, null, 2))
  await signOut(tenant)
  await signOut(owner)
  await browser.close()
  console.log('等待真实未付款截止时间', booking.id, deadline)
  while (Date.now() < target + 3000) {
    await new Promise(done => setTimeout(done, Math.min(2000, Math.max(0, target + 3000 - Date.now()))))
  }
  phase('两端重登验证真实超时关闭')
  browser = await startBrowser()
  owner = await newPage(1440)
  tenant = await newPage(390)
  await verifyEnvironment(owner.request)
  await signIn(owner, 'demo_owner', demoPassword())
  await signIn(tenant, name, tenantPassword)
  await expect.poll(async () => (await read(tenant, bookingPath)).status, {timeout: 65000, intervals: [1000]}).toBe('EXPIRED')
  record(await read(tenant, bookingPath))
  evidence.expiry.observedAfter = new Date().toISOString()
  check(booking.paymentStatus === 'NONE' && !booking.reschedule, '超时没有扣款和待改约')
  await open(tenant)
  await expect(detail().locator('.ob-state')).toHaveText('已到期')
  await expect(button(tenant, '支付预约款')).toHaveCount(0)
  await photo(tenant, 'after-timeout')
  await expect.poll(() => wallet(owner, 'released'), {timeout: 15000}).toEqual(initial)
  await open(owner)
  await expect(owner.getByText('付款超时，预约已关闭')).toBeVisible()
  await expect(owner.getByText('本次到场奖励预留已释放。')).toBeVisible()
  await photo(owner, 'owner-timeout')
  const lines = await read(tenant, '/api/me/transactions?origin=DEPOSIT')
  check(lines.total === 0 && lines.netFen === 0, '超时后租客无付款记录，房东冻结已解除')
}
async function bookingJourney(initial) {
  phase('房源排序及月租范围')
  await tenant.goto('/find')
  await tenant.locator('.find-unit-open').first().waitFor()
  const sort = tenant.getByLabel('房源排序')
  const list = (action) => submit(tenant, '/api/discovery/posts', action, 'GET')
  for (const direction of ['rentAsc', 'rentDesc']) {
    const result = await list(() => sort.selectOption(direction))
    const rents = result.items.map(row => row.monthlyRentFen)
    check(rents.length >= 2 && rents.every((price, index) => Number.isSafeInteger(price) &&
      (index === 0 || (direction === 'rentAsc' ? price >= rents[index-1] : price <= rents[index-1]))),
    '月租按后端排序 ' + direction)
  }
  await button(tenant, '选择月租范围').click()
  await tenant.getByLabel('最低月租（元）').fill('500')
  await tenant.getByLabel('最高月租（元）').fill('6000')
  const found = await list(() => button(tenant, '应用筛选').click())
  check(found.items.length > 0 && found.items.every(post => post.monthlyRentFen >= 50000 &&
    post.monthlyRentFen <= 600000), '后端返回月租在筛选区间内')
  const promoted = found.items.find(p => p.authorUsername === 'demo_creator' && p.cooperationId && p.cardActive)
  check(!!promoted, '选取隔离演示创作者的有效合作')
  await verifyNightBooking(promoted)
  phase('打开推广卡片并记录来源')
  const card = tenant.locator('a.find-unit-open[href="/homes/' + promoted.propertyId + '?unitId=' + promoted.unitId + '"]')
  await submit(tenant, '/api/posts/' + promoted.id + '/touch', () => card.click())
  const opened = Date.now()
  await link(tenant, /^预约(整套看房|这间房)$/).click()
  phase('通过推广房源预约')
  await expect(tenant.locator('.ob-unit-fixed')).toContainText(promoted.unitName)
  const dateField = tenant.getByLabel('希望看房日期')
  const timeField = tenant.getByLabel('希望看房时间', { exact: true })
  const suggested = instant(await dateField.inputValue() + 'T' + await timeField.inputValue())
  const loaded = Date.now()
  // 浏览器可能恰好跨过整分钟，允许页面打开和单元加载完成之间的任一实际分钟。
  const nextHour = value => Math.floor(value / 60_000) * 60_000 + 3_600_000
  await expect(button(tenant, '提交预约')).toBeEnabled()
  check(suggested >= nextHour(opened) && suggested <= nextHour(loaded) &&
    suggested >= loaded + 15 * 60_000 && suggested <= loaded + 60 * 86_400_000,
  '真实房源默认预约为北京时间一小时后，日期和时间可以直接提交')
  const first = time(3, '15:20')
  evidence.bookingTime = { opened, loaded, suggested, requested: instant(first) }
  await dateField.fill(first.slice(0,10))
  await timeField.fill(first.slice(11))
  await photo(tenant, 'create-booking')
  record(await submit(tenant, '/api/bookings', () => button(tenant, '提交预约').click()))
  expect(Date.parse(booking.startsAt)).toBe(evidence.bookingTime.requested)
  check(booking.status === 'REQUESTED' && booking.paymentStatus === 'NONE' && booking.depositFen === 5000 &&
    booking.unitId === promoted.unitId && booking.source?.postId === promoted.id &&
    booking.source.cooperationId === promoted.cooperationId, '推广归因、出租单元、预约款 5000 分一致')
  phase('待接受时租客直接改约')
  await propose(tenant, time(4, '11:30'), true)
  phase('房东核对并接受')
  await open(owner)
  await button(owner, '核对并接受预约').click()
  await owner.getByRole('textbox', { name: /接待确认依据/ }).fill('已确认本次演示接待时段可用，并核对到场奖励预留。')
  record(await submit(owner, bookingPath + '/accept', () => button(owner, /^接受并预留/).click()))
  const deadline = booking.paymentDeadline
  check(booking.status === 'ACCEPTED' && Date.parse(deadline) > Date.now(), '等待付款且有付款期限')
  const held = await wallet(owner, 'afterAccept')
  check(held.frozenFen - initial.frozenFen === booking.source.arrivalFen &&
    initial.availableFen - held.availableFen === booking.source.arrivalFen, '按来源的到场奖励金额预留')
  phase('房东发起改约后撤回')
  await propose(owner, time(5, '10:30'))
  await decide(owner, 'cancel')
  phase('租客改约被房东拒绝')
  await propose(tenant, time(6, '13:15'))
  await decide(owner, 'reject')
  check(deadline === booking.paymentDeadline, '付款截止时间保持不变')
  if (expires) return verifyExpiry(deadline, initial)
  phase('模拟付款和生成到场码')
  await open(tenant)
  await button(tenant, '支付预约款').click()
  await expect(tenant.locator('.ob-amount')).toContainText('50.00')
  record(await submit(tenant, '/api/demo/bookings/' + booking.id + '/pay', () => button(tenant, /^确认模拟支付/).click()))
  check(booking.status === 'PAID' && booking.paymentStatus === 'PAID', '预约款已支付')
  const code = () => submit(tenant, bookingPath + '/arrival-code', () => button(tenant, '出示到场码').click())
  const oldCode = await code()
  check(/^[\da-f]{32}$/.test(oldCode.code), '到场码生成成功')
  phase('付款后房东提出改约，租客确认')
  await propose(owner, time(7, '14:00'))
  await decide(tenant, 'accept')
  await open(tenant)
  const confirmed = await read(owner, bookingPath)
  check(confirmed.paymentStatus === 'PAID' && confirmed.startsAt === booking.startsAt &&
    confirmed.depositFen === 5000 && !confirmed.reschedule, '跨角色读取已确认的新时间与原付款')
  // Verify the previous code BEFORE requesting any replacement. Only record status and trace.
  const expiredCode = await owner.request.post(api + bookingPath + '/verify', {
    headers: { Authorization: 'Bearer ' + sessions.get(owner).accessToken },
    data: { version: confirmed.version, code: oldCode.code },
  })
  evidence.oldCodeRejection = { status: expiredCode.status(), request: expiredCode.headers()['x-request-id'] }
  check(expiredCode.status() === 409 && (await expiredCode.json()).message === '核验码不存在、已过期或不匹配',
    '改约确认后且未生成替代码，原到场码即已失效')
  const unchanged = await read(owner, bookingPath)
  check(unchanged.version === confirmed.version && unchanged.status === 'PAID', '旧码未变更订单版本或触发到场')
  const newCode = await code()
  check(/^[\da-f]{32}$/.test(newCode.code) && newCode.code !== oldCode.code, '改约后可以获取新到场码')
  phase('取消并全额退款')
  await open(tenant)
  await button(tenant, '取消预约').click()
  await tenant.getByRole('textbox', { name: '取消原因' }).fill('演示预约已完成改期验证，申请取消并全额退款。')
  record(await submit(tenant, bookingPath + '/cancel', () => button(tenant, '确认取消预约').click()))
  check(booking.status === 'CANCELLED' && booking.paymentStatus === 'REFUNDED', '预约取消并全额退款')
  const submittedAt = Date.now()
  // Cancellation commits a release command with the refund. The wallet acknowledges it independently.
  evidence.initialReleaseRead = await wallet(owner, 'afterCancellation')
  await expect.poll(() => wallet(owner, 'afterCancellation'), {
    message: '房东预约预留按原号释放', timeout: 15000, intervals: [150,250,500,1000],
  }).toEqual(initial)
  evidence.releaseObservedMs = Date.now() - submittedAt
  const released = evidence.wallets.afterCancellation
  check(released.availableFen === initial.availableFen && released.frozenFen === initial.frozenFen,
    '房东可用金额与已冻结金额还原')
  const deposits = await read(tenant, '/api/me/deposit-transactions?page=1&size=10')
  evidence.deposits = deposits.items.map(({ bookingId, kind, amountFen }) => ({ bookingId, kind, amountFen }))
  check(deposits.items.length === 2 && deposits.items.every(d => d.bookingId === booking.id && d.amountFen === 5000) &&
    deposits.items.some(d => d.kind === 'PAY') && deposits.items.some(d => d.kind === 'REFUND'),
  '本人唯一一笔 5000 分付款与退款流水')
  await tenant.goto('/service?tab=deposits')
  await tenant.waitForURL(u => u.pathname === '/me/transactions' && u.searchParams.get('origin') === 'DEPOSIT')
  await expect(tenant.locator('.statement-item')).toHaveCount(2)
  await expect(tenant.locator('main')).toContainText('支付预约款')
  await expect(tenant.locator('main')).toContainText('退回预约款')
  const ledger = await read(tenant, '/api/me/transactions?origin=DEPOSIT&size=12')
  evidence.entries = ledger.items.map(({bookingId, kind, amountFen, grossFen}) => ({bookingId, kind, amountFen, grossFen}))
  check(ledger.total === 2 && ledger.incomeFen === 5000 && ledger.expenseFen === 5000 && ledger.netFen === 0 &&
    ledger.items.every(d => d.bookingId === booking.id && d.grossFen === 5000 &&
      d.amountFen === ({PAY: -5000, REFUND: 5000})[d.kind]), '统一流水付款、退款方向正确，净额归零')
  await photo(tenant, 'deposits')
  phase('从真实通知打开退款后的预约，返回原信并检查已读状态')
  const inboxPath = '/api/me/business-notices?page=1&size=10'
  const findNotice = async () => (await read(tenant, inboxPath)).items.find(n => n.kind === 'BOOKING' && !n.workspace)
  await expect.poll(findNotice, { timeout: 15000 }).toBeTruthy()
  const notice = await findNotice()
  check(Number.isSafeInteger(notice.id) && notice.id > 0 && !notice.readAt, '本次预约的业务来信未读')
  await tenant.goto('/service')
  const row = tenant.locator('[data-notice="' + notice.id + '"]')
  const response = await submit(tenant, '/api/me/business-notices/' + notice.id, () => row.click(), 'GET')
  check(response.booking.id === booking.id && response.booking.paymentStatus === 'REFUNDED' &&
    response.notice.id === notice.id && response.deposits.length === 2, '通知关联本人预约及付款退款两条记录')
  await link(tenant.getByRole('dialog'), '查看预约记录').click()
  const path = '/service/notices/' + notice.id + '/booking/' + booking.id
  await tenant.waitForURL(url => url.pathname === path)
  await expect(tenant.locator('.bn-folio strong')).toHaveText('#' + booking.id)
  const panel = tenant.locator('.bn-panel')
  await expect(panel).toContainText('全额退款')
  await expect(panel).toContainText('支付预约款')
  check(await panel.getByRole('button').count() === 0, '退款后记录不再允许支付或领取到场码')
  for (const width of [1440, 1024, 768, 390, 320]) {
    await tenant.setViewportSize({ width, height: width > 700 ? 960 : 844 })
    await tenant.evaluate(() => new Promise(done => requestAnimationFrame(() => requestAnimationFrame(done))))
    await expect(tenant.locator('main [role=alert]:visible')).toHaveCount(0)
    const overflow = await tenant.evaluate(() =>
      [document.documentElement, document.querySelector('main'), document.querySelector('.bn-page')]
        .some(el => el.scrollWidth > el.clientWidth + 1))
    check(!overflow, '通知中的预约详情无横向溢出 ' + width)
    const fits = await tenant.locator('.bn-record-head h1').evaluate(el =>
      el.getBoundingClientRect().height <= parseFloat(getComputedStyle(el).lineHeight) + 1 &&
      el.scrollWidth <= el.clientWidth + 1)
    check(fits, '通知中的预约标题完整显示在同一行 ' + width)
    await photo(tenant, 'refunded-notice-' + width)
  }
  await tenant.setViewportSize({ width: 390, height: 844 })
  await link(tenant, '返回通知详情').click()
  await expect(tenant.getByRole('dialog')).toBeVisible()
  await expect.poll(async () => (await read(tenant, '/api/me/business-notices/' + notice.id)).notice.readAt)
    .toBeTruthy()
  check(new URL(tenant.url()).searchParams.get('notice') === String(notice.id), '返回原业务通知并持久化已读')
  await tenant.goto('/bookings?id=' + booking.id)
  await expect(detail()).toContainText('预约单 #' + booking.id)
  const redirected = new URL(tenant.url())
  check(redirected.pathname === '/orders' && redirected.searchParams.get('kind') === 'bookings' &&
    redirected.searchParams.get('id') === String(booking.id), '带编号旧预约链接直达同一笔订单')
  phase('创建预约投诉，读取本人列表与详情')
  await open(tenant)
  await detail().locator('summary').click()
  await button(tenant, '投诉预约').click()
  const complaint = '请核对本次演示预约的改期及退款记录，当前无需额外退款。' + name
  await tenant.locator('.case-form textarea').fill(complaint)
  const ticket = await submit(tenant, '/api/support-cases', () => button(tenant, '提交投诉').click())
  check(ticket.subjectType === 'BOOKING' && ticket.subjectId === booking.id &&
    ticket.reporterUserId === booking.tenantUserId, '工单归属与预约一致')
  evidence.caseId = ticket.id
  await tenant.getByText('查看处理进度').click()
  await expect(tenant.locator('.case-receipts details[open]')).toContainText(complaint)
  await tenant.goto('/reports?id=' + ticket.id)
  await expect(tenant.locator('.case-receipts details[open]')).toContainText(complaint)
  await photo(tenant, 'support')
}
console.log('真实用户端业务验收目录', out)
try {
  phase('核实本机隔离服务与房东身份')
  await verifyEnvironment(owner.request)
  await signIn(owner, 'demo_owner', demoPassword())
  check(sessions.get(owner).user.roles.includes('OWNER'), '房东角色已核验')
  const initial = await wallet(owner, 'before')
  phase('租客注册、登录')
  await signIn(tenant, name, tenantPassword, true)

  if (process.argv.includes("--community")) await communityJourney()
  else await bookingJourney(initial)
  phase('退出两个角色')
  await signOut(tenant)
  await signOut(owner)
  check(!evidence.failures.length, '未出现 HTTP 失败或页面异常')
  evidence.passed = true
} catch (error) {
  // Playwright 的异常文本可能含有输入或网络凭证，不写入错误堆栈和原文。
  evidence.failedAt = step
  evidence.kind = error.name
  evidence.line = error.stack?.match(/windows-journey-live\.mjs:(\d+)/)?.[1]
  console.error('未通过', evidence.failedAt, evidence.kind, '行', evidence.line)
  process.exitCode = 1
  for (const [page, file] of [[owner, 'owner'], [tenant, 'tenant']]) {
    if (sessions.has(page) && !new URL(page.url()).pathname.includes('login'))
      await photo(page, file + '-check').catch(() => {})
  }
} finally {
  if (booking && sessions.has(tenant) && booking.status !== 'CANCELLED') {
    try {
      const current = await read(tenant, bookingPath)
      if (current.id === booking.id && current.tenantUserId === sessions.get(tenant).user.id &&
        ['REQUESTED','ACCEPTED','PAID'].includes(current.status)) {
        const cancelled = await direct(tenant, bookingPath + '/cancel', {
          version: current.version, reason: '取消本次未完成的浏览器验收预约，释放预留。',
        })
        evidence.cancelledAfterFailure = cancelled.status === 'CANCELLED'
      }
    } catch {
      evidence.failures.push('未能自动取消测试预约 #' + booking.id)
    }
  }
  await browser.close()
  await writeFile(resolve(out, 'summary.json'), JSON.stringify(evidence, null, 2))
  console.log(evidence.checks.length, '项校验，', evidence.failures.length, '项接口或脚本错误')
  console.log('USER_LIVE', process.argv.includes('--community') ? 'community' : expires ? 'expire' : 'booking',
    evidence.checks.length, 'issues', evidence.failures.length)
  if (!evidence.passed || evidence.failures.length) process.exitCode = 1
}
