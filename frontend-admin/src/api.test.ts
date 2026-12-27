import { beforeEach, afterEach, describe, expect, it, vi } from 'vitest'
const oldTokens = {
  accessToken: 'test-access-old',
  refreshToken: 'first.test-refresh-old',
  tokenType: 'Bearer',
  expiresIn: 900,
  user: { id: 42, username: 'fictional', roles: ['ADMIN'] },
}
const newTokens = { ...oldTokens, accessToken: 'test-access-new', refreshToken: 'first.test-refresh-new' }
const ok = (data: unknown) =>
  new Response(JSON.stringify({ code: 0, message: '成功', data }), {
    status: 200,
    headers: { 'Content-Type': 'application/json' },
  })
const denied = () =>
  new Response(JSON.stringify({ code: 40101, message: '凭证过期', data: null }), { status: 401 })
beforeEach(() => {
  vi.resetModules()
  const values = new Map<string, string>()
  vi.stubGlobal('localStorage', {
    getItem: (key: string) => values.get(key) ?? null,
    setItem: (key: string, value: string) => values.set(key, value),
    removeItem: (key: string) => values.delete(key),
  })
  vi.stubGlobal('navigator', {
    locks: { request: vi.fn(async (_name: string, work: () => Promise<void>) => work()) },
  })
})
afterEach(() => {
  vi.unstubAllGlobals()
})

describe('认证请求边界', () => {
  it.each([200, 401])('同一账号重新登录后丢弃旧请求的 %i 回执，禁止用新登录重发', async (status) => {
    const api = await import('./api')
    api.saveTokens(oldTokens)
    const signedIn = { ...newTokens, refreshToken: 'second.original' }
    const send = vi.fn(async () => {
      api.saveTokens(signedIn)
      return status === 200 ? ok('old') : denied()
    })
    vi.stubGlobal('fetch', send)
    await expect(api.post('/api/admin/accounts/19/status', {})).rejects.toThrow('登录状态已变化')
    expect(send).toHaveBeenCalledTimes(1)
    expect(api.storedTokens()).toEqual(signedIn)
  })

  it('刷新回执不允许替换登录标识，不能继续发送旧请求', async () => {
    const api = await import('./api')
    api.saveTokens(oldTokens)
    const send = vi.fn(async (path: string) =>
      path.endsWith('/refresh') ? ok({ ...newTokens, refreshToken: 'second.original' }) : denied(),
    )
    vi.stubGlobal('fetch', send)
    await expect(api.request('/api/me')).rejects.toThrow('登录状态已变化')
    expect(api.storedTokens()).toBeNull()
    expect(send).toHaveBeenCalledTimes(2)
  })

  it('旧请求等待刷新锁期间同账号重新登录，不得使用新登录重发', async () => {
    const api = await import('./api')
    api.saveTokens(oldTokens)
    const signedIn = { ...newTokens, refreshToken: 'second.original' }
    vi.stubGlobal('navigator', {
      locks: { request: async (_: string, work: () => Promise<void>) => {
        api.saveTokens(signedIn)
        return work()
      } },
    })
    const send = vi.fn(async () => denied())
    vi.stubGlobal('fetch', send)
    await expect(api.post('/api/admin/accounts/19/status', {})).rejects.toThrow('登录状态已变化')
    expect(send).toHaveBeenCalledTimes(1)
    expect(api.storedTokens()).toEqual(signedIn)
  })

  it('并发401只刷新一次并同时替换两个Token，刷新不携带旧Access Token', async () => {
    const api = await import('./api')
    api.saveTokens(oldTokens)
    let refreshes = 0
    vi.stubGlobal(
      'fetch',
      vi.fn(async (path: string, options: RequestInit) => {
        if (path === '/api/auth/refresh') {
          refreshes++
          expect(new Headers(options.headers).has('Authorization')).toBe(false)
          expect(JSON.parse(options.body as string)).toEqual({ refreshToken: oldTokens.refreshToken })
          await Promise.resolve()
          return ok(newTokens)
        }
        return new Headers(options.headers).get('Authorization') === `Bearer ${newTokens.accessToken}`
          ? ok('allowed')
          : denied()
      }),
    )
    expect(await Promise.all([api.request('/api/me'), api.request('/api/owner-applications')])).toEqual([
      'allowed',
      'allowed',
    ])
    expect(refreshes).toBe(1)
    expect(api.storedTokens()).toEqual(newTokens)
    expect(navigator.locks.request).toHaveBeenCalledTimes(1)
  })

  it('刷新响应丢失时清理登录且不盲目重试旧刷新凭证', async () => {
    const api = await import('./api')
    api.saveTokens(oldTokens)
    const send = vi.fn(async (path: string) => {
      if (path.endsWith('/refresh')) throw new Error('network')
      return denied()
    })
    vi.stubGlobal('fetch', send)
    await expect(api.request('/api/me')).rejects.toThrow('连接失败')
    expect(api.storedTokens()).toBeNull()
    expect(send.mock.calls.filter(([path]) => path.endsWith('/refresh'))).toHaveLength(1)
  })

})
