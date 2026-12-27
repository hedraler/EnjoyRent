import { test, expect, type Page } from '@playwright/test'
import { existsSync, readFileSync } from 'node:fs'
const time = '2026-11-26T06:30:00Z'
const tiny = Buffer.from(
  'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=',
  'base64',
)
const photos = ['home-a-photo.jpg', 'home-a-bedroom.jpg', 'home-a-interior.jpg'].map((name) =>
  existsSync(`../.local/${name}`) ? readFileSync(`../.local/${name}`) : tiny,
)
async function fixture(
  page: Page,
  { roles = ['TENANT', 'CREATOR'], failOverview = false, failPublish = false } = {},
) {
  const viewer = { id: 42, username: '小林同学', roles }
  await page
    .context()
    .addInitScript(
      (person) =>
        localStorage.setItem(
          'enjoy-rent.tokens',
          JSON.stringify({ accessToken: 'fixture-access', refreshToken: 'fixture-refresh', user: person }),
        ),
      viewer,
    )
  let rows = Array.from({ length: 12 }, (_, index) => ({
    id: 50 + index,
    authorUserId: 42,
    authorUsername: viewer.username,
    title:
      [
        '住进阳光里，西湖区这间小家刚刚好',
        '租来的房间，也可以是喜欢的样子',
        '第一次在杭州租房，我想分享这些小事',
      ][index % 3] + (index > 2 ? ` · ${index + 1}` : ''),
    body: '分享真实的租住体验，记录生活里的小美好。',
    photoFileIds: index % 3 === 2 ? [] : [11 + (index % 3)],
    cooperationId: index % 3 === 0 ? 3 : null,
    propertyId: index % 3 === 0 ? 7 : null,
    unitId: index % 3 === 0 ? 71 : null,
    cardActive: index % 3 === 0,
    status: 'PUBLIC',
    version: 0,
    createdAt: time,
  }))
  const calls: { path: string; method: string; body: any; query: URLSearchParams }[] = []
  await page.context().route('**/api/**', async (route) => {
    const req = route.request(),
      url = new URL(req.url()),
      path = url.pathname,
      method = req.method()
    const body =
      req.headers()['content-type']?.includes('application/json') && req.postData()
        ? req.postDataJSON()
        : null
    calls.push({ path, method, body, query: url.searchParams })
    const send = (data: unknown, status = 200) =>
      route.fulfill({
        status,
        json: {
          code: status === 200 ? 0 : 50301,
          message: status === 200 ? '成功' : '服务暂不可用，请重试',
          data,
        },
      })
    const list = (items: unknown[]) => send({ items, page: 1, size: 50, total: items.length })
    if (path === '/api/me') return send(viewer)
    if (path === '/api/profile') return send({ displayName: viewer.username, bio: '记录租住生活' })
    if (path === '/api/me/unread-counts') return send({ notifications: 2, messages: 1 })
    if (path === '/api/posts' || path === '/api/me/posts') return list(rows)
    if (path === '/api/creator/content') {
      const items = rows
        .filter((row) => row.cooperationId)
        .map((post) => ({
          post,
          likeCount: 0,
          favoriteCount: 0,
          commentCount: 0,
          property: null,
          authorizationStatus: post.cooperationId ? 'ACTIVE' : null,
          imageSource: post.photoFileIds.length ? 'POST' : 'TEXT',
        }))
      return send({
        counts: { all: items.length, PUBLIC: items.length },
        posts: { items, page: 1, size: 8, total: items.length },
      })
    }
    if (path === '/api/discovery/location/status') return send({ enabled: false })
    if (path === '/api/creator/overview') {
      if (failOverview) {
        failOverview = false
        return send(null, 503)
      }
      const active = rows.filter((item) => item.status === 'PUBLIC'),
        kind = url.searchParams.get('kind') || 'all',
        number = Number(url.searchParams.get('page') || 1),
        size = Number(url.searchParams.get('size') || 5)
      const items = active.filter(
        (item) => kind === 'all' || (kind === 'promotion' ? item.cooperationId : !item.cooperationId),
      )
      return send({
        stats: {
          publishedCount: active.length,
          normalCount: active.filter((item) => !item.cooperationId).length,
          promotionCount: active.filter((item) => item.cooperationId).length,
          activeCooperations: 4,
          expiringCooperations: 1,
          pendingOffers: 2,
          settledNetFen: 127232,
        },
        posts: {
          items: items.slice((number - 1) * size, number * size).map((item, index) => ({
            post: item,
            likeCount: 128 - index * 15,
            favoriteCount: 36 - index * 3,
            commentCount: 12 - index,
          })),
          page: number,
          size,
          total: items.length,
        },
      })
    }
    if (/^\/api\/posts\/\d+\/hide$/.test(path)) {
      const id = Number(path.split('/')[3])
      rows = rows.map((item) => (item.id === id ? { ...item, status: 'HIDDEN', version: 1 } : item))
      return send(null)
    }
    if (path === '/api/cooperations')
      return list([
        {
          id: 3,
          creatorUserId: 42,
          ownerUserId: 90,
          unitId: 71,
          status: 'ACTIVE',
          expiresAt: '2099-12-01T00:00:00Z',
        },
        {
          id: 4,
          creatorUserId: 99,
          ownerUserId: 90,
          unitId: 72,
          status: 'ACTIVE',
          expiresAt: '2099-12-01T00:00:00Z',
        },
        {
          id: 5,
          creatorUserId: 42,
          ownerUserId: 90,
          unitId: 73,
          status: 'PENDING',
          expiresAt: '2099-12-01T00:00:00Z',
        },
        {
          id: 6,
          creatorUserId: 42,
          ownerUserId: 90,
          unitId: 74,
          status: 'ACTIVE',
          expiresAt: '2000-12-01T00:00:00Z',
        },
      ])
    if (path === '/api/creator/posts' && method === 'POST') {
      if (failPublish) {
        failPublish = false
        return send(null, 503)
      }
      const value = { ...rows[0]!, ...body, id: 99, status: 'PUBLIC' }
      rows.unshift(value)
      return send(value)
    }
    if (path === '/api/files' && method === 'POST') return send({ id: 55 })
    if (/^\/api\/files\/\d+\/content$/.test(path))
      return route.fulfill({
        contentType: 'image/jpeg',
        body: photos[Math.abs(Number(path.split('/')[3]) - 11) % 3]!,
      })
    if (path === '/api/owner/properties') return list([])
    return send(null)
  })
  return { calls }
}

