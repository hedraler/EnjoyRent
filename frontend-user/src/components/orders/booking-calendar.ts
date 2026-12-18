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

const minute = 60_000
const dayLength = 24 * 60 * minute

/** 服务端校验到时刻，输入框只到分钟。开始向上、结束向下取整，避免把过期的分钟列为可选。 */
export function bookingWindow(now: number) {
  const earliest = now + 15 * minute
  const latest = now + 60 * dayLength
  return {
    earliest,
    latest,
    firstMinute: Math.ceil(earliest / minute) * minute,
    lastMinute: Math.floor(latest / minute) * minute,
    allows: (time: number) => time >= earliest && time <= latest,
  }
}

/** 默认从同一个北京时间取日期和小时。用户明确指定了日期时，只在该日仍可预约的区间内选取。 */
export function initialBookingStart(now: number, selectedDay = '') {
  const suggested = Math.floor(now / minute) * minute + 60 * minute
  if (!/^\d{4}-\d{2}-\d{2}$/.test(selectedDay)) return suggested

  const midnight = Date.parse(selectedDay + 'T00:00:00+08:00')
  if (!Number.isFinite(midnight) || dayKey(midnight) !== selectedDay) return suggested
  const { firstMinute, lastMinute } = bookingWindow(now)
  const endOfDay = midnight + dayLength - minute
  if (midnight > lastMinute || endOfDay < firstMinute) return suggested

  const preferred = Date.parse(selectedDay + 'T' + displayHour(suggested) + ':00+08:00')
  // 一小时后已跨日，若日历选中的是今天，优先留在当天的最后一个可用分钟。
  return preferred < firstMinute ? endOfDay : Math.min(preferred, lastMinute)
}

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
