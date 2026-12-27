import { test, expect, type Page } from '@playwright/test'
import { mockConversationSocket } from './conversation-fixture'

const tenant = { id: 113, username: 'reward_tenant', roles: ['TENANT', 'OWNER', 'CREATOR'] }
const source = {
  creatorUserId: 420,
  touchId: 1,
  postId: 23,
  cooperationId: 81,
  arrivalFen: 2000,
  dealFen: 100000,
  feePerMille: 6,
  rulesVersion: 'fixture',
}
const arrival = {
  id: 610,
  propertyId: 83,
  unitId: 159,
  tenantUserId: tenant.id,
  ownerUserId: 210,
  community: '水岸花园',
  title: '河畔两居',
  unitName: '南卧室',
  city: '上海市',
  district: '徐汇区',
  address: '虚构测试地址',
  startsAt: '2026-12-03T06:00:00Z',
  arrivedAt: '2026-12-03T06:01:00Z',
  createdAt: '2026-12-01T10:00:00Z',
  depositFen: 5000,
  paymentStatus: 'PAID',
  status: 'ARRIVED',
  version: 4,
  source,
}
const metadata = {
  bookingId: arrival.id,
  status: 'WAITING',
  reversed: false,
  eligibleAt: '2026-12-05T06:01:00Z',
}
const open = (page: Page) => page.getByRole('button', { name: '查看推荐奖励' })
const modal = (page: Page) => page.getByRole('dialog', { name: '本次预约的推荐奖励' })
const why = '实际带看与记录显示的推广来源不一致，请平台核查。'

async function setup(page: Page, scenario = 'ok', dark = false) {
  const errors: string[] = []
  page.on('pageerror', (e) => errors.push(e.message))
  await page.clock.setFixedTime(new Date('2026-12-03T06:20:00Z'))
  await mockConversationSocket(page, tenant.id)
  await page.addInitScript(
    ({ who, theme }) => {
      localStorage.setItem('enjoy-rent.theme', theme)
      localStorage.setItem(
        'enjoy-rent.tokens',
        JSON.stringify({
          user: who,
          accessToken: 'fixture-access',
          refreshToken: 'fixture-refresh',
        }),
      )
    },
    { who: tenant, theme: dark ? 'dark' : 'light' },
  )
  const records = [
    { ...metadata, id: 710, kind: 'ARRIVAL_REWARD', version: 2 },
    { ...metadata, id: 711, kind: 'DEAL_REWARD', version: 4 },
  ]
  const calls: { path: string; body: unknown }[] = []
  const reads: string[] = []
  const selected = { ...arrival, source: scenario === 'natural' ? null : source }
  if (scenario === 'other') selected.tenantUserId = 777
  await page.route('**/api/**', async (route) => {
    const request = route.request()
    const path = new URL(request.url()).pathname
    const send = (data: unknown, status = 200, message = '成功') =>
      route.fulfill({
        status,
        json: { code: status === 200 ? 0 : status, message, data },
      })
    if (request.method() !== 'GET') calls.push({ path, body: request.postDataJSON() })
    if (path === '/api/me')
      return send(request.headers().authorization === 'Bearer next-access' ? { ...tenant, id: 114 } : tenant)
    if (path === '/api/me/unread-counts') return send({ notifications: 0, messages: 0 })
    if (path === '/api/me/support-cases') return send({ items: [], size: 8, total: 0, page: 1 })
    if (path === '/api/wallet/top-up-options') return send({ enabled: true, packages: [] })
    if (path === '/api/bookings/610') return send(selected)
    if (path === '/api/bookings/calendar') return send([selected])
    if (path === '/api/bookings/610/rewards') {
      reads.push(path)
      if (scenario === 'lost' && reads.length === 2) return route.abort('connectionreset')
      if (scenario === 'mismatch') return send([{ ...records[0], bookingId: 123 }])
      if (scenario === 'closed')
        return send([
          { ...records[0], status: 'SETTLED', reversed: true },
          { ...records[1], status: 'REJECTED' },
        ])
      return send(records)
    }
    if (path === '/api/rewards/711/dispute' && request.method() === 'POST') {
      records[1].version++
      if (scenario === 'conflict') {
        records[1].status = 'SETTLED'
        return send(null, 409, '已结算，请提交投诉')
      }
      records[1].status = 'DISPUTED'
      if (scenario === 'lost') return route.abort('connectionreset')
      return send(null)
    }
    return send(null, 404, '场景未提供该操作')
  })
  await page.goto('/orders?kind=bookings&id=610')
  return { calls, reads, errors }
}

