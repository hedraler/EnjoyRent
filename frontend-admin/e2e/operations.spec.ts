import { test, expect, type Page, type Route } from '@playwright/test'

const key = 'enjoy-rent.admin.tokens'
const admin = { id: 81, username: 'operator-a', roles: ['ADMIN'] }
const replacement = { id: 82, username: 'operator-b', roles: ['ADMIN'] }
const instant = '2026-03-10T03:10:00Z'
const image = Buffer.from(
  'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=',
  'base64',
)
const tokens = (user = admin) => ({
  user,
  accessToken: 'mock-a-' + user.id,
  refreshToken: 'mock-r-' + user.id,
})
const ok = (route: Route, data: unknown) => route.fulfill({ json: { code: 0, message: '成功', data } })
const fail = (route: Route, status: number, message: string) =>
  route.fulfill({ status, json: { code: status, message, data: null } })
const list = (items: unknown[], page = 1, size = 10, total = items.length) => ({ items, page, size, total })

type Api = (route: Route, path: string, url: URL) => Promise<unknown> | undefined

async function visit(page: Page, path: string, handler: Api) {
  await page.addInitScript(
    ([name, value]) => {
      if (!localStorage.getItem(name)) localStorage.setItem(name, value)
    },
    [key, JSON.stringify(tokens())],
  )
  page.on('pageerror', (err) => {
    throw err
  })
  await page.route('**/api/**', async (route) => {
    const url = new URL(route.request().url())
    const path = url.pathname
    if (path === '/api/me')
      return ok(route, route.request().headers().authorization === 'Bearer mock-a-82' ? replacement : admin)
    const outcome = handler(route, path, url)
    if (outcome) return outcome
    throw new Error('未预期的请求 ' + route.request().method() + ' ' + path)
  })
  await page.goto(path)
}
const property = (id: number) => ({
  id,
  version: 4,
  revisionNumber: 2,
  rentalMode: 'WHOLE',
  status: 'PENDING',
  published: false,
  title: '采光住房 ' + id,
  city: '杭州',
  district: '西湖区',
  community: '示例小区',
  address: '杭州市西湖区示例小区 ' + id + ' 号',
  description: '演示房源',
  ownershipFileId: null,
  photoFileIds: [101],
  units: [{ id: 1, code: 'WHOLE', name: '整套出租', area: 88, monthlyRentFen: 250000 }],
  history: [],
})

test('窄屏菜单的 Escape 和焦点归还，导航和各查询标签只标记一个当前位置', async ({ page }) => {
  await page.setViewportSize({ width: 320, height: 720 })
  await visit(page, '/service?tab=deposits', (route, path) => {
    if (
      [
        '/api/deposit-transactions',
        '/api/notifications',
        '/api/admin/bookings',
        '/api/admin/rewards',
      ].includes(path)
    )
      return ok(route, list([]))
  })
  const menu = page.getByRole('button', { name: '菜单', exact: true })
  const drawer = page.getByRole('dialog', { name: '管理端菜单' })
  const current = (name: string) => page.getByRole('navigation', { name }).locator('a[aria-current=page]')
  await expect(current('通知与流水')).toHaveText(['预约款流水'])
  await menu.focus()
  await page.keyboard.press('Enter')
  await expect(drawer).toBeVisible()
  await expect(current('管理端导航')).toHaveText(['通知与流水'])
  await page.keyboard.press('Escape')
  await expect(drawer).toBeHidden()
  await expect(menu).toBeFocused()
  await menu.click()
  await drawer.getByRole('link', { name: '预约与成交核查' }).click()
  await expect(drawer).toBeHidden()
  await expect(current('预约业务分类')).toHaveText(['看房预约'])
  await page.getByRole('link', { name: '奖励与异议' }).click()
  await expect(current('预约业务分类')).toHaveText(['奖励与异议'])
  await menu.click()
  await page.setViewportSize({ width: 1160, height: 740 })
  await expect(drawer).toHaveCount(0)
  await expect(current('管理端导航')).toHaveText(['预约与成交核查'])
})

