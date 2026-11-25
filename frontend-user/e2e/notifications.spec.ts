import { expect, test, type Page } from '@playwright/test'
import { existsSync, mkdirSync, readFileSync } from 'node:fs'
import type { ActivityNotice, FollowState } from '../src/social'

const time = '2026-11-24T02:30:00Z'
const person = { id: 42, username: '窗边的房东', roles: ['TENANT', 'OWNER'] }
const property = {
  id: 7,
  title: '住进有阳光的家',
  city: '杭州',
  district: '西湖区',
  community: '向阳里',
  rentalMode: 'WHOLE',
  photoFileIds: [11, 12],
  description: '阳光落在窗边，楼下就是公园。',
  units: [{ id: 71, code: 'WHOLE', name: '整套', area: 60, monthlyRentFen: 320000 }],
  updatedAt: time,
}
const photoPath = '../.local/home-a-photo.jpg'
const photo = existsSync(photoPath)
  ? readFileSync(photoPath)
  : Buffer.from(
      'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=',
      'base64',
    )
const base = (id: number, name: string): ActivityNotice => ({
  id,
  kind: 'COMMENT',
  actor: { userId: id + 100, displayName: name, bio: '把生活过成喜欢的样子' },
  createdAt: time,
  readAt: null,
  propertyId: 7,
  propertyTitle: property.title,
  photoFileId: 11,
  propertyAvailable: true,
  commentId: id + 200,
  body: '这个客厅的采光真好，请问周末方便看房吗？',
  commentDeleted: false,
  reply: false,
  relationship: { following: false, followsMe: false },
})

/** 用模拟API验证交互，不连接或启动实际后端。 */
async function fixture(
  page: Page,
  options: {
    roles?: string[]
    anonymous?: boolean
    failList?: boolean
    failReply?: boolean
    failFollow?: boolean
  } = {},
) {
  const viewer = { ...person, roles: options.roles ?? person.roles }
  if (!options.anonymous)
    await page.addInitScript(
      (user) =>
        localStorage.setItem(
          'enjoy-rent.tokens',
          JSON.stringify({ accessToken: 'fixture-access', refreshToken: 'fixture-refresh', user }),
        ),
      viewer,
    )
  const comments = [
    base(1, '小林同学'),
    { ...base(2, '一颗橙子'), body: null, commentDeleted: true },
    ...Array.from({ length: 18 }, (_, i) => ({
      ...base(i + 3, ['想住进晴天里', '阿禾', 'miao', '慢慢生活'][i % 4]!),
      readAt: time,
      body: [
        '想在这个阳台上养几盆花，下午的阳光一定很舒服。',
        '请问附近有地铁站吗？想了解一下日常通勤。',
        '喜欢这样简简单单、干干净净的小家。',
        '厨房看起来很宽敞，可以预约周六下午看房吗？',
      ][i % 4]!,
    })),
  ]
  const follows = [
    { ...base(51, 'miao'), kind: 'FOLLOW' as const, relationship: { following: false, followsMe: true } },
    { ...base(52, '山间有风'), kind: 'FOLLOW' as const, relationship: { following: true, followsMe: true } },
    {
      ...base(53, '慢慢生活'),
      kind: 'FOLLOW' as const,
      relationship: { following: false, followsMe: false },
    },
    { ...base(54, '小满'), kind: 'FOLLOW' as const, relationship: { following: true, followsMe: false } },
  ].map((item) => ({ ...item, propertyId: null, photoFileId: null, commentId: null, body: null }))
  const reactions = [
    { ...base(31, '暮色温柔'), kind: 'LIKE' as const },
    { ...base(32, '阿禾'), kind: 'FAVORITE' as const },
  ]
  const relationships = new Map<number, FollowState>(
    follows.map((item) => [item.actor.userId, { ...item.relationship }]),
  )
  const calls: { path: string; method: string; body: any }[] = []
  const queries: string[] = []
  let listFailed = false,
    replyFailed = false,
    followFailed = false
  const replyIds = new Set<string>()
  await page.route('**/api/**', async (route) => {
    const req = route.request(),
      url = new URL(req.url()),
      path = url.pathname,
      method = req.method()
    if (method !== 'GET') calls.push({ path, method, body: req.postData() ? req.postDataJSON() : null })
    const send = (data: unknown, status = 200) =>
      route.fulfill({
        status,
        json: {
          code: status === 200 ? 0 : 50301,
          message: status === 200 ? '成功' : '暂时无法连接，请重试',
          data,
        },
      })
    if (path === '/api/me') return send(viewer)
    if (path === '/api/me/unread-counts') return send({ notifications: 0, messages: 0 })
    if (path === '/api/owner-applications') return send({ items: [], total: 0, page: 1, size: 10 })
    if (path === '/api/activity-notifications') {
      queries.push(url.search)
      if (options.failList && !listFailed) {
        listFailed = true
        return send(null, 503)
      }
      const category = url.searchParams.get('category')
      const items =
        category === 'comments'
          ? comments
          : category === 'reactions'
            ? reactions
            : follows.map((item) => ({ ...item, relationship: relationships.get(item.actor.userId)! }))
      return send({ items, total: items.length, page: Number(url.searchParams.get('page')), size: 20 })
    }
    if (path.endsWith('/read')) return send(null)
    const match = path.match(/^\/api\/users\/(\d+)\/follow$/)
    if (match) {
      const id = Number(match[1]),
        current = relationships.get(id) ?? { following: false, followsMe: false }
      if (method !== 'GET') {
        if (options.failFollow && !followFailed) {
          followFailed = true
          return send(null, 503)
        }
        relationships.set(id, { ...current, following: method === 'PUT' })
      }
      return send(relationships.get(id) ?? current)
    }
    if (path === '/api/properties/7/comments') {
      if (method === 'POST') {
        const input = req.postDataJSON()
        replyIds.add(input.requestId)
        if (options.failReply && !replyFailed) {
          replyFailed = true
          return send(null, 503)
        }
        return send({
          id: 99,
          body: input.body,
          author: { userId: 42, displayName: viewer.username, bio: '' },
          createdAt: time,
          replyToCommentId: input.replyToCommentId,
        })
      }
      return send({ items: [], total: 0, page: 1, size: 20 })
    }
    if (path.endsWith('/social'))
      return send({
        owner: { userId: 42, displayName: viewer.username, bio: '' },
        likeCount: 2,
        favoriteCount: 1,
        commentCount: 0,
        liked: false,
        favorited: false,
      })
    if (path === '/api/properties/7') return send(property)
    if (path === '/api/discovery/posts') return send({ items: [], total: 0, page: 1, size: 12 })
    if (path === '/api/discovery/location/status') return send({ enabled: false })
    if (path === '/api/properties') return send({ items: [property], total: 1, page: 1, size: 12 })
    if (path.includes('/api/files/'))
      return route.fulfill({ contentType: existsSync(photoPath) ? 'image/jpeg' : 'image/png', body: photo })
    return send(null, 404)
  })
  return { calls, queries, relationships, replyIds }
}

