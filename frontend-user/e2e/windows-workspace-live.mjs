// 仅针对项目的本机隔离环境。无 API 拦截、录屏、trace 和登录态导出。
import { chromium, expect } from '@playwright/test'
import { inspectPartnership } from './windows-partnership-live.mjs'
import { observeConversationAuth } from './windows-conversation-live.mjs'
import { inspectReadingControls } from './windows-reading-controls.mjs'
import { mkdir, writeFile } from 'node:fs/promises'
import { baseURL, evidenceRoot, checkIsolation, demoPassword, shield, uniqueRun } from './lab-live.mjs'
import { resolve } from 'node:path'

await checkIsolation(baseURL)
const out = resolve(evidenceRoot, 'workspace', uniqueRun())
await mkdir(out, { recursive: true })
const profiles = {
  public: {
    home: '/', find: '/find', login: '/login', missing: '/invalid-demo-link',
  },
  tenant: {
    me: '/me', profile: '/me/profile', favorites: '/favorites', coupons: '/me/coupons',
    booking: '/orders', intent: '/orders?kind=intents', lease: '/orders?kind=leases',
    bookingNew: '/orders?new=1', deposits: '/service?tab=deposits', wallet: '/wallet',
    report: '/reports', messages: '/messages', notifications: '/notifications', business: '/service',
    compose: '/posts/new', onboarding: '/owner-application', creatorApply: '/creator-application',
    legacyBookings: '/bookings', legacyContracts: '/contracts',
  },
  owner: {
    desk: '/owner', catalog: '/owner/properties', create: '/owner/properties/new',
    appointments: '/owner/bookings', followup: '/owner/bookings?tab=intents',
    ownerRewards: '/owner/bookings?tab=rewards', contracts: '/owner/contracts',
    campaigns: '/owner/coupons', partnerships: '/owner/cooperations', budget: '/owner/wallet',
    conversations: '/owner/messages',
  },
  creator: {
    overview: '/creator', posts: '/creator/posts', publish: '/creator/publish',
    offers: '/creator/cooperations', discover: '/creator/discover', rewards: '/creator/rewards',
    funds: '/creator/wallet', chat: '/creator/messages',
  },
}
const roles = process.argv.slice(2)
const selected = roles.length ? roles : Object.keys(profiles)
if (!selected.every(role => Object.hasOwn(profiles, role))) throw new Error('角色参数无效')
const widths = (process.env.ENJOY_WIDTHS || '390,1440').split(',').map(Number)
if (!widths.every(width => Number.isSafeInteger(width) && width > 0)) throw new Error('巡检宽度无效')
const requestedPages = process.env.ENJOY_PAGES?.split(',').map(name => name.trim())
const detailPages = {
  public: ['post', 'author', 'unit'],
  tenant: [],
  owner: ['ownerEdit', 'ownerPost', 'ownerAuthor'],
  creator: ['creatorPost', 'creatorAuthor'],
}
const pageNames = new Set(selected.flatMap(role =>
  [...Object.keys(profiles[role]), ...detailPages[role]]))
