import { test, expect, type Page } from '@playwright/test'
import { existsSync, readFileSync } from 'node:fs'
import { mockConversationSocket } from './conversation-fixture'
const time = '2026-11-25T08:00:00Z'
const viewer = { id: 42, username: '当前用户', roles: ['TENANT'] }
const author = { userId: 99, username: '住在阳光里', displayName: '住在阳光里', bio: '记录租住生活' }
const image = existsSync('../.local/home-a-photo.jpg')
  ? readFileSync('../.local/home-a-photo.jpg')
  : Buffer.from(
      'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=',
      'base64',
    )
const postItem = {
  id: 5,
  authorUserId: 99,
  authorUsername: author.username,
  title: '在杭州，找到一个有阳光的家',
  body: '搬来杭州的第三个月，终于拥有了一个能晒到太阳的小客厅。周末窝在沙发上看书，普通的日子也变得很可爱。',
  photoFileIds: [11, 12, 13],
  cooperationId: null,
  cardActive: false,
  status: 'PUBLIC',
  version: 0,
  createdAt: time,
  province: '浙江省',
  city: '杭州市',
  district: '西湖区',
}
const people = Array.from({ length: 23 }, (_, index) => ({
  userId: index === 1 ? 2 : index + 2,
  chatScope: index === 1 ? 'OWNER' : 'PERSONAL',
  username: `好友${String(index === 1 ? 1 : index + 1).padStart(2, '0')}`,
  displayName: `好友${String(index === 1 ? 1 : index + 1).padStart(2, '0')}`,
  conversationId: 101 + index,
  lastMessageAt: time,
}))
async function fixture(page: Page, { login = true, failShare = false, noPhoto = false } = {}) {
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
  const item = {
    ...postItem,
    photoFileIds: noPhoto ? [] : postItem.photoFileIds,
    body: noPhoto ? '文字帖子内容，和朋友分享租住生活的点滴。'.repeat(40) : postItem.body,
  }
  const writes: { path: string; method: string; body: any }[] = [],
    queries: URL[] = []
  let social = { likeCount: 63, favoriteCount: 51, commentCount: 5, liked: false, favorited: false },
    next = 200
  const saved = new Map<string, unknown>(),
    messages = new Map<number, any[]>()
  for (const person of people)
    messages.set(person.conversationId, [
      {
        id: person.conversationId,
        senderUserId: person.userId,
        body: '之前聊过的话',
        createdAt: time,
        kind: 'TEXT',
        sharedPost: null,
      },
    ])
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
          message: status === 200 ? '成功' : '分享未确认，请重试',
          data,
        },
      })
    const list = (items: unknown[]) => send({ items, page: 1, size: 20, total: items.length })
    if (method === 'GET') queries.push(url)
    else writes.push({ path, method, body: req.postData() ? req.postDataJSON() : null })
    if (path === '/api/me') return send(viewer)
    if (path === '/api/me/unread-counts') return send({ notifications: 0, messages: 0 })
    if (path === '/api/posts' || path === '/api/discovery/posts') return list([item])
    if (path === '/api/posts/5') return send(item)
    if (path === '/api/posts/5/social') return send(social)
    if (path === '/api/posts/5/like') {
      social = { ...social, liked: method === 'PUT', likeCount: method === 'PUT' ? 64 : 63 }
      return send(social)
    }
    if (path === '/api/favorites/5') {
      social = { ...social, favorited: method === 'PUT', favoriteCount: method === 'PUT' ? 52 : 51 }
      return send(null)
    }
    if (path === '/api/posts/5/comments')
      return list([
        {
          id: 1,
          author: { userId: 2, username: '好友01', displayName: '好友01', bio: '' },
          body: '这个采光太舒服了，想问问月租多少？',
          createdAt: time,
          replyToCommentId: null,
          likeCount: 12,
          liked: false,
        },
        {
          id: 2,
          author,
          body: '整租每月3200元，离地铁站步行五分钟。',
          createdAt: time,
          replyToCommentId: 1,
          replyToUsername: '好友01',
          likeCount: 5,
          liked: false,
        },
        {
          id: 3,
          author: { ...author, userId: 3, username: '好友02' },
          body: '谢谢回复！',
          createdAt: time,
          replyToCommentId: 2,
          replyToUsername: author.username,
          likeCount: 0,
          liked: false,
        },
        {
          id: 4,
          author: { ...author, userId: 4, username: '好友03' },
          body: '窗边太治愈了',
          createdAt: time,
          replyToCommentId: 1,
          replyToUsername: '好友01',
          likeCount: 0,
          liked: false,
        },
        {
          id: 5,
          author: { ...author, userId: 5, username: '好友04' },
          body: '请问还可以预约看房吗？',
          createdAt: time,
          replyToCommentId: null,
          likeCount: 0,
          liked: false,
        },
      ])
    if (path === '/api/users/99/profile') return send(author)
    if (path === '/api/users/99/follow') return send({ following: method === 'PUT', followsMe: false })
    if (path === '/api/discovery/location/status') return send({ enabled: false })
    if (path === '/api/me/share-recipients') {
      const pageNo = Number(url.searchParams.get('page') ?? 1),
        size = Number(url.searchParams.get('size') ?? 11),
        q = url.searchParams.get('q') ?? ''
      const data = people.filter((person) => person.username.includes(q))
      return send({
        items: data.slice((pageNo - 1) * size, pageNo * size),
        page: pageNo,
        size,
        total: data.length,
      })
    }
    if (path === '/api/posts/5/shares') {
      const input = req.postDataJSON()
      let result = saved.get(input.requestId)
      if (!result) {
        const recipients = input.conversationIds.map((id: number) => {
          const person = people.find((p) => p.conversationId === id)!,
            rows = messages.get(person.conversationId)!,
            postId = next++
          rows.push({
            id: postId,
            senderUserId: 42,
            body: '分享了一个帖子',
            createdAt: time,
            kind: 'POST_SHARE',
            sharedPost: {
              postId: 5,
              available: true,
              title: item.title,
              body: item.body.slice(0, 280),
              photoFileId: item.photoFileIds[0] ?? null,
              authorUserId: 99,
              authorUsername: author.username,
            },
          })
          const noteId = input.note ? next++ : null
          if (noteId)
            rows.push({
              id: noteId,
              senderUserId: 42,
              body: input.note,
              createdAt: time,
              kind: 'TEXT',
              sharedPost: null,
            })
          return {
            userId: person.userId,
            conversationId: person.conversationId,
            postMessageId: postId,
            noteMessageId: noteId,
          }
        })
        result = { requestId: input.requestId, recipients }
        saved.set(input.requestId, result)
      }
      if (failShare) {
        failShare = false
        return send(null, 503)
      }
      return send(result)
    }
    if (path === '/api/conversations')
      return list(
        people.slice(0, 10).map((person) => ({
          id: person.conversationId,
          otherUserId: person.userId,
          otherDisplayName: person.username,
          contextType: 'POST',
          contextId: 5,
          lastMessage: '分享了一个帖子',
          lastMessageAt: time,
        })),
      )
    const detail = path.match(/^\/api\/conversations\/(\d+)$/)
    if (detail) {
      const peer = people.find(p => p.conversationId === Number(detail[1]))!
      return send({id: peer.conversationId, otherUserId: peer.userId, otherDisplayName: peer.displayName,
        other: {userId: peer.userId, chatScope: peer.chatScope}, contexts: [], unread: false})
    }
    const history = path.match(/^\/api\/conversations\/(\d+)\/messages$/)
    if (history) return list(messages.get(Number(history[1])) ?? [])
    if (/^\/api\/files\/\d+\/content$/.test(path))
      return route.fulfill({
        status: 200,
        contentType: existsSync('../.local/home-a-photo.jpg') ? 'image/jpeg' : 'image/png',
        body: image,
      })
    return send(null)
  })
  return { writes, queries, messages, socket }
}
async function openPost(page: Page) {
  await page.goto('/')
  await page.getByRole('button', { name: `阅读帖子：${postItem.title}` }).click()
  const dialog = page.getByRole('dialog', { name: '帖子详情', exact: true })
  await expect(dialog).toBeVisible()
  return dialog
}
test('帖子采用设计图布局，回复可展开，快捷分享展示11条会话与查看更多', async ({ page }) => {
  const state = await fixture(page)
  const dialog = await openPost(page)
  await expect(dialog.getByRole('button', { name: '收藏帖子', exact: true })).toContainText('51')
  await dialog.getByRole('button', { name: '下一张图片' }).click()
  await expect(dialog.locator('.user-post-media > img')).toHaveAttribute('src', '/api/files/12/content')
  await expect(dialog.getByText('展开 2 条回复', { exact: true })).toBeVisible()
  await dialog.getByText('展开 2 条回复', { exact: true }).click()
  await expect(dialog.locator('.discussion-comment').filter({ hasText: '谢谢回复！' })).toBeVisible()
  await page.screenshot({ path: test.info().outputPath('post-detail-v2-implemented.png'), animations: 'disabled' })
  await dialog.getByRole('button', { name: '分享帖子', exact: true }).click()
  const popup = page.getByRole('dialog', { name: '分享到', exact: true })
  await expect(popup.locator('.share-quick-grid > button')).toHaveCount(12)
  await expect(popup.getByRole('button', { name: '分享给好友11 · 个人', exact: true })).toBeVisible()
  await expect(popup.getByRole('button', { name: '分享给好友12 · 个人', exact: true })).toHaveCount(0)
  expect(
    state.queries.some(
      (url) => url.pathname === '/api/me/share-recipients' && url.searchParams.get('size') === '11',
    ),
  ).toBe(true)
  await page.screenshot({ path: test.info().outputPath('post-share-quick.png'), animations: 'disabled' })
  await page.keyboard.press('Escape')
  await expect(popup).toHaveCount(0)
  await expect(dialog).toBeVisible()
})
test('查看更多可多选，附言和帖子分别发送，响应丢失重试不重复', async ({ page }) => {
  const state = await fixture(page, { failShare: true })
  const dialog = await openPost(page)
  await dialog.getByRole('button', { name: '分享帖子' }).click()
  await page.getByRole('button', { name: '查看更多分享用户' }).click()
  const picker = page.getByRole('dialog', { name: '选择分享用户', exact: true })
  await expect(picker.locator('.share-compose')).toHaveCount(0)
  await picker.getByRole('checkbox', { name: '选择好友01 · 个人', exact: true }).check()
  await expect(picker.getByRole('button', { name: '选择好友01 · 个人', exact: true })).toHaveAttribute(
    'aria-pressed',
    'true',
  )
  await picker.getByRole('checkbox', { name: '选择好友01 · 房东', exact: true }).check()
  await picker.getByRole('textbox', { name: '分享附言' }).fill('这个家采光很好，周末一起去看看。')
  // 核对最终布局，避免全局label/footer样式把联系人与发送区挤成错误方向。
  const row = picker.locator('.share-recipient').first()
  const checkboxBox = await row.locator('input').boundingBox()
  const avatarBox = await row.locator('.share-avatar').boundingBox()
  expect(checkboxBox).not.toBeNull()
  expect(avatarBox).not.toBeNull()
  expect(avatarBox!.x).toBeGreaterThan(checkboxBox!.x + checkboxBox!.width)
  expect(
    Math.abs(checkboxBox!.y + checkboxBox!.height / 2 - avatarBox!.y - avatarBox!.height / 2),
  ).toBeLessThan(2)
  const noteBox = await picker.locator('.share-note').boundingBox()
  const sendBox = await picker.getByRole('button', { name: '发送', exact: true }).boundingBox()
  expect(noteBox).not.toBeNull()
  expect(sendBox).not.toBeNull()
  expect(sendBox!.y).toBeGreaterThan(noteBox!.y + noteBox!.height)
  await page.screenshot({ path: test.info().outputPath('post-share-picker.png'), animations: 'disabled' })
  await picker.getByRole('button', { name: '发送', exact: true }).click()
  await expect(picker.getByRole('alert')).toContainText('分享未确认')
  await expect(picker.getByRole('textbox', { name: '分享附言' })).toHaveValue(
    '这个家采光很好，周末一起去看看。',
  )
  await picker.getByRole('button', { name: '发送', exact: true }).click()
  await expect(picker).toHaveCount(0)
  await expect(dialog.getByRole('status')).toHaveText('已分享至 2 个会话')
  const sends = state.writes.filter((row) => row.path === '/api/posts/5/shares')
  expect(sends).toHaveLength(2)
  expect(sends[0]!.body.requestId).toBe(sends[1]!.body.requestId)
  expect(sends[0]!.body.conversationIds).toEqual([101, 102])
  expect(state.messages.get(101)).toHaveLength(3)
  expect(state.messages.get(102)).toHaveLength(3)
  await page.goto('/messages')
  await page.getByRole('button', { name: '查看留言', exact: true }).first().click()
  const card = page.locator('.shared-post-card')
  await expect(card.getByRole('img', { name: '分享帖子的第一张图片' })).toHaveAttribute(
    'src',
    '/api/files/11/content',
  )
  await expect(card.locator('.shared-post-author')).toContainText(author.username)
  await expect(page.getByText('这个家采光很好，周末一起去看看。', { exact: true })).toBeVisible()
  await page.screenshot({ path: test.info().outputPath('chat-post-shares.png'), animations: 'disabled' })
})
for (const width of [1440, 390]) test(`快捷用户预选同步、最近聊天翻页后仍可选择 ${width}px`, async ({ page }) => {
  const state = await fixture(page)
  await page.setViewportSize({ width, height: 900 })
  const dialog = await openPost(page)
  await dialog.getByRole('button', { name: '分享帖子' }).click()
  await page.getByRole('button', { name: '分享给好友01 · 个人', exact: true }).click()
  const picker = page.getByRole('dialog', { name: '选择分享用户' })
  await expect(picker.getByRole('checkbox', { name: '选择好友01 · 个人', exact: true })).toBeChecked()
  await picker.getByRole('button', { name: '选择好友01 · 个人', exact: true }).click()
  await expect(picker.locator('.share-compose')).toHaveCount(0)
  await picker.getByRole('button', { name: '加载更多用户' }).click()
  await expect(picker.getByRole('checkbox')).toHaveCount(23)
  await expect(picker.getByRole('search')).toHaveCount(0)
  await picker.getByRole('checkbox', { name: '选择好友23' }).check()
  await picker.getByRole('textbox', { name: '分享附言' }).fill('一起看房')
  await picker.getByRole('button', { name: '发送', exact: true }).click()
  await expect(picker).toHaveCount(0)
  expect(state.writes.find(w => w.path.endsWith('/shares'))?.body.conversationIds).toEqual([123])
  expect(state.queries.filter(u => u.pathname.endsWith('/share-recipients')).every(u => !u.searchParams.has('q'))).toBe(true)
})
test('无图分享在聊天显示省略文字及帖主信息，可点击打开原帖子', async ({ page }) => {
  await fixture(page, { noPhoto: true })
  const dialog = await openPost(page)
  await dialog.getByRole('button', { name: '分享帖子' }).click()
  await page.getByRole('button', { name: '分享给好友01 · 个人', exact: true }).click()
  await page
    .getByRole('dialog', { name: '选择分享用户' })
    .getByRole('button', { name: '发送', exact: true })
    .click()
  await page.goto('/messages')
  await page.getByRole('button', { name: '查看留言', exact: true }).first().click()
  const card = page.locator('.shared-post-card')
  await expect(card.locator('img')).toHaveCount(0)
  await expect(card.locator('.shared-post-text')).toBeVisible()
  expect(await card.locator('.shared-post-text').evaluate((el) => getComputedStyle(el).webkitLineClamp)).toBe(
    '6',
  )
  await expect(card.locator('.shared-post-author')).toContainText(author.username)
  await page.screenshot({ path: test.info().outputPath('chat-post-share-text.png'), animations: 'disabled' })
  await card.getByRole('link', { name: `查看分享的帖子：${postItem.title}` }).click()
  await expect(page).toHaveURL('/posts/5')
})
test('复制链接和二维码可匿名使用，不请求私有收件人接口', async ({ page }) => {
  const state = await fixture(page, { login: false })
  await page.context().grantPermissions(['clipboard-read', 'clipboard-write'])
  const dialog = await openPost(page)
  await dialog.getByRole('button', { name: '分享帖子' }).click()
  const popup = page.getByRole('dialog', { name: '分享到', exact: true })
  await popup.getByRole('button', { name: '复制链接', exact: true }).click()
  await expect(popup.getByRole('status')).toContainText('链接已复制')
  expect(await page.evaluate(() => navigator.clipboard.readText())).toBe('http://127.0.0.1:4173/posts/5')
  await popup.getByRole('button', { name: '扫码分享', exact: true }).click()
  const qr = page.getByRole('dialog', { name: '扫码分享', exact: true })
  await expect(qr.getByRole('img', { name: '帖子分享二维码' })).toHaveAttribute(
    'src',
    /^data:image\/png;base64,/,
  )
  expect(state.queries.some((url) => url.pathname === '/api/me/share-recipients')).toBe(false)
})
