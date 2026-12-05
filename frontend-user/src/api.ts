import { shallowRef } from 'vue'
import type { Tokens, User } from './types'

export const TOKEN_KEY = 'enjoy-rent.tokens'
type Envelope<T> = { code: number; message: string; data: T }
export class ApiError extends Error {
  constructor(
    public status: number,
    message: string,
  ) {
    super(message)
  }
}

/** 一次读写整个凭证对象，避免访问和刷新凭证版本不一致。 */
export function storedTokens(): Tokens | null {
  try {
    const raw = localStorage.getItem(TOKEN_KEY)
    const value = raw ? JSON.parse(raw) : null
    return value &&
      typeof value.accessToken === 'string' &&
      typeof value.refreshToken === 'string' &&
      value.user &&
      Number.isSafeInteger(value.user.id) &&
      typeof value.user.username === 'string' &&
      Array.isArray(value.user.roles) &&
      value.user.roles.every((role: unknown) => typeof role === 'string')
      ? value
      : null
  } catch {
    return null
  }
}
export const user = shallowRef<User | null>(storedTokens()?.user ?? null)
export function saveTokens(tokens: Tokens | null) {
  if (tokens) localStorage.setItem(TOKEN_KEY, JSON.stringify(tokens))
  else localStorage.removeItem(TOKEN_KEY)
  user.value = tokens?.user ?? null
}
if (typeof window !== 'undefined')
  window.addEventListener('storage', (event) => {
    if (event.key === TOKEN_KEY || event.key === null) user.value = storedTokens()?.user ?? null
  })
export const hasRole = (role: string) => user.value?.roles.includes(role) ?? false

/** 仅允许向当前应用的相对API路径发送凭证。 */
function endpoint(path: string) {
  if (!path.startsWith('/api/') || path.includes('\\') || path.includes('..'))
    throw new Error('接口地址不合法')
  return path
}
async function fetchTimed(path: string, options: RequestInit): Promise<Response> {
  const timeout = AbortSignal.timeout(15000)
  try {
    return await fetch(endpoint(path), {
      ...options,
      credentials: 'omit',
      cache: 'no-store',
      signal: options.signal ? AbortSignal.any([options.signal, timeout]) : timeout,
    })
  } catch {
    throw new ApiError(0, '连接失败，请确认服务可用后重试')
  }
}
async function unpack<T>(response: Response): Promise<T> {
  let body: Envelope<T>
  try {
    body = await response.json()
  } catch {
    throw new ApiError(response.status, '服务暂不可用，请稍后重试')
  }
  if (!response.ok || body.code !== 0) throw new ApiError(response.status, body.message || '请求未成功')
  return body.data
}
let refreshing: Promise<void> | null = null

/** 单页合并刷新；支持Web Locks的浏览器同时对多个标签页串行化刷新，旧凭证不盲目重试。 */
export async function refreshTokens(failedAccess: string) {
  if (refreshing) return refreshing
  if (typeof navigator === 'undefined' || !navigator.locks) {
    saveTokens(null)
    throw new ApiError(401, '当前浏览器不支持安全刷新，请重新登录')
  }
  const work = async () => {
    const current = storedTokens()
    if (!current) throw new ApiError(401, '登录已失效，请重新登录')
    if (current.accessToken !== failedAccess) return
    try {
      const response = await fetchTimed('/api/auth/refresh', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ refreshToken: current.refreshToken }),
      })
      const replacement = await unpack<Tokens>(response)
      // 另一标签页退出或更换账号后，不用旧请求结果恢复已经退出的身份。
      if (storedTokens()?.refreshToken !== current.refreshToken)
        throw new ApiError(401, '登录状态已变化，请重新登录')
      saveTokens(replacement)
    } catch (error) {
      if (storedTokens()?.refreshToken === current.refreshToken) saveTokens(null)
      throw error
    }
  }
  refreshing = (
    typeof navigator !== 'undefined' && navigator.locks
      ? navigator.locks.request('enjoy-rent-refresh', work).then(() => undefined)
      : work()
  ).finally(() => {
    refreshing = null
  })
  return refreshing
}

/** 业务请求只携带Access Token，401最多刷新一次，认证接口和公开请求不自动刷新。 */
export async function request<T>(path: string, options: RequestInit = {}, authenticated = true): Promise<T> {
  const initial = authenticated ? storedTokens() : null
  const access = initial?.accessToken
  const headers = new Headers(options.headers)
  if (options.body && !(options.body instanceof FormData)) headers.set('Content-Type', 'application/json')
  if (access) headers.set('Authorization', `Bearer ${access}`)
  let response = await fetchTimed(path, { ...options, headers })
  if (response.status === 401 && initial && access && !path.startsWith('/api/auth/')) {
    if (storedTokens()?.user.id !== initial.user.id) throw new ApiError(401, '登录状态已变化，请重新登录')
    await refreshTokens(access)
    const replacement = storedTokens()
    if (replacement?.user.id !== initial.user.id) throw new ApiError(401, '登录状态已变化，请重新登录')
    headers.set('Authorization', `Bearer ${replacement.accessToken}`)
    response = await fetchTimed(path, { ...options, headers })
    if (response.status === 401 && storedTokens()?.accessToken === replacement.accessToken) saveTokens(null)
  }
  return unpack<T>(response)
}
export const post = <T>(path: string, body: unknown, authenticated = true) =>
  request<T>(path, { method: 'POST', body: JSON.stringify(body) }, authenticated)
export const put = <T>(path: string, body: unknown) =>
  request<T>(path, { method: 'PUT', body: JSON.stringify(body) })
export async function loadMe() {
  if (!storedTokens()) {
    user.value = null
    return
  }
  const current = await request<User>('/api/me')
  const tokens = storedTokens()
  if (tokens?.user.id === current.id) saveTokens({ ...tokens, user: current })
}
export async function logout() {
  const current = storedTokens()
  if (!current) return
  // 与自动刷新共用跨标签页锁，避免把已经被轮换的凭证用于退出。
  const work = async () => {
    const latest = storedTokens()
    if (!latest) return
    await post('/api/auth/logout', { refreshToken: latest.refreshToken }, false)
    if (storedTokens()?.refreshToken === latest.refreshToken) saveTokens(null)
  }
  if (typeof navigator !== 'undefined' && navigator.locks)
    await navigator.locks.request('enjoy-rent-refresh', work)
  else {
    if (refreshing) await refreshing.catch(() => undefined)
    await work()
  }
}
export async function privateImage(id: number): Promise<string> {
  const access = storedTokens()?.accessToken
  const path = `/api/files/${id}/content`
  let response = await fetchTimed(path, { headers: access ? { Authorization: `Bearer ${access}` } : {} })
  if (response.status === 401 && access) {
    await refreshTokens(access)
    response = await fetchTimed(path, { headers: { Authorization: `Bearer ${storedTokens()?.accessToken}` } })
  }
  if (!response.ok) throw new ApiError(response.status, '材料不可读取或无权访问')
  return URL.createObjectURL(await response.blob())
}
