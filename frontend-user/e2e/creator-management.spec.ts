import { test, expect, type Page } from '@playwright/test'
import { expectRecordLayout } from './record-layout'
import { readFileSync } from 'node:fs'

const viewer = { id: 42, username: '小林同学', roles: ['TENANT', 'CREATOR'] }
const date = '2026-11-25T06:30:00Z'
const future = (days: number) => new Date(Date.now() + days * 86400000).toISOString()
const photos = ['living-room.jpg', 'bedroom.jpg', 'interior.jpg'].map((file) =>
  readFileSync(`../docs/designs/creator-workspace-assets/${file}`),
)
const property = (index = 0) => ({
  propertyId: 7 + index,
  unitId: 71 + index,
  title: ['阳光花园', '江畔家园', '向阳里', '湖畔公寓', '白鹭湾', '城西小筑'][index % 6]!,
  unitName: index % 2 ? '朝南主卧' : '整套住房',
  district: index % 2 ? '滨江区' : '西湖区',
  rentalMode: index % 2 ? 'ROOM' : 'WHOLE',
  area: index % 2 ? 22 : 68,
  monthlyRentFen: 320000,
  photoFileId: 11 + (index % 3),
  ownerName: ['林间的房东', '周先生', '陈女士'][index % 3]!,
  available: true,
})
async function fixture(
  page: Page,
  options: { many?: boolean; failContent?: boolean; failOffer?: boolean; longTitle?: boolean } = {},
) {
  await page.addInitScript(
    (person) =>
      localStorage.setItem(
        'enjoy-rent.tokens',
        JSON.stringify({ accessToken: 'fixture', refreshToken: 'fixture-refresh', user: person }),
      ),
    viewer,
  )
  await page.routeWebSocket('**/ws/**', (socket) => socket.close())
  const errors: string[] = []
  page.on('pageerror', (e) => errors.push(e.message))
  const managedProperty = (index: number) => {
    const item = property(index)
    if (options.longTitle && index === 0) item.title = '云栖南苑 · 带生活阳台的三居'
    if (options.longTitle && index === 1) item.title = '望竹公馆 · 厨房独立的一居'
    if (options.longTitle && index === 2) {
      item.title = '向阳里沿街住宅'.repeat(10)
      item.unitName = '朝南主卧'.repeat(10)
    }
    return item
  }
  let rows = Array.from({ length: options.many ? 18 : 6 }, (_, i) => ({
    post: {
      id: 50 + i,
      authorUserId: 42,
      title: [
        '住进阳光里｜西湖区这间小家，刚刚好',
        '通勤 20 分钟，留一点时间给生活',
        '关于城西的这间小屋，我想多说几句',
        '周末看房手记：明亮客厅与一整面书架',
        '在地铁沿线，找到一个安心落脚的地方',
        '租来的房间，也可以是喜欢的样子',
      ][i % 6]!,
      body: '把真实的租住体验写给你看。记录阳光与生活。',
      photoFileIds: i % 3 === 2 ? [] : [11 + (i % 3)],
      cooperationId: i === 5 ? null : 3 + i,
      propertyId: i === 5 ? null : 7 + i,
      unitId: i === 5 ? null : 71 + i,
      cardActive: ![1, 2, 3, 4, 5].includes(i),
      status: i === 4 ? 'HIDDEN' : 'PUBLIC',
      version: 3,
      createdAt: date,
    },
    property:
      i === 5
        ? null
        : {
            ...managedProperty(i),
            available: ![1, 3, 4].includes(i),
            // Row 3 represents an older server response without a reason.
            unavailableReason: i === 1 ? 'RENTED' : i === 4 ? 'NOT_LISTED' : undefined,
          },
    authorizationStatus: i === 2 ? 'EXPIRED' : i === 4 ? 'REVOKED' : 'ACTIVE',
    imageSource: i % 3 === 2 ? 'TEXT' : i % 2 === 0 ? 'POST' : 'PROPERTY',
    likeCount: 128 - i * 12,
    favoriteCount: 36 - i * 3,
    commentCount: 12 - i,
  }))
  let coops = Array.from({ length: 6 }, (_, i) => ({
    property: managedProperty(i),
    publishable: i < 3,
    cooperation: {
      id: 3 + i,
      unitId: 71 + i,
      ownerUserId: 90,
      creatorUserId: 42,
      arrivalFen: i === 1 ? 3000 : 2000,
      arrivalFeeFen: i === 1 ? 18 : 12,
      arrivalNetFen: i === 1 ? 2982 : 1988,
      dealFen: i === 1 ? 150000 : 100000,
      dealFeeFen: i === 1 ? 900 : 600,
      dealNetFen: i === 1 ? 149100 : 99400,
      status: i < 3 ? 'ACTIVE' : i < 5 ? 'PENDING' : 'EXPIRED',
      expiresAt: future(i === 0 ? 2 : i === 5 ? -2 : 30),
      reason: '',
      version: 2,
    },
  }))
  let rewards = [100000, 2000, 2000, 2000, 26000, 100000, 2000].map((gross, i) => ({
    id: 3041 - i,
    bookingId: 901 - i,
    intentId: i === 0 ? 701 : null,
    kind: [0, 4, 5].includes(i) ? 'DEAL_REWARD' : 'ARRIVAL_REWARD',
    grossFen: gross,
    feeFen: Math.round(gross * 0.006),
    netFen: gross - Math.round(gross * 0.006),
    status: i < 2 ? 'WAITING' : i === 2 ? 'DISPUTED' : i === 6 ? 'REVERSED' : 'SETTLED',
    eligibleAt: future(2),
    settledAt: i >= 3 ? date : null,
    reversedAt: i === 6 ? date : null,
    reason: i === 2 ? '双方对到场条件存在异议，等待核查' : '',
    reversalReason: i === 6 ? '经独立核查，整笔奖励冲正' : null,
    propertyTitle: property(i).title + ' · ' + property(i).unitName,
    propertyId: 7 + i,
    unitId: 71 + i,
  }))
  const ledger = [1988, 25844, -1988, 1988, 99400].map((delta, i) => ({
    id: 1068 - i,
    kind: delta < 0 ? 'REVERSAL' : 'REWARD_NET',
    businessType: i % 2 ? 'DEAL_REWARD' : 'ARRIVAL_REWARD',
    businessKey: `${delta < 0 ? 'REVERSE' : 'REWARD'}_${i === 2 || i === 3 ? 3035 : 3038 - i}_NET`,
    amountFen: Math.abs(delta),
    availableAfter: [127232, 125244, 99400, 101388, 99400][i]!,
    frozenAfter: 0,
    note: delta < 0 ? '独立核查后整笔冲正' : '创作者净奖励结算',
    createdAt: date,
    entries: [
      { bucket: 'AVAILABLE', deltaFen: delta, balanceAfter: [127232, 125244, 99400, 101388, 99400][i]! },
    ],
  }))
  const calls: { path: string; method: string; query: URLSearchParams; body: any }[] = []
  await page.route('**/api/**', async (route) => {
    const req = route.request(),
      u = new URL(req.url()),
      path = u.pathname,
      method = req.method(),
      q = u.searchParams
    const body = req.postData() && req.headers()['content-type']?.includes('json') ? req.postDataJSON() : null
    calls.push({ path, method, query: q, body })
    const send = (data: unknown, status = 200) =>
      route.fulfill({
        status,
        json: {
          code: status === 200 ? 0 : 50301,
          message: status === 200 ? '成功' : '服务暂不可用，请重试',
          data,
        },
      })
    const paged = (items: unknown[]) => {
      const page = Number(q.get('page') || 1),
        size = Number(q.get('size') || 8)
      return { items: items.slice((page - 1) * size, page * size), page, size, total: items.length }
    }
    const counts = (items: { status: string }[]) =>
      items.reduce<Record<string, number>>(
        (sum, item) => ({ ...sum, all: (sum.all || 0) + 1, [item.status]: (sum[item.status] || 0) + 1 }),
        { all: 0 },
      )
    if (path === '/api/me') return send(viewer)
    if (path === '/api/profile') return send({ displayName: viewer.username })
    if (path === '/api/me/unread-counts') return send({ notifications: 0, messages: 0 })
    if (/^\/api\/files\/\d+\/content$/.test(path))
      return route.fulfill({
        contentType: 'image/jpeg',
        body: photos[(Number(path.split('/')[3]) - 11) % 3]!,
      })
    if (path === '/api/creator/content') {
      if (options.failContent) {
        options.failContent = false
        return send(null, 503)
      }
      const filtered = rows.filter(
        (item) =>
          (q.get('kind') === 'all' ||
            (q.get('kind') === 'normal' ? !item.post.cooperationId : item.post.cooperationId)) &&
          item.post.title.includes(q.get('keyword') || ''),
      )
      return send({
        counts: counts(filtered.map((x) => x.post)),
        posts: paged(filtered.filter((x) => q.get('status') === 'all' || x.post.status === q.get('status'))),
      })
    }
    if (/\/api\/posts\/\d+\/hide/.test(path)) {
      rows = rows.map((item) =>
        item.post.id === Number(path.split('/')[3])
          ? { ...item, post: { ...item.post, status: 'HIDDEN' } }
          : item,
      )
      return send(null)
    }
    if (path === '/api/creator/cooperations') {
      const all = coops.filter((x) =>
          (x.property.title + x.property.ownerName).includes(q.get('keyword') || ''),
        ),
        total = counts(all.map((x) => x.cooperation))
      const filtered = all.filter(
        (x, i) =>
          q.get('status') === 'all' ||
          (q.get('status') === 'expiring'
            ? i === 0
            : q.get('status') === 'ended'
              ? !['PENDING', 'ACTIVE'].includes(x.cooperation.status)
              : x.cooperation.status === q.get('status')),
      )
      return send({
        counts: {
          ...total,
          ended: all.filter((x) => !['PENDING', 'ACTIVE'].includes(x.cooperation.status)).length,
        },
        expiringCount: 1,
        cooperations: paged(filtered),
      })
    }
    if (path === '/api/creator/units/71') return send(property())
    if (path.startsWith('/api/creator/units/')) return send(null, 404)
    if (path === '/api/cooperations' && method === 'POST') {
      if (options.failOffer) {
        options.failOffer = false
        return send(null, 503)
      }
      return send({ id: 123 })
    }
    if (path === '/api/cooperations') return send(paged(coops.map((x) => x.cooperation)))
    if (path.endsWith('/revoke')) {
      coops = coops.map((x) =>
        x.cooperation.id === Number(path.split('/')[3])
          ? { ...x, publishable: false, cooperation: { ...x.cooperation, status: 'REVOKED' } }
          : x,
      )
      return send(null)
    }
    if (path === '/api/creator/rewards') {
      const filtered = rewards.filter(
        (x) =>
          (q.get('kind') === 'all' || x.kind === q.get('kind')) &&
          (x.propertyTitle + x.id + x.bookingId).includes(q.get('keyword') || ''),
      )
      const net = (status: string) =>
        rewards.filter((x) => x.status === status).reduce((sum, x) => sum + x.netFen, 0)
      return send({
        summary: {
          settledNetFen: net('SETTLED'),
          waitingNetFen: net('WAITING'),
          disputedNetFen: net('DISPUTED'),
        },
        counts: counts(filtered),
        rewards: paged(filtered.filter((x) => q.get('status') === 'all' || x.status === q.get('status'))),
      })
    }
    if (/^\/api\/creator\/rewards\/\d+$/.test(path))
      return send(rewards.find((x) => x.id === Number(path.split('/')[4])))
    if (path.endsWith('/dispute')) {
      rewards = rewards.map((x) =>
        x.id === Number(path.split('/')[3]) ? { ...x, status: 'DISPUTED', reason: body.reason } : x,
      )
      return send(null)
    }
    if (path === '/api/wallet')
      return send({ accountId: 88, currency: 'CNY', availableFen: 127232, frozenFen: 0, version: 4 })
    if (path === '/api/wallet/transactions')
      return send(
        paged(ledger.filter((x) => (String(x.id) + x.businessKey).includes(q.get('keyword') || ''))),
      )
    if (path === '/api/wallet/reservations') return send(paged([]))
    return send(null)
  })
  return { calls, errors }
}