test('窄屏房源队列跨页、含市后缀的地址和原图，读取失败后不可提交旧记录', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 })
  let reads = 0
  let failed = false
  await visit(page, '/admin?tab=properties', (route, path, url) => {
    if (path === '/api/files/101/content') return route.fulfill({ body: image, contentType: 'image/png' })
    if (path === '/api/admin/properties') {
      reads++
      if (failed) return fail(route, 503, '暂时无法取得房源队列')
      const p = Number(url.searchParams.get('page'))
      return ok(route, list([property(p)], p, 1, 2))
    }
  })
  await expect(page.locator('.review-address')).toHaveText('杭州市西湖区示例小区 1 号')
  await expect(page.getByRole('button', { name: '上一条' })).toBeDisabled()
  await page.getByRole('button', { name: '下一条' }).click()
  await expect(page.getByRole('heading', { name: '采光住房 2' })).toBeVisible()
  await expect(page.getByRole('button', { name: '下一条' })).toBeDisabled()
  await page.getByRole('button', { name: '查看房源图片 1' }).click()
  await expect(page.getByRole('dialog').getByRole('img', { name: '房源原图' })).toBeVisible()
  await page.keyboard.press('Escape')
  await page.getByRole('button', { name: '上一条' }).click()
  await expect(page.getByRole('heading', { name: '采光住房 1' })).toBeVisible()
  await page.getByRole('button', { name: /切换 · 1\/2/ }).click()
  await expect(page.getByLabel('房源审核队列')).toBeVisible()
  failed = true
  await page.getByRole('button', { name: '刷新队列' }).click()
  await expect(page.getByRole('alert')).toHaveText('暂时无法取得房源队列')
  await expect(page.getByRole('button', { name: '通过此版本' })).toHaveCount(0)
  failed = false
  await page.getByRole('button', { name: '重新加载审核队列' }).click()
  await expect(page.getByRole('button', { name: '通过此版本' })).toBeVisible()
  expect(reads).toBe(5)
})

test('过期房源版本遇到冲突时隐藏旧记录并丢弃旧审核说明', async ({ page }) => {
  let changed = false
  const writes: unknown[] = []
  await visit(page, '/admin?tab=properties', (route, path) => {
    if (path === '/api/files/101/content') return route.fulfill({ body: image, contentType: 'image/png' })
    if (path === '/api/admin/properties')
      return ok(route, list([{ ...property(42), version: changed ? 5 : 4 }]))
    if (path === '/api/admin/properties/42/review') {
      changed = true
      writes.push(route.request().postDataJSON())
      return fail(route, 409, '版本已更新，请重新核对材料')
    }
  })
  page.on('dialog', (dialog) => dialog.accept())
  await page.getByLabel('审核说明').fill('已核对当时的房源材料')
  await page.getByRole('button', { name: '通过此版本' }).click()
  await expect(page.getByRole('alert')).toHaveText('版本已更新，请重新核对材料')
  await expect(page.getByRole('button', { name: '通过此版本' })).toHaveCount(0)
  await page.getByRole('button', { name: '重新加载审核队列' }).click()
  await expect(page.getByLabel('审核说明')).toHaveValue('')
  expect(writes).toEqual([{ version: 4, approve: true, reason: '已核对当时的房源材料' }])
})

const ticket = (id: number, reporterUserId = 55) => ({
  id,
  reporterUserId,
  createdAt: instant,
  status: 'OPEN',
  version: 6,
  subjectType: 'POST',
  subjectId: id + 100,
  reason: '请复查文中房源',
  evidenceFileIds: [],
  resolution: null,
})
test('两条工单的结案意见独立，本人提交的工单不可操作，双击只写入一次', async ({ page }) => {
  const writes: unknown[] = []
  let resolved = false
  let release!: () => void
  const gate = new Promise<void>((resolve) => {
    release = resolve
  })
  await visit(page, '/service?tab=cases', (route, path) => {
    if (path === '/api/admin/support-cases')
      return ok(route, list([ticket(1), ...(resolved ? [] : [ticket(2)]), ticket(3, admin.id)]))
    if (path === '/api/admin/support-cases/2/resolve') {
      writes.push(route.request().postDataJSON())
      return gate.then(() => {
        resolved = true
        return ok(route, {})
      })
    }
  })
  page.on('dialog', (dialog) => dialog.accept())
  const first = page.getByLabel('工单 #1 结案意见')
  await first.fill('一号工单的意见先不提交')
  const reason = '第二份材料已逐项核对，问题属实'
  await page.getByLabel('工单 #2 结案意见').fill(reason)
  await expect(page.getByLabel('工单 #3 结案意见')).toHaveCount(0)
  await expect(page.getByText('本人提交的工单由其他管理员核查。')).toBeVisible()
  const resolve = page.getByRole('button', { name: '结案并通知' }).nth(1)
  await resolve.dblclick()
  await expect(resolve).toBeDisabled()
  release()
  await expect(page.getByRole('status').filter({ hasText: '工单 #2' })).toHaveText(
    '工单 #2 已结案，已向提交人发送通知',
  )
  await expect(first).toHaveValue('一号工单的意见先不提交')
  expect(writes).toEqual([{ version: 6, resolution: reason }])
})