test('同一预约两笔奖励，原租客仅对选定成交奖励提交一次异议', async ({ page }) => {
  const { calls, reads, errors } = await setup(page)
  await expect(open(page)).toBeVisible()
  expect(reads).toHaveLength(0)
  await open(page).click()
  const dialog = modal(page)
  await expect(dialog.getByRole('article')).toHaveCount(2)
  await expect(dialog).not.toContainText(/实得|佣金|账本|服务费|¥/)
  await expect(dialog.getByText(/14:01/).first()).toBeVisible()
  await dialog.getByRole('button', { name: '对成交奖励提出异议' }).click()
  await expect(dialog.getByLabel('异议依据')).toBeFocused()
  const submit = dialog.getByRole('button', { name: '确认提交异议' })
  await dialog.getByLabel('异议依据').fill('  需要核对  ')
  await expect(submit).toBeDisabled()
  await dialog.getByLabel('异议依据').fill(' ' + why + ' ')
  await expect(dialog.getByRole('button', { name: '对到场奖励提出异议' })).toBeDisabled()
  await page.screenshot({ path: test.info().outputPath('tenant-reward-desktop.png') })
  await submit.evaluate((node: HTMLButtonElement) => {
    node.click()
    node.click()
  })
  await expect(dialog.getByRole('article', { name: '成交奖励 #711' })).toContainText('结算已暂停')
  await expect(dialog.getByRole('button', { name: '对到场奖励提出异议' })).toBeEnabled()
  await expect(dialog.getByText(/异议已提交/)).toBeVisible()
  expect(calls).toEqual([{ path: '/api/rewards/711/dispute', body: { version: 4, reason: why } }])
  expect(reads).toHaveLength(2)
  await dialog.getByRole('button', { name: '关闭' }).click()
  await expect(open(page)).toBeFocused()
  await expect(page.getByRole('button', { name: '明确不租，全额退款' })).toBeVisible()
  expect(errors).toEqual([])
})

test('320 像素暗色下提交遇到结算竞争，重新核对后直接带单号转工单', async ({ page }) => {
  await page.setViewportSize({ width: 320, height: 580 })
  const { calls, reads, errors } = await setup(page, 'conflict', true)
  await open(page).click()
  const dialog = modal(page)
  await dialog.getByRole('button', { name: '对成交奖励提出异议' }).click()
  await dialog.getByLabel('异议依据').fill(why)
  await page.evaluate(() => window.dispatchEvent(new Event('focus')))
  await expect(dialog.getByLabel('异议依据')).toHaveValue(why)
  expect(
    await dialog.evaluate(
      (d) => d.scrollWidth <= d.clientWidth && d.getBoundingClientRect().right <= innerWidth,
    ),
  ).toBe(true)
  await page.screenshot({ path: test.info().outputPath('tenant-reward-mobile.png') })
  await dialog.getByRole('button', { name: '确认提交异议' }).click()
  await expect(dialog.getByText(/已结算，请提交投诉/)).toBeVisible()
  await expect(dialog.getByRole('button', { name: '对成交奖励提出异议' })).toHaveCount(0)
  await dialog.getByRole('button', { name: '对成交奖励提交投诉' }).click()
  await expect(page).toHaveURL(/\/orders\?.*id=610/)
  const form = page.getByRole('dialog', { name: '投诉推荐奖励' })
  await expect(form).toContainText('推荐奖励 #711')
  await expect(form).toContainText('成交奖励')
  await expect(form.getByLabel('问题说明')).toBeFocused()
  await expect(form.getByLabel('推荐奖励编号')).toHaveCount(0)
  await expect(form.getByRole('button', { name: '提交投诉' })).toBeDisabled()
  await expect(form).toBeInViewport()
  await form.getByRole('button', { name: '取消' }).click()
  await expect(dialog).toBeVisible()
  expect(calls).toHaveLength(1)
  expect(reads).toHaveLength(2)
  expect(errors).toEqual([])
})

test('奖励异议写入后断网、第一次回读失败，通过读请求恢复，禁止重复提交', async ({ page }) => {
  const { calls, reads, errors } = await setup(page, 'lost')
  await open(page).click()
  const dialog = modal(page)
  await dialog.getByRole('button', { name: '对成交奖励提出异议' }).click()
  await dialog.getByLabel('异议依据').fill(why)
  await dialog.getByRole('button', { name: '确认提交异议' }).click()
  await expect(dialog.getByRole('button', { name: '重新读取奖励' })).toBeVisible()
  await expect(dialog.getByRole('button', { name: '确认提交异议' })).toHaveCount(0)
  await dialog.getByRole('button', { name: '重新读取奖励' }).click()
  await expect(dialog.getByRole('article', { name: '成交奖励 #711' })).toContainText('结算已暂停')
  expect(calls).toHaveLength(1)
  expect(reads).toHaveLength(3)
  expect(errors).toEqual([])
})

