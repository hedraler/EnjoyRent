import { stateName, type Intent } from '../../journey'

export type FilterKind = 'property' | 'tenant'
export interface IntentOption {
  id: number
  name: string
  description: string
  activityAt: string | null
  photoFileId: number | null
  bookingStatus: string | null
}
export type IntentFilters = Record<FilterKind, IntentOption | null>
export interface OptionPage {
  snapshotToken: string
  items: IntentOption[]
  page: number
  size: number
  total: number
  scopeTotal: number
}
export const filterNames = { property: '房源', tenant: '租客' }
export const intentHome = (i: Intent) => i.home?.community || i.home?.title || '出租对象 #' + i.unitId
export function intentPhase(i: Intent) {
  if (i.status !== 'DRAFT') return stateName(i.status)
  if (Date.parse(i.deadline) <= Date.now()) return '办理期限已过'
  if (i.contractId) return !i.ownerSignedAt ? '待我签署' : !i.tenantSignedAt ? '待租客签署' : '待首租支付'
  return i.ownerConfirmed ? '待租客确认' : '待我确认'
}
