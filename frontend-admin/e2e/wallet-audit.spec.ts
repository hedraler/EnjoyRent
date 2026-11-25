import { test, expect, type Page } from '@playwright/test'
const owner = { id: 42, username: 'wallet_fixture', roles: ['TENANT', 'OWNER'] }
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
    (value) => localStorage.setItem('enjoy-rent.admin.tokens', JSON.stringify(value)),
    tokens(person),
  )
  await page.route('**/api/**', async (route) => {
    const req = route.request(),
      path = new URL(req.url()).pathname
    const other = req.headers().authorization === 'Bearer wallet-access-99'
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
    if (path === '/api/me') return send(other ? tenant : person)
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

test('管理员核对保留差异提示，不提供覆盖余额操作', async ({ page }) => {
  const state = await fixture(page, { person: administrator, mismatch: true })
  await page.goto('/wallet')
  await page.getByText('管理员账本核对', { exact: true }).click()
  await page.getByLabel('用户ID', { exact: true }).fill('42')
  await page.getByRole('button', { name: '核对账户', exact: true }).click()
  await expect(page.getByText('发现差异，请人工核查', { exact: true })).toBeVisible()
  await expect(page.getByRole('button', { name: /覆盖|修复余额/ })).toHaveCount(0)
  expect(state.posts()).toBe(0)
})
