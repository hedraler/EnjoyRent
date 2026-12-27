import { computed, onBeforeUnmount, ref, shallowRef, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { request, user } from './api'
import type { Page } from './types'

/** Keep the current filter and page in browser history. A response never belongs to a later selection. */
export function useAccountPage<T, R extends Page<T> = Page<T>>(endpoint: () => string, size = 12) {
  const route = useRoute()
  const router = useRouter()
  const page = computed(() => {
    const n = Number(route.query.page)
    return Number.isInteger(n) && n > 0 && n <= 10000 ? n : 1
  })
  const data = shallowRef<R>()
  const busy = ref(false)
  const error = ref('')
  let sequence = 0
  let controller: AbortController | undefined
  const move = (value: number) => router.replace({ query: { ...route.query, page: value > 1 ? value : undefined } })
  function cancel() {
    sequence++
    controller?.abort()
  }
  async function load() {
    cancel()
    const job = sequence
    data.value = undefined
    error.value = ''
    if (!user.value) { busy.value = false; return }
    busy.value = true
    controller = new AbortController()
    try {
      const url = endpoint()
      const result = await request<R>(url + (url.includes('?') ? '&' : '?') + new URLSearchParams({
        page: String(page.value), size: String(size),
      }), { signal: controller.signal })
      if (job !== sequence) return
      const last = Math.max(1, Math.ceil(result.total / result.size))
      if (page.value > last) await move(last)
      else data.value = result
    } catch (cause) {
      if (job === sequence) error.value = (cause as Error).message
    } finally {
      if (job === sequence) busy.value = false
    }
  }
  watch([endpoint, page, () => user.value?.id], load, { immediate: true })
  onBeforeUnmount(cancel)
  return { page, data, busy, error, load, move }
}
