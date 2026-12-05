import { inclusiveEnd, type LeaseContract, type RentBill } from '../../contracts'

const currency = new Intl.NumberFormat('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
export const amount = (fen: number) => '¥' + currency.format(fen / 100)
export const dotted = (date: string) => date.replaceAll('-', '.')
export const range = (start: string, exclusiveEnd: string) =>
  dotted(start) + ' — ' + dotted(inclusiveEnd(exclusiveEnd))
export const homeTitle = (c: LeaseContract) => c.home?.community || c.home?.title || '出租单元 #' + c.unitId
export const periodLabel = (b: RentBill) => (b.periodNo === 1 ? '首期租金' : '第 ' + b.periodNo + ' 期租金')
export function billState(c: LeaseContract, b: RentBill) {
  if (b.status === 'PAID') return '已支付'
  if (b.status === 'CANCELLED') return '已关闭'
  if (c.status === 'DISPUTED') return '争议处理中'
  if (c.status === 'PENDING_SIGNATURE') return '待签署'
  return b.periodNo === 1 ? '待付首租' : '待支付'
}

export function shanghaiTime(value: string, options: Intl.DateTimeFormatOptions) {
  return new Intl.DateTimeFormat('zh-CN', { timeZone: 'Asia/Shanghai', ...options }).format(new Date(value))
}
export const shortTime = (value: string) =>
  shanghaiTime(value, { month: 'long', day: 'numeric', hour: '2-digit', minute: '2-digit', hour12: false })
export const monthDay = (value: string) =>
  Number(value.slice(5, 7)) + ' 月 ' + Number(value.slice(8, 10)) + ' 日'

export function monthIndex(value: string) {
  return Number(value.slice(0, 4)) * 12 + Number(value.slice(5, 7)) - 1
}

// Each calendar month occupies one column; position days within their actual month length.
export function monthPosition(date: string) {
  const [year, month, day] = date.split('-').map(Number)
  const days = new Date(Date.UTC(year!, month!, 0)).getUTCDate()
  return monthIndex(date) + (day! - 1) / days
}