test('内容管理显示三种封面，授权与发布状态分离，并保留普通帖、下架入口', async ({ page }) => {
  const state = await fixture(page)
  await page.setViewportSize({ width: 1600, height: 1040 })
  await page.goto('/creator/posts')
  await expect(page.locator('.cm-content-table tbody tr')).toHaveCount(5)
  await expect(page.getByText('合作已到期', { exact: true })).toBeVisible()
  await expect(page.locator('.cm-cover-label')).toContainText(['帖子图', '房源图', '房源图', '帖子图'])
  await page.screenshot({ path: test.info().outputPath('creator-content-a-implemented.png') })
  await page.getByRole('button', { name: '下架', exact: true }).first().click()
  await page.getByRole('button', { name: '确认下架', exact: true }).click()
  await expect(page.getByRole('status')).toContainText('帖子已下架')
  expect(state.calls.find((x) => x.path.endsWith('/hide'))?.body.version).toBe(3)
  await page.getByLabel('内容类型', { exact: true }).selectOption('normal')
  await expect(page.locator('.cm-content-table tbody tr')).toHaveCount(1)
  await expect(page.getByText('普通生活分享')).toBeVisible()
  expect(state.errors).toEqual([])
})

test('内容列表失败可重试，筛选重置分页', async ({ page }) => {
  const state = await fixture(page, { many: true, failContent: true })
  await page.goto('/creator/posts')
  await expect(page.getByRole('alert')).toContainText('服务暂不可用')
  await page.getByRole('button', { name: '重新加载内容' }).click()
  await expect(page.locator('.cm-content-table tbody tr')).toHaveCount(8)
  await page.getByRole('button', { name: '下一页', exact: true }).click()
  await expect(page.locator('.cm-pagination')).toContainText('第 2 / 3 页')
  await page.getByLabel('内容类型', { exact: true }).selectOption('normal')
  await expect(page.locator('.cm-pagination')).toContainText('第 1 /')
  expect(state.calls.filter(x => x.path === '/api/creator/content').at(-1)?.query.has('keyword')).toBe(false)
  expect(state.errors).toEqual([])
})

