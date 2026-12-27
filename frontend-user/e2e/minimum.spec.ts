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
  community: property.community,
  unitArea: property.units[0]!.area,
  unitName: property.units[0]!.name,
  rentalMode: property.rentalMode,
  monthlyRentFen: 320000,
}

const housing = {
  id: 9,
  applicantUserId: 42,
  identityApplicationId: 3,
  legalName: '虚构测试人',
  certificateFileIds: [23, 24],
  certificateNumber: '验收证号',
  propertyLocation: '测试街1号（虚构）',
  status: 'PENDING',
  reviewReason: null,
  createdAt: '2026-11-14T08:00:00Z',
  reviewedAt: null,
  rentalPropertyId: null,
}
const application = {
  firstHousing: housing,
  id: 3,
  applicantUserId: 42,
  legalName: '虚构测试人',
  identityFileIds: [21, 22],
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
  const submissions: Record<string, unknown>[] = []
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
    if (path === '/api/auth/register/email-code') {
      expect(data()).toEqual({ email: 'fiction@example.invalid' })
      return respond({ batchId: 'fixture-batch', resendIn: 60 })
    }
    if (path === '/api/auth/register') {
      expect(data()).toMatchObject({
        username: 'fictional_user', email: 'fiction@example.invalid', code: '724513', batchId: 'fixture-batch',
      })
      return respond(person, 201)
    }
    if (path === '/api/auth/logout') return respond(null)
    if (path === '/api/me') return respond(person)
    if (path === '/api/files' && method === 'POST') return respond({ id: ++nextFile, status: 'READY' }, 201)
    if (path === '/api/discovery/location/status') return respond({ enabled: false })
    if (path === '/api/discovery/posts') return list([promo])
    if (path === '/api/posts/5') return respond(promo)
    if (path === '/api/properties/7/units/1/posts') return list([{
      id: promo.id, title: promo.title, excerpt: promo.body, createdAt: promo.createdAt,
      authorUsername: admin.username, coverFileId: promo.photoFileIds[0],
    }])
    if (path.endsWith('/view')) return respond(null)
    if (path === '/api/properties') return list([property])
    if (path === '/api/properties/7') return respond(property)
    if (path === '/api/properties/7/units/1') return respond({ ...property, propertyId: 7, otherRooms: [],
      unit: { ...property.units[0], details: { description: property.description, photoFileIds: property.photoFileIds } } })
    if (path === '/api/owner-applications' && method === 'POST') {
      submissions.push(data())
      expect(data()).toMatchObject({
        legalName: '虚构测试人',
        identityFileIds: [21, 22],
        housing: {
          certificateFileIds: [23, 24],
          certificateNumber: '验收证号',
          propertyLocation: housing.propertyLocation,
        },
      })
      expect(data().requestId).toMatch(/^[0-9a-f-]{36}$/)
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
    if (path === '/api/owner/housing-applications' && method === 'POST') {
      const payload = data()
      submissions.push(payload)
      return respond({ ...housing, ...payload.housing, identityApplicationId: null }, 201)
    }
    if (path === '/api/owner/housing-applications') return list([{ ...housing, status: 'APPROVED' }])
    if (path === '/api/owner/properties' && method === 'POST') {
      expect(data()).toMatchObject({
        ownershipFileId: 23,
        address: housing.propertyLocation,
        province: '浙江省',
        city: '杭州市',
        district: '西湖区',
      })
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
  return submissions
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
  await expect(page.getByRole('heading', { name: '找房', exact: true })).toBeVisible()
  await expect(page.locator('.find-post-title')).toHaveText(property.title)
  await expect(page.getByText('3,200')).toBeVisible()
  await page.screenshot({ path: test.info().outputPath('frontend-home-desktop.png'), fullPage: true })
  await page.getByRole('button', { name: `阅读帖子：${property.title}` }).click()
  await expect(page.getByRole('dialog')).toBeVisible()
  await page.goto('/homes/7')
  await expect(page.getByRole('heading', { name: '房屋介绍' })).toBeVisible()
  await expect(page.getByRole('heading', { name: '同一房源的其他房间' })).toHaveCount(0)
  await page.getByRole('region', { name: '关联帖子' }).getByRole('button', { name: `阅读帖子：${promo.title}` }).click()
  const relatedPost = page.getByRole('dialog', { name: '帖子详情' })
  await expect(relatedPost.getByRole('heading', { level: 1, name: promo.title })).toBeVisible()
  await expect(page).toHaveURL('/homes/7?unitId=1')
  await relatedPost.getByRole('button', { name: '关闭帖子详情' }).click()
  await expect(page.getByText('测试街1号（虚构）')).toHaveCount(0)
  await page.setViewportSize({ width: 1280, height: 800 })
  await page.goto('/find')
  await expect(page.locator('.find-unit-open')).toHaveText(property.community)
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
  await page.screenshot({ path: test.info().outputPath('frontend-home-desktop-1280.png'), fullPage: true })
})

test('注册后登录并将双Token作为整体保存', async ({ page }) => {
  await mockApi(page)
  await page.goto('/login')
  await page.getByRole('button', { name: '注册账号', exact: true }).click()
  await page.getByLabel('用户名').fill('fictional_user')
  await page.getByLabel('密码', { exact: true }).fill('TestRent123!')
  await page.getByLabel('邮箱', { exact: true }).fill('fiction@example.invalid')
  await page.getByRole('button', { name: '发送验证码' }).click()
  await expect(page.getByRole('button', { name: /秒后重发/ })).toBeDisabled()
  await expect(page.getByLabel('邮箱验证码')).toBeFocused()
  await page.getByLabel('邮箱验证码').fill('724513')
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
  const submissions = await mockApi(page, tenant)
  await signInFixture(page, tenant)
  await page.goto('/owner-application')
  await page.getByLabel('真实姓名').fill('虚构测试人')
  for (const [key, quantity] of [
    ['portrait', 1],
    ['emblem', 1],
    ['evidence', 2],
  ] as const) {
    await page
      .locator('#' + key)
      .setInputFiles(
        Array.from({ length: quantity }, (_, i) => ({
          name: 'test-' + i + '.png',
          mimeType: 'image/png',
          buffer: png,
        })),
      )
  }
  await expect(page.getByRole('button', { name: '查看材料 #24' })).toBeVisible()
  await page.getByLabel('不动产权证号').fill('验收证号')
  await page.getByLabel('房屋坐落').fill(housing.propertyLocation)
  await page.getByRole('button', { name: '提交认证申请', exact: true }).dblclick()
  await expect(page.getByRole('heading', { name: '材料已收到，请等待审核' })).toBeVisible()
  expect(submissions).toHaveLength(1)
  await page.getByRole('button', { name: '申请记录' }).click()
  await expect(page.getByRole('dialog')).toContainText('首套房源认证 · 审核中')
})

test('房东在房源列表的住房认证浮窗中提交产权材料', async ({ page }) => {
  const submissions = await mockApi(page)
  await signInFixture(page)
  await page.goto('/owner/properties')
  const trigger = page.getByRole('button', { name: '新增住房认证' })
  const dialog = page.getByRole('dialog', { name: '新增住房认证' })
  await trigger.click()
  await expect(dialog).toBeVisible()
  await expect(page).toHaveURL('/owner/properties')
  await dialog.getByRole('button', { name: '申请记录' }).click()
  const records = page.getByRole('dialog', { name: '申请记录' })
  await expect(records.getByText(housing.propertyLocation)).toBeVisible()
  await page.keyboard.press('Escape')
  await expect(records).toBeHidden()
  await expect(dialog).toBeVisible()
  await page.keyboard.press('Escape')
  await expect(dialog).toBeHidden()
  await expect(trigger).toBeFocused()
  await trigger.click()
  await dialog.getByLabel('不动产权证书图片').setInputFiles({
    name: 'certificate.png',
    mimeType: 'image/png',
    buffer: png,
  })
  await dialog.getByLabel('不动产权证号').fill('新增住房验收证号')
  await dialog.getByLabel('房屋坐落').fill('验收街2号')
  await dialog.getByRole('button', { name: /提交.*认证/ }).click()
  await expect(page.getByText(/已提交/).first()).toBeVisible()
  await expect(page).toHaveURL('/owner/properties')
  expect(submissions).toEqual([{
    requestId: expect.stringMatching(/^[0-9a-f-]{36}$/),
    housing: { certificateFileIds: [21], certificateNumber: '新增住房验收证号', propertyLocation: '验收街2号' },
  }])
})

test('发布页暂无已认证住房时可就地打开和关闭认证浮窗', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 })
  const submissions = await mockApi(page)
  await signInFixture(page)
  await page.route('**/api/owner/housing-applications?available=true*', (route) =>
    route.fulfill({ json: { code: 0, data: { items: [], page: 1, size: 30, total: 0 } } }),
  )
  await page.goto('/owner/properties/new')
  const trigger = page.getByRole('button', { name: '新增住房认证' })
  await trigger.click()
  const dialog = page.getByRole('dialog', { name: '新增住房认证' })
  await expect(dialog).toBeVisible()
  await expect(page).toHaveURL('/owner/properties/new')
  const body = dialog.locator('.ow-drawer-body')
  expect(await body.evaluate((el) => el.scrollWidth <= el.clientWidth)).toBe(true)
  await dialog.getByRole('button', { name: /关闭/ }).click()
  await expect(dialog).toBeHidden()
  await expect(trigger).toBeFocused()
  await expect(page.getByRole('heading', { name: '暂无可发布的已认证住房' })).toBeVisible()
  expect(submissions).toHaveLength(0)
})

