import { afterEach, beforeEach, expect, it, vi } from 'vitest'

function storage() {
  const values = new Map<string, string>()
  return {
    getItem: (key: string) => values.get(key) ?? null,
    setItem: (key: string, value: string) => values.set(key, value),
    removeItem: (key: string) => values.delete(key),
  }
}

const session = {
  accessToken: 'access', refreshToken: '10000000-0000-4000-8000-000000000001.' + 'a'.repeat(43),
  tokenType: 'Bearer', expiresIn: 900,
  user: { id: 42, username: 'test', roles: ['TENANT'] },
}
const response = (data: unknown) => new Response(JSON.stringify({ code: 0, data }))
const confirmation = () => response({ recorded: true })

beforeEach(async () => {
  vi.resetModules()
  vi.stubGlobal('localStorage', storage())
  vi.stubGlobal('sessionStorage', storage())
  const api = await import('./api')
  api.saveTokens(session)
})
afterEach(() => { vi.unstubAllGlobals() })

it('同一次点击和立即发起的预约共用回执，只有收到明确回执后才通过', async () => {
  const { recordClick, ensureClick, unconfirmedClick } = await import('./promotion-clicks')
  let release!: (r: Response) => void
  const fetch = vi.fn(() => new Promise<Response>(resolve => { release = resolve }))
  vi.stubGlobal('fetch', fetch)
  recordClick(7, 15)
  recordClick(7, 15)
  const ready = vi.fn()
  const booking = ensureClick(15).then(ready)
  await Promise.resolve()
  expect(ready).not.toHaveBeenCalled()
  expect(fetch).toHaveBeenCalledTimes(1)
  release(confirmation())
  await booking
  expect(ready).toHaveBeenCalledTimes(1)
  expect(unconfirmedClick(15)).toBeUndefined()
})

it.each([
  ['原会话续期', '10000000-0000-4000-8000-000000000001.' + 'b'.repeat(43), true],
  ['同号另一登录', '20000000-0000-4000-8000-000000000002.' + 'c'.repeat(43), false],
  ['无法辨认的凭证', 'opaque-credential', false],
] as const)('标签页卸载期间发生%s，重新载入只允许原登录恢复未确认点击', async (_, refreshToken, keep) => {
  const clicks = await import('./promotion-clicks')
  const fetch = vi.fn().mockRejectedValueOnce(new Error('模拟连接中断'))
  vi.stubGlobal('fetch', fetch)
  clicks.recordClick(7, 15)
  await expect(clicks.ensureClick(15)).rejects.toThrow('推广来源尚未确认')
  const key = 'enjoy-rent.pending-promotion-clicks'
  const pending = sessionStorage.getItem(key)!
  expect(pending).toContain(clicks.unconfirmedClick(15)!.clickId)
  expect(pending).not.toContain(session.accessToken)
  expect(pending).not.toContain('a'.repeat(43))
  localStorage.setItem('enjoy-rent.tokens', JSON.stringify({ ...session, refreshToken }))
  vi.resetModules()
  const reload = await import('./promotion-clicks')
  expect(reload.unconfirmedClick(15)?.clickId).toBe(keep ? clicks.unconfirmedClick(15)!.clickId : undefined)
  expect(sessionStorage.getItem(key)).toBe(keep ? pending : null)
  expect(fetch).toHaveBeenCalledTimes(1)
})

it('同一单元的后一次点击等待前一次结束，其他单元互不阻塞', async () => {
  const { recordClick, ensureClick } = await import('./promotion-clicks')
  let release!: (r: Response) => void
  const fetch = vi.fn().mockResolvedValue(confirmation())
    .mockImplementationOnce(() => new Promise<Response>(resolve => { release = resolve }))
    .mockImplementationOnce(async () => confirmation())
  vi.stubGlobal('fetch', fetch)
  recordClick(7, 15)
  recordClick(8, 15)
  recordClick(9, 18)
  await ensureClick(18)
  expect(fetch.mock.calls.map(call => call[0])).toEqual(['/api/posts/7/touch', '/api/posts/9/touch'])
  release(confirmation())
  await ensureClick(15)
  expect(fetch.mock.calls.map(call => call[0])).toEqual(['/api/posts/7/touch', '/api/posts/9/touch', '/api/posts/8/touch'])
})

it('网关丢失和空回执不放开预约，明确通知失效后才解除限制', async () => {
  const { recordClick, ensureClick, unconfirmedClick } = await import('./promotion-clicks')
  const fetch = vi.fn()
    .mockResolvedValueOnce(new Response('Not found', { status: 404 }))
    .mockResolvedValueOnce(response(null))
    .mockResolvedValueOnce(response({ recorded: false }))
  vi.stubGlobal('fetch', fetch)
  recordClick(7, 15)
  await expect(ensureClick(15)).rejects.toThrow('推广来源尚未确认')
  await expect(ensureClick(15)).rejects.toThrow('推广来源尚未确认')
  await ensureClick(15)
  expect(unconfirmedClick(15)).toBeUndefined()
  expect(new Set(fetch.mock.calls.map(call => JSON.parse(call[1].body).clickId)).size).toBe(1)
})

it('退出后重新登录同一账号也不能继续上次提交，旧响应不覆盖新点击', async () => {
  const api = await import('./api')
  const { recordClick, ensureClick, unconfirmedClick } = await import('./promotion-clicks')
  let release!: (r: Response) => void
  const fetch = vi.fn().mockImplementationOnce(() => new Promise<Response>(resolve => { release = resolve }))
    .mockRejectedValueOnce(new Error('连接中断'))
  vi.stubGlobal('fetch', fetch)
  recordClick(7, 15)
  const booking = ensureClick(15)
  api.saveTokens(null)
  expect(sessionStorage.getItem('enjoy-rent.pending-promotion-clicks')).toBeNull()
  api.saveTokens({ ...session, refreshToken: 'next.refresh' })
  recordClick(8, 15)
  release(confirmation())
  await expect(booking).rejects.toThrow('登录状态已变化')
  expect(unconfirmedClick(15)?.postId).toBe(8)
  api.saveTokens({ ...session, user: { ...session.user, id: 43 } })
  expect(unconfirmedClick(15)).toBeUndefined()
})
