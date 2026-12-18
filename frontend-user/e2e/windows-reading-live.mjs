/** 使用真实的公开帖子和旧房源地址，在同一弹窗内切换横竖屏，核对点击位置和只读约束。 */
import { chromium, expect } from '@playwright/test'
import { mkdir, writeFile } from 'node:fs/promises'
import { resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { inspectReadingControls } from './windows-reading-controls.mjs'

const baseURL = 'http://127.0.0.1:5273'
const stamp = new Date().toISOString().replace(/[:.]/g, '-')
const folder = resolve(fileURLToPath(new URL('../../.local/user-reading/', import.meta.url)), stamp)
await mkdir(folder, { recursive: true })
console.log('公开弹窗验收目录', folder)
const sizes = [
  [320, 568],
  [320, 740],
  [360, 780],
  [390, 844],
  [540, 720],
  [568, 320],
  [600, 360],
  [667, 375],
  [720, 640],
  [768, 900],
  [800, 800],
  [801, 800],
  [812, 375],
  [900, 900],
  [901, 900],
  [1024, 900],
  [1440, 960],
  [1366, 768],
  [1280, 720],
]
const report = {
  verified: false,
  views: [],
  shots: [],
  issues: [],
  writes: 0,
  responses: 0,
  arrows: 0,
  closes: 0,
  phase: '启动',
}
const issue = (label) => report.issues.push({ phase: report.phase, label })
const browser = await chromium.launch({ channel: process.platform === 'win32' ? 'msedge' : undefined })

/** 错误只记类别和状态，不保存响应内容和请求头。 */
function watchRequests(page) {
  page.on('pageerror', () => issue('页面脚本异常'))
  page.on('console', (message) => {
    if (message.type() === 'error') issue('控制台错误')
  })
  page.on('requestfailed', (request) => {
    if (request.failure()?.errorText !== 'net::ERR_ABORTED') issue('请求失败')
  })
  page.on('response', (response) => {
    if (response.status() >= 400) issue('HTTP ' + response.status())
    if (new URL(response.url()).pathname.startsWith('/api/')) report.responses++
  })
  page.on('request', (request) => {
    const url = new URL(request.url())
    if (/^https?:/.test(url.protocol) && url.origin !== baseURL) issue('外部请求')
    if (!['GET', 'HEAD', 'OPTIONS'].includes(request.method())) report.writes++
  })
}

/** 弹窗外沿也要检查。只看正文尺寸会漏掉在面板外绝对定位的关闭键。 */
function measureDialog(dialog) {
  const errors = []
  const close = dialog.querySelector('.post-close')
  const bounds = dialog.getBoundingClientRect()
  const button = close.getBoundingClientRect()
  if (
    button.width < 36 ||
    button.height < 36 ||
    button.left < bounds.left - 1 ||
    button.right > bounds.right + 1 ||
    button.top < bounds.top - 1 ||
    button.bottom > bounds.bottom + 1
  )
    errors.push('关闭键尺寸或位置异常')
  for (const node of dialog.querySelectorAll(
    '.post-close, .post-image-arrow, .post-image-next, .post-image-prev, .follow-button, .post-owner a',
  )) {
    const rect = node.getBoundingClientRect()
    const hit = document.elementFromPoint(rect.x + rect.width / 2, rect.y + rect.height / 2)
    if (!node.contains(hit)) errors.push(node.className + ' 点击受阻')
    if (
      node !== close &&
      button.left < rect.right &&
      button.right > rect.left &&
      button.bottom > rect.top &&
      button.top < rect.bottom
    )
      errors.push('操作与关闭键重叠')
  }
  if (dialog.scrollWidth > dialog.clientWidth + 1) errors.push('弹窗横向越界')
  return errors
}

async function checkDialog(page, theme, name, path, example) {
  report.phase = theme + '-' + name
  const property = name === 'property'
  await page.setViewportSize({ width: 320, height: 740 })
  await page.goto(path)
  if (!property) await page.getByRole('button', { name: '阅读帖子：' + example.title, exact: true }).click()
  const dialog = page.locator(property ? 'dialog.property-post-dialog[open]' : 'dialog.feed-post-modal[open]')
  await expect(dialog).toBeVisible()
  await expect(dialog.getByRole('textbox', { name: '评论内容' })).toHaveAttribute(
    'placeholder',
    '登录后参与讨论…',
  )
  if (property)
    await expect(dialog.locator('.post-property-link')).toHaveAttribute(
      'href',
      '/homes/' + example.propertyId,
    )
  else await expect(dialog.locator('h1')).toHaveText(example.title)
  await page.waitForLoadState('networkidle')
  await expect(dialog.locator('[role=alert]')).toHaveCount(0)
  const photo = dialog.locator(property ? '.post-media > img' : '.user-post-media > img')
  const loaded = () => photo.evaluate((image) => image.complete && image.naturalWidth > 0)
  await expect.poll(loaded).toBe(true)
  for (const [width, height] of sizes) {
    await page.setViewportSize({ width, height })
    await page.evaluate(async () => {
      await document.fonts.ready
      await new Promise((done) => requestAnimationFrame(() => requestAnimationFrame(done)))
    })
    const controls = await page.evaluate(inspectReadingControls, property ? 'property' : 'post')
    const extras = await dialog.evaluate(measureDialog)
    report.views.push({ theme, name, width, height, controls, extras })
    if (controls.errors.length || extras.length)
      issue({ width, height, errors: [...controls.errors, ...extras] })
    if ([320, 568, 812, 1024].includes(width) || extras.length || controls.errors.length) {
      const filename = [theme, name, width, height].join('-') + '.png'
      await page.screenshot({ path: resolve(folder, filename), animations: 'disabled' })
      report.shots.push(filename)
    }
  }
  await page.setViewportSize({ width: 568, height: 320 })
  const next = dialog.getByRole('button', { name: '下一张图片' })
  if (await next.count()) {
    const source = await photo.getAttribute('src')
    await next.click()
    await expect(photo).not.toHaveAttribute('src', source)
    await expect.poll(loaded).toBe(true)
    report.arrows++
  }
  await dialog.getByRole('button', { name: '关闭帖子详情' }).click()
  await expect(dialog).toHaveCount(0)
  report.closes++
}

try {
  const response = await fetch(baseURL + '/api/discovery/posts?page=1&size=12', {
    redirect: 'error',
    signal: AbortSignal.timeout(6000),
  })
  const posts = await response.json()
  const example = posts.data?.items?.find(
    (item) =>
      item.authorUsername === 'demo_creator' &&
      item.cardActive &&
      [item.id, item.authorUserId, item.propertyId].every((id) => Number.isSafeInteger(id) && id > 0),
  )
  if (!response.ok || !example) throw new Error('没有能核对的演示帖子和关联房源')
  for (const theme of ['light', 'dark']) {
    const context = await browser.newContext({
      baseURL,
      locale: 'zh-CN',
      timezoneId: 'Asia/Shanghai',
      colorScheme: theme,
      hasTouch: true,
    })
    const page = await context.newPage()
    page.setDefaultTimeout(12000)
    watchRequests(page)
    await checkDialog(page, theme, 'home', '/', example)
    await checkDialog(page, theme, 'author', '/users/' + example.authorUserId, example)
    await checkDialog(page, theme, 'property', '/find?homePost=' + example.propertyId, example)
    await context.close()
  }
  report.verified =
    report.views.length === sizes.length * 6 &&
    report.writes === 0 &&
    report.closes === 6 &&
    report.arrows >= 4 &&
    report.issues.length === 0
} finally {
  await browser.close()
  await writeFile(resolve(folder, 'summary.json'), JSON.stringify(report, null, 2), { flag: 'wx' })
  console.log(
    '公开弹窗',
    report.views.length,
    '个视图，翻图',
    report.arrows,
    '次，关闭',
    report.closes,
    '次，写请求',
    report.writes,
    '个，待核查',
    report.issues.length,
    '项',
  )
}
if (!report.verified) process.exitCode = 1