test('房源小标签按返回原因显示，旧响应、帖子状态与授权分别处理', async ({ page }) => {
  await fixture(page)
  await page.goto('/creator/posts')
  await page.getByLabel('内容类型', { exact: true }).selectOption('all')
  const rows = page.locator('.cm-content-table tbody tr')
  await expect(rows).toHaveCount(6)
  await expect(rows.nth(0).locator('.cm-unit-status')).toHaveCount(0)
  await expect(rows.nth(1)).toContainText('已出租')
  await expect(rows.nth(1)).toContainText('授权有效')
  await expect(rows.nth(2)).toContainText('合作已到期')
  await expect(rows.nth(2).locator('.cm-unit-status')).toHaveCount(0)
  await expect(rows.nth(3).locator('.cm-unit-status')).toHaveText('暂不可用')
  await expect(rows.nth(4)).toContainText('合作已撤销')
  await expect(rows.nth(4).locator('.cm-unit-status')).toHaveText('暂不可用')
  await expect(rows.nth(5).locator('.cm-unit-status')).toHaveCount(0)
  await expect(page.locator('tr.cm-unit-unavailable')).toHaveCount(3)
})

test('合作房源清单提供寻找入口，到期筛选与发布仍绑定原授权', async ({ page }) => {
  const state = await fixture(page)
  await page.setViewportSize({ width: 1600, height: 1040 })
  await page.goto('/creator/cooperations')
  await expect(page.getByRole('heading', { name: '合作房源', exact: true })).toBeVisible()
  await expect(page.locator('.cm-cooperation-table tbody tr')).toHaveCount(6)
  await expect(page.getByRole('main').getByRole('link', { name: '寻找合作', exact: true })).toHaveAttribute(
    'href',
    '/creator/discover',
  )
  await page.screenshot({
    path: test.info().outputPath('enjoy-rent-creator-cooperation-properties-a-implemented.png'),
  })
  await page.getByRole('button', { name: '查看即将到期' }).click()
  await expect(page.locator('.cm-cooperation-table tbody tr')).toHaveCount(1)
  await page.locator('.cm-cooperation-table').getByRole('link', { name: '发布推广帖' }).click()
  await expect(page.getByLabel('关联推广房源', { exact: true })).toHaveValue('3')
  expect(state.errors).toEqual([])
})

