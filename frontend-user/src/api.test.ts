import { beforeEach, afterEach, describe, expect, it, vi } from 'vitest'
const oldTokens = {
  accessToken: 'test-access-old',
  refreshToken: 'first.test-refresh-old',
  tokenType: 'Bearer',
  expiresIn: 900,
  user: { id: 42, username: 'fictional', roles: ['TENANT'] },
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
    await expect(api.post('/api/support-cases', {})).rejects.toThrow('登录状态已变化')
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
    await expect(api.post('/api/support-cases', {})).rejects.toThrow('登录状态已变化')
    expect(send).toHaveBeenCalledTimes(1)
    expect(api.storedTokens()).toEqual(signedIn)
  })

  it('重叠的身份查询只发送一次，不缓存下一次核验', async () => {
    const api = await import('./api')
    api.saveTokens(oldTokens)
    const send = vi.fn(async () => ok(oldTokens.user))
    vi.stubGlobal('fetch', send)
    await Promise.all([api.loadMe(), api.loadMe()])
    expect(send).toHaveBeenCalledTimes(1)
    await api.loadMe()
    expect(send).toHaveBeenCalledTimes(2)
  })

  it('同一用户退出后重新登录，丢弃上一次登录的身份结果', async () => {
    const api = await import('./api')
    api.saveTokens(oldTokens)
    const signedIn = { ...newTokens, refreshToken: 'second.original' }
    vi.stubGlobal('fetch', async () => {
      api.saveTokens(signedIn)
      return ok({ ...oldTokens.user, username: 'stale' })
    })
    await expect(api.loadMe()).rejects.toThrow('登录状态已变化')
    expect(api.storedTokens()).toEqual(signedIn)
  })

  it('跨标签切换身份尚未通知旧页面时，不向新账号提交旧页面的写操作', async () => {
    const api = await import('./api')
    api.saveTokens(oldTokens)
    const switched = { ...newTokens, user: { ...newTokens.user, id: 99 } }
    localStorage.setItem(api.TOKEN_KEY, JSON.stringify(switched))
    const send = vi.fn(async () => ok(null))
    vi.stubGlobal('fetch', send)
    await expect(api.post('/api/support-cases', {})).rejects.toThrow('登录状态已变化')
    await expect(api.privateImage(123)).rejects.toThrow('登录状态已变化')
    await expect(api.logout()).rejects.toThrow('登录状态已变化')
    expect(send).not.toHaveBeenCalled()
    expect(api.storedTokens()).toEqual(switched)
  })

  it('普通业务请求返回成功时账号已变更，不展示旧响应也不覆盖新会话', async () => {
    const api = await import('./api')
    api.saveTokens(oldTokens)
    const switched = { ...newTokens, user: { ...newTokens.user, id: 99 } }
    vi.stubGlobal('fetch', async () => {
      api.saveTokens(switched)
      return ok({ id: 1, availableFen: 5500 })
    })
    await expect(api.request('/api/wallet')).rejects.toThrow('登录状态已变化')
    expect(api.storedTokens()).toEqual(switched)
  })

  it('同一账号轮换凭证不影响正在读取的业务，请求仍允许匿名读取公开信息', async () => {
    const api = await import('./api')
    api.saveTokens(oldTokens)
    vi.stubGlobal('fetch', async () => {
      api.saveTokens(newTokens)
      return ok('ok')
    })
    await expect(api.request('/api/wallet')).resolves.toBe('ok')
    api.saveTokens(null)
    vi.stubGlobal('fetch', async () => ok([]))
    await expect(api.request('/api/properties/13/coupons')).resolves.toEqual([])
  })

  it('拒绝更换账号的刷新响应，旧请求不继续执行', async () => {
    const api = await import('./api')
    api.saveTokens(oldTokens)
    const switched = { ...newTokens, user: { ...newTokens.user, id: 99 } }
    const fetch = vi.fn(async (path: string) => (path.endsWith('/refresh') ? ok(switched) : denied()))
    vi.stubGlobal('fetch', fetch)
    await expect(api.request('/api/profile')).rejects.toThrow('登录状态已变化')
    expect(api.storedTokens()).toBeNull()
    expect(fetch).toHaveBeenCalledTimes(2)
  })

  it('不支持跨标签锁时，旧连接刷新失败不清除已经轮换的凭证', async () => {
    const api = await import('./api')
    api.saveTokens(newTokens)
    vi.stubGlobal('navigator', {})
    await expect(api.refreshTokens(oldTokens.accessToken)).rejects.toThrow('不支持安全刷新')
    expect(api.storedTokens()).toEqual(newTokens)
  })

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

  it.each([42, 100])('退出回执到达前账号 %i 重新登录，不把旧回执当成新会话退出成功', async (id) => {
    const api = await import('./api')
    api.saveTokens(oldTokens)
    const active = { ...newTokens, user: { ...newTokens.user, id } }
    const send = vi.fn(async (_path: string, options: RequestInit) => {
      expect(JSON.parse(options.body as string)).toEqual({ refreshToken: oldTokens.refreshToken })
      api.saveTokens(active)
      return ok(null)
    })
    vi.stubGlobal('fetch', send)
    await expect(api.logout()).rejects.toThrow('登录状态已变化')
    expect(api.storedTokens()).toEqual(active)
    expect(api.user.value).toEqual(active.user)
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

  it.each(['通知前', '排队中'])('同一账号重新登录，%s的旧退出不撤销新会话', async (when) => {
    const api = await import('./api')
    api.saveTokens({ ...oldTokens, refreshToken: 'first.original' })
    const signedIn = { ...newTokens, refreshToken: 'second.original' }
    if (when === '通知前') {
      localStorage.setItem(api.TOKEN_KEY, JSON.stringify(signedIn))
    } else {
      vi.stubGlobal('navigator', {
        locks: {
          request: async (_: string, work: () => Promise<void>) => {
            api.saveTokens(signedIn)
            return work()
          },
        },
      })
    }
    const send = vi.fn(async () => ok(null))
    vi.stubGlobal('fetch', send)
    await expect(api.logout()).rejects.toMatchObject({ status: 409 })
    expect(send).not.toHaveBeenCalled()
    expect(api.storedTokens()).toEqual(signedIn)
  })

  it('排队退出时同一登录已正常刷新，使用轮换后的凭证退出', async () => {
    const api = await import('./api')
    api.saveTokens({ ...oldTokens, refreshToken: 'first.original' })
    const rotated = { ...newTokens, refreshToken: 'first.rotated' }
    vi.stubGlobal('navigator', {
      locks: {
        request: async (_: string, work: () => Promise<void>) => {
          api.saveTokens(rotated)
          return work()
        },
      },
    })
    const send = vi.fn(async (_path: string, _options: RequestInit) => ok(null))
    vi.stubGlobal('fetch', send)
    await api.logout()
    expect(send).toHaveBeenCalledTimes(1)
    expect(send.mock.calls[0][0]).toBe('/api/auth/logout')
    expect(JSON.parse(String(send.mock.calls[0][1].body))).toEqual({ refreshToken: rotated.refreshToken })
    expect(api.storedTokens()).toBeNull()
  })

  it('排队退出时更换了账号，不撤销新账号的会话', async () => {
    const api = await import('./api')
    api.saveTokens(oldTokens)
    const switched = { ...newTokens, user: { ...newTokens.user, id: 100 } }
    vi.stubGlobal('navigator', {
      locks: {
        request: async (_: string, work: () => Promise<void>) => {
          api.saveTokens(switched)
          return work()
        },
      },
    })
    const send = vi.fn()
    vi.stubGlobal('fetch', send)
    await expect(api.logout()).rejects.toThrow('登录状态已变化')
    expect(api.storedTokens()).toEqual(switched)
    expect(send).not.toHaveBeenCalled()
  })

  it.each([200, 401])('私有材料返回 %i 时账号已变化，禁止展示和跨账号重试', async (status) => {
    const api = await import('./api')
    api.saveTokens(oldTokens)
    const switched = { ...newTokens, user: { ...newTokens.user, id: 101 } }
    const send = vi.fn(async () => {
      api.saveTokens(switched)
      return new Response('private file', { status })
    })
    vi.stubGlobal('fetch', send)
    await expect(api.privateImage(53)).rejects.toThrow('登录状态已变化')
    expect(send).toHaveBeenCalledTimes(1)
    expect(api.storedTokens()).toEqual(switched)
  })

  it('角色核验过程中退出，不放行旧身份的私有页', async () => {
    const api = await import('./api')
    api.saveTokens(oldTokens)
    vi.stubGlobal('fetch', async () => {
      api.saveTokens(null)
      return ok(oldTokens.user)
    })
    await expect(api.loadMe()).rejects.toThrow('登录状态已变化')
    expect(api.user.value).toBeNull()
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