test('通知分为三栏，评论具有头像昵称日期正文回复及首图，删除评论不允许回复', async ({ page }) => {
  await fixture(page)
  await page.goto('/notifications')
  await expect(page.getByRole('tab')).toHaveCount(3)
  const first = page.locator('[data-notice-id="1"]')
  await expect(first.getByRole('img', { name: '小林同学的头像', exact: true })).toBeVisible()
  await expect(first.getByText('小林同学', { exact: true })).toBeVisible()
  await expect(first.locator('time')).toHaveAttribute('datetime', time)
  await expect(first).toContainText('请问周末方便看房吗')
  await expect(first.locator('.activity-thumbnail img')).toHaveAttribute('src', '/api/files/11/content')
  const deleted = page.locator('[data-notice-id="2"]')
  await expect(deleted).toContainText('该评论已删除')
  await expect(deleted.getByRole('button', { name: '回复', exact: true })).toHaveCount(0)
  mkdirSync('../docs/designs', { recursive: true })
  await page.screenshot({ path: '../docs/designs/enjoy-rent-notifications-comments-desktop.png' })
  await page.getByRole('tab', { name: '赞和收藏', exact: true }).click()
  await expect(page.locator('[data-notice-id="31"]')).toContainText('赞了你的房源')
  await expect(page.locator('[data-notice-id="32"]')).toContainText('收藏了你的房源')
  await page.screenshot({ path: '../docs/designs/enjoy-rent-notifications-reactions-desktop.png' })
})

test('通知正文独立滚动，侧栏搜索和分类菜单固定，键盘支持切换栏目', async ({ page }) => {
  await fixture(page)
  await page.goto('/notifications')
  await expect(page.locator('.activity-row')).toHaveCount(20)
  const targets = [
    page.locator('.discovery-sidebar'),
    page.locator('.discovery-top'),
    page.locator('.activity-toolbar'),
  ]
  const before = await Promise.all(targets.map((item) => item.boundingBox()))
  const scroll = page.getByRole('tabpanel'),
    box = await scroll.boundingBox()
  await page.mouse.move(box!.x + box!.width / 2, box!.y + 200)
  await page.mouse.wheel(0, 750)
  await expect.poll(() => scroll.evaluate((el) => el.scrollTop)).toBeGreaterThan(500)
  expect(await Promise.all(targets.map((item) => item.boundingBox()))).toEqual(before)
  expect(await page.evaluate(() => window.scrollY)).toBe(0)
  await page.getByRole('tab', { name: '评论', exact: true }).focus()
  await page.keyboard.press('ArrowRight')
  await expect(page.getByRole('tab', { name: '赞和收藏' })).toBeFocused()
  await expect(page.getByRole('tab', { name: '赞和收藏' })).toHaveAttribute('aria-selected', 'true')
})

