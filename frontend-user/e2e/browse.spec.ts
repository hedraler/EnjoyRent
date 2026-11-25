import { test, expect, type Page } from '@playwright/test'
import { existsSync, mkdirSync, readFileSync } from 'node:fs'

mkdirSync('../docs/designs', { recursive: true })

const fallbackPhoto = Buffer.from(
  'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=',
  'base64',
)
// 本地照片只用于提高设计截图的可读性；缺少该文件不影响功能测试。
const previewPhotos = [
  '../.local/home-a-photo.jpg',
  '../.local/home-a-bedroom.jpg',
  '../.local/home-a-interior.jpg',
].map((path) => ({
  body: existsSync(path) ? readFileSync(path) : fallbackPhoto,
  contentType: existsSync(path) ? 'image/jpeg' : 'image/png',
}))
const person = { id: 42, username: 'catalog_fixture', roles: ['TENANT', 'OWNER', 'ADMIN', 'CREATOR'] }
const homes = [
  {
    id: 1,
    title: '阳光花园，明亮舒适的整套住房',
    city: '杭州',
    district: '西湖区',
    community: '阳光花园',
    rentalMode: 'WHOLE',
    photoFileIds: [11, 12, 13],
    description: '客厅采光充足，家具齐全，可与房东直接沟通看房时间。',
    units: [{ id: 101, code: 'WHOLE', name: '整套房屋', area: 60, monthlyRentFen: 320000 }],
  },
  {
    id: 2,
    title: '滨江生活社区，独立房间分间出租',
    city: '杭州',
    district: '滨江区',
    community: '江畔家园',
    rentalMode: 'ROOM',
    photoFileIds: [21, 22],
    description: '房间独立出租，共享客厅与厨房，具体房间信息可在详情中查看。',
    units: [
      { id: 201, code: 'ROOM_A', name: '主卧', area: 22, monthlyRentFen: 180000 },
      { id: 202, code: 'ROOM_B', name: '次卧', area: 14.5, monthlyRentFen: 150000 },
    ],
  },
  {
    id: 3,
    title: '城西小区，安静的一居空间',
    city: '杭州',
    district: '余杭区',
    community: '城西小筑',
    rentalMode: 'WHOLE',
    photoFileIds: [31],
    description: '日常生活方便，适合希望独立居住的租客。',
    units: [{ id: 301, code: 'WHOLE', name: '整套房屋', area: 42.5, monthlyRentFen: 260000 }],
  },
]

