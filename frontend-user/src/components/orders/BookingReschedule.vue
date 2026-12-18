<script lang="ts" setup>
import { computed, onScopeDispose, ref, useId, watch } from 'vue'
import { ApiError, post, request, user } from '../../api'
import { beijingInput } from '../../business-time'
import type { Booking } from '../../journey'
import { localTime } from '../../types'
import { bookingWindow } from './booking-calendar'
import BookingWindowHint from './BookingWindowHint.vue'

const props = defineProps<{ record: Booking; now: number; disabled?: boolean }>()
const emit = defineEmits<{ updated: [booking: Booking, message: string]; busy: [value: boolean] }>()
type Action = 'propose' | 'accept' | 'reject' | 'cancel'
const dialog = ref<HTMLDialogElement>()
const busy = ref(false)
const error = ref('')
const stale = ref(false)
const version = ref(0)
const startsAt = ref('')
const reason = ref('')
const mine = computed(() => props.record.reschedule?.proposedByUserId === user.value?.id)
const tenant = computed(() => props.record.tenantUserId === user.value?.id)
const participant = computed(() => tenant.value || props.record.ownerUserId === user.value?.id)
const direct = computed(() => props.record.status === 'REQUESTED')
const proposal = computed(() => props.record.reschedule)
const available = computed(() => {
  const b = props.record
  if (!participant.value) return false
  if (direct.value) return tenant.value
  if (!['ACCEPTED', 'PAID'].includes(b.status) || props.now >= Date.parse(b.startsAt)) return false
  return b.status !== 'ACCEPTED' || !b.paymentDeadline || props.now < Date.parse(b.paymentDeadline)
})
const label = computed(() => !proposal.value ? '改约' : mine.value ? '改约待对方确认' : '处理改约')
const proposedTime = computed(() => Date.parse(startsAt.value + ':00+08:00'))
const windowRange = computed(() => bookingWindow(props.now))
const hintId = useId()
const invalidTime = computed(() => !!startsAt.value && !windowRange.value.allows(proposedTime.value))
const canPropose = computed(() => windowRange.value.allows(proposedTime.value) && !!reason.value.trim()
  && proposedTime.value !== Date.parse(props.record.startsAt))
let alive = true
function show() {
  if (busy.value || !available.value) return
  version.value = props.record.version
  startsAt.value = ''
  reason.value = ''
  stale.value = false
  error.value = ''
  dialog.value?.showModal()
}
watch(() => props.record.version, () => {
  if (dialog.value?.open && !busy.value) {
    stale.value = true
    error.value = '预约状态已变更，请重新核对。'
  }
})
onScopeDispose(() => { alive = false })

async function submit(action: Action) {
  if (busy.value || stale.value || !available.value || version.value !== props.record.version) return
  if (action === 'propose' && (!canPropose.value || proposal.value)) return
  if (action !== 'propose' && (!proposal.value || mine.value !== (action === 'cancel'))) return
  const { id } = props.record
  const path = '/api/bookings/' + id + '/reschedule'
  const done = {
    propose: direct.value ? '已改约，等待房东接受' : '改约已发出，待对方确认前仍按原时间看房',
    accept: '已确认改约，请按新时间看房',
    reject: '已拒绝改约，原时间不变',
    cancel: '已撤回改约，原时间不变',
  }
  error.value = ''
  busy.value = true
  emit('busy', true)
  try {
    const body = action === 'propose'
      ? { version: version.value, startsAt: new Date(proposedTime.value).toISOString(), reason: reason.value.trim() }
      : { version: version.value }
    const updated = await post<Booking>(action === 'propose' ? path : path + '/' + action, body)
    if (!alive) return
    if (updated.id !== id || updated.version <= version.value
        || (tenant.value ? updated.tenantUserId : updated.ownerUserId) !== user.value?.id)
      throw new ApiError(409, '无法确认改约结果，请重新核对预约。')
    dialog.value?.close()
    emit('updated', updated, done[action])
  } catch (e) {
    if (!alive) return
    error.value = (e as Error).message
    if (e instanceof ApiError && (e.status === 409 || e.status === 0 || e.status >= 500)) stale.value = true
  } finally {
    busy.value = false
    emit('busy', false)
  }
}
async function refresh() {
  if (busy.value) return
  busy.value = true
  emit('busy', true)
  try {
    const id = props.record.id
    const path = tenant.value ? '/api/bookings/' : '/api/owner/workspace/bookings/'
    const booking = await request<Booking>(path + id)
    if (!alive) return
    if (booking.id !== id || (tenant.value ? booking.tenantUserId : booking.ownerUserId) !== user.value?.id)
      throw new Error('无法读取本次预约，请确认当前账号。')
    dialog.value?.close()
    emit('updated', booking, '已重新读取预约，请核对最新时间和进度')
  } catch (e) {
    if (alive) error.value = (e as Error).message
  } finally {
    busy.value = false
    emit('busy', false)
  }
}
</script>

