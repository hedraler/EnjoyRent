<script setup lang="ts">
import ReportButton from '../ReportButton.vue'
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { post, request, user } from '../../api'
import type { Booking } from '../../journey'
import type { ReceptionBooking } from '../../owner-reception'
import { ownerState } from '../../owner-workspace'
import { money } from '../../types'
import { dateTime, dayKey, displayDate, displayHour, displayWeek } from '../orders/booking-calendar'
import OutlineIcon from '../OutlineIcon.vue'
import OwnerHomePhoto from '../OwnerHomePhoto.vue'
import ReceptionLinks from './ReceptionLinks.vue'
import BookingReschedule from '../orders/BookingReschedule.vue'

type Action = 'accept' | 'verify' | 'cancel' | 'explanations'
const props = defineProps<{ record: ReceptionBooking; latestArrival?: Booking; now: Date; startVerify?: boolean; hasNext: boolean }>()
const rescheduleNotice = ref('')
const emit = defineEmits<{ updated: [record: Booking]; next: []; schedule: []; busy: [value: boolean] }>()
const stage = ref<Action | null>(null),
  receipt = ref<Action | null>(null)
const formVersion = ref(props.record.version)
const reason = ref(''),
  code = ref(''),
  error = ref(''),
  busy = ref(false),
  uncertain = ref<{ action: Action; version: number; reason: string } | null>(null)
let active = true
onBeforeUnmount(() => {
  active = false
})

const tenant = computed(() => props.record.tenantName || '租客 #' + props.record.tenantUserId)
const start = computed(() => Date.parse(props.record.startsAt))
const windowStart = computed(() => start.value - 15 * 60000)
const windowEnd = computed(() => start.value + 30 * 60000)
const canVerify = computed(
  () => props.now.getTime() >= windowStart.value && props.now.getTime() <= windowEnd.value,
)
const canExplain = computed(
  () =>
    ['PAID', 'ARRIVED', 'REVIEW'].includes(props.record.status) &&
    (!!props.record.arrivedAt || props.now.getTime() >= windowEnd.value),
)
const mayCancel = computed(() => ['REQUESTED', 'ACCEPTED', 'PAID'].includes(props.record.status))
const reserve = computed(() => props.record.source?.arrivalFen ?? 0)
const paid = computed(() => props.record.paymentStatus === 'PAID')
const deposit = computed(() =>
  Number.isSafeInteger(props.record.depositFen) ? '¥' + money(props.record.depositFen) : '待查询',
)
const source = computed(() => (props.record.source ? '创作者推荐' : '自然预约'))
const payment = computed(
  () =>
    ({
      PAID: '已支付',
      NONE: '未付款',
      REFUNDED: '已全额退款',
      RENT_CREDIT: '已抵首租',
      COMPENSATED: '已补偿房东',
    })[props.record.paymentStatus] || '待确认',
)
const state = computed(() => (props.record.status === 'PAID' ? '待核验' : ownerState(props.record.status)))
const explainTitle = computed(() =>
  props.record.status === 'REVIEW'
    ? '补充说明'
    : props.record.status === 'ARRIVED'
      ? '提交到场争议'
      : '提交到场说明',
)
const reasonLabel = computed(() =>
  stage.value === 'accept'
    ? '接待确认依据'
    : stage.value === 'cancel'
      ? '取消原因'
      : props.record.status === 'ARRIVED'
        ? '争议依据'
        : '事实说明',
)
const title = computed(() => {
  if (stage.value)
    return { accept: '确认接待', verify: '核验到场', cancel: '取消预约', explanations: explainTitle.value }[
      stage.value
    ]
  if (receipt.value)
    return { accept: '接受回执', verify: '核验回执', cancel: '取消回执', explanations: '到场核查' }[
      receipt.value
    ]
  return (
    {
      REQUESTED: '接待确认',
      PAID: '到场核验',
      ACCEPTED: '预约付款',
      REVIEW: '到场核查',
      ARRIVED: '到场记录',
    }[props.record.status] || '预约记录'
  )
})
const summary = computed(() => {
  const r = props.record
  switch (r.status) {
    case 'REQUESTED':
      return '这笔预约需要你确认'
    case 'ACCEPTED':
      return receipt.value === 'accept' ? '已接受预约，等待租客付款' : '等待租客支付预约款'
    case 'PAID':
      return props.now.getTime() > windowEnd.value ? '常规核验时段已结束' : '核对租客出示的到场码'
    case 'ARRIVED':
      return receipt.value === 'verify' ? '已核验到场' : '已记录有效到场'
    case 'REVIEW':
      return receipt.value === 'explanations' ? '说明已提交，等待人工核查' : '预约正在人工核查'
    case 'CANCELLED':
      return r.paymentStatus === 'REFUNDED' ? '预约已取消，预约款已全额退款' : '预约已取消'
    case 'NO_SHOW':
      return '核查结果：无故爽约'
    case 'EXPIRED':
      return '付款超时，预约已关闭'
    default:
      return ownerState(r.status)
  }
})
const facts = computed(() => {
  const b = props.record
  if (stage.value === 'accept')
    return [
      ['预算用途', reserve.value ? '到场奖励' : '无需预留'],
      ['本次预留', '¥' + money(reserve.value)],
      ['租客付款时限', '接受后 15 分钟'],
    ]
  if (b.status === 'REQUESTED')
    return [
      ['预约来源', source.value],
      ['到场奖励', '¥' + money(reserve.value)],
      ['租客预约款', deposit.value + '，待接受后支付'],
    ]
  if (b.status === 'ACCEPTED')
    return [
      ['预约款', deposit.value + ' · ' + payment.value],
      ['付款截止', dateTime(b.paymentDeadline)],
      ['奖励预留', b.arrivalReservationId ? '¥' + money(reserve.value) : '无预留'],
    ]
  return [
    [b.arrivedAt ? '核验时间' : '预约时间', dateTime(b.arrivedAt || b.startsAt)],
    ['租客预约款', payment.value + (b.paymentStatus !== 'NONE' ? ' ' + deposit.value : '')],
    ['预约来源', source.value],
  ]
})
function allowed(action: Action) {
  if (props.record.ownerUserId !== user.value?.id) return false
  if (action === 'accept') return props.record.status === 'REQUESTED'
  if (action === 'cancel') return mayCancel.value
  if (action === 'verify') return props.record.status === 'PAID' && canVerify.value
  return canExplain.value
}
function open(action: Action | null) {
  if (busy.value || (action && !allowed(action))) return
  stage.value = action
  formVersion.value = props.record.version
  receipt.value = null
  reason.value =
    action === 'explanations' && props.record.status === 'REVIEW' ? props.record.reviewReason : ''
  code.value = ''
  error.value = ''
}
watch(
  () => props.startVerify,
  (value) => {
    if (value && allowed('verify')) open('verify')
  },
  { immediate: true },
)
watch(
  () => props.record.status,
  () => {
    if (stage.value && !allowed(stage.value)) {
      stage.value = null
      reason.value = ''
      code.value = ''
    }
  },
)