test('房东修改已有房源，取消离开或还原原值时保护内容且不存储地址', async ({ page }) => {
  await mockApi(page)
  await signInFixture(page)
  await page.route('**/api/owner/properties/7', route => route.fulfill({
    json: { code: 0, data: { ...property, address: '只留在内存的合成地址', ownershipFileId: 23 } },
  }))
  await page.goto('/owner/properties/7/edit')
  const title = page.getByLabel('房源标题', { exact: true })
  const back = page.getByRole('link', { name: '返回我的房源' })
  const dialog = page.getByRole('dialog', { name: '要放弃未保存的修改吗？' })
  await title.fill('房东刚写好的标题')
  await back.click()
  await expect(dialog).toBeVisible()
  await page.keyboard.press('Escape')
  await expect(title).toHaveValue('房东刚写好的标题')
  expect(await page.evaluate(() => JSON.stringify([localStorage, sessionStorage]))).not.toContain('只留在内存')
  await title.fill(property.title)
  await back.click()
  await expect(page).toHaveURL('/owner/properties')
})

test('房东复用已审产权并上传公开照片，保存并提交整租房源', async ({ page }) => {
  await mockApi(page)
  await signInFixture(page)
  await page.goto('/my-properties/new')
  for (const [label, value] of [
    ['房源标题', '测试城市好房'],
    ['小区 / 社区', '向阳里'],
    ['房源介绍', '虚构房源，仅用于验证。'],
  ])
    await page.getByRole('main').getByLabel(label, { exact: true }).fill(value!)
  await page.getByLabel('省份', { exact: true }).selectOption({ label: '浙江省' })
  await page.getByRole('main').getByLabel('城市', { exact: true }).selectOption({ label: '杭州市' })
  await page.getByLabel('区县', { exact: true }).selectOption({ label: '西湖区' })
  await expect(page.getByLabel('详细地址')).toHaveValue(housing.propertyLocation)
  await expect(page.getByRole('button', { name: '查看材料 #23' })).toBeVisible()
  await page
    .getByLabel('上传房源照片（公开）')
    .setInputFiles({ name: 'home.png', mimeType: 'image/png', buffer: png })
  await expect(page.getByText('已上传 #21')).toBeVisible()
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