test('合作详情可撤销，失效合作无发布入口，抽屉支持 Escape 和焦点恢复', async ({ page }) => {
  await fixture(page)
  await page.goto('/creator/cooperations')
  await page.getByRole('button', { name: /^已结束/ }).click()
  await expect(page.locator('.cm-cooperation-table').getByRole('link', { name: '发布推广帖' })).toHaveCount(0)
  await page.getByRole('button', { name: '查看详情' }).click()
  await page.keyboard.press('Escape')
  await expect(page.getByRole('button', { name: '查看详情' })).toBeFocused()
  await page.getByRole('button', { name: /^生效中/ }).click()
  await page.getByRole('button', { name: '查看详情' }).first().click()
  await page.getByRole('button', { name: '撤销合作', exact: true }).click()
  await page.getByRole('button', { name: '确认撤销合作' }).click()
  await expect(page.getByRole('status')).toContainText('合作已撤销')
})

test('收益汇总、净额、冲正与详情异议操作', async ({ page }) => {
  const state = await fixture(page)
  await page.setViewportSize({ width: 1600, height: 1040 })
  await page.goto('/creator/rewards')
  await expect(page.locator('.cm-summary-value')).toHaveText(['¥1,272.32', '¥1,013.88', '¥19.88'])
  await page.screenshot({ path: test.info().outputPath('creator-rewards-a-implemented.png') })
  await page.getByRole('button', { name: '详情', exact: true }).first().click()
  const drawer = page.getByRole('dialog', { name: '收益详情', exact: true })
  await expect(drawer).toContainText('994.00')
  await page.screenshot({ path: test.info().outputPath('creator-reward-detail-a-implemented.png') })
  await drawer.getByRole('button', { name: '提出异议' }).click()
  await drawer.getByLabel('异议依据').fill('到场核实记录与实际情况不一致，请核查。')
  await drawer.getByRole('button', { name: '提交异议，暂停结算' }).click()
  await expect(drawer).toContainText('争议核查中')
  await page.keyboard.press('Escape')
  await page.getByRole('button', { name: /^已冲正/ }).click()
  await expect(page.locator('.cm-rewards-table tbody tr')).toHaveCount(1)
  await page.getByRole('button', { name: '详情', exact: true }).click()
  await expect(drawer).toContainText('原结算记录保留')
  await expect(drawer.getByRole('button', { name: '提出异议' })).toHaveCount(0)
  expect(state.calls.some((x) => x.path.endsWith('/dispute') && x.body.reason.length >= 10)).toBe(true)
  expect(state.errors).toEqual([])
})

