import { computed, ref, watch } from 'vue'
import { request, user } from './api'

type Kind = 'posts' | 'properties'
type History = Record<Kind, number[]>
const empty = (): History => ({ posts: [], properties: [] })
const scope = computed(() => String(user.value?.id ?? 'anonymous'))
const key = (account: string) => `enjoy-rent.views.${account}`
const history = ref<History>(empty())

function read(account: string): History {
  try {
    const data = JSON.parse(localStorage.getItem(key(account)) || 'null')
    if (!data) return empty()
    const ids = (value: unknown) =>
      Array.isArray(value) ? value.filter((id) => Number.isSafeInteger(id) && id > 0).slice(-2000) : []
    return { posts: ids(data.posts), properties: ids(data.properties) }
  } catch {
    return empty()
  }
}
watch(
  scope,
  (account) => {
    history.value = read(account)
  },
  { immediate: true },
)
window.addEventListener('storage', (event) => {
  if (event.key === key(scope.value) || event.key === null) history.value = read(scope.value)
})
/** 匿名只读本浏览器历史；登录账号独立，绝不把匿名或其他账号记录合并进来。 */
export function hasViewed(kind: Kind, id: number | null | undefined) {
  return !!id && history.value[kind].includes(id)
}
/** 仅在详情成功读取后调用；本地立即响应，登录用户另幂等同步服务器。 */
export async function rememberView(kind: Kind, id: number, account = scope.value, after?: Promise<void>) {
  if (account !== scope.value || !Number.isSafeInteger(id) || id <= 0) return
  const next = { ...history.value, [kind]: [...new Set([...history.value[kind], id])].slice(-2000) }
  history.value = next
  try {
    localStorage.setItem(key(account), JSON.stringify(next))
  } catch {
    /* 禁用存储时当前页面仍可展示 */
  }
  if (account !== 'anonymous') {
    try {
      if (after) await after
      if (account !== scope.value) return
      await request(`/api/${kind}/${id}/view`, { method: 'PUT' })
    } catch {
      /* 阅读成功不因历史同步失败而中断 */
    }
  }
}
export const viewerScope = () => scope.value
