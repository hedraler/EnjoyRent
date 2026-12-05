import { request } from './api'
import type { Booking } from './journey'
import type { Page } from './types'

export type ReceptionBooking = Booking & { tenantName?: string }

/** 房东接口每页最多 50 条。月份标记与待办数必须包含后续页。 */
export async function readOwnerPages<T extends { id: number }>(path: string, signal?: AbortSignal) {
  const items = new Map<number, T>()
  let page = 1
  while (true) {
    signal?.throwIfAborted()
    const result = await request<Page<T>>(`${path}?perspective=owner&page=${page}&size=50`, { signal })
    signal?.throwIfAborted()
    for (const item of result.items) items.set(item.id, item)
    if (!result.items.length || page * result.size >= result.total) break
    page++
  }
  return [...items.values()]
}
