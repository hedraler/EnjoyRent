import { test, expect, type Page } from '@playwright/test'
import { mockConversationSocket } from './conversation-fixture'

// 在美国西海岸进入夏令时前一晚打开页面，跨日、跨时区的默认值与提交内容均按北京时间核对。
test.use({ timezoneId: 'America/Los_Angeles' })
const account = { id: 91, username: 'time_fixture', roles: ['TENANT', 'OWNER'] }
const draft = {
  id: 48,
  ownerId: account.id,
  version: 3,
  status: 'DRAFT',
  name: '三月首租优惠',
  thresholdFen: 120000,
  discountFen: 6000,
  total: 10,
  remaining: 10,
  claimed: 0,
  used: 0,
  expired: 0,
  claimStart: '2027-03-13T16:05:27.143Z',
  claimEnd: '2027-03-20T16:05:00Z',
  useUntil: '2027-04-01T16:05:00Z',
}
async function fixture(page: Page, instant = '2027-03-13T16:05:22Z') {
  let booking: { id: number; startsAt: string } | undefined
  const errors: string[] = []
  const writes: { method: string; path: string; body: unknown }[] = []
  page.on('pageerror', (e) => errors.push(e.message))
  await page.clock.setFixedTime(new Date(instant))
  await mockConversationSocket(page, account.id)
  await page.addInitScript(
    (user) =>
      localStorage.setItem(
        'enjoy-rent.tokens',
        JSON.stringify({ user, accessToken: 'test-only', refreshToken: 'test-only' }),
      ),
    account,
  )
  await page.route('**/api/**', async (route) => {
    const req = route.request()
    const path = new URL(req.url()).pathname
    const send = (data: unknown) => route.fulfill({ json: { code: 0, message: '成功', data } })
    if (req.method() !== 'GET') {
      writes.push({ method: req.method(), path, body: req.postDataJSON() })
      if (path === '/api/bookings') {
        const data = req.postDataJSON()
        booking = {
          ...data, id: 71, tenantUserId: account.id, ownerUserId: 19, propertyId: 7, unitName: '朝南主卧',
          community: '云栖里', status: 'REQUESTED', paymentStatus: 'NONE', depositFen: 5000, version: 1,
        }
        return send(booking)
      }
      return send({ id: draft.id })
    }
    if (path === '/api/me') return send(account)
    if (path === '/api/profile') return send({ displayName: account.username })
    if (path === '/api/me/unread-counts') return send({ notifications: 0, messages: 0 })
    if (path === '/api/owner/coupon-campaigns') return send({ items: [draft], total: 1, page: 1, size: 12 })
    if (path === '/api/bookings/calendar') return send(booking ? [booking] : [])
    if (path === '/api/bookings/71') return send(booking)
    if (path === '/api/properties/7') return send({ id: 7, community: '云栖里', units: [{ id: 42, name: '朝南主卧' }] })
    if (path === '/api/properties/7/availability') return send([{ unitId: 42, status: 'AVAILABLE' }])
    if (path === '/api/bookings') return send({ items: [], total: 0, page: 1, size: 10 })
    if (path === '/api/wallet/top-up-options') return send({ enabled: false, packages: [] })
    return route.fulfill({ status: 404, json: { code: 404, message: '未定义的测试请求' } })
  })
  return { errors, writes }
}

test('房东新建优惠券在海外按北京时间默认、校验并提交三处时间', async ({ page }) => {
  const { errors, writes } = await fixture(page)
  await page.goto('/owner/coupons')
  await page.getByRole('button', { name: '创建活动' }).click()
  await expect(page.getByLabel('领券开始')).toHaveValue('2027-03-14T00:05')
  await expect(page.getByLabel('领券结束')).toHaveValue('2027-03-21T00:05')
  await expect(page.getByLabel('用券截止')).toHaveValue('2027-04-13T00:05')
  await expect(page.locator('form')).toContainText('北京时间')
  await page.getByLabel('活动名称').fill('跨时区优惠券')
  await page.getByLabel('原账单门槛').fill('2000')
  await page.getByLabel('优惠面额').fill('200')
  await page.getByLabel('领券开始').fill('2027-03-14T02:30')
  await page.getByLabel('领券结束').fill('2027-03-14T02:30')
  const save = page.getByRole('button', { name: '保存草稿' })
  await save.click()
  await expect(page.getByRole('alert')).toContainText('领券开始须早于结束')
  await page.getByLabel('领券结束').fill('2027-03-15T00:00')
  await page.getByLabel('用券截止').fill('2027-03-14T23:59')
  await save.click()
  await expect(page.getByRole('alert')).toContainText('用券截止不得早于领券结束')
  expect(writes).toHaveLength(0)
  await page.getByLabel('用券截止').fill('2027-03-15T00:00')
  await save.click()
  await expect(page.getByText('草稿已保存。')).toBeVisible()
  expect(writes).toEqual([
    {
      method: 'POST',
      path: '/api/owner/coupon-campaigns',
      body: {
        name: '跨时区优惠券',
        thresholdFen: 200000,
        discountFen: 20000,
        total: 100,
        claimStart: '2027-03-13T18:30:00.000Z',
        claimEnd: '2027-03-14T16:00:00.000Z',
        useUntil: '2027-03-14T16:00:00.000Z',
      },
    },
  ])
  expect(errors).toEqual([])
})

