// Started by PersonalProfileHttpIT against a real Spring node and its isolated accounts.
import { chromium, expect } from '@playwright/test'
import { preview } from 'vite'
import { resolve } from 'node:path'

const [target, port, ownerId] = process.argv.slice(2)
const lab = target === 'http://127.0.0.1:24200' ? await (await import('./lab-live.mjs')).supervised('profile') : null
const server = lab ? null : await preview({
  root: resolve('frontend-user'),
  configFile: false,
  logLevel: 'error',
  preview: {
    host: '127.0.0.1',
    port: Number(port),
    strictPort: true,
    proxy: { '/api': target, '/ws': { target, ws: true } },
  },
})
const base = lab?.base ?? 'http://127.0.0.1:' + server.httpServer.address().port
const output = lab?.out ?? resolve('.local/it-browser')
const masks = p => lab?.shield(p) ?? { animations: 'disabled' }
const name = '晴窗小记',
  bio = '在城里租了一间有阳光的小屋。\n记录窗边的四季，也分享实用的租住心得。'
const email = 'window@example.test',
  contact = 'sunny_window_42'
const button = (page, text) => page.getByRole('button', { name: text, exact: true })
const pageOptions = {
  viewport: { width: 1440, height: 900 },
  timezoneId: 'Asia/Shanghai',
  colorScheme: 'light',
}
async function login(page, username = process.env.PROFILE_USERNAME || 'profile_window') {
  await page.goto(base + '/login?redirect=/me/profile')
  await page.getByLabel('用户名', { exact: true }).fill(username)
  await page.getByLabel('密码', { exact: true }).fill(process.env.PROFILE_TEST_PASSWORD)
  await button(page, '登录').click()
  await expect(page).toHaveURL(base + '/me/profile')
  await expect(page.getByRole('heading', { name: '公开资料', exact: true })).toBeVisible()
}
async function layout(page, width) {
  const form = await page.locator('.pe-form').boundingBox(),
    card = await page.locator('.pe-aside .profile-card').boundingBox()
  expect(form.x + form.width).toBeLessThan(card.x)
  expect(Math.abs(form.y - card.y)).toBeLessThan(2)
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(width)
  const save = await button(page, '保存修改').boundingBox()
  expect(save.y + save.height).toBeLessThanOrEqual(900)
  const required = await page.locator('.pe-required').boundingBox()
  const label = await page.locator('label[for="profile-display-name"]').boundingBox()
  expect(required.y + required.height).toBeLessThanOrEqual(label.y + 25)
  console.log('PROFILE_LAYOUT', width, JSON.stringify({ form, card, save }))
}
let browser
try {
  browser = await chromium.launch({
    headless: true,
    channel: process.platform === 'win32' ? 'msedge' : undefined,
  })
  const page = await browser.newPage(pageOptions)
  lab?.observe(page)
  const errors = []
  page.on('pageerror', (e) => errors.push(e.message))
  await login(page)
  const image = page.locator('.pe-aside .card-avatar img'),
    card = page.getByRole('region', { name: '公开资料预览' })
  const storedSrc = await image.getAttribute('src')
  expect(storedSrc).toMatch(/^\/api\/files\/\d+\/content$/)
  await page
    .getByLabel('选择头像文件')
    .setInputFiles(resolve('docs/designs/creator-workspace-assets/bedroom.jpg'))
  await expect(image).toHaveAttribute('src', /^blob:/)
  await page.getByRole('textbox', { name: '展示名称', exact: true }).fill(name)
  await page.getByLabel('个人简介', { exact: true }).fill(bio)
  await page.getByLabel('邮箱', { exact: true }).fill(email)
  await page.getByLabel('联系方式', { exact: true }).fill(contact)
  await expect(card).toContainText(name)
  await expect(card).toContainText(bio)
  await expect(card).toContainText('2 年用户')
  await expect(card).not.toContainText(email)
  await expect(card).not.toContainText(contact)
  await expect(button(page, '保存修改')).toBeEnabled()
  await layout(page, 1440)
  await page.locator('#profile-title').click()
  await page.screenshot({ path: resolve(output, 'personal-profile-implemented.png'), ...masks(page) })
  await button(page, '查看访客视角').click()
  const dialog = page.getByRole('dialog', { name: '访客视角' })
  await expect(dialog).toContainText(name)
  await expect(dialog).toContainText(bio)
  await expect(dialog).toContainText('2 年用户')
  await expect(dialog.locator('.card-avatar img')).toHaveAttribute('src', /^blob:/)
  await expect(dialog).not.toContainText(email)
  await expect(dialog).not.toContainText(contact)
  await page.keyboard.press('Escape')
  await expect(dialog).toBeHidden()
  await expect(button(page, '查看访客视角')).toBeFocused()
  await page.setViewportSize({ width: 1280, height: 900 })
  await layout(page, 1280)
  await page.screenshot({ path: resolve(output, 'personal-profile-1280.png'), ...masks(page) })
  await button(page, '保存修改').click()
  await expect(page.locator('.pe-state')).toHaveText('个人资料已保存')
  await expect(image).toHaveAttribute('src', /^\/api\/files\/\d+\/content$/)
  const savedSrc = await image.getAttribute('src')
  expect(savedSrc).not.toBe(storedSrc)
  async function readBack() {
    await expect(page.getByRole('textbox', { name: '展示名称', exact: true })).toHaveValue(name)
    await expect(page.getByLabel('个人简介', { exact: true })).toHaveValue(bio)
    await expect(page.getByLabel('邮箱', { exact: true })).toHaveValue(email)
    await expect(page.getByLabel('联系方式', { exact: true })).toHaveValue(contact)
    await expect(image).toHaveAttribute('src', savedSrc)
    await expect.poll(() => image.evaluate((img) => img.naturalWidth)).toBeGreaterThan(0)
    await expect(button(page, '保存修改')).toBeDisabled()
  }
  await page.reload()
  await readBack()
  await button(page, '更多').hover()
  await button(page, '退出登录').click()
  await expect(page).toHaveURL(base + '/')
  await login(page)
  await readBack()
  const publicPage = await browser.newPage(pageOptions)
  lab?.observe(publicPage)
  publicPage.on('pageerror', (e) => errors.push(e.message))
  await publicPage.goto(base + '/users/' + ownerId)
  const header = publicPage.locator('.user-home-header')
  await expect(header).toContainText(name)
  await expect(header).toContainText(bio)
  await expect(header).toContainText('2 年用户')
  const visitorPhoto = header.locator('.user-home-avatar img')
  await expect(visitorPhoto).toHaveAttribute('src', savedSrc)
  await expect.poll(() => visitorPhoto.evaluate((img) => img.naturalWidth)).toBeGreaterThan(0)
  await expect(publicPage.getByRole('heading', { name: '周末的小屋整理笔记', exact: true })).toBeVisible()
  await expect(publicPage.locator('.profile-post-byline .public-avatar img')).toHaveAttribute('src', savedSrc)
  await expect(publicPage.locator('body')).not.toContainText(email)
  await expect(publicPage.locator('body')).not.toContainText(contact)
  await publicPage.screenshot({ path: resolve(output, 'personal-profile-visitor.png'), ...masks(publicPage) })
  await login(publicPage, process.env.PROFILE_GUEST || 'profile_guest')
  const guestCard = publicPage.getByRole('region', { name: '公开资料预览' })
  await expect(guestCard.locator('.card-avatar [role="img"]')).toHaveText('p')
  await expect(guestCard).toContainText('加入未满 1 年')
  await expect(publicPage.getByLabel('邮箱', { exact: true })).toHaveValue('')
  await expect(publicPage.getByLabel('联系方式', { exact: true })).toHaveValue('')
  if (lab) {
    for (const tab of [page, publicPage]) {
      await tab.goto(base + '/me')
      await button(tab, '更多').click()
      await button(tab, '退出登录').click()
      await expect(tab).toHaveURL(base + '/')
    }
  }
  expect(errors).toEqual([])
  console.log(
    'PROFILE_BROWSER_OK preview/visitor-dialog/upload/save/reload/logout/login/anonymous-home old-avatar-fallback under-one-year two desktop widths',
  )
} finally {
  await browser?.close()
  await lab?.finish()
  if (server) await new Promise((done) => server.httpServer.close(done))
}