test('钱包按本人分录显示正负变化与操作后余额，支持业务预留及奖励跳转', async ({ page }) => {
  const state = await fixture(page)
  await page.setViewportSize({ width: 1600, height: 1040 })
  await page.goto('/creator/wallet')
  await expect(page.locator('.cm-balance-number')).toHaveText('¥1,272.32')
  await expect(page.locator('.cm-wallet-table tbody tr')).toHaveCount(5)
  await expect(page.locator('.cm-wallet-table .cm-red')).toHaveText('−19.88')
  await page.screenshot({ path: test.info().outputPath('creator-wallet-a-implemented.png') })
  await page.getByRole('button', { name: '业务预留', exact: true }).click()
  await expect(page.getByRole('heading', { name: '暂无业务预留' })).toBeVisible()
  await page.getByRole('button', { name: '资金流水', exact: true }).click()
  await expect(page.locator('.cm-wallet-table tbody tr')).toHaveCount(5)
  await page.locator('.cm-wallet-table tbody tr').filter({ has: page.locator('.cm-red') }).getByRole('button', { name: '详情' }).click()
  await expect(page.getByRole('dialog')).toContainText('原结算记录保留')
  await page.getByRole('link', { name: '查看关联奖励' }).click()
  await expect(page.getByRole('dialog', { name: '收益详情', exact: true })).toBeVisible()
  expect(state.calls.filter((x) => x.method !== 'GET')).toHaveLength(0)
  expect(state.errors).toEqual([])
})

for (const path of ['posts', 'cooperations', 'rewards', 'wallet']) {
  test(`窄屏记录的正文、时间与操作不需横向滚动 ${path}`, async ({ page }) => {
    const state = await fixture(page, { longTitle: true })
    await page.goto(`/creator/${path}`)
    await expect(page.locator('.cm-sheet')).toHaveAttribute('aria-busy', 'false')
    const wrapper = page.locator('.cm-table-wrap')
    await expect(wrapper.locator('tbody tr').first()).toBeVisible()
    for (const width of [320, 390, 700, 710, 768, 1024]) {
      await page.setViewportSize({ width, height: 844 })
      const result = await wrapper.evaluate((section) => {
        const box = section.getBoundingClientRect()
        const cells = section.querySelectorAll(
          'tbody td, .cm-post-copy h3, .cm-cell-title, .cm-cell-sub, tbody button, tbody a',
        )
        const clipped = [...cells].filter((cell) => {
          const rect = cell.getBoundingClientRect()
          if (!rect.width || !rect.height) return false
          return (
            rect.left < box.left - 1 ||
            rect.right > box.right + 1 ||
            cell.scrollWidth > cell.clientWidth + 1 ||
            cell.scrollHeight > cell.clientHeight + 1
          )
        })
        // 独占一行的操作区应按按钮自然高度排列，不能继承桌面表格整行的高度。
        const stretched = [...section.querySelectorAll('tbody td:last-child:not([data-label])')].some(
          (cell) =>
            cell.firstElementChild &&
            cell.getBoundingClientRect().height > cell.firstElementChild.getBoundingClientRect().height + 12,
        )
        return {
          scroll: Math.max(0, section.scrollWidth - section.clientWidth),
          clipped: [...new Set(clipped.map((el) => el.className || el.tagName))],
          stretched,
        }
      })
      expect.soft(result, path + ' ' + width).toEqual({ scroll: 0, clipped: [], stretched: false })
      if (path === 'posts' || path === 'cooperations') {
        const titleLines = await wrapper.locator('tbody .cm-cell-title').evaluateAll((titles) =>
          titles.slice(0, 3).map((el, i) => {
            // 最后一个文本节点可以独立包含房间名，也可以同时包含房源标题。
            const walker = document.createTreeWalker(el, NodeFilter.SHOW_TEXT)
            let node: Node | null
            while ((node = walker.nextNode())) {
              const value = node.textContent || ''
              const start = value.lastIndexOf('·')
              if (start < 0 || !/·\s*(整套住房|朝南主卧)/.test(value)) continue
              const range = document.createRange()
              range.setStart(node, start)
              range.setEnd(node, i === 2 ? start + 3 : value.trimEnd().length)
              return range.getClientRects().length
            }
            return 0
          }),
        )
        expect.soft(titleLines, '短房间名及长房间名首字应与分隔点同行 ' + path + ' ' + width).toEqual([1, 1, 1])
      }
      if (width === 320 || width === 390) {
        await wrapper
          .locator('tbody tr')
          .first()
          .screenshot({
            path: test.info().outputPath(path + '-' + width + '.png'),
            animations: 'disabled',
          })
      }
    }
    expect(state.errors).toEqual([])
  })
}

