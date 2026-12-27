// Real local services only. Never send development or production credentials to this suite.
import { chromium, expect } from '@playwright/test'
import { execFileSync } from 'node:child_process'
import { randomBytes, randomUUID } from 'node:crypto'
import { mkdir, readFile, writeFile } from 'node:fs/promises'
import { backend, baseURL, agent, demoPassword, verifyEnvironment, register, issuer } from './lab-live.mjs'
import { resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import assert from 'node:assert/strict'

const root = fileURLToPath(new URL('../../', import.meta.url))
const mode = ['demo', 'review', 'inventory', 'restart'].find((x) => process.argv.includes('--'+x)) ?? 'journey'
const out = resolve(root, '../EnjoyRent微服务改造/证据/06/agent-ui', mode, new Date().toISOString().replace(/[:.]/g, '-'))
await mkdir(out, { recursive: true })
console.log('Screenshots', out)
const evidence = { mode, checks: [], errors: [], responses: [], bookings: [] }
const accounts = []
const check = (ok, name) => {
  assert.ok(ok, name)
  evidence.checks.push(name)
  console.log('✓', name)
}
const button = (area, name) => area.getByRole('button', { name, exact: true })
const field = (page) => page.getByRole('textbox', { name: '找房条件' })
const shots = async (page, name) => {
  await page.evaluate(() => document.fonts.ready)
  await page.screenshot({
    path: resolve(out, name + '.png'), animations: 'disabled',
    mask: [page.locator('input[autocomplete=username],input[type=password],input[type=email],.ra-bubble,.ra-history-row strong,.ra-history-row small,.profile-name,.user-name')],
    maskColor: '#cad8df',
  })
}
const browser = await chromium.launch({
  channel: process.platform === 'win32' ? 'msedge' : undefined,
  headless: true,
})
let current
async function create(width = 1440, height = 900) {
  const context = await browser.newContext({
    baseURL,
    viewport: { width, height },
    hasTouch: width < 600,
    isMobile: width < 600,
    locale: 'zh-CN',
    timezoneId: 'Asia/Shanghai',
  })
  const page = await context.newPage()
  page.setDefaultTimeout(16000)
  current = page
  page.on('pageerror', (e) => {
    evidence.errors.push(e.name)
    console.log('pageerror', evidence.errors.at(-1))
  })
  page.on('response', (r) => {
    const path = new URL(r.url()).pathname
    if (!path.startsWith('/api/')) return
    const route = path.replace(/[0-9a-f-]{24,}/gi, '{id}').replace(/\/\d+(?=\/|$)/g, '/{n}')
    const row = { route, method: r.request().method(), status: r.status(), request: r.headers()['x-request-id'] }
    if (r.headers()['x-run-id']) row.runId = r.headers()['x-run-id']
    evidence.responses.push(row)
    if (r.status() >= 400) console.log('http', r.status(), route)
  })
  return page
}
async function signIn(page, existing) {
  const auth = existing ?? {
    username: 'agent_' + randomBytes(6).toString('hex'),
    password: 'Aa!7' + randomBytes(10).toString('hex'),
  }
  if (!existing) {
    const created = await register(page.request, auth)
    assert.equal(created.status(), 201)
  }
  await page.goto('/find')
  await expect(page.getByRole('link', { name: 'AI 找房' })).toBeVisible()
  await page.waitForFunction(() => [...document.images].some((img) => img.complete && img.naturalWidth > 0))
  await page.evaluate(() =>
    Promise.all(
      [...document.images]
        .filter((img) => img.getBoundingClientRect().top < innerHeight)
        .map((img) => img.decode().catch(() => {})),
    ),
  )
  await shots(page, 'find-' + page.viewportSize().width)
  await page.getByRole('link', { name: 'AI 找房' }).click()
  await page.waitForURL(/\/login\?redirect=/)
  await page.getByLabel('用户名', { exact: true }).fill(auth.username)
  await page.getByLabel('密码', { exact: true }).fill(auth.password)
  const login = page.waitForResponse((r) => new URL(r.url()).pathname === '/api/auth/login')
  await button(page, '登录').click()
  const tokens = (await (await login).json()).data
  assert.equal(
    JSON.parse(Buffer.from(tokens.accessToken.split('.')[1], 'base64url')).iss,
    issuer,
  )
  await page.waitForURL('**/agent')
  await expect(page.locator('.ra-ideas button')).toHaveCount(3)
  await expect(page.locator('.ra-error')).toHaveCount(0)
  const authorization = 'Bearer ' + tokens.accessToken
  const headers = { authorization }
  const account = { headers, auth, user: tokens.user.id }
  accounts.push(account)
  const test = await page.request.get(backend + '/api/me', { headers })
  check((await test.json()).data?.id === account.user, '平台登录身份与 24200 微服务网关一致')
  return account
}
async function ask(page, text) {
  const count = await page.locator('.ra-answer[data-msg]').count()
  await field(page).fill(text)
  await expect(button(page, '发送')).toBeEnabled()
  await field(page).press('Enter')
  // First access can include the cold Milvus collection load. The HTTP deadline stays unchanged.
  await expect(page.locator('.ra-answer[data-msg]')).toHaveCount(count + 1, { timeout: 18000 })
  await expect(page.locator('.ra-error')).toHaveCount(0)
  return page.locator('.ra-answer[data-msg]').last()
}
const cards = (area) => area.locator('.ra-card')
const sequence = (area) => cards(area).evaluateAll((nodes) => nodes.map((n) => n.dataset.unit))
async function fit(page, name) {
  const stats = await page.evaluate(() => {
    const box = (s) => document.querySelector(s)?.getBoundingClientRect()
    const bad = [
      ...document.querySelectorAll(
        '.ra-composer,.ra-card,.ra-actions,.ra-appointment,.ra-compare,.ra-side,.ra-greeting,.ra-bubble,.ra-main,.find-agent',
      ),
    ].filter((el) => el.scrollWidth > el.clientWidth + 2)
    return {
      width: innerWidth,
      document: document.documentElement.scrollWidth,
      over: bad.map((n) => n.className),
      bottom: box('.ra-composer')?.bottom,
      height: innerHeight,
      feed: box('.ra-feed')?.bottom,
      top: box('.ra-composer')?.top,
    }
  })
  check(
    stats.width >= stats.document &&
      !stats.over.length &&
      stats.bottom <= stats.height &&
      stats.feed <= stats.top + 1,
    name + ' 无横向溢出、输入框未遮挡消息 ' + JSON.stringify(stats),
  )
}
async function history(page, headers) {
  const response = await page.request.get(agent + '/sessions', { headers })
  assert.equal(response.status(), 200)
  return (await response.json()).items
}
async function first(page, device) {
  const { headers } = await signIn(page)
  const mobile = device === 'mobile'
  await expect(page.locator('.ra-app')).toHaveClass(/ra-home/)
  await expect(page.locator('.discovery-sidebar,.ra-side,.ra-bubble,.ra-card')).toHaveCount(0)
  await shots(page, device + '-P1')
  await fit(page, device + ' P1')
  await page.locator('.ra-ideas button').first().click()
  await expect(field(page)).toHaveValue('月租 3500 元以内，想找一套整租')
  check((await history(page, headers)).length === 0, '首次无示例、点击建议不发送')
  await button(page, '展开侧边栏').click()
  await expect(page.getByText('还没有历史对话')).toBeVisible()
  if (mobile) await page.locator('.ra-scrim').click({ position: { x: 350, y: 220 } })
  else await page.keyboard.press('Escape')
  await expect(field(page)).toHaveValue('月租 3500 元以内，想找一套整租')
  await button(page, '补充找房条件').click()
  await page.getByLabel('区域', { exact: true }).fill('杭州')
  await button(page, '填入对话框').click()
  await expect(field(page)).toHaveValue(/杭州/)
  const firstReply = await ask(page, '想在杭州找一套整租，月租 4500 元以内，按月租从低到高排。')
  await expect(cards(firstReply)).toHaveCount(3)
  await expect(firstReply.locator('.ra-thumb img')).toHaveCount(3)
  await page.waitForFunction(() =>
    [...document.querySelectorAll('.ra-thumb img')].every((img) => img.complete && img.naturalWidth > 0),
  )
  const firstIds = await sequence(firstReply)
  check(
    firstIds.length === 3 && new Set(firstIds).size === 3,
    '三套独立真实房间及图片，编号 ' + firstIds.join(','),
  )
  if (mobile) await expect(firstReply.locator('.ra-card').first()).toBeInViewport({ ratio: 1 })
  await shots(page, device + '-P3')
  await fit(page, device + ' P3')
  await button(page, '展开侧边栏').click()
  await expect(page.locator('.ra-history-row[aria-current]')).toHaveCount(1)
  await shots(page, device + '-P2')
  await fit(page, device + ' P2')
  await button(page, '收起侧边栏').click()
  await expect(page.locator('.ra-side')).toHaveCount(0)
  if (mobile) await page.locator('.ra-feed').evaluate((el) => (el.scrollTop = el.scrollHeight))
  await shots(page, device + '-P3-end')
  return { headers, firstIds, firstReply: page.locator('.ra-answer[data-msg]').first() }
}
const answers = (page) => page.locator('.ra-answer[data-msg]')
const lastAnswer = (page) => answers(page).last()
const feed = (page) => page.locator('.ra-feed')
const same = (a, b) => JSON.stringify(a) === JSON.stringify(b)
const read = async (page, headers, path) => {
  const response = await page.request.get(agent + path, { headers })
  assert.equal(response.status(), 200)
  return response.json()
}
async function openHistory(page, q) {
  await button(page, '展开侧边栏').click()
  const side = page.locator('.ra-side')
  const input = side.getByRole('searchbox')
  if (q) await input.fill(q)
  await expect(side.getByText('没有更多了')).toBeVisible()
  return side
}
async function compareAndReturn(page, initial, label) {
  const { headers, firstIds, firstReply } = initial
  const names = await firstReply.locator('.ra-name strong').allTextContents()
  const sid = (await history(page, headers))[0].sessionId
  const before = await read(page, headers, '/sessions/' + sid)
  const firstCards = cards(firstReply)
  await button(firstCards.nth(1), '加入对比').click()
  await expect(button(firstCards.nth(1), '已选对比')).toBeVisible()
  await button(firstCards.nth(0), '加入对比').click()
  const compare = lastAnswer(page).getByRole('table', { name: '房源对比' })
  await expect(compare).toBeVisible()
  check(
    same(await compare.locator('thead button').allTextContents(), names.slice(0, 2)),
    '逆序点击两套后，按原推荐顺序生成对比表',
  )
  await expect(lastAnswer(page).locator('.ra-after')).toContainText(/能省|相同/)
  await fit(page, label + ' 对比')
  await shots(page, label + '-compare')
  await expect(await ask(page, '第二套呢？')).toContainText(names[1])
  const oral = await ask(page, '比较前两套')
  await expect(oral.locator('.ra-compare')).toBeVisible()
  check(
    same(await oral.locator('thead button').allTextContents(), names.slice(0, 2)),
    '口头追问与比较对应第二套及原前两套',
  )
  const cheaper = await ask(page, '把预算降到 3000')
  await expect(cards(cheaper)).toHaveCount(2)
  const lower = await sequence(cheaper)
  const current = await read(page, headers, '/sessions/' + sid)
  check(
    same(current.messages.slice(0, 2), before.messages) &&
      same(await sequence(firstReply), firstIds) &&
      same(lower, firstIds.slice(0, 2)) &&
      current.filters.budget === 3000 &&
      current.filters.mode === 'WHOLE' &&
      current.filters.city === '杭州',
    '降预算保留城市和整租，历史快照与 ID 未变',
  )
  const ordered = await page.locator('[data-msg]').evaluateAll((nodes) => nodes.map((el) => el.dataset.msg))
  await page.reload()
  await expect(answers(page)).toHaveCount(5)
  await expect(page.locator('.ra-compare')).toHaveCount(2)
  check(
    same(
      ordered,
      await page.locator('[data-msg]').evaluateAll((nodes) => nodes.map((el) => el.dataset.msg)),
    ) &&
      same(await sequence(firstReply), firstIds) &&
      same(await sequence(cheaper), lower),
    '刷新后各轮回复及卡片次序均保留',
  )
  await feed(page).evaluate((node) => (node.scrollTop = 100))
  const target = firstCards.nth(2)
  await target.evaluate((el) => el.scrollIntoView({ block: 'center' }))
  await page.waitForFunction(() => document.querySelector('.ra-jump'))
  const scroll = await feed(page).evaluate((el) => el.scrollTop)
  const path = '/homes/' + (await target.getAttribute('data-property')) + '?unitId=' + firstIds[2]
  await button(target, '查看详情').click()
  await page.waitForURL(baseURL + path)
  await expect(button(page, '返回 AI 找房')).toBeVisible()
  await expect(page.locator('.unit-status').first()).toHaveText('可预约')
  await shots(page, label + '-detail')
  await button(page, '返回 AI 找房').click()
  await expect(answers(page)).toHaveCount(5)
  await expect.poll(() => feed(page).evaluate((el) => el.scrollTop)).toBeCloseTo(scroll, 0)
  check(same(await sequence(firstReply), firstIds), '点击旧第三套进入 ' + path + '，返回保留阅读位置')
  await button(page, '新对话').click()
  await expect(page.locator('.ra-app')).toHaveClass(/ra-home/)
  await button(page, '新对话').click()
  const side = await openHistory(page)
  await expect(side.locator('.ra-history-row')).toHaveCount(1)
  await button(side, '新对话').click()
  await expect(field(page)).toHaveValue('')
  await expect(page.locator('.ra-picked,.ra-appointment,.ra-side,.ra-bubble')).toHaveCount(0)
  check((await history(page, headers)).length === 1, '两个新对话入口清空页面且不写入空白历史')
  const none = await ask(page, '在杭州找月租 500 元以内的整租')
  await expect(none).toContainText(/没有.*可以说/)
  await expect(cards(none)).toHaveCount(0)
  await shots(page, label + '-zero')
  const other = (await history(page, headers))[0].sessionId
  check(other !== sid, '零匹配给出可操作的放宽建议，新对话不会串条件')
  await button(page, '展开侧边栏').click()
  const search = page.getByRole('searchbox')
  await search.fill('不会存在的会话正文')
  await expect(page.getByText('没有匹配的对话')).toBeVisible()
  await search.fill('降到 3000')
  await expect(side.locator('.ra-history-row')).toHaveCount(1)
  await expect(side.locator('.ra-history-row')).toContainText('4500')
  await shots(page, label + '-search')
  await side.locator('.ra-history-row').click()
  await expect(answers(page)).toHaveCount(5)
  await expect(await ask(page, '第二套呢？')).toContainText(names[1])
  await button(page, '新对话').click()
  await button(await openHistory(page), '主对话').click()
  await expect(answers(page)).toHaveCount(6)
  check((await history(page, headers))[0].sessionId === sid, '历史正文搜索、恢复追问和主对话按最后活跃排序')
  await feed(page).evaluate((node) => (node.scrollTop = 0))
  const populated = await openHistory(page)
  await expect(populated.locator('.ra-history-row')).toHaveCount(2)
  await expect(populated.locator('.ra-history-row').first()).toHaveAttribute('aria-current', 'page')
  await shots(page, label + '-history')
  await page.keyboard.press('Escape')
  return { sid, other, names }
}
async function orders(page, headers) {
  const response = await page.request.get(backend + '/api/bookings?perspective=tenant', { headers })
  assert.equal(response.status(), 200)
  return (await response.json()).data.items
}
async function booking(page, initial, context, label, dropResponse) {
  const { headers, firstReply, firstIds } = initial
  const { sid, names } = context
  const target = cards(firstReply).nth(2)
  await button(target, '预约看房').click()
  await expect(lastAnswer(page).locator('.ra-appointment')).toContainText(names[2])
  const slot = page.getByLabel('看房时间（北京时间）')
  await expect(slot).toBeVisible()
  const day = new Date(Date.now() + 3 * 86400000 + 8 * 3600000).toISOString().slice(0, 10)
  await slot.fill(day + 'T15:30')
  await shots(page, label + '-time')
  await button(page, '预览申请').click()
  await expect(button(page, '确认申请')).toBeEnabled()
  await expect(lastAnswer(page)).toContainText('预约款 ¥50')
  await expect(lastAnswer(page)).toContainText('提交时不扣款')
  await fit(page, label + ' 预约确认')
  await shots(page, label + '-preview')
  const draft = (await read(page, headers, '/sessions/' + sid)).draft
  check(
    (await orders(page, headers)).length === 0 && draft.simulated === false && draft.unitId === firstIds[2],
    '从旧卡预约仍绑定原单元，核对金额后、确认前平台零记录',
  )
  await page.reload()
  await expect(button(page, '确认申请')).toBeEnabled()
  const path = '/booking-drafts/' + draft.draftId + '/confirm'
  let posts = 0
  await page.route('**' + path, async (route) => {
    posts++
    if (!dropResponse) return route.continue()
    const actual = await route.fetch()
    assert.equal(actual.status(), 200)
    await route.abort('connectionreset')
  })
  await button(page, '确认申请').dblclick({ delay: 20 })
  const receipt = page.getByLabel('看房申请回执').last()
  await expect(receipt).toContainText('待房东确认')
  const result = await read(page, headers, '/sessions/' + sid)
  const rows = await orders(page, headers)
  const order = rows[0]
  evidence.bookings.push({ label, tenantId: order.tenantUserId, id: order.id, requestId: draft.requestId, unitId: order.unitId })
  check(
    posts === 1 &&
      rows.length === 1 &&
      order.status === 'REQUESTED' &&
      String(order.unitId) === firstIds[2] &&
      result.booking.simulated === false &&
      result.booking.id === String(order.id) &&
      !JSON.stringify(result.messages).includes(draft.confirmationToken),
    (dropResponse ? '丢失真实提交响应后只读查单恢复' : '双击确认仅发起一次写入') +
      '，订单与回执一致，历史无确认令牌',
  )
  await shots(page, label + '-receipt')
  const replay = await page.request.post(agent + path, {
    headers,
    data: { draftVersion: draft.draftVersion, confirmationToken: draft.confirmationToken },
  })
  check(
    replay.status() === 200 &&
      (await replay.json()).booking.id === String(order.id) &&
      (await orders(page, headers)).length === 1,
    '按原确认号重放不多建预约',
  )
  await button(receipt, '查看我的订单').click()
  await page.waitForURL(
    (url) => url.pathname === '/orders' && url.searchParams.get('id') === String(order.id),
  )
  const detail = page.getByRole('article', { name: '选中预约详情' })
  await expect(detail).toContainText(names[2].split(' · ')[0])
  await expect(detail).toContainText('15:30')
  await shots(page, label + '-order')
  await button(page, '取消预约').click()
  await page.getByRole('textbox', { name: '取消原因' }).fill('隔离环境联调已结束，取消本次测试申请。')
  await button(page, '确认取消预约').click()
  await expect(detail).toContainText('已取消')
  await page.goto('/agent')
  await expect(receipt).toContainText('已取消')
  check(
    (await orders(page, headers))[0].status === 'CANCELLED',
    '平台本人订单可查，取消本次测试预约后回执读取实时状态',
  )
  return { requestId: draft.requestId, operationId: draft.operationId }
}
async function networkAndHistory(page, initial, detail) {
  current = page
  const { sid } = detail
  const { headers } = initial
  const zone = page.locator('.ra-side')
  await button(page, '新对话').click()
  const input = field(page)
  await input.fill('杭州')
  await input.press('Shift+Enter')
  await input.pressSequentially('3500')
  await input.evaluate((el) => {
    el.dispatchEvent(new CompositionEvent('compositionstart', { bubbles: true }))
    el.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', isComposing: true, bubbles: true }))
    el.dispatchEvent(new CompositionEvent('compositionend', { bubbles: true }))
  })
  await expect(input).toHaveValue('杭州\n3500')
  await expect(answers(page)).toHaveCount(0)
  await input.fill('杭州余杭区，分间，月租 2000 元以内')
  await button(page, '发送').click()
  await expect(cards(page)).toHaveCount(2)
  const rooms = await cards(page).evaluateAll((nodes) =>
    nodes.map((n) => [n.dataset.property, n.dataset.unit]),
  )
  check(
    rooms[0][0] === rooms[1][0] && rooms[0][1] !== rooms[1][1],
    '输入法选词和换行不误发，同房源的两个分间单元独立显示',
  )
  const roomSid = (await history(page, headers))[0].sessionId
  await shots(page, 'desktop-rooms')
  for (let i = 0; i < 2; i++) {
    await button(cards(page).nth(i), '查看详情').click()
    await page.waitForURL(baseURL + '/homes/' + rooms[i][0] + '?unitId=' + rooms[i][1])
    await expect(button(page, '返回 AI 找房')).toBeVisible()
    await button(page, '返回 AI 找房').click()
    await expect(cards(page)).toHaveCount(2)
  }
  check(true, '同一房源分别跳到两间房，返回恢复同轮卡片')
  const needMore = await ask(page, '帮我预约看房')
  await expect(needMore).toContainText(/名称或序号|明确/)
  await expect(page.locator('.ra-appointment')).toHaveCount(0)
  const rules = await ask(page, '预约款规则是什么？')
  await rules.locator('.ra-cite').click()
  await expect(page.getByRole('dialog')).toContainText(/50 元/)
  await button(page.getByRole('dialog'), '关闭').click()
  const gone = await ask(page, '我养猫，一定要能养猫')
  await expect(gone).toContainText('取消养猫')
  await expect(cards(gone)).toHaveCount(0)
  await expect(cards(await ask(page, '取消养猫'))).toHaveCount(2)
  check(true, '歧义先澄清，可查看平台预约规则，宠物政策未知时不虚构适配房源')
  await openHistory(page)
  await button(zone, '切换主题').click()
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'dark')
  await page.keyboard.press('Escape')
  await shots(page, 'desktop-dark')
  await openHistory(page)
  await button(zone, '切换主题').click()
  await page.keyboard.press('Escape')
  const runUrl = '**/sessions/*/runs'
  const count = await answers(page).count()
  let posts = 0
  await page.route(
    runUrl,
    async (route) => {
      posts++
      if (posts === 1) return route.abort('connectionrefused')
      const response = await route.fetch()
      const data = await response.text()
      const cut = data.indexOf('event: completed')
      assert.ok(cut > 0)
      // Deliver repeated progress/answer frames but remove the terminal packet.
      const head = data.slice(0, data.lastIndexOf('\n\n', cut) + 2)
      await route.fulfill({ response, body: head + head })
    },
    { times: 2 },
  )
  await input.fill('预算改为 1500 元')
  await input.press('Enter')
  await expect(button(page, '重试本轮')).toBeVisible()
  await expect(input).toHaveValue('预算改为 1500 元')
  await shots(page, 'desktop-interruption')
  await button(page, '重试本轮').click()
  await expect(answers(page)).toHaveCount(count + 1)
  await expect(cards(lastAnswer(page))).toHaveCount(1)
  await expect(page.locator('.ra-bubble').filter({ hasText: '预算改为 1500' })).toHaveCount(1)
  check(posts === 2, '服务中断保留输入，手动重试遇重复 SSE 和末帧丢失后只读恢复同一轮')
  let release, loaded
  const held = new Promise((resolve) => {
    release = resolve
  })
  const responded = new Promise((resolve) => {
    loaded = resolve
  })
  await page.route(
    runUrl,
    async (route) => {
      const response = await route.fetch()
      loaded()
      await held
      await route.fulfill({ response })
    },
    { times: 1 },
  )
  try {
    await input.fill('预算调整到 1888 元')
    await input.press('Enter')
    await expect(page.locator('.ra-working')).toBeVisible()
    await responded
    const side = await openHistory(page, '降到 3000')
    await side.locator('.ra-history-row').click()
    await expect(page.getByLabel('看房申请回执').last()).toContainText('已取消')
  } finally {
    release()
  }
  const prior = await read(page, headers, '/sessions/' + sid)
  const late = await read(page, headers, '/sessions/' + roomSid)
  await expect(page.locator('[data-msg]')).toHaveCount(prior.messages.length)
  await expect(feed(page)).not.toContainText('1888')
  check(
    late.messages.at(-2).text.includes('1888') && !JSON.stringify(prior.messages).includes('1888'),
    '真实 SSE 到达前切换历史，迟到响应只写入发起会话',
  )
  let unblock, signal
  const paused = new Promise((resolve) => {
    unblock = resolve
  })
  const started = new Promise((resolve) => {
    signal = resolve
  })
  await page.route(
    runUrl,
    async (route) => {
      signal()
      await paused
      await route.continue()
    },
    { times: 1 },
  )
  const before = await answers(page).count()
  try {
    await input.fill('把预算调到 2978 元')
    await input.press('Enter')
    await started
    await button(page, '新对话').click()
    await expect(page.locator('.ra-greeting')).toBeVisible()
    await (await openHistory(page, '降到 3000')).locator('.ra-history-row').click()
    await expect(page.locator('.ra-bubble').last()).toContainText('2978')
    await expect(page.locator('.ra-working')).toBeVisible()
  } finally {
    unblock()
  }
  await expect(answers(page)).toHaveCount(before + 1)
  await expect(page.locator('.ra-bubble').filter({ hasText: '2978' })).toHaveCount(1)
  await expect(cards(lastAnswer(page))).toHaveCount(2)
  check(
    (await read(page, headers, '/sessions/' + sid)).filters.budget === 2978,
    '请求尚未送达时切出再返回，自动接续原回复且不重复发送',
  )
  const side = await openHistory(page)
  await button(side, '长期偏好').click()
  const dialog = page.getByRole('dialog')
  await button(dialog, '编辑月租上限').click()
  await dialog.getByRole('spinbutton').fill('2850')
  await button(dialog, '保存').click()
  await expect(dialog).toContainText('2850 元')
  await button(dialog, '关闭').click()
  await button(side, '新对话').click()
  const pref = await ask(page, '杭州整租')
  await expect(cards(pref)).toHaveCount(1)
  await expect(pref).toContainText('2,280')
  await openHistory(page)
  await button(side, '长期偏好').click()
  await button(dialog, '清除月租上限').click()
  await button(dialog, '确认清除').click()
  await expect(dialog).toContainText('已清除')
  await button(dialog, '关闭').click()
  await button(side, '返回享租客').click()
  await page.waitForURL(/\/find/)
  await expect(page.getByRole('link', { name: 'AI 找房' })).toBeVisible()
  await page.goto('/messages')
  await expect(page.getByRole('heading', { name: '消息', exact: true })).toBeVisible()
  await expect(page.locator('.messages-conversations')).toContainText('还没有会话')
  check(true, '长期偏好保存、新对话继承与清除，返回普通找房和打开私信列表')
  await page.goto('/agent')
  await expect(cards(page)).toHaveCount(1)
}
async function isolation(page, initial, detail, order, alt) {
  current = page
  const { sid } = detail
  const { headers } = alt
  const locked = [
    '/sessions/' + sid,
    '/preferences?sessionId=' + sid,
    '/booking-operations/' + order.operationId,
    '/sessions/' + sid + '/bookings/' + order.requestId,
  ]
  for (const path of locked) {
    const response = await page.request.get(agent + path, { headers })
    assert.ok([403, 404].includes(response.status()), 'unauthorized record ' + response.status())
  }
  const receipt = await page.request.get(backend + '/api/rent-assistant/bookings/' + order.requestId, {
    headers,
  })
  const deny = await page.request.post(agent + '/profiles/activate', { headers, data: { profile: '甲' } })
  const anon = await page.request.get(agent + '/sessions')
  check(
    !(await receipt.json()).data && deny.status() === 403 && anon.status() === 401,
    '换账号无法读取会话、偏好、预约操作及回执，匿名请求和模拟租客切换被拒绝',
  )
  const tokenKey = 'enjoy-rent.tokens'
  const invalidate = async (both) =>
    page.evaluate(
      ({ tokenKey, both }) => {
        const stored = JSON.parse(localStorage.getItem(tokenKey))
        stored.accessToken = 'expired-test-access'
        if (both) stored.refreshToken = 'expired-test-refresh'
        localStorage.setItem(tokenKey, JSON.stringify(stored))
      },
      { tokenKey, both },
    )
  const refresh = page.waitForResponse((r) => new URL(r.url()).pathname === '/api/auth/refresh')
  await invalidate(false)
  await ask(page, '第二套呢？')
  check((await refresh).ok(), '访问凭证失效时复用平台刷新后继续同一会话')
  await invalidate(true)
  await button(page, '展开侧边栏').click()
  await page.waitForURL(/\/login\?redirect=/)
  await expect(page.locator('.ra-app')).toHaveCount(0)
  await page.getByLabel('用户名', { exact: true }).fill(accounts[1].auth.username)
  await page.getByLabel('密码', { exact: true }).fill(accounts[1].auth.password)
  await button(page, '登录').click()
  await page.waitForURL('**/agent')
  await expect(page.locator('.ra-ideas button')).toHaveCount(3)
  await openHistory(page)
  await expect(page.locator('.ra-history-row')).toHaveCount(2)
  await expect(page.locator('.ra-history-row').filter({ hasText: '分间' })).toHaveCount(0)
  check(true, '刷新凭证失效回登录，原标签重新登录另一账号不恢复前一账号会话')
}
// Separate opt-in run for the platform's seeded browser test instance.
// A new certificate, property and unit are created by their respective HTTP workflows.
// Cleanup is restricted to the property created by this run, with an ownership/name check.
async function inventoryLifecycle(page, tenant) {
  await verifyEnvironment(page.request)
  const cfg = { DEMO_PASSWORD: demoPassword() }
  const sessions = new Map()
  const nonce = randomBytes(5).toString('hex')
  const community = '澄海小筑' + nonce
  const address = '宁波市鄞州区' + community + '联调楼1幢302室'
  let pid, route
  // Do not log response bodies, request payloads, tokens or the local seed password.
  async function request(who, method, path, data, multipart) {
    const headers = who ? { authorization: 'Bearer ' + sessions.get(who).accessToken } : {}
    const response = await page.request.fetch(backend + path, {
      method,
      headers,
      data,
      multipart,
      maxRedirects: 0,
    })
    if (!response.ok()) throw new Error(method + ' ' + path + ': HTTP ' + response.status())
    return (await response.json()).data
  }
  async function upload(purpose, name, type) {
    const buffer = await readFile(resolve(root, 'infra/scripts/database/images', name))
    return (
      await request('owner', 'POST', '/api/files', undefined, {
        purpose,
        file: { name: 'assistant-test-' + nonce + '-' + name, mimeType: type, buffer },
      })
    ).id
  }
  async function publish(row) {
    const pending = await request('owner', 'POST', route + '/submit', { version: row.version })
    const approved = await request('admin', 'POST', '/api/admin/properties/' + pid + '/review', {
      approve: true,
      reason: '隔离测试，核验本次新增的虚构房源及室内照片。',
      version: pending.version,
    })
    const published = await request('owner', 'PUT', route + '/publication', { version: approved.version, published: true })
    const start = performance.now()
    await expect.poll(async () => {
      const response = await request(null, 'GET', '/api/properties?city=' + encodeURIComponent('宁波'))
      return response.items.some((h) => h.id === pid && h.version === published.version)
    }, { timeout: 30000 }).toBe(true)
    ;(evidence.indexDelays ??= []).push({ pid, version: published.version, ms: Math.round(performance.now()-start) })
    return published
  }
  async function unpublish() {
    if (!pid) return
    const latest = await request('owner', 'GET', route)
    assert.ok(latest.id === pid && latest.community === community && latest.address === address)
    if (latest.published)
      await request('owner', 'PUT', route + '/publication', { version: latest.version, published: false })
  }
  const inventory = async (headers) =>
    (await (await page.request.get(backend + '/api/rent-assistant/inventory', { headers })).json()).data.items
  const original = await inventory(tenant.headers)
  try {
    for (const who of ['owner', 'admin']) {
      const data = await request(null, 'POST', '/api/auth/login', {
        username: 'demo_' + who,
        password: cfg.DEMO_PASSWORD,
      })
      assert.ok(data.user.roles.includes(who.toUpperCase()))
      sessions.set(who, data)
    }
    const proof = await upload('PROPERTY_OWNERSHIP', 'proof-1.png', 'image/png')
    const photo = await upload('PUBLIC_IMAGE', 'studio.jpg', 'image/jpeg')
    const housing = await request('owner', 'POST', '/api/owner/housing-applications', {
      requestId: randomUUID(),
      housing: {
        certificateFileIds: [proof],
        certificateNumber: 'ER-QA-' + nonce,
        propertyLocation: address,
      },
    })
    assert.ok(housing.applicantUserId === sessions.get('owner').user.id && housing.status === 'PENDING')
    await request('admin', 'POST', '/api/admin/housing-applications/' + housing.id + '/review', {
      approve: true,
      reason: '本机隔离测试，仅审核刚生成的虚构住房申请。',
    })
    const content = {
      rentalMode: 'WHOLE',
      title: community + ' · 南向开间',
      community,
      address,
      province: '浙江省',
      city: '宁波',
      district: '鄞州区',
      description: '本机联调的虚构房源，南向开间有独立阳台。',
      ownershipFileId: proof,
      photoFileIds: [photo],
      units: [
        {
          code: 'WHOLE',
          name: '整套开间',
          area: 35.6,
          monthlyRentFen: 239955,
          details: {
            orientation: '南',
            description: '卧室有独立阳台。',
            photoFileIds: [photo],
            toilet: 'PRIVATE',
            shower: 'PRIVATE',
            washer: 'PRIVATE',
            wifi: true,
          },
        },
      ],
    }
    const created = await request('owner', 'POST', '/api/owner/properties', content)
    assert.ok(created.community === community && created.status === 'DRAFT')
    pid = created.id
    route = '/api/owner/properties/' + pid
    const visible = (rows) => rows.some((row) => row.propertyId === pid)
    check(!visible(await inventory(tenant.headers)), '平台认证后新建房源，未审核草稿不进入库存')
    const first = await publish(created)
    const ownerHeaders = { authorization: 'Bearer ' + sessions.get('owner').accessToken }
    check(
      first.published && !visible(await inventory(ownerHeaders)) && visible(await inventory(tenant.headers)),
      '通过审核并上架后非产权人可查，产权人本人不可约',
    )
    const before = await ask(page, '找宁波鄞州区的整租，月租 2500 元以内')
    const originalCard = cards(page).first()
    await expect(cards(before)).toHaveCount(1)
    await expect(originalCard).toContainText('2,399.55')
    const uid = await originalCard.getAttribute('data-unit')
    const sid = (await history(page, tenant.headers))[0].sessionId
    await button(originalCard, '预约看房').click()
    const day = new Date(Date.now() + 4 * 86400000 + 8 * 3600000).toISOString().slice(0, 10)
    await page.getByLabel('看房时间（北京时间）').fill(day + 'T16:00')
    await button(page, '预览申请').click()
    await expect(button(page, '确认申请')).toBeEnabled()
    content.units[0].monthlyRentFen = 247585
    const edited = await request('owner', 'PUT', route, { version: first.version, content })
    assert.equal(edited.published, false)
    const changed = await publish(edited)
    check(
      changed.published && String(changed.units[0].id) === uid,
      '修改租金后重新提交审核，分与元换算正确，同一单元编号稳定',
    )
    await button(page, '确认申请').click()
    await expect(lastAnswer(page)).toContainText(/月租已调整|资料已更新/)
    await expect(button(page, '确认申请')).toHaveCount(0)
    check(!(await orders(page, tenant.headers)).length, '预览与确认之间房源调价，服务端阻止原价下单')
    await button(originalCard, '查看详情').click()
    await expect(page.locator('.ra-error')).toContainText('2475.85')
    await shots(page, 'desktop-price-changed')
    await button(page, '关闭提示').click()
    const again = await ask(page, '按原条件重试')
    await expect(cards(again)).toContainText('2,475.85')
    await unpublish()
    await button(cards(again), '预约看房').click()
    await expect(page.locator('.ra-error')).toContainText('已下架')
    await expect(originalCard).toContainText('2,399.55')
    await shots(page, 'desktop-offline')
    const latest = await read(page, tenant.headers, '/sessions/' + sid)
    check(
      !visible(await inventory(tenant.headers)) &&
        latest.messages[1].units[0].monthlyRentFen === 239955 &&
        (await orders(page, tenant.headers)).length === 0,
      '真实下架后旧卡提示不可租，历史仍保留旧租金且没有预约记录',
    )
    evidence.inventoryAuditTenantId = tenant.user
    check(true, '仅搜索与操作核验，保留测试租客编号用于核查零浏览及零推广记录')
  } finally {
    try {
      await unpublish()
      const after = await inventory(tenant.headers)
      check(same(after, original), '本次临时房源已下架，原有可租目录完全一致')
    } finally {
      for (const session of sessions.values())
        await request(null, 'POST', '/api/auth/logout', { refreshToken: session.refreshToken })
    }
  }
}
// Opt-in: only the tracked 24208 service is stopped. Spring, Vite and all data stay in place.
async function restartAndResize(page, tenant) {
  assert.equal(process.platform, 'win32')
  const manage = (...args) =>
    execFileSync(
      'powershell.exe',
      [
        '-NoProfile',
        '-NonInteractive',
        '-File',
        resolve(root, 'infra/scripts/Start-Assistant.ps1'),
        '-TestDatabase',
        ...args,
      ],
      // Never wait for a long-running child to close an inherited parent pipe.
      { cwd: root, windowsHide: true, timeout: 95000, stdio: 'ignore' },
    )
  const fieldBox = field(page)
  for (const [width, height] of [
    [320, 620],
    [844, 390],
    [768, 1024],
    [1366, 768],
  ]) {
    await page.setViewportSize({ width, height })
    await fit(page, '首页 ' + width + '×' + height)
    await shots(page, 'home-' + width)
  }
  await ask(page, '杭州租房，按租金从低到高')
  const firstIds = await sequence(lastAnswer(page))
  const original = (await history(page, tenant.headers))[0].sessionId
  const before = await read(page, tenant.headers, '/sessions/' + original)
  check(
    firstIds.length === 3 && before.messages.at(-1).after.includes('换一批'),
    '可浏览下一批符合条件的库存',
  )
  const second = await ask(page, '换一批')
  const secondIds = await sequence(second)
  check(
    secondIds.length === 3 && !secondIds.some((id) => firstIds.includes(id)),
    '重新核验并排除上一批，未覆盖原卡',
  )
  await shots(page, 'more')
  for (const [width, height] of [
    [320, 620],
    [844, 390],
    [768, 1024],
    [1024, 768],
    [1366, 768],
  ]) {
    await page.setViewportSize({ width, height })
    await expect(page.locator('.ra-feed')).toBeVisible()
    await fit(page, '对话 ' + width + '×' + height)
    await openHistory(page)
    await fit(page, '侧栏 ' + width + '×' + height)
    await expect(button(page.locator('.ra-side'), '返回享租客')).toBeInViewport({ ratio: 1 })
    await shots(page, 'drawer-' + width)
    await page.keyboard.press('Escape')
    await expect(fieldBox).toBeEnabled()
  }
  const text = '把预算降到 3000 元'
  try {
    manage('-Stop')
    await expect
      .poll(async () =>
        page.request.get(agent + '/health', { timeout: 1200 }).then(
          (r) => r.ok(),
          () => false,
        ),
      )
      .toBe(false)
    await fieldBox.fill(text)
    await fieldBox.press('Enter')
    await expect(button(page, '重试本轮')).toBeVisible()
    await expect(fieldBox).toHaveValue(text)
    await expect(button(page, '返回找房')).toBeVisible()
    await expect(cards(page)).toHaveCount(6)
    await shots(page, 'sidecar-down')
    check(
      (await page.request.get(backend + '/api/me', { headers: tenant.headers })).ok(),
      '真实停服后保留草稿、历史和原平台入口，享租客继续响应',
    )
  } finally {
    manage()
  }
  await button(page, '重试本轮').click()
  await expect(answers(page)).toHaveCount(3)
  await expect(page.locator('.ra-error')).toHaveCount(0)
  const after = await read(page, tenant.headers, '/sessions/' + original)
  check(
    after.filters.budget === 3000 &&
      same(after.messages.slice(0, 2), before.messages) &&
      after.messages.filter((m) => m.text === text).length === 1 &&
      !after.messages.some((m) => m.unitIds?.some((id) => id.startsWith('U'))),
    '助手重启后手动重试一次恢复原会话，无样本回退、旧卡丢失或重复消息',
  )
  await shots(page, 'sidecar-up')
}
// One account, two separate browser contexts. The second browser has no local conversation state.
async function reviewHistory(desktop) {
  const account = await signIn(desktop)
  const first = await ask(desktop, '想在杭州找一套整租，月租 4500 元以内，按月租从低到高排。')
  await expect(cards(first)).toHaveCount(3)
  const initial = await sequence(first)
  const sid = (await history(desktop, account.headers))[0].sessionId
  const original = (await read(desktop, account.headers, '/sessions/' + sid)).messages
  const cheaper = await ask(desktop, '把预算降到 3000 元')
  await expect(cards(cheaper)).toHaveCount(2)
  const lower = await sequence(cheaper)
  check(same(lower, initial.slice(0, 2)), '调低预算后保留原顺序的前两项')
  await desktop.reload()
  const verify = async (page, device) => {
    await expect(answers(page)).toHaveCount(2)
    await expect(cards(page)).toHaveCount(5)
    const old = answers(page).first()
    const fresh = answers(page).last()
    check(
      same(await sequence(old), initial) && same(await sequence(fresh), lower),
      device + ' 复原独立的三套和两套推荐',
    )
    await page.waitForFunction(() =>
      [...document.querySelectorAll('.ra-thumb img')].every((img) => img.complete && img.naturalWidth > 0),
    )
    await feed(page).evaluate((node) => (node.scrollTop = node.scrollHeight))
    await fit(page, device + ' 两轮推荐')
    await shots(page, device + '-budget')
    const target = cards(old).last()
    const propertyId = await target.getAttribute('data-property')
    const path = '/homes/' + propertyId + '?unitId=' + initial[2]
    await button(target, '查看详情').click()
    await page.waitForURL(baseURL + path)
    await expect(page.locator('.unit-status').first()).toHaveText('可预约')
    const bookingUrl = new URL(await page.locator('a.unit-book').first().getAttribute('href'), baseURL)
    check(
      bookingUrl.pathname === '/orders' &&
        bookingUrl.searchParams.get('propertyId') === propertyId &&
        bookingUrl.searchParams.get('unitId') === initial[2],
      device + ' 旧卡详情和平台原预约入口都定位到原单元',
    )
    await page.evaluate(() =>
      Promise.all(
        [...document.images]
          .filter((i) => i.getBoundingClientRect().top < innerHeight)
          .map((i) => i.decode().catch(() => {})),
      ),
    )
    await shots(page, device + '-detail')
    await button(page, '返回 AI 找房').click()
    await expect(cards(page)).toHaveCount(5)
  }
  await verify(desktop, 'desktop')
  const mobile = await create(390, 844)
  const other = await signIn(mobile, account.auth)
  const side = await openHistory(mobile, '3000')
  await expect(side.locator('.ra-history-row')).toHaveCount(1)
  await side.locator('.ra-history-row').click()
  await verify(mobile, 'mobile')
  const restored = await read(mobile, other.headers, '/sessions/' + sid)
  check(
    same(restored.messages.slice(0, 2), original) && other.user === account.user,
    '同一账号在全新浏览器上下文恢复桌面历史，首轮消息原样保留',
  )
  const names = await answers(mobile).last().locator('.ra-name strong').allTextContents()
  await expect(await ask(mobile, '第二套呢？')).toContainText(names[1])
  const inventory = (await (await mobile.request.get(backend + '/api/rent-assistant/inventory', {
    headers: other.headers,
  })).json()).data.items
  for (const rent of [3200, 3178]) {
    const expected = inventory.filter((u) => u.city.startsWith('杭州') && u.rentalMode === 'WHOLE' && u.monthlyRentFen <= rent * 100)
      .sort((x,y) => x.monthlyRentFen - y.monthlyRentFen || x.unitId - y.unitId).slice(0,3).map((u) => String(u.unitId))
    const reply = await ask(mobile, '预算调整到 ' + rent + ' 元，按月租从低到高排')
    check(expected.length >= 2 && same(expected, await sequence(reply)), '原预算 ' + rent + ' 与平台最新库存和价格逐一匹配')
  }
  check((await orders(mobile, other.headers)).length === 0, '手机端恢复后可继续引用第二套，全程没有创建订单')
}
async function standalone(page, device) {
  const url = 'http://127.0.0.1:24209/'
  const health = await (await page.request.get(url + 'api/agent/v1/health')).json()
  check(
    health.mode === 'demo' &&
      health.parser === 'local' &&
      health.vectors === 'offline' &&
      health.routes === 'sample' &&
      health.mcp === 'stdio',
    '独立服务使用离线检索和模拟路由',
  )
  await page.goto(url)
  await expect(page.locator('.ra-demo-label')).toContainText('模拟房源与预约')
  await expect(page.locator('.ra-greeting')).toBeVisible()
  await expect(answers(page)).toHaveCount(0)
  await expect(field(page)).toBeEnabled()
  await shots(page, device + '-demo-start')
  const first = await ask(page, '杭州滨江整租，月租不超过3500元')
  await expect(cards(first)).toHaveCount(3)
  const ids = await sequence(first)
  check(
    ids.every((id) => /^U[0-9]+$/.test(id)),
    '独立演示只展示模拟单元并明确标注',
  )
  await fit(page, device + ' 24209')
  await shots(page, device + '-demo')
  await page.reload()
  await expect(cards(page)).toHaveCount(3)
  await button(page, '新对话').click()
  const side = await openHistory(page, '滨江整租')
  await expect(side.locator('.ra-history-row')).toHaveCount(1)
  await shots(page, device + '-demo-history')
  await side.locator('.ra-history-row').click()
  await expect(cards(page)).toHaveCount(3)
  check(same(ids, await sequence(page)), '独立演示刷新、新建和历史搜索后单元顺序稳定')
}
try {
  const page = await create(1440, 900)
  if (!process.argv.includes('--demo')) {
    await verifyEnvironment(page.request)
    const source = await (await page.request.get(agent + '/health')).json()
    check(source.mode === 'enjoyrent' && source.parser === 'local', '真实平台来源、本地解析')
  }
  if (process.argv.includes('--demo')) {
    await standalone(page, 'desktop')
    await standalone(await create(390, 844), 'mobile')
  } else if (process.argv.includes('--review')) {
    await reviewHistory(page)
  } else if (process.argv.includes('--restart')) {
    await restartAndResize(page, await signIn(page))
  } else if (process.argv.includes('--inventory')) {
    await inventoryLifecycle(page, await signIn(page))
  } else {
    const desktop = await first(page, 'desktop')
    const detail = await compareAndReturn(page, desktop, 'desktop')
    const order = await booking(page, desktop, detail, 'desktop', false)
    const mobile = await create(390, 844)
    const phone = await first(mobile, 'mobile')
    const data = await compareAndReturn(mobile, phone, 'mobile')
    await booking(mobile, phone, data, 'mobile', true)
    await networkAndHistory(page, desktop, detail)
    await isolation(page, desktop, detail, order, phone)
  }
  check(!evidence.errors.length, '无浏览器脚本异常')
} catch (e) {
  if (current && !current.isClosed()) {
    await shots(current, 'failure')
    evidence.failed = true
  }
  process.exitCode = 1
  const safe = e.message.replace(/(Bearer |token|password|<input)[^\n]*/gi, '[hidden]').replace(/[\w.-]+@[\w.-]+/g,'[email]')
  console.error(safe.slice(0, 900), e.stack?.split('\n').filter((s) => s.includes('agent-live.mjs')).slice(-3))
} finally {
  evidence.passed = !process.exitCode && !evidence.errors.length
  evidence.accounts = accounts.map((x) => x.user)
  await writeFile(resolve(out, 'report.json'), JSON.stringify(evidence, null, 2))
  await browser.close()
}
