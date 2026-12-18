import { test, expect, type Page } from '@playwright/test'
import { existsSync, readFileSync } from 'node:fs'
import { mockConversationSocket } from './conversation-fixture'
const time = '2026-11-26T03:00:00Z'
const viewer = { id: 42, username: 'sunny_reader', roles: ['TENANT'] }
const author = {
  userId: 9,
  username: 'sunny_home',
  displayName: '住在阳光里',
  bio: '记录租住日常，也收集生活里的小美好。',
}
const mine = { userId: 42, username: viewer.username, displayName: '小林同学', bio: '把日子过成喜欢的样子。' }
const titles = [
  '在杭州，找到一个有阳光的家',
  '周末的客厅，慢慢生活',
  '搬家后的小小幸福',
  '一个人住，也要好好吃饭',
  '窗边有风，心里有光',
  '我的租住日常',
  '值得收藏的小角落',
  '在这座城市安一个家',
]
const tiny = Buffer.from(
  'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=',
  'base64',
)
const photos = ['home-a-photo.jpg', 'home-a-bedroom.jpg', 'home-a-interior.jpg'].map((name) =>
  existsSync(`../.local/${name}`) ? readFileSync(`../.local/${name}`) : tiny,
)
async function fixture(page: Page, { login = true, failList = false, failLike = false, many = false } = {}) {
  if (login)
    await page.addInitScript(
      (person) =>
        localStorage.setItem(
          'enjoy-rent.tokens',
          JSON.stringify({ accessToken: 'fixture-access', refreshToken: 'fixture-refresh', user: person }),
        ),
      viewer,
    )
  const socket = await mockConversationSocket(page, 42)
  const calls: { path: string; method: string; body: any; query: URLSearchParams }[] = []
  let rows = Array.from({ length: many ? 17 : 8 }, (_, index) => ({
    id: 5 + index,
    author,
    title: titles[index % titles.length] + (index > 7 ? String(index) : ''),
    body: '和朋友分享租住生活的点滴。找到一个喜欢的角落，把普通的日子慢慢过好。'.repeat(8),
    photoFileIds: index % 4 === 2 ? [] : [11 + (index % 3)],
    promotion: index === 4,
    status: 'PUBLIC',
    version: 0,
    liked: index % 2 === 0,
    likeCount: 12 + index * 7,
  }))
  const hidden = { ...rows[0]!, id: 80, title: '留给自己的生活记录', status: 'HIDDEN', liked: false }
  let following = false,
    followers = 83
  const contact = {
    id: 700,
    otherUserId: 9,
    otherDisplayName: author.displayName,
    contextType: 'USER',
    contextId: 0,
    lastMessage: null,
    lastMessageAt: null,
  }
  await page.route('**/api/**', async (route) => {
    const req = route.request(),
      url = new URL(req.url()),
      path = url.pathname,
      method = req.method()
    calls.push({ path, method, body: req.postData() ? req.postDataJSON() : null, query: url.searchParams })
    const send = (data: unknown, status = 200) =>
      route.fulfill({
        status,
        json: {
          code: status === 200 ? 0 : 50301,
          message: status === 200 ? '成功' : '服务暂不可用，请重试',
          data,
        },
      })
    const list = (items: unknown[]) => {
      const pageNo = Number(url.searchParams.get('page') || 1),
        size = Number(url.searchParams.get('size') || 15)
      return send({
        items: items.slice((pageNo - 1) * size, pageNo * size),
        page: pageNo,
        size,
        total: items.length,
      })
    }
    if (path === '/api/me') return send(viewer)
    if (path === '/api/me/unread-counts') return send({ notifications: 0, messages: 0 })
    if (/^\/api\/users\/(9|42)\/home$/.test(path)) {
      const person = path.includes('/42/') ? mine : author
      return send({ ...person, followingCount: 58, followerCount: followers })
    }
    if (
      path === '/api/users/9/home/posts' ||
      path === '/api/me/home/posts' ||
      path === '/api/me/liked-posts'
    ) {
      if (failList) {
        failList = false
        return send(null, 503)
      }
      return list(
        path === '/api/me/liked-posts'
          ? rows.filter((item) => item.liked)
          : path === '/api/me/home/posts'
            ? [...rows.map((item) => ({ ...item, author: mine })), { ...hidden, author: mine }]
            : rows,
      )
    }
    if (path === '/api/users/9/follow') {
      if (method === 'PUT') {
        following = true
        followers++
      }
      if (method === 'DELETE') {
        following = false
        followers--
      }
      return send({ following, followsMe: false })
    }
    if (/^\/api\/posts\/\d+\/like$/.test(path)) {
      if (failLike) {
        failLike = false
        return send(null, 503)
      }
      const item = rows.find((item) => item.id === Number(path.split('/')[3]))!
      const liked = method === 'PUT'
      if (item.liked !== liked) item.likeCount += liked ? 1 : -1
      item.liked = liked
      return send({ likeCount: item.likeCount, liked, commentCount: 0, favoriteCount: 0, favorited: false })
    }
    if (path.endsWith('/hide')) {
      const id = Number(path.split('/')[3])
      rows = rows.map((item) => (item.id === id ? { ...item, status: 'HIDDEN' } : item))
      return send(null)
    }
    if (/^\/api\/posts\/\d+$/.test(path)) {
      const item = rows.find((item) => item.id === Number(path.split('/')[3]))!
      return send({
        ...item,
        authorUserId: 9,
        cooperationId: null,
        cardActive: false,
        createdAt: time,
        province: '浙江省',
        city: '杭州市',
        district: '西湖区',
      })
    }
    if (path.endsWith('/comments')) return list([])
    if (path.endsWith('/social'))
      return send({ liked: false, likeCount: 12, favoriteCount: 0, commentCount: 0, favorited: false })
    if (path === '/api/users/9/profile') return send(author)
    if (path === '/api/conversations' && method === 'POST') return send(contact)
    if (path === '/api/conversations') return list([]) // 目标不在列表页，仍须准确打开。
    if (path === '/api/conversations/700') return send(contact)
    if (path === '/api/conversations/700/messages') return list([])
    if (/^\/api\/files\/\d+\/content$/.test(path))
      return route.fulfill({
        contentType: photos[0] === tiny ? 'image/png' : 'image/jpeg',
        body: photos[(Number(path.split('/')[3]) - 11) % 3]!,
      })
    return send(null)
  })
  return { calls, socket }
}

