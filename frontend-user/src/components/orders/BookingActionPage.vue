<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import { post } from '../../api'
import { ensureClick } from '../../promotion-clicks'
import { positiveId } from '../../business-notices'
import { stateName, type Booking } from '../../journey'
import {
  actionTitles,
  bookingWindow,
  dateTime,
  dayKey,
  depositAmount,
  displayDate,
  displayHour,
  displayWeek,
  initialBookingStart,
  type BookingAction,
  type BookingHome,
} from './booking-calendar'
import BookingUnitPicker from './BookingUnitPicker.vue'
import BookingWindowHint from './BookingWindowHint.vue'
import OutlineIcon from '../OutlineIcon.vue'

const props = defineProps<{
  action: BookingAction
  record: Booking | null
  demo: boolean
  optionError: string
  now: number
  initialDay: string
}>()
const emit = defineEmits<{ close: []; completed: [record: Booking, message: string] }>()
const route = useRoute()
const linkedUnit = positiveId(route.query.unitId)
const propertyId = positiveId(route.query.propertyId)
const windowRange = computed(() => bookingWindow(props.now))
const minimum = computed(() => dayKey(windowRange.value.firstMinute))
const maximum = computed(() => dayKey(windowRange.value.lastMinute))
const initial = initialBookingStart(props.now, props.initialDay)
const date = ref(dayKey(initial))
const time = ref(displayHour(initial)),
  reason = ref('')
const unit = ref<BookingHome | null>(null)
const code = ref<{ code: string; expiresAt: string; issuedAt: string } | null>(null)
const busy = ref(false),
  error = ref(''),
  copied = ref(false)
let submitted: { key: string; uuid: string } | undefined
let active = true
const start = computed(() => Date.parse(date.value + 'T' + time.value + ':00+08:00'))
const validStart = computed(() => windowRange.value.allows(start.value))
const home = computed(() => (props.action === 'new' ? unit.value : props.record))
const homeTitle = computed(() =>
  [
    home.value?.community || home.value?.title,
    home.value?.unitName || (home.value ? '单元 #' + home.value.unitId : ''),
  ]
    .filter(Boolean)
    .join('　'),
)
const region = computed(() => [home.value?.city, home.value?.district].filter(Boolean).join(' · '))
const calendarDate = computed(() => {
  if (props.action === 'new') return date.value || minimum.value
  if (props.action === 'cancel' || props.action === 'refund' || props.action === 'explain')
    return dayKey(props.now)
  const value = props.action === 'deposit' ? props.record?.paymentDeadline : props.record?.startsAt
  return value ? dayKey(value) : dayKey(props.now)
})
const isLate = computed(
  () => !!props.record && Date.parse(props.record.startsAt) < props.now + 2 * 60 * 60_000,
)
const canRefund = computed(() => props.record?.paymentStatus === 'PAID' && !isLate.value)
const amount = computed(() => depositAmount(props.record?.depositFen ?? 0))
const expired = computed(() => !!code.value && Date.parse(code.value.expiresAt) <= props.now)
const codeMinutes = computed(() =>
  code.value ? Math.round((Date.parse(code.value.expiresAt) - Date.parse(code.value.issuedAt)) / 60_000) : 0,
)
const payEnabled = computed(
  () => props.demo && !!props.record?.paymentDeadline && Date.parse(props.record.paymentDeadline) > props.now,
)
const stampLabel = computed(
  () =>
    ({
      new: '希望看房',
      deposit: '付款截止',
      arrival: '预约看房',
      cancel: '办理日期',
      refund: '办理日期',
      explain: '办理日期',
    })[props.action],
)
const stampTime = computed(() => {
  if (props.action === 'new') return time.value
  if (props.action === 'deposit' && props.record?.paymentDeadline)
    return displayHour(props.record.paymentDeadline)
  if (props.action === 'arrival' && props.record) return displayHour(props.record.startsAt)
  return displayDate(calendarDate.value)
})
const steps = computed(() => {
  const b = props.record
  if (props.action === 'new')
    return [
      [date.value && time.value ? displayDate(date.value) + '　' + time.value : '选择日期', '希望看房'],
      ['提交后', '等待房东接受'],
      ['房东接受后 15 分钟内', '支付预约款'],
    ]
  if (!b) return []
  if (props.action === 'deposit')
    return [
      [dateTime(b.acceptedAt), '房东已接受预约'],
      [dateTime(b.paymentDeadline), '支付预约款'],
      [dateTime(b.startsAt), '按约定到场'],
    ]
  if (props.action === 'arrival')
    return [
      [dateTime(code.value?.issuedAt), '已生成到场码'],
      [dateTime(b.startsAt), '预约看房'],
      [dateTime(code.value?.expiresAt), '本次到场码失效'],
    ]
  return [
    [displayDate(calendarDate.value), props.action === 'cancel' ? '申请取消' : actionTitles[props.action]],
    [dateTime(b.startsAt), '原定看房时间'],
  ]
})
async function issue() {
  if (!props.record || busy.value) return
  busy.value = true
  error.value = ''
  copied.value = false
  code.value = null
  try {
    const result = await post<{ code: string; expiresAt: string; issuedAt: string }>(
      '/api/bookings/' + props.record.id + '/arrival-code',
      {},
    )
    if (active) code.value = result
  } catch (e) {
    if (active) error.value = (e as Error).message
  } finally {
    if (active) busy.value = false
  }
}
async function copy() {
  if (!code.value || expired.value) return
  try {
    await navigator.clipboard.writeText(code.value.code)
    copied.value = true
  } catch {
    error.value = '浏览器未允许复制，请手动选中到场码复制。'
  }
}
async function submit() {
  if (busy.value) return
  busy.value = true
  error.value = ''
  try {
    let result: Booking
    switch (props.action) {
      case 'new': {
        if (!unit.value || !validStart.value)
          throw new Error('请选择出租单元，看房时间须在 15 分钟后至 60 天内')
        const key = unit.value.unitId + '/' + start.value
        await ensureClick(unit.value.unitId)
        if (!active || key !== unit.value?.unitId + '/' + start.value) return
        if (submitted?.key !== key) submitted = { key, uuid: crypto.randomUUID() }
        result = await post<Booking>('/api/bookings', {
          unitId: unit.value.unitId,
          startsAt: new Date(start.value).toISOString(),
          requestId: submitted.uuid,
        })
        break
      }
      case 'deposit':
        if (!props.record || !payEnabled.value) throw new Error('当前预约无法付款，请重新核对付款状态')
        result = await post<Booking>('/api/demo/bookings/' + props.record.id + '/pay', {})
        break
      case 'arrival':
        return
      default: {
        if (!props.record || reason.value.trim().length < 10) throw new Error('请填写至少 10 个字的原因')
        const path = { cancel: 'cancel', refund: 'not-renting', explain: 'explanations' }[props.action]
        result = await post<Booking>('/api/bookings/' + props.record.id + '/' + path, {
          version: props.record.version,
          reason: reason.value.trim(),
        })
      }
    }
    const outcome =
      props.action === 'new'
        ? '预约已提交，等待房东接受。'
        : props.action === 'deposit'
          ? '预约款已支付，可以出示到场码。'
          : result.status === 'REVIEW'
            ? '已提交核查，请留意核查结果。'
            : [stateName(result.status), stateName(result.paymentStatus)].join(' · ')
    if (active) emit('completed', result, outcome)
  } catch (e) {
    if (active) error.value = (e as Error).message
  } finally {
    if (active) busy.value = false
  }
}
onMounted(() => {
  if (props.action === 'arrival') void issue()
})
onBeforeUnmount(() => {
  active = false
})
</script>

