<script setup lang="ts">
import { computed, nextTick, onScopeDispose, ref } from 'vue'
import { post, request, storedTokens, user } from '../../api'
import { stateName, type Booking } from '../../journey'
import { localTime } from '../../types'

// 租客仅可核对本人预约关联的奖励状态，不读取出资人与创作者的账本或他人的异议理由。
interface TenantReward {
  id: number
  bookingId: number
  kind: 'ARRIVAL_REWARD' | 'DEAL_REWARD'
  status: 'WAITING' | 'DISPUTED' | 'REJECTED' | 'SETTLED'
  eligibleAt: string
  reversed: boolean
  version: number
}
const props = defineProps<{ record: Booking }>()
const modal = ref<HTMLDialogElement>()
const rewards = ref<TenantReward[]>([])
const selected = ref<TenantReward>()
const loading = ref(false)
const writing = ref(false)
const busy = computed(() => loading.value || writing.value)
const error = ref('')
const notice = ref('')
const reason = ref('')
const valid = computed(() => reason.value.trim().length >= 10 && reason.value.length <= 500)
const { id, tenantUserId } = props.record
const current = () =>
  props.record.id === id &&
  user.value?.id === tenantUserId &&
  storedTokens()?.user.id === tenantUserId &&
  !!modal.value?.open
const rewardName = (item: TenantReward) => (item.kind === 'ARRIVAL_REWARD' ? '到场奖励' : '成交奖励')
let read: AbortController | undefined

// 每笔预约的到场奖励、成交奖励各至多一笔。记录不完整时不能根据默认值发起资金操作。
function validRewards(items: TenantReward[]) {
  return (
    Array.isArray(items) &&
    items.length <= 2 &&
    items.every(
      (item) =>
        item?.bookingId === id &&
        Number.isSafeInteger(item.id) &&
        item.id > 0 &&
        Number.isSafeInteger(item.version) &&
        item.version >= 0 &&
        ['ARRIVAL_REWARD', 'DEAL_REWARD'].includes(item.kind) &&
        ['WAITING', 'DISPUTED', 'REJECTED', 'SETTLED'].includes(item.status) &&
        typeof item.reversed === 'boolean' &&
        (!item.reversed || item.status === 'SETTLED') &&
        typeof item.eligibleAt === 'string' &&
        Number.isFinite(Date.parse(item.eligibleAt)),
    ) &&
    new Set(items.map((item) => item.id)).size === items.length &&
    new Set(items.map((item) => item.kind)).size === items.length
  )
}

function close() {
  read?.abort()
  read = undefined
  loading.value = false
}
onScopeDispose(close)

async function load() {
  if (!current() || loading.value) return
  const controller = new AbortController()
  read = controller
  rewards.value = []
  selected.value = undefined
  reason.value = ''
  loading.value = true
  error.value = ''
  try {
    const items = await request<TenantReward[]>('/api/bookings/' + id + '/rewards', {
      signal: controller.signal,
    })
    if (!current() || controller.signal.aborted) return
    if (!validRewards(items)) throw new Error('无法核对本次预约的奖励，请重新读取。')
    rewards.value = items
  } catch (e) {
    if (!controller.signal.aborted && current()) error.value = (e as Error).message
  } finally {
    if (read === controller) loading.value = false
  }
}

function show() {
  if (modal.value?.open) return
  notice.value = ''
  modal.value?.showModal()
  void load()
}
async function begin(item: TenantReward) {
  if (busy.value || !current() || item.status !== 'WAITING' || item.reversed) return
  notice.value = ''
  reason.value = ''
  selected.value = item
  await nextTick()
  modal.value?.querySelector('textarea')?.focus()
}
async function submit() {
  const item = selected.value
  if (
    !current() ||
    !item ||
    busy.value ||
    !valid.value ||
    item.bookingId !== id ||
    item.status !== 'WAITING' ||
    item.reversed
  )
    return
  writing.value = true
  try {
    await post('/api/rewards/' + item.id + '/dispute', { version: item.version, reason: reason.value.trim() })
    notice.value = rewardName(item) + ' #' + item.id + ' 的异议已提交。'
  } catch (e) {
    notice.value = (e as Error).message + '。请先核对本笔奖励的最新状态。'
  } finally {
    // 即使连接中断也可能已冻结。失败后只回读，禁止重放旧版本的异议。
    await load()
    writing.value = false
  }
}
</script>

