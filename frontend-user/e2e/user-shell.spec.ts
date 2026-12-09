import { test, expect, type Page } from '@playwright/test'
import { mockConversationSocket } from './conversation-fixture'
const person = { id: 42, username: '小林同学', roles: ['TENANT'] }
const time = '2026-11-24T08:00:00Z'
const postItem = {
  id: 5,
  authorUserId: 42,
  title: '在窗边，收藏一点阳光',
  body: '分享我的租住日常，周末整理了家里的小角落。',
  photoFileIds: [],
  cooperationId: null,
  unitId: null,
  propertyId: null,
  cardActive: false,
  status: 'PUBLIC',
  version: 0,
  createdAt: time,
}
const home = {
  id: 7,
  title: '朝南明亮的小家',
  city: '杭州',
  district: '西湖区',
  community: '向阳里',
  rentalMode: 'WHOLE',
  description: '周末可以提前预约。',
  photoFileIds: [],
  units: [{ id: 71, code: 'WHOLE', name: '整套', area: 60, monthlyRentFen: 320000 }],
  history: [],
  status: 'APPROVED',
  published: true,
  version: 1,
  revisionNumber: 1,
}
async function fixture(page: Page, roles = ['TENANT']) {
  await mockConversationSocket(page, person.id)
  const viewer = { ...person, roles },
    writes: { path: string; body: any; method: string }[] = [],
    queries: URL[] = []
  const profile = { userId: person.id, username: person.username, displayName: '小林同学', bio: '喜欢有阳光的日常。',
    avatarFileId: null, email: null, contact: null, joinedOn: '2024-04-18', membershipYears: 2 }
  await page.addInitScript(
    (user) =>
      localStorage.setItem(
        'enjoy-rent.tokens',
        JSON.stringify({ accessToken: 'fixture-access', refreshToken: 'fixture-refresh', user }),
      ),
    viewer,
  )
  await page.route('**/api/**', (route) => {
    const req = route.request(),
      url = new URL(req.url()),
      path = url.pathname
    queries.push(url)
    if (req.method() !== 'GET')
      writes.push({ path, method: req.method(), body: req.postData() ? req.postDataJSON() : null })
    const send = (data: unknown) => route.fulfill({ json: { code: 0, message: '成功', data } })
    const list = (items: unknown[]) =>
      send({ items, total: items.length, page: Number(url.searchParams.get('page') || 1), size: 12 })
    if (path === '/api/discovery/location/status') return send({ enabled: false })
    if (path === '/api/discovery/posts')
      return list([
        {
          ...postItem,
          id: 6,
          title: '散步经过的一处好房',
          cooperationId: 1,
          propertyId: 7,
          cardActive: true,
          photoFileIds: [11],
        },
      ])
    if (path === '/api/me') return send(viewer)
    if (path === '/api/me/creator-enrollment')
      return send(req.method() === 'POST' ? {
        ...req.postDataJSON(), id: 1, status: 'PENDING', photoFileIds: [],
        sampleTitle: req.postDataJSON().draftTitle, sampleBody: req.postDataJSON().draftBody,
      } : null)
    if (path === '/api/me/unread-counts') return send({ notifications: 3, messages: 2 })
    if (path === '/api/me/business-notices') return send({ items: [], page: 1, size: 10, total: 0, unreadTotal: 0 })
    if (path === '/api/posts')
      return req.method() === 'POST'
        ? send(postItem)
        : list([
            postItem,
            {
              ...postItem,
              id: 6,
              authorUserId: 99,
              title: '散步经过的一处好房',
              cooperationId: 1,
              propertyId: 7,
              cardActive: true,
            },
          ])
    if (/^\/api\/posts\/\d+$/.test(path)) return send(postItem)
    if (path === '/api/me/posts') return list([postItem])
    if (path === '/api/users/42/home')
      return send({
        userId: 42,
        username: person.username,
        displayName: person.username,
        bio: '喜欢有阳光的日常。',
        followingCount: 0,
        followerCount: 0,
      })
    if (path === '/api/me/home/posts')
      return list([
        {
          ...postItem,
          author: { userId: 42, username: person.username, displayName: person.username, bio: '' },
          promotion: false,
          likeCount: 0,
          liked: false,
        },
      ])
    if (path === '/api/profile') {
      if (req.method() === 'PUT') Object.assign(profile, req.postDataJSON())
      return send(profile)
    }
    if (path === '/api/favorites') return list([postItem])
    if (path === '/api/me/favorite-properties') return list([home])
    if (path === '/api/properties') return list([home])
    if (path === '/api/owner/properties') return list([home])
    if (path === '/api/creator/cooperations')
      return send({
        counts: { all: 0 },
        expiringCount: 0,
        cooperations: { items: [], page: 1, size: 8, total: 0 },
      })
    const candidate = {
      ...home,
      propertyId: 7,
      ownerName: '房东',
      updatedAt: time,
      units: home.units.map((unit) => ({ ...unit, unitId: unit.id, previouslyCooperated: false })),
    }
    if (path === '/api/creator/discovery/properties') return list([candidate])
    if (path === '/api/creator/discovery/properties/7') return send(candidate)
    if (path === '/api/creator/discovery/regions') return send([{ city: '杭州', district: '西湖区' }])
    if (path === '/api/creator/units/71')
      return send({
        propertyId: 7,
        unitId: 71,
        title: home.title,
        unitName: '整套',
        district: home.district,
        rentalMode: 'WHOLE',
        area: 60,
        monthlyRentFen: 320000,
        photoFileId: null,
        ownerName: '房东',
        available: true,
      })
    if (
      path === '/api/cooperations' ||
      path === '/api/bookings' ||
      path === '/api/intents' ||
      path === '/api/rewards' ||
      path === '/api/contracts' ||
      path === '/api/owner-applications'
    )
      return list([])
    if (path === '/api/bookings/calendar') return send([])
    if (path === '/api/wallet/top-up-options') return send({ enabled: false, packages: [] })
    return send(null)
  })
  return { writes, queries }
}
test('夜间模式跟随系统，手动选择在刷新和其他标签页生效', async ({ page, context }) => {
  await page.emulateMedia({ colorScheme: 'dark' })
  await page.goto('/login')
  const toggle = page.getByRole('switch', { name: '夜间模式' })
  const panel = page.locator('.account-box')
  await expect(toggle).toBeChecked()
  const darkPanel = await panel.evaluate((el) => getComputedStyle(el).backgroundColor)

  await page.emulateMedia({ colorScheme: 'light' })
  await expect(toggle).not.toBeChecked()
  await expect(panel).not.toHaveCSS('background-color', darkPanel)
  await page.getByLabel('用户名').fill('theme_user')
  await toggle.press('Space')
  await expect(toggle).toBeChecked()
  await expect(page.getByLabel('用户名')).toHaveValue('theme_user')
  await expect(panel).toHaveCSS('background-color', darkPanel)
  await page.reload()
  await expect(toggle).toBeChecked()

  const other = await context.newPage()
  await other.goto('/login')
  const otherToggle = other.getByRole('switch', { name: '夜间模式' })
  await expect(otherToggle).toBeChecked()
  await otherToggle.click()
  await expect(toggle).not.toBeChecked()
  await page.emulateMedia({ colorScheme: 'dark' })
  await page.reload()
  await expect(toggle).not.toBeChecked()
})

