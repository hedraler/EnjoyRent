export interface Offer {
  id: number
  name: string
  thresholdFen: number
  discountFen: number
  claimStart: string
  claimEnd: string
  useUntil: string
  state: string
  claimId: string | null
}
export interface Campaign
  extends Pick<
    Offer,
    'id' | 'name' | 'thresholdFen' | 'discountFen' | 'claimStart' | 'claimEnd' | 'useUntil'
  > {
  ownerId: number
  total: number
  remaining: number
  claimed: number
  stage: string
  accepting: number | null
  processing: number | null
  stoppedAt: string | null
  used: number
  expired: number
  status: string
  version: number
}
export interface Ticket {
  id: number
  campaignId: number
  billId: number | null
  contractId: number | null
  usedAt: string | null
  ownerId: number
  ownerName: string
  name: string
  thresholdFen: number
  discountFen: number
  useUntil: string
  status: string
}
export interface ClaimResult {
  claimId: string | null
  status: string
  couponId: number | null
  reason: string | null
}
export const ticketStates: Record<string, string> = {
  ALL: '全部',
  AVAILABLE: '可用',
  USED: '已使用',
  EXPIRED: '已过期',
}
export function couponFen(value: string) {
  if (!/^\d{1,10}(\.\d{1,2})?$/.test(value)) throw new Error('请输入金额，最多保留两位小数')
  const [whole, part = ''] = value.split('.')
  return Number(whole) * 100 + Number(part.padEnd(2, '0'))
}

export interface Activity extends Omit<Offer, 'claimId'> {
  ownerId: number
  ownerName: string
  remaining: number | null
}
export interface CampaignFeed {
  items: Activity[]
  page: number
  size: number
  total: number
  claims: Record<number, ClaimResult>
  serverTime: string
}
export interface CouponOption {
  ticket: Ticket
  eligible: boolean
  reasonCode: string
  reason: string
  actualDiscountFen: number
  payableFen: number
}
export interface CouponOptions {
  billId: number
  amountFen: number
  creditFen: number
  payableFen: number
  serverTime: string
  eligibleCount: number
  items: CouponOption[]
  page: number
  size: number
  total: number
}
export const stages: Record<string, string> = {
  DRAFT: '草稿', PREPARING: '发布中', UPCOMING: '待开抢', AVAILABLE: '进行中', SOLD_OUT: '已抢完',
  ENDED: '已结束', STOPPED: '提前停止', PAUSED: '暂停领取', PROCESSING: '处理中',
  SUCCESS: '已领取', CLAIMED: '已领取', FAILED: '领取失败',
}
export function countdown(remainingMs: number) {
  const seconds = Math.max(0, Math.ceil(remainingMs / 1000))
  const pad = (n: number) => String(n).padStart(2, '0')
  const days = Math.floor(seconds / 86400)
  return (days ? days + '天 ' : '') + [Math.floor(seconds / 3600) % 24, Math.floor(seconds / 60) % 60, seconds % 60].map(pad).join(':')
}
