import { onBeforeUnmount, ref, shallowRef, watch, type ComputedRef } from 'vue'
import { request } from './api'
import type { Cooperation, Post } from './journey'
import type { Page } from './types'

export interface PropertySummary {
  propertyId: number | null
  unitId: number
  title: string
  unitName: string
  district: string
  rentalMode: string
  area: number | null
  monthlyRentFen: number | null
  photoFileId: number | null
  ownerName: string
  available: boolean
  unavailableReason?: 'RENTED' | 'NOT_LISTED' | 'UNIT_MISSING' | null
}
export interface ManagedContent {
  post: Post
  likeCount: number
  favoriteCount: number
  commentCount: number
  imageSource: 'TEXT' | 'POST' | 'PROPERTY'
  property: PropertySummary | null
  authorizationStatus: string | null
}
export interface ContentPage {
  counts: Record<string, number>
  posts: Page<ManagedContent>
}
export interface ManagedCooperation {
  cooperation: Cooperation
  property: PropertySummary
  publishable: boolean
}
export interface UnitEntry {
  propertyId: number | null
  unitId: number
  current: ManagedCooperation | null
  previouslyCooperated: boolean
}
export interface CooperationPage {
  counts: Record<string, number>
  expiringCount: number
  cooperations: Page<ManagedCooperation>
}
export interface ManagedReward {
  id: number
  version: number
  bookingId: number
  intentId: number | null
  kind: string
  grossFen: number
  feeFen: number
  netFen: number
  status: string
  eligibleAt: string
  settledAt: string | null
  reversedAt: string | null
  reason: string
  reversalReason: string | null
  propertyTitle: string
  propertyId: number
  unitId: number
}
export interface RewardPage {
  summary: { settledNetFen: number; waitingNetFen: number; disputedNetFen: number }
  counts: Record<string, number>
  rewards: Page<ManagedReward>
}

/** 只接受最新请求的列表；失败保留已有数据，筛选变化从第一页开始。 */
export function useCreatorQuery<T>(
  url: ComputedRef<string>,
  pagination: (data: T) => Pick<Page<unknown>, 'total' | 'size'>,
  pageSize = 8,
) {
  const data = shallowRef<T | null>(null),
    loading = ref(false),
    error = ref(''),
    page = ref(1)
  let sequence = 0,
    alive = true
  async function load(nextPage = page.value): Promise<void> {
    if (!alive) return
    const run = ++sequence
    loading.value = true
    error.value = ''
    try {
      const result = await request<T>(`${url.value}${url.value.includes('?') ? '&' : '?'}page=${nextPage}&size=${pageSize}`)
      if (run !== sequence) return
      const value = pagination(result),
        last = Math.max(1, Math.ceil(value.total / value.size))
      if (nextPage > last) return await load(last)
      data.value = result
      page.value = nextPage
    } catch (e) {
      if (run === sequence) error.value = (e as Error).message
    } finally {
      if (run === sequence) loading.value = false
    }
  }
  watch(
    url,
    () => {
      data.value = null
      void load(1)
    },
    { immediate: true },
  )
  onBeforeUnmount(() => {
    alive = false
    sequence++
  })
  return { data, loading, error, page, load }
}

export const currency = (fen: number) =>
  (fen / 100).toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
export const dateOnly = (value: string) =>
  new Intl.DateTimeFormat('zh-CN', {
    timeZone: 'Asia/Shanghai',
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
  })
    .format(new Date(value))
    .replaceAll('/', '-')
export const clockOnly = (value: string) =>
  new Intl.DateTimeFormat('zh-CN', { timeZone: 'Asia/Shanghai', hour: '2-digit', minute: '2-digit' }).format(
    new Date(value),
  )
export const statusLabel = (value: string) =>
  ({
    PUBLIC: '已发布',
    HIDDEN: '已下架',
    ACTIVE: '生效中',
    PENDING: '待房东确认',
    EXPIRED: '已到期',
    REVOKED: '已撤销',
    REJECTED: '未通过',
    WAITING: '异议期',
    SETTLED: '已结算',
    DISPUTED: '争议中',
    REVERSED: '已冲正',
  })[value] ?? value
export const statusTone = (value: string) =>
  ['PENDING', 'WAITING'].includes(value)
    ? 'amber'
    : ['DISPUTED', 'REVERSED'].includes(value)
      ? 'red'
      : ['PUBLIC', 'ACTIVE', 'SETTLED'].includes(value)
        ? ''
        : 'gray'
export const quoteFee = (fen: number) => Math.floor((fen * 6 + 500) / 1000)