for (const width of [1440, 1180]) {
  test(`租客侧栏在 ${width}px 下切换找房、发帖与首页时保持布局`, async ({ page }) => {
    await fixture(page)
    await page.setViewportSize({ width, height: 900 })
    await page.goto('/')
    const sidebar = page.locator('.discovery-sidebar')
    const nav = sidebar.getByRole('navigation', { name: '主导航' })
    await expect(sidebar.getByLabel('3条未读通知')).toBeVisible()
    const layout = () =>
      sidebar.evaluate((el) => {
        const items = el.querySelectorAll('.discovery-brand, .discovery-nav-item, .sidebar-account-name, .theme-switch')
        return [el, ...items].map((item) => {
          const { x, y, width, height } = item.getBoundingClientRect()
          return { x, y, width, height }
        })
      })
    const home = await layout()
    const active = nav.locator('.is-current')
    const activeColor = await active.evaluate((el) => getComputedStyle(el).backgroundColor)
    for (const [name, path] of [['找房', '/find'], ['发布帖子', '/posts/new'], ['首页', '/']] as const) {
      await nav.getByRole('link', { name, exact: true }).click()
      await expect(page).toHaveURL(path)
      await expect(active).toHaveAttribute('aria-current', 'page')
      await expect(active).toHaveAccessibleName(name)
      await expect(active).toHaveCSS('background-color', activeColor)
      await expect(sidebar).toHaveCSS('position', 'fixed')
      expect(await layout()).toEqual(home)
      expect((await page.locator('main').boundingBox())?.x).toBe(home[0]!.width)
    }
  })
}