test('桌面内容和合作记录显示完整的帖子、房源与房间名', async ({ page }) => {
  const state = await fixture(page, { longTitle: true })
  for (const path of ['posts', 'cooperations']) {
    await page.goto('/creator/' + path)
    const wrapper = page.locator('.cm-table-wrap')
    await expect(wrapper.locator('tbody tr').first()).toBeVisible()
    await expect(wrapper).toContainText('朝南主卧'.repeat(10))
    for (const width of [1151, 1280, 1440]) {
      await page.setViewportSize({ width, height: 960 })
      await expectRecordLayout(wrapper, '.cm-cell-title, .cm-post-copy h3', '桌面记录 ' + path + ' ' + width)
    }
  }
  expect(state.errors).toEqual([])
})

test('四页在 1280 与 1440 电脑宽度无横向溢出，固定导航不随主体滚动', async ({ page }) => {
  const state = await fixture(page)
  for (const width of [1280, 1440]) {
    await page.setViewportSize({ width, height: 960 })
    for (const path of ['posts', 'cooperations', 'rewards', 'wallet']) {
      await page.goto(`/creator/${path}`)
      await expect(page.locator('.cm-sheet')).toHaveAttribute('aria-busy', 'false')
      const box = await page.locator('.cw-sidebar').boundingBox()
      await page.locator('.cw-main').evaluate((el) => (el.scrollTop = 300))
      expect((await page.locator('.cw-sidebar').boundingBox())?.y).toBe(box?.y)
      expect(await page.locator('.cw-main').evaluate((el) => el.scrollWidth <= el.clientWidth + 1)).toBe(true)
    }
  }
  expect(state.errors).toEqual([])
})

test('钱包包含房东支付流水时，不提供其他创作者的收益详情入口', async ({ page }) => {
  await fixture(page)
  await page.route('**/api/wallet/transactions?*', (route) =>
    route.fulfill({
      json: {
        code: 0,
        message: '成功',
        data: {
          items: [
            {
              id: 1,
              kind: 'REWARD_NET',
              businessType: 'ARRIVAL_REWARD',
              businessKey: 'REWARD_888_NET',
              amountFen: 1988,
              availableAfter: 10000,
              frozenAfter: 0,
              note: '支付推广奖励',
              createdAt: date,
              entries: [{ bucket: 'FROZEN', deltaFen: -1988, balanceAfter: 0 }],
            },
          ],
          page: 1,
          size: 8,
          total: 1,
        },
      },
    }),
  )
  await page.goto('/creator/wallet')
  await page.getByRole('button', { name: '详情', exact: true }).click()
  await expect(page.getByRole('dialog')).toContainText('冻结余额变动')
  await expect(page.getByRole('link', { name: '查看关联奖励' })).toHaveCount(0)
})