function checkRecord(result: Booking, id: number) {
  if (!result || result.id !== id || result.ownerUserId !== user.value?.id)
    throw new Error('无法确认本次预约，请重新读取记录。')
  return result
}
function showReceipt(action: Action) {
  stage.value = null
  receipt.value = action
  code.value = ''
  reason.value = ''
  error.value = ''
}
async function reread(id: number) {
  const record = checkRecord(await request<Booking>('/api/owner/workspace/bookings/' + id), id)
  if (!active) return
  emit('updated', record)
  const attempt = uncertain.value
  uncertain.value = null
  if (attempt && record.version > attempt.version) {
    const expectedState = {
      accept: 'ACCEPTED',
      cancel: 'CANCELLED',
      verify: 'ARRIVED',
      explanations: 'REVIEW',
    }
    if (
      record.status === expectedState[attempt.action] &&
      (attempt.action !== 'explanations' || record.reviewReason === attempt.reason)
    ) {
      showReceipt(attempt.action)
    } else {
      stage.value = null
      code.value = ''
      error.value = '预约状态已变化，请核对最新记录后再办理。'
    }
  }
}
async function refresh() {
  if (busy.value) return
  setBusy(true)
  error.value = ''
  try {
    await reread(props.record.id)
  } catch (e) {
    if (active) error.value = (e as Error).message
  } finally {
    if (active) setBusy(false)
  }
}
function setBusy(value: boolean) {
  busy.value = value
  emit('busy', value)
}
async function submit() {
  const action = stage.value
  if (!action || busy.value || uncertain.value) return
  if (!allowed(action)) {
    stage.value = null
    error.value = '办理条件已变化，请重新核对预约时间及状态。'
    return
  }
  if (action === 'verify' && !/^[a-f0-9]{32}$/.test(code.value.trim())) {
    error.value = '请输入租客当前出示的 32 位到场码（数字或小写 a–f）。'
    return
  }
  if (action !== 'verify' && Array.from(reason.value.trim()).length < 10) {
    error.value = '请填写至少 10 个字的' + reasonLabel.value + '。'
    return
  }
  const { id } = props.record
  const version = formVersion.value
  const body =
    action === 'verify' ? { version, code: code.value.trim() } : { version, reason: reason.value.trim() }
  setBusy(true)
  error.value = ''
  try {
    const result = await post<Booking>('/api/bookings/' + id + '/' + action, body)
    if (!active) return
    emit('updated', checkRecord(result, id))
    showReceipt(action)
  } catch (e) {
    if (!active) return
    error.value = (e as Error).message
    // 网络中断和版本冲突都可能发生在提交之后，重试前先读取服务端结果。
    uncertain.value = { action, version, reason: reason.value.trim() }
    try {
      await reread(id)
    } catch {
      if (active) error.value += ' 请先重新读取预约，再继续办理。'
    }
  } finally {
    if (active) setBusy(false)
  }
}
</script>
<template>
  <section class="ob-record" aria-label="当前预约详情">
    <header class="ob-record-heading">
      <h2>{{ title }}</h2>
      <small>预约详情</small>
    </header>
    <article class="ob-record-card">
      <header class="ob-profile">
        <div class="ob-profile-line">
          <div>
            <small>看房租客</small>
            <div class="ob-tenant">
              <h3>{{ tenant }}</h3>
              <span class="ob-booking-tag" :data-state="record.status">{{ state }}</span>
            </div>
            <small>预约 #{{ record.id }}</small>
            <ReportButton subject="BOOKING" :id="record.id" :summary="record.title">投诉预约</ReportButton>
          </div>
          <time :datetime="record.startsAt"
            ><small
              >{{ displayDate(dayKey(record.startsAt)) }}，{{ displayWeek(dayKey(record.startsAt)) }}</small
            ><b>{{ displayHour(record.startsAt) }}</b></time
          >
        </div>
        <div class="ob-record-home">
          <OwnerHomePhoto :id="record.coverFileId" :title="record.title" />
          <div>
            <strong>{{ record.community || record.title }}</strong> <span>{{ record.unitName }}</span>
            <small
              ><OutlineIcon name="pin" :size="14" />{{
                record.address || [record.city, record.district].filter(Boolean).join(' ') || '接待地址待确认'
              }}</small
            >
          </div>
        </div>
      </header>
      <div class="ob-record-body">
        <div v-if="error || uncertain" role="alert" class="ob-feedback ob-error">
          <strong>{{ uncertain ? '办理结果待核对' : '办理提示' }}</strong>
          <p>{{ error || '请重新读取预约，核对当前办理状态。' }}</p>
          <button v-if="uncertain" type="button" :disabled="busy" @click="refresh">重新读取预约</button>
          <RouterLink v-if="stage === 'accept' && /余额|预算|资金/.test(error)" to="/owner/wallet"
            >查看推广预算</RouterLink
          >
        </div>
        <form v-if="stage" @submit.prevent="submit">
          <template v-if="stage === 'accept'">
            <h3>核对并接受预约</h3>
            <dl class="ob-facts">
              <div v-for="[label, value] in facts" :key="label">
                <dt>{{ label }}</dt>
                <dd>{{ value }}</dd>
              </div>
            </dl>
          </template>
          <template v-else-if="stage === 'verify'">
            <h3>核对租客出示的到场码</h3>
            <p class="ob-help">
              <OutlineIcon name="info" :size="15" />请租客本人打开预约记录，出示当前有效的一次性到场码。
            </p>
          </template>
          <div v-else-if="stage === 'cancel'" class="ob-feedback ob-caution">
            <strong>{{ paid ? '取消后将全额退款' : '取消本次看房预约' }}</strong>
            <p>
              {{
                paid
                  ? '房东取消后，已付的 ' + deposit + ' 预约款将全额退给租客。'
                  : record.arrivalReservationId
                    ? '取消后将释放为本场预约预留的到场奖励。'
                    : '取消后，本次看房安排将结束。'
              }}
            </p>
          </div>
          <template v-else
            ><h3>{{ explainTitle }}</h3>
            <p class="ob-help">请说明实际到场、等候和联系情况，供平台向双方核实。</p></template
          >
          <label v-if="stage === 'verify'" class="ob-input">
            <span>租客到场码<small>32 位</small></span>
            <input
              v-model="code"
              aria-label="租客到场码"
              type="text"
              maxlength="32"
              autocomplete="off"
              autocapitalize="none"
              spellcheck="false"
              :disabled="busy"
              @input="error = ''"
            />
          </label>
          <label v-else class="ob-input">
            <span>{{ reasonLabel }}<small>至少 10 个字</small></span>
            <textarea
              v-model="reason"
              :aria-label="reasonLabel"
              maxlength="500"
              rows="3"
              :disabled="busy"
              @input="error = ''"
            ></textarea>
          </label>
          <p v-if="stage === 'verify'" class="ob-help">
            <OutlineIcon name="clock" :size="15" />本场核验时间为 {{ displayHour(windowStart) }}–{{
              displayHour(windowEnd)
            }}，到场码自生成起 10 分钟内有效。
          </p>
          <div class="ob-controls">
            <button type="button" :disabled="busy" @click="open(null)">
              {{ stage === 'cancel' ? '保留预约' : '返回详情' }}
            </button>
            <button
              type="submit"
              class="ob-primary"
              :class="{ 'ob-danger': stage === 'cancel' }"
              :disabled="busy || !!uncertain"
            >
              {{
                busy
                  ? '正在提交…'
                  : stage === 'accept'
                    ? reserve
                      ? '接受并预留 ¥' + money(reserve)
                      : '确认接受预约'
                    : stage === 'verify'
                      ? '核验到场'
                      : stage === 'cancel'
                        ? paid
                          ? '确认取消并退 ' + deposit
                          : '确认取消预约'
                        : record.status === 'REVIEW'
                          ? '提交补充说明'
                          : record.status === 'ARRIVED'
                            ? '提交到场争议'
                            : '提交说明'
              }}
            </button>
          </div>
        </form>
        <template v-else>
          <div :class="{ 'ob-feedback ob-success': receipt }" :role="receipt ? 'status' : undefined">
            <h3>{{ summary }}</h3>
          </div>
          <dl class="ob-facts">
            <div v-for="[label, value] in facts" :key="label">
              <dt>{{ label }}</dt>
              <dd>{{ value }}</dd>
            </div>
          </dl>
          <p v-if="record.status === 'REQUESTED'" class="ob-help">
            <OutlineIcon name="wallet" :size="15" />{{
              reserve ? '接受预约时预留到场奖励。' : '本次预约无需预留到场奖励。'
            }}租客须在 15 分钟内支付预约款。
          </p>
          <p v-if="record.status === 'ACCEPTED'" class="ob-help">
            付款截止后，系统将核对付款状态并关闭逾期未付的预约。
          </p>
          <p
            v-if="record.arrivalReservationId && ['EXPIRED', 'CANCELLED'].includes(record.status)"
            class="ob-help"
          >
            <template v-if="record.arrivalReleaseStatus === 'DONE'">本次到场奖励预留已释放。</template>
            <template v-else-if="record.arrivalReleaseStatus === 'PENDING'">正在释放到场奖励预留，请稍后刷新或查看推广钱包。</template>
            <template v-else-if="record.arrivalReleaseStatus === 'REVIEW'">到场奖励预留还需人工核实，请联系平台。</template>
            <template v-else>请在推广钱包核对本次到场奖励预留。</template>
          </p>
          <p v-if="record.status === 'PAID'" class="ob-help">
            核验时段 {{ dateTime(new Date(windowStart).toISOString()) }} 至 {{ displayHour(windowEnd) }}。{{
              now.getTime() > windowEnd ? '如需核查，请提交到场说明。' : '请核对租客本人出示的到场码。'
            }}
          </p>
          <p v-if="record.reviewReason" class="ob-help">处理说明：{{ record.reviewReason }}</p>
          <p v-if="rescheduleNotice" class="ob-help" role="status">{{ rescheduleNotice }}</p>
          <BookingReschedule :record="record" :now="now.getTime()" :disabled="busy || !!uncertain"
            @busy="setBusy" @updated="(booking, message) => { rescheduleNotice = message; emit('updated', booking) }" />
          <ReceptionLinks v-if="record.status === 'ARRIVED' || record.arrivedAt" :record="record"
            :latest-arrival="latestArrival" :disabled="busy || !!uncertain"
            @busy="setBusy" @updated="emit('updated', $event)" />
          <div class="ob-controls">
            <button v-if="mayCancel" type="button" :disabled="busy" @click="open('cancel')">取消预约</button>
            <button v-if="canExplain" type="button" :disabled="busy" @click="open('explanations')">
              {{ explainTitle }}
            </button>
            <button
              v-if="receipt || !['REQUESTED', 'PAID'].includes(record.status)"
              type="button"
              @click="emit('schedule')"
            >
              返回日程
            </button>
            <button
              v-if="hasNext && (receipt || !['REQUESTED', 'PAID'].includes(record.status))"
              type="button"
              @click="emit('next')"
            >
              下一条待办
            </button>
            <button
              v-if="record.status === 'REQUESTED'"
              type="button"
              class="ob-primary"
              :disabled="busy"
              @click="open('accept')"
            >
              <OutlineIcon name="check" :size="16" />核对并接受预约
            </button>
            <button
              v-if="record.status === 'PAID' && now.getTime() <= windowEnd"
              type="button"
              class="ob-primary"
              :disabled="busy || !canVerify"
              @click="open('verify')"
            >
              <OutlineIcon name="qr" :size="16" />核验到场码
            </button>
          </div>
        </template>
      </div>
    </article>
  </section>
