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
  used: number
  expired: number
  status: string
  version: number
}
export interface Ticket {
  id: number
  campaignId: number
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
  USED: '已用',
  EXPIRED: '已过期',
}
export function couponFen(value: string) {
  if (!/^\d{1,10}(\.\d{1,2})?$/.test(value)) throw new Error('请输入金额，最多保留两位小数')
  const [whole, part = ''] = value.split('.')
  return Number(whole) * 100 + Number(part.padEnd(2, '0'))
}