<template>
  <div class="ob-action-grid">
    <aside class="ob-stub">
      <div class="ob-ticket">
        <b>{{ calendarDate.slice(0, 4) }} 年 {{ Number(calendarDate.slice(5, 7)) }} 月</b>
        <p>
          <strong>{{ calendarDate.slice(8) }}</strong> {{ displayWeek(calendarDate) }}
        </p>
        <div>
          <span>{{ stampLabel }}</span
          ><b>{{ stampTime }}</b>
        </div>
      </div>
      <ol class="ob-steps">
        <li
          v-for="([label, value], i) in steps"
          :key="value"
          :class="{ current: i === (action === 'deposit' ? 1 : 0) }"
        >
          <small>{{ label }}</small
          ><b>{{ value }}</b>
        </li>
      </ol>
      <footer v-if="home" class="ob-stub-home">
        <img
          v-if="home.coverFileId"
          alt=""
          :src="'/api/files/' + home.coverFileId + '/content'"
        /><OutlineIcon v-else name="building" :size="30" />
        <div>
          <strong>{{ home.community || home.title }}</strong> {{ home.unitName || '单元 #' + home.unitId
          }}<small v-if="region">{{ region }}</small>
        </div>
      </footer>
    </aside>
    <form class="ob-form" @submit.prevent="submit">
      <header>
        <span>{{ action === 'new' ? '新预约' : '看房预约 #' + record?.id }}</span>
        <h2>{{ actionTitles[action] }}</h2>
      </header>
      <div class="ob-form-body">
        <template v-if="action === 'new'">
          <BookingUnitPicker :linked-unit="linkedUnit" :property-id="propertyId" @choose="unit = $event" />
          <div class="ob-date-field">
            <b>希望看房时间（北京时间）</b>
            <div>
              <input
                v-model="date"
                type="date"
                aria-label="希望看房日期"
                :aria-invalid="!validStart"
                :aria-describedby="validStart ? undefined : 'booking-window-hint'"
                :min="minimum"
                :max="maximum"
                required
              />
              <input
                v-model="time"
                type="time"
                aria-label="希望看房时间"
                :aria-invalid="!validStart"
                :aria-describedby="validStart ? undefined : 'booking-window-hint'"
                required
              />
            </div>
            <BookingWindowHint v-if="!validStart" id="booking-window-hint" :range="windowRange" />
          </div>
          <p class="ob-callout">提交后等待房东接受。房东接受后，请在 15 分钟内支付 ¥50 预约款。</p>
        </template>
        <template v-else-if="action === 'arrival'">
          <div class="ob-pair">
            <b>一次性到场码</b><small v-if="code">有效期 {{ codeMinutes }} 分钟</small>
          </div>
          <div class="ob-code" aria-label="一次性到场码" role="status">
            <template v-if="code && !expired"
              ><b v-for="(group, i) in code.code.match(/.{1,4}/g)" :key="i">{{ group }}</b></template
            ><span v-else>{{
              expired ? '到场码已失效，请重新生成' : busy ? '正在生成…' : '暂未取得到场码'
            }}</span>
          </div>
          <div v-if="code" class="ob-two">
            <div>
              <small>生成时间</small><b>{{ dateTime(code.issuedAt) }}</b>
            </div>
            <div>
              <small>有效至</small><b>{{ dateTime(code.expiresAt) }}</b>
            </div>
          </div>
          <p class="ob-hint">请只向本次接待的房东出示。重新生成后，旧码立即失效。</p>
        </template>
        <template v-else-if="record">
          <div class="ob-pair ob-record-meta">
            <div>
              <small>预约房间</small><b>{{ homeTitle }}</b>
            </div>
            <div>
              <small>{{ action === 'deposit' ? '预约编号' : '看房时间' }}</small
              ><b>{{ action === 'deposit' ? '#' + record.id : dateTime(record.startsAt) }}</b>
            </div>
          </div>
          <template v-if="action === 'deposit'">
            <div class="ob-two ob-tinted">
              <div>
                <small>房东已接受</small><b>{{ dateTime(record.acceptedAt) }}</b>
              </div>
              <div>
                <small>付款截止</small><b>{{ dateTime(record.paymentDeadline) }}</b>
              </div>
            </div>
            <div class="ob-pair ob-amount">
              <b>应付预约款</b><strong>{{ amount }}</strong>
            </div>
            <p class="ob-hint">
              {{
                !demo
                  ? optionError || '当前环境未开放模拟付款。'
                  : payEnabled
                    ? '超过付款时限，系统将关闭本次预约。'
                    : '付款时限已到，请返回查看预约状态。'
              }}
            </p>
          </template>
          <template v-else>
            <div v-if="action === 'cancel'" class="ob-tinted ob-policy">
              <div class="ob-pair">
                <span>{{
                  record.paymentStatus === 'PAID' && isLate ? '预约款待核查' : '预计退回预约款'
                }}</span
                ><b>{{ canRefund || record.paymentStatus === 'PAID' ? amount : '¥0.00' }}</b>
              </div>
              <small>{{
                record.paymentStatus !== 'PAID'
                  ? '本次预约尚未支付预约款。'
                  : isLate
                    ? '距看房不足 2 小时，取消后预约款进入人工核查。'
                    : '距看房至少 2 小时，可全额退款。'
              }}</small>
            </div>
            <label class="ob-reason"
              ><span>{{ action === 'cancel' ? '取消原因' : '办理依据' }}<small>至少 10 个字</small></span
              ><textarea
                v-model="reason"
                :aria-label="action === 'cancel' ? '取消原因' : '办理依据'"
                minlength="10"
                maxlength="500"
                required
              ></textarea>
            </label>
          </template>
        </template>
        <p v-if="error" class="ob-alert" role="alert">{{ error }}</p>
      </div>
      <footer>
        <template v-if="action === 'arrival'"
          ><button type="button" class="ob-secondary" :disabled="busy" @click="issue">重新生成</button
          ><button type="button" class="ob-primary" :disabled="!code || expired || busy" @click="copy">
            {{ copied ? '已复制' : '复制到场码' }}
          </button></template
        >
        <template v-else
          ><button type="button" class="ob-secondary" :disabled="busy" @click="emit('close')">
            {{ action === 'new' ? '放弃填写' : action === 'cancel' ? '保留预约' : '稍后处理' }}
          </button>
          <button
            class="ob-primary"
            :class="{ 'ob-danger': action === 'cancel' }"
            :disabled="
              busy ||
              (action === 'new'
                ? !unit || !validStart
                : action === 'deposit'
                  ? !payEnabled
                  : reason.trim().length < 10)
            "
          >
            {{
              action === 'new'
                ? '提交预约'
                : action === 'deposit'
                  ? '确认模拟支付 ' + amount
                  : action === 'cancel'
                    ? '确认取消预约'
                    : '确认提交'
            }}
          </button>
        </template>
      </footer>
    </form>
  </div>
</template>