</template>

<style scoped>
.ob-record {
  min-width: 0;
  color: var(--ob-ink);
}
.ob-record :is(h2, h3, p, dl, dd) {
  margin: 0;
}
.ob-record-heading,
.ob-profile-line,
.ob-tenant,
.ob-record-home,
.ob-record-home small,
.ob-controls,
.ob-help,
.ob-input > span {
  display: flex;
  align-items: center;
}
.ob-record-heading,
.ob-profile-line,
.ob-input > span {
  justify-content: space-between;
  gap: 12px;
}
.ob-record-heading {
  margin: 0 0 16px;
}
.ob-record-heading h2 {
  font-size: 22px;
  line-height: 1.25;
}
.ob-record small,
.ob-record dt {
  color: var(--ob-muted);
}
.ob-record-card {
  background: var(--ob-panel);
  border: 1px solid var(--ob-line);
  border-radius: 10px;
  overflow: hidden;
}
.ob-profile,
.ob-record-body {
  padding: clamp(18px, 1.8vw, 29px);
}
.ob-profile {
  border-bottom: 1px solid var(--ob-line);
}
.ob-profile-line {
  align-items: flex-start;
}
.ob-profile-line small {
  display: block;
  font-size: 13px;
}
.ob-profile-line > div {
  min-width: 0;
}
.ob-tenant {
  flex-wrap: wrap;
  gap: 10px;
  margin: 4px 0;
}
.ob-tenant h3 {
  overflow-wrap: anywhere;
  font-size: clamp(23px, 2.2vw, 32px);
  line-height: 1.3;
}
.ob-profile time {
  flex: none;
  text-align: right;
  padding-top: 5px;
}
.ob-profile time b {
  display: block;
  font:
    600 clamp(34px, 3.1vw, 48px) / 1.15 Bahnschrift,
    'Segoe UI',
    sans-serif;
  font-variant-numeric: tabular-nums;
  letter-spacing: -0.045em;
}
.ob-record-home {
  gap: 13px;
  margin-top: 19px;
  padding: 10px;
  border: 1px solid var(--ob-line);
  border-radius: 6px;
  background: var(--ob-raised);
}
.ob-record-home :deep(.ow-thumb) {
  flex: none;
  width: 74px;
  height: 52px;
  object-fit: cover;
  border-radius: 4px;
}
.ob-record-home :deep(.ow-photo-fallback) {
  color: var(--ob-mint);
  background: var(--ob-soft);
}
.ob-record-home strong {
  font-size: 17px;
}
.ob-record-home span,
.ob-record-home small {
  color: var(--ob-muted);
}
.ob-record-home small {
  margin-top: 4px;
  gap: 4px;
  font-size: 12px;
  overflow-wrap: anywhere;
}
.ob-record-body h3 {
  font-size: 19px;
  line-height: 1.4;
}
.ob-record-body .ob-facts {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 8px;
  margin: 14px 0 18px;
}
.ob-facts > div + div {
  border-left: 1px solid var(--ob-line);
  padding-left: 14px;
}
.ob-facts dt,
.ob-input small {
  font-size: 12px;
  font-weight: 400;
}
.ob-facts dd {
  margin-top: 4px;
  font-size: clamp(14px, 1.15vw, 18px);
  font-weight: 650;
  overflow-wrap: anywhere;
}
.ob-record-body .ob-help {
  align-items: flex-start;
  gap: 7px;
  margin: 12px 0;
  color: var(--ob-muted);
  font-size: 13px;
  line-height: 1.65;
  overflow-wrap: anywhere;
}
.ob-help svg {
  flex: none;
  margin-top: 3px;
  color: var(--ob-mint);
}
.ob-feedback {
  padding: 12px 14px;
  border-radius: 5px;
  border-left: 3px solid currentColor;
}
.ob-feedback p {
  margin-top: 5px;
  font-size: 13px;
  color: var(--ob-ink);
}
.ob-feedback a {
  display: inline-block;
  margin-top: 8px;
  text-decoration: underline;
}
.ob-success {
  background: var(--ob-soft);
  color: var(--ob-mint);
}
.ob-caution {
  background: color-mix(in srgb, var(--ob-amber) 13%, var(--ob-panel));
  color: var(--ob-amber);
}
.ob-error {
  margin: 0 0 15px;
  color: var(--theme-danger, #ac493e);
  background: var(--theme-danger-soft, #fbe9e5);
}
.ob-input {
  display: block;
  margin-top: 17px;
  color: var(--ob-ink);
  font-size: 15px;
  font-weight: 600;
}
.ob-input input,
.ob-input textarea {
  display: block;
  width: 100%;
  margin-top: 7px;
  padding: 10px 12px;
  border: 1px solid var(--ob-line);
  border-radius: 5px;
  color: var(--ob-ink);
  background: var(--ob-bg);
  font: inherit;
  font-weight: 400;
  line-height: 1.45;
}
.ob-input textarea {
  resize: vertical;
}
.ob-input input {
  font-family: Consolas, monospace;
  font-size: 17px;
  letter-spacing: 0.055em;
}
.ob-controls {
  gap: 8px;
  flex-wrap: wrap;
  margin-top: 20px;
  padding-top: 16px;
  border-top: 1px solid var(--ob-line);
}
.ob-controls button,
.ob-feedback button {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  width: auto;
  min-height: 36px;
  padding: 7px 12px;
  color: var(--ob-ink);
  background: transparent;
  border: 1px solid var(--ob-line);
  border-radius: 5px;
  font-size: 13px;
  font-weight: 600;
  line-height: 1.25;
  cursor: pointer;
}
.ob-controls button:hover,
.ob-feedback button:hover {
  background: var(--ob-raised);
}
.ob-controls button.ob-primary {
  margin-left: auto;
  color: var(--ob-on-accent, #102e27);
  background: var(--ob-mint);
  border-color: var(--ob-mint);
}
.ob-controls button.ob-danger {
  background: var(--theme-danger, #ac493e);
  border-color: transparent;
  color: var(--ob-on-accent, #fff);
}
.ob-controls button:disabled {
  opacity: 0.5;
  cursor: default;
}
@media (max-width: 900px) {
  .ob-record-heading {
    margin-bottom: 12px;
  }
  .ob-profile,
  .ob-record-body {
    padding: 16px;
  }
  .ob-profile-line small {
    font-size: 12px;
  }
  .ob-facts > div + div {
    padding-left: 8px;
  }
}
@media (max-width: 480px) {
  .ob-profile-line {
    flex-wrap: wrap;
  }
  .ob-profile time {
    text-align: left;
    padding: 0;
  }
  .ob-profile time b {
    font-size: 28px;
  }
  .ob-record-home {
    gap: 9px;
  }
  .ob-record-home :deep(.ow-thumb) {
    width: 50px;
    height: 44px;
  }
}
</style>
