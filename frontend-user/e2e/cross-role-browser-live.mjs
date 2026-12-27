// Isolated gateway mode is supervised by verify_roles.py. Preserve the original Java harness entry.
import { chromium, expect } from '@playwright/test'
import { preview } from 'vite'
import { randomBytes, randomUUID } from 'node:crypto'
import { existsSync } from 'node:fs'
import { mkdir, writeFile } from 'node:fs/promises'
import { resolve } from 'node:path'
import { createInterface } from 'node:readline'

const port = Number(process.argv[2])
const base = 'http://127.0.0.1:'
const target = base + port
const isolated = port === 24200 && process.env.ENJOY_CROSS_ROLE_MODE === 'micro'
const lab = isolated ? await import('./lab-live.mjs') : null
const run = randomUUID()
const out = isolated ? resolve('../EnjoyRent微服务改造/证据/06/roles', run) : resolve('.local/it-browser/cross-role-' + run)
const facts = {}, responses = [], unique = run.replaceAll('-', '').slice(0,12)
const servers = []
const input = createInterface({ input: process.stdin })
const commands = input[Symbol.asyncIterator]()
const evidence = { facts, responses, isolated, steps: [], checkpoints: [], screenshots: [], failures: [], apiResponses: 0, cancelledReads: [] }
const button = (p, name) => p.getByRole('button', { name, exact: typeof name === 'string' })
const link = (p, name) => p.getByRole('link', { name, exact: true })
const label = (p, name) => p.getByLabel(name, { exact: true })
const day = days => new Date(Date.now() + (24 * days + 8) * 3600000).toISOString().slice(0, 10)
let browser, admin, owner, creator, tenant, fixtures
let step = 'setup'
function phase(name) {
  step = name
  evidence.steps.push(name)
  console.log('CROSS_ROLE STEP', name)
}
async function checkpoint(name) {
  expect(evidence.failures).toEqual([])
  if (isolated) console.log('CROSS_ROLE IDS', JSON.stringify(facts))
  console.log('CROSS_ROLE CHECK', name)
  expect((await commands.next()).value).toBe(name)
  evidence.checkpoints.push(name)
}
async function start(project) {
  if (isolated) return project === 'frontend-user' ? lab.baseURL : lab.adminURL
  const build = process.env.ENJOY_CROSS_ROLE_BUILD_DIR
  const server = await preview({
    root: resolve(project),
    configFile: false,
    logLevel: 'error',
    build: { outDir: build ? resolve(build, project) : resolve(project, 'dist') },
    preview: {
      host: '127.0.0.1', port: 0,
      proxy: { '/api': target, '/ws': { target, ws: true } },
    },
  })
  servers.push(server)
  return base + server.httpServer.address().port
}
async function openPage(baseURL, role, width = 1440) {
  const page = await browser.newPage({
    baseURL, viewport: { width, height: width === 390 ? 844 : 900 },
    hasTouch: width === 390, locale: 'zh-CN', timezoneId: 'Asia/Shanghai',
  })
  page.setDefaultTimeout(10000)
  const failure = kind => evidence.failures.push({ role, step, kind })
  // 不保留控制台原文、查询参数、请求体、页面快照、认证信息或到场码。
  await page.exposeFunction('reportWindowError', () => failure('window.error'))
  await page.addInitScript(() => window.addEventListener('error', () => window.reportWindowError()))
  page.on('pageerror', () => failure('pageerror'))
  page.on('console', event => { if (event.type() === 'error') failure('console.error') })
  page.on('response', response => {
    const path = new URL(response.url()).pathname
    if (path.startsWith('/api/')) {
      evidence.apiResponses++
      responses.push({ step, role, path: path.replace(/[\da-f-]{24,}/gi, '{id}'),
        method: response.request().method(), status: response.status(), request: response.headers()['x-request-id'] })
    }
    if (response.status() >= 400) failure('HTTP ' + response.status() + ' ' + path)
  })
  page.on('requestfailed', request => {
    const path = new URL(request.url()).pathname
    if (request.failure()?.errorText === 'net::ERR_ABORTED' && request.method() === 'GET')
      evidence.cancelledReads.push({ role, step, path })
    else failure('network ' + request.method() + ' ' + path)
  })
  return page
}
async function photo(page, name) {
  await page.screenshot({
    path: resolve(out, name + '.png'), animations: 'disabled',
    mask: [page.locator('input[type=password], input[autocomplete=username], input[type=email], .ob-code, .ob-address, .user-name, .account-name, .review-materials img, [autocomplete=one-time-code], .identity-number, .profile-name')],
    maskColor: '#c8dbde',
  })
  evidence.screenshots.push(name + '.png')
}
async function responseData(page, path, method = 'GET') {
  const response = await page.waitForResponse(r =>
    new URL(r.url()).pathname === path && r.request().method() === method)
  expect(response.ok(), method + ' ' + path).toBe(true)
  const result = await response.json()
  expect(result.code).toBe(0)
  return result.data
}
async function api(page, path, action, method = 'POST') {
  const [data] = await Promise.all([responseData(page, path, method), action()])
  return data
}
const submit = (page, path, name, method) => api(page, path, () => button(page, name).click(), method)
async function navigate(page, url) {
  // 完成当前视图的后台读取后再切换页面，按真实用户节奏避免中断在途读取。
  await page.waitForLoadState('networkidle')
  await page.goto(url)
}
const visit = (page, route, path) => api(page, path, () => navigate(page, route), 'GET')
async function upload(page, field, file) {
  const interior = resolve('docs/designs/creator-workspace-assets/interior.jpg')
  const image = file === 'home' && existsSync(interior) ? interior : resolve(fixtures, file + '.png')
  const saved = await api(page, '/api/files', () => field.setInputFiles(image))
  expect(saved.id).toBeGreaterThan(0)
  await expect(button(page, '移除文件' + saved.id)).toBeAttached()
  return saved.id
}
async function previewProof(id) {
  const [result] = await Promise.all([
    admin.waitForResponse(r => new URL(r.url()).pathname === '/api/files/' + id + '/content'),
    button(admin, '查看材料 #' + id).click(),
  ])
  expect(result.status()).toBe(200)
  expect(result.headers()['cache-control']).toContain('no-store')
  const dialog = admin.getByRole('dialog')
  await expect(dialog).toBeVisible()
  await dialog.getByRole('img').evaluate(img => img.decode())
  await button(dialog, '关闭预览').click()
  await expect(dialog).toBeHidden()
}
async function createAccount(page, role, loginUrl = '/login') {
  const username = role + '_' + (isolated ? unique : randomBytes(6).toString('hex'))
  const password = 'Test!9' + randomBytes(14).toString('hex')
  const fillCredentials = async () => {
    await label(page, '用户名').fill(username)
    await label(page, '密码').fill(password)
  }
  await navigate(page, loginUrl)
  await button(page, '注册账号').click()
  await fillCredentials()
  if (isolated) {
    const email = username + '@example.invalid'
    await label(page, '邮箱').fill(email)
    const issued = await submit(page, '/api/auth/register/email-code', '发送验证码')
    expect(issued.expiresIn).toBe(300)
    await label(page, '邮箱验证码').fill(await lab.takeMail(page.request, email))
  }
  const saved = await submit(page, '/api/auth/register', '创建账号')
  facts[role] = saved.id
  await expect(page.getByRole('status')).toContainText('注册成功')
  return { id: saved.id, username, password }
}
async function register(page, role) {
  const { id, username, password } = await createAccount(page, role)
  await label(page, '用户名').fill(username)
  await label(page, '密码').fill(password)
  const { user } = await submit(page, '/api/auth/login', '登录')
  expect(user.id).toBe(id)
  expect(user.roles).toEqual(['TENANT'])
  await page.waitForURL(url => url.pathname === '/')
  return user.id
}
async function review(path, name, reason) {
  await label(admin, '审核说明').fill(reason)
  await submit(admin, '/api/admin/' + path + '/review', name)
  await expect(button(admin, name)).toHaveCount(0)
}
async function certifyAndPublish() {
  phase('owner_application')
  const address = '虚构验收小区十二幢一单元二〇一室' + (isolated ? unique : '')
  await navigate(owner, '/owner-application')
  await owner.locator('#legal-name').fill('虚构房东')
  const portrait = await upload(owner, owner.locator('#portrait'), 'portrait')
  const emblem = await upload(owner, owner.locator('#emblem'), 'emblem')
  const deed = await upload(owner, owner.locator('#evidence'), 'deed')
  await owner.locator('#cert-no').fill('虚构验收产权证号' + (isolated ? unique : ''))
  await owner.locator('#cert-address').fill(address)
  const application = await submit(owner, '/api/owner-applications', '提交认证申请')
  expect(application.status).toBe('PENDING')
  expect(application.firstHousing.status).toBe('PENDING')
  Object.assign(facts, { identity: application.id, housing: application.firstHousing.id })
  await expect(owner.getByText('材料已收到，请等待审核')).toBeVisible()

  phase('independent_identity_review')
  await link(admin, '身份与房源审核').click()
  await expect(admin.locator('.review-detail')).toContainText('虚构房东')
  await previewProof(portrait)
  await previewProof(emblem)
  await label(admin, '已核实的身份证号码').fill(isolated ? '000000' + String(facts.owner).padStart(12, '0') : '000000000000000001')
  await review('owner-applications/' + application.id, '通过身份审核', '已核对两份独立的虚构身份材料')
  const identity = await api(owner, '/api/me', () => button(owner, '刷新状态').click(), 'GET')
  expect(identity.roles).not.toContain('OWNER')
  await expect(owner.locator('.cert-state')).toContainText(/已通过.*审核中/s)
  await checkpoint('identity')

  phase('independent_ownership_review')
  await button(admin, '住房产权').click()
  await expect(admin.locator('.review-detail')).toContainText(address)
  await previewProof(deed)
  await review('housing-applications/' + application.firstHousing.id, '通过产权审核', '产权人与申请人、住房坐落一致')
  const verified = await api(owner, '/api/me', () => button(owner, '刷新状态').click(), 'GET')
  expect(verified.roles).toContain('OWNER')
  await link(owner, '发布已认证住房').click()

  phase('listing_submission')
  const title = '西湖区近地铁朝南两居整租' + (isolated ? ' ' + unique : '')
  await expect(owner.getByLabel('详细地址')).toHaveValue(address)
  await owner.getByLabel('房源标题').fill(title)
  for (const [field, text] of [['省份', '浙江省'], ['城市', '杭州市'], ['区县', '西湖区']])
    await label(owner, field).selectOption({ label: text })
  await owner.getByLabel('小区 / 社区').fill('虚构验收小区')
  await owner.getByLabel('房源介绍').fill('用于跨角色验收的虚构住房，客厅朝南，整套出租。')
  await owner.getByLabel('面积（m²）').fill('60')
  await owner.getByLabel('月租金（元）').fill('3000')
  const cover = await upload(owner, owner.getByLabel('上传房源照片（公开）'), 'home')
  const property = await submit(owner, '/api/owner/properties', '保存草稿')
  expect(property).toMatchObject({ status: 'DRAFT', published: false, ownershipFileId: deed, photoFileIds: [cover] })
  Object.assign(facts, { property: property.id, unit: property.units[0].id })
  const homePath = '/api/owner/properties/' + property.id
  await submit(owner, homePath + '/submit', '提交审核')
  await expect(owner.locator('.badge').filter({ hasText: '审核中' })).toBeVisible()
  phase('listing_review_and_publication')
  await button(admin, '房源资料').click()
  const selected = admin.locator('.review-detail')
  await expect(selected).toContainText(title)
  await expect(selected).toContainText(/3,?000/)
  await previewProof(deed)
  await review('properties/' + property.id, '通过此版本', '已核对住房产权、租金、照片及公开介绍')
  await owner.reload()
  await submit(owner, homePath + '/publication', '上架房源', 'PUT')
  await expect(link(owner, '公开页面')).toBeVisible()
  await photo(owner, '01-published')
  await checkpoint('published')
  return property
}
async function topUp() {
  phase('simulated_budget')
  await navigate(owner, '/owner/wallet')
  for (const [code, amountFen] of [['LARGE', 100000], ['MEDIUM', 50000]]) {
    if (code === 'MEDIUM') await button(owner, '进行下一次模拟充值').click()
    await owner.locator('input[name=topup-package][value=' + code + ']').check()
    const tx = await submit(owner, '/api/demo/wallet/top-ups', '模拟充值')
    expect(tx).toMatchObject({ amountFen, kind: 'SIMULATED_TOP_UP' })
    await expect(owner.getByRole('heading', { name: '模拟充值已确认' })).toBeVisible()
  }
  await expect(owner.locator('.wallet-page')).toContainText('¥1,500')
}
async function promote(property, ownerId, creatorId) {
  phase('creator_enrollment')
  const sample = '走进朝南的客厅'
  await navigate(creator, '/creator-application')
  await creator.getByRole('textbox', { name: '展示名称', exact: true }).fill('虚构看房笔记')
  await creator.locator('#c-bio').fill('关注通勤距离与客厅采光。')
  await button(creator, '现场写样稿').click()
  const writer = creator.getByRole('dialog', { name: '现场写样稿' })
  await writer.getByRole('textbox', { name: '标题', exact: true }).fill(sample)
  await writer.getByRole('textbox', { name: '样稿正文', exact: true }).fill(
    '早上九点拉开窗帘，阳光能照到客厅中间。下午三点再来，书桌附近依然明亮。沿小区门口的人行道走到地铁站，还要经过两个红绿灯。',
  )
  await button(writer, '保存并使用样稿').click()
  await label(creator, '同意推广规则').check()
  const application = await submit(creator, '/api/me/creator-enrollment', '提交申请')
  expect(application.status).toBe('PENDING')
  await expect(creator.getByText('申请已提交，待审核', { exact: true })).toBeVisible()
  await button(admin, '创作者申请').click()
  await expect(admin.locator('.review-materials')).toContainText(sample)
  await review('creator-applications/' + application.id, '通过创作者申请', '已核对原创样稿和本人同意推广规则的记录')
  await navigate(creator, '/creator-application')
  await creator.waitForURL(/\/creator\/cooperations$/)

  phase('creator_quote')
  await navigate(creator, '/creator/discover')
  await button(creator.getByRole('article', { name: property.title }), '申请合作').click()
  const offer = creator.getByRole('dialog', { name: '申请合作' })
  await offer.getByRole('radio').check()
  await label(offer, '到场奖励（元）').fill('20')
  await label(offer, '独立成交奖励（元）').fill('1000')
  await label(offer, '授权截止时间').fill(day(30) + 'T18:00')
  await expect(offer.locator('.cm-estimate')).toContainText('19.88')
  await expect(offer.locator('.cm-estimate')).toContainText('994.00')
  const quote = await submit(creator, '/api/cooperations', '提交合作申请')
  expect(quote).toMatchObject({
    status: 'PENDING', creatorUserId: creatorId, ownerUserId: ownerId,
    unitId: property.units[0].id, arrivalFen: 2000, dealFen: 100000,
  })
  await expect(link(creator.getByRole('dialog', { name: '申请已提交' }), '查看合作房源')).toBeVisible()

  phase('owner_grants_promotion')
  await navigate(owner, '/owner/cooperations?status=PENDING')
  await button(owner, new RegExp('报价 #' + quote.id)).click()
  await expect(owner.locator('.ow-quote-total')).toContainText('¥1,020.00')
  await photo(owner, '02-owner-quote')
  await button(owner, '接受报价').click()
  const decision = await submit(owner, '/api/cooperations/' + quote.id + '/decision', '确认授权')
  expect(decision).toMatchObject({ id: quote.id, status: 'ACTIVE' })
  await expect(owner.getByRole('dialog')).toHaveCount(0)

  phase('publish_promoted_post')
  await navigate(creator, '/creator/cooperations?status=ACTIVE')
  const publish = creator.locator('a[href="/creator/publish?cooperationId=' + quote.id + '"]')
  await expect(publish).toHaveAccessibleName('发布推广帖')
  await publish.click()
  await expect(label(creator, '关联推广房源')).toHaveValue(String(quote.id))
  await creator.getByRole('tab', { name: '发布文字' }).click()
  await label(creator, '帖子标题').fill('看房笔记：朝南客厅和地铁通勤')
  await label(creator, '分享内容').fill('客厅靠窗的位置很亮，步行去地铁站要经过两个红绿灯。此房源仅用于隔离验收。')
  const published = await submit(creator, '/api/creator/posts', '发布推广帖')
  expect(published).toMatchObject({ authorUserId: creatorId, status: 'PUBLIC', cooperationId: quote.id })
  await creator.waitForURL(url => url.pathname === '/creator/posts' && url.searchParams.get('published') === String(published.id))
  Object.assign(facts, { cooperation: quote.id, post: published.id })
  return published
}