test('已有creator从更多在新标签页打开独立工作台，原首页保持不变', async ({ page, context }) => {
  await fixture(page)
  await page.goto('/')
  await page.getByRole('button', { name: '更多', exact: true }).hover()
  const entry = page.getByRole('link', { name: '创作者工作台', exact: true })
  await expect(entry).toHaveAttribute('target', '_blank')
  const [workspace] = await Promise.all([context.waitForEvent('page'), entry.click()])
  await workspace.waitForLoadState()
  await expect(workspace).toHaveURL('/creator')
  await expect(workspace.getByRole('navigation', { name: '创作者导航', exact: true })).toBeVisible()
  await expect(workspace.locator('.discovery-sidebar')).toHaveCount(0)
  await expect(workspace.locator('.workspace-shell > .discovery-top')).toHaveCount(0)
  await expect(page).toHaveURL('/')
  expect(await workspace.evaluate(() => window.opener === null)).toBe(true)
  await workspace.close()
})

test('概览展示真实响应，支持类型筛选、分页、下架，侧栏和顶栏固定', async ({ page }) => {
  const state = await fixture(page)
  await page.setViewportSize({ width: 1600, height: 1040 })
  await page.goto('/creator')
  await expect(page.locator('.cw-stat-value').first()).toHaveText('12')
  await expect(page.locator('.cw-stat-value').last()).toContainText('1,272.32')
  await expect(page.locator('.cw-post-row')).toHaveCount(3)
  const header = await page.locator('.cw-topbar').boundingBox(),
    rail = await page.locator('.cw-sidebar').boundingBox()
  await page.locator('.cw-main').evaluate((el) => (el.scrollTop = 400))
  expect((await page.locator('.cw-topbar').boundingBox())!.y).toBe(header!.y)
  expect((await page.locator('.cw-sidebar').boundingBox())!.y).toBe(rail!.y)
  await page.locator('.cw-main').evaluate((el) => (el.scrollTop = 0))
  await page.screenshot({ path: test.info().outputPath('creator-overview-implemented.png'), animations: 'disabled' })
  await page.getByRole('tab', { name: /^推广帖/ }).click()
  await expect(page.locator('.cw-post-row')).toHaveCount(3)
  await expect(page.locator('.cw-post-row .cw-tag')).toHaveText(['推广帖', '推广帖', '推广帖'])
  await page.getByRole('tab', { name: /^全部内容/ }).click()
  await page.getByRole('button', { name: '下一页', exact: true }).click()
  expect(
    state.calls.some((call) => call.path === '/api/creator/overview' && call.query.get('page') === '2'),
  ).toBe(true)
  await page.locator('.cw-post-menu summary').first().click()
  await page.getByRole('button', { name: '下架帖子', exact: true }).first().click()
  await expect(page.locator('.cw-stat-value').first()).toHaveText('11')
  expect(state.calls.some((call) => call.path.endsWith('/hide') && call.method === 'POST')).toBe(true)
})