async function mockCatalog(
  page: Page,
  { brokenPhoto = false, failCommentOnce = false, failLikeOnce = false } = {},
) {
  const queries: URLSearchParams[] = []
  const interactions: { path: string; method: string; body: any }[] = []
  let liked = false,
    favorited = false,
    commentFailed = false,
    likeFailed = false
  const owner = { userId: 99, displayName: '林间的房东', bio: '把房子打理好，等一个爱生活的你' }
  const time = '2026-11-23T06:30:00Z'
  const savedComments = [
    {
      id: 1,
      author: { userId: 43, displayName: '小林同学', bio: '' },
      body: '喜欢这个客厅的阳光，厨房是独立的吗？',
      createdAt: time,
    },
    {
      id: 2,
      author: owner,
      body: '是独立厨房，做饭和休息互不打扰。周末可以提前预约来看房。',
      createdAt: time,
    },
    {
      id: 3,
      author: { userId: 44, displayName: '想住进晴天里', bio: '' },
      body: '这个家好舒服，窗边放一把椅子就能待一下午。',
      createdAt: time,
    },
    { id: 4, author: owner, body: '下午的采光也很好，欢迎来看看实际的空间。', createdAt: time },
  ]
  const commentRequests = new Map<string, (typeof savedComments)[number]>()
  const social = () => ({
    owner,
    likeCount: 128 + Number(liked),
    favoriteCount: 36 + Number(favorited),
    commentCount: savedComments.length,
    liked,
    favorited,
  })
  let failed = false
  await page.route('**/api/**', async (route) => {
    const url = new URL(route.request().url())
    const method = route.request().method()
    if (method !== 'GET')
      interactions.push({
        path: url.pathname,
        method,
        body: route.request().postData() ? route.request().postDataJSON() : null,
      })
    const send = (data: unknown, status = 200) =>
      route.fulfill({
        status,
        contentType: 'application/json',
        body: JSON.stringify({
          code: status === 200 ? 0 : 50301,
          message: status === 200 ? '成功' : '服务暂不可用',
          data,
        }),
      })
    if (url.pathname === '/api/me') return send(person)
    if (/^\/api\/users\/\d+\/follow$/.test(url.pathname)) return send({ following: false, followsMe: false })
    if (/^\/api\/files\/\d+\/content$/.test(url.pathname)) {
      if (brokenPhoto) return route.fulfill({ status: 404 })
      const fileId = Number(url.pathname.split('/')[3])
      const image =
        previewPhotos[fileId === 12 ? 1 : fileId === 13 ? 2 : Math.floor(fileId / 10) - 1] ??
        previewPhotos[0]!
      return route.fulfill({
        status: 200,
        ...image,
      })
    }
    if (/^\/api\/properties\/\d+\/social$/.test(url.pathname)) return send(social())
    if (/^\/api\/properties\/\d+\/(like|favorite)$/.test(url.pathname)) {
      if (url.pathname.endsWith('/like')) {
        if (failLikeOnce && !likeFailed) {
          likeFailed = true
          return send(null, 503)
        }
        liked = method === 'PUT'
      } else favorited = method === 'PUT'
      return send(social())
    }
    if (/^\/api\/properties\/\d+\/comments$/.test(url.pathname)) {
      if (method === 'POST') {
        const input = route.request().postDataJSON()
        let saved = commentRequests.get(input.requestId)
        if (!saved) {
          saved = {
            id: savedComments.length + 100,
            author: { userId: person.id, displayName: '刚搬来的小伙伴', bio: '' },
            body: input.body,
            createdAt: time,
          }
          savedComments.push(saved)
          commentRequests.set(input.requestId, saved)
        }
        if (failCommentOnce && !commentFailed) {
          commentFailed = true
          return send(null, 503)
        }
        return send(saved)
      }
      const pageNumber = Number(url.searchParams.get('page') || 1)
      return send({
        items: savedComments.slice((pageNumber - 1) * 20, pageNumber * 20),
        page: pageNumber,
        size: 20,
        total: savedComments.length,
      })
    }
    if (/^\/api\/properties\/\d+\/comments\/\d+$/.test(url.pathname) && method === 'DELETE') {
      const index = savedComments.findIndex((item) => item.id === Number(url.pathname.split('/').at(-1)))
      if (index >= 0) savedComments.splice(index, 1)
      return send(null)
    }
    if (/^\/api\/properties\/\d+$/.test(url.pathname)) {
      const id = Number(url.pathname.split('/').at(-1))
      return send({ ...homes[(id - 1) % homes.length], id, updatedAt: time })
    }
    if (url.pathname === '/api/discovery/location/status') return send({ enabled: false })
    if (url.pathname === '/api/discovery/posts') return send({ items: [], page: 1, size: 12, total: 0 })
    if (url.pathname.endsWith('/view')) return send(null)
    if (url.pathname === '/api/properties') {
      const query = url.searchParams
      queries.push(query)
      if (query.get('q') === '重试' && !failed) {
        failed = true
        return send(null, 503)
      }
      const pageNumber = Number(query.get('page'))
      if (query.get('q') === '不存在') return send({ items: [], page: 1, size: 12, total: 0 })
      const photoOrder = [0, 1, 2, 2, 0, 1, 1, 0, 2, 2, 1, 0]
      const titles = [
        homes[0]!.title,
        homes[1]!.title,
        homes[2]!.title,
        '把喜欢的日常，安放在通透的小家',
        '午后的阳光，是这个家的日常',
        '下班后的独处时光，从这里开始',
        '留一扇落地窗，收藏城市的晴天',
        '客厅有阳光，生活有了新的模样',
        '简简单单，也能住得很舒服',
        '住进通透的小家，开启新的生活',
        '给自己一个安静又舒适的角落',
        '在喜欢的城市，找到自己的家',
      ]
      const firstPage = photoOrder.map((source, index) => ({
        ...homes[source]!,
        id: index + 1,
        title: titles[index],
      }))
      return send({
        items: pageNumber === 1 ? firstPage : [{ ...homes[0], id: 13 }],
        page: pageNumber,
        size: 12,
        total: 13,
      })
    }
    return send(null, 404)
  })
  return Object.assign(queries, { interactions })
}