if (requestedPages?.some(page => !pageNames.has(page))) throw new Error('所选角色没有对应的页面')
const colorScheme = process.env.ENJOY_THEME === 'dark' ? 'dark' : 'light'
const output = [], network = {}
const redirects = []
const drawers = []
const browser = await chromium.launch({ channel: process.platform === 'win32' ? 'msedge' : undefined })
const issues = []
const record = (role, page, width, label) => issues.push({ role, page, width, label })
console.log('用户端页面验收目录', out)
try {
  for (const role of selected) {
    const context = await browser.newContext({ baseURL, locale: 'zh-CN', timezoneId: 'Asia/Shanghai', colorScheme })
    const page = await context.newPage()
    // 浏览器主动发出的布局循环事件不一定被 Playwright 当作脚本异常。
    await page.addInitScript(() => {
      window.addEventListener('error', event => {
        if (event.message?.includes('ResizeObserver')) document.documentElement.dataset.resizeError = 'true'
      })
    })
    let active = 'login'
    let size = 0
    page.on('pageerror', () => record(role, active, size, 'pageerror'))
    page.on('console', (msg) => {
      if (msg.type() !== 'error') return
      const category = ['Failed to load resource', 'WebSocket', 'TypeError', 'ReferenceError', 'SyntaxError', 'Content Security Policy']
        .find(type => msg.text().includes(type)) || '其他'
      record(role, active, size, 'console.error ' + category)
    })
    page.on('response', (response) => {
      if (new URL(response.url()).pathname.startsWith('/api/')) {
        const key = [role, active, response.request().method(), response.status()].join('/')
        network[key] = (network[key] || 0) + 1
      }
      if (response.status() >= 400) {
        const path = new URL(response.url()).pathname.replaceAll(/\d+/g, '#')
        record(role, active, size, response.status() + ' ' + path)
      }
    })
    page.on('requestfailed', request => {
      if (request.failure()?.errorText !== 'net::ERR_ABORTED') {
        record(role, active, size, '请求失败 ' + new URL(request.url()).pathname.replaceAll(/\d+/g, '#'))
      }
    })
    const nextAuth = observeConversationAuth(page, label => record(role, active, size, label))
    const workspaceFor = path => /^\/owner(?:\/|$)/.test(path) ? 'OWNER' :
      /^\/creator(?:\/|$)/.test(path) ? 'CREATOR' : 'PERSONAL'
    if (role !== 'public') {
      const loginAuth = nextAuth()
      if (!demoPassword()) throw new Error('缺少本机演示账号配置')
      await page.goto('/login')
      await page.getByLabel('用户名', { exact: true }).fill('demo_' + role)
      await page.getByLabel('密码', { exact: true }).fill(demoPassword()).catch(() => {
        throw new Error('未能填写本地演示密码')
      })
      const logged = page.waitForResponse(r => new URL(r.url()).pathname === '/api/auth/login')
      await page.getByRole('button', { name: '登录', exact: true }).click()
      if (!(await logged).ok()) throw new Error(role + ' 登录失败')
      await page.waitForURL(baseURL + '/')
      await loginAuth()
    }
    const routes = { ...profiles[role] }
    const details = {}
    let example
    if (detailPages[role].some(name => !requestedPages || requestedPages.includes(name))) {
      const { data } = await (await page.request.get('/api/discovery/posts?page=1&size=12')).json()
      example = data?.items?.find(item => item.authorUsername === 'demo_creator' && item.cardActive &&
        [item.id, item.authorUserId, item.propertyId, item.unitId, item.cooperationId].every(id => Number.isSafeInteger(id) && id > 0))
      if (!example) throw new Error('缺少可巡检的演示推广帖子和上架房源')
      const prefix = role === 'public' ? '' : '/' + role
      const post = role === 'public' ? 'post' : role + 'Post'
      const author = role === 'public' ? 'author' : role + 'Author'
      routes[post] = prefix + '/posts/' + example.id
      routes[author] = prefix + '/users/' + example.authorUserId
      details[post] = ['/api/posts/' + example.id, 'id', example.id, '.single-post-page h1']
      details[author] = ['/api/users/' + example.authorUserId + '/home', 'userId', example.authorUserId, '.user-home-header h1']
      if (role === 'public') routes.unit = '/homes/' + example.propertyId + '?unitId=' + example.unitId
      if (role === 'owner') {
        routes.ownerEdit = '/owner/properties/' + example.propertyId + '/edit'
        details.ownerEdit = ['/api/owner/properties/' + example.propertyId, 'id', example.propertyId, '.property-editor form']
      }
    }
    for (const [name, path] of Object.entries(routes)) {
      if (requestedPages && !requestedPages.includes(name)) continue
      const pageAuth = nextAuth()
      active = name
      size = widths[0]
      await page.setViewportSize({ width: size, height: size > 600 ? 960 : 844 })
      // 动态详情必须命中对应业务记录，避免将空白页、加载占位或通用错误页计作通过。
      if (details[name]) {
        const [api, field, id, selector] = details[name]
        const [response] = await Promise.all([
          page.waitForResponse(r => new URL(r.url()).pathname === api && r.request().method() === 'GET'),
          page.goto(path),
        ])
        if (!response.ok() || (await response.json()).data?.[field] !== id) throw new Error('详情编号不一致 ' + name)
        await expect(page.locator(selector).first()).toBeVisible()
        if (name === 'ownerEdit') await expect(page.getByLabel('详细地址')).toHaveAttribute('readonly', '')
      } else await page.goto(path)
      await page.locator('main').waitFor({ state: 'visible' })
      await page.waitForLoadState('networkidle', { timeout: 6000 }).catch(() => {})
      if (role !== 'public') await pageAuth(workspaceFor(path))
      await page.evaluate(() => document.fonts.ready)
      const arrived = new URL(page.url())
      const expectedPath = ({ deposits: '/me/transactions', report: '/me/cases' })[name] ?? path.split('?')[0]
      if (arrived.pathname !== expectedPath || (name === 'deposits' && arrived.searchParams.get('origin') !== 'DEPOSIT')) {
        record(role, active, size, '意外跳转 ' + new URL(page.url()).pathname)
        continue
      }
      for (const width of widths) {
        size = width
        await page.setViewportSize({ width, height: width > 600 ? 960 : 844 })
        await page.evaluate(() => new Promise(done => requestAnimationFrame(() => requestAnimationFrame(done))))
        const metrics = await page.evaluate(() => {
          const root = document.documentElement
          const main = document.querySelector('main')
          const label = el => el.tagName.toLowerCase() + '.' + [...el.classList].slice(0, 2).join('.')
          const prominent = [...document.querySelectorAll('main *:not(svg *,dialog *,option), .ow-topbar, .cw-topbar')]
            .filter(el => {
              const b = el.getBoundingClientRect()
              if (!b.width || !b.height || b.width < 2 || b.height < 2 || getComputedStyle(el).visibility === 'hidden') return false
              if (b.right <= innerWidth + 2 && b.left >= -2) return false
              let parent = el.parentElement
              while (parent && parent !== main) {
                if (['auto', 'scroll'].includes(getComputedStyle(parent).overflowX) && parent.scrollWidth > parent.clientWidth) return false
                parent = parent.parentElement
              }
              return true
            }).map(element => label(element.parentElement) + ' > ' + label(element))
          const recordFields = [...main.querySelectorAll(
            '.ow-home-row .ow-row-copy strong, .ow-record-row .ow-row-copy > *, ' +
            '.cd-card-title h2, .cd-meta span, .cd-owner > span:last-child, ' +
            '.cm-table-wrap .cm-cell-title, .cm-table-wrap .cm-post-copy h3',
          )].filter(el => el.clientWidth && el.clientHeight && getComputedStyle(el).visibility !== 'hidden')
          return {
            recordFields: recordFields.length,
            clippedFields: recordFields.filter(el =>
              el.scrollWidth > el.clientWidth + 1 || el.scrollHeight > el.clientHeight + 1).length,
            resizeError: root.dataset.resizeError === 'true',
            documentOverflow: Math.max(0, root.scrollWidth - root.clientWidth),
            mainOverflow: Math.max(0, main.scrollWidth - main.clientWidth),
            creatorTableOverflow: Math.max(0, ...Array.from(main.querySelectorAll('.cm-table-wrap'),
              el => el.scrollWidth - el.clientWidth)),
            outside: [...new Set(prominent)].slice(0, 9),
            alerts: [...document.querySelectorAll('[role=alert]')].filter(el => el.getBoundingClientRect().height > 0).length,
            brokenImages: [...document.images].filter(image => image.complete && !image.naturalWidth && image.src).length,
            hasMainContent: Boolean(main.innerText.trim()),
          }
        })
        if (['author', 'ownerAuthor', 'creatorAuthor'].includes(name) && width <= 390) {
          const profile = await page.locator('.user-home-header').evaluate(el => ({
            avatarWidth: el.querySelector('.user-home-avatar').getBoundingClientRect().width,
            bioWidth: el.querySelector('.user-home-bio').getBoundingClientRect().width,
          }))
          if (profile.avatarWidth > 86 || profile.bioWidth < width - 72)
            record(role, active, width, '作者主页头像或简介宽度异常')
        }
        if (['business', 'post', 'ownerPost', 'creatorPost'].includes(name)) {
          const controls = await page.evaluate(inspectReadingControls, name === 'business' ? 'notice' : 'post')
          metrics.controls = controls
          metrics.clippedFields += controls.errors.length
        }
        const result = { role, page: name, width, colorScheme, ...metrics }
        output.push(result)
        if (metrics.resizeError || metrics.documentOverflow > 1 || metrics.mainOverflow > 1 ||
            metrics.creatorTableOverflow > 0 || metrics.clippedFields || metrics.outside.length ||
            (['desk', 'partnerships', 'posts', 'offers', 'discover'].includes(name) && !metrics.recordFields) ||
            metrics.alerts || metrics.brokenImages || !metrics.hasMainContent)
          record(role, active, width, '页面异常')
        await page.screenshot({
          path: resolve(out, role + '-' + name + '-' + width + '.png'),
          ...shield(page),
        })
        if (name === 'partnerships' || name === 'discover') {
          const screenshot = resolve(out, role + '-' + name + '-drawer-' + width + '.png')
          const measurement = await inspectPartnership(page, role, screenshot)
          drawers.push({ role, page: name, width, colorScheme, ...measurement })
          if (measurement.viewportOverflow || measurement.bodyOverflow || measurement.clipped ||
              !measurement.fields || measurement.writes)
            record(role, active, width, '合作抽屉内容或操作异常')
        }
      }
      console.log(role, name, '已检查')
    }
    // 旧书签与角色保护单列，不把跳转当成新增页面。
    if (!requestedPages && colorScheme === 'light') {
      const links = {
        public: [
          ['/community', '/'],
          ['/orders', '/login', { redirect: '/orders' }],
        ],
        tenant: [
          ['/me/settings', '/me/profile'],
          ['/service?tab=conversations', '/messages'],
          ['/service?tab=profile', '/me/profile'],
          ['/service?tab=cases', '/me/cases'],
          ['/reports', '/me/cases'],
          ['/service?tab=deposits', '/me/transactions', { origin: 'DEPOSIT' }],
          ['/service?tab=favorites&kind=properties', '/favorites', { tab: 'properties' }],
          ['/owner', '/owner-application'],
          ['/creator', '/creator-application'],
        ],
        owner: [
          ['/my-properties', routes.catalog],
          ['/my-properties/new', routes.create],
          ['/my-properties/' + example?.propertyId + '/edit', routes.ownerEdit],
        ],
        creator: [
          ['/community?tab=cooperations', routes.offers, { tab: 'cooperations' }],
          ['/creator-application', routes.offers],
          ['/creator/cooperations?unitId=' + example?.unitId, routes.discover, { unitId: String(example?.unitId) }],
        ],
      }
      for (const [source, target, expected = {}] of links[role]) {
        const redirectAuth = nextAuth()
        active = source
        await page.goto(source)
        await page.waitForURL(url => url.pathname === target &&
          url.searchParams.size === Object.keys(expected).length &&
          Object.entries(expected).every(([key, value]) => url.searchParams.get(key) === value))
        await page.locator('main').waitFor({ state: 'visible' })
        await page.waitForLoadState('networkidle', { timeout: 8000 })
        await expect(page.locator('main [role=alert]:visible')).toHaveCount(0)
        await expect(page.locator('main')).not.toContainText('这个页面还没有入住')
        if (role !== 'public') await redirectAuth(workspaceFor(target))
        if (source.startsWith('/creator/cooperations?unitId=')) {
          const detail = page.getByRole('dialog', { name: '合作详情' })
          await expect(detail).toBeVisible()
          await expect(detail).toContainText('合作 #' + example.cooperationId + ' · 生效中')
          await expect(detail.getByRole('link', { name: '发布推广帖' }))
            .toHaveAttribute('href', '/creator/publish?cooperationId=' + example.cooperationId)
          await expect(detail.getByRole('button', { name: '联系房东' })).toBeVisible()
          const title = detail.locator('.cm-cell-title')
          expect(await title.evaluate(el => el.scrollWidth <= el.clientWidth && el.scrollHeight <= el.clientHeight),
            '原出租对象名称需完整显示').toBe(true)
          await expect(page.getByRole('button', { name: '提交合作申请' })).toHaveCount(0)
          await page.screenshot({ path: resolve(out, 'creator-current-cooperation.png'), ...shield(page) })
          await detail.getByRole('button', { name: '关闭抽屉' }).click()
        }
        redirects.push({ role, source, target })
      }
    }
    if (role !== 'public') {
      const profileAuth = nextAuth()
      active = 'logout'
      await page.goto('/me')
      await profileAuth()
      await expect(page.locator('.user-home-header')).toBeVisible()
      await page.getByRole('button', { name: '更多', exact: true }).click()
      await page.getByRole('button', { name: '退出登录' }).click()
      await expect(page).toHaveURL(baseURL + '/')
      await expect(page.getByRole('link', { name: '登录 / 注册' })).toBeVisible()
    }
    await context.close()
  }
 } catch (error) {
  const line = error.stack?.match(/windows-workspace-live\.mjs:(\d+)/)?.[1]
  record('suite', 'exception', 0, error.name + ' line ' + line)
  console.error('VIEW_ERROR', error.name, line)
  process.exitCode = 1
} finally {
  await browser.close()
  await writeFile(resolve(out, 'summary.json'), JSON.stringify({ colorScheme, output, redirects, drawers, issues, network }, null, 2))
  console.log(output.length + ' 个视图，' + issues.length + ' 个待核查项')
  console.log('USER_LIVE', colorScheme, output.length, 'issues', issues.length)
  if (drawers.length) console.log('USER_LIVE', colorScheme + 'Drawers', drawers.length, 'issues', issues.length)
  if (redirects.length) console.log('USER_LIVE redirects', redirects.length, 'issues', issues.length)
}
if (issues.length) process.exitCode = 1
