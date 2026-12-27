import { expect, test } from '@playwright/test'
import { gzipSync } from 'node:zlib'

test('移动端登录冷加载不提前加载工作台、消息、发帖和找房的专用样式', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 })
  await page.emulateMedia({ colorScheme: 'dark' })
  const styles: Promise<{ file: string; css: Buffer }>[] = []
  page.on('response', response => {
    const file = new URL(response.url()).pathname
    if (response.request().resourceType() === 'stylesheet' && file.endsWith('.css'))
      styles.push(response.body().then(css => ({ file, css })))
  })
  await page.goto('/login')
  await expect(page.getByRole('heading', { name: '登录享租客' })).toBeVisible()
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'dark')
  await expect(page.locator('input[autocomplete="username"]')).toBeInViewport()
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(390)
  const files = await Promise.all(styles)
  const raw = files.reduce((n, x) => n + x.css.length, 0)
  const gzip = files.reduce((n, x) => n + gzipSync(x.css).length, 0)
  console.log('login-css', JSON.stringify({ files: files.map(x => x.file), raw, gzip }))
  expect(raw).toBeGreaterThan(10000)
  const css = files.map(x => x.css.toString()).join('\n')
  for (const selector of ['.cm-page', '.cw-overview', '.messages-timeline', '.compose-columns',
    '.unit-offer', '.bn-ui', '.find-unit-photo', '.activity-thumbnail', '.share-picker-dialog'])
    expect(css.includes(selector), selector).toBe(false)
  expect(gzip).toBeLessThan(30000)
})
