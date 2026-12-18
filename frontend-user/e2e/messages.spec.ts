import { expect, test, type Page } from '@playwright/test'
import { mockConversationSocket } from './conversation-fixture'

const person = { id: 42, username: '小林同学', roles: ['TENANT'] }
const names = [
  '林间的房东',
  '阿禾',
  '小满',
  '慢慢生活',
  '山间有风',
  '想住进晴天里',
  'miao',
  '暮色温柔',
  '一颗橙子',
  '小周',
  '白菊',
  '城市里的小家',
  '住进春天',
  '阿元',
]
const time = '2026-11-24T06:00:00Z'
const conversationItems = names.map((name, i) => ({
  id: i + 2,
  otherUserId: i + 99,
  otherDisplayName: name,
  contextType: 'PROPERTY',
  contextId: i + 7,
  lastMessage: ['好的，周六下午两点见。', '谢谢，我会提前联系您。', '这周末都在，可以提前约时间。'][i % 3],
  lastMessageAt: time,
}))
const text = [
  '你好，看到了你发布的房源，客厅的采光真好。',
  '你好！这套房子是朝南的，下午也有阳光。',
  '请问附近有地铁吗？平时上下班比较在意通勤。',
  '步行大约十分钟就到地铁站，楼下还有便利店和公园，日常生活很方便。',
  '听起来很合适，周六下午可以预约看房吗？',
  '可以的，周六下午我都在，我们可以在预约里确认具体时间。',
  '好的，我稍后提交预约。',
  '好的，周六下午两点见。',
]

/** 使用虚构会话、HTTP响应和原生WebSocket模拟帧验收桌面消息界面。 */
async function fixture(
  page: Page,
  options: { failList?: boolean; failMessages?: boolean; longHistory?: boolean; waitForIdentity?: Promise<void> } = {},
) {
  await page.addInitScript(
    (user) =>
      localStorage.setItem(
        'enjoy-rent.tokens',
        JSON.stringify({ accessToken: 'fixture-access', refreshToken: 'fixture-refresh', user }),
      ),
    person,
  )
  const calls: string[] = []
  const missed: {id:number;senderUserId:number;body:string;createdAt:string}[] = []
  let listFailed = false,
    messageFailed = false
  await page.route('**/api/**', async (route) => {
    const url = new URL(route.request().url()),
      path = url.pathname
    calls.push(path)
    const send = (data: unknown, status = 200) =>
      route.fulfill({
        status,
        json: {
          code: status === 200 ? 0 : 50301,
          message: status === 200 ? '成功' : '服务暂不可用，请重试',
          data,
        },
      })
    if (path === '/api/me') {
      await options.waitForIdentity
      return send(person)
    }
    if (path === '/api/me/unread-counts') return send({messages:0, notifications:0})
    if (/^\/api\/me\/conversations\/\d+\/read$/.test(path)) return send(null)
    if (/^\/api\/conversations\/\d+$/.test(path)) {
      const item=conversationItems.find(c=> c.id===Number(path.split('/').at(-1)))!
      return send({...item,other:{userId:item.otherUserId,chatScope:'OWNER'},contexts:[{type:'PROPERTY',id:item.contextId}],unread:false})
    }
    if (path === '/api/conversations') {
      if (options.failList && !listFailed) {
        listFailed = true
        return send(null, 503)
      }
      return send({ items: conversationItems, total: conversationItems.length, page: 1, size: 20 })
    }
    if (/^\/api\/conversations\/\d+\/messages$/.test(path)) {
      if (options.failMessages && !messageFailed) {
        messageFailed = true
        return send(null, 503)
      }
      const id = Number(path.split('/')[3])
      const count = options.longHistory ? 35 : text.length
      const items = Array.from({ length: count }, (_, i) => ({
        id: (id - 2) * 40 + i + 1,
        senderUserId: i % 2 === 0 ? 42 : id + 97,
        body: id === 2 ? text[i % text.length] : `与${names[id - 2]}的留言 ${i + 1}`,
        createdAt: new Date(new Date(time).getTime() + Math.floor(i / 4) * 600000).toISOString(),
      })).reverse()
      if (id === 2) items.unshift(...missed)
      return send({ items, total: items.length, page: 1, size: 50 })
    }
    return send(null, 404)
  })
  const socket = await mockConversationSocket(page, person.id)
  return { socket, calls, missed }
}