test('编辑草稿回填北京时间，只改动选定字段，原始秒和毫秒不丢失', async ({ page }) => {
  const { errors, writes } = await fixture(page)
  await page.goto('/owner/coupons')
  await page.getByRole('button', { name: '编辑草稿' }).click()
  await expect(page.getByLabel('领券开始')).toHaveValue('2027-03-14T00:05')
  await expect(page.getByLabel('领券结束')).toHaveValue('2027-03-21T00:05')
  await expect(page.getByLabel('用券截止')).toHaveValue('2027-04-02T00:05')
  await page.getByLabel('用券截止').fill('2027-04-15T22:30')
  await page.getByRole('button', { name: '保存草稿' }).click()
  await expect(page.getByText('草稿已保存。')).toBeVisible()
  expect(writes).toHaveLength(1)
  expect(writes[0]).toMatchObject({
    method: 'PUT',
    path: '/api/owner/coupon-campaigns/48',
    body: {
      version: draft.version,
      claimStart: draft.claimStart,
      claimEnd: draft.claimEnd,
      useUntil: '2027-04-15T14:30:00.000Z',
    },
  })
  expect(errors).toEqual([])
})

test('旧版预约入口按北京时间提交，美国夏令时跳过的本地时间仍然有效', async ({ page }) => {
  const { errors, writes } = await fixture(page)
  await page.goto('/bookings?unitId=42')
  await page.getByLabel('希望看房时间').fill('2027-03-14T02:30')
  await page.getByRole('button', { name: '提交预约' }).click()
  await expect(page.getByText('操作已完成')).toBeVisible()
  expect(writes).toHaveLength(1)
  expect(writes[0]).toMatchObject({
    method: 'POST',
    path: '/api/bookings',
    body: {
      unitId: 42,
      startsAt: '2027-03-13T18:30:00.000Z',
      requestId: expect.any(String),
    },
  })
  expect(errors).toEqual([])
})

test('旧版预约入口也按北京时间阻止过早和过晚的请求', async ({ page }) => {
  const { errors, writes } = await fixture(page, '2026-12-31T15:44:01Z')
  await page.setViewportSize({ width: 320, height: 844 })
  await page.goto('/bookings?unitId=42')
  const when = page.getByLabel('希望看房时间')
  const submit = page.getByRole('button', { name: '提交预约' })
  await expect(when).toHaveAttribute('min', '2027-01-01T00:00')
  await expect(when).toHaveAttribute('max', '2027-03-01T23:44')
  for (const invalid of ['2026-12-31T23:59', '2027-03-01T23:45']) {
    await when.fill(invalid)
    await expect(when).toHaveValue(invalid)
    await expect(when).toHaveAttribute('aria-invalid', 'true')
    await expect(when).toHaveAccessibleDescription(/2027-01-01 00:00.*2027-03-01 23:44/)
    await expect(submit).toBeDisabled()
  }
  await when.fill('2027-01-01T00:00')
  await expect(submit).toBeEnabled()
  await submit.click()
  await expect(page.getByText('操作已完成')).toBeVisible()
  expect(writes).toHaveLength(1)
  expect(writes[0]).toMatchObject({ method: 'POST', path: '/api/bookings',
    body: { unitId: 42, startsAt: '2026-12-31T16:00:00.000Z' } })
  expect(errors).toEqual([])
})

