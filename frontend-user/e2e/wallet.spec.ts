import { test, expect, type Page } from '@playwright/test'
const owner = { id: 42, username: 'wallet_fixture', roles: ['TENANT', 'OWNER'] }
const nextOwner = { ...owner, id: 100, username: 'new_owner' }
const tenant = { id: 99, username: 'another_fixture', roles: ['TENANT'] }
const administrator = { id: 7, username: 'audit_fixture', roles: ['ADMIN'] }
const tokens = (person = owner) => ({
  accessToken: `wallet-access-${person.id}`,
  refreshToken: `wallet-refresh-${person.id}`,
  tokenType: 'Bearer',
  expiresIn: 900,
  user: person,
})
const time = '2026-11-14T08:00:00Z'
const packages = [
  { code: 'SMALL', label: '模拟充值100元', amountFen: 10000 },
  { code: 'MEDIUM', label: '模拟充值500元', amountFen: 50000 },
  { code: 'LARGE', label: '模拟充值1000元', amountFen: 100000 },
]

/** 页面测试模拟全部资金API，只验证前端交互和请求协议，不启动真实后端。 */
async function fixture(
  page: Page,
  { enabled = true, loseResponse = false, person = owner, mismatch = false } = {},
) {
  let available = 8000,
    posts = 0,
    lost = false
  const receipts = new Map<string, Record<string, unknown>>()
  const first = {
    id: 1,
    kind: 'SIMULATED_TOP_UP',
    businessType: 'DEMO_TOP_UP',
    businessKey: 'initial',
    amountFen: 10000,
    availableAfter: 10000,
    frozenAfter: 0,
    note: '模拟充值',
    createdAt: time,
    entries: [{ bucket: 'AVAILABLE', deltaFen: 10000, balanceAfter: 10000 }],
  }
  const hold = {
    id: 2,
    kind: 'RESERVE',
    businessType: 'ARRIVAL_REWARD',
    businessKey: 'booking_fixture',
    amountFen: 2000,
    availableAfter: 8000,
    frozenAfter: 2000,
    note: '预留推广奖励资金',
    createdAt: time,
    entries: [
      { bucket: 'AVAILABLE', deltaFen: -2000, balanceAfter: 8000 },
      { bucket: 'FROZEN', deltaFen: 2000, balanceAfter: 2000 },
    ],
  }
  await page.addInitScript(
    (value) => localStorage.setItem('enjoy-rent.tokens', JSON.stringify(value)),
    tokens(person),
  )
  await page.route('**/api/**', async (route) => {
    const req = route.request(),
      path = new URL(req.url()).pathname
    const auth = req.headers().authorization
    const isNextOwner = auth === 'Bearer wallet-access-100'
    const other = isNextOwner || auth === 'Bearer wallet-access-99'
    const send = (data: unknown, status = 200) =>
      route.fulfill({
        status,
        contentType: 'application/json',
        body: JSON.stringify({
          code: status === 200 ? 0 : 40401,
          message: status === 200 ? '成功' : '暂未查到',
          data,
        }),
      })
    const list = (items: unknown[]) => send({ items, page: 1, size: 10, total: items.length })
    if (path === '/api/me') return send(isNextOwner ? nextOwner : other ? tenant : person)
    if (path === '/api/wallet')
      return send(
        other
          ? { accountId: null, currency: 'CNY', availableFen: 0, frozenFen: 0, version: 0 }
          : {
              accountId: 11,
              currency: 'CNY',
              availableFen: available,
              frozenFen: 2000,
              version: 2 + receipts.size,
            },
      )
    if (path === '/api/wallet/transactions') return list(other ? [] : [...receipts.values(), hold, first])
    if (path === '/api/wallet/reservations')
      return list(
        other
          ? []
          : [
              {
                id: 3,
                purpose: 'ARRIVAL_REWARD',
                businessKey: 'booking_fixture',
                amountFen: 2000,
                status: 'RESERVED',
                reserveTransactionId: 2,
                releaseTransactionId: null,
                createdAt: time,
                releasedAt: null,
              },
            ],
      )
    if (path === '/api/wallet/top-up-options') return send({ enabled, packages: enabled ? packages : [] })
    if (path === '/api/demo/wallet/top-ups') {
      posts++
      const body = req.postDataJSON()
      expect(Object.keys(body).sort()).toEqual(['packageCode', 'requestId'])
      expect(body.requestId).toMatch(/^[0-9a-f-]{36}$/)
      if (!receipts.has(body.requestId)) {
        const amount = packages.find((item) => item.code === body.packageCode)!.amountFen
        available += amount
        receipts.set(body.requestId, {
          ...first,
          id: 4,
          businessKey: body.requestId,
          amountFen: amount,
          availableAfter: available,
          frozenAfter: 2000,
          entries: [{ bucket: 'AVAILABLE', deltaFen: amount, balanceAfter: available }],
        })
      }
      if (loseResponse && !lost) {
        lost = true
        return route.abort('failed')
      }
      return send(receipts.get(body.requestId))
    }
    if (path.startsWith('/api/wallet/top-ups/'))
      return receipts.has(path.split('/').pop()!)
        ? send(receipts.get(path.split('/').pop()!))
        : send(null, 404)
    if (path.startsWith('/api/admin/wallet/reconciliation/'))
      return send({
        userId: 42,
        account: { accountId: 11, currency: 'CNY', availableFen: available, frozenFen: 2000, version: 2 },
        ledgerAvailableFen: mismatch ? available - 1 : available,
        ledgerFrozenFen: 2000,
        reservedFen: 2000,
        unbalancedTransactions: 0,
        mismatchedAccounts: mismatch ? 1 : 0,
        globalAccountNetFen: mismatch ? 1 : 0,
        consistent: !mismatch,
      })
    return send(null, 404)
  })
  return { posts: () => posts }
}

