import { onMounted, onUnmounted, ref, shallowRef } from 'vue'
import { usePageRead } from './page-reads'
import { emptyPage } from './journey'
import { localTime } from './types'

export interface Account {
  id: number
  username: string
  roles: string[]
  enabled: boolean
  revision: number
  createdAt: string
}
export interface ModeratedPost {
  id: number
  authorUserId: number
  author: string
  title: string
  body: string
  photoFileIds: number[]
  cooperationId: number | null
  createdAt: string
  status: 'PUBLIC' | 'HIDDEN'
  hiddenReason: string | null
  version: number
}
export interface Partnership {
  id: number
  ownerUserId: number
  owner: string
  creatorUserId: number
  creator: string
  propertyId: number
  unitId: number
  arrivalFen: number
  dealFen: number
  status: string
  expiresAt: string
  createdAt: string
  reason: string
}
export function queryId(value: unknown) {
  if (typeof value !== 'number' && (typeof value !== 'string' || !/^[1-9]\d*$/.test(value))) return
  const id = Number(value)
  return Number.isSafeInteger(id) && id > 0 ? id : undefined
}

export const subjectNames: Record<string, string> = {
  BOOKING: '预约',
  POST: '帖子',
  CASE: '工单',
  ACCOUNT: '账号',
  INTENT: '意向',
  CONTRACT: '合同',
  REWARD: '奖励',
  COOPERATION: '推广合作',
  PROPERTY: '房源',
  CREATOR_APPLICATION: '创作者申请',
  OWNER_APPLICATION: '身份申请',
  HOUSING_APPLICATION: '产权申请',
  COMMENT: '评论',
  BILL: '账单',
  RENT_BILL: '租金账单',
  COUPON: '优惠券',
  USER: '用户',
}
export const actions: Record<string, string> = {
  APPROVE: '通过',
  REJECT: '拒绝',
  REVIEW: '审核',
  RESOLVE: '结案',
  DISABLE: '停用',
  ENABLE: '启用',
  HIDE: '隐藏',
  REGISTER: '注册',
  CREATE: '创建',
  PUBLISH: '发布',
  ACCEPT: '接受',
  CANCEL: '取消',
  REVERSE: '冲正',
  VERIFY: '核验',
  END_MANUALLY: '人工终止',
  EXPLANATION: '提交说明',
  REPORT: '提交举报',
  MQ_TIMEOUT_CHECK: '预约超时复核',
  RESCHEDULE_REQUEST: '提议改约',
  RESCHEDULE_ACCEPTED: '同意改约',
  RESCHEDULE_REJECTED: '拒绝改约',
  RESCHEDULE_WITHDRAWN: '撤回改约',
  REVIEW_REFUND: '核查退款',
  REVIEW_ARRIVED: '核实到场',
  REVIEW_NO_SHOW: '核实爽约',
  PAY: '模拟付款',
  REFUND: '退款',
  DISPUTE: '提出异议',
  SETTLE: '模拟结算',
  EXPIRE: '到期',
  SIMULATED_PAYMENT: '模拟付款',
  SIMULATED_PAY: '模拟付款',
  RESCHEDULE: '直接改约',
  SIMULATED_REFUND: '模拟退款',
  RESOLVE_CASE: '工单结案',
  BOOKING_ACCEPTED: '接受预约',
  TOP_UP: '模拟充值',
  READ: '标记已读',
  CONFIRM: '确认',
  AGREE: '同意',
  APPLY: '申请',
  SUBMIT: '提交',
  ACTIVATE: '生效',
  WITHDRAW: '撤回',
}
export function destination(subject: { subjectType: string; subjectId: number }) {
  const urls: Record<string, string> = {
    POST: '/posts?id=',
    PROPERTY: '/admin?tab=properties&id=',
    COOPERATION: '/cooperations?id=',
    ACCOUNT: '/accounts?id=',
    CASE: '/service?tab=cases&id=',
    BOOKING: '/bookings?id=',
    INTENT: '/bookings?tab=intents&id=',
    REWARD: '/bookings?tab=rewards&id=',
    CONTRACT: '/contracts?id=',
  }
  return subject.subjectId > 0 && urls[subject.subjectType]
    ? urls[subject.subjectType] + subject.subjectId
    : ''
}

/** Only the newest query can update a view, including its loading and error states. */
export function useAdminQueue<T>(path: string, filters: () => Record<string, unknown>) {
  const request = usePageRead()
  const result = shallowRef(emptyPage<T>())
  const loading = ref(true)
  const error = ref('')
  let sequence = 0
  let controller: AbortController | undefined
  async function load(page = 1) {
    const generation = ++sequence
    controller?.abort()
    controller = new AbortController()
    error.value = ''
    loading.value = true
    const params = new URLSearchParams({ page: String(page) })
    try {
      for (const [key, value] of Object.entries(filters())) {
        if (value === undefined || value === '' || value === null) continue
        if (['id', 'cooperationId', 'userId'].includes(key) && !queryId(value))
          throw new Error('编号应为正整数')
        params.set(key, String(value))
      }
      const response = await request<ReturnType<typeof emptyPage<T>>>(path + '?' + params, {
        signal: controller.signal,
      })
      if (generation !== sequence) return
      if (
        !response.items.length &&
        page > 1 &&
        response.size > 0 &&
        response.total <= (page - 1) * response.size
      ) {
        await load(Math.max(1, Math.ceil(response.total / response.size)))
        return
      }
      result.value = response
    } catch (e) {
      if (generation === sequence) error.value = (e as Error).message
    } finally {
      if (generation === sequence) loading.value = false
    }
  }
  onMounted(() => load())
  onUnmounted(() => {
    sequence++
    controller?.abort()
  })
  return { result, loading, error, load }
}

/** 仅解释改约服务写入的两段标准 UTC 时间。保留说明原文，其他类型的内容照原样呈现。 */
export function auditDescription(action: string, detail: string) {
  if (
    ![
      'RESCHEDULE',
      'RESCHEDULE_REQUEST',
      'RESCHEDULE_ACCEPTED',
      'RESCHEDULE_REJECTED',
      'RESCHEDULE_WITHDRAWN',
    ].includes(action)
  )
    return detail
  const pair =
    /^(\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d+)?Z) → (\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d+)?Z)(，[\s\S]*)?$/.exec(
      detail,
    )
  if (!pair || !Number.isFinite(Date.parse(pair[1])) || !Number.isFinite(Date.parse(pair[2]))) return detail
  const effective = action === 'RESCHEDULE' || action === 'RESCHEDULE_ACCEPTED'
  return (
    '原定 ' +
    localTime(pair[1]) +
    ' → ' +
    (effective ? '改至 ' : '提议 ') +
    localTime(pair[2]) +
    '（北京时间）' +
    (pair[3] || '')
  )
}
