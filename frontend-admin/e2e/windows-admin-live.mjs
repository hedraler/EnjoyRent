/** Real Edge and isolated Java, no mock route, no saved auth state or credential trace. */
import { chromium } from 'playwright'
import { mkdirSync, writeFileSync } from 'node:fs'
import { resolve } from 'node:path'
import assert from 'node:assert/strict'
import { adminURL as base, evidenceRoot, checkIsolation, demoPassword, uniqueRun, shield } from '../../frontend-user/e2e/lab-live.mjs'

const dir = resolve(evidenceRoot, 'admin-views', uniqueRun()) + '/'
mkdirSync(dir, { recursive: true })
const network = {}
const errors = [],
  checks = []
let browser,
  page,
  signedIn = false
const widths = [1440, 1024, 768, 390, 320]
const partial = process.argv.includes('--partial')
const routes = [
  ['overview', '/overview', '.queue-summary'],
  ['accounts', '/accounts', '.op-row'],
  ['cooperations', '/cooperations', '.partnership'],
  ['posts', '/posts', '.moderation-row'],
  ['owners', '/admin?tab=owners&status=APPROVED', '.review-detail'],
  ['housing', '/admin?tab=housing&status=APPROVED', '.review-detail'],
  ['properties', '/admin?tab=properties&status=APPROVED', '.review-detail'],
  ['creators', '/admin?tab=creators&status=APPROVED', '.review-detail'],
  ['queue', '/admin', '.review-toolbar'],
]
if (!partial)
  routes.push(
    ['bookings', '/bookings', 'main h1'],
    ['intents', '/bookings?tab=intents', 'main h1'],
    ['rewards', '/bookings?tab=rewards', 'main h1'],
    ['contracts', '/contracts', 'main h1'],
    ['wallet', '/wallet', 'main h1'],
    ['cases', '/service?tab=cases', 'main h1'],
    ['events', '/service?tab=events', 'main h1'],
    ['notifications', '/service?tab=notifications', 'main h1'],
    ['deposits', '/service?tab=deposits', 'main h1'],
  )