test('夜间模式覆盖帖子弹窗、租客侧栏和两个角色工作台', async ({ page }) => {
  await fixture(page, ['TENANT', 'OWNER', 'CREATOR'])
  await page.emulateMedia({ colorScheme: 'light' })
  await page.goto('/')
  const toggle = page.getByRole('switch', { name: '夜间模式' })
  const card = page.getByRole('button', { name: '阅读帖子：在窗边，收藏一点阳光' })
  const dayCard = await card.evaluate((el) => getComputedStyle(el).backgroundColor)
  await toggle.click()
  await expect(card).not.toHaveCSS('background-color', dayCard)
  await card.click()
  const dialog = page.getByRole('dialog', { name: '帖子详情' })
  await expect(dialog).toBeVisible()
  await expect(dialog).toHaveCSS('color-scheme', 'dark')
  await dialog.getByRole('button', { name: '关闭帖子详情' }).click()
  await page.getByRole('link', { name: '找房', exact: true }).click()
  await expect(page.locator('.discovery-sidebar').getByRole('switch')).toBeChecked()

  await page.goto('/creator/cooperations')
  await expect(page.locator('.cw-topbar').getByRole('switch')).toBeChecked()
  await toggle.click()
  await page.goto('/owner/properties')
  await expect(page.locator('.ow-topbar').getByRole('switch')).not.toBeChecked()
  await toggle.click()
  await page.getByRole('link', { name: '返回享租客' }).click()
  await expect(page.locator('.discovery-sidebar').getByRole('switch')).toBeChecked()
})