test('关注按钮显示当前双向关系，回关后互相关注，历史取消通知显示关注', async ({ page }) => {
  const api = await fixture(page)
  await page.goto('/notifications?category=follows')
  const back = page.locator('[data-notice-id="51"]'),
    mutual = page.locator('[data-notice-id="52"]'),
    old = page.locator('[data-notice-id="53"]'),
    oneWay = page.locator('[data-notice-id="54"]')
  await expect(back.getByRole('button', { name: /^回关，/ })).toBeVisible()
  await expect(mutual.getByRole('button', { name: /^互相关注，/ })).toBeVisible()
  await expect(old.getByRole('button', { name: /^关注，/ })).toBeVisible()
  await expect(old).toContainText('曾关注过你')
  await expect(oneWay.getByRole('button', { name: /^已关注，/ })).toBeVisible()
  await page.screenshot({ path: '../docs/designs/enjoy-rent-notifications-follows-desktop.png' })
  await back.getByRole('button').click()
  await expect(back.getByRole('button', { name: /^互相关注，/ })).toBeVisible()
  expect(api.calls.at(-1)).toMatchObject({ path: '/api/users/151/follow', method: 'PUT' })
  api.relationships.set(151, { following: true, followsMe: false })
  await page.evaluate(() => window.dispatchEvent(new Event('focus')))
  await expect(back.getByRole('button', { name: /^已关注，/ })).toBeVisible()
  await back.getByRole('button').click()
  await expect(back.getByRole('button', { name: /^关注，/ })).toBeVisible()
  expect(api.calls.at(-1)?.method).toBe('DELETE')
})

test('关注失败保留按钮状态，重试以明确PUT完成关注', async ({ page }) => {
  await fixture(page, { failFollow: true })
  await page.goto('/notifications?category=follows')
  const row = page.locator('[data-notice-id="51"]')
  await row.getByRole('button').click()
  await expect(row.getByRole('alert')).toBeVisible()
  await expect(row.getByRole('button', { name: /^回关，/ })).toBeVisible()
  await row.getByRole('button').click()
  await expect(row.getByRole('button', { name: /^互相关注，/ })).toBeVisible()
})

test('回复失败保留草稿，同一UUID重试并关联原评论', async ({ page }) => {
  const api = await fixture(page, { failReply: true })
  await page.goto('/notifications')
  const row = page.locator('[data-notice-id="1"]')
  await row.getByRole('button', { name: '回复', exact: true }).click()
  const draft = row.getByRole('textbox', { name: '回复小林同学', exact: true })
  await expect(draft).toBeFocused()
  await draft.fill('周六下午可以，欢迎提前预约。')
  await row.getByRole('button', { name: '发送回复' }).click()
  await expect(page.getByRole('alert')).toContainText('请重试')
  await expect(draft).toHaveValue('周六下午可以，欢迎提前预约。')
  await row.getByRole('button', { name: '发送回复' }).click()
  await expect(row.getByRole('status')).toHaveText('回复已发送')
  expect(api.replyIds.size).toBe(1)
  const writes = api.calls.filter((item) => item.path.endsWith('/comments'))
  expect(writes).toHaveLength(2)
  expect(writes[1]!.body).toEqual(writes[0]!.body)
  expect(writes[0]!.body.replyToCommentId).toBe(201)
})

test('列表失败可重试，点击首图打开帖子，跨页搜索仍使用城市和关键词', async ({ page }) => {
  await fixture(page, { failList: true })
  await page.goto('/notifications')
  await expect(page.getByRole('alert')).toBeVisible()
  await page.getByRole('button', { name: '重新加载通知' }).click()
  await page.locator('[data-notice-id="1"]').getByRole('button', { name: '查看帖子：住进有阳光的家' }).click()
  await expect(page.getByRole('dialog')).toBeVisible()
  await page.getByRole('button', { name: '关闭帖子详情' }).click()
  await page.getByRole('textbox', { name: '城市', exact: true }).fill('杭州')
  await page.getByRole('textbox', { name: '关键词', exact: true }).fill('阳光')
  await page.getByRole('button', { name: '查找房源', exact: true }).click()
  await expect(page).toHaveURL('/find?city=%E6%9D%AD%E5%B7%9E&q=%E9%98%B3%E5%85%89')
  await expect(page.getByRole('textbox', { name: '城市', exact: true })).toHaveValue('杭州')
  await expect(page.getByRole('textbox', { name: '帖子关键词', exact: true })).toHaveValue('阳光')
})
