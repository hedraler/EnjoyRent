import { test, expect, type Page } from '@playwright/test'
const user = { id: 42, username: 'test_owner', roles: ['TENANT', 'OWNER'] }
const admin = { id: 99, username: 'test_admin', roles: ['TENANT', 'ADMIN'] }
const tokens = (person = user) => ({
  accessToken: `fixture-access-${person.id}`,
  refreshToken: `fixture-refresh-${person.id}`,
  tokenType: 'Bearer',
  expiresIn: 900,
  user: person,
})
const png = Buffer.from(
  'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=',
  'base64',
)
const property = {
  id: 7,
  version: 2,
  revisionNumber: 1,
  rentalMode: 'WHOLE',
  status: 'APPROVED',
  published: true,
  title: '朝南明亮的城市小家',
  province: '浙江省',
  city: '杭州',
  district: '西湖区',
  community: '向阳里',
  address: null,
  description: '阳光落在窗边，楼下有便利店和公园。测试用虚构房源。',
  ownershipFileId: null,
  photoFileIds: [11],
  units: [{ id: 1, code: 'WHOLE', name: '整套房屋', area: 60, monthlyRentFen: 320000 }],
  history: [],
  updatedAt: '2026-11-14T08:00:00Z',
}
const promo = {
  id: 5,
  authorUserId: 99,
  title: property.title,
  body: property.description,
  photoFileIds: [11],
  cooperationId: 3,
  unitId: 1,
  propertyId: 7,
  cardActive: true,
  status: 'PUBLIC',
  version: 0,
  createdAt: property.updatedAt,
  province: '浙江省',
  city: '杭州市',
  district: '西湖区',
  monthlyRentFen: 320000,
}

const application = {
  id: 3,
  applicantUserId: 42,
  legalName: '虚构测试人',
  identityFileIds: [21],
  status: 'PENDING',
  reviewReason: null,
  createdAt: '2026-11-14T08:00:00Z',
  history: [],
}

/** 浏览器测试只模拟API协议，不连接或启动真实后端。 */
async function mockApi(page: Page, person = user) {
  let applicationCreated = false,
    approvedOwner = false,
    nextFile = 20
  let owned: Record<string, unknown> | null = null
  await page.route('**/api/**', async (route) => {
    const request = route.request(),
      url = new URL(request.url()),
      path = url.pathname,
      method = request.method()
    const data = () => request.postDataJSON()
    const respond = (value: unknown, status = 200) =>
      route.fulfill({
        status,
        contentType: 'application/json',
        body: JSON.stringify({ code: 0, message: '成功', data: value }),
      })
    const list = (items: unknown[]) =>
      respond({
        items,
        page: Number(url.searchParams.get('page') ?? 1),
        size: Number(url.searchParams.get('size') ?? 10),
        total: items.length,
      })
    if (/\/api\/files\/\d+\/content/.test(path))
      return route.fulfill({ status: 200, contentType: 'image/png', body: png })
    if (path === '/api/auth/login') return respond(tokens(person))
    if (path === '/api/auth/register') return respond(person, 201)
    if (path === '/api/auth/logout') return respond(null)
    if (path === '/api/me') return respond(person)
    if (path === '/api/files' && method === 'POST') return respond({ id: ++nextFile, status: 'READY' }, 201)
    if (path === '/api/discovery/location/status') return respond({ enabled: false })
    if (path === '/api/discovery/posts') return list([promo])
    if (path === '/api/posts/5') return respond(promo)
    if (path.endsWith('/view')) return respond(null)
    if (path === '/api/properties') return list([property])
    if (path === '/api/properties/7') return respond(property)
    if (path === '/api/owner-applications' && method === 'POST') {
      expect(data().applicantUserId).toBeUndefined()
      applicationCreated = true
      return respond(application, 201)
    }
    if (path === '/api/owner-applications') return list(applicationCreated ? [application] : [])
    if (path === '/api/admin/owner-applications') return list(approvedOwner ? [] : [application])
    if (path === '/api/admin/owner-applications/3/review') {
      expect(data().approve).toBe(true)
      expect(data().reason).toBeTruthy()
      approvedOwner = true
      return respond({ ...application, status: 'APPROVED' })
    }
    if (path === '/api/owner/properties' && method === 'POST') {
      owned = {
        ...data(),
        id: 8,
        status: 'DRAFT',
        published: false,
        version: 0,
        revisionNumber: 1,
        history: [],
      }
      return respond(owned, 201)
    }
    if (path === '/api/owner/properties') return list(owned ? [owned] : [])
    if (path === '/api/owner/properties/8/submit') {
      expect(data().version).toBe(0)
      owned = { ...owned, status: 'PENDING', version: 1 }
      return respond(owned)
    }
    if (path.endsWith('/revisions')) return list([])
    if (path === '/api/admin/properties')
      return list([
        {
          ...property,
          published: false,
          status: 'PENDING',
          address: '测试街1号（虚构）',
          ownershipFileId: 22,
        },
      ])
    if (path === '/api/admin/properties/7/review') {
      expect(data()).toMatchObject({ version: 2, approve: true })
      return respond({ ...property, published: false })
    }
    return route.fulfill({
      status: 404,
      contentType: 'application/json',
      body: JSON.stringify({ code: 40401, message: '测试接口不存在', data: null }),
    })
  })
}
async function signInFixture(page: Page, person = user) {
  await page.addInitScript(
    (value) => localStorage.setItem('enjoy-rent.tokens', JSON.stringify(value)),
    tokens(person),
  )
}

