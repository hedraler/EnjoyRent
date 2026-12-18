import type { Page } from './types'
export interface Source {
  touchId: number
  postId: number
  cooperationId: number
  creatorUserId: number
  arrivalFen: number
  dealFen: number
  feePerMille: number
  rulesVersion: string
}
export interface Booking {
  reviewBlocked?: boolean
  id: number
  unitId: number
  unitName?: string | null
  propertyId: number
  tenantUserId: number
  ownerUserId: number
  title: string
  address: string | null
  startsAt: string
  status: string
  version: number
  source: Source | null
  arrivalReservationId: number | null
  paymentDeadline: string | null
  paymentStatus: string
  arrivedAt: string | null
  reviewReason: string
  createdAt: string
  noShowReportedAt?: string | null
  reschedule?: { proposedByUserId: number; startsAt: string; reason: string } | null
}
export interface Intent {
  reviewBlocked?: boolean
  id: number
  bookingId: number
  unitId: number
  tenantUserId: number
  ownerUserId: number
  status: string
  version: number
  deadline: string
  ownerConfirmed: boolean
  tenantConfirmed: boolean
  contractId?: number | null
  ownerEvidence: number[]
  tenantEvidence: number[]
  source: Source | null
  reviewReason: string
}
export interface Reward {
  id: number
  version: number
  reviewBlocked: boolean
  bookingId: number
  intentId: number | null
  kind: string
  ownerUserId: number
  creatorUserId: number
  grossFen: number
  feeFen: number
  netFen: number
  status: string
  eligibleAt: string
  reason: string
  reversed: boolean
}
export const emptyPage = <T>(): Page<T> => ({ items: [], page: 1, size: 10, total: 0 })
export const stateName = (status: string) =>
  ({
    REQUESTED: '待房东接受',
    ACCEPTED: '待付预约款',
    PAID: '待到场',
    ARRIVED: '有效到场',
    CANCELLED: '已取消',
    EXPIRED: '已到期',
    REVIEW: '人工核查中',
    NO_SHOW: '核实无故爽约',
    PENDING: '待处理',
    ACTIVE: '生效中',
    REJECTED: '未通过',
    REVOKED: '已撤销',
    DRAFT: '待双方确认',
    DISPUTED: '争议冻结',
    ENDED: '租赁已结束',
    WAITING: '异议期',
    SETTLED: '已模拟结算',
    NONE: '未付款',
    REFUNDED: '已全额退款',
    RENT_CREDIT: '已抵首租',
    COMPENSATED: '已补偿房东',
  })[status] ?? status
