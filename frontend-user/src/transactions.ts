import type { Page } from './types'

export interface Entry {
  id: number
  name: string
  perspective: 'OWNER' | 'TENANT' | 'WALLET'
  origin: 'DEPOSIT' | 'RENT' | 'WALLET'
  kind: string
  at: string
  status: string
  reference: string
  original: string | null
  refId: number
  bookingId: number | null
  contractId: number | null
  billId: number | null
  amountFen: number
  availableDelta: number
  frozenDelta: number
  grossFen: number | null
  creditFen: number
  discountFen: number
  couponId: number | null
}

export interface Statement extends Page<Entry> {
  incomeFen: number
  expenseFen: number
  netFen: number
  walletReady: boolean
}

const amount = new Intl.NumberFormat('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
export function cny(fen: number, signed = true) {
  const sign = fen < 0 ? '−' : signed && fen > 0 ? '+' : ''
  return sign + '¥' + amount.format(Math.abs(fen) / 100)
}
const day = new Intl.DateTimeFormat('zh-CN', {
  timeZone: 'Asia/Shanghai', year: 'numeric', month: 'long', day: 'numeric', weekday: 'short',
})
const clock = new Intl.DateTimeFormat('zh-CN', {
  timeZone: 'Asia/Shanghai', hour: '2-digit', minute: '2-digit', second: '2-digit', hourCycle: 'h23',
})
export function timeOf(entry: Entry) { return clock.format(new Date(entry.at)) }
export function grouped(rows: Entry[]) {
  const groups = new Map<string, Entry[]>()
  for (const row of rows) {
    const key = day.format(new Date(row.at))
    const group = groups.get(key)
    if (group) group.push(row)
    else groups.set(key, [row])
  }
  return Array.from(groups, ([date, items]) => ({ date, items }))
}
export function related(entry: Entry) {
  if (entry.perspective === 'WALLET') return '/wallet'
  const owner = entry.perspective === 'OWNER'
  if (entry.contractId) return owner
    ? { path: '/owner/contracts', query: { id: entry.contractId, bill: entry.billId } }
    : { path: '/orders', query: { kind: 'leases', id: entry.contractId, view: 'bill', billId: entry.billId } }
  return owner
    ? { path: '/owner/bookings', query: { id: entry.bookingId } }
    : { path: '/orders', query: { kind: 'bookings', id: entry.bookingId } }
}
export function referenceName(e: Entry) {
  if (e.origin === 'WALLET') return '钱包流水 #' + e.refId
  return e.billId ? '租金账单 #' + e.billId : '预约 #' + e.bookingId
}
