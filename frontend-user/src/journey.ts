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
export interface Cooperation {
  id: number
  unitId: number
  ownerUserId: number
  creatorUserId: number
  arrivalFen: number
  arrivalFeeFen: number
  arrivalNetFen: number
  dealFen: number
  dealFeeFen: number
  dealNetFen: number
  expiresAt: string
  status: string
  version: number
  reason: string
}
/** 精确分页保留总数。快速检索未读完时只返回经复核的下一页标记。 */
export type PostPage = Omit<Page<Post>, 'total'> & (
  | { total: number; hasNext?: boolean }
  | { total?: undefined; hasNext: boolean }
)
export interface Post {
  id: number
  authorUserId: number
  authorUsername?: string
  title: string
  body: string
  /** 服务端解析后的展示图片：帖子原图优先、公开房源照片兜底，空列表表示文字帖。 */
  photoFileIds: number[]
  cooperationId: number | null
  unitId: number | null
  propertyId: number | null
  cardActive: boolean
  status: string
  version: number
  createdAt: string
  province?: string
  city?: string
  district?: string
  rentalMode?: string
  community?: string
  unitName?: string
  unitArea?: number | null
  monthlyRentFen?: number | null
  postViewed?: boolean
  propertyViewed?: boolean
}
export interface Booking {
  community: string
  unitName: string
  city: string
  district: string
  coverFileId: number | null
  depositFen: number
  acceptedAt: string | null
  id: number
  unitId: number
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
  arrivalReleaseStatus?: 'PENDING' | 'REVIEW' | 'DONE'
  paymentDeadline: string | null
  paymentStatus: string
  arrivedAt: string | null
  reschedule?: { proposedByUserId: number; startsAt: string; reason: string } | null
  reviewReason: string
  createdAt: string
}
export interface Intent {
  id: number
  ownerName?: string
  tenantName?: string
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
  home?: {
    title: string
    community: string
    unitName: string
    city: string
    district: string
    coverFileId: number | null
  }
  contractStatus?: string | null
  ownerSignedAt?: string | null
  tenantSignedAt?: string | null
  firstBillId?: number | null
  ownerEvidence: number[]
  tenantEvidence: number[]
  source: Source | null
  reviewReason: string
}
export interface Reward {
  id: number
  version: number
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
/** 元输入转换为安全整数分，拒绝浮点隐式截断与科学计数法。 */
export function toFen(value: string) {
  if (!/^\d{1,7}(\.\d{1,2})?$/.test(value)) throw new Error('金额最多两位小数')
  const [whole, fraction = ''] = value.split('.')
  const result = Number(whole) * 100 + Number(fraction.padEnd(2, '0'))
  if (result > 100000000) throw new Error('奖励金额超出范围')
  return result
}
