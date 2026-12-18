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
async function fixture(page: Page, { login = true, failSend = false, failPage = false, roles = viewer.roles } = {}) {
  const person = { ...viewer, roles }
  await mockConversationSocket(page, viewer.id)
  if (login)
    await page.addInitScript(
      (person) =>
        localStorage.setItem(
          'enjoy-rent.tokens',
          JSON.stringify({ accessToken: 'fixture-access', refreshToken: 'fixture-refresh', user: person }),
        ),
      person,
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
    if (path === '/api/me') return send(person)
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
  await page.screenshot({ path: test.info().outputPath('post-comments-desktop.png'), animations: 'disabled' })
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

const discussionSizes: [number, number][] = [
  [320, 740],
  [320, 568],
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

async function checkDiscussionWidth(page: Page, label: string) {
  const input = page.getByRole('textbox', { name: '评论内容', exact: true })
  const problems = await input.evaluate((node: HTMLTextAreaElement) => {
    const root = node.closest<HTMLElement>('.post-detail-v2, .property-post-dialog')!
    const dialog = root.closest('dialog')
    const box = (el: Element) => el.getBoundingClientRect()
    const bounds = box(dialog ?? root)
    const rows = root.querySelector<HTMLElement>('.post-discussion-reading')!
    const style = getComputedStyle(node)
    const space = node.clientWidth - parseFloat(style.paddingLeft) - parseFloat(style.paddingRight)
    const canvas = document.createElement('canvas').getContext('2d')!
    canvas.font = style.fontSize + ' ' + style.fontFamily
    const needed = Math.ceil(canvas.measureText(node.placeholder).width)
    const errors: string[] = []
    if (space < (node.value ? 100 : needed) - 1) errors.push('输入区仅 ' + space + 'px')
    if (!node.value && node.scrollHeight > node.clientHeight + 1) errors.push('提示换行')
    if (node.value && node.scrollHeight > node.clientHeight + 1) errors.push('短回复被遮挡')
    const area = box(node)
    if (area.top < bounds.top - 1 || area.bottom > bounds.bottom + 1) errors.push('输入框不在面板内')
    if (area.top < 0 || area.bottom > innerHeight + 1) errors.push('输入框不在首屏')
    const media = root.querySelector('.post-media > img, .user-post-media > img')
    if (media && (box(media).width < 100 || box(media).height < 72)) errors.push('图片不可读')
    const count = root.querySelector('.post-image-count')
    const prev = root.querySelector('.post-image-prev, .post-image-arrow.previous')
    if (prev && count && box(count).bottom > box(prev).top && box(count).left < box(prev).right) {
      errors.push('图号覆盖切换键')
    }
    if (rows.clientHeight < 70) errors.push('正文高度 ' + rows.clientHeight)
    if (rows.scrollWidth > rows.clientWidth + 1) errors.push('正文横向滚动')
    if (root.scrollWidth > root.clientWidth + 1 || bounds.left < -1 || bounds.right > innerWidth + 1) {
      errors.push('详情超出视口')
    }
    const fields = root.querySelectorAll<HTMLElement>(
      '.user-post-copy > header a, .post-owner > div strong, .post-property-link, ' +
        '.discussion-compose-area textarea, .discussion-compose-area button, .post-action-buttons button',
    )
    for (const target of root.querySelectorAll<HTMLElement>(
      '.user-post-copy > header a, .user-post-copy > header button, .discussion-composer textarea, ' +
        '.discussion-composer button, .post-property-link, ' +
        '.post-image-arrow, .post-image-next, .post-image-prev, .discussion-footer-actions button, .post-action-buttons button',
    )) {
      const rect = box(target)
      const hit = document.elementFromPoint(rect.left + rect.width / 2, rect.top + rect.height / 2)
      const name = target.getAttribute('aria-label') || target.className
      if (!hit || !target.contains(hit)) errors.push('点击受阻 ' + name)
      if (rect.top < -1 || rect.bottom > innerHeight + 1) errors.push('超出首屏 ' + name)
    }
    for (const field of fields) {
      const r = box(field)
      if (
        !r.width ||
        r.left < bounds.left - 1 ||
        r.right > bounds.right + 1 ||
        (field.clientWidth > 0 && field.scrollWidth > field.clientWidth + 1)
      ) {
        errors.push('裁切 ' + (field.className || field.getAttribute('aria-label') || field.tagName))
      }
    }
    const close = dialog?.querySelector('.post-close')
    if (close) {
      const button = box(close)
      if (button.top < 0 || button.right > innerWidth) errors.push('关闭入口越界')
      if (
        button.right > bounds.right + 1 ||
        button.left < bounds.left - 1 ||
        button.top < bounds.top - 1 ||
        button.width < 36 ||
        button.height < 36 ||
        dialog!.scrollWidth > dialog!.clientWidth + 1
      ) {
        errors.push('关闭键过小或超出面板')
      }
      if (
        !close.contains(
          document.elementFromPoint(button.left + button.width / 2, button.top + button.height / 2),
        )
      ) {
        errors.push('关闭键点击受阻')
      }
      for (const action of root.querySelectorAll(
        'header :is(a, button), .post-image-next, .post-image-arrow.next',
      )) {
        const part = box(action)
        if (
          part.left < button.right &&
          part.right > button.left &&
          part.top < button.bottom &&
          part.bottom > button.top
        )
          errors.push('关闭入口覆盖操作')
      }
    }
    return errors
  })
  return problems.map((problem) => label + ' ' + problem)
}

for (const [entry, path, login, image] of [
  ['访客详情', '/posts/5', false, true],
  ['帖子详情', '/posts/5', true, true],
  ['房东工作台', '/owner/posts/5', true, true],
  ['创作者工作台', '/creator/posts/5', true, true],
  ['首页弹窗', '/', true, false],
  ['作者主页弹窗', '/users/2', true, true],
  ['房源旧链接', '/find?homePost=7', true, true],
  ['无图房源旧链接', '/find?homePost=7', true, false],
] as const) {
  test(`窄屏评论区保留提示与操作空间 · ${entry}`, async ({ page }) => {
    const role = path.split('/')[1]?.toUpperCase()
    const roles = role === 'OWNER' || role === 'CREATOR' ? ['TENANT', role] : viewer.roles
    const writes = await fixture(page, { login, roles })
    const propertyView = path.startsWith('/find')
    const endpoint = propertyView ? '/api/properties/7' : '/api/posts/5'
    const current = propertyView ? property : { ...postItem, title: '云栖南苑｜整套三居，带生活阳台的三居' }
    if (image) {
      await page.route('**' + endpoint, (route) =>
        route.fulfill({ json: { code: 0, data: { ...current, photoFileIds: [61, 62] } } }),
      )
      await page.route(/\/api\/files\/6[12]\/content$/, (route) =>
        route.fulfill({
          contentType: 'image/svg+xml',
          body: '<svg xmlns="http://www.w3.org/2000/svg" width="720" height="480"><rect width="720" height="480" fill="#daeae6"/></svg>',
        }),
      )
    }
    if (!propertyView) {
      await page.route('**/api/posts/5/social', (route) =>
        route.fulfill({
          json: { code: 0, data: { likeCount: 1234, favoriteCount: 987, liked: false, favorited: false } },
        }),
      )
    }
    await page.setViewportSize({ width: 320, height: 740 })
    await page.goto(path)
    if (path === '/' || path === '/users/2') {
      await page
        .getByRole('button', { name: /^阅读帖子：/ })
        .first()
        .click()
    }
    const input = page.getByRole('textbox', { name: '评论内容', exact: true })
    const comments = page.getByRole('region', { name: '评论区', exact: true })
    await expect(comments.getByText('评论内容 1', { exact: true })).toBeVisible()
    await expect(input).toHaveAttribute('placeholder', login ? '说点什么…' : '登录后参与讨论…')
    if (image) await expect(page.locator('.post-media > img, .user-post-media > img')).toBeVisible()
    if (propertyView) {
      await expect(page.getByRole('link', { name: '查看完整房源' })).toHaveAttribute('href', '/homes/7')
    }
    await page.evaluate(() => document.fonts.ready)
    const errors: string[] = []
    for (const [width, height] of discussionSizes) {
      await page.setViewportSize({ width, height })
      errors.push(...(await checkDiscussionWidth(page, width + '×' + height)))
      if (image && !propertyView) {
        const lastLine = await page.locator('.community-post-article h1').evaluate((el) => {
          const range = document.createRange()
          range.selectNodeContents(el)
          return [...range.getClientRects()].at(-1)!.width / parseFloat(getComputedStyle(el).fontSize)
        })
        if (lastLine < 1.5) errors.push(width + '×' + height + ' 标题只剩一个尾字')
      }
      if ([320, 568, 667, 812, 901].includes(width) || (roles.length === 2 && width === 1024)) {
        await page.screenshot({
          path: test.info().outputPath('compose-' + width + '-' + height + '.png'),
          animations: 'disabled',
        })
      }
    }
    expect(errors).toEqual([])
    await page.setViewportSize({ width: 320, height: 740 })
    if (!login) {
      await input.press('Enter')
      await expect(page).toHaveURL(
        (url) => url.pathname === '/login' && url.searchParams.get('redirect') === '/posts/5',
      )
      expect(writes.some((item) => item.path.endsWith('/comments'))).toBe(false)
      return
    }
    if (propertyView) {
      const follow = page.getByRole('button', { name: '关注，点击关注', exact: true })
      await expect(follow).toBeInViewport({ ratio: 1 })
      await expect(page.getByRole('link', { name: '查看完整房源' })).toBeInViewport({ ratio: 1 })
      await follow.click({ trial: true })
    }
    if (image) {
      await page.getByRole('button', { name: '下一张图片' }).click()
      await expect(page.locator('.post-image-count')).toHaveText('2 / 2')
    }
    await comments.getByRole('button', { name: '回复window_reader的评论', exact: true }).first().click()
    await expect(input).toBeFocused()
    await expect(input).toHaveAttribute('placeholder', '写下你的回复…')
    expect(await checkDiscussionWidth(page, '回复')).toEqual([])
    await input.fill('这间房下午的光线怎么样？')
    const send = page.getByRole('button', { name: '发布评论', exact: true })
    await expect(send).toBeInViewport({ ratio: 1 })
    for (const [width, height] of discussionSizes) {
      await page.setViewportSize({ width, height })
      errors.push(...(await checkDiscussionWidth(page, width + '×' + height + ' 写回复')))
      if (height <= 375 || height === 568) {
        await page.screenshot({
          path: test.info().outputPath('reply-' + width + '-' + height + '.png'),
          animations: 'disabled',
        })
      }
    }
    expect(errors).toEqual([])
    await page.setViewportSize({ width: 320, height: 740 })
    await page.screenshot({ path: test.info().outputPath('reply-320.png'), animations: 'disabled' })
    await expect(page.getByRole('navigation', { name: '个人菜单' })).toHaveCount(0)
    await send.click()
    await expect(input).toHaveValue('')
    await expect(comments.getByText('这间房下午的光线怎么样？', { exact: false })).toHaveCount(1)
    expect(
      writes.filter((item) => item.path === endpoint + '/comments').map((item) => item.body.replyToCommentId),
    ).toEqual([1])
    if (!path.endsWith('/posts/5')) {
      await page.getByRole('button', { name: '关闭帖子详情' }).click()
      await expect(page.getByRole('dialog')).toHaveCount(0)
    }
  })
}