test('本人余额、分录和业务预留在电脑端均可阅读', async ({ page }) => {
  await fixture(page)
  await page.goto('/wallet')
  await expect(page.getByRole('heading', { name: '推广资金', exact: true })).toBeVisible()
  await expect(page.getByText('可用余额', { exact: true })).toBeVisible()
  await page.getByRole('button', { name: '业务预留', exact: true }).click()
  await expect(page.getByText('booking_fixture', { exact: false }).first()).toBeVisible()
  await expect(page.getByRole('button', { name: '冻结资金', exact: true })).toHaveCount(0)
  await page.screenshot({ path: test.info().outputPath('wallet-desktop.png'), fullPage: true })
  await page.setViewportSize({ width: 1280, height: 800 })
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
  await page.screenshot({ path: test.info().outputPath('wallet-desktop-1280.png'), fullPage: true })
})
test('模拟充值只提交服务器套餐和操作UUID，成功后需显式开始下一次', async ({ page }) => {
  const state = await fixture(page)
  await page.goto('/wallet')
  await page.getByRole('button', { name: '模拟充值', exact: true }).click()
  await expect(page.getByRole('heading', { name: '模拟充值已确认' })).toBeVisible()
  expect(state.posts()).toBe(1)
  await expect(page.getByRole('button', { name: '模拟充值', exact: true })).toHaveCount(0)
  await expect(page.getByRole('button', { name: '进行下一次模拟充值' })).toBeVisible()
  expect(await page.evaluate(() => localStorage.getItem('enjoy-rent.wallet-topup.42'))).toBeNull()
})
test('充值响应丢失后刷新页面，确认原请求结果而不新增充值', async ({ page }) => {
  const state = await fixture(page, { loseResponse: true })
  await page.goto('/wallet')
  await page.getByRole('button', { name: '模拟充值', exact: true }).click()
  await expect(page.getByText('本次充值结果待确认', { exact: true })).toBeVisible()
  expect(state.posts()).toBe(1)
  const pending = await page.evaluate(() => localStorage.getItem('enjoy-rent.wallet-topup.42'))
  expect(pending).not.toBeNull()
  await page.reload()
  await expect(page.getByRole('button', { name: '确认充值结果' })).toBeVisible()
  await page.getByRole('button', { name: '确认充值结果' }).click()
  await expect(page.getByRole('heading', { name: '模拟充值已确认' })).toBeVisible()
  expect(state.posts()).toBe(1)
  expect(await page.evaluate(() => localStorage.getItem('enjoy-rent.wallet-topup.42'))).toBeNull()
})
test('关闭的演示环境和未认证房东都不提供充值按钮', async ({ page }) => {
  const state = await fixture(page, { enabled: false })
  await page.goto('/wallet')
  await expect(page.getByText('当前环境未开放模拟充值。')).toBeVisible()
  await expect(page.getByRole('button', { name: '模拟充值', exact: true })).toHaveCount(0)
  expect(state.posts()).toBe(0)
})
test('租客可以查本人账户但不能发起房东演示充值', async ({ page }) => {
  const state = await fixture(page, { person: tenant })
  await page.goto('/wallet')
  await expect(page.getByText('完成房东身份认证后，可以在演示环境体验推广资金充值。')).toBeVisible()
  await expect(page.getByRole('button', { name: '模拟充值', exact: true })).toHaveCount(0)
  expect(state.posts()).toBe(0)
})
test('切换账号后清空前一个账号的资金展示', async ({ page }) => {
  await fixture(page)
  await page.goto('/wallet')
  await page.getByRole('button', { name: '业务预留', exact: true }).click()
  await expect(page.getByText('booking_fixture').first()).toBeVisible()
  await page.evaluate((value) => {
    localStorage.setItem('enjoy-rent.tokens', JSON.stringify(value))
    window.dispatchEvent(new StorageEvent('storage', { key: 'enjoy-rent.tokens' }))
  }, tokens(tenant))
  await expect(page.getByText('暂无流水。资金发生变化后，会在这里留下记录。')).toBeVisible()
  await expect(page.getByText('booking_fixture')).toHaveCount(0)
})

