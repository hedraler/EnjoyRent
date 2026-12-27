import { onBeforeUnmount } from 'vue'
import { user } from './api'
export type Category = 'properties' | 'posts'

export function observeFavorites(onChange: (category: Category, id: number) => void) {
  const channel = typeof BroadcastChannel === 'undefined' ? null : new BroadcastChannel('enjoyrent:favorites')
  if (channel) channel.onmessage = ({ data }) => {
    if (data?.user === user.value?.id && user.value && Number.isSafeInteger(data.id)) onChange(data.kind, data.id)
  }
  onBeforeUnmount(() => channel?.close())
  return (kind: Category, id: number) => {
    if (user.value) channel?.postMessage({ user: user.value.id, kind, id })
  }
}
