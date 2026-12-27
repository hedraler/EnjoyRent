export const subjects = {
  POST: '社区帖子', PROPERTY: '出租房源', BOOKING: '看房预约', INTENT: '成交意向', REWARD: '推荐奖励',
}
export type Subject = keyof typeof subjects
export interface Receipt {
  id: number
  reporterUserId: number
  subjectType: Subject
  subjectId: number
  unitId?: number | null
  reason: string
  evidenceFileIds: number[]
  status: 'OPEN' | 'CLOSED'
  resolution: string | null
  createdAt: string
}
