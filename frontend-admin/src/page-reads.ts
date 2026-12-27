import { useRoute, type RouteLocationNormalized, type RouteMeta } from 'vue-router'
import { request, storedTokens } from './api'

// 每次导航都会创建独立的 meta。只为已有管理员会话预取固定的只读接口，
// 后端逐请求鉴权，组件仍需通过本轮身份复核才能挂载和消费响应。
export const overviewPath = '/api/admin/overview'
export const eventsPath = '/api/admin/operation-events?page=1&size=4'
const pending = new WeakMap<RouteMeta, Map<string, Promise<unknown>>>()

export function preparePageReads(route: RouteLocationNormalized) {
  const paths = route.path === '/overview' ? [overviewPath, eventsPath]
    : route.path === '/accounts' && !route.query.id ? ['/api/admin/accounts?page=1'] : []
  if (!paths.length) return
  const controller = new AbortController()
  const reads = new Map<string, Promise<unknown>>()
  pending.set(route.meta, reads)
  const login = storedTokens()
  for (const path of paths) {
    const read = request(path, { signal: controller.signal }).then(value => {
      const now = storedTokens()
      if (!login || !now || login.user.id !== now.user.id ||
          login.refreshToken.split('.', 1)[0] !== now.refreshToken.split('.', 1)[0] ||
          !now.user.roles.includes('ADMIN')) throw new Error('登录状态已变化，请重新核验。')
      return value
    })
    // 失败可能早于组件挂载，保留原始拒绝结果供页面处理。
    void read.catch(() => {})
    reads.set(path, read)
  }
  return () => {
    pending.delete(route.meta)
    reads.clear()
    controller.abort()
  }
}

export function usePageRead() {
  const meta = useRoute().meta
  return function read<T>(path: string, options: RequestInit = {}) {
    const reads = pending.get(meta)
    const first = reads?.get(path)
    if (!first) return request<T>(path, options)
    reads!.delete(path)
    return first as Promise<T>
  }
}
