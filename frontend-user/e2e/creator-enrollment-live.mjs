// Launched by CreatorEnrollmentLiveIT with -Dcreator.browser=true after both clients are built.
import { chromium, expect } from '@playwright/test'
import { preview } from 'vite'
import { readFile } from 'node:fs/promises'
import { resolve } from 'node:path'
import { pathToFileURL } from 'node:url'

const target = 'http://127.0.0.1:' + Number(process.argv[2])
const lab = target === 'http://127.0.0.1:24200' ? await (await import('./lab-live.mjs')).supervised('enrollment') : null
const output = lab?.out ?? resolve('.local/it-browser')
const mask = page => lab?.shield(page) ?? {animations:'disabled'}
const design = resolve('docs/designs/enjoy-rent-creator-application-c-v2-preview.html')
const model = JSON.parse(
  (await readFile(design, 'utf8')).match(
    /<script id="fixtures" type="application\/json">(.*?)<\/script>/s,
  )[1],
)
const servers = []
let browser

async function start(project) {
  if (lab) return project === 'frontend-user' ? lab.base : lab.adminURL
  const server = await preview({
    root: resolve(project),
    configFile: false,
    logLevel: 'error',
    preview: {
      host: '127.0.0.1',
      port: 0,
      strictPort: false,
      proxy: { '/api': target, '/ws': { target, ws: true } },
    },
  })
  servers.push(server)
  return 'http://127.0.0.1:' + server.httpServer.address().port
}
async function login(page, username, password, button) {
  await page.getByLabel('用户名', { exact: true }).fill(username)
  await page.getByLabel('密码', { exact: true }).fill(password)
  await page.getByRole('button', { name: button, exact: true }).click()
}
async function api(path, method, data, token) {
  const headers = {}
  if (token) headers.Authorization = 'Bearer ' + token
  if (data && !(data instanceof FormData)) headers['Content-Type'] = 'application/json'
  const res = await fetch(target + path, {
    method,
    headers,
    body: data instanceof FormData ? data : data ? JSON.stringify(data) : undefined,
  })
  if (!res.ok) throw new Error(method + ' ' + path + ' failed: ' + res.status())
  return (await res.json()).data
}
async function publishSamples(token) {
  for (const item of [...model.posts].reverse()) {
    const photos = []
    if (item.cover) {
      const form = new FormData()
      const buffer = Buffer.from(model.photos[item.cover].split(',')[1], 'base64')
      form.set('file', new Blob([buffer], { type: 'image/jpeg' }), 'fixture.jpg')
      form.set('purpose', 'PUBLIC_IMAGE')
      photos.push((await api('/api/files', 'POST', form, token)).id)
    }
    await api(
      '/api/posts',
      'POST',
      {
        title: item.title,
        body: item.body,
        photoFileIds: photos,
        province: '浙江省',
        city: '杭州市',
        district: '西湖区',
      },
      token,
    )
  }
}