async function bookAndArrive(property, post, ownerId, creatorId, tenantId) {
  phase('tenant_discovery_and_attribution')
  const discovery = await visit(tenant, '/find', '/api/discovery/posts')
  const matches = isolated ? discovery.items.filter(row => row.id === post.id) : discovery.items
  expect(matches).toHaveLength(1)
  const card = matches[0]
  expect(card).toMatchObject({
    id: post.id, cooperationId: post.cooperationId, cardActive: true,
    propertyId: property.id, unitId: property.units[0].id, monthlyRentFen: 300000,
  })
  const unitUrl = '/homes/' + property.id + '?unitId=' + card.unitId
  const propertyPath = '/api/properties/' + property.id
  const unitPath = propertyPath + '/units/' + card.unitId
  const [unit, availability, coupons, related] = await Promise.all([
    responseData(tenant, unitPath),
    responseData(tenant, propertyPath + '/availability'),
    responseData(tenant, propertyPath + '/coupons'),
    responseData(tenant, unitPath + '/posts'),
    api(tenant, '/api/posts/' + post.id + '/touch', () =>
      tenant.locator('a.find-unit-open[href="' + unitUrl + '"]').tap()),
  ])
  expect(unit).toMatchObject({ propertyId: property.id, unit: { id: card.unitId, monthlyRentFen: 300000 } })
  expect(unit).not.toHaveProperty('ownershipFileId')
  expect(unit).not.toHaveProperty('address')
  expect(availability).toMatchObject([{ unitId: card.unitId, status: 'AVAILABLE' }])
  expect(coupons).toEqual([])
  expect(related.items).toMatchObject([{ id: post.id, title: post.title }])
  await expect(tenant.locator('.unit-post-list')).toContainText(post.title)
  const cover = tenant.locator('.unit-photo-open img')
  await expect(cover).toHaveAttribute('data-file-id', String(property.photoFileIds[0]))
  await cover.evaluate(img => img.decode())
  await photo(tenant, '03-unit-detail')
  await link(tenant, '预约整套看房').tap()

  phase('tenant_booking')
  await expect(tenant.locator('.ob-unit-fixed')).toContainText(card.unitName)
  await tenant.getByLabel('希望看房日期').fill(day(3))
  await label(tenant, '希望看房时间').fill('15:20')
  await photo(tenant, '03-booking')
  const request = await submit(tenant, '/api/bookings', '提交预约')
  expect(request).toMatchObject({
    unitId: card.unitId, ownerUserId: ownerId, tenantUserId: tenantId,
    status: 'REQUESTED', paymentStatus: 'NONE', depositFen: 5000,
    source: { creatorUserId: creatorId, postId: post.id, cooperationId: post.cooperationId, arrivalFen: 2000, dealFen: 100000 },
  })
  facts.booking = request.id
  const path = '/api/bookings/' + request.id
  const reception = '/owner/bookings?id=' + request.id
  const order = '/orders?kind=bookings&id=' + request.id
  phase('reserve_arrival_reward')
  await navigate(owner, reception)
  await button(owner, '核对并接受预约').click()
  await label(owner, '接待确认依据').fill('已确认本次演示接待时段可用，并核对到场奖励预留。')
  const accepted = await submit(owner, path + '/accept', /^接受并预留/)
  expect(accepted).toMatchObject({ id: request.id, status: 'ACCEPTED', source: request.source })
  expect(Date.parse(accepted.paymentDeadline)).toBeGreaterThan(Date.now())
  await expect(owner.getByText('已接受预约，等待租客付款')).toBeVisible()
  await checkpoint('accepted')

  phase('tenant_simulated_payment')
  await navigate(tenant, order)
  await button(tenant, '支付预约款').tap()
  await expect(tenant.locator('.ob-amount')).toContainText('50.00')
  const paid = await submit(tenant, '/api/demo/bookings/' + request.id + '/pay', /^确认模拟支付/)
  expect(paid).toMatchObject({ id: request.id, status: 'PAID', paymentStatus: 'PAID', depositFen: 5000 })
  await checkpoint('paid')

  phase('one_time_arrival_code')
  await navigate(tenant, order)
  const issued = await submit(tenant, path + '/arrival-code', '出示到场码')
  const groups = tenant.locator('.ob-code b')
  await expect(groups).toHaveCount(8)
  const presented = (await groups.allTextContents()).join('')
  expect(/^[0-9a-f]{32}$/.test(presented) && presented === issued.code).toBe(true)
  await navigate(owner, reception)
  // 已付款预约的深链进入接待台后会直接展开核验表单。
  await expect(button(owner, '核验到场')).toBeVisible()
  await label(owner, '租客到场码').fill(presented)
  const arrived = await submit(owner, path + '/verify', '核验到场')
  expect(arrived).toMatchObject({ id: request.id, status: 'ARRIVED', paymentStatus: 'PAID' })
  await expect(owner.getByText('已核验到场', { exact: true })).toBeVisible()
  await checkpoint('arrived')
  return arrived
}

