import { beforeEach, afterEach, expect, it, vi } from 'vitest'
import { beginTopUp, clearPending, pendingKey, readPending, savePending } from './wallet'
beforeEach(() => {
  const values = new Map<string, string>()
  vi.stubGlobal('localStorage', {
    getItem: (key: string) => values.get(key) ?? null,
    setItem: (key: string, value: string) => values.set(key, value),
    removeItem: (key: string) => values.delete(key),
  })
  let queue = Promise.resolve()
  vi.stubGlobal('navigator', {
    locks: {
      request: vi.fn((_name: string, work: () => unknown) => {
        const next = queue.then(work)
        queue = next.then(
          () => undefined,
          () => undefined,
        )
        return next
      }),
    },
  })
})
afterEach(() => vi.unstubAllGlobals())

it('跨页面并发发起充值时只创建一个持久化操作UUID', async () => {
  const [first, second] = await Promise.all([beginTopUp(42, 'SMALL'), beginTopUp(42, 'SMALL')])
  expect(first).toEqual(second)
  expect(readPending(42)).toEqual(first)
  expect(navigator.locks.request).toHaveBeenCalledTimes(2)
})
it('不同账号的待确认请求隔离，换套餐不能覆盖已有待确认操作', async () => {
  const first = await beginTopUp(42, 'SMALL')
  expect(readPending(99)).toBeNull()
  expect(await beginTopUp(42, 'LARGE')).toEqual(first)
})
it('排队中的充值拿到锁时已切换账号，不为旧用户生成待确认记录', async () => {
  let open = true
  const attempt = beginTopUp(42, 'SMALL', () => open)
  open = false
  await expect(attempt).rejects.toThrow('登录状态已变化')
  expect(readPending(42)).toBeNull()
  expect(readPending(99)).toBeNull()
})
it('旧充值确认响应不能清除另一个新的待确认操作', () => {
  const latest = { packageCode: 'MEDIUM', requestId: '10000000-0000-4000-8000-000000000002' }
  savePending(42, latest)
  clearPending(42, '10000000-0000-4000-8000-000000000001')
  expect(readPending(42)).toEqual(latest)
  clearPending(42, latest.requestId)
  expect(readPending(42)).toBeNull()
})
it('损坏的本地数据不会被当作合法充值请求', () => {
  for (const value of ['{', '{}', JSON.stringify({ packageCode: 'CUSTOM', requestId: 'bad' })]) {
    localStorage.setItem(pendingKey(42), value)
    expect(readPending(42)).toBeNull()
  }
})
it('不能安全保存操作或没有跨标签锁时拒绝开始新充值', async () => {
  vi.stubGlobal('localStorage', {
    getItem: () => null,
    setItem: () => {
      throw new Error('blocked')
    },
  })
  await expect(beginTopUp(42, 'SMALL')).rejects.toThrow('无法保存')
  vi.stubGlobal('navigator', {})
  await expect(beginTopUp(42, 'SMALL')).rejects.toThrow('不支持安全充值')
})