test('首页包含用户及推广帖子，找房只展示推广帖，主导航只有六项', async ({ page }) => {
  await fixture(page)
  await page.goto('/')
  const nav = page.getByRole('navigation', { name: '主导航', exact: true })
  await expect(nav.locator(':scope > a, :scope > button')).toHaveCount(6)
  await expect(page.getByRole('button', { name: '阅读帖子：在窗边，收藏一点阳光' })).toBeVisible()
  await expect(page.getByText('推广帖', { exact: true })).toBeVisible()
  await expect(page.getByLabel('3条未读通知')).toBeVisible()
  await expect(page.getByLabel('2个未读会话')).toBeVisible()
  await page.getByRole('button', { name: '阅读帖子：在窗边，收藏一点阳光' }).click()
  await expect(page.getByRole('dialog')).toContainText(postItem.body)
  await page.getByRole('button', { name: '关闭帖子详情' }).click()
  await page.screenshot({ path: '../docs/designs/enjoy-rent-home-desktop.png', animations: 'disabled' })
  await page.getByRole('link', { name: '找房', exact: true }).click()
  await expect(page.getByRole('region', { name: '找房结果', exact: true })).toContainText(
    '散步经过的一处好房',
  )
  await expect(page.getByRole('dialog')).toHaveCount(0)
})
test('我的悬浮到浮层不消失，Escape回到触发项，更多固定在窗口内且只开一个', async ({ page }) => {
  await fixture(page, ['TENANT', 'OWNER'])
  await page.goto('/')
  const mine = page.getByRole('button', { name: '我的', exact: true }),
    more = page.getByRole('button', { name: '更多', exact: true })
  await mine.hover()
  const personal = page.getByRole('navigation', { name: '个人菜单', exact: true })
  await personal.getByRole('link', { name: '我的收藏', exact: true }).hover()
  await expect(personal).toBeVisible()
  await page.screenshot({ path: '../docs/designs/enjoy-rent-user-menu-desktop.png', animations: 'disabled' })
  await page.keyboard.press('Escape')
  await expect(personal).toHaveCount(0)
  await expect(mine).toBeFocused()
  await mine.press('Enter')
  await expect(personal).toBeVisible()
  await more.hover()
  await expect(personal).toHaveCount(0)
  const popup = page.getByRole('navigation', { name: '更多菜单', exact: true })
  await expect(popup.getByRole('link', { name: '房东工作台' })).toBeVisible()
  const box = await popup.boundingBox()
  expect(box!.y).toBeGreaterThanOrEqual(0)
  expect(box!.y + box!.height).toBeLessThanOrEqual(1040)
  await page.screenshot({ path: '../docs/designs/enjoy-rent-user-more-desktop.png', animations: 'disabled' })
  await page.getByRole('heading', { name: '发现生活里的好去处' }).click()
  await expect(popup).toHaveCount(0)
})
test('更多打开独立个人资料，旧设置地址可用，已移除的申诉入口不再加载工单', async ({ page }) => {
  const { writes, queries } = await fixture(page)
  await page.goto('/me')
  await page.getByRole('button', { name: '更多', exact: true }).hover()
  const more = page.getByRole('navigation', { name: '更多菜单' })
  await expect(more.getByText('帮助与申诉')).toHaveCount(0)
  await more.getByRole('link', { name: '个人资料' }).click()
  await expect(page).toHaveURL(/\/me\/profile$/)
  const name = page.getByRole('textbox', { name: '展示名称', exact: true })
  const bio = page.getByLabel('个人简介', { exact: true })
  const save = page.getByRole('button', { name: '保存修改' })
  await expect(name).toHaveValue('小林同学')
  await name.fill('🌿'.repeat(41))
  await expect(name).toHaveValue('🌿'.repeat(40))
  await bio.fill('🌿'.repeat(501))
  await expect(bio).toHaveValue('🌿'.repeat(500))
  await name.fill('   ')
  await expect(save).toBeDisabled()
  await name.fill(' 新的展示名 ')
  await bio.fill('')
  await save.click()
  await expect(page.getByRole('status')).toHaveText('个人资料已保存')
  expect(writes.find(item => item.path === '/api/profile')).toMatchObject({
    method: 'PUT', body: { displayName: '新的展示名', bio: '' },
  })
  await page.goto('/me/settings')
  await expect(page).toHaveURL(/\/me\/profile$/)
  await page.goto('/service?tab=profile')
  await expect(page).toHaveURL(/\/me\/profile$/)
  await expect(name).toHaveValue('新的展示名')
  await page.goto('/service?tab=cases&subjectType=INTENT&subjectId=42')
  await expect(page).toHaveURL(/\/service$/)
  await expect(page.getByRole('heading', { name: '业务通知', exact: true })).toBeVisible()
  expect(queries.some(url => url.pathname === '/api/support-cases')).toBe(false)
})
test('普通用户可以发布管理帖子，房东管理入口及直接访问仍受限制', async ({ page }) => {
  const api = await fixture(page)
  await page.goto('/')
  await page.getByRole('button', { name: '更多', exact: true }).hover()
  await expect(page.getByRole('link', { name: '房东认证', exact: true })).toBeVisible()
  await expect(page.getByRole('link', { name: '房东工作台', exact: true })).toHaveCount(0)
  await expect(page.getByRole('link', { name: '申请成为创作者', exact: true })).toBeVisible()
  await expect(page.getByRole('link', { name: '创作者工作台', exact: true })).toHaveCount(0)
  await page.getByRole('link', { name: '申请成为创作者', exact: true }).click()
  await expect(page.getByRole('heading', { name: '申请成为创作者', exact: true })).toBeVisible()
  await page.goto('/me')
  await expect(page.getByRole('heading', { name: postItem.title, exact: true })).toBeVisible()
  await page.getByRole('link', { name: '发布帖子', exact: true }).first().click()
  await page.getByLabel('标题', { exact: true }).fill('周末的日常')
  await page.getByLabel('正文', { exact: true }).fill('记录租住生活里的小片段。')
  await page.getByLabel('省份', { exact: true }).selectOption({ label: '浙江省' })
  await page.getByRole('main').getByLabel('城市', { exact: true }).selectOption({ label: '杭州市' })
  await page.getByLabel('区县', { exact: true }).selectOption({ label: '西湖区' })
  await expect(page.getByLabel('关联推广房源')).toHaveCount(0)
  await page.getByRole('button', { name: '发布帖子', exact: true }).click()
  await expect(page).toHaveURL('/posts/5')
  expect(api.writes.find((x) => x.path === '/api/posts')!.body.cooperationId).toBeNull()
  await page.goto('/owner/properties/new')
  await expect(page).toHaveURL('/owner-application')
})
async function prepareCreatorSample(page: Page) {
  await page.getByRole('textbox', { name: '展示名称', exact: true }).fill('示例创作者')
  await page.getByRole('button', { name: '现场写样稿', exact: true }).click()
  await page.getByRole('textbox', { name: '样稿正文', exact: true }).fill('分享看房时记录的公共空间和通勤时间。')
  await page.getByRole('button', { name: '保存并使用样稿' }).click()
  await page.getByRole('checkbox', { name: '同意推广规则' }).check()
}
test('未开通用户从更多提交创作者申请，待审期间仍使用原角色', async ({ page }) => {
  const api = await fixture(page)
  await page.goto('/')
  await page.getByRole('button', { name: '更多', exact: true }).hover()
  await expect(page.getByRole('link', { name: '创作者工作台', exact: true })).toHaveCount(0)
  await page.getByRole('link', { name: '申请成为创作者', exact: true }).click()
  await expect(page).toHaveURL('/creator-application')
  await expect(page.getByRole('heading', { name: '申请成为创作者', exact: true })).toBeVisible()
  expect(api.writes.filter((x) => x.path === '/api/me/creator-enrollment')).toHaveLength(0)
  await prepareCreatorSample(page)
  await page.getByRole('textbox', { name: '个人简介', exact: true }).fill('分享租住生活。')
  await page.getByRole('button', { name: '提交申请', exact: true }).click()
  await expect(page.getByText('申请已提交，待审核', { exact: true })).toBeVisible()
  await expect(page).toHaveURL('/creator-application')
  expect(api.writes.find((x) => x.path === '/api/me/creator-enrollment')).toMatchObject({
    method: 'POST',
    body: { displayName: '示例创作者', bio: '分享租住生活。', agreeRules: true, sampleType: 'DRAFT' },
  })
  await page.goto('/')
  await page.getByRole('button', { name: '更多', exact: true }).hover()
  await expect(page.getByRole('link', { name: '申请成为创作者', exact: true })).toBeVisible()
  await expect(page.getByRole('link', { name: '创作者工作台', exact: true })).toHaveCount(0)
})
test('已开通创作者可打开合作抽屉核对房源并提交报价', async ({ page }) => {
  const api = await fixture(page, ['TENANT', 'CREATOR'])
  await page.goto('/creator-application')
  await expect(page).toHaveURL('/creator/cooperations')
  await expect(page.getByText('开通创作者身份', { exact: true })).toHaveCount(0)
  await expect(page.getByRole('main').getByRole('link', { name: '寻找合作', exact: true })).toBeVisible()
  await page.getByRole('main').getByRole('link', { name: '寻找合作', exact: true }).click()
  await page.getByRole('button', { name: '申请合作', exact: true }).click()
  await expect(page.locator('.cd-selected-property')).toContainText(home.title)
  await page.getByLabel('到场奖励（元）', { exact: true }).fill('20')
  await page.getByLabel('独立成交奖励（元）', { exact: true }).fill('1000')
  await page
    .getByLabel('授权截止时间', { exact: true })
    .fill(new Date(Date.now() + 30 * 86400000).toISOString().slice(0, 16))
  await page.screenshot({ path: '../.local/creator-cooperation-fixed.png', animations: 'disabled' })
  await page.getByRole('button', { name: '提交合作申请', exact: true }).click()
  await expect(page.getByRole('dialog', { name: '申请已提交' })).toBeVisible()
  expect(api.writes.find((x) => x.path === '/api/cooperations')).toMatchObject({
    method: 'POST',
    body: { unitId: 71, arrivalFen: 2000, dealFen: 100000, requestId: expect.any(String) },
  })
})
for (const roles of [['TENANT'], ['TENANT', 'OWNER']]) {
  test(`${roles.join('+')} 无创作者角色时直接访问工作台各栏目均转入申请页`, async ({ page }) => {
    const api = await fixture(page, roles)
    for (const path of [
      '/creator',
      '/creator/publish',
      '/creator/cooperations',
      '/creator/discover',
      '/creator/rewards',
      '/creator/wallet',
    ]) {
      await page.goto(path)
      await expect(page).toHaveURL('/creator-application')
      await expect(page.getByRole('heading', { name: '申请成为创作者', exact: true })).toBeVisible()
    }
    expect(
      api.queries.some((x) => ['/api/cooperations', '/api/rewards', '/api/wallet'].includes(x.pathname)),
    ).toBe(false)
    expect(api.writes).toHaveLength(0)
  })
}
test('申请入口要求登录，申请失败不更新角色或进入工作台', async ({ page }) => {
  await page.goto('/creator-application')
  await expect(page).toHaveURL('/login?redirect=/creator-application')
  await fixture(page)
  await page.route('**/api/me/creator-enrollment', (route) =>
    route.request().method() !== 'POST' ? route.fallback() : route.fulfill({
      status: 503,
      json: { code: 50301, message: '服务暂不可用，请稍后重试', data: null },
    }),
  )
  await page.goto('/creator-application')
  await prepareCreatorSample(page)
  await page.getByRole('button', { name: '提交申请', exact: true }).click()
  await expect(page.getByRole('alert')).toContainText('服务暂不可用，请稍后重试')
  await expect(page).toHaveURL('/creator-application')
  await page.getByRole('button', { name: '更多', exact: true }).hover()
  await expect(page.getByRole('link', { name: '申请成为创作者', exact: true })).toBeVisible()
})
test('收藏分帖子和房源，订单按租客视角查询，工作台另按房东视角查询', async ({ page }) => {
  const api = await fixture(page, ['TENANT', 'OWNER'])
  await page.goto('/favorites')
  await expect(page.getByRole('heading', { name: postItem.title, exact: true })).toBeVisible()
  await page.getByRole('button', { name: '房源', exact: true }).click()
  await expect(page.getByRole('heading', { name: home.title, exact: true })).toBeVisible()
  await page.goto('/orders')
  await expect(page.getByRole('heading', { name: '我的订单', exact: true })).toBeVisible()
  await expect
    .poll(() =>
      api.queries.some(
        (x) => x.pathname === '/api/bookings/calendar' && /^\d{4}-\d{2}$/.test(x.searchParams.get('month') ?? ''),
      ),
    )
    .toBe(true)
  await page.getByRole('button', { name: '租赁订单', exact: true }).click()
  await expect
    .poll(() =>
      api.queries.some(
        (x) => x.pathname === '/api/contracts' && x.searchParams.get('perspective') === 'tenant',
      ),
    )
    .toBe(true)
  await page.goto('/owner/bookings')
  await expect
    .poll(() =>
      api.queries.some(
        (x) => x.pathname === '/api/bookings' && x.searchParams.get('perspective') === 'owner',
      ),
    )
    .toBe(true)
})
test('用户端即使有管理员角色，也没有审核入口或管理接口调用', async ({ page }) => {
  const api = await fixture(page, ['TENANT', 'OWNER', 'ADMIN'])
  await page.goto('/owner/properties')
  await expect(page.getByRole('navigation', { name: '房东工作台导航' })).toBeVisible()
  await expect(page.getByRole('link', { name: /审核|管理端|审计/ })).toHaveCount(0)
  await page.getByRole('link', { name: '返回享租客', exact: true }).click()
  await page.getByRole('button', { name: '更多', exact: true }).hover()
  await expect(page.getByRole('link', { name: /审核|管理端|审计/ })).toHaveCount(0)
  await page.goto('/admin')
  await expect(page.getByRole('heading', { name: '这个页面还没有入住' })).toBeVisible()
  expect(api.queries.filter((x) => x.pathname.startsWith('/api/admin/'))).toHaveLength(0)
})