async function confirmOffline(arrived) {
  phase('start_offline_intent')
  await button(owner, '发起线下成交意向').click()
  const dialog = owner.getByRole('dialog', { name: '核对线下成交意向' })
  await expect(dialog).toContainText('预约 #' + arrived.id)
  await expect(dialog).toContainText('¥1,000')
  await expect(button(dialog, '确认发起')).toBeDisabled()
  await label(dialog, '发起依据').fill('双方已商定租赁条件，计划今日办理线下签约并核对首租。')
  await photo(owner, '04-offline-confirmation')
  const intent = await submit(owner, '/api/bookings/' + arrived.id + '/intent', '确认发起')
  expect(intent).toMatchObject({
    status: 'DRAFT', bookingId: arrived.id, unitId: arrived.unitId, source: arrived.source,
    ownerConfirmed: false, tenantConfirmed: false, contractId: null,
  })
  await owner.waitForURL(url => url.pathname === '/owner/bookings' &&
    url.searchParams.get('tab') === 'intents' && url.searchParams.get('id') === String(intent.id))
  facts.intent = intent.id
  await checkpoint('draft')
  const path = '/api/intents/' + intent.id + '/confirm'
  phase('owner_proof')
  await button(owner, '确认签约与首租凭证').click()
  await label(owner, '已完成线下签约').check()
  await label(owner, '首笔租金已完成线下支付').check()
  const ownerFile = await upload(owner, owner.getByLabel('本人合同 / 首租凭证（私有）'), 'owner-proof')
  const first = await submit(owner, path, '提交本人确认')
  expect(first).toMatchObject({
    status: 'DRAFT', ownerConfirmed: true, tenantConfirmed: false, ownerEvidence: [ownerFile],
  })
  await expect(owner.getByRole('heading', { name: '成交意向 #' + intent.id + ' · 待租客确认' })).toBeVisible()

  phase('tenant_proof')
  await navigate(tenant, '/orders?kind=intents&id=' + intent.id)
  await expect(tenant.locator('.oi-detail')).toContainText('未提交凭证')
  await expect(button(tenant, '查看材料 #' + ownerFile)).toHaveCount(0)
  await button(tenant, '提交成交凭证').tap()
  await label(tenant, '已完成线下签约').check()
  await label(tenant, '已支付首笔租金').check()
  await expect(button(tenant, '提交本人确认')).toBeDisabled()
  const tenantFile = await upload(tenant, tenant.locator('#oi-evidence-files'), 'tenant-proof')
  expect(tenantFile).not.toBe(ownerFile)
  const second = await submit(tenant, path, '提交本人确认')
  expect(second).toMatchObject({
    id: intent.id, status: 'REVIEW', ownerConfirmed: true, tenantConfirmed: true,
    ownerEvidence: [], tenantEvidence: [tenantFile],
  })
  await expect(tenant.locator('.oi-detail')).toContainText('已确认')
  await checkpoint('review')

  phase('admin_reviews_both_proofs')
  // Reused environments can contain other pending decisions. Filter through the real admin deep link.
  const scope = isolated ? '&id=' + intent.id : ''
  const queue = await visit(admin, '/bookings?tab=intents&status=REVIEW' + scope, '/api/admin/intents')
  expect(queue.total).toBe(1)
  expect(queue.items).toHaveLength(1)
  expect(queue.items[0]).toMatchObject({
    id: intent.id, bookingId: arrived.id, ownerEvidence: [ownerFile], tenantEvidence: [tenantFile],
  })
  await previewProof(ownerFile)
  await previewProof(tenantFile)
  await admin.getByText('办理意向 #' + intent.id, { exact: true }).click()
  await admin.getByLabel(/意向 #\d+ 核查依据/).fill('已分开核对租客及房东上传的签约、首租凭证与本次预约。')
  await photo(admin, '05-intent-review')
  const approved = await submit(admin, '/api/admin/intents/' + intent.id + '/review', '审核成交通过')
  expect(approved).toMatchObject({ id: intent.id, status: 'ACTIVE' })
  await expect(admin.getByText(/已办理 · 审核成交通过/)).toBeVisible()
  await expect(admin.getByText('没有符合条件的意向记录。')).toBeVisible()
  return approved
}

async function rewardRows(bookingId, settled) {
  const data = await visit(creator, '/creator/rewards', '/api/creator/rewards')
  expect(data.summary).toMatchObject({
    waitingNetFen: settled ? 0 : 101388, settledNetFen: settled ? 101388 : 0, disputedNetFen: 0,
  })
  expect(data.rewards.items).toHaveLength(2)
  const rows = creator.locator('.cm-rewards-table tbody tr')
  await expect(rows).toHaveCount(2)
  for (const [kind, text, grossFen, feeFen, netFen] of [
    ['ARRIVAL_REWARD', '到场奖励', 2000, 12, 1988],
    ['DEAL_REWARD', '独立成交', 100000, 600, 99400],
  ]) {
    const entry = data.rewards.items.find(row => row.kind === kind)
    expect(entry).toMatchObject({ bookingId, grossFen, feeFen, netFen, status: settled ? 'SETTLED' : 'WAITING' })
    const row = rows.filter({ hasText: text })
    await expect(row.locator('.cm-status')).toHaveText(settled ? '已结算' : '异议期')
    await expect(row.locator('.cm-net')).toHaveText('¥' + (netFen / 100).toFixed(2))
    await expect(row.locator('[data-label=服务费]')).toHaveText('¥' + (feeFen / 100).toFixed(2))
  }
  await photo(creator, settled ? '07-settled-rewards' : '06-pending-rewards')
  return data.rewards.items
}

async function tenantRewards(bookingId, creatorRows, settled) {
  phase(settled ? 'tenant_settled_rewards' : 'tenant_waiting_rewards')
  await navigate(tenant, '/orders?kind=bookings&id=' + bookingId)
  await expect(tenant.locator('.ob-detail-footer')).toContainText('预约款已抵首租')
  const rewards = await submit(tenant, '/api/bookings/' + bookingId + '/rewards', '查看推荐奖励', 'GET')
  const modal = tenant.getByRole('dialog', { name: '本次预约的推荐奖励' })
  await expect(modal).toContainText('预约 #' + bookingId)
  await expect(modal.getByRole('article')).toHaveCount(2)
  expect(rewards).toHaveLength(2)
  for (const { id, kind, status, eligibleAt, version } of creatorRows) {
    const item = rewards.find(row => row.id === id)
    // 租客只得到状态和办理所需字段，不得混入创作者账目、身份或他人填写的核查说明。
    expect(item).toEqual({ id, bookingId, kind, status, eligibleAt, version, reversed: false })
    expect(Number.isSafeInteger(version) && version >= 0).toBe(true)
    const title = kind === 'ARRIVAL_REWARD' ? '到场奖励' : '成交奖励'
    const article = modal.getByRole('article', { name: title + ' #' + id })
    await expect(article).toContainText(settled ? '已模拟结算' : '异议期')
    const dispute = button(article, '对' + title + '提出异议')
    if (settled) {
      await expect(dispute).toHaveCount(0)
      if (isolated) {
        await button(article, '对' + title + '提交投诉').tap()
        const complaint = tenant.getByRole('dialog', { name: '投诉推荐奖励', exact: true })
        await expect(complaint.locator('.case-target')).toContainText('推荐奖励 #' + id)
        await button(complaint, '关闭').click()
        await expect(complaint).toHaveCount(0)
      } else await expect(link(article, '对' + title + '提交投诉')).toHaveAttribute(
        'href', '/reports?subjectType=REWARD&subjectId=' + id,
      )
    } else {
      await expect(dispute).toBeEnabled()
      await expect(article.locator('time')).toHaveAttribute('datetime', eligibleAt)
    }
  }
  await photo(tenant, settled ? '07-tenant-settled' : '06-tenant-waiting')
  await button(modal, '关闭').tap()
  await expect(modal).toBeHidden()
}
async function adminRewards(bookingId, creatorRows, settled) {
  phase(settled ? 'admin_settled_rewards' : 'admin_waiting_rewards')
  const state = settled ? 'SETTLED' : 'WAITING'
  const queue = await visit(admin, '/bookings?tab=rewards&status=' + state, '/api/admin/rewards')
  expect(isolated ? queue.items.filter(r => r.bookingId === bookingId) : queue.items).toHaveLength(2)
  for (const { id, kind, version, grossFen, feeFen, netFen } of creatorRows) {
    expect(queue.items.find(row => row.id === id)).toMatchObject({
      id, bookingId, kind, version, grossFen, feeFen, netFen, status: state, reversed: false,
    })
    const title = kind === 'ARRIVAL_REWARD' ? '到场奖励' : '成交奖励'
    const row = admin.locator('article.case-body').filter({ hasText: title + ' #' + id })
    await expect(row.locator('.badge')).toHaveText(settled ? '已模拟结算' : '异议期')
    await expect(row).toContainText('预约 #' + bookingId)
  }
}
async function disputeArrival(bookingId, pending) {
  phase('tenant_disputes_arrival_only')
  const arrival = pending.find(row => row.kind === 'ARRIVAL_REWARD')
  const deal = pending.find(row => row.kind === 'DEAL_REWARD')
  const path = '/api/bookings/' + bookingId + '/rewards'
  await submit(tenant, path, '查看推荐奖励', 'GET')
  const modal = tenant.getByRole('dialog', { name: '本次预约的推荐奖励' })
  await button(modal, '对到场奖励提出异议').tap()
  await expect(button(modal, '确认提交异议')).toBeDisabled()
  const reason = '请核验本次到场奖励是否满足同一产权人去重规则。'
  await label(modal, '异议依据').fill(reason)
  const [fresh] = await Promise.all([
    responseData(tenant, path),
    submit(tenant, '/api/rewards/' + arrival.id + '/dispute', '确认提交异议'),
  ])
  const frozen = fresh.find(item => item.id === arrival.id)
  expect(frozen.status).toBe('DISPUTED')
  expect(frozen.version).toBeGreaterThan(arrival.version)
  expect(fresh.find(item => item.id === deal.id)).toMatchObject({ version: deal.version, status: 'WAITING' })
  await expect(modal).toContainText('结算已暂停')
  await expect(button(modal, '对成交奖励提出异议')).toBeEnabled()
  await photo(tenant, '06-tenant-disputed')
  await button(modal, '关闭').tap()
  await checkpoint('disputed')

  phase('admin_reviews_single_dispute')
  const queue = await visit(admin, '/bookings?tab=rewards&status=DISPUTED', '/api/admin/rewards')
  const disputed = isolated ? queue.items.filter(r => r.bookingId === bookingId) : queue.items
  expect(disputed).toHaveLength(1)
  expect(disputed[0]).toMatchObject({
    id: arrival.id, bookingId, reason, status: 'DISPUTED', version: frozen.version, reviewBlocked: false,
  })
  const row = admin.locator('article.case-body').filter({ hasText: '到场奖励 #' + arrival.id })
  await row.getByText('办理奖励 #' + arrival.id, { exact: true }).click()
  await row.getByLabel('核查依据', { exact: false }).fill('原始记录及到场时间已核实，窗口内仅有一笔到场奖励。')
  await photo(admin, '06-admin-dispute')
  const [after] = await Promise.all([
    responseData(admin, '/api/admin/rewards'),
    submit(admin, '/api/admin/rewards/' + arrival.id + '/review', '核查通过，重开异议期'),
  ])
  expect(isolated ? after.items.filter(r => r.bookingId === bookingId) : after.items).toHaveLength(0)
  await expect(admin.getByRole('status')).toContainText('核查通过，重开异议期')
  phase('tenant_rechecks_new_window')
  const current = await submit(tenant, path, '查看推荐奖励', 'GET')
  const reset = current.find(item => item.id === arrival.id)
  expect(reset.status).toBe('WAITING')
  expect(reset.version).toBeGreaterThan(frozen.version)
  expect(Date.parse(reset.eligibleAt)).toBeGreaterThan(Date.parse(arrival.eligibleAt))
  expect(current.find(item => item.id === deal.id)).toMatchObject({ version: deal.version, status: 'WAITING' })
  await expect(button(modal, '对到场奖励提出异议')).toBeEnabled()
  await button(modal, '关闭').tap()
  return reset.version
}
async function reconcile(arrived, ownerId, creatorId) {
  phase('rent_credit')
  const deposits = await visit(tenant, '/service?tab=deposits', isolated ? '/api/me/transactions' : '/api/me/deposit-transactions')
  if (isolated) {
    expect(deposits.items.map(row => [row.origin, row.amountFen])).toEqual([['DEPOSIT',0],['DEPOSIT',-5000]])
    expect(deposits.netFen).toBe(-5000)
  }
  expect(deposits.items.map(row => [row.bookingId, row.kind, isolated ? row.grossFen : row.amountFen])).toEqual([
    [arrived.id, 'RENT_CREDIT', 5000], [arrived.id, 'PAY', 5000],
  ])
  await expect(tenant.locator('main')).toContainText(isolated ? '预约款抵租' : '抵首笔租金')
  await expect(tenant.locator('main')).toContainText(isolated ? '支付预约款' : '模拟付款')
  await photo(tenant, '06-rent-credit')
  phase('before_settlement')
  const pending = await rewardRows(arrived.id, false)
  await tenantRewards(arrived.id, pending, false)
  await adminRewards(arrived.id, pending, false)
  const reopened = await disputeArrival(arrived.id, pending)
  const before = await visit(owner, '/owner/wallet', '/api/wallet')
  expect(before).toMatchObject({ availableFen: 48000, frozenFen: 102000 })
  await expect(owner.locator('.wallet-balances')).toContainText('¥1,020')
  await checkpoint('settle')

  phase('after_settlement')
  const settled = await rewardRows(arrived.id, true)
  expect(settled.find(row => row.kind === 'ARRIVAL_REWARD').version).toBeGreaterThan(reopened)
  for (const waiting of pending)
    expect(settled.find(row => row.id === waiting.id).version).toBeGreaterThan(waiting.version)
  await tenantRewards(arrived.id, settled, true)
  await adminRewards(arrived.id, settled, true)
  await link(creator, '查看我的资金').click()
  await expect(creator.locator('.cm-balance-number')).toContainText('1,013.88')
  await expect(creator.locator('.cm-wallet-table tbody tr')).toHaveCount(2)
  const after = await visit(owner, '/owner/wallet', '/api/wallet')
  expect(after).toMatchObject({ availableFen: 48000, frozenFen: 0 })
  await expect(owner.locator('.wallet-balances strong')).toHaveText(['¥480', '¥0', '¥480'])

  phase('admin_ledger')
  await navigate(admin, '/wallet')
  for (const [id, availableFen, count] of [[ownerId, 48000, 8], [creatorId, 101388, 2]]) {
    await label(admin, '用户ID').fill(String(id))
    const txPath = '/api/admin/wallet/' + id + '/transactions'
    const [list, audit] = await Promise.all([
      responseData(admin, txPath),
      submit(admin, '/api/admin/wallet/reconciliation/' + id, '核对账户', 'GET'),
    ])
    expect(audit).toMatchObject({
      userId: id, consistent: true, account: { availableFen, frozenFen: 0 },
      ledgerAvailableFen: availableFen, ledgerFrozenFen: 0, reservedFen: 0,
      globalAccountNetFen: 0, unbalancedTransactions: 0, mismatchedAccounts: 0,
    })
    expect(list.items).toHaveLength(count)
    const sum = bucket => list.items.flatMap(tx => tx.entries)
      .filter(entry => entry.bucket === bucket).reduce((total, entry) => total + entry.deltaFen, 0)
    expect(sum('AVAILABLE')).toBe(availableFen)
    expect(sum('FROZEN')).toBe(0)
    const role = id === ownerId ? 'owner' : 'creator'
    evidence[role] = {
      availableFen: audit.account.availableFen, frozenFen: audit.account.frozenFen,
      ledgerAvailableFen: sum('AVAILABLE'), ledgerFrozenFen: sum('FROZEN'), transactions: list.items.length,
      unbalancedTransactions: audit.unbalancedTransactions, globalAccountNetFen: audit.globalAccountNetFen,
    }
    await expect(admin.getByText('账本核对一致')).toBeVisible()
    const rows = admin.locator('.ledger-row')
    await expect(rows).toHaveCount(count)
    await expect(rows.filter({ hasText: '创作者奖励结算' })).toHaveCount(2)
    await expect(rows.filter({ hasText: '逐笔平台服务费' })).toHaveCount(id === ownerId ? 2 : 0)
    await rows.first().locator('summary').click()
    await expect(rows.first()).toContainText('业务编号')
    await photo(admin, id === ownerId ? '08-owner-ledger' : '09-creator-ledger')
  }
  await Promise.all([owner, creator, tenant, admin].map(page => page.waitForLoadState('networkidle')))
  expect(evidence.cancelledReads).toEqual([])
  await checkpoint('complete')
  if (isolated) await reverseDeal(arrived.id, settled)
}

async function reverseDeal(bookingId, settled) {
  phase('tenant_cases_deal')
  const deal = settled.find(row => row.kind === 'DEAL_REWARD')
  const arrival = settled.find(row => row.kind === 'ARRIVAL_REWARD')
  const path = '/api/bookings/' + bookingId + '/rewards'
  const modal = tenant.getByRole('dialog', { name: '本次预约的推荐奖励' })
  await submit(tenant, path, '查看推荐奖励', 'GET')
  await button(modal, '对成交奖励提交投诉').tap()
  const form = tenant.locator('.case-form')
  await expect(form.locator('.case-target')).toContainText('推荐奖励 #' + deal.id)
  await form.locator('textarea').fill('隔离样本核查。请重新确认成交奖励归属，保留独立的到场奖励。')
  const request = await api(tenant, '/api/support-cases', () => button(form, '提交投诉').tap())
  expect(request).toMatchObject({ subjectType: 'REWARD', subjectId: deal.id, reporterUserId: facts.tenant, status: 'OPEN' })
  facts.reward = deal.id
  facts.appeal = request.id
  await tenant.getByText('查看处理进度').tap()
  await expect(tenant.locator('.case-receipts details[open]')).toContainText('待核查')
  await photo(tenant, '10-appeal')

  phase('admin_resolves_deal_case')
  await navigate(admin, '/service?tab=cases&id=' + request.id)
  const ticket = admin.locator('article.record-row').filter({ hasText: '工单 #' + request.id })
  const decision = '隔离样本已核实成交资格有误，整笔冲正成交奖励。到场奖励保持有效。'
  await ticket.locator('textarea').fill(decision)
  await api(admin, '/api/admin/support-cases/' + request.id + '/resolve', () => button(ticket, '结案并通知').click())
  await expect(admin.getByText('已向提交人发送通知', { exact: false })).toBeVisible()
  await navigate(tenant, '/reports?id=' + request.id)
  await expect(tenant.locator('.case-receipts details[open]')).toContainText(decision)

  phase('admin_reverses_deal_only')
  const queue = await visit(admin, '/bookings?tab=rewards&id=' + deal.id + '&status=SETTLED', '/api/admin/rewards')
  expect(queue.items.find(r => r.id === deal.id)).toMatchObject({ bookingId, status: 'SETTLED', reversed: false, reviewBlocked: false })
  const row = admin.locator('article.case-body').filter({ hasText: '成交奖励 #' + deal.id })
  await row.getByText('办理奖励 #' + deal.id, { exact: true }).click()
  await row.getByLabel('核查依据', { exact: false }).fill(decision)
  await api(admin, '/api/admin/rewards/' + deal.id + '/reverse', () => button(row, '结案后整笔冲正').click())
  await expect(row.locator('.badge')).toHaveText('已冲正')
  await expect(row).toContainText('原结算记录保留')
  await expect(button(row, '结案后整笔冲正')).toHaveCount(0)
  await photo(admin, '11-admin-reversal')
  phase('tenant_confirms_reversal')
  await navigate(tenant, '/orders?kind=bookings&id=' + bookingId)
  const now = await submit(tenant, path, '查看推荐奖励', 'GET')
  expect(now).toHaveLength(2)
  expect(now.find(x => x.id === arrival.id)).toMatchObject({ reversed: false, version: arrival.version, status: 'SETTLED' })
  const updated = now.find(x => x.id === deal.id)
  expect(updated).toMatchObject({ reversed: true, status: 'SETTLED' })
  expect(updated).not.toHaveProperty('grossFen')
  await expect(modal.getByRole('article', { name: '成交奖励 #' + deal.id })).toContainText('已冲正')
  await expect(modal.getByRole('article', { name: '到场奖励 #' + arrival.id })).toContainText('已模拟结算')
  await photo(tenant, '12-tenant-reversal')

  phase('reversal_statement_both_sides')
  evidence.reversal = {}
  for (const [role, page, amount, count] of [['owner', owner, 148000, 2], ['creator', creator, 1988, 1]]) {
    let data = await visit(page, '/me/transactions?origin=WALLET', '/api/me/transactions')
    const reverse = () => data.items.filter(r => r.kind === 'REVERSAL')
    await expect.poll(async () => {
      if (reverse().length !== count)
        data = await api(page, '/api/me/transactions', () => page.locator('.statement-refresh').click(), 'GET')
      return reverse().length
    }, {timeout: 15000}).toBe(count)
    expect(data.netFen).toBe(amount)
    for (const entry of reverse()) {
      expect(entry.original).toBe(entry.reference.replace('REVERSE_', 'REWARD_'))
      expect(['REWARD_' + deal.id + '_NET', 'REWARD_' + deal.id + '_FEE']).toContain(entry.original)
      expect(data.items.find(r => r.reference === entry.original)?.amountFen).toBe(-entry.amountFen)
    }
    const reversedRows = page.locator('.statement-item').filter({ hasText: '推广奖励冲正' })
    await expect(reversedRows).toHaveCount(count)
    await reversedRows.first().click()
    const detail = page.locator('.statement-detail')
    await expect(detail).toContainText(reverse()[0].reference)
    await expect(detail).toContainText(reverse()[0].original)
    await photo(page, '13-reversed-' + role)
    evidence.reversal[role] = { netFen: data.netFen, reversals: count, originalAvailable: true }
  }
  await Promise.all([owner, creator, tenant, admin].map(page => page.waitForLoadState('networkidle')))
  expect(evidence.cancelledReads).toEqual([])
  await checkpoint('reversed')
}

try {
  if (!Number.isInteger(port) || port < 1024 || port > 65535 || [8088, 18088].includes(port))
    throw new Error('由 Java 隔离用例分配后端端口')
  await mkdir(out, { recursive: true })
  console.log('CROSS_ROLE RUN', run)
  const config = JSON.parse((await commands.next()).value)
  fixtures = config.fixtures
  const userBase = await start('frontend-user')
  const adminBase = await start('frontend-admin')
  browser = await chromium.launch({ channel: process.platform === 'win32' ? 'msedge' : undefined })
  admin = await openPage(adminBase, 'admin')
  owner = await openPage(userBase, 'owner')
  creator = await openPage(userBase, 'creator')
  tenant = await openPage(userBase, 'tenant', 390)
  admin.on('dialog', dialog => dialog.type() === 'confirm' ? dialog.accept() : dialog.dismiss())
  if (isolated) await lab.verifyEnvironment(admin.request)
  phase('admin_registration')
  const staff = await createAccount(admin, 'admin', userBase + '/login')
  await checkpoint('admin')
  phase('admin_login')
  await navigate(admin, '/overview')
  await label(admin, '用户名').fill(staff.username)
  await label(admin, '密码').fill(staff.password)
  const { user } = await submit(admin, '/api/auth/login', '登录管理端')
  expect(user.id).toBe(staff.id)
  expect(user.roles).toContain('ADMIN')
  await expect(admin.getByRole('heading', { name: '业务概览', exact: true })).toBeVisible()

  phase('owner_registration')
  const ownerId = await register(owner, 'owner')
  const property = await certifyAndPublish()
  await topUp()
  phase('creator_registration')
  const creatorId = await register(creator, 'creator')
  const post = await promote(property, ownerId, creatorId)
  phase('tenant_registration')
  const tenantId = await register(tenant, 'tenant')
  expect(new Set([tenantId, creatorId, ownerId, staff.id]).size).toBe(4)
  const arrived = await bookAndArrive(property, post, ownerId, creatorId, tenantId)
  await confirmOffline(arrived)
  await reconcile(arrived, ownerId, creatorId)
  expect(evidence.failures).toEqual([])
  evidence.passed = true
} catch (error) {
  if (isolated && browser) {
    const role = step.includes('admin') || step.includes('review') ? admin : step.includes('creator') || step === 'publish_promoted_post' ? creator : step.includes('tenant') ? tenant : owner
    if (role && !step.includes('registration') && !step.includes('proof') && !step.includes('identity') && !step.includes('application'))
      await photo(role, 'failed').catch(() => {})
  }
  evidence.failedAt = step
  evidence.kind = error.name
  evidence.line = error.stack?.match(/cross-role-browser-live\.mjs:(\d+)/g)?.map(item => item.split(':').at(-1))
  console.log('CROSS_ROLE FAILED', step, error.name, 'lines', evidence.line?.join(','), JSON.stringify(evidence.failures))
  process.exitCode = 1
} finally {
  await browser?.close()
  for (const server of servers.reverse()) await server.close()
  input.close()
  await writeFile(resolve(out, 'summary.json'), JSON.stringify(evidence, null, 2))
  console.log('CROSS_ROLE FINISHED', evidence.steps.length, 'steps', evidence.apiResponses,
    'API responses', evidence.failures.length, 'errors')
}