async function snap(name, width, bookings) {
  await page.setViewportSize({ width, height: width > 800 ? 980 : 844 })
  await page.evaluate(async () => {
    await document.fonts.ready
    await new Promise((r) => requestAnimationFrame(() => requestAnimationFrame(r)))
    await Promise.all(
      [...document.images]
        .filter((i) => i.getBoundingClientRect().top < window.innerHeight)
        .map((i) => i.decode().catch(() => {})),
    )
  })
  const metrics = await page.evaluate(() => ({
    scrollWidth: document.documentElement.scrollWidth,
    brokenImages: [...document.images].filter((i) => i.complete && !i.naturalWidth && i.currentSrc).length,
    errors: document.querySelectorAll('main [role=alert]').length,
    active: document.querySelectorAll('nav[aria-label="管理端导航"] a[aria-current=page]').length,
    overflow: [...document.querySelectorAll('main :is(button,a,input,select,textarea,article,h1,h2,summary)')]
      .filter(
        (e) =>
          e.offsetWidth &&
          (e.getBoundingClientRect().right > innerWidth + 1 || e.getBoundingClientRect().left < -1),
      )
      .map((e) => e.tagName + '.' + e.className)
      .slice(0, 4),
  }))
  if (bookings) {
    const review = await page.locator('.booking-record').evaluateAll((cards, expected) => {
      const issues = []
      if (cards.length !== expected.length) issues.push('count')
      for (const [i, row] of expected.entries()) {
        const card = cards[i]
        if (!card) continue
        const fields = [
          ['.booking-ref', '预约 #' + row.id],
          ['.booking-title', row.title],
          ['.booking-unit', row.unitName],
          ['.record-refs span:first-of-type', '房源 #' + row.propertyId],
          ['.record-refs span:last-of-type', '单元 #' + row.unitId],
        ]
        for (const [selector, value] of fields) {
          const el = card.querySelector(selector)
          if (!value && !el && selector === '.booking-unit') continue
          if (
            !el ||
            el.innerText.trim() !== value ||
            !el.offsetWidth ||
            el.scrollWidth > el.clientWidth + 1 ||
            el.scrollHeight > el.clientHeight + 1
          ) {
            issues.push([i, selector])
          }
        }
      }
      return { records: cards.length, named: expected.filter((row) => row.unitName).length, issues }
    }, bookings)
    metrics.bookings = review
    if (review.issues.length) errors.push(['bookings', width, review.issues])
  }
  checks.push({ name, width, ...metrics })
  if (
    metrics.scrollWidth > width ||
    metrics.brokenImages ||
    metrics.errors ||
    metrics.overflow.length ||
    (signedIn && metrics.active !== 1)
  ) {
    errors.push({ name, width, ...metrics })
  }
  await page.screenshot({ path: dir + name + '-' + width + '.png', ...shield(page) })
}
async function logout() {
  await page.setViewportSize({ width: 1280, height: 920 })
  await page.getByRole('button', { name: '退出管理端' }).click({ timeout: 3500 })
  await page.waitForURL('**/login', { timeout: 5000 })
  signedIn = false
}
try {
  await checkIsolation(base)
  browser = await chromium.launch({ channel: 'msedge', headless: true })
  page = await browser.newPage()
  page.setDefaultTimeout(10000)
  await page.addInitScript(() => {
    window.addEventListener('error', (event) => {
      if (event.message?.includes('ResizeObserver loop')) console.error('ResizeObserver loop')
    })
  })
  page.on('pageerror', (e) => errors.push(['pageerror', e.name, new URL(page.url()).pathname]))
  page.on('console', (m) => {
    if (m.type() === 'error' || m.type() === 'warning')
      errors.push([
        'console',
        m.type(),
        new URL(page.url()).pathname,
        m.location().url?.split('?')[0]?.slice(0, 96),
        ['ResizeObserver', 'WebSocket', 'Failed to load', 'Vue warn'].find(k => m.text().includes(k)) || 'other',
      ])
  })
  page.on('response', (r) => {
    const path = new URL(r.url()).pathname
    if (path.startsWith('/api/')) {
      const key = [r.request().method(), path.replace(/\d+/g, '#'), r.status()].join(' ')
      network[key] = (network[key] || 0) + 1
    }
    if (r.status() >= 400) errors.push(['http', new URL(r.url()).pathname, r.status()])
  })
  page.on('requestfailed', (r) => {
    if (!r.failure()?.errorText.includes('ERR_ABORTED')) errors.push(['failed', new URL(r.url()).pathname])
  })
  await page.goto(base + '/login')
  await page.getByRole('heading', { name: '享租客管理端登录' }).waitFor()
  for (const w of widths) await snap('login', w)
  await page.getByLabel('用户名', { exact: true }).fill('demo_admin')
  await page
    .getByLabel('密码', { exact: true })
    .fill(demoPassword())
    .catch(() => {
      throw new Error('未能填写管理端演示密码')
    })
  await page.getByRole('button', { name: '登录管理端' }).click()
  await page.waitForURL('**/overview')
  signedIn = true
  await page.getByRole('button', { name: '菜单', exact: true }).click()
  const menu = page.getByRole('dialog', { name: '管理端菜单' })
  await menu.waitFor()
  assert.equal(await menu.getByRole('link').count(), 12)
  await page.screenshot({ path: dir + 'menu-320.png', ...shield(page) })
  await page.keyboard.press('Escape')
  await menu.waitFor({ state: 'hidden' })
  await page.getByRole('button', { name: '菜单', exact: true }).click()
  await menu.getByRole('link', { name: '用户与角色', exact: true }).click()
  await page.waitForURL('**/accounts')
  await menu.waitFor({ state: 'hidden' })
  await page.locator('.op-row').first().waitFor()
  await page.getByRole('combobox', { name: '角色', exact: true }).selectOption('OWNER')
  // Each run adds approved owners. Find the fixture through the actual paginated admin queue.
  const ownerPage = async (name, expectedPage) => {
    const [response] = await Promise.all([
      page.waitForResponse((r) => {
        const url = new URL(r.url())
        return url.pathname === '/api/admin/accounts' && url.searchParams.get('role') === 'OWNER'
      }),
      page.getByRole('button', { name, exact: true }).click(),
    ])
    assert.equal(response.status(), 200)
    const { data } = await response.json()
    assert.equal(data.page, expectedPage)
    assert.ok(data.items.length && data.items.every((item) => item.roles.includes('OWNER')))
    await page.getByRole('heading', { name: data.items[0].username, exact: true }).waitFor()
    return data
  }
  let result = await ownerPage('筛选用户', 1)
  const last = Math.ceil(result.total / result.size)
  while (!result.items.some((item) => item.username === 'demo_owner') && result.page < last)
    result = await ownerPage('下一页', result.page + 1)
  const matches = result.items.filter((item) => item.username === 'demo_owner')
  assert.equal(matches.length, 1)
  const ownerLink = await page.locator('.op-row').filter({
    has: page.getByRole('heading', { name: 'demo_owner', exact: true }),
  }).getByRole('link', { name: '核对资金' }).getAttribute('href')
  assert.equal(ownerLink, '/wallet?userId=' + matches[0].id)
  if (!partial) routes.push(['ledger', ownerLink, '.ledger-row'])
  for (const [name, route, ready] of routes) {
    let bookings
    if (name === 'bookings') {
      const [response] = await Promise.all([
        page.waitForResponse(
          (r) => r.request().method() === 'GET' && new URL(r.url()).pathname === '/api/admin/bookings',
        ),
        page.goto(base + route),
      ])
      assert.equal(response.status(), 200)
      const { data } = await response.json()
      bookings = data.items.map(({ id, propertyId, unitId, title, unitName }) => ({
        id,
        propertyId,
        unitId,
        title: title.trim(),
        unitName: unitName?.trim() || '',
      }))
    } else {
      await page.goto(base + route)
    }
    await page.locator(ready).first().waitFor()
    await page.waitForLoadState('networkidle')
    assert.equal(new URL(page.url()).pathname, route.split('?')[0])
    for (const width of widths) await snap(name, width, bookings)
    console.log('Verified', name, checks.length, 'viewports so far')
  }
  await logout()
  assert.equal(errors.length, 0, 'See metrics.json for layout or HTTP errors')
} catch (error) {
  errors.push(['exception', error.name, error.stack?.match(/windows-admin-live\.mjs:(\d+)/)?.[1]])
  process.exitCode = 1
} finally {
  if (signedIn) await logout().catch(() => errors.push(['logout']))
  await browser?.close()
  writeFileSync(dir + 'metrics.json', JSON.stringify({ checks, errors, network, passed: !errors.length && !process.exitCode }, null, 2))
  console.log(
    'Measurements',
    dir,
    'checks',
    checks.length,
    'issues',
    errors.length,
    JSON.stringify(errors.slice(0, 5)),
  )
}