test('直达消息页时路由鉴权完成前不提前连接，页面只建立一条咨询连接', async ({ page }) => {
  let resume!: () => void
  const waitForIdentity = new Promise<void>(resolve => { resume = resolve })
  const { socket, calls } = await fixture(page, { waitForIdentity })
  await page.goto('/messages')
  await expect.poll(() => calls.includes('/api/me')).toBe(true)
  const initialRequests = [...calls]
  resume()
  await expect(page.getByRole('heading', { name: '消息', exact: true })).toBeVisible()
  await expect.poll(() => socket.authentications).toBeGreaterThan(0)
  expect(initialRequests).not.toContain('/api/me/unread-counts')
  expect(socket.attempts).toBe(1)
  expect(socket.workspaces).toEqual(['PERSONAL'])
})

/** 用整行会话入口选择联系人。 */
async function selectFirst(page: Page) {
  await page.getByTitle('与林间的房东的对话', { exact: true }).click()
  await expect(page.getByRole('log')).toContainText('客厅的采光真好')
}

test('消息页复用全局侧栏，左右分栏显示真实会话摘要和聊天，输入区只有纸飞机发送', async ({ page }) => {
  await page.setViewportSize({ width: 1440, height: 960 })
  await fixture(page)
  await page.goto('/messages')
  await expect(page.getByRole('heading', { name: '消息', exact: true })).toBeVisible()
  await expect(page.locator('.discovery-sidebar')).toHaveCount(1)
  await expect(page.getByRole('link', { name: '消息', exact: true })).toHaveClass(/is-current/)
  await expect(page.getByTitle('与林间的房东的对话', { exact: true })).toContainText('周六下午两点见')
  await selectFirst(page)
  const button = page.getByRole('button', { name: '发送', exact: true })
  await expect(button.locator('svg')).toBeVisible()
  await expect(button).toBeDisabled()
  await expect(page.getByRole('button', { name: /表情/ })).toHaveCount(0)
  await page.getByLabel('文字留言', { exact: true }).fill('好的，周六下午两点见！')
  await expect(button).toBeEnabled()
  await page.getByLabel('文字留言', { exact: true }).blur()
  await page.getByRole('log').evaluate((element) => {
    element.scrollTop = 0
  })
  await page.screenshot({ path: test.info().outputPath('enjoy-rent-messages-desktop.png'), animations: 'disabled' })
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
})

test('按钮和Enter通过WebSocket发送，Shift+Enter换行，输入法确认不发送', async ({ page }) => {
  const { socket } = await fixture(page)
  await page.goto('/messages')
  await selectFirst(page)
  const input = page.getByLabel('文字留言', { exact: true }),
    button = page.getByRole('button', { name: '发送', exact: true })
  await input.fill('周末方便看房吗？')
  await input.dispatchEvent('keydown', { key: 'Enter', code: 'Enter', isComposing: true })
  expect(socket.commands).toHaveLength(0)
  await expect(input).toHaveValue('周末方便看房吗？')
  await button.click()
  await expect.poll(() => socket.commands.length).toBe(1)
  expect(socket.commands[0]).toMatchObject({
    type: 'SEND_MESSAGE',
    conversationId: 2,
    body: '周末方便看房吗？',
    requestId: expect.stringMatching(/^[a-f0-9-]{36}$/),
  })
  await expect(input).toHaveValue('')
  await expect(input).toBeFocused()
  await expect(button).toBeDisabled()
  await input.fill('第一行')
  await input.press('Shift+Enter')
  await input.pressSequentially('第二行')
  expect(socket.commands).toHaveLength(1)
  await input.press('Enter')
  await expect.poll(() => socket.commands.length).toBe(2)
  expect(socket.commands[1]!.body).toBe('第一行\n第二行')
  await expect(page.getByRole('log').getByText('第一行\n第二行', { exact: true })).toHaveCount(1)
})

test('切换会话分别保留草稿，并将消息发送给当前选中的对方', async ({ page }) => {
  const { socket } = await fixture(page)
  await page.goto('/messages')
  await selectFirst(page)
  const input = page.getByLabel('文字留言', { exact: true })
  await input.fill('给房东的未发送草稿')
  await page.getByTitle('与阿禾的对话', { exact: true }).click()
  await expect(page.getByRole('log')).toContainText('与阿禾的留言')
  await expect(input).toHaveValue('')
  await input.fill('给阿禾的草稿')
  await page.getByTitle('与林间的房东的对话', { exact: true }).click()
  await expect(input).toHaveValue('给房东的未发送草稿')
  await page.getByRole('button', { name: '发送', exact: true }).click()
  await expect.poll(() => socket.commands.length).toBe(1)
  expect(socket.commands[0]!.conversationId).toBe(2)
  await page.getByTitle('与阿禾的对话', { exact: true }).click()
  await expect(input).toHaveValue('给阿禾的草稿')
})

