<script setup lang="ts">
import { computed, onScopeDispose, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ApiError, post, request, storedTokens, user } from '../../api'
import type { Booking, Intent } from '../../journey'
import { readOwnerPages, type ReceptionBooking } from '../../owner-reception'
import { money } from '../../types'

const props = defineProps<{
  record: ReceptionBooking
  latestArrival?: Booking
  available: boolean
  disabled: boolean
}>()
const emit = defineEmits<{ busy: [value: boolean]; updated: [booking: Booking]; reload: [] }>()
const router = useRouter()
const dialog = ref<HTMLDialogElement>()
const busy = ref(false)
const stale = ref(false)
const reason = ref('')
const error = ref('')
const notice = ref('')
const owner = computed(() => props.record.ownerUserId === user.value?.id)
const valid = computed(() => reason.value.trim().length > 0 && reason.value.length <= 500)
const version = ref(0)
let alive = true
onScopeDispose(() => {
  alive = false
})

function sameOwner() {
  return owner.value && storedTokens()?.user.id === props.record.ownerUserId
}
function show() {
  if (!sameOwner() || busy.value || props.disabled || !props.available) return
  if (!stale.value) {
    version.value = props.record.version
    error.value = ''
    reason.value = ''
  }
  notice.value = ''
  dialog.value?.showModal()
}
watch(
  [() => props.record.version, () => props.latestArrival?.id, () => props.available, owner],
  () => {
    if (dialog.value?.open && !busy.value) {
      stale.value = true
      error.value = '预约、成交来源或登录身份已变化，请重新核对。'
    }
  },
)
function setBusy(value: boolean) {
  busy.value = value
  emit('busy', value)
}
function matches(i: Intent) {
  const r = props.record
  return (
    i &&
    Number.isSafeInteger(i.id) &&
    i.id > 0 &&
    i.ownerUserId === r.ownerUserId &&
    i.tenantUserId === r.tenantUserId &&
    i.unitId === r.unitId
  )
}
function follow(i: Intent) {
  dialog.value?.close()
  void router.push({ path: '/owner/bookings', query: { tab: 'intents', id: i.id } })
}

// 连接断开也可能已预留成交奖励。先查本人记录，避免重发写请求。
async function reconcile() {
  const { id, ownerUserId, tenantUserId, unitId } = props.record
  const [booking, items] = await Promise.all([
    request<Booking>('/api/owner/workspace/bookings/' + id),
    readOwnerPages<Intent>('/api/intents'),
  ])
  if (!alive || !sameOwner()) return
  if (
    booking.id !== id ||
    booking.ownerUserId !== ownerUserId ||
    booking.tenantUserId !== tenantUserId ||
    booking.unitId !== unitId
  )
    throw new Error('预约信息不匹配，请刷新页面核对。')
  const existing = items.find(
    (i) => matches(i) && ['DRAFT', 'REVIEW', 'DISPUTED', 'ACTIVE'].includes(i.status),
  )
  if (existing) return follow(existing)
  stale.value = false
  dialog.value?.close()
  notice.value = error.value + ' 已重新读取预约，请核对当前记录后再操作。'
  emit('updated', booking)
  emit('reload')
}
async function submit() {
  if (busy.value || props.disabled || !sameOwner()) return
  if (!stale.value && (!valid.value || !props.available || props.record.version !== version.value)) return
  setBusy(true)
  try {
    if (!stale.value) {
      error.value = ''
      try {
        const intent = await post<Intent>('/api/bookings/' + props.record.id + '/intent', {
          version: version.value,
          reason: reason.value.trim(),
        })
        if (!alive || !sameOwner()) return
        if (matches(intent)) return follow(intent)
        throw new ApiError(409, '无法核对本次成交意向。')
      } catch (e) {
        if (!alive || !sameOwner()) return
        error.value = (e as Error).message
        if (e instanceof ApiError && [400, 401, 403, 422, 429].includes(e.status)) return
        stale.value = true
      }
    }
    await reconcile()
  } catch {
    if (alive) error.value = '尚未核实提交结果，请先重新读取预约和意向。'
  } finally {
    setBusy(false)
  }
}
</script>

