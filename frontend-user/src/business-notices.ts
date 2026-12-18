import { computed, onMounted, onScopeDispose, ref, watch, type Ref } from 'vue'
import type { LocationQuery } from 'vue-router'
import { request } from './api'
import { canPayBill, contractState, inclusiveEnd, type LeaseContract, type RentBill } from './contracts'
import { stateName, type Booking, type Intent } from './journey'
import { localTime, type Page } from './types'

export interface BusinessNotice {
  id: number
  title: string
  intro: string
  kind: 'BOOKING' | 'INTENT' | 'CONTRACT' | 'RENT_BILL' | 'WORKSPACE' | 'CASE'
  caseId?: number | null
  workspace: string | null
  createdAt: string
  readAt: string | null
}
export interface Inbox extends Page<BusinessNotice> {
  unreadTotal: number
}
export interface NoticeHome {
  title: string
  unit: string
  city: string
  district: string
  community: string
  photoId: number | null
  owner: string
}
export interface Letter {
  notice: BusinessNotice
  body: string
  home: NoticeHome
  booking: Booking
  intent: Intent | null
  contract: LeaseContract | null
  billId: number | null
  depositFen: number
  deposits: { id: number; kind: string; amountFen: number; reason: string; createdAt: string }[]
  paymentsEnabled: boolean
}
export type RecordKind = 'booking' | 'contract' | 'bill' | 'intent'
export interface Destination {
  kind: RecordKind
  id: number
}
export interface Step extends Destination {
  label: string
  status: string
  note: string
  tone: 'due' | 'done' | 'closed'
}
const amountFormat = new Intl.NumberFormat('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
export const amount = (fen: number) => '¥' + amountFormat.format(fen / 100)
export const businessDate = (value: string | number, options: Intl.DateTimeFormatOptions) =>
  new Intl.DateTimeFormat('zh-CN', { timeZone: 'Asia/Shanghai', ...options }).format(new Date(value))
const calendar = new Intl.DateTimeFormat('zh-CN', {
  timeZone: 'Asia/Shanghai',
  month: 'numeric',
  day: 'numeric',
})
export const monthDay = (value: string) => {
  const parts = calendar.formatToParts(new Date(value))
  return `${parts.find((p) => p.type === 'month')!.value}月${parts.find((p) => p.type === 'day')!.value}日`
}
export const timestamp = (value: string) =>
  `${monthDay(value)} ${businessDate(value, { hour: '2-digit', minute: '2-digit', hourCycle: 'h23' })}`
export const periodLabel = (bill: RentBill) => `第 ${String(bill.periodNo).padStart(2, '0')} 期`
export function positiveId(value: unknown) {
  const n = typeof value === 'string' && /^\d+$/.test(value) ? Number(value) : 0
  return Number.isSafeInteger(n) && n > 0 ? n : 0
}
export function inboxQuery(query: LocationQuery) {
  const retained: Record<string, string> = {}
  if (positiveId(query.page) > 1) retained.page = String(positiveId(query.page))
  if (query.unread === '1') retained.unread = '1'
  return retained
}
export function recordLink(noticeId: number, target: Destination, query: LocationQuery) {
  return { path: `/service/notices/${noticeId}/${target.kind}/${target.id}`, query: inboxQuery(query) }
}
export const firstBill = (contract: LeaseContract) => contract.bills.find((b) => b.periodNo === 1)
export const hasTime = (deadline: string | null, now: number) =>
  !!deadline && new Date(deadline).getTime() > now
export const canPayBooking = (l: Letter, now: number) =>
  l.paymentsEnabled && l.booking.status === 'ACCEPTED' && hasTime(l.booking.paymentDeadline, now)
export function bookingStatus(b: Booking, now: number) {
  if (b.status === 'ACCEPTED' && b.paymentDeadline && !hasTime(b.paymentDeadline, now)) return '预约已超时'
  if (b.status === 'PAID') return '预约款已付'
  if (b.status === 'EXPIRED') return '预约已超时'
  return stateName(b.status)
}
export const depositDescription = (status: string) =>
  status === 'PAID' ? '预约款已支付' : status === 'NONE' ? '未产生付款' : stateName(status)
export function nextStep(l: Letter, userId: number, now: number): Step | null {
  const b = l.booking,
    c = l.contract
  if (l.notice.kind === 'BOOKING') {
    const dest = { kind: 'booking' as const, id: b.id }
    if (canPayBooking(l, now))
      return {
        ...dest,
        label: `去支付预约款 ${amount(l.depositFen)}`,
        status: '待支付预约款',
        note: `${timestamp(b.paymentDeadline!)} 前支付`,
        tone: 'due',
      }
    if (b.status === 'PAID')
      return {
        ...dest,
        label: '查看看房安排',
        status: '预约款已付',
        note: timestamp(b.startsAt),
        tone: 'done',
      }
    const note =
      b.status === 'ACCEPTED' && hasTime(b.paymentDeadline, now) && !l.paymentsEnabled
        ? '当前环境未开放模拟支付'
        : depositDescription(b.paymentStatus)
    return { ...dest, label: '查看预约记录', status: bookingStatus(b, now), note, tone: 'closed' }
  }
  if (c) {
    const base = { kind: 'contract' as const, id: c.id }
    const first = firstBill(c)
    if (l.notice.kind === 'RENT_BILL') {
      const bill = c.bills.find((item) => item.id === l.billId)
      if (bill) {
        const payable = canPayBill(c, bill, userId, l.paymentsEnabled, now)
        const paid = bill.status === 'PAID'
        return {
          kind: 'bill',
          id: bill.id,
          label: payable ? '去缴本期租金' : '查看账单明细',
          status: paid ? '本期已缴清' : bill.status === 'PENDING' ? '本期租金待付' : '账单已关闭',
          note: `${periodLabel(bill)} · ${l.home.title}`,
          tone: payable ? 'due' : paid ? 'done' : 'closed',
        }
      }
      return null
    }
    if (c.status === 'PENDING_SIGNATURE' && hasTime(c.deadline, now))
      return {
        ...base,
        label: '查看并签署合同',
        status: '待本人签署',
        note: `签约及首付截止 ${timestamp(c.deadline)}`,
        tone: 'due',
      }
    if (c.status === 'SIGNED' && first && hasTime(c.deadline, now))
      return {
        kind: 'bill',
        id: first.id,
        label: canPayBill(c, first, userId, l.paymentsEnabled, now) ? '去支付首期租金' : '查看首期账单',
        status: '首期租金待付',
        note: l.paymentsEnabled ? `${timestamp(c.deadline)} 前支付` : '当前环境未开放模拟支付',
        tone: 'due',
      }
    if (c.status === 'ACTIVE' || c.status === 'ENDED')
      return {
        ...base,
        label: '查看租赁合同',
        status: c.status === 'ACTIVE' ? '合同已生效' : '租期已结束',
        note: '可查看签署记录与分期账单',
        tone: 'done',
      }
    const expired = ['SIGNED', 'PENDING_SIGNATURE'].includes(c.status) && !hasTime(c.deadline, now)
    return {
      ...base,
      label: '查看合同记录',
      status: expired ? '邀请已到期' : contractState(c.status),
      note: `合同 #${c.id}`,
      tone: 'closed',
    }
  }
  if (l.notice.kind === 'INTENT' && l.intent)
    return {
      kind: 'intent',
      id: l.intent.id,
      label: '查看成交意向',
      status: stateName(l.intent.status),
      note: `意向 #${l.intent.id}`,
      tone: 'closed',
    }
  return null
}

export function letterFacts(l: Letter) {
  const c = l.contract
  const bill = c?.bills.find((b) => b.id === l.billId)
  if (bill)
    return {
      highlights: [
        ['账单金额', amount(bill.amountFen)],
        ['账单期数', String(bill.periodNo).padStart(2, '0'), '期'],
      ],
      fields: [
        ['账单期间', `${bill.periodStart} 至 ${inclusiveEnd(bill.periodEnd)}`],
        ['应付日期', timestamp(bill.dueAt)],
        ['账单编号', '#' + bill.id],
      ],
    }
  if (c)
    return {
      highlights: [
        ['约定月租', amount(c.monthlyRentFen)],
        ['租赁期限', String(c.termMonths), '个月'],
      ],
      fields: [
        ['租赁期间', `${c.startDate} 至 ${inclusiveEnd(c.endDate)}`],
        ['付款周期', `每 ${c.paymentCycleMonths} 个月一期`],
        ['合同编号', '#' + c.id],
      ],
    }
  const date = l.booking.startsAt
  return {
    highlights: [
      [
        '看房日期',
        businessDate(date, { month: '2-digit', day: '2-digit' }).replace('/', '.'),
        businessDate(date, { weekday: 'short' }),
      ],
      ['到访时间', businessDate(date, { hour: '2-digit', minute: '2-digit', hourCycle: 'h23' })],
    ],
    fields: l.intent
      ? [
          ['关联预约', '#' + l.booking.id],
          ['意向截止', localTime(l.intent.deadline)],
          ['意向编号', '#' + l.intent.id],
        ]
      : [
          ['预约款', amount(l.depositFen)],
          ...(l.booking.paymentDeadline ? [['付款截止', timestamp(l.booking.paymentDeadline)]] : []),
          ['预约编号', '#' + l.booking.id],
        ],
  }
}

// 从具体通知重新读取权威记录，防止切换通知时较慢的旧响应覆盖当前详情。
export function useBusinessLetter(id: Readonly<Ref<number>>) {
  const letter = ref<Letter | null>(null),
    loading = ref(false),
    error = ref('')
  const now = ref(Date.now())
  let generation = 0
  async function reload(clear = false) {
    const version = ++generation
    if (clear) letter.value = null
    error.value = ''
    loading.value = !!id.value
    if (!id.value) return
    try {
      const result = await request<Letter>(`/api/me/business-notices/${id.value}`)
      if (version === generation) letter.value = result
    } catch (e) {
      if (version === generation) {
        error.value = (e as Error).message
        letter.value = null
      }
    } finally {
      if (version === generation) loading.value = false
    }
  }
  watch(id, () => void reload(true), { immediate: true })
  function onFocus() {
    if (id.value) void reload()
  }
  const tick = window.setInterval(() => {
    now.value = Date.now()
  }, 1000)
  onMounted(() => window.addEventListener('focus', onFocus))
  onScopeDispose(() => {
    generation++
    clearInterval(tick)
    window.removeEventListener('focus', onFocus)
  })
  const facts = computed(() => (letter.value ? letterFacts(letter.value) : null))
  return { letter, error, loading, now, facts, reload }
}