test('从后续合作页进入发布时，自动找到目标授权且不错误选择其他房源', async ({ page }) => {
  await fixture(page)
  const queried: number[] = []
  await page.route('**/api/cooperations?*', (route) => {
    const number = Number(new URL(route.request().url()).searchParams.get('page'))
    queried.push(number)
    const items = Array.from({ length: number === 1 ? 50 : 1 }, (_, i) => ({
      id: number === 1 ? 100 + i : 3,
      creatorUserId: 42,
      ownerUserId: 90,
      unitId: number === 1 ? 200 + i : 71,
      status: 'ACTIVE',
      expiresAt: future(30),
    }))
    return route.fulfill({
      json: { code: 0, message: '成功', data: { items, page: number, size: 50, total: 51 } },
    })
  })
  await page.goto('/creator/publish?cooperationId=3')
  await expect(page.getByLabel('关联推广房源', { exact: true })).toHaveValue('3')
  expect(queried).toEqual([1, 2])
})

test('工作台旧链接在桌面和窄屏只应用结构化条件', async ({ page }) => {
  const state = await fixture(page)
  for (const width of [1440, 390]) {
    await page.setViewportSize({width,height:900})
    for (const path of ['posts','cooperations','rewards','wallet']) {
      await page.goto(`/creator/${path}?q=旧词&keyword=旧词`)
      await expect(page.locator('.cm-sheet')).toHaveAttribute('aria-busy','false')
      await expect(page.locator('[role="search"], input[type="search"]')).toHaveCount(0)
      expect(new URL(page.url()).pathname).toBe('/creator/'+path)
    }
    await page.goto('/creator/posts')
    await page.getByLabel('内容类型',{exact:true}).selectOption('normal')
    await expect.poll(() => state.calls.filter(x=>x.path.endsWith('/content')).at(-1)?.query.get('kind')).toBe('normal')
  }
  expect(state.calls.every(x=>!x.query.has('q') && !x.query.has('keyword'))).toBe(true)
})

// 明确控制写入与列表刷新的先后，避免依赖网速决定 Esc 是否生效。
function delayResponse() {
  let release!: () => void
  const pending = new Promise<void>((resolve) => {
    release = resolve
  })
  return { pending, release }
}

async function openRewardDispute(page: Page) {
  const state = await fixture(page)
  await page.goto('/creator/rewards')
  await page.getByRole('button', { name: '详情', exact: true }).first().click()
  const drawer = page.getByRole('dialog', { name: '收益详情', exact: true })
  await drawer.getByRole('button', { name: '提出异议' }).click()
  const reason = drawer.getByLabel('异议依据')
  await reason.fill('到场核实记录与实际情况不一致，请核查。')
  const submit = drawer.getByRole('button', { name: '提交异议，暂停结算' })
  const requests = () => state.calls.filter((x) => x.path.endsWith('/dispute'))
  return { drawer, submit, requests, state, reason }
}

test('收益异议确认后无需等待列表即可退出，旧刷新不能覆盖冲正筛选', async ({ page }) => {
  const { drawer, submit, requests, state } = await openRewardDispute(page)
  const refresh = delayResponse()
  const list = page.locator('.cm-rewards-table tbody tr')
  let waiting = false
  await page.route('**/api/creator/rewards?*', async (route) => {
    if (new URL(route.request().url()).searchParams.get('status') === 'all') {
      waiting = true
      await refresh.pending
    }
    await route.fallback()
  })
  try {
    await submit.click()
    await expect(drawer).toContainText('争议核查中')
    await expect.poll(() => waiting).toBe(true)
    await page.keyboard.press('Escape')
    await expect(drawer, '刷新未返回时 Esc 必须关闭已确认的详情').toBeHidden()
    await page.getByRole('button', { name: /^已冲正/ }).click()
    await expect(list).toHaveCount(1)
    await expect(list.first()).toContainText('已冲正')
    const oldResponse = page.waitForResponse((response) => {
      const url = new URL(response.url())
      return url.pathname === '/api/creator/rewards' && url.searchParams.get('status') === 'all'
    })
    refresh.release()
    const response = await oldResponse
    expect(response.ok()).toBe(true)
    expect(await response.finished()).toBeNull()
    await page.evaluate(
      () =>
        new Promise<void>((resolve) => requestAnimationFrame(() => requestAnimationFrame(() => resolve()))),
    )
  } finally {
    refresh.release()
  }
  await expect.poll(() => state.calls.filter((x) => x.path === '/api/creator/rewards').length).toBe(3)
  await expect(page.getByRole('button', { name: /^已冲正/ })).toHaveAttribute('aria-pressed', 'true')
  await expect(list).toHaveCount(1)
  await list.getByRole('button', { name: '详情', exact: true }).click()
  await expect(drawer).toContainText('原结算记录保留')
  await expect(drawer.getByRole('button', { name: '提出异议' })).toHaveCount(0)
  expect(requests()).toHaveLength(1)
  expect(state.errors).toEqual([])
})