const booking = (id: number) => ({
  id,
  version: 3,
  title: '预约抽查',
  propertyId: 43,
  unitId: 44,
  tenantUserId: 11,
  ownerUserId: 12,
  paymentStatus: 'PAID',
  status: 'REVIEW',
  startsAt: instant,
  noShowReportedAt: instant,
  source: null,
})

for (const width of [320, 390, 768, 1101, 1440]) {
  test(`预约列表按原房间区分同一房源，编号、时间和满长名称可读（${width}）`, async ({ page }, info) => {
    await page.setViewportSize({ width, height: 920 })
    const title = '云栖南苑 · 带生活阳台的三居'
    const rows: (ReturnType<typeof booking> & { unitName?: string })[] = [
      { ...booking(951), title, unitName: '朝南主卧' },
      { ...booking(952), title, unitId: 45, unitName: '次卧带阳台' },
      { ...booking(953), title: '长标题甲'.repeat(20), unitId: 46, unitName: '通风房间'.repeat(10) },
      { ...booking(9853123456789), title, unitId: 473200005189, unitName: '   ' },
      { ...booking(955), title, unitId: 48 },
    ].map((row) => ({
      ...row,
      status: row.unitId === 48 ? 'NO_SHOW' : 'CANCELLED',
      paymentStatus: row.unitId === 48 ? 'COMPENSATED' : 'REFUNDED',
    }))
    await visit(page, '/bookings', (route, path) => {
      if (path === '/api/admin/bookings') return ok(route, list(rows))
    })
    const cards = page.locator('.booking-record')
    await expect(cards).toHaveCount(rows.length)
    await page.screenshot({ path: info.outputPath('rooms.png'), fullPage: true })
    for (const [i, row] of rows.entries()) {
      const card = cards.nth(i)
      const room = row.unitName?.trim()
      if (room) await expect(card.getByText(room, { exact: true })).toBeVisible()
      else await expect(card.locator('.booking-unit')).toHaveCount(0)
      await expect(card.locator('.booking-title')).toHaveText(row.title)
      await expect(card.locator('.booking-ref')).toHaveText('预约 #' + row.id)
      await expect(card.getByText('房源 #' + row.propertyId, { exact: true })).toBeVisible()
      await expect(card.getByText('单元 #' + row.unitId, { exact: true })).toBeVisible()
      await expect(card.locator('time')).toHaveText('2026年3月10日 11:10')
    }
    expect(
      await cards.evaluateAll((items) => {
        const bad: string[] = []
        for (const card of items) {
          const outer = card.getBoundingClientRect()
          for (const field of card.querySelectorAll<HTMLElement>('.record-refs > *, h2 > *, time')) {
            const range = document.createRange()
            range.selectNodeContents(field)
            const lines = Array.from(range.getClientRects())
            const single = !field.closest('h2') || field.textContent!.length < 10
            if (
              !lines.length ||
              (single && new Set(lines.map((line) => Math.round(line.top))).size > 1) ||
              lines.some((line) => line.left < outer.left - 1 || line.right > outer.right + 1) ||
              field.scrollWidth > field.clientWidth + 1 ||
              field.scrollHeight > field.clientHeight + 1
            )
              bad.push(field.className || field.tagName)
          }
        }
        if (document.documentElement.scrollWidth > innerWidth) bad.push('page')
        return bad
      }),
    ).toEqual([])
  })
}

