// 真实同源标签复现退出回执迟到和跨标签锁等待，不替换请求、响应内容或登录凭证。
import { chromium, expect } from '@playwright/test'
import { readFile } from 'node:fs/promises'
import { resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { parseEnv } from 'node:util'
import { createLogger, createServer } from 'vite'
import { observeConversationAuth } from './windows-conversation-live.mjs'

const root = fileURLToPath(new URL('../../', import.meta.url))
const config = parseEnv(await readFile(resolve(root, '.env'), 'utf8'))
const backend = 'http://127.0.0.1:18088'
const health = await fetch(backend + '/actuator/health/infra', {
  redirect: 'error',
  signal: AbortSignal.timeout(5000),
})
const { components } = await health.json()
if (
  !health.ok ||
  !['db', 'redis', 'cachePermit'].every((name) => components?.[name]?.status === 'UP') ||
  !config.DEMO_PASSWORD ||
  !config.MYSQL_TEST_DATABASE?.startsWith('enjoy_rent_test')
)
  throw new Error('隔离后端或演示配置未就绪')
process.env.ENJOY_BACKEND_PORT = '18088'
const button = (page, name) => page.getByRole('button', { name, exact: true })

async function exercise(browser, admin) {
  const client = admin ? 'admin' : 'user'
  const directory = resolve(root, 'frontend-' + client)
  const port = admin ? 5274 : 5273
  const path = admin ? '/accounts' : '/wallet'
  const key = admin ? 'enjoy-rent.admin.tokens' : 'enjoy-rent.tokens'
  const errors = []
  const logger = createLogger()
  const logError = logger.error.bind(logger)
  logger.error = (message, options) => {
    errors.push('Vite')
    logError(message, options)
  }
  const server = await createServer({
    customLogger: logger,
    root: directory,
    configFile: resolve(directory, 'vite.config.ts'),
    cacheDir: resolve(root, '.local/session-vite-' + client),
    server: { host: '127.0.0.1', port, strictPort: true, hmr: false },
  })
  const context = await browser.newContext({
    baseURL: 'http://127.0.0.1:' + port,
    viewport: { width: 1440, height: 960 },
    locale: 'zh-CN',
    timezoneId: 'Asia/Shanghai',
  })
  context.setDefaultTimeout(12000)
  const issued = []
  const observers = new Map()
  const sockets = new Set()
  let authenticated = 0
  let closed = 0
  let phase = '启动'
  // HTTP 空闲不表示咨询连接已认证。先登记期望，再触发本次登录或导航。
  function nextConnection(page) {
    if (admin) return async () => {}
    const ready = observers.get(page)()
    return async () => {
      await ready('PERSONAL')
      authenticated++
    }
  }
  async function tab() {
    const page = await context.newPage()
    if (!admin)
      observers.set(
        page,
        observeConversationAuth(page, (issue) => errors.push(issue)),
      )
    page.on('websocket', (socket) => {
      if (new URL(socket.url()).pathname !== '/ws/conversations') return
      sockets.add(socket)
      socket.once('close', () => closed++)
    })
    page.on('pageerror', () => errors.push('页面脚本'))
    page.on('console', (msg) => {
      if (msg.type() === 'error') errors.push('控制台')
    })
    page.on('response', (res) => {
      if (res.status() >= 400) errors.push('HTTP ' + res.status())
    })
    page.on('requestfailed', (request) => {
      if (request.failure()?.errorText !== 'net::ERR_ABORTED') errors.push('网络')
    })
    await page.goto('/login')
    await expect(page.getByLabel('用户名', { exact: true })).toBeVisible()
    return page
  }
  async function signIn(page, username) {
    const connected = nextConnection(page)
    await page.getByLabel('用户名', { exact: true }).fill(username)
    await page.getByLabel('密码', { exact: true }).fill(config.DEMO_PASSWORD)
    const [reply] = await Promise.all([
      page.waitForResponse((r) => new URL(r.url()).pathname === '/api/auth/login'),
      button(page, admin ? '登录管理端' : '登录').click(),
    ])
    const session = (await reply.json()).data
    if (reply.status() !== 200 || session?.user?.username !== username) throw new Error()
    if (JSON.parse(Buffer.from(session.accessToken.split('.')[1], 'base64url')).iss !== 'enjoy-rent-browser')
      throw new Error()
    issued.push(session)
    await page.waitForURL((url) => url.pathname === (admin ? '/overview' : '/'))
    await page.waitForLoadState('networkidle')
    await connected()
    return session
  }
  async function identity(session, status) {
    const reply = await fetch(backend + '/api/me', {
      headers: { Authorization: 'Bearer ' + session.accessToken },
      redirect: 'error',
      signal: AbortSignal.timeout(5000),
    })
    const data = await reply.json()
    if (reply.status !== status || (status === 200 && (data.code !== 0 || data.data.id !== session.user.id)))
      throw new Error()
  }
  async function expectPreserved(first, active) {
    await expect(first.locator(admin ? 'main > [role="alert"]' : '.global-alert')).toContainText(
      '登录状态已变化',
    )
    await expect(first).toHaveURL(path)
    const preserved = await first.evaluate(
      ({ name, expected }) => {
        const value = JSON.parse(localStorage.getItem(name) || 'null')
        return value?.refreshToken === expected
      },
      { name: key, expected: active.refreshToken },
    )
    if (!preserved) throw new Error()
    await identity(active, 200)
    if (!admin) await expect(button(first, '模拟充值')).toBeVisible()
  }
  async function clickLogout(page) {
    if (!admin) await button(page, '更多').click()
    await button(page, admin ? '退出管理端' : '退出登录').click()
  }
  async function checkQueuedLogout(first, second, active) {
    phase = '等待跨标签锁时同账号重新登录'
    const connected = nextConnection(first)
    await first.reload()
    await connected()
    await second.goto('/login')
    await Promise.all([first.waitForLoadState('networkidle'), second.waitForLoadState('networkidle')])
    const lock = admin ? 'enjoy-rent-admin-refresh' : 'enjoy-rent-refresh'
    let sent = 0
    first.on('request', (request) => {
      if (new URL(request.url()).pathname === '/api/auth/logout') sent++
    })
    // 持有真实 Web Lock，观察待处理队列，避免依赖浏览器和服务端的相对速度。
    await first.evaluate(
      ({ lock, key }) =>
        new Promise((ready) => {
          const previous = JSON.parse(localStorage.getItem(key)).refreshToken
          window.addEventListener('storage', (event) => {
            if (event.key === key && event.newValue && JSON.parse(event.newValue).refreshToken !== previous)
              document.documentElement.dataset.relogin = 'true'
          })
          void navigator.locks.request(
            lock,
            () =>
              new Promise((release) => {
                window.addEventListener('release-logout-lock', release, { once: true })
                ready()
              }),
          )
        }),
      { lock, key },
    )
    let next
    try {
      await clickLogout(first)
      await first.waitForFunction(
        async (name) => (await navigator.locks.query()).pending.some((item) => item.name === name),
        lock,
      )
      next = await signIn(second, active.user.username)
      if (active.user.id !== next.user.id || active.refreshToken === next.refreshToken) throw new Error()
      await expect(first.locator('html')).toHaveAttribute('data-relogin', 'true')
    } finally {
      await first.evaluate(() => window.dispatchEvent(new Event('release-logout-lock')))
    }
    phase = '排队退出不得撤销同一账号的新登录'
    await expectPreserved(first, next)
    await identity(active, 200)
    if (sent !== 0) throw new Error()
    phase = '由新登录主动退出并确认两个标签同步退出'
    const [reply] = await Promise.all([
      second.waitForResponse((r) => new URL(r.url()).pathname === '/api/auth/logout'),
      clickLogout(second),
    ])
    if (reply.status() !== 200 || (await reply.json()).code !== 0) throw new Error()
    await first.waitForURL((url) => url.pathname === '/login')
    await second.waitForURL((url) => url.pathname === (admin ? '/login' : '/'))
    for (const page of [first, second]) {
      await page.waitForFunction((name) => localStorage.getItem(name) === null, key)
      await page.waitForLoadState('networkidle')
    }
    await identity(next, 401)
    await identity(active, 200)
    phase = '退出后逐条检查咨询连接关闭'
    await expect.poll(() => closed).toBe(sockets.size)
    if (sent !== 0 || sockets.size !== (admin ? 0 : 6) || authenticated !== sockets.size) throw new Error()
  }
  try {
    await server.listen()
    phase = '同源双标签登录'
    const first = await tab()
    const second = await tab()
    const old = await signIn(first, admin ? 'demo_admin' : 'demo_tenant')
    const opened = nextConnection(first)
    await first.goto(path)
    await first.waitForLoadState('networkidle')
    await opened()
    await identity(old, 200)
    phase = '等待旧会话真实退出回执'
    await first.evaluate((name) => {
      const original = window.fetch.bind(window)
      const previous = localStorage.getItem(name)
      window.addEventListener('storage', (event) => {
        if (event.key === name && event.newValue && previous !== event.newValue)
          document.documentElement.dataset.newSession = 'true'
      })
      window.fetch = async (input, options) => {
        if (input !== '/api/auth/logout') return original(input, options)
        window.fetch = original
        const response = await original(input, options)
        document.documentElement.dataset.logoutStatus = String(response.status)
        await new Promise((resume) => window.addEventListener('deliver-logout', resume, { once: true }))
        return response
      }
    }, key)
    await clickLogout(first)
    await expect(first.locator('html')).toHaveAttribute('data-logout-status', '200')
    await identity(old, 401)
    phase = '另一标签建立独立新会话'
    const switched = nextConnection(first)
    const active = await signIn(second, admin ? 'demo_admin' : 'demo_owner')
    await switched()
    if (old.refreshToken === active.refreshToken || (old.user.id === active.user.id) !== admin)
      throw new Error()
    await expect(first.locator('html')).toHaveAttribute('data-new-session', 'true')
    await identity(active, 200)
    phase = '旧回执不得改变新会话及当前页面'
    await first.evaluate(() => window.dispatchEvent(new Event('deliver-logout')))
    await expectPreserved(first, active)
    await checkQueuedLogout(first, second, active)
    phase = '检查非预期响应和页面错误'
    if (errors.length) throw new Error()
  } catch {
    // 不输出 Playwright 的表单值、请求头、凭证和账号信息。
    console.error('SESSION_ERROR', client, phase, ...errors.slice(0, 3))
    return false
  } finally {
    await context.close()
    await server.close()
    for (const session of issued) {
      const reply = await fetch(backend + '/api/auth/logout', {
        method: 'POST',
        redirect: 'error',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ refreshToken: session.refreshToken }),
        signal: AbortSignal.timeout(5000),
      })
      if (!reply.ok || (await reply.json()).code !== 0) throw new Error('隔离会话退出失败')
      await identity(session, 401)
    }
  }
  if (errors.length || closed !== sockets.size || authenticated !== sockets.size) {
    console.error('SESSION_ERROR', client, '关闭期间出现异常', ...errors.slice(0, 3))
    return false
  }
  if (!admin)
    console.log(
      'SESSION_SOCKET',
      client,
      'opened',
      sockets.size,
      'authenticated',
      authenticated,
      'closed',
      closed,
      'issues 0',
    )
  console.log('SESSION_CLOSE', client, 'logout 200 previous 200 current 401 tabs 2 issues 0')
  console.log('SESSION_LIVE', client, 'logout 200 previous 401 current 200 preserved cleaned 401 issues 0')
  console.log('SESSION_QUEUE', client, 'requests 0 previous 200 current 200 preserved cleaned 401 issues 0')
  return true
}

const browser = await chromium.launch({ channel: process.platform === 'win32' ? 'msedge' : undefined })
try {
  for (const admin of [false, true]) {
    if (!(await exercise(browser, admin))) process.exitCode = 1
  }
} finally {
  await browser.close()
}
