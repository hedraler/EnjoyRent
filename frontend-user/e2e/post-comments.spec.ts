import { test, expect, type Page } from '@playwright/test'
import { mockConversationSocket } from './conversation-fixture'
const author = { userId: 9, username: 'room_author', displayName: '分享日常', bio: '记录租住生活。' }
const reader = { userId: 2, username: 'window_reader', displayName: '窗边的人', bio: '喜欢阳光。' }
const viewer = { id: 42, username: 'current_reader', roles: ['TENANT'] }
const time = '2026-11-25T03:00:00Z'
const postItem = {
  id: 5,
  authorUserId: 9,
  title: '窗边的生活',
  body: '阳光洒在窗台，分享今天的小日常。',
  photoFileIds: [],
  cooperationId: null,
  propertyId: null,
  cardActive: false,
  status: 'PUBLIC',
  version: 0,
  createdAt: time,
  province: '浙江省',
  city: '杭州市',
  district: '西湖区',
}
const property = {
  id: 7,
  title: '示例房源',
  description: '周末可以预约看房。',
  city: '杭州市',
  district: '西湖区',
  community: '示例社区',
  rentalMode: 'WHOLE',
  photoFileIds: [],
  units: [{ id: 71, name: '整套', code: 'WHOLE', area: 50, monthlyRentFen: 300000 }],
  status: 'APPROVED',
  published: true,
  version: 0,
  revisionNumber: 1,
  history: [],
}
async function fixture(page: Page, { login = true, failSend = false, failPage = false } = {}) {
  await mockConversationSocket(page, viewer.id)
  if (login)
    await page.addInitScript(
      (person) =>
        localStorage.setItem(
          'enjoy-rent.tokens',
          JSON.stringify({ accessToken: 'fixture-access', refreshToken: 'fixture-refresh', user: person }),
        ),
      viewer,
    )
  const writes: { path: string; method: string; body: any }[] = []
  let comments = Array.from({ length: 35 }, (_, index) => ({
    id: index + 1,
    author: reader,
    body: `评论内容 ${index + 1}`,
    createdAt: time,
    replyToCommentId: null as number | null,
    replyToUsername: null as string | null,
    likeCount: 0,
    liked: false,
  }))
  const saved = new Map<string, (typeof comments)[number]>()
  await page.route('**/api/**', (route) => {
    const req = route.request(),
      url = new URL(req.url()),
      path = url.pathname,
      method = req.method()
    const send = (data: unknown, status = 200) =>
      route.fulfill({
        status,
        json: {
          code: status === 200 ? 0 : 50301,
          message: status === 200 ? '成功' : '服务暂不可用，请稍后重试',
          data,
        },
      })
    const list = (items: unknown[]) => send({ items, page: 1, size: 12, total: items.length })
    if (method !== 'GET') writes.push({ path, method, body: req.postData() ? req.postDataJSON() : null })
    if (path === '/api/me') return send(viewer)
    if (path === '/api/me/unread-counts') return send({ notifications: 0, messages: 0 })
    if (path === '/api/discovery/location/status') return send({ enabled: false })
    if (path === '/api/discovery/posts' || path === '/api/posts') return list([postItem])
    if (path === '/api/posts/5') return send(postItem)
    if (path === '/api/properties/7') return send(property)
    if (path === '/api/properties/7/social')
      return send({
        owner: author,
        likeCount: 0,
        favoriteCount: 0,
        commentCount: comments.length,
        liked: false,
        favorited: false,
      })
    if (/^\/api\/users\/\d+\/follow$/.test(path)) return send({ following: false, followsMe: false })
    if (/^\/api\/users\/\d+\/profile$/.test(path)) return send(path.includes('/9/') ? author : reader)
    if (/^\/api\/users\/\d+\/home$/.test(path))
      return send({ ...(path.includes('/9/') ? author : reader), followingCount: 0, followerCount: 0 })
    if (/^\/api\/users\/\d+\/home\/posts$/.test(path))
      return list([
        {
          ...postItem,
          author: reader,
          title: '读者的公开分享',
          promotion: false,
          likeCount: 0,
          liked: false,
        },
      ])
    if (/^\/api\/users\/\d+\/posts$/.test(path))
      return list([{ ...postItem, authorUserId: 2, title: '读者的公开分享' }])
    if (/^\/api\/(posts|properties)\/\d+\/comments$/.test(path)) {
      if (method === 'GET') {
        const pageNo = Number(url.searchParams.get('page') ?? 1)
        if (pageNo === 2 && failPage) {
          failPage = false
          return send(null, 503)
        }
        return send({
          items: comments.slice((pageNo - 1) * 20, pageNo * 20),
          page: pageNo,
          size: 20,
          total: comments.length,
        })
      }
      const input = req.postDataJSON()
      let value = saved.get(input.requestId)
      if (!value) {
        value = {
          id: 100 + saved.size,
          author: { userId: 42, username: viewer.username, displayName: viewer.username, bio: '' },
          body: input.body,
          createdAt: time,
          replyToCommentId: input.replyToCommentId,
          replyToUsername: input.replyToCommentId ? reader.username : null,
          likeCount: 0,
          liked: false,
        }
        comments.push(value)
        saved.set(input.requestId, value)
      }
      if (failSend) {
        failSend = false
        return send(null, 503)
      }
      return send(value)
    }
    const liked = path.match(/\/comments\/(\d+)\/like$/)
    if (liked) {
      const value = comments.find((item) => item.id === Number(liked[1]))!
      value.liked = method === 'PUT'
      value.likeCount = value.liked ? 1 : 0
      return send(value)
    }
    const removed = path.match(/\/comments\/(\d+)$/)
    if (removed && method === 'DELETE') {
      comments = comments.filter((item) => item.id !== Number(removed[1]))
      return send(null)
    }
    return send(null)
  })
  return writes
}
test('帖子浮窗显示可滚动评论，头像和用户名可进入公开主页', async ({ page }) => {
  const writes = await fixture(page)
  await page.goto('/')
  await page.getByRole('button', { name: '阅读帖子：窗边的生活' }).click()
  const dialog = page.getByRole('dialog', { name: '帖子详情' })
  await expect(dialog.getByText('咨询作者', { exact: true })).toHaveCount(0)
  await expect(dialog.getByRole('heading', { name: '共 35 条评论' })).toBeVisible()
  const reading = dialog.getByLabel('帖子正文和评论', { exact: true })
  expect(await reading.evaluate((el) => el.scrollHeight > el.clientHeight)).toBe(true)
  const headerBefore = await dialog.locator('.user-post-copy > header').boundingBox()
  const inputBefore = await dialog.getByRole('textbox', { name: '评论内容' }).boundingBox()
  await reading.evaluate((el) => (el.scrollTop = 150))
  expect((await dialog.locator('.user-post-copy > header').boundingBox())!.y).toBe(headerBefore!.y)
  expect((await dialog.getByRole('textbox', { name: '评论内容' }).boundingBox())!.y).toBe(inputBefore!.y)
  await page.screenshot({ path: '../.local/post-comments-desktop.png', animations: 'disabled' })
  await dialog.getByRole('link', { name: '查看window_reader的主页', exact: true }).first().click()
  await expect(page).toHaveURL('/users/2')
  await expect(page.getByRole('heading', { name: reader.displayName, exact: true })).toBeVisible()
  await expect(page.getByRole('heading', { name: '读者的公开分享' })).toBeVisible()
  expect(writes.some((item) => item.path === '/api/conversations')).toBe(false)
})
for (const subject of ['posts', 'properties']) {
  test(`${subject} 评论支持回复、请求重试和点赞取消`, async ({ page }) => {
    const writes = await fixture(page, { failSend: true })
    await page.goto(subject === 'posts' ? '/posts/5' : '/find?homePost=7')
    const comments = page.getByRole('region', { name: '评论区', exact: true })
    await expect(comments.getByText('评论内容 1', { exact: true })).toBeVisible()
    await comments.getByRole('button', { name: '点赞评论：评论内容 1', exact: true }).click()
    await expect(
      comments.getByRole('button', { name: '取消点赞评论：评论内容 1', exact: true }),
    ).toHaveAttribute('aria-pressed', 'true')
    await comments.getByRole('button', { name: '取消点赞评论：评论内容 1', exact: true }).click()
    await comments.getByRole('button', { name: '回复window_reader的评论', exact: true }).first().click()
    await page.getByRole('textbox', { name: '评论内容' }).fill('谢谢你的回复 <b>按文字展示</b>')
    await page.getByRole('button', { name: '发布评论' }).click()
    await expect(page.getByRole('alert')).toContainText('服务暂不可用')
    await expect(page.getByRole('textbox', { name: '评论内容' })).toHaveValue(
      '谢谢你的回复 <b>按文字展示</b>',
    )
    await page.getByRole('button', { name: '发布评论' }).click()
    await expect(comments.getByText('谢谢你的回复 <b>按文字展示</b>', { exact: false })).toHaveCount(1)
    const sent = writes.filter((item) => item.method === 'POST' && item.path.endsWith('/comments'))
    expect(sent).toHaveLength(2)
    expect(sent[0]!.body.requestId).toBe(sent[1]!.body.requestId)
    expect(sent[0]!.body.replyToCommentId).toBe(1)
    expect(sent[0]!.body).not.toHaveProperty('authorUserId')
    await expect(page.getByRole('textbox', { name: '评论内容' })).toHaveValue('')
  })
}
test('匿名可阅读评论和主页，点赞引导登录且不发写请求', async ({ page }) => {
  const writes = await fixture(page, { login: false })
  await page.goto('/posts/5')
  await page.getByRole('button', { name: '点赞评论：评论内容 1', exact: true }).click()
  await expect(page).toHaveURL('/login?redirect=/posts/5')
  expect(writes).toHaveLength(0)
  await page.goto('/users/2')
  await expect(page.getByRole('heading', { name: reader.displayName, exact: true })).toBeVisible()
})
test('评论分页失败保留已读评论，重试后追加且不重复', async ({ page }) => {
  await fixture(page, { failPage: true })
  await page.goto('/posts/5')
  const comments = page.getByRole('region', { name: '评论区', exact: true })
  await expect(comments.locator('.discussion-comment')).toHaveCount(20)
  await comments.getByRole('button', { name: '加载更多评论' }).click()
  await expect(comments.getByRole('alert')).toContainText('服务暂不可用')
  await expect(comments.locator('.discussion-comment')).toHaveCount(20)
  await comments.getByRole('button', { name: '重试加载评论' }).click()
  await expect(comments.locator('.discussion-comment')).toHaveCount(35)
  await expect(comments.getByText('评论内容 1', { exact: true })).toHaveCount(1)
})