test('账号和账本的窄屏说明不留单字尾行，核对资金入口可用', async ({ page }, info) => {
  await page.setViewportSize({ width: 390, height: 844 })
  await visit(page, '/wallet', (route, path) => {
    if (path === '/api/admin/accounts') return ok(route, list([]))
  })
  for (const section of ['wallet', 'accounts']) {
    const paragraphs = page.locator('.page-heading .muted, .empty-state > p')
    await expect(paragraphs).toHaveCount(section === 'wallet' ? 2 : 1)
    await page.screenshot({ path: info.outputPath(section + '.png') })
    const lastLines = await paragraphs.evaluateAll((nodes) =>
      nodes.map((node) => {
        const walker = document.createTreeWalker(node, NodeFilter.SHOW_TEXT)
        const lines = new Map<number, number>()
        const range = document.createRange()
        while (walker.nextNode()) {
          const current = walker.currentNode
          const text = current.textContent || ''
          for (let i = 0; i < text.length; i++) {
            if (!/\p{L}/u.test(text[i])) continue
            range.setStart(current, i)
            range.setEnd(current, i + 1)
            const top = Math.round(range.getBoundingClientRect().top)
            lines.set(top, (lines.get(top) || 0) + 1)
          }
        }
        return [...lines.values()].at(-1) || 0
      }),
    )
    for (const count of lastLines) expect.soft(count, section).toBeGreaterThan(1)
    if (section === 'wallet') {
      await page.locator('.empty-state').getByRole('link', { name: '用户与角色' }).click()
      await page.waitForURL('**/accounts')
    }
  }
})

test('奖励复核使用所见版本，409 后重新核对，利益相关人不能复核', async ({ page }) => {
  let reads = 0
  const writes: unknown[] = []
  const record = {
    id: 120,
    ownerUserId: 3,
    creatorUserId: 4,
    bookingId: 50,
    kind: 'ARRIVAL_REWARD',
    status: 'DISPUTED',
    grossFen: 2000,
    feeFen: 12,
    netFen: 1988,
    reversed: false,
    reviewBlocked: false,
  }
  await visit(page, '/bookings?tab=rewards', (route, path) => {
    if (path === '/api/admin/rewards') {
      reads++
      return ok(
        route,
        list([
          {
            ...record,
            version: reads === 1 ? 139 : 145,
            reason: reads === 1 ? '第一次说明' : '第二次补充说明',
          },
          { ...record, id: 121, version: 141, reviewBlocked: true },
        ]),
      )
    }
    if (path === '/api/admin/rewards/120/review') {
      writes.push(route.request().postDataJSON())
      return fail(route, 409, '该笔奖励已更新，请核对本次异议')
    }
  })
  page.on('dialog', (dialog) => dialog.accept())
  await expect(page.getByText('办理奖励 #121')).toHaveCount(0)
  await expect(page.getByText('涉及本人业务，请由其他无利益关系的管理员核查。')).toBeVisible()
  await page.getByText('办理奖励 #120').click()
  const reason = '审查第一轮双方提交的签约凭证'
  const label = page.getByLabel('奖励 #120 核查依据')
  await label.fill(reason)
  const button = page.getByRole('button', { name: '核查通过，重开异议期' })
  await button.click()
  await expect(page.getByRole('alert')).toContainText('该笔奖励已更新')
  await expect(button).toBeDisabled()
  await expect(page.getByRole('button', { name: '拒绝奖励并释放预留' })).toBeDisabled()
  await page.getByRole('button', { name: '重新读取奖励 #120' }).click()
  await expect(page.getByText('第二次补充说明')).toBeVisible()
  await page.getByText('办理奖励 #120').click()
  await expect(label).toHaveValue('')
  await expect(button).toBeEnabled()
  expect(writes).toEqual([{ approve: true, version: 139, reason }])
  expect(reads).toBe(2)
})

test('工单结案断网后仅锁定该单，重新读取保留其他工单草稿并核对回避标志', async ({ page }) => {
  const writes: unknown[] = []
  await visit(page, '/service?tab=cases', (route, path) => {
    if (path === '/api/admin/support-cases')
      return ok(
        route,
        list([
          ticket(1),
          { ...ticket(2), version: writes.length ? 7 : 6 },
          { ...ticket(3), reviewBlocked: true },
        ]),
      )
    if (path === '/api/admin/support-cases/2/resolve') {
      writes.push(route.request().postDataJSON())
      return route.abort('connectionreset')
    }
  })
  page.on('dialog', (dialog) => dialog.accept())
  const keep = page.getByLabel('工单 #1 结案意见')
  const stale = page.getByLabel('工单 #2 结案意见')
  await keep.fill('保留另一笔记录仍在核查的意见')
  const resolution = '这条工单需要核对提交结果'
  await stale.fill(resolution)
  const button = page.getByRole('button', { name: '结案并通知' })
  await button.nth(1).click()
  await expect(page.getByRole('alert')).toContainText('连接失败')
  await expect(button.nth(1)).toBeDisabled()
  await expect(button.first()).toBeEnabled()
  await expect(page.getByLabel('工单 #3 结案意见')).toHaveCount(0)
  await page.getByRole('button', { name: '重新读取工单 #2' }).click()
  await expect(stale).toHaveValue('')
  await expect(stale).toBeEnabled()
  await expect(keep).toHaveValue('保留另一笔记录仍在核查的意见')
  expect(writes).toEqual([{ version: 6, resolution }])
})

