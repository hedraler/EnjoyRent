// Run by CreatorContentAvailabilityLiveIT with -Dcreator.content.browser=true.
import { chromium, expect } from '@playwright/test'
import { preview } from 'vite'
import { resolve } from 'node:path'

const target = 'http://127.0.0.1:' + Number(process.argv[2])
const lab = target === 'http://127.0.0.1:24200' ? await (await import('./lab-live.mjs')).supervised('creator-content') : null
const server = lab ? null : await preview({
  root: resolve('frontend-user'),
  configFile: false,
  preview: { host: '127.0.0.1', port: 0, proxy: { '/api': target, '/ws': { target, ws: true } } },
})
let browser
try {
  browser = await chromium.launch({ channel: process.platform === 'win32' ? 'msedge' : undefined })
  const page = await browser.newPage({ viewport: { width: 1440, height: 960 } })
  lab?.observe(page)
  const base = lab?.base ?? 'http://127.0.0.1:' + server.httpServer.address().port
  await page.goto(base + '/creator/posts')
  await page.getByLabel('用户名', { exact: true }).fill(process.env.CREATOR_IT_USER)
  await page.getByLabel('密码', { exact: true }).fill(process.env.CREATOR_IT_PASS)
  await page.getByRole('button', { name: '登录', exact: true }).click()
  const rows = page.locator('.cm-content-table tbody tr')
  await expect(rows).toHaveCount(3)
  await page.getByLabel('内容类型', { exact: true }).selectOption('all')
  await expect(rows).toHaveCount(4)
  const rented = rows.filter({ has: page.getByText('已出租', { exact: true }) })
  const unavailable = rows.filter({ has: page.getByText('暂不可用', { exact: true }) })
  await expect(rented).toContainText('授权有效')
  await expect(rented).toContainText('已发布')
  await expect(unavailable).toContainText('已下架')
  await expect(rows.filter({ hasText: '普通生活分享' }).locator('.cm-unit-status')).toHaveCount(0)
  for (const viewport of [
    { width: 1440, height: 960 },
    { width: 1280, height: 900 },
  ]) {
    await page.setViewportSize(viewport)
    for (const row of [rented, unavailable]) {
      await expect(row.getByRole('cell')).toHaveCount(5)
      const overlay = await row.evaluate((element) => {
        const style = getComputedStyle(element, '::after')
        return {
          shadow: style.boxShadow,
          width: Math.round(parseFloat(style.width)),
          rowWidth: Math.round(element.getBoundingClientRect().width),
          pointerEvents: style.pointerEvents,
        }
      })
      expect(overlay.shadow).toContain('inset')
      expect(overlay.width).toBe(overlay.rowWidth)
      expect(overlay.pointerEvents).toBe('none')
    }
    await page
      .locator('.cm-cover img')
      .evaluateAll((images) => Promise.all(images.map((image) => image.decode())))
    await page.screenshot({
      ...lab?.shield(page),
      path: resolve(lab?.out ?? resolve('.local/it-browser'), `creator-content-availability-${viewport.width}.png`),
      animations: 'disabled',
    })
  }
  await rented.getByRole('button', { name: '下架', exact: true }).click()
  await expect(page.getByRole('dialog')).toBeVisible()
  await page.getByRole('button', { name: '取消', exact: true }).click()
  await unavailable.getByRole('button', { name: '详情', exact: true }).click()
  await expect(page.getByRole('dialog')).toContainText('内容详情')
} finally {
  await browser?.close()
  await server?.close()
  await lab?.finish()
}