test('主页切换手机与桌面宽度后重排列数，保留帖子且不触发布局观察循环', async ({ page }) => {
  await fixture(page, { login: false })
  await page.addInitScript(() => {
    window.addEventListener('error', event => {
      if (event.message?.includes('ResizeObserver')) document.documentElement.dataset.resizeError = event.message
    })
  })
  await page.goto('/users/9')
  const posts = page.locator('.profile-post-card')
  await expect(posts).toHaveCount(titles.length)
  const columns = page.locator('.profile-post-column')
  const desktopCount = await columns.count()
  expect(desktopCount).toBeGreaterThan(1)
  for (const width of [390, 1440, 320, 1440]) {
    await page.setViewportSize({ width, height: 900 })
    await expect(columns).toHaveCount(width === 1440 ? desktopCount : 1)
    await expect(posts).toHaveCount(titles.length)
    await page.evaluate(() => new Promise<void>(done => requestAnimationFrame(() => requestAnimationFrame(() => done()))))
    expect(await page.locator('html').getAttribute('data-resize-error')).toBeNull()
  }
})

test('他人主页展示公开资料、真实关注数及瀑布流，打开帖子沿用详情弹窗', async ({ page }) => {
  await fixture(page)
  await page.goto('/users/9')
  await expect(page.getByRole('heading', { name: author.displayName, exact: true })).toBeVisible()
  await expect(page.getByRole('tab', { name: '帖子', exact: true })).toBeVisible()
  await expect(page.getByRole('tab', { name: '点赞', exact: true })).toHaveCount(0)
  await expect(page.getByLabel('关注与粉丝')).toContainText('83 粉丝')
  await page.getByRole('button', { name: '关注，点击关注', exact: true }).click()
  await expect(page.getByLabel('关注与粉丝')).toContainText('84 粉丝')
  const rail = await page.locator('.discovery-sidebar').boundingBox()
  await page.locator('.workspace-main').evaluate((el) => (el.scrollTop = 300))
  expect((await page.locator('.discovery-sidebar').boundingBox())!.y).toBe(rail!.y)
  await expect(page.getByRole('search')).toHaveCount(0)
  await page.locator('.workspace-main').evaluate((el) => (el.scrollTop = 0))
  await page.screenshot({ path: test.info().outputPath('user-home-other.png'), animations: 'disabled' })
  await page.getByRole('button', { name: `阅读帖子：${titles[0]}`, exact: true }).click()
  await expect(page.getByRole('dialog', { name: '帖子详情', exact: true })).toBeVisible()
})