test('本人不能审核自己的创作者申请，其他账号审核遇 403 后不可重放', async ({ page }) => {
  const writes: unknown[] = []
  const creator = {
    id: 1,
    applicantUserId: admin.id,
    username: admin.username,
    displayName: '我的申请',
    status: 'PENDING',
    createdAt: instant,
    sampleType: 'DRAFT',
    photoFileIds: [],
  }
  await visit(page, '/admin?tab=creators', (route, path) => {
    if (path === '/api/admin/creator-applications')
      return ok(route, list([creator, { ...creator, id: 2, applicantUserId: 39, displayName: '独立创作者' }]))
    if (path === '/api/admin/creator-applications/2/review') {
      writes.push(route.request().postDataJSON())
      return fail(route, 403, '本次审核需回避')
    }
  })
  page.on('dialog', (dialog) => dialog.accept())
  await expect(page.getByRole('heading', { name: '我的申请' })).toBeVisible()
  const button = page.getByRole('button', { name: '通过创作者申请' })
  await expect(button).toHaveCount(0)
  await expect(page.getByText('涉及本人业务，请由其他无利益关系的管理员核查。')).toBeVisible()
  await page
    .getByLabel('创作者申请队列')
    .getByRole('button', { name: /独立创作者/ })
    .click()
  await expect(page.getByRole('heading', { name: '独立创作者' })).toBeVisible()
  await button.click()
  await expect(page.getByRole('alert')).toContainText('本次审核需回避')
  await expect(button).toHaveCount(0)
  await expect(page.getByRole('button', { name: '重新加载审核队列' })).toBeVisible()
  expect(writes).toEqual([{ approve: true }])
})

test('隐藏帖子回执丢失后按 Escape 也必须重读，不会重复提交', async ({ page }) => {
  const writes: unknown[] = []
  let reads = 0
  const post = {
    id: 142,
    authorUserId: 76,
    author: '示例作者',
    title: '待核对的社区帖子',
    body: '仅为操作回执测试',
    photoFileIds: [],
    createdAt: instant,
    status: 'PUBLIC',
    version: 31,
  }
  await visit(page, '/posts', (route, path) => {
    if (path === '/api/admin/posts') {
      reads++
      return ok(route, list([writes.length ? { ...post, status: 'HIDDEN', version: 32 } : post]))
    }
    if (path === '/api/posts/142/hide') {
      writes.push(route.request().postDataJSON())
      return route.abort('connectionreset')
    }
  })
  const reason = '逐项核查举报材料后隐藏内容'
  await page.getByRole('button', { name: '隐藏帖子' }).click()
  await page.getByLabel('隐藏原因').fill(reason)
  const submit = page.getByRole('button', { name: '确认隐藏' })
  await submit.click()
  await expect(page.getByRole('alert')).toContainText('连接失败')
  await expect(submit).toHaveCount(0)
  await expect(page.getByRole('button', { name: '重新核对帖子' })).toBeVisible()
  await page.keyboard.press('Escape')
  await expect(page.getByRole('article').getByText('已隐藏', { exact: true })).toBeVisible()
  await expect(page.getByRole('button', { name: '隐藏帖子' })).toHaveCount(0)
  expect(reads).toBe(2)
  expect(writes).toEqual([{ version: 31, reason }])
})

test('同产权的房源与预约仅供核对，未涉及的同页记录可办理', async ({ page }) => {
  await visit(page, '/admin?tab=properties', (route, path) => {
    if (path === '/api/admin/properties') return ok(route, list([{ ...property(19), reviewBlocked: true }]))
    if (path === '/api/files/101/content') return route.fulfill({ body: image, contentType: 'image/png' })
    if (path === '/api/admin/bookings')
      return ok(route, list([{ ...booking(13), reviewBlocked: true }, booking(14)]))
  })
  const message = page.getByText('涉及本人业务，请由其他无利益关系的管理员核查。')
  await expect(message).toBeVisible()
  await expect(page.getByRole('button', { name: '通过此版本' })).toHaveCount(0)
  await page.goto('/bookings')
  await expect(message).toBeVisible()
  await expect(page.getByText('办理预约 #13')).toHaveCount(0)
  await expect(page.getByText('办理预约 #14')).toBeVisible()
})