test('退出回执晚于租客在另一标签的登录，保留租客钱包页面', async ({ page, context }) => {
  await fixture(page)
  let release!: () => void
  const gate = new Promise<void>((resolve) => {
    release = resolve
  })
  let sent = 0
  await page.route('**/api/auth/logout', async (route) => {
    sent++
    expect(route.request().postDataJSON()).toEqual({ refreshToken: tokens(owner).refreshToken })
    await gate
    await route.fulfill({ json: { code: 0, message: '成功', data: null } })
  })
  await page.goto('/wallet')
  await expect(page.getByRole('button', { name: '模拟充值', exact: true })).toBeVisible()
  const sibling = await context.newPage()
  await sibling.goto('/login')
  try {
    await page.getByRole('button', { name: '更多', exact: true }).hover()
    await page.getByRole('button', { name: '退出登录', exact: true }).click()
    await expect.poll(() => sent).toBe(1)
    await sibling.evaluate((value) => localStorage.setItem('enjoy-rent.tokens', JSON.stringify(value)), tokens(tenant))
    await expect(page.getByText('暂无流水。资金发生变化后，会在这里留下记录。')).toBeVisible()
  } finally {
    release()
  }
  await expect(page.locator('.global-alert')).toContainText('登录状态已变化')
  await expect(page).toHaveURL('/wallet')
  await expect(page.getByRole('button', { name: '模拟充值', exact: true })).toHaveCount(0)
  expect(await sibling.evaluate(() => JSON.parse(localStorage.getItem('enjoy-rent.tokens')!).user.id)).toBe(tenant.id)
  expect(sent).toBe(1)
})

