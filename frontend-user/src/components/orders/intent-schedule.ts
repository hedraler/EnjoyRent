import { businessDate } from '../../business-notices'
import { contractState } from '../../contracts'
import { stateName, type Intent } from '../../journey'

export const deadlineDay = (iso: string) =>
  businessDate(iso, { year: 'numeric', month: '2-digit', day: '2-digit' })
export const dayOfMonth = (iso: string) => deadlineDay(iso).split('/')[2]
export const dayTime = (iso: string) =>
  businessDate(iso, { hour: '2-digit', minute: '2-digit', hourCycle: 'h23' })
export const weekday = (iso: string) => businessDate(iso, { weekday: 'long' })
export const homeName = (i: Intent) => i.home?.community || i.home?.title || '出租单元 #' + i.unitId
export const canConfirm = (i: Intent, now: number) =>
  !i.contractId && i.status === 'DRAFT' && !i.tenantConfirmed && new Date(i.deadline).getTime() > now

export function stage(i: Intent, now: number) {
  if (i.status === 'DRAFT' && new Date(i.deadline).getTime() <= now) return '办理期限已过'
  if (i.contractId)
    return i.contractStatus === 'SIGNED'
      ? '双方已签署，待支付首租'
      : contractState(i.contractStatus || i.status)
  if (i.status === 'DRAFT') return i.tenantConfirmed ? '已提交，待房东确认' : '等待我提交成交凭证'
  return stateName(i.status)
}

export function scheduleDays(items: Intent[]) {
  const groups: { day: string; deadline: string; items: Intent[] }[] = []
  for (const item of items) {
    const day = deadlineDay(item.deadline)
    let last = groups.at(-1)
    if (last?.day !== day) {
      last = { day, deadline: item.deadline, items: [] }
      groups.push(last)
    }
    last.items.push(item)
  }
  return groups
}
