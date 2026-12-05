import type { Booking } from '../../journey'

const zone = 'Asia/Shanghai'
const dateFormat = new Intl.DateTimeFormat('en-CA', {
  timeZone: zone,
  year: 'numeric',
  month: '2-digit',
  day: '2-digit',
})
const hourFormat = new Intl.DateTimeFormat('zh-CN', {
  timeZone: zone,
  hour: '2-digit',
  minute: '2-digit',
  hourCycle: 'h23',
})
const weekFormat = new Intl.DateTimeFormat('zh-CN', { timeZone: zone, weekday: 'long' })

export function dayKey(value: string | number | Date) {
  const parts = dateFormat.formatToParts(new Date(value))
  return ['year', 'month', 'day'].map((key) => parts.find((p) => p.type === key)?.value).join('-')
}
export const displayHour = (value: string | number) => hourFormat.format(new Date(value))
export const displayWeek = (date: string) => weekFormat.format(new Date(date + 'T12:00:00+08:00'))
export function displayDate(day: string) {
  return Number(day.slice(5, 7)) + ' 月 ' + Number(day.slice(8)) + ' 日'
}
export function dateTime(value: string | null | undefined) {
  return value ? displayDate(dayKey(value)) + '　' + displayHour(value) : '—'
}
export function monthOffset(month: string, offset: number) {
  const [year, number] = month.split('-').map(Number)
  return new Date(Date.UTC(year!, number! - 1 + offset)).toISOString().slice(0, 7)
}
export function calendarDays(month: string) {
  const first = new Date(month + '-01T00:00:00Z')
  const preceding = (first.getUTCDay() + 6) % 7
  const daysInMonth = new Date(Date.UTC(first.getUTCFullYear(), first.getUTCMonth() + 1, 0)).getUTCDate()
  return Array.from({ length: Math.ceil((preceding + daysInMonth) / 7) * 7 }, (_, i) =>
    new Date(first.getTime() + (i - preceding) * 86_400_000).toISOString().slice(0, 10),
  )
}

export type BookingAction = 'new' | 'deposit' | 'arrival' | 'cancel' | 'refund' | 'explain'
export type BookingHome = Pick<
  Booking,
  'unitId' | 'unitName' | 'title' | 'community' | 'city' | 'district' | 'coverFileId'
>
export const actionTitles: Record<BookingAction, string> = {
  new: '预约看房',
  deposit: '支付预约款',
  arrival: '出示到场码',
  cancel: '取消看房预约',
  refund: '明确不租，全额退款',
  explain: '提交到场说明',
}
export function mayOpen(action: BookingAction, record: Booking | null) {
  if (action === 'new') return true
  if (!record) return false
  switch (action) {
    case 'deposit':
      return record.status === 'ACCEPTED'
    case 'arrival':
      return record.status === 'PAID'
    case 'cancel':
      return ['REQUESTED', 'ACCEPTED', 'PAID'].includes(record.status)
    case 'refund':
      return record.status === 'ARRIVED' && record.paymentStatus === 'PAID'
    case 'explain':
      return ['PAID', 'REVIEW', 'ARRIVED'].includes(record.status)
  }
}
export const depositAmount = (fen: number) => '¥' + (fen / 100).toFixed(2)