test('本人主页遮罩隐藏互动按钮，独有点赞栏目可取消点赞且保留失败重试', async ({ page }) => {
  const state = await fixture(page, { failLike: true })
  await page.goto('/me')
  await expect(page.getByRole('heading', { name: mine.displayName, exact: true })).toBeVisible()
  await expect(page.locator('.profile-actions-mask')).toBeVisible()
  await expect(page.getByRole('button', { name: '私信联系', exact: true })).toHaveCount(0)
  await expect(page.getByLabel('更多主页操作')).toHaveCount(0)
  await expect(page.locator('.user-home-actions button')).toHaveCount(0)
  await expect(page.getByText('已下架 · 仅自己可见', { exact: true })).toBeVisible()
  await page.screenshot({ path: test.info().outputPath('user-home-self.png'), animations: 'disabled' })
  await page.getByRole('tab', { name: '点赞', exact: true }).click()
  await expect(page.locator('.profile-post-card')).toHaveCount(4)
  const positions = await page.locator('.profile-post-cover').evaluateAll((elements) =>
    elements.map((element) => ({
      x: Math.round(element.getBoundingClientRect().x),
      y: Math.round(element.getBoundingClientRect().y),
    })),
  )
  expect(new Set(positions.map((position) => position.x)).size).toBe(4)
  expect(new Set(positions.map((position) => position.y)).size).toBe(1)
  await page.screenshot({ path: test.info().outputPath('user-home-likes.png'), animations: 'disabled' })
  await page.getByRole('button', { name: `取消点赞帖子：${titles[0]}`, exact: true }).click()
  await expect(page.getByRole('alert')).toContainText('服务暂不可用')
  await expect(page.locator('.profile-post-card')).toHaveCount(4)
  await page.getByRole('button', { name: `取消点赞帖子：${titles[0]}`, exact: true }).click()
  await expect(page.locator('.profile-post-card')).toHaveCount(3)
  expect(state.calls.filter((call) => /\/users\/42\/follow/.test(call.path))).toHaveLength(0)
  expect(state.calls.some((call) => call.path === '/api/me/liked-posts')).toBe(true)
})

test('自己的公开地址自动采用本人视图，仍可下架自己的帖子', async ({ page }) => {
  const state = await fixture(page)
  await page.goto('/users/42')
  await expect(page.getByRole('region', { name: '本人主页', exact: true })).toBeVisible()
  await expect(page.getByRole('tab', { name: '点赞', exact: true })).toBeVisible()
  await page.getByRole('button', { name: '下架帖子', exact: true }).first().click()
  await expect(page.getByText('已下架 · 仅自己可见', { exact: true })).toHaveCount(2)
  expect(state.calls.some((call) => call.path === '/api/me/home/posts')).toBe(true)
  expect(state.calls.some((call) => call.path === '/api/users/42/home/posts')).toBe(false)
})

test('私信打开指定用户会话，即使不在当前会话列表页也不自动发消息', async ({ page }) => {
  const state = await fixture(page)
  await page.goto('/users/9')
  await page.getByRole('button', { name: '私信联系', exact: true }).click()
  await expect(page).toHaveURL('/messages?conversation=700')
  await expect(page.getByRole('heading', { name: author.displayName, exact: true })).toBeVisible()
  await expect(page.getByRole('link', { name: '查看对方主页', exact: true })).toHaveAttribute(
    'href',
    '/users/9',
  )
  expect(
    state.calls.find((call) => call.path === '/api/conversations' && call.method === 'POST')!.body,
  ).toEqual({ contextType: 'USER', contextId: 9 })
  expect(state.socket.commands).toHaveLength(0)
})

test('匿名可浏览他人主页，关注和私信先登录，不读取本人点赞记录', async ({ page }) => {
  const state = await fixture(page, { login: false })
  await page.goto('/users/9')
  await page.getByRole('button', { name: '关注', exact: true }).click()
  await expect(page).toHaveURL('/login?redirect=/users/9')
  await page.goto('/users/9')
  await page.getByRole('button', { name: '私信联系', exact: true }).click()
  await expect(page).toHaveURL('/login?redirect=/users/9')
  expect(state.calls.some((call) => call.path === '/api/me/liked-posts')).toBe(false)
  expect(state.calls.filter((call) => call.method !== 'GET')).toHaveLength(0)
})

test('更多可复制主页链接，列表失败可重试和翻页', async ({ page }) => {
  const state = await fixture(page, { failList: true, many: true })
  await page.context().grantPermissions(['clipboard-read', 'clipboard-write'])
  await page.goto('/users/9')
  await expect(page.getByRole('heading', { name: author.displayName, exact: true })).toBeVisible()
  await page.getByRole('button', { name: '重新加载帖子', exact: true }).click()
  await expect(page.locator('.profile-post-card')).toHaveCount(15)
  await page.getByRole('button', { name: '下一页', exact: true }).click()
  await expect(page.locator('.profile-post-card')).toHaveCount(2)
  expect(
    state.calls.some((call) => call.path === '/api/users/9/home/posts' && call.query.get('page') === '2'),
  ).toBe(true)
  await page.getByLabel('更多主页操作').click()
  await page.getByRole('button', { name: '复制主页链接', exact: true }).click()
  expect(await page.evaluate(() => navigator.clipboard.readText())).toBe('http://127.0.0.1:4173/users/9')
})