<template>
  <button type="button" class="ob-link" aria-haspopup="dialog" @click="show">查看推荐奖励</button>
  <Teleport to="body">
    <dialog
      ref="modal"
      class="tenant-rewards"
      aria-labelledby="tenant-reward-title"
      @close="close"
      @cancel="writing && $event.preventDefault()"
    >
      <header>
        <h2 id="tenant-reward-title">本次预约的推荐奖励</h2>
        <button type="button" class="text-button" :disabled="writing" @click="modal?.close()">关闭</button>
      </header>
      <p class="home">{{ record.community || record.title }} · {{ record.unitName }}　预约 #{{ id }}</p>
      <p v-if="notice" class="notice" role="status">{{ notice }}</p>
      <p v-if="loading" role="status">正在核对奖励记录…</p>
      <p v-else-if="error" role="alert" class="alert">
        {{ error }}
        <button type="button" class="text-button" :disabled="busy" @click="load">重新读取奖励</button>
      </p>
      <p v-else-if="!rewards.length">本次预约暂无推荐奖励记录。</p>
      <template v-else>
        <article v-for="item in rewards" :key="item.id" :aria-label="rewardName(item) + ' #' + item.id">
          <div class="line">
            <h3>
              {{ rewardName(item) }} <small>#{{ item.id }}</small>
            </h3>
            <b>{{ item.reversed ? '已冲正' : stateName(item.status) }}</b>
          </div>
          <template v-if="!item.reversed && item.status === 'WAITING'">
            <p>
              异议期截止　<time :datetime="item.eligibleAt">{{ localTime(item.eligibleAt) }}</time>
            </p>
            <form v-if="selected?.id === item.id" @submit.prevent="submit">
              <label
                >异议依据
                <textarea
                  v-model="reason"
                  required
                  rows="3"
                  minlength="10"
                  maxlength="500"
                  :disabled="busy"
                  placeholder="请说明具体情况，10 至 500 字"
                />
              </label>
              <p>提交后只暂停这笔奖励的结算，预约款和到场记录保持不变。</p>
              <div class="actions">
                <button type="button" class="text-button" :disabled="busy" @click="selected = undefined">
                  取消
                </button>
                <button :disabled="busy || !valid">{{ writing ? '正在提交…' : '确认提交异议' }}</button>
              </div>
            </form>
            <button
              v-else
              class="text-button"
              type="button"
              :disabled="busy || !!selected"
              @click="begin(item)"
            >
              对{{ rewardName(item) }}提出异议
            </button>
          </template>
          <p v-else-if="item.status === 'DISPUTED'">结算已暂停，等待平台核查。</p>
          <RouterLink
            v-else
            class="text-link"
            :to="{ path: '/reports', query: { subjectType: 'REWARD', subjectId: item.id } }"
          >
            对{{ rewardName(item) }}提交投诉
          </RouterLink>
        </article>
      </template>
    </dialog>
  </Teleport>
</template>

<style scoped>
.tenant-rewards {
  width: min(470px, calc(100vw - 24px));
  max-height: calc(100dvh - 32px);
  padding: clamp(16px, 4vw, 28px);
  overflow: auto;
  overflow-wrap: anywhere;
  border: 1px solid var(--theme-border, #cfdacf);
  border-radius: 14px;
  color: var(--theme-text, #1d4133);
  background: var(--theme-surface, #fff);
}
.tenant-rewards::backdrop {
  background: #102f286e;
}
header,
.line {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}
header button,
b {
  flex: none;
}
h2,
h3,
p {
  margin: 0;
}
h2 {
  font-size: 21px;
}
h3 {
  font-size: 17px;
}
b,
.text-link {
  font-size: 14px;
  color: var(--theme-accent, #285940);
}
small,
p {
  font-size: 14px;
  font-weight: 400;
  color: var(--theme-muted, #607268);
}
p {
  margin-top: 8px;
  line-height: 1.65;
}
.home,
.notice {
  margin-bottom: 15px;
}
.notice {
  color: inherit;
}
article {
  margin-top: 14px;
  padding-top: 16px;
  border-top: 1px solid var(--theme-border, #cfdacf);
}
.text-link,
article button.text-button {
  display: inline-flex;
  align-items: center;
  min-height: 40px;
  padding-left: 0;
}
label {
  margin-top: 12px;
  display: grid;
  gap: 6px;
}
textarea {
  width: 100%;
  min-width: 0;
}
.actions {
  justify-content: flex-end;
  margin-top: 14px;
}
</style>