test('预约核查需独立凭证，保留说明期且不得裁定利益相关人', async ({ page }) => {
  const writes: unknown[] = []
  const rows = [
    booking(50),
    { ...booking(51), noShowReportedAt: new Date().toISOString() },
    { ...booking(52), ownerUserId: admin.id },
  ]
  await visit(page, '/bookings?status=REVIEW', (route, path) => {
    if (path === '/api/admin/bookings') return ok(route, list(writes.length ? rows.slice(1) : rows))
    if (path === '/api/files') {
      expect(route.request().postDataBuffer()?.toString('latin1')).toContain('LEASE_EVIDENCE')
      return ok(route, { id: 611 })
    }
    if (path === '/api/admin/bookings/50/review') {
      writes.push(route.request().postDataJSON())
      return ok(route, {})
    }
  })
  page.on('dialog', (dialog) => dialog.accept())
  await expect(page.getByText('涉及本人业务，请由其他无利益关系的管理员核查。')).toBeVisible()
  await expect(page.getByText('办理预约 #52')).toHaveCount(0)
  const reason = '经双方书面确认并核查独立记录'
  for (const id of [51, 50]) {
    const row = page.getByRole('article').filter({ hasText: '办理预约 #' + id })
    await row.locator('summary').click()
    await row.getByLabel('核查依据').fill(reason)
    await row.getByRole('button', { name: '核实无故爽约' }).click()
    await expect(row.getByRole('alert')).toContainText(id === 51 ? '说明期尚未结束' : '请上传独立核查凭证')
  }
  expect(writes).toHaveLength(0)
  const row = page.getByRole('article').filter({ hasText: '办理预约 #50' })
  await row
    .locator('input[type=file]')
    .setInputFiles({ name: 'evidence.png', mimeType: 'image/png', buffer: image })
  await expect(row.getByText('已上传 #611')).toBeVisible()
  await row.getByRole('button', { name: '核实无故爽约' }).click()
  await expect(page.getByRole('status').filter({ hasText: '预约 #50' })).toHaveText(
    '预约 #50 已办理 · 核实无故爽约',
  )
  expect(writes).toEqual([{ version: 3, reason, outcome: 'NO_SHOW', evidenceFileIds: [611] }])
})

test('合同限制为只读，按上海日期核对首期预约款和优惠券', async ({ page }) => {
  const contract = {
    id: 6,
    intentId: 1,
    bookingId: 2,
    ownerUserId: 11,
    tenantUserId: 12,
    ownerUsername: '出租人',
    tenantUsername: '承租人',
    ownerSignedAt: instant,
    tenantSignedAt: instant,
    tenantSignature: '虚构签名',
    bodyText: '租赁合同样例',
    bodySha256: '0'.repeat(64),
    monthlyRentFen: 300000,
    startDate: '2026-12-01',
    endDate: '2027-01-01',
    termMonths: 1,
    paymentCycleMonths: 1,
    status: 'ACTIVE',
    bills: [
      {
        id: 33,
        paymentId: 9,
        periodNo: 1,
        periodStart: '2026-12-01',
        periodEnd: '2027-01-01',
        dueAt: instant,
        paidAt: instant,
        amountFen: 300000,
        creditFen: 5000,
        couponDiscountFen: 20000,
        paidFen: 275000,
        status: 'PAID',
      },
    ],
  }
  await visit(page, '/contracts?id=6', (route, path, url) => {
    if (path === '/api/admin/contracts') {
      expect(route.request().method()).toBe('GET')
      expect(url.searchParams.get('id')).toBe('6')
      return ok(route, list([contract]))
    }
  })
  await expect(page.locator('.review-detail')).toContainText('2026-12-01 至 2026-12-31')
  await expect(page.locator('.ledger-row')).toContainText('预约款抵扣 ¥50 · 优惠券 ¥200')
  await expect(page.locator('.ledger-row')).toContainText('实付 ¥2,750')
  await expect(page.getByRole('button', { name: /付款|支付|签署|代签/ })).toHaveCount(0)
  await page.getByText('查看固定合同文本及签名').click()
  await expect(page.getByText('租赁合同样例')).toBeVisible()
})