test('收益异议确认后刷新失败，重试只读列表且不能使用旧记录重复提交', async ({ page }) => {
  const { drawer, submit, requests, state } = await openRewardDispute(page)
  await page.route(
    '**/api/creator/rewards?*',
    (route) => route.fulfill({ status: 503, json: { code: 50301, message: '收益刷新失败', data: null } }),
    { times: 1 },
  )
  await submit.click()
  await expect(drawer).toContainText('争议核查中')
  await drawer.getByRole('button', { name: '关闭抽屉' }).click()
  await expect(page.getByRole('status')).toContainText('异议已提交')
  await expect(page.getByRole('alert')).toContainText('收益刷新失败')
  const rows = page.locator('.cm-rewards-table tbody tr')
  await expect(rows, '刷新失败不能重新打开过期的异议期明细').toHaveCount(0)
  await expect(page.locator('.cm-summary-value')).toHaveCount(0)
  await page.getByRole('button', { name: '重新加载收益' }).click()
  await expect(rows.first()).toContainText('争议中')
  await expect(page.locator('.cm-summary-value')).toHaveText(['¥1,272.32', '¥19.88', '¥1,013.88'])
  await rows.first().getByRole('button', { name: '详情', exact: true }).click()
  await expect(drawer).toContainText('争议核查中')
  await expect(drawer.getByRole('button', { name: '提出异议' })).toHaveCount(0)
  expect(requests()).toHaveLength(1)
  expect(state.errors).toEqual([])
})

test('收益异议写入未确认时阻止退出，写入失败保留依据并可重试', async ({ page }) => {
  const { drawer, submit, requests, state, reason } = await openRewardDispute(page)
  const pending = delayResponse()
  const close = drawer.getByRole('button', { name: '关闭抽屉' })
  const evidence = await reason.inputValue()
  let attempts = 0
  await page.route('**/api/rewards/*/dispute', async (route) => {
    if (++attempts > 1) return route.fallback()
    await pending.pending
    await route.fulfill({ status: 503, json: { code: 50301, message: '异议提交失败', data: null } })
  })
  try {
    await submit.click()
    await expect.poll(() => attempts).toBe(1)
    await expect(close).toBeDisabled()
    await expect(drawer.getByRole('button', { name: '提交中…' })).toBeDisabled()
    await page.keyboard.press('Escape')
    await expect(drawer).toBeVisible()
    await expect(reason).toBeDisabled()
  } finally {
    pending.release()
  }
  await expect(drawer.getByRole('alert')).toContainText('异议提交失败')
  await expect(reason).toHaveValue(evidence)
  await expect(close).toBeEnabled()
  await submit.click()
  await expect(drawer).toContainText('争议核查中')
  await close.click()
  await expect(drawer).toBeHidden()
  await expect(page.locator('.cm-rewards-table tbody tr').first()).toContainText('争议中')
  expect(attempts).toBe(2)
  expect(requests()).toHaveLength(1)
  expect(requests()[0]?.body.reason).toBe(evidence)
  expect(state.errors).toEqual([])
})

test('收益异议保留超长原文，修改为 500 字后只发送一次', async ({ page }) => {
  const { drawer, submit, requests, state, reason } = await openRewardDispute(page)
  const evidence = '到场记录与事实不符。'.repeat(50)
  expect(evidence).toHaveLength(500)
  await reason.fill(evidence + '续')
  await expect(reason).toHaveValue(evidence + '续')
  await expect(submit, '501 字异议依据不应允许提交').toBeDisabled()
  await expect(reason).toHaveAttribute('aria-invalid', 'true')
  await expect(drawer.getByRole('alert')).toContainText('请删减 1 字')
  await drawer.locator('#reward-dispute').dispatchEvent('submit')
  await reason.fill('  依据太短  ')
  await expect(submit).toBeDisabled()
  await reason.fill('到场记录与事实不符。')
  await expect(submit).toBeEnabled()
  expect(requests()).toHaveLength(0)
  await reason.fill(evidence)
  await expect(drawer.getByRole('alert')).toHaveCount(0)
  await expect(reason).toHaveAttribute('aria-invalid', 'false')
  await submit.click()
  await expect(drawer).toContainText('争议核查中')
  expect(requests()).toHaveLength(1)
  expect(requests()[0]?.body.reason).toBe(evidence)
  expect(state.errors).toEqual([])
})
