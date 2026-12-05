import { beforeEach, afterEach, describe, expect, it, vi } from 'vitest'
const oldTokens = {
  accessToken: 'test-access-old',
  refreshToken: 'test-refresh-old',
  tokenType: 'Bearer',
  expiresIn: 900,
  user: { id: 42, username: 'fictional', roles: ['TENANT'] },
}
const newTokens = { ...oldTokens, accessToken: 'test-access-new', refreshToken: 'test-refresh-new' }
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
  it('普通请求只在Authorization中提交访问凭证，公开请求不提交任何凭证', async () => {
    const api = await import('./api')
    api.saveTokens(oldTokens)
    const send = vi.fn(async () => ok({ id: 42 }))
    vi.stubGlobal('fetch', send)
    await api.request('/api/me')
    await api.request('/api/properties', {}, false)
    const secured = send.mock.calls[0] as unknown as [string, RequestInit]
    const anonymous = send.mock.calls[1] as unknown as [string, RequestInit]
    expect(new Headers(secured[1].headers).get('Authorization')).toBe('Bearer test-access-old')
    expect(secured[1].credentials).toBe('omit')
    expect(new Headers(anonymous[1].headers).has('Authorization')).toBe(false)
    expect(JSON.stringify(secured)).not.toContain('test-refresh-old')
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

  it('不会将凭证发送到外部地址或路径穿越地址', async () => {
    const api = await import('./api')
    api.saveTokens(oldTokens)
    const send = vi.fn()
    vi.stubGlobal('fetch', send)
    await expect(api.request('https://example.invalid/api/me')).rejects.toThrow()
    await expect(api.request('/api/../other')).rejects.toThrow()
    expect(send).not.toHaveBeenCalled()
  })

  it('刷新中切换账号不会被旧响应覆盖或清除新账号', async () => {
    const api = await import('./api')
    api.saveTokens(oldTokens)
    const switched = { ...newTokens, user: { id: 99, username: 'another', roles: ['TENANT'] } }
    vi.stubGlobal(
      'fetch',
      vi.fn(async (path: string) => {
        if (path.endsWith('/refresh')) {
          api.saveTokens(switched)
          return ok(newTokens)
        }
        return denied()
      }),
    )
    await expect(api.request('/api/me')).rejects.toThrow('登录状态已变化')
    expect(api.storedTokens()).toEqual(switched)
  })

  it('申请请求等待响应时切换账号，旧申请不能使用新账号凭证重试', async () => {
    const api = await import('./api')
    api.saveTokens(oldTokens)
    const switched = { ...newTokens, user: { id: 99, username: 'another', roles: ['TENANT'] } }
    const send = vi.fn(async () => {
      api.saveTokens(switched)
      return denied()
    })
    vi.stubGlobal('fetch', send)
    await expect(api.post('/api/me/creator-enrollment', { draftBody: '我的样稿' })).rejects.toThrow(
      '登录状态已变化',
    )
    expect(send).toHaveBeenCalledTimes(1)
    expect(api.storedTokens()).toEqual(switched)
  })

  it('重试中的旧请求返回401时保留新账号凭证', async () => {
    const api = await import('./api')
    api.saveTokens(oldTokens)
    const switched = {
      ...oldTokens,
      accessToken: 'another-access',
      user: { id: 99, username: 'another', roles: ['TENANT'] },
    }
    const send = vi.fn(async (path: string, options: RequestInit) => {
      if (path === '/api/auth/refresh') return ok(newTokens)
      if (new Headers(options.headers).get('Authorization') === `Bearer ${newTokens.accessToken}`)
        api.saveTokens(switched)
      return denied()
    })
    vi.stubGlobal('fetch', send)
    await expect(api.request('/api/me')).rejects.toThrow('凭证过期')
    expect(api.storedTokens()).toEqual(switched)
  })

  it('退出成功后清理凭证，退出只在JSON中提交Refresh Token', async () => {
    const api = await import('./api')
    api.saveTokens(newTokens)
    const send = vi.fn(async (_path: string, options: RequestInit) => {
      expect(JSON.parse(options.body as string)).toEqual({ refreshToken: newTokens.refreshToken })
      expect(new Headers(options.headers).has('Authorization')).toBe(false)
      return ok(null)
    })
    vi.stubGlobal('fetch', send)
    await api.logout()
    expect(api.storedTokens()).toBeNull()
    expect(api.user.value).toBeNull()
    await api.logout()
    expect(send).toHaveBeenCalledTimes(1)
  })

  it('服务未确认退出时保留登录状态并显示失败', async () => {
    const api = await import('./api')
    api.saveTokens(oldTokens)
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => {
        throw new Error('network')
      }),
    )
    await expect(api.logout()).rejects.toThrow('连接失败')
    expect(api.storedTokens()).toEqual(oldTokens)
  })

  it('缺少跨标签页锁的浏览器要求重新登录而不冒险刷新', async () => {
    const api = await import('./api')
    api.saveTokens(oldTokens)
    vi.stubGlobal('navigator', {})
    const send = vi.fn(async () => denied())
    vi.stubGlobal('fetch', send)
    await expect(api.request('/api/me')).rejects.toThrow('不支持安全刷新')
    expect(send).toHaveBeenCalledTimes(1)
    expect(api.storedTokens()).toBeNull()
  })
})