async function waitForHomes(page: Page) {
  await expect(page.getByRole('status')).toHaveText('找到 13 套房源')
}

async function catalogLogin(page: Page) {
  await page.addInitScript(
    (viewer) =>
      localStorage.setItem(
        'enjoy-rent.tokens',
        JSON.stringify({
          accessToken: 'fixture-access',
          refreshToken: 'fixture-refresh',
          tokenType: 'Bearer',
          expiresIn: 900,
          user: viewer,
        }),
      ),
    person,
  )
}

async function openFirstPost(page: Page) {
  await page.goto('/find?homePost=1')
  const dialog = page.getByRole('dialog')
  await expect(dialog).toBeVisible()
  await expect(dialog.locator('.post-owner').getByText('林间的房东', { exact: true })).toBeVisible()
  await expect(dialog.getByRole('heading', { name: '共 4 条评论' })).toBeVisible()
  return dialog
}

test('房源浮窗兼容入口保留分区、切图和焦点约束', async ({ page }) => {
  await page.setViewportSize({ width: 1440, height: 1000 })
  await mockCatalog(page)
  const dialog = await openFirstPost(page)
  await expect(page).toHaveURL('/find?homePost=1')
  await expect(dialog.getByText(homes[0]!.description, { exact: true })).toBeVisible()
  await page.screenshot({ path: '../docs/designs/enjoy-rent-post-desktop.png' })
  await dialog.getByRole('button', { name: '下一张图片' }).click()
  await expect(dialog.locator('.post-media > img')).toHaveAttribute('src', '/api/files/12/content')
  await page.keyboard.press('ArrowLeft')
  await expect(dialog.locator('.post-media > img')).toHaveAttribute('src', '/api/files/11/content')
  const owner = await dialog.locator('.post-owner').boundingBox()
  const footer = await dialog.locator('.post-interactions').boundingBox()
  await dialog.locator('.post-reading').evaluate((el) => {
    el.scrollTop = 300
  })
  expect(await dialog.locator('.post-owner').boundingBox()).toEqual(owner)
  expect(await dialog.locator('.post-interactions').boundingBox()).toEqual(footer)
  await dialog.getByRole('button', { name: '关闭帖子详情' }).focus()
  await page.keyboard.press('Shift+Tab')
  expect(await page.evaluate(() => Boolean(document.activeElement?.closest('dialog')))).toBe(true)
  await page.keyboard.press('Escape')
  await expect(dialog).toHaveCount(0)
})

test('点赞和收藏持久化到接口，失败时不伪造选中状态', async ({ page }) => {
  await catalogLogin(page)
  const calls = await mockCatalog(page, { failLikeOnce: true })
  const dialog = await openFirstPost(page)
  await dialog.getByRole('button', { name: '点赞', exact: true }).click()
  await expect(dialog.getByRole('alert')).toContainText('服务暂不可用')
  await expect(dialog.getByRole('button', { name: '点赞', exact: true })).toHaveAttribute(
    'aria-pressed',
    'false',
  )
  await dialog.getByRole('button', { name: '点赞', exact: true }).click()
  await expect(dialog.getByRole('button', { name: '取消点赞', exact: true })).toContainText('129')
  await dialog.getByRole('button', { name: '收藏', exact: true }).click()
  await expect(dialog.getByRole('button', { name: '取消收藏', exact: true })).toContainText('37')
  await page.keyboard.press('Escape')
  await page.goto('/find?homePost=1')
  await expect(dialog.getByRole('button', { name: '取消收藏', exact: true })).toHaveAttribute(
    'aria-pressed',
    'true',
  )
  await dialog.getByRole('button', { name: '取消点赞', exact: true }).click()
  await expect(dialog.getByRole('button', { name: '点赞', exact: true })).toContainText('128')
  expect(calls.interactions.filter((call) => call.path.endsWith('/like')).map((call) => call.method)).toEqual(
    ['PUT', 'PUT', 'DELETE'],
  )
})