const account = {
  id: 19,
  username: 'account-19',
  enabled: true,
  roles: ['TENANT'],
  revision: 6,
  createdAt: instant,
}
test('管理员账号受保护，旧状态冲突必须重新核对后才能再次办理', async ({ page }) => {
  const writes: unknown[] = []
  await visit(page, '/accounts', (route, path) => {
    if (path === '/api/admin/accounts')
      return ok(
        route,
        list([
          { ...account, enabled: writes.length !== 1, revision: 6 + writes.length },
          { ...account, ...admin },
        ]),
      )
    if (path === '/api/admin/accounts/19/status') {
      expect(route.request().method()).toBe('PUT')
      writes.push(route.request().postDataJSON())
      return writes.length === 1 ? fail(route, 409, '账号已被其他人更新') : ok(route, {})
    }
  })
  await expect(page.getByRole('button', { name: '停用', exact: true })).toHaveCount(1)
  await page.getByRole('button', { name: '停用', exact: true }).click()
  await expect(page.getByLabel('处理依据')).toBeFocused()
  await page.getByLabel('处理依据').fill('已核对有效举报')
  await page.getByRole('button', { name: '确认停用' }).click()
  await expect(page.getByRole('alert')).toHaveText('账号已被其他人更新')
  await expect(page.getByRole('button', { name: '确认停用' })).toHaveCount(0)
  await page.getByRole('button', { name: '重新核对账号' }).click()
  await page.getByRole('button', { name: '启用', exact: true }).click()
  await expect(page.getByLabel('处理依据')).toHaveValue('')
  await page.getByLabel('处理依据').fill('已核对申诉，恢复使用')
  await page.getByRole('button', { name: '确认启用' }).click()
  await expect(page.getByRole('status').filter({ hasText: 'account-19' })).toHaveText(
    'account-19 已启用，请重新登录',
  )
  await expect(page.getByRole('button', { name: '停用', exact: true })).toBeVisible()
  expect(writes).toEqual([
    { enabled: false, revision: 6, reason: '已核对有效举报' },
    { enabled: true, revision: 7, reason: '已核对申诉，恢复使用' },
  ])
})

for (const [scenario, next] of [
  ['退出前管理账号已切换，旧菜单不能注销新管理员', tokens(replacement)],
  [
    '同一管理员重新登录时，通知送达前的旧菜单不能退出新会话',
    {
      ...tokens(),
      accessToken: 'mock-next',
      refreshToken: 'next.original',
    },
  ],
] as const) {
  test(scenario, async ({ page }) => {
    let sent = 0
    await visit(page, '/accounts', (route, path) => {
      if (path === '/api/admin/accounts') return ok(route, list([account]))
      if (path === '/api/auth/logout') {
        sent++
        expect(route.request().postDataJSON()).toEqual({ refreshToken: next.refreshToken })
        return ok(route, null)
      }
    })
    const exit = page.getByRole('button', { name: '退出管理端', exact: true })
    await expect(page.locator('.rail-footer')).toContainText(admin.username)
    // 在同一轮事件处理内更改存储并点击，复现 storage 事件抵达前的短暂窗口。
    await exit.evaluate(
      (button, [name, value]) => {
        localStorage.setItem(name, value)
        if (button instanceof HTMLButtonElement) button.click()
      },
      [key, JSON.stringify(next)] as const,
    )
    await expect(page.locator('main > [role="alert"]')).toContainText('登录状态已变化')
    expect(sent).toBe(0)
    expect(await page.evaluate((name) => JSON.parse(localStorage.getItem(name)!), key)).toEqual(next)
    await page.evaluate((name) => window.dispatchEvent(new StorageEvent('storage', { key: name })), key)
    await expect(page.locator('.rail-footer')).toContainText(next.user.username)
    await exit.click()
    await expect(page).toHaveURL('/login')
    expect(sent).toBe(1)
    expect(await page.evaluate((name) => localStorage.getItem(name), key)).toBeNull()
  })
}

