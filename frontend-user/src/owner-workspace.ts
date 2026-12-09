import { inject, onScopeDispose, ref, shallowRef, watch, type InjectionKey, type Ref } from 'vue'
import { request, user } from './api'
import { businessDate } from './business-notices'
import { stateName, type Cooperation } from './journey'
import type { Page } from './types'
import type { WalletSummary } from './wallet'

export interface OwnerHome {
  propertyId: number
  unitId: number | null
  title: string
  unit: string
  city: string
  district: string
  address: string
  mode: string
  area: number | null
  rentFen: number | null
  units: number
  photoId: number | null
}
export interface OwnerVisit {
  id: number
  home: OwnerHome
  tenant: string
  startsAt: string
  status: string
  version: number
  paymentDeadline: string | null
  arrivalFen: number
}
export interface OwnerOffer {
  quote: Cooperation & { feePerMille: number }
  home: OwnerHome
  creator: string
  createdAt: string
}
export interface OwnerOverview {
  today: string
  nextVisit: OwnerVisit | null
  schedule: Page<OwnerVisit>
  pendingVisits: number
  bills?: { pendingCount: number; pendingFen: number } | null
  firstRequest: OwnerVisit | null
  pendingOffers: number
  firstOffer: OwnerOffer | null
  homes: OwnerHome[]
  budget: WalletSummary
}
export interface OwnerNotice {
  id: number
  title: string
  kind: 'COOPERATION' | 'BOOKING' | 'INTENT' | 'CONTRACT' | 'RENT_BILL' | 'REWARD'
  recordId: number
  bookingId: number | null
  contractId: number | null
  createdAt: string
  readAt: string | null
}
export interface OwnerInbox {
  notices: Page<OwnerNotice>
  unreadTotal: number
}
export type OwnerPanel =
  | { kind: 'offer' | 'visit'; id: number }
  | { kind: 'home'; home: OwnerHome }
  | { kind: 'offers' | 'requests' | 'notices' | 'housingCertification' }
export const ownerContext: InjectionKey<{ revision: Ref<number>; open: (panel: OwnerPanel) => void }> =
  Symbol('owner workspace')
export function useOwnerWorkspace() {
  const context = inject(ownerContext)
  if (!context) throw new Error('缺少房东工作台上下文')
  return context
}
export const ownerApi = '/api/owner/workspace'
export function useOwnerRead<T>(path: () => string, revision?: Ref<number>, keepPrevious = false) {
  const data = shallowRef<T | null>(null),
    error = ref(''),
    loading = ref(false),
    retry = ref(0)
  let generation = 0
  watch(
    [path, () => revision?.value, retry, () => user.value?.id],
    async ([url]) => {
      const current = ++generation
      error.value = ''
      if (!keepPrevious || !url) data.value = null
      loading.value = !!url
      if (!url) return
      try {
        const value = await request<T>(url)
        if (current === generation) data.value = value
      } catch (e) {
        if (current === generation) {
          data.value = null
          error.value = (e as Error).message
        }
      } finally {
        if (current === generation) loading.value = false
      }
    },
    { immediate: true },
  )
  onScopeDispose(() => {
    generation++
  })
  return {
    data,
    error,
    loading,
    reload: () => {
      retry.value++
    },
  }
}
export const homeName = (home: OwnerHome) => [home.title, home.unit].filter(Boolean).join(' · ')
export const homeLayout = (home: OwnerHome) =>
  [
    home.mode === 'WHOLE' ? '整租' : home.mode === 'ROOM' ? '分间' : '',
    home.area ? home.area + ' ㎡' : home.units > 1 ? home.units + ' 个出租对象' : '',
  ]
    .filter(Boolean)
    .join(' · ')
export const ownerClock = (value: string) =>
  businessDate(value, { hour: '2-digit', minute: '2-digit', hourCycle: 'h23' })
export const dayOf = (value: string) =>
  new Intl.DateTimeFormat('sv-SE', { timeZone: 'Asia/Shanghai' }).format(new Date(value))
export const offerStates: Record<string, string> = {
  PENDING: '待确认',
  ACTIVE: '已授权',
  REJECTED: '已拒绝',
  REVOKED: '已撤销',
  EXPIRED: '已到期',
}
export const ownerState = (status: string) =>
  offerStates[status] ??
  {
    REQUESTED: '待确认',
    ACCEPTED: '待付款',
    PAID: '待到场',
    ARRIVED: '已到场',
  }[status] ??
  stateName(status)