test('公开浏览、详情与桌面布局', async ({ page }) => {
  await mockApi(page)
  await page.goto('/find')
  await expect(page.getByRole('heading', { name: '找一个喜欢的家' })).toBeVisible()
  await expect(page.getByRole('heading', { name: property.title })).toBeVisible()
  await expect(page.getByText('3,200')).toBeVisible()
  await page.screenshot({ path: '../.local/frontend-home-desktop.png', fullPage: true })
  await page.locator('.post-tile').first().click()
  await expect(page.getByRole('dialog')).toBeVisible()
  await page.goto('/homes/7')
  await expect(page.getByRole('heading', { name: '关于这个家' })).toBeVisible()
  await expect(page.getByText('测试街1号（虚构）')).toHaveCount(0)
  await page.setViewportSize({ width: 1280, height: 800 })
  await page.goto('/find')
  await expect(page.getByRole('heading', { name: property.title })).toBeVisible()
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
  await page.screenshot({ path: '../.local/frontend-home-desktop-1280.png', fullPage: true })
})

test('注册后登录并将双Token作为整体保存', async ({ page }) => {
  await mockApi(page)
  await page.goto('/login')
  await page.getByRole('button', { name: '注册账号', exact: true }).click()
  await page.getByLabel('用户名').fill('fictional_user')
  await page.getByLabel('密码', { exact: true }).fill('TestRent123!')
  await page.getByRole('button', { name: '创建账号', exact: true }).click()
  await expect(page.getByRole('status')).toContainText('注册成功')
  await page.getByLabel('密码', { exact: true }).fill('TestRent123!')
  await page.getByRole('button', { name: '登录', exact: true }).click()
  await expect(page).toHaveURL('/')
  expect(await page.evaluate(() => JSON.parse(localStorage.getItem('enjoy-rent.tokens')!))).toMatchObject(
    tokens(),
  )
  await page.getByRole('button', { name: '更多', exact: true }).hover()
  await page.getByRole('button', { name: '退出登录', exact: true }).click()
  await expect(page.getByRole('link', { name: '登录 / 注册', exact: true })).toBeVisible()
  expect(await page.evaluate(() => localStorage.getItem('enjoy-rent.tokens'))).toBeNull()
})

test('普通账号上传私有材料并提交认证申请', async ({ page }) => {
  const tenant = { ...user, roles: ['TENANT'] }
  await mockApi(page, tenant)
  await signInFixture(page, tenant)
  await page.goto('/owner-application')
  await page.getByLabel('真实姓名').fill('虚构测试人')
  await page
    .getByLabel('上传身份材料')
    .setInputFiles({ name: 'fictional.png', mimeType: 'image/png', buffer: png })
  await expect(page.getByText('已上传 #21')).toBeVisible()
  await page.getByRole('button', { name: '提交审核', exact: true }).click()
  await expect(page.getByRole('heading', { name: '材料已收到，请等待审核' })).toBeVisible()
  await expect(page.getByRole('button', { name: '提交审核', exact: true })).toHaveCount(0)
})

test('房东上传产权和公开图片，保存并提交整租房源', async ({ page }) => {
  await mockApi(page)
  await signInFixture(page)
  await page.goto('/my-properties/new')
  for (const [label, value] of [
    ['房源标题', '测试城市好房'],
    ['省份', '浙江省'],
    ['城市', '杭州'],
    ['城区', '西湖区'],
    ['小区 / 社区', '向阳里'],
    ['详细地址', '测试街1号（虚构）'],
    ['房源介绍', '虚构房源，仅用于验证。'],
  ])
    await page.getByRole('main').getByLabel(label, { exact: true }).fill(value!)
  await page
    .getByLabel('上传产权证明（私有）')
    .setInputFiles({ name: 'proof.png', mimeType: 'image/png', buffer: png })
  await expect(page.getByText('已上传 #21')).toBeVisible()
  await page
    .getByLabel('上传房源照片（公开）')
    .setInputFiles({ name: 'home.png', mimeType: 'image/png', buffer: png })
  await expect(page.getByText('已上传 #22')).toBeVisible()
  await page.getByRole('button', { name: '保存草稿' }).click()
  await expect(page).toHaveURL('/owner/properties')
  await expect(page.getByRole('heading', { name: '测试城市好房' })).toBeVisible()
  await page.getByRole('button', { name: '提交审核', exact: true }).click()
  await expect(page.getByText('审核中', { exact: true })).toBeVisible()
  await expect(page.getByRole('button', { name: '上架房源', exact: true })).toHaveCount(0)
})

test('未登录的管理入口引导登录，错误状态提供重试', async ({ page }) => {
  await mockApi(page)
  await page.goto('/my-properties')
  await expect(page).toHaveURL(/\/login\?redirect=/)
  await page.route('**/api/discovery/posts?**', (route) =>
    route.fulfill({
      status: 503,
      contentType: 'application/json',
      body: JSON.stringify({ code: 50301, message: '服务暂不可用', data: null }),
    }),
  )
  await page.goto('/find')
  await expect(page.getByRole('alert')).toContainText('服务暂不可用')
  await expect(page.getByRole('button', { name: '重新加载' })).toBeVisible()
})