<template>
  <button
    v-if="available && owner"
    type="button"
    class="offline-open"
    :disabled="disabled || busy"
    @click="show"
  >
    {{ stale ? '核对线下成交结果' : '发起线下成交意向' }}
  </button>
  <small v-if="notice" role="alert"
    >{{ notice }}
    <RouterLink v-if="/余额|预算|资金/.test(notice)" to="/owner/wallet">查看推广预算</RouterLink>
  </small>
  <Teleport to="body">
    <dialog
      ref="dialog"
      class="offline-intent"
      aria-labelledby="offline-title"
      @cancel="busy && $event.preventDefault()"
    >
      <header>
        <h2 id="offline-title">核对线下成交意向</h2>
        <button type="button" class="text-button" :disabled="busy" @click="dialog?.close()">关闭</button>
      </header>
      <p>{{ record.community || record.title }} · {{ record.unitName }}</p>
      <dl>
        <dt>租客</dt>
        <dd>{{ record.tenantName || '租客 #' + record.tenantUserId }}</dd>
        <template v-if="latestArrival">
          <dt>最新有效到场</dt>
          <dd>预约 #{{ latestArrival.id }}</dd>
          <dt>预计成交预留</dt>
          <dd>¥{{ money(latestArrival.source?.dealFen ?? 0) }}</dd>
        </template>
      </dl>
      <p>以提交时该租客在此单元最近创建且有效到场的预约为准。成交奖励单独预留，不抵扣到场奖励。</p>
      <p>
        请双方在 24
        小时内分别确认已线下签约、支付首租并提交凭证。逾期未提交且未进入争议，将关闭意向并释放预留。
      </p>
      <form @submit.prevent="submit">
        <label v-if="!stale"
          >发起依据
          <textarea
            v-model="reason"
            maxlength="500"
            :disabled="busy"
            rows="3"
            required
            placeholder="说明双方已商定的签约安排，最多 500 字"
          />
        </label>
        <p v-if="error" class="alert" role="alert">{{ error }}</p>
        <RouterLink v-if="/余额|预算|资金/.test(error)" to="/owner/wallet">查看推广预算</RouterLink>
        <button :disabled="busy || disabled || !owner || (!stale && (!valid || !available))">
          {{ busy ? '正在核对…' : stale ? '重新读取预约和意向' : '确认发起' }}
        </button>
      </form>
    </dialog>
  </Teleport>
</template>

<style scoped>
button.offline-open {
  padding: 9px 14px;
  min-height: 40px;
  color: var(--ob-mint);
  border: 1px solid currentColor;
  background: transparent;
  border-radius: 5px;
  font-size: 14px;
}
.offline-intent {
  width: min(462px, calc(100vw - 24px));
  max-height: calc(100dvh - 32px);
  overflow: auto;
  padding: clamp(18px, 4vw, 28px);
  color: var(--theme-text, #192e2b);
  background: var(--theme-surface, #fff);
  border-radius: 16px;
  border: 1px solid var(--theme-border, #e2ebe9);
  overflow-wrap: anywhere;
}
.offline-intent::backdrop {
  background: #0a272570;
}
header {
  display: flex;
  gap: 12px;
  align-items: center;
  justify-content: space-between;
}
h2 {
  margin: 0;
  font-size: 20px;
}
header button {
  flex: none;
}
dl {
  display: grid;
  grid-template-columns: auto minmax(0, 1fr);
  gap: 8px 16px;
  padding: 14px;
  background: var(--theme-raised, #f2f8f6);
}
dt,
p:not(.alert) {
  color: var(--theme-muted, #52645f);
}
p {
  font-size: 14px;
  line-height: 1.65;
}
dd {
  margin: 0;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}
label {
  display: grid;
  gap: 6px;
}
textarea {
  width: 100%;
  min-width: 0;
}
form button {
  margin-top: 16px;
  width: 100%;
}
</style>