test('已冲正、未通过的奖励不再提交异议，仅通过工单反馈', async ({ page }) => {
  const { calls } = await setup(page, 'closed')
  await open(page).click()
  const dialog = modal(page)
  await expect(dialog).toContainText('已冲正')
  await expect(dialog).toContainText('未通过')
  await expect(dialog.getByRole('button', { name: /异议/ })).toHaveCount(0)
  await expect(dialog.getByRole('button', { name: /提交投诉/ })).toHaveCount(2)
  expect(calls).toHaveLength(0)
})

test('空结果与错误关联记录分别提示，不能操作其他预约的奖励', async ({ page }) => {
  const { calls } = await setup(page, 'mismatch')
  await open(page).click()
  const dialog = modal(page)
  await expect(dialog.getByRole('alert')).toContainText('无法核对本次预约的奖励')
  await expect(dialog.getByRole('article')).toHaveCount(0)
  await page.route('**/api/bookings/610/rewards', (route) => route.fulfill({ json: { code: 0, data: [] } }))
  await dialog.getByRole('button', { name: '重新读取奖励' }).click()
  await expect(dialog).toContainText('本次预约暂无推荐奖励记录')
  expect(calls).toHaveLength(0)
})

test('奖励缺失冲正标记、版本无效、状态未知或重复时只允许重新读取', async ({ page }) => {
  const { calls, errors } = await setup(page)
  const row = { ...metadata, id: 712, version: 0, kind: 'ARRIVAL_REWARD' }
  const payloads = [
    [{ ...row, reversed: undefined }],
    [{ ...row, version: -1 }],
    [{ ...row, status: 'UNKNOWN' }],
    [row, { ...row, kind: 'DEAL_REWARD' }],
    [row, { ...row, id: 713 }],
  ]
  let index = 0
  await page.route('**/api/bookings/610/rewards', (route) =>
    route.fulfill({ json: { code: 0, data: payloads[index++] ?? [row] } }),
  )
  await open(page).click()
  const dialog = modal(page)
  for (let i = 0; i < payloads.length; i++) {
    await expect(dialog.getByRole('alert')).toContainText('无法核对本次预约的奖励')
    await expect(dialog.getByRole('article')).toHaveCount(0)
    await dialog.getByRole('button', { name: '重新读取奖励' }).click()
  }
  await expect(dialog.getByRole('button', { name: '对到场奖励提出异议' })).toBeEnabled()
  expect(index).toBe(payloads.length + 1)
  expect(calls).toHaveLength(0)
  expect(errors).toEqual([])
})

test('另一标签换号时卸载租客的奖励草稿，不以新身份提交', async ({ page }) => {
  const { calls, errors } = await setup(page)
  await open(page).click()
  const dialog = modal(page)
  await dialog.getByRole('button', { name: '对到场奖励提出异议' }).click()
  await dialog.getByLabel('异议依据').fill(why)
  await dialog.getByRole('button', { name: '确认提交异议' }).evaluate((button: HTMLButtonElement) => {
    const key = 'enjoy-rent.tokens'
    const session = JSON.parse(localStorage.getItem(key)!)
    session.user.id = 114
    session.accessToken = 'next-access'
    session.refreshToken = 'next.refresh'
    localStorage.setItem(key, JSON.stringify(session))
    button.click()
    window.dispatchEvent(new StorageEvent('storage', { key }))
  })
  await expect(dialog).toHaveCount(0)
  await expect(page.getByText('当前账号无法查看这笔租客预约')).toBeVisible()
  expect(calls).toHaveLength(0)
  expect(errors).toEqual([])
})

for (const scenario of ['natural', 'other']) {
  test((scenario === 'natural' ? '自然预约' : '他人的预约') + '不展示原租客奖励入口', async ({ page }) => {
    const { reads, calls } = await setup(page, scenario)
    await expect(
      page.getByText(scenario === 'natural' ? '预约单 #610' : '当前账号无法查看这笔租客预约'),
    ).toBeVisible()
    await expect(open(page)).toHaveCount(0)
    expect(reads).toHaveLength(0)
    expect(calls).toHaveLength(0)
  })
}
