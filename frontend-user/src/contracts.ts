import { post } from './api'
/** 平台合同及分期账单，金额以整数分表示，合同结束日期为不含当天。 */
export interface RentBill {
  id: number
  periodNo: number
  periodStart: string
  periodEnd: string
  dueAt: string
  amountFen: number
  status: string
  paidAt: string | null
  creditFen: number
  paidFen: number
  paymentId: number | null
  couponId?: number | null
  couponDiscountFen?: number
}
export interface LeaseContract {
  id: number
  intentId: number
  bookingId: number
  unitId: number
  ownerUserId: number
  tenantUserId: number
  ownerUsername: string
  tenantUsername: string
  monthlyRentFen: number
  startDate: string
  endDate: string
  termMonths: number
  paymentCycleMonths: number
  bodyText: string
  bodySha256: string
  status: string
  version: number
  deadline: string
  ownerSignedAt: string
  tenantSignedAt: string | null
  tenantSignature: string | null
  availableCreditFen: number
  bills: RentBill[]
  home?: {
    title: string
    community: string
    unitName: string
    city: string
    district: string
    coverFileId: number | null
  }
}
/** 日期区间的右端转换为用户看到的最后一天，避免浏览器时区导致偏移。 */
export function inclusiveEnd(end: string) {
  const date = new Date(`${end}T00:00:00Z`)
  date.setUTCDate(date.getUTCDate() - 1)
  return date.toISOString().slice(0, 10)
}
/** 按最早未付账单和合同阶段决定是否展示主动支付，实际金额仍由服务器决定。 */
export function canPayBill(
  contract: LeaseContract,
  bill: RentBill,
  userId: number,
  enabled: boolean,
  now = Date.now(),
) {
  if (!enabled || contract.tenantUserId !== userId || bill.status !== 'PENDING') return false
  if (contract.bills.some((prior) => prior.periodNo < bill.periodNo && prior.status !== 'PAID')) return false
  return bill.periodNo === 1
    ? contract.status === 'SIGNED' && new Date(contract.deadline).getTime() > now
    : ['ACTIVE', 'ENDED'].includes(contract.status)
}
export const contractState = (value: string) =>
  ({
    PENDING_SIGNATURE: '待租客签署',
    SIGNED: '待付首期租金',
    ACTIVE: '租赁中',
    CANCELLED: '已取消',
    EXPIRED: '邀请已到期',
    DISPUTED: '争议处理中',
    ENDED: '租期已结束',
  })[value] ?? value

export function billCredit(contract: LeaseContract, bill: RentBill) {
  if (bill.status === 'PAID') return bill.creditFen
  return bill.periodNo === 1 && bill.status === 'PENDING' ? contract.availableCreditFen : 0
}
export function signContract(contract: LeaseContract) {
  return post<LeaseContract>(`/api/contracts/${contract.id}/sign`, { version: contract.version, bodySha256: contract.bodySha256 })
}
export function payRentBill(id: number, requestId: string, expectedDepositCredit?: boolean, couponId?: number, expectedPaidFen?: number) {
  return post<LeaseContract>(`/api/demo/rent-bills/${id}/pay`, { requestId, expectedDepositCredit, couponId, expectedPaidFen })
}