test('创作者离开未提交的推广稿前可选择继续编辑或放弃', async ({ page }) => {
  await fixture(page)
  await page.goto('/creator/publish')
  const title = page.getByLabel('帖子标题', { exact: true })
  await title.fill('今日的房源介绍')
  const link = page.getByRole('link', { name: '管理我的帖子' })
  await link.click()
  const dialog = page.getByRole('dialog', { name: '要放弃未保存的修改吗？' })
  await dialog.getByRole('button', { name: '继续编辑' }).click()
  await expect(title).toHaveValue('今日的房源介绍')
  await link.click()
  await dialog.getByRole('button', { name: '放弃修改' }).click()
  await expect(page).toHaveURL('/creator/posts')
})

test('推广发布沿用设计图，可上传、预览，失败保留草稿并只提交本人有效合作', async ({ page }) => {
  const state = await fixture(page, { failPublish: true })
  await page.goto('/creator/publish')
  await expect(page.getByRole('option', { name: '出租对象 #71', exact: true })).toHaveCount(1)
  await expect(page.getByRole('option', { name: /出租对象 #7[234]/ })).toHaveCount(0)
  await page.getByLabel('帖子标题', { exact: true }).fill('住进阳光里的小家')
  await page.getByLabel('分享内容', { exact: true }).fill('记录真实的采光和周边生活体验。')
  await page.getByLabel('关联推广房源', { exact: true }).selectOption('3')
  await page
    .getByLabel('选择图片', { exact: true })
    .setInputFiles({ name: 'post.png', mimeType: 'image/png', buffer: tiny })
  await expect(page.locator('.cw-upload-preview img')).toHaveCount(1)
  await page.screenshot({ path: test.info().outputPath('creator-publish-implemented.png'), animations: 'disabled' })
  await page.getByRole('button', { name: '预览效果', exact: true }).click()
  const preview = page.getByRole('dialog', { name: '帖子发布预览', exact: true })
  await expect(preview.getByRole('heading', { name: '住进阳光里的小家' })).toBeVisible()
  await preview.getByRole('button', { name: '关闭发布预览', exact: true }).click()
  await page.getByRole('button', { name: '发布推广帖', exact: true }).click()
  await expect(page.getByRole('alert')).toContainText('服务暂不可用')
  await expect(page.getByLabel('帖子标题', { exact: true })).toHaveValue('住进阳光里的小家')
  await page.getByRole('button', { name: '发布推广帖', exact: true }).click()
  await expect(page).toHaveURL('/creator/posts?published=99')
  await expect(page.getByRole('status')).toContainText('推广帖发布成功')
  expect(state.calls.filter((call) => call.path === '/api/creator/posts').at(-1)!.body).toMatchObject({
    cooperationId: 3,
    photoFileIds: [55],
  })
  expect(state.calls.filter((call) => call.path === '/api/posts' && call.method === 'POST')).toHaveLength(0)
})

test('文字推广仍需已授权房源，图片可以留空，保持图文草稿', async ({ page }) => {
  const state = await fixture(page)
  await page.goto('/creator/publish')
  await page.getByLabel('帖子标题', { exact: true }).fill('一篇文字体验')
  await page.getByLabel('分享内容', { exact: true }).fill('分享真实的租住日常。')
  await page.getByRole('tab', { name: '发布文字', exact: true }).click()
  await expect(page.locator('.cw-upload-area')).toBeHidden()
  await expect(page.getByRole('button', { name: '发布推广帖', exact: true })).toBeDisabled()
  await page.getByLabel('关联推广房源', { exact: true }).selectOption('3')
  await page.getByRole('button', { name: '发布推广帖', exact: true }).click()
  await expect(page).toHaveURL('/creator/posts?published=99')
  expect(state.calls.find((call) => call.path === '/api/creator/posts')!.body).toMatchObject({
    cooperationId: 3,
    photoFileIds: [],
  })
})

test('没有creator时入口仍为申请，直接工作台地址也不会发出私有概览请求', async ({ page, context }) => {
  const state = await fixture(page, { roles: ['TENANT', 'OWNER'] })
  await page.goto('/')
  await page.getByRole('button', { name: '更多', exact: true }).hover()
  const entry = page.getByRole('link', { name: '申请成为创作者', exact: true })
  await expect(entry).not.toHaveAttribute('target', '_blank')
  await entry.click()
  await expect(page).toHaveURL('/creator-application')
  expect(context.pages()).toHaveLength(1)
  for (const path of ['/creator', '/creator/posts', '/creator/publish']) {
    await page.goto(path)
    await expect(page).toHaveURL('/creator-application')
  }
  expect(state.calls.filter((call) => call.path.startsWith('/api/creator/'))).toHaveLength(0)
})

test('概览失败可重试，窄电脑窗口不横向溢出，返回用户端恢复唯一全局菜单', async ({ page }) => {
  await fixture(page, { failOverview: true, roles: ['TENANT', 'OWNER', 'CREATOR'] })
  await page.goto('/creator')
  await page.getByRole('button', { name: '重新加载概览', exact: true }).click()
  await expect(page.locator('.cw-stat-value')).toHaveCount(4)
  await page.setViewportSize({ width: 1280, height: 900 })
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
  await page.getByRole('link', { name: '发布推广帖', exact: true }).click()
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
  await page.getByRole('link', { name: '返回享租客', exact: true }).click()
  await expect(page.locator('.discovery-sidebar')).toHaveCount(1)
  await expect(page.locator('.cw-sidebar')).toHaveCount(0)
  await page.goto('/owner/properties')
  await expect(page.getByRole('navigation', { name: '房东工作台导航' })).toBeVisible()
  await expect(page.getByRole('link', { name: '房源管理', exact: true })).toHaveAttribute('aria-current', 'page')
  await expect(page.locator('.discovery-sidebar')).toHaveCount(0)
})

test.describe('手机创作者工作台', () => {
  test.use({ viewport: { width: 390, height: 844 }, hasTouch: true })
  test('浅色和深色下的统计说明、时间和操作菜单对比度足够', async ({ page }) => {
    await fixture(page)
    await page.emulateMedia({ colorScheme: 'light' })
    await page.goto('/creator')
    await expect(page.locator('.cw-post-row')).toHaveCount(3)
    for (const theme of ['light', 'dark']) {
      if (theme === 'dark') await page.getByRole('switch', { name: '夜间模式' }).tap()
      await expect(page.locator('html')).toHaveAttribute('data-theme', theme)
      const ratios = await page.evaluate(() => {
        const luminance = (color: string) => {
          const channels = color.match(/[\d.]+/g)!.map((value) => Number(value) / 255)
          const [r, g, b] = channels.map((c) => (c <= 0.04045 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4))
          return 0.2126 * r! + 0.7152 * g! + 0.0722 * b!
        }
        const contrast = (selector: string) => {
          const node = document.querySelector(selector)!
          const surface = node.closest('.cw-stats, .cw-panel')!
          const a = luminance(getComputedStyle(node).color)
          const b = luminance(getComputedStyle(surface).backgroundColor)
          return (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05)
        }
        return {
          label: contrast('.cw-stat-label'),
          note: contrast('.cw-stat-note'),
          posted: contrast('.cw-post-meta time'),
          actions: contrast('.cw-post-menu summary'),
        }
      })
      for (const [name, ratio] of Object.entries(ratios)) {
        expect.soft(ratio, theme + ' ' + name).toBeGreaterThanOrEqual(name === 'actions' ? 3 : 4.5)
      }
    }
    const summary = page.locator('.cw-post-menu summary').first()
    await summary.focus()
    await page.keyboard.press('Enter')
    await expect(page.locator('.cw-post-menu').first().getByRole('button', { name: '下架帖子' })).toBeVisible()
  })

  test('最近发布的日期与时分各自完整，发布字样紧跟时间', async ({ page }) => {
    await fixture(page)
    await page.goto('/creator')
    const stamp = page.locator('.cw-post-meta time').first()
    await expect(stamp).toHaveAttribute('datetime', time)
    await expect(stamp).toHaveText('2026年11月26日 14:30 发布')
    for (const width of [320, 360, 390, 710]) {
      await page.setViewportSize({ width, height: 844 })
      const lines = await stamp.evaluate((el) => {
        const node = el.firstChild!
        const split = node.textContent!.indexOf(' ')
        const lineCount = (start: number, end: number) => {
          const range = document.createRange()
          range.setStart(node, start)
          range.setEnd(node, end)
          return range.getClientRects().length
        }
        return [lineCount(0, split), lineCount(split + 1, node.textContent!.length)]
      })
      expect.soft(lines, '日期与时间分行，宽度 ' + width).toEqual([1, 1])
    }
  })

  test('首屏统计分为两列，抽屉可收起且发布表单拥有完整宽度', async ({ page }) => {
    await fixture(page)
    await page.goto('/creator')
    const stats = page.locator('.cw-stats .cw-stat')
    await expect(stats).toHaveCount(4)
    const columns = await stats.evaluateAll(items => new Set(items.map(item => item.getBoundingClientRect().x)).size)
    expect(columns).toBe(2)
    await expect(page.locator('.cw-post-row').first()).toBeInViewport()
    const trigger = page.getByRole('button', { name: '打开创作者侧栏' })
    await trigger.tap()
    const menu = page.getByRole('dialog', { name: '创作者侧栏' })
    await expect(menu.getByRole('link', { name: '返回享租客' })).toBeVisible()
    await menu.getByRole('link', { name: '发布推广帖' }).tap()
    await expect(menu).toBeHidden()
    await expect(page.locator('.cw-upload-area')).toBeVisible()
    expect((await page.locator('.cw-upload-area').boundingBox())?.width).toBeGreaterThan(300)
    await trigger.tap()
    await page.keyboard.press('Escape')
    await expect(trigger).toBeFocused()
  })
})