<template>
  <button v-if="available" type="button" class="text-button reschedule-open" :disabled="busy || disabled" @click="show">
    {{ label }}
  </button>
  <Teleport to="body">
    <dialog ref="dialog" class="reschedule" aria-labelledby="reschedule-title" @cancel="busy && $event.preventDefault()">
      <header>
        <h2 id="reschedule-title">{{ proposal ? '核对改约' : '更改看房时间' }}</h2>
        <button type="button" class="text-button" :disabled="busy" @click="dialog?.close()">关闭</button>
      </header>
      <p>{{ record.community || record.title }}　{{ record.unitName }}</p>
      <dl>
        <dt>原定时间</dt><dd>{{ localTime(record.startsAt) }}</dd>
        <template v-if="proposal">
          <dt>提议时间</dt><dd>{{ localTime(proposal.startsAt) }}</dd>
          <dt>{{ mine ? '我的说明' : '对方说明' }}</dt><dd>{{ proposal.reason }}</dd>
        </template>
      </dl>
      <p v-if="direct">改约后仍需房东接受。</p>
      <p v-else>
        双方确认前，原定看房时间继续有效。{{ record.status === 'ACCEPTED' ? '付款截止时间不变，请及时支付预约款。' : '已付预约款继续有效，无需再次付款。改约成功后请重新获取到场码。' }}
      </p>
      <p v-if="error" role="alert" class="alert">{{ error }}</p>
      <button v-if="stale" :disabled="busy" @click="refresh">重新读取预约</button>
      <p v-else-if="!available" role="alert">已超过改约时间，请关闭后刷新预约进度。</p>
      <form v-else-if="!proposal" @submit.prevent="submit('propose')">
        <label>新看房时间（北京时间）
          <input type="datetime-local" v-model="startsAt" :disabled="busy" required
            :aria-invalid="invalidTime" :aria-describedby="hintId"
            :min="beijingInput(windowRange.firstMinute)" :max="beijingInput(windowRange.lastMinute)" />
        </label>
        <BookingWindowHint v-if="invalidTime" :id="hintId" :range="windowRange" />
        <p v-else :id="hintId" class="hint">请选择 15 分钟后、60 天内的其他时间。</p>
        <label>改约说明<textarea v-model="reason" rows="3" maxlength="500" required :disabled="busy"
          placeholder="向对方说明改约原因和可配合的时间。" /></label>
        <button :disabled="busy || !canPropose">{{ busy ? '正在提交…' : direct ? '确认更改时间' : '发起改约' }}</button>
      </form>
      <button v-else-if="mine" type="button" class="secondary" :disabled="busy" @click="submit('cancel')">撤回改约</button>
      <template v-else>
        <p v-if="!windowRange.allows(Date.parse(proposal.startsAt))" role="alert">提议时间已过近，暂不能接受。可拒绝后重新协商。</p>
        <div class="reschedule-actions">
          <button type="button" class="secondary" :disabled="busy" @click="submit('reject')">拒绝改约</button>
          <button type="button" :disabled="busy || !windowRange.allows(Date.parse(proposal.startsAt))" @click="submit('accept')">接受改约</button>
        </div>
      </template>
    </dialog>
  </Teleport>
</template>

<style scoped>
.reschedule {
  width: min(440px, calc(100vw - 24px));
  max-height: calc(100dvh - 32px);
  overflow: auto;
  padding: clamp(18px, 4vw, 28px);
  border: 1px solid var(--theme-border, #e2ebe9);
  background: var(--theme-surface, #fff);
  border-radius: 16px;
  color: var(--theme-text, #192e2b);
  overflow-wrap: anywhere;
}
.reschedule::backdrop { background: #0a272570; }
header, .reschedule-actions { display: flex; align-items: center; justify-content: space-between; gap: 12px; }
h2 { margin: 0; font-size: 21px; }
dl { display: grid; grid-template-columns: auto 1fr; gap: 8px 15px; padding: 14px; background: var(--theme-raised, #f2f8f6); }
dt, p { color: var(--theme-muted, #52645f); }
dd { margin: 0; }
label { display: grid; gap: 6px; }
input, textarea { width: 100%; min-width: 0; }
form button { width: 100%; margin-top: 16px; }
</style>