test('评论响应丢失后保留草稿并复用UUID重试，支持删除本人评论', async ({ page }) => {
  await catalogLogin(page)
  const calls = await mockCatalog(page, { failCommentOnce: true })
  const dialog = await openFirstPost(page)
  await dialog.getByRole('button', { name: '写评论' }).click()
  const input = dialog.getByRole('textbox', { name: '评论内容', exact: true })
  await expect(input).toBeFocused()
  await input.fill('这周末可以预约看房吗？')
  await dialog.getByRole('button', { name: '发布评论' }).click()
  await expect(dialog.getByRole('alert')).toContainText('服务暂不可用')
  await expect(input).toHaveValue('这周末可以预约看房吗？')
  await dialog.getByRole('button', { name: '发布评论' }).click()
  await expect(dialog.getByText('这周末可以预约看房吗？', { exact: true })).toHaveCount(1)
  await expect(input).toHaveValue('')
  const sends = calls.interactions.filter((call) => call.method === 'POST')
  expect(sends).toHaveLength(2)
  expect(sends[0]!.body.requestId).toBe(sends[1]!.body.requestId)
  expect(sends[0]!.body).not.toHaveProperty('authorUserId')
  await dialog.getByRole('button', { name: '删除评论：这周末可以预约看房吗？' }).click()
  await expect(dialog.getByText('这周末可以预约看房吗？', { exact: true })).toHaveCount(0)
  await expect(dialog.getByRole('heading', { name: '共 4 条评论' })).toBeVisible()
})

test('匿名可以阅读帖子，互动引导登录并保留返回帖子的路径', async ({ page }) => {
  const calls = await mockCatalog(page)
  const dialog = await openFirstPost(page)
  await dialog.getByRole('button', { name: '点赞', exact: true }).click()
  await expect(page).toHaveURL('/login?redirect=/find?homePost=1')
  expect(calls.interactions).toHaveLength(0)
  await catalogLogin(page)
  await page.goto('/find?homePost=1')
  await expect(page.getByRole('dialog')).toBeVisible()
  await expect(page.getByRole('dialog').getByRole('button', { name: '点赞', exact: true })).toBeEnabled()
})

test('评论分页失败保留已有内容，重试同一页且不重复评论', async ({ page }) => {
  await mockCatalog(page)
  let failSecond = true
  const requested: number[] = []
  await page.route('**/api/properties/1/comments?**', (route) => {
    const number = Number(new URL(route.request().url()).searchParams.get('page'))
    requested.push(number)
    if (number === 2 && failSecond) {
      failSecond = false
      return route.fulfill({ status: 503, json: { code: 50301, message: '评论加载失败', data: null } })
    }
    return route.fulfill({
      json: {
        code: 0,
        message: '成功',
        data: {
          items: Array.from({ length: number === 1 ? 20 : 1 }, (_, index) => ({
            id: (number - 1) * 20 + index + 1,
            author: { userId: 50, displayName: '看房的小伙伴', bio: '' },
            body: `真实评论 ${(number - 1) * 20 + index + 1}`,
            createdAt: '2026-11-23T06:30:00Z',
          })),
          total: 21,
          page: number,
          size: 20,
        },
      },
    })
  })
  await page.goto('/find?homePost=1')
  const dialog = page.getByRole('dialog')
  await expect(dialog.getByRole('heading', { name: '共 21 条评论' })).toBeVisible()
  await dialog.getByRole('button', { name: '加载更多评论' }).click()
  await expect(dialog.getByRole('alert')).toContainText('评论加载失败')
  await expect(dialog.getByText('真实评论 1', { exact: true })).toHaveCount(1)
  await dialog.getByRole('button', { name: '重试加载评论' }).click()
  await expect(dialog.getByText('真实评论 21', { exact: true })).toBeVisible()
  expect(requested).toEqual([1, 2, 2])
  await expect(dialog.locator('.post-comment')).toHaveCount(21)
})