test('会话列表与聊天分别滚动，顶栏和发送区固定，新消息不打断历史阅读', async ({ page }) => {
  await page.setViewportSize({ width: 1280, height: 800 })
  const { socket } = await fixture(page, { longHistory: true })
  await page.goto('/messages')
  await selectFirst(page)
  const fixed = [
    page.locator('.discovery-sidebar'),
    page.locator('.messages-thread-heading'),
    page.locator('.messages-composer-wrap'),
  ]
  const before = await Promise.all(fixed.map((item) => item.boundingBox()))
  const log = page.getByRole('log')
  await log.evaluate((el) => {
    el.scrollTop = 0
    el.dispatchEvent(new Event('scroll'))
  })
  socket.push({
    type: 'NEW_MESSAGE',
    conversationId: 2,
    requestId: 'incoming-message',
    message: { id: 999, senderUserId: 99, body: '这是一条刚收到的新消息', createdAt: time },
  })
  await expect(page.getByRole('button', { name: '有新留言，查看最新' })).toBeVisible()
  expect(await log.evaluate((el) => el.scrollTop)).toBe(0)
  const list = page.locator('.messages-conversations')
  await list.evaluate((el) => {
    el.scrollTop = 500
  })
  expect(await list.evaluate((el) => el.scrollTop)).toBeGreaterThan(100)
  expect(await Promise.all(fixed.map((item) => item.boundingBox()))).toEqual(before)
  expect(await page.evaluate(() => window.scrollY)).toBe(0)
  await page.getByRole('button', { name: '有新留言，查看最新' }).click()
  await expect(page.getByRole('log').getByText('这是一条刚收到的新消息', { exact: true })).toBeVisible()
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
})

test('读取留言失败可重试且保留当前草稿', async ({ page }) => {
  await fixture(page, { failMessages: true })
  await page.goto('/messages')
  await page.getByTitle('与林间的房东的对话', { exact: true }).click()
  await expect(page.getByRole('alert')).toContainText('请重试')
  const input = page.getByLabel('文字留言', { exact: true })
  await input.fill('重试时保留这段文字')
  await page.getByRole('button', { name: '重新加载留言', exact: true }).click()
  await expect(page.getByRole('log')).toContainText('客厅的采光真好')
  await expect(input).toHaveValue('重试时保留这段文字')
})

test('旧文字咨询地址继续打开独立消息页，空白消息不能发送', async ({ page }) => {
  const { socket } = await fixture(page)
  await page.goto('/service?tab=conversations')
  await expect(page).toHaveURL('/messages')
  await selectFirst(page)
  await page.getByLabel('文字留言', { exact: true }).fill('   ')
  await expect(page.getByRole('button', { name: '发送', exact: true })).toBeDisabled()
  await page.getByLabel('文字留言', { exact: true }).press('Enter')
  expect(socket.commands).toHaveLength(0)
})

test('订阅恢复后补齐漏收的消息，随后重复投递只显示一次且保留草稿', async ({ page }) => {
  const { socket, missed } = await fixture(page)
  await page.goto('/messages')
  await selectFirst(page)
  const draft = page.getByLabel('文字留言', { exact: true })
  await draft.fill('还没有发送的回复')
  const message = { id: 1005, senderUserId: 99, body: '在订阅暂停时收到的留言', createdAt: time }
  missed.push(message)
  socket.push({ type: 'SYNC_REQUIRED' })
  const bubble = page.getByRole('log').getByText(message.body, { exact: true })
  await expect(bubble).toHaveCount(1)
  socket.push({ type: 'NEW_MESSAGE', conversationId: 2, message })
  await expect(bubble).toHaveCount(1)
  await expect(draft).toHaveValue('还没有发送的回复')
})

test.describe('手机消息', () => {
  test.use({ viewport: { width: 390, height: 844 }, hasTouch: true })
  test('返回会话列表后重新打开同一对话，草稿保留，同屏不挤占输入区', async ({ page }) => {
    await fixture(page)
    await page.goto('/messages')
    const first = page.getByTitle('与林间的房东的对话', { exact: true })
    await first.tap()
    await expect(first).toBeHidden()
    const input = page.getByLabel('文字留言', { exact: true })
    await input.fill('周日上午也可以。')
    await expect(input).toBeInViewport()
    await page.getByRole('button', { name: '返回会话列表' }).tap()
    await expect(first).toBeVisible()
    await expect(input).toBeHidden()
    await first.tap()
    await expect(input).toHaveValue('周日上午也可以。')
    await page.getByRole('button', { name: '发送', exact: true }).tap()
    await expect(page.getByRole('log')).toContainText('周日上午也可以。')
  })
})