test('退出回执晚于另一标签的管理员登录，保留新会话和当前页面', async ({ page, context }) => {
  let release!: () => void
  const gate = new Promise<void>((resolve) => {
    release = resolve
  })
  let sent = 0
  await visit(page, '/accounts', (route, path) => {
    if (path === '/api/admin/accounts') return ok(route, list([account]))
    if (path === '/api/auth/logout') {
      sent++
      expect(route.request().postDataJSON()).toEqual({ refreshToken: tokens().refreshToken })
      return gate.then(() => ok(route, null))
    }
  })
  const sibling = await context.newPage()
  await sibling.goto('/login')
  try {
    await page.getByRole('button', { name: '退出管理端', exact: true }).click()
    await expect.poll(() => sent).toBe(1)
    await sibling.evaluate(
      ([name, value]) => localStorage.setItem(name, value),
      [key, JSON.stringify(tokens(replacement))],
    )
    await expect(page.locator('.rail-footer')).toContainText(replacement.username)
  } finally {
    release()
  }
  await expect(page.locator('main > [role="alert"]')).toContainText('登录状态已变化')
  await expect(page).toHaveURL('/accounts')
  await expect(page.locator('.rail-footer')).toContainText(replacement.username)
  expect(await sibling.evaluate((name) => JSON.parse(localStorage.getItem(name)!).user.id, key)).toBe(
    replacement.id,
  )
  expect(sent).toBe(1)
})

test('在另一标签页切换管理员后不以新账号重放旧审核', async ({ page, context }) => {
  let release!: () => void
  let completed!: () => void
  const gate = new Promise<void>((resolve) => {
    release = resolve
  })
  const done = new Promise<void>((resolve) => {
    completed = resolve
  })
  const credentials: string[] = []
  await visit(page, '/accounts', (route, path) => {
    if (path === '/api/admin/accounts') return ok(route, list([account]))
    if (path === '/api/admin/accounts/19/status') {
      credentials.push(route.request().headers().authorization)
      return gate.then(() => fail(route, 401, '登录失效')).finally(completed)
    }
    if (path === '/api/auth/refresh') {
      credentials.push('unexpected refresh')
      return fail(route, 401, '拒绝')
    }
  })
  await page.getByRole('button', { name: '停用', exact: true }).click()
  await page.getByLabel('处理依据').fill('专项模拟权限检查')
  await page.getByRole('button', { name: '确认停用' }).click()
  await expect.poll(() => credentials.length).toBe(1)
  const sibling = await context.newPage()
  await sibling.goto('/login')
  await sibling.evaluate(
    ([name, value]) => localStorage.setItem(name, value),
    [key, JSON.stringify(tokens(replacement))],
  )
  await expect(page.locator('.rail-footer')).toContainText('operator-b')
  await expect(page.getByRole('dialog')).toHaveCount(0)
  const response = page.waitForResponse((r) => r.url().endsWith('accounts/19/status') && r.status() === 401)
  release()
  await Promise.all([done, response])
  await page.waitForLoadState('networkidle')
  expect(credentials).toEqual(['Bearer mock-a-81'])
  await sibling.evaluate((name) => localStorage.removeItem(name), key)
  await expect(page.getByRole('heading', { name: '享租客管理端登录' })).toBeVisible()
  await expect(page.getByRole('article')).toHaveCount(0)
})

test('改约提议和生效记录均显示北京时间，同时可展开 UTC 原文', async ({ page }) => {
  await page.setViewportSize({ width: 320, height: 844 })
  const pair = '2026-12-22T02:00:00Z → 2026-12-23T06:00:00Z'
  const events = ['RESCHEDULE_REQUEST', 'RESCHEDULE_ACCEPTED', 'SIMULATED_PAY'].map((action, i) => ({
    id: i + 1,
    actorUserId: 38,
    createdAt: instant,
    action,
    subjectType: 'BOOKING',
    subjectId: 4,
    detail: i === 2 ? '模拟交易' : pair + (i === 0 ? '，双方协商时间' : ''),
  }))
  await visit(page, '/service?tab=events', (route, path) => {
    if (path === '/api/admin/operation-events') return ok(route, list(events))
  })
  await expect(page.getByText(/原定 .*10:00 → 提议 .*14:00（北京时间），双方协商时间/)).toBeVisible()
  await expect(page.getByText(/原定 .*10:00 → 改至 .*14:00（北京时间）/)).toBeVisible()
  await expect(page.getByRole('heading', { name: '模拟付款 · 预约 #4' })).toBeVisible()
  const created = page.locator('.record-row time').first()
  await expect(created).toHaveAttribute('datetime', instant)
  await expect(created).toHaveText('2026年3月10日 11:10')
  expect(
    await created.evaluate((el) => {
      const range = document.createRange()
      range.selectNodeContents(el)
      return range.getClientRects().length
    }),
  ).toBe(1)
  await page.getByText('查看原始记录').nth(1).click()
  await expect(page.getByText(pair, { exact: true })).toBeVisible()
})
