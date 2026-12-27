/** Exercise real administrative decisions against the isolated test gateway only. */
import { chromium } from 'playwright'
import { expect } from '@playwright/test'
import { mkdirSync, writeFileSync } from 'node:fs'
import { randomBytes, randomUUID } from 'node:crypto'
import { resolve } from 'node:path'
import { adminURL, baseURL, backend as api, checkIsolation, demoPassword, issuer, register, shield, evidenceRoot } from '../../frontend-user/e2e/lab-live.mjs'

const stamp = randomBytes(6).toString('hex')
const dir = resolve(evidenceRoot, 'admin-actions', stamp) + '/'
const checks = [],
  errors = [],
  sessions = [],
  network = []
const summary = { checks, errors, network }
let browser,
  phase = 'start',
  administrator,
  author,
  reporter,
  postId,
  caseId
const title = '窗边的看房记录 ' + stamp
const reason = '隔离验收，已核查该帖的房源描述和实际情况不一致。'
const resolution = '已核对举报证据，相关帖子已隐藏，感谢提供信息。'
const identity = (name) => ({
  username: name + '_' + stamp,
  password: randomBytes(16).toString('hex') + 'C9!',
})
const authorLogin = identity('writer'),
  reporterLogin = identity('reader')
mkdirSync(dir, { recursive: true })
function check(condition, label) {
  if (!condition) throw new Error(label)
  checks.push(label)
}
async function call(session, path, data, method, expected) {
  const headers = {}
  if (session) headers.Authorization = 'Bearer ' + session.accessToken
  if (data) headers['Content-Type'] = 'application/json'
  const response = await fetch(api + path, {
    method: method || (data ? 'POST' : 'GET'),
    headers, redirect: 'error', signal: AbortSignal.timeout(15000),
    body: data ? JSON.stringify(data) : undefined,
  })
  network.push({phase, path: path.split('?')[0], status: response.status, request: response.headers.get('x-request-id')})
  if (expected !== undefined) {
    check([expected].flat().includes(response.status), path + ' 返回 ' + response.status)
    return
  }
  if (!response.ok) throw new Error('HTTP ' + response.status + ' ' + path)
  const json = await response.json()
  if (json.code !== 0) throw new Error('业务失败 ' + path)
  return json.data
}
async function login(data) {
  const token = await call(null, '/api/auth/login', data)
  sessions.push(token)
  return token
}
// 只使用本次注册的租客。预约收到回执即由本人按原版本取消，不接单或付款。
async function checkRoomBookings(page, tenant) {
  const list = await call(null, '/api/properties?rentalMode=ROOM&size=12')
  const home = list.items.find(
    (item) =>
      item.rentalMode === 'ROOM' &&
      ['听雨西庭', '栖岸新里'].includes(item.community) &&
      item.units.length === 2,
  )
  check(
    home &&
      new Set(home.units.map((u) => u.id)).size === 2 &&
      new Set(home.units.map((u) => u.name.trim()).filter(Boolean)).size === 2,
    '同一演示房源有两个独立房间',
  )
  const rows = []
  for (const unit of home.units) {
    const created = await call(tenant, '/api/bookings', {
      unitId: unit.id,
      startsAt: new Date(Date.now() + (48 + rows.length) * 3600000).toISOString(),
      requestId: randomUUID(),
    })
    const cancelled = await call(tenant, '/api/bookings/' + created.id + '/cancel', {
      version: created.version,
      reason: '隔离验收，核对分间预约后由本人取消',
    })
    check(
      created.status === 'REQUESTED' &&
        created.tenantUserId === tenant.user.id &&
        created.propertyId === home.id &&
        created.unitId === unit.id &&
        created.unitName === unit.name &&
        cancelled.id === created.id &&
        cancelled.status === 'CANCELLED' &&
        cancelled.paymentStatus === 'NONE' &&
        !cancelled.paymentDeadline &&
        !cancelled.arrivalReservationId,
      '分间预约快照匹配，接单前取消，无预约款或预留',
    )
    rows.push({
      id: created.id,
      propertyId: home.id,
      unitId: unit.id,
      status: cancelled.status,
      payment: cancelled.paymentStatus,
    })
  }
  summary.roomBookings = rows
  await page.goto('/bookings?status=CANCELLED')
  for (const width of [320, 390]) {
    await page.setViewportSize({ width, height: 920 })
    for (const [i, row] of rows.entries()) {
      const record = page
        .locator('.booking-record')
        .filter({ has: page.getByText('预约 #' + row.id, { exact: true }) })
      await expect(record).toHaveCount(1)
      await expect(record.locator('.booking-title')).toHaveText(home.title)
      await expect(record.locator('.booking-unit')).toHaveText(home.units[i].name)
      await expect(record.getByText('单元 #' + row.unitId, { exact: true })).toBeVisible()
      await expect(record.locator('.badge')).toHaveText('已取消')
    }
    check(
      await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth),
      '两间房的预约编号、名称和状态对应 ' + width,
    )
    await page.locator('.booking-list').evaluate((list) => {
      window.scrollTo(0, window.scrollY + list.getBoundingClientRect().top - 76)
    })
    await page.screenshot({ path: dir + 'rooms-' + width + '.png', ...shield(page) })
  }
  console.log('ADMIN_ROOMS bookings 2 cancelled 2 unpaid 2 widths 320 390')
}
async function open(origin, credentials, isAdmin = false) {
  const page = await browser.newPage({
    baseURL: origin,
    viewport: { width: isAdmin ? 1440 : 390, height: 900 },
  })
  page.setDefaultTimeout(12000)
  page.on('pageerror', (e) => errors.push([phase, 'page', e.name]))
  page.on('console', (m) => {
    if (['error', 'warning'].includes(m.type())) errors.push([phase, 'console', m.type()])
  })
  page.on('response', (r) => {
    const path = new URL(r.url()).pathname
    if (path.startsWith('/api/')) network.push({phase, path, status: r.status(), browser: true, request: r.headers()['x-request-id']})
    if (r.status() >= 400) errors.push([phase, new URL(r.url()).pathname, r.status()])
  })
  page.on('requestfailed', (r) => {
    if (!r.failure()?.errorText.includes('ERR_ABORTED'))
      errors.push([phase, 'network', new URL(r.url()).pathname])
  })
  await page.goto('/login')
  await page.getByLabel('用户名', { exact: true }).fill(credentials.username)
  await page
    .getByLabel('密码', { exact: true })
    .fill(credentials.password)
    .catch(() => {
      throw new Error('未能填写隔离验收密码')
    })
  const signed = page.waitForResponse(
    (r) => new URL(r.url()).pathname === '/api/auth/login' && r.request().method() === 'POST',
  )
  await button(page, isAdmin ? '登录管理端' : '登录').click()
  const session = (await (await signed).json()).data
  sessions.push(session)
  await page.waitForURL(isAdmin ? '**/overview' : origin + '/')
  return { page, session }
}
const button = (root, name) => root.getByRole('button', { name, exact: true })
async function status(page, word) {
  await button(page, word).click()
  const prompt = page.getByRole('dialog')
  await prompt.getByLabel('处理依据').fill('隔离验收，依据本次模拟工单核对状态')
  await button(prompt, '确认' + word).click()
  await expect(page.locator('main [role=status]').first()).toContainText('已' + word)
  await expect(prompt).toHaveCount(0)
  await expect(page.locator('.op-row')).toContainText('已' + word)
}
try {
  await checkIsolation(adminURL,baseURL)
  const adminLogin = { username: 'demo_admin', password: demoPassword() }
  const first = await login(adminLogin)
  const claims = JSON.parse(Buffer.from(first.accessToken.split('.')[1], 'base64url').toString())
  check(claims.iss === issuer, '独立浏览器 JWT 签发者已核实')
  browser = await chromium.launch({ channel: 'msedge', headless: true })
  phase = '创建独立演示参与者'
  const signup = await browser.newContext()
  try {
    await register(signup.request, authorLogin)
    await register(signup.request, reporterLogin)
  } finally { await signup.close() }
  author = await login(authorLogin)
  const duplicate = await login(authorLogin)
  reporter = await login(reporterLogin)
  const userId = author.user.id
  summary.userId = userId
  summary.reporterId = reporter.user.id
  check(userId !== reporter.user.id, '两名独立参与者')
  await call(reporter, '/api/admin/accounts', undefined, 'GET', 403)
  await call(reporter, '/api/admin/wallet/' + userId + '/transactions', undefined, 'GET', 403)
  const published = await call(author, '/api/posts', {
    title,
    body: '独立环境中的看房记录，演示审核后用户端同步。',
    photoFileIds: [],
    cooperationId: null,
    province: '浙江省',
    city: '杭州市',
    district: '西湖区',
  })
  summary.postId = postId = published.id
  check(published.status === 'PUBLIC' && published.authorUserId === userId, '自建公开帖子')
  const ticket = await call(reporter, '/api/support-cases', {
    subjectType: 'POST', requestId: randomUUID(),
    subjectId: postId,
    reason,
    evidenceFileIds: [],
  })
  summary.caseId = caseId = ticket.id
  check(ticket.status === 'OPEN' && ticket.reporterUserId === reporter.user.id, '提交人自建待核查工单')
  await call(author, '/api/me/support-cases/' + caseId, undefined, 'GET', 404)
  const reader = (await open(baseURL, reporterLogin)).page
  await reader.goto('/users/' + userId)
  await expect(reader.locator('main')).toContainText(title)
  const { page, session } = await open(adminURL, adminLogin, true)
  administrator = session
  phase = '管理员从工单定位帖子并隐藏'
  await page.goto('/service?tab=cases&status=OPEN&id=' + caseId)
  await expect(page.locator('.record-row')).toContainText(reason)
  await page.getByRole('link', { name: '核对帖子 #' + postId, exact: true }).click()
  await expect(page.locator('.moderation-row')).toContainText(title)
  await button(page, '隐藏帖子').click()
  await page.getByRole('dialog').getByLabel('隐藏原因').fill(reason)
  await button(page, '确认隐藏').click()
  await expect(page.locator('.moderation-row')).toContainText('已隐藏')
  await expect(button(page, '隐藏帖子')).toHaveCount(0)
  await reader.reload()
  await expect(reader.locator('.user-home-header')).toBeVisible()
  await expect(reader.locator('main')).not.toContainText(title)
  check(
    (await call(administrator, '/api/admin/posts?id=' + postId)).items[0].hiddenReason === reason,
    '隐藏决定已持久化，用户主页同步',
  )
  await page.screenshot({ path: dir + 'hidden.png', ...shield(page) })
  phase = '管理员手机结案与本人收件箱'
  await page.setViewportSize({ width: 390, height: 844 })
  await page.goto('/service?tab=cases&id=' + caseId)
  await page.getByLabel('工单 #' + caseId + ' 结案意见').fill(resolution)
  page.once('dialog', (dlg) => dlg.accept())
  await button(page, '结案并通知').click()
  await expect(page.locator('.record-row')).toContainText(resolution)
  await expect(button(page, '结案并通知')).toHaveCount(0)
  await page.screenshot({ path: dir + 'closed.png', ...shield(page) })
  const persisted = await call(reporter, '/api/me/support-cases/' + caseId)
  check(persisted.status === 'CLOSED' && persisted.resolution === resolution, '提交人收到本人结案意见')
  await call(
    administrator,
    '/api/admin/support-cases/' + caseId + '/resolve',
    { version: ticket.version, resolution },
    'POST',
    409,
  )
  await expect.poll(async () => (await call(reporter, '/api/me/business-notices')).items
    .filter(n => n.caseId === caseId).length, {timeout:15000}).toBe(1)
  await reader.goto('/service')
  const letter = (await call(reporter, '/api/me/business-notices')).items.find(n => n.caseId === caseId)
  check(letter.kind === 'CASE' && !letter.readAt && letter.title === '举报与申诉已有处理结论', '工单、原收件箱标题与未读状态相符')
  summary.noticeId = letter.id
  const notice = reader.locator('.bn-row[data-notice="' + letter.id + '"]').filter({ hasText: letter.title })
  await expect(notice).toHaveCount(1)
  await expect(notice).toHaveClass(/is-unread/)
  await notice.click()
  await reader.waitForURL('**/me/cases?id=' + caseId)
  await expect(reader.locator('.case-receipts details[open]')).toContainText(resolution)
  await reader.screenshot({ path: dir + 'case-receipt.png', ...shield(reader) })
  await reader.goto('/service')
  await expect(notice).toHaveCount(1)
  await expect(notice).not.toHaveClass(/is-unread/)
  check(true, '结案通知仅一条，正确直达本人记录，已读持久化')
  phase = '管理员核查与多设备撤销'
  await page.goto('/accounts?id=' + userId)
  await expect(page.locator('.op-row')).toContainText(authorLogin.username)
  const before = (await call(administrator, '/api/admin/accounts?id=' + userId)).items[0]
  await status(page, '停用')
  await call(author, '/api/me', undefined, 'GET', 401)
  await call(duplicate, '/api/me', undefined, 'GET', 401)
  await call(null, '/api/auth/login', authorLogin, 'POST', [401, 403])
  const disabled = (await call(administrator, '/api/admin/accounts?id=' + userId)).items[0]
  check(!disabled.enabled && disabled.revision > before.revision, '多端同时撤销，停用后不能登录')
  await status(page, '启用')
  await call(author, '/api/me', undefined, 'GET', 401)
  await call(null, '/api/auth/refresh', { refreshToken: duplicate.refreshToken }, 'POST', 401)
  await call(
    administrator,
    '/api/admin/accounts/' + userId + '/status',
    { enabled: false, revision: before.revision, reason },
    'PUT',
    409,
  )
  const renewed = await login(authorLogin)
  check((await call(renewed, '/api/me')).id === userId, '重新启用后只有新会话可用，旧决定被拒绝')
  await page.goto('/accounts?id=' + administrator.user.id)
  await expect(page.locator('.op-row')).toContainText('demo_admin')
  await expect(button(page, '停用')).toHaveCount(0)
  await call(
    administrator,
    '/api/admin/accounts/' + administrator.user.id + '/status',
    { enabled: false, revision: 0, reason },
    'PUT',
    403,
  )
  await page.goto('/service?tab=events')
  await expect(page.locator('main')).toContainText('启用 · 账号 #' + userId)
  await expect(page.locator('main')).toContainText('停用 · 账号 #' + userId)
  const events = (await call(administrator, '/api/admin/operation-events?size=50')).items
  for (const [type, id, action] of [
    ['ACCOUNT', userId, 'DISABLE'],
    ['ACCOUNT', userId, 'ENABLE'],
    ['CASE', caseId, 'RESOLVE'],
    ['POST', postId, 'HIDE'],
  ]) {
    check(
      events.filter(
        (e) =>
          e.actorUserId === administrator.user.id &&
          e.subjectType === type &&
          e.subjectId === id &&
          e.action === action,
      ).length === 1,
      action + ' 审计仅一条且操作者正确',
    )
  }
  phase = '同套分间预约与取消核对'
  await checkRoomBookings(page, reporter)
  phase = '双端退出'
  await button(page, '菜单').click()
  await button(page, '退出管理端').click()
  await page.waitForURL('**/login')
  await reader.goto('/me')
  await expect(reader.locator('.user-home-header')).toBeVisible()
  await button(reader, '更多').click()
  await button(reader, '退出登录').click()
  await reader.waitForURL(baseURL + '/')
  check(!errors.length, '浏览器无意外网络或控制台错误')
  summary.complete = true
} catch (e) {
  summary.failed = phase
  // Avoid serializing browser call logs or credentials.
  summary.line = e.stack?.match(/windows-admin-actions\.mjs:(\d+)/)?.[1]
  console.error('Failed', phase, e.name, 'line', summary.line)
  process.exitCode = 1
} finally {
  await browser?.close()
  if (!summary.complete && author && administrator) {
    const item = (await call(administrator, '/api/admin/accounts?id=' + author.user.id).catch(() => null))
      ?.items?.[0]
    if (item && item.username === authorLogin.username && !item.enabled)
      await call(
        administrator,
        '/api/admin/accounts/' + item.id + '/status',
        { enabled: true, revision: item.revision, reason: '本次隔离测试结束，恢复自建用户' },
        'PUT',
      ).catch(() => errors.push('restore'))
  }
  for (const s of sessions)
    if (s?.refreshToken)
      await call(null, '/api/auth/logout', { refreshToken: s.refreshToken }).catch(() => {})
  writeFileSync(dir + 'summary.json', JSON.stringify(summary, null, 2))
  console.log(dir, checks.length, 'checks', errors.length, 'errors', summary.complete ? 'PASS' : 'FAILED')
}