for (const width of [1440, 390]) {
  test('订单新预约跨年时默认日期和时间属于同一时刻 ' + width, async ({ page }) => {
    const { errors, writes } = await fixture(page, '2026-12-31T15:22:38Z')
    await page.setViewportSize({ width, height: 844 })
    await page.goto('/orders?kind=bookings&new=1&propertyId=7&unitId=42')
    await expect(page.locator('.ob-unit-fixed')).toContainText('朝南主卧')
    await expect(page.getByLabel('希望看房日期')).toHaveValue('2027-01-01')
    await expect(page.getByLabel('希望看房时间', { exact: true })).toHaveValue('00:22')
    const button = page.getByRole('button', { name: '提交预约' })
    await expect(button).toBeEnabled()
    await button.click()
    await expect(page.locator('.ob-notice')).toContainText('预约已提交')
    await expect(page.locator('.ob-when')).toContainText('00:22')
    expect(writes).toHaveLength(1)
    expect(writes[0]).toMatchObject({
      path: '/api/bookings', method: 'POST',
      body: { unitId: 42, startsAt: '2026-12-31T16:22:00.000Z', requestId: expect.any(String) },
    })
    expect(errors).toEqual([])
  })
}

test('新预约保留日历选日，第六十天不超过最晚有效分钟', async ({ page }) => {
  const { errors, writes } = await fixture(page, '2027-01-01T02:19:53Z')
  await page.goto('/orders?kind=bookings&month=2027-03&date=2027-03-02')
  await page.getByRole('button', { name: '展开看房日历' }).click()
  await expect(page.getByRole('button', { name: '2027-03-02' })).toHaveAttribute('aria-pressed', 'true')
  await page.getByRole('link', { name: '预约看房', exact: true }).click()
  await expect(page.getByLabel('希望看房日期')).toHaveValue('2027-03-02')
  await expect(page.getByLabel('希望看房时间', { exact: true })).toHaveValue('10:19')
  await page.reload()
  await expect(page.getByLabel('希望看房日期')).toHaveValue('2027-03-02')
  await expect(page.getByLabel('希望看房时间', { exact: true })).toHaveValue('10:19')
  expect(writes).toEqual([])
  expect(errors).toEqual([])
})

test('新预约手动输入越界时保留原值、告知北京时间范围并阻止提交', async ({ page }) => {
  const { errors, writes } = await fixture(page, '2026-12-31T15:44:01Z')
  await page.setViewportSize({ width: 320, height: 844 })
  await page.goto('/orders?new=1&propertyId=7&unitId=42&date=2026-12-31')
  const date = page.getByLabel('希望看房日期')
  const time = page.getByLabel('希望看房时间', { exact: true })
  const button = page.getByRole('button', { name: '提交预约' })
  await expect(date).toHaveValue('2027-01-01')
  await expect(date).toHaveAttribute('min', '2027-01-01')
  await expect(date).toHaveAttribute('max', '2027-03-01')
  await expect(button).toBeEnabled()
  await date.fill('2026-12-31')
  await time.fill('23:59')
  await expect(button).toBeDisabled()
  const hint = page.locator('.ob-date-field [role=status]')
  await expect(hint).toContainText('北京时间')
  await expect(hint).toContainText('2027-01-01 00:00')
  await expect(time).toHaveValue('23:59')
  await date.fill('2027-01-01')
  await time.fill('00:00')
  await expect(button).toBeEnabled()
  await date.fill('2027-03-01')
  await time.fill('23:45')
  await expect(button).toBeDisabled()
  await expect(hint).toContainText('2027-03-01 23:44')
  await expect(time).toHaveValue('23:45')
  for (const field of [date, time]) {
    await expect(field).toHaveAttribute('aria-invalid', 'true')
    await expect(field).toHaveAccessibleDescription(/2027-01-01 00:00.*2027-03-01 23:44/)
  }
  await expect(hint.locator('time')).toHaveCount(2)
  expect(await hint.locator('time').evaluateAll(values => values.every(value => {
    const rect = value.getBoundingClientRect()
    return value.getClientRects().length === 1 && rect.left >= 0 && rect.right <= innerWidth
  }))).toBe(true)
  await page.screenshot({ path: test.info().outputPath('booking-window.png'), animations: 'disabled' })
  expect(await page.locator('main').evaluate(el => el.scrollWidth - el.clientWidth)).toBeLessThanOrEqual(1)
  await time.fill('23:44')
  await expect(button).toBeEnabled()
  await expect(hint).toBeHidden()
  await expect(time).toHaveAttribute('aria-invalid', 'false')
  await expect(time).not.toHaveAttribute('aria-describedby')
  expect(writes).toEqual([])
  expect(errors).toEqual([])
})