try {
  const userBase = await start('frontend-user'),
    adminBase = await start('frontend-admin')
  const { accessToken, refreshToken } = await api('/api/auth/login', 'POST', {
    username: process.env.CREATOR_IT_USER,
    password: process.env.CREATOR_IT_PASS,
  })
  lab?.sessions.add(refreshToken)
  await api(
    '/api/profile',
    'PUT',
    { displayName: '林小满', bio: '喜欢记录看房时容易忽略的小细节。' },
    accessToken,
  )
  browser = await chromium.launch({
    channel: process.platform === 'win32' ? 'msedge' : undefined,
    headless: true,
  })
  const size = { width: 1440, height: 960 }
  const page = await browser.newPage({ viewport: size }),
    staff = await browser.newPage({ viewport: size })
  lab?.observe(page)
  lab?.observe(staff)
  staff.on('dialog', (prompt) => (prompt.type() === 'confirm' ? prompt.accept() : prompt.dismiss()))
  const prototype = await browser.newPage({ viewport: size })
  const pageErrors = []
  for (const tab of [page, staff]) tab.on('pageerror', (e) => pageErrors.push(String(e)))
  await prototype.goto(pathToFileURL(design).href)
  await page.goto(userBase + '/creator-application')
  await login(page, process.env.CREATOR_IT_USER, process.env.CREATOR_IT_PASS, '登录')
  const button = (name) => page.getByRole('button', { name, exact: true })
  const agree = page.getByLabel('同意推广规则'),
    proof = page.getByRole('region', { name: '审核稿件预览' })
  const writer = page.getByRole('dialog', { name: '现场写样稿' }),
    picker = page.getByRole('dialog', { name: '选择我的普通帖' })
  const draftTitle = writer.getByRole('textbox', { name: '标题', exact: true }),
    draftBody = writer.getByRole('textbox', { name: '样稿正文', exact: true })
  await expect(page.getByRole('textbox', { name: '展示名称', exact: true })).toHaveValue('林小满')
  await expect(agree).not.toBeChecked()
  await expect(button('提交申请')).toBeDisabled()
  await button('选择我的普通帖').click()
  await picker.getByRole('button', { name: '现场写样稿', exact: true }).click()
  await draftBody.fill('　 \n ')
  await expect(writer.getByRole('button', { name: '保存并使用样稿' })).toBeDisabled()
  await draftTitle.fill(model.draft.title)
  await draftBody.fill(model.draft.body)
  await expect(writer.locator('#draft-count')).toContainText(
    String(Array.from(model.draft.body.replace(/\s/gu, '')).length),
  )
  await writer.getByRole('button', { name: '保存并使用样稿' }).click()
  await expect(proof.getByRole('heading', { name: model.draft.title })).toBeVisible()
  await expect(button('提交申请')).toBeDisabled()
  await agree.check()
  await publishSamples(accessToken)

  async function screenshot(state, width) {
    await page.evaluate(() => document.fonts.ready)
    await page.screenshot({
      path: resolve(
        output, 'creator-application-' + state + '-' + width + '.png',
      ),
      ...mask(page),
    })
  }
  async function checkBounds(locator) {
    const r = await locator.boundingBox()
    expect(r).toBeTruthy()
    expect(r.x).toBeGreaterThanOrEqual(0)
    expect(r.y).toBeGreaterThanOrEqual(0)
    expect(r.x + r.width).toBeLessThanOrEqual(page.viewportSize().width + 1)
    expect(r.y + r.height).toBeLessThanOrEqual(page.viewportSize().height + 1)
  }
  for (const viewport of [size, { width: 1280, height: 900 }]) {
    await page.setViewportSize(viewport)
    await prototype.setViewportSize(viewport)
    await page.mouse.move(1, 1)
    for (const el of [proof, button('提交申请')]) await checkBounds(el)
    const left = await page.getByRole('form', { name: '创作者申请资料' }).boundingBox()
    const right = await proof.boundingBox()
    expect(left.x + left.width).toBeLessThan(right.x)
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(
      viewport.width,
    )
    const designRect = await prototype.locator('.c-manuscript').boundingBox()
    console.log('CREATOR_PAGE_LAYOUT', viewport.width, JSON.stringify({ actual: right, design: designRect }))
    await screenshot('main', viewport.width)
    await button('现场写样稿').click()
    await checkBounds(writer)
    await expect(draftBody).toHaveValue(model.draft.body)
    await screenshot('write', viewport.width)
    await draftTitle.fill('未保存的改动')
    if (viewport.width === 1440) await page.keyboard.press('Escape')
    else await writer.getByRole('button', { name: '取消', exact: true }).click()
    await expect(proof.getByRole('heading', { name: model.draft.title })).toBeVisible()
    await button('选择我的普通帖').click()
    await expect(picker.getByRole('radio')).toHaveCount(3)
    const selected = model.posts[1]
    await picker.getByRole('radiogroup').getByText(selected.title, { exact: true }).click()
    await expect(picker.getByRole('heading', { name: selected.title })).toBeVisible()
    await picker.locator('#post-focus img').evaluate((img) => img.decode())
    await checkBounds(picker)
    await screenshot('posts', viewport.width)
    await picker.getByRole('button', { name: '关闭选帖浮窗' }).click()
    await expect(proof.getByRole('heading', { name: model.draft.title })).toBeVisible()
  }
  await page.setViewportSize(size)
  await page.getByRole('textbox', { name: '展示名称', exact: true }).fill('小满的观察')
  await button('现场写样稿').click()
  await expect(writer).toContainText('小满的观察')
  await expect(draftTitle).toHaveValue(model.draft.title)
  await writer.getByRole('button', { name: '关闭写作浮窗' }).click()
  const selected = model.posts[1]
  await button('选择我的普通帖').click()
  await expect(picker.getByRole('searchbox')).toHaveCount(0)
  await picker.getByRole('radiogroup').getByText(selected.title, { exact: true }).click()
  await picker.getByRole('button', { name: '使用这篇帖子' }).click()
  await expect(proof.getByRole('heading', { name: selected.title })).toBeVisible()
  await button('现场写样稿').click()
  await expect(draftBody).toHaveValue(model.draft.body)
  await page.keyboard.press('Escape')
  await expect(proof.getByRole('heading', { name: selected.title })).toBeVisible()
  await button('提交申请').click()
  await expect(page.getByText('申请已提交，待审核', { exact: true })).toBeVisible()
  expect((await api('/api/me', 'GET', null, accessToken)).roles).not.toContain('CREATOR')

  await staff.goto(adminBase + '/overview')
  await login(staff, process.env.CREATOR_IT_ADMIN, process.env.CREATOR_IT_ADMIN_PASS, '登录管理端')
  await expect(staff.getByRole('heading', { name: '业务概览', exact: true })).toBeVisible()
  await expect(staff.getByRole('heading', { name: '待办事项', exact: true })).toBeVisible()
  await staff.screenshot({ path: resolve(output,'admin-overview.png'), ...mask(staff) })
  await staff.getByRole('link', { name: '身份与房源审核', exact: true }).click()
  await expect(staff).toHaveURL(adminBase + '/admin')
  await staff.getByRole('button', { name: '创作者申请', exact: true }).click()
  await expect(staff.getByRole('heading', { name: selected.title, exact: true })).toBeVisible()
  await staff.screenshot({ path: resolve(output,'admin-creator-review.png'), ...mask(staff) })
  if (lab) await expect(staff.locator('.review-detail .row-between .hint')).toContainText(process.env.CREATOR_IT_USER)
  await staff.getByLabel('审核说明').fill('请把本人现场观察写得更具体。')
  await staff.getByRole('button', { name: '退回修改' }).click()
  await expect(staff.getByText('当前状态下没有创作者申请')).toBeVisible()
  await button('刷新状态').click()
  await expect(page.getByText(/退回原因：请把本人现场观察写得更具体/)).toBeVisible()
  await page.reload()
  await expect(proof.getByRole('heading', { name: selected.title })).toBeVisible()
  await button('现场写样稿').click()
  await expect(draftBody).toHaveValue(model.draft.body)
  await draftTitle.fill('')
  await draftBody.fill(model.draft.body + '\n我还会亲自走一次夜间过道，检查照明。')
  await writer.getByRole('button', { name: '保存并使用样稿' }).click()
  await agree.check()
  await button('重新提交申请').click()
  await expect(page.getByText('申请已提交，待审核', { exact: true })).toBeVisible()
  await staff.reload()
  await staff.getByRole('button', { name: '创作者申请', exact: true }).click()
  await expect(staff.locator('.review-materials')).toContainText('检查照明')
  if (lab) await expect(staff.locator('.review-detail .row-between .hint')).toContainText(process.env.CREATOR_IT_USER)
  await staff.getByRole('button', { name: '通过创作者申请' }).click()
  await expect(staff.getByText('当前状态下没有创作者申请')).toBeVisible()
  await page.goto(userBase + '/creator-application')
  await expect(page).toHaveURL(/\/creator\/cooperations$/)
  expect((await api('/api/me', 'GET', null, accessToken)).roles).toEqual(
    expect.arrayContaining(['TENANT', 'CREATOR']),
  )
  expect(pageErrors).toEqual([])
  console.log('CREATOR_LIVE_EDGE write_select_cancel_reject_resubmit_approve=passed adminOverview=true screenshots=8')
} finally {
  if (browser) await browser.close()
  await lab?.finish()
  for (const server of servers.reverse()) await server.close()
}