test('获取充值锁前切换到另一房东，旧页面不得用新账号充值', async ({ page }) => {
  const state = await fixture(page)
  await page.goto('/wallet')
  const lock = 'enjoy-rent-wallet-topup-42'
  await page.evaluate(
    (key) =>
      new Promise<void>((acquired) => {
        void navigator.locks.request(
          key,
          () =>
            new Promise<void>((release) => {
              window.addEventListener('release-topup-lock', () => release(), { once: true })
              acquired()
            }),
        )
      }),
    lock,
  )
  await page.getByRole('button', { name: '模拟充值', exact: true }).click()
  await expect
    .poll(() =>
      page.evaluate(
        async (key) => (await navigator.locks.query()).pending?.some((item) => item.name === key),
        lock,
      ),
    )
    .toBe(true)
  await page.evaluate(
    (value) => {
      localStorage.setItem('enjoy-rent.tokens', JSON.stringify(value))
      window.dispatchEvent(new StorageEvent('storage', { key: 'enjoy-rent.tokens' }))
    },
    tokens(nextOwner),
  )
  await expect(page.getByText('暂无流水。资金发生变化后，会在这里留下记录。')).toBeVisible()
  await page.evaluate(async (key) => {
    window.dispatchEvent(new Event('release-topup-lock'))
    await navigator.locks.request(key, () => undefined)
  }, lock)
  await expect(page.getByRole('button', { name: '模拟充值', exact: true })).toBeVisible()
  expect(state.posts()).toBe(0)
  expect(
    await page.evaluate(() =>
      Object.keys(localStorage).filter((name) => name.startsWith('enjoy-rent.wallet-topup.')),
    ),
  ).toEqual([])
})

test('充值已经发出后切换用户，旧回执不清空本人待确认记录', async ({ page }) => {
  await fixture(page)
  let release!: () => void
  const gate = new Promise<void>((resolve) => {
    release = resolve
  })
  const path = '**/api/demo/wallet/top-ups'
  await page.route(path, async (route) => {
    await gate
    await route.fallback()
  })
  await page.goto('/wallet')
  const posted = page.waitForRequest(path)
  await page.getByRole('button', { name: '模拟充值', exact: true }).click()
  const id = (await posted).postDataJSON().requestId
  await page.evaluate((value) => {
    localStorage.setItem('enjoy-rent.tokens', JSON.stringify(value))
    window.dispatchEvent(new StorageEvent('storage', { key: 'enjoy-rent.tokens' }))
  }, tokens(tenant))
  await expect(page.getByText('暂无流水。资金发生变化后，会在这里留下记录。')).toBeVisible()
  const response = page.waitForResponse(path)
  release()
  await (await response).finished()
  await expect(page.getByText('模拟充值已确认')).toHaveCount(0)
  await page.reload()
  await expect(page.getByRole('button', { name: '确认充值结果' })).toBeVisible()
  expect(
    await page.evaluate(() => JSON.parse(localStorage.getItem('enjoy-rent.wallet-topup.42')!).requestId),
  ).toBe(id)
  await page.getByRole('button', { name: '确认充值结果' }).click()
  await expect(page.getByRole('heading', { name: '模拟充值已确认' })).toBeVisible()
})

test('回执业务编号不同，不能确认到账或移除待确认记录', async ({ page }) => {
  await fixture(page)
  await page.route('**/api/demo/wallet/top-ups', (route) =>
    route.fulfill({
      json: { code: 0, data: { id: 55, kind: 'SIMULATED_TOP_UP', businessKey: 'other-request' } },
    }),
  )
  await page.goto('/wallet')
  await page.getByRole('button', { name: '模拟充值', exact: true }).click()
  await expect(page.getByRole('alert')).toContainText('充值回执与本次操作不符')
  await expect(page.getByRole('button', { name: '确认充值结果' })).toBeVisible()
  await expect(page.getByRole('heading', { name: '模拟充值已确认' })).toHaveCount(0)
  expect(await page.evaluate(() => localStorage.getItem('enjoy-rent.wallet-topup.42'))).not.toBeNull()
})
