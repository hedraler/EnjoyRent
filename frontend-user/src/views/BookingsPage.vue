<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { positiveId } from '../business-notices'
import { beijingInput, beijingInstant } from '../business-time'
import { bookingWindow } from '../components/orders/booking-calendar'
import BookingWindowHint from '../components/orders/BookingWindowHint.vue'
import { unitPath } from '../unit-details'
import { post, request, user } from '../api'
import { ensureClick } from '../promotion-clicks'
import { money, localTime, type Page } from '../types'
import { emptyPage, stateName, type Booking, type Intent, type Reward } from '../journey'
import FileUploader from '../components/FileUploader.vue'
import MaterialPreview from '../components/MaterialPreview.vue'
import PaginationBar from '../components/PaginationBar.vue'
const props = withDefaults(
  defineProps<{ perspective?: 'tenant' | 'owner' | 'creator'; initialTab?: string }>(),
  { perspective: 'tenant' },
)
const route = useRoute(), router = useRouter(),
  tab = ref(
    ['bookings', 'intents', 'rewards'].includes(String(props.initialTab ?? route.query.tab))
      ? String(props.initialTab ?? route.query.tab)
      : 'bookings',
  ),
  bookings = ref(emptyPage<Booking>()),
  intents = ref(emptyPage<Intent>()),
  rewards = ref(emptyPage<Reward>())
const error = ref(''),
  notice = ref(''),
  busy = ref(false),
  reason = ref(''),
  code = ref(''),
  issued = ref<{ code: string; expiresAt: string; bookingId: number } | null>(null)
const linkedUnit = positiveId(route.query.unitId)
const unit = ref(linkedUnit || null),
  starts = ref(''),
  requestId = ref(crypto.randomUUID()),
  demo = ref(false),
  confirmation = ref<Intent | null>(null),
  evidence = ref<number[]>([]),
  signed = ref(false),
  rentPaid = ref(false),
  uploading = ref(false)
const paymentOptionsReady = ref(false)
const windowRange = ref(bookingWindow(Date.now()))
const invalidTime = computed(() => !!starts.value && !windowRange.value.allows(Date.parse(starts.value + ':00+08:00')))
let clock: number | undefined
const recordId = positiveId(route.query.id)
const contractPath = props.perspective === 'owner' ? '/owner/contracts' : '/contracts'
function single<T>(item: T): Page<T> {
  return { items: [item], total: 1, page: 1, size: 10 }
}
async function load(page = 1) {
  error.value = ''
  try {
    if (tab.value === 'bookings') {
      if (props.perspective === 'owner' && recordId) {
        const item = await request<Booking>(`/api/owner/workspace/bookings/${recordId}`)
        if (item.ownerUserId !== user.value?.id) throw new Error('此预约不属于当前房东')
        bookings.value = single(item)
      } else bookings.value = await request<Page<Booking>>(
        `/api/bookings?page=${page}&perspective=${props.perspective}`,
      )
    }
    if (tab.value === 'intents') {
      if (props.perspective !== 'creator' && recordId) {
        const prefix = props.perspective === 'owner' ? '/api/owner/workspace' : '/api'
        const item = await request<Intent>(`${prefix}/intents/${recordId}`)
        const party = props.perspective === 'owner' ? item.ownerUserId : item.tenantUserId
        if (party !== user.value?.id) throw new Error('此成交意向不属于当前身份')
        intents.value = single(item)
      } else intents.value = await request<Page<Intent>>(
        `/api/intents?page=${page}&perspective=${props.perspective}`,
      )
    }
    if (tab.value === 'rewards') {
      if (props.perspective === 'owner' && recordId) {
        rewards.value = single(await request<Reward>(`/api/owner/workspace/rewards/${recordId}`))
      } else rewards.value = await request<Page<Reward>>(
        `/api/rewards?page=${page}&perspective=${props.perspective}`,
      )
    }
    if (tab.value === 'bookings') {
      demo.value = (await request<{ enabled: boolean }>('/api/wallet/top-up-options')).enabled
      paymentOptionsReady.value = true
    }
  } catch (e) {
    error.value = (e as Error).message
  }
}
async function act(work: () => Promise<unknown>) {
  if (busy.value) return
  busy.value = true
  error.value = ''
  notice.value = ''
  try {
    await work()
    await load()
    notice.value = '操作已完成'
  } catch (e) {
    error.value = (e as Error).message
  } finally {
    busy.value = false
  }
}
function action(version: number) {
  if (reason.value.trim().length < 10) throw new Error('请先填写至少10字的操作或核查依据')
  return { version, reason: reason.value.trim() }
}
function create() {
  return act(async () => {
    const startsAt = beijingInstant(starts.value)
    windowRange.value = bookingWindow(Date.now())
    if (!windowRange.value.allows(Date.parse(startsAt))) throw new Error('请在可预约时段内选择看房时间')
    const unitId = linkedUnit || unit.value
    if (!unitId) throw new Error('请选择出租对象')
    await ensureClick(unitId)
    await post('/api/bookings', {
      unitId,
      startsAt,
      requestId: requestId.value,
    })
    requestId.value = crypto.randomUUID()
    starts.value = ''
  })
}
function bookingAction(item: Booking, path: string) {
  return act(() => post(`/api/bookings/${item.id}/${path}`, action(item.version)))
}
function intentAction(item: Intent, path: string) {
  return act(() => post(`/api/intents/${item.id}/${path}`, action(item.version)))
}
function showCode(item: Booking) {
  return act(async () => {
    const result = await post<{ code: string; expiresAt: string }>(
      `/api/bookings/${item.id}/arrival-code`,
      {},
    )
    issued.value = { ...result, bookingId: item.id }
  })
}
function confirm() {
  if (!confirmation.value) return
  const selected = confirmation.value
  return act(async () => {
    await post(`/api/intents/${selected.id}/confirm`, {
      version: selected.version,
      signed: signed.value,
      firstRentPaid: rentPaid.value,
      evidenceFileIds: evidence.value,
    })
    confirmation.value = null
    evidence.value = []
  })
}
function beginConfirmation(value: Intent) {
  confirmation.value = value
  evidence.value = []
  signed.value = false
  rentPaid.value = false
}
function switchTab(value: string) {
  if (recordId) {
    void router.push({ path:route.path, query:{ tab:value } })
    return
  }
  tab.value = value
  error.value = ''
  confirmation.value = null
  load()
}
onMounted(() => {
  if (props.perspective === 'tenant') {
    clock = window.setInterval(() => { windowRange.value = bookingWindow(Date.now()) }, 1000)
  }
  void load()
})
onBeforeUnmount(() => window.clearInterval(clock))
</script>
<template>
  <section class="container page bookings-page">
    <header class="page-heading">
      <div>
        <h1>{{ props.perspective === 'owner' ? '接待预约' : '我的看房与合作进度' }}</h1>
        <p class="muted">查看预约、到场与成交进度，按当前状态办理下一步。</p>
      </div>
    </header>
    <div class="page-tabs" aria-label="预约业务分类">
      <button
        v-for="item in [
          { id: 'bookings', name: '看房预约' },
          { id: 'intents', name: '成交意向' },
          { id: 'rewards', name: '奖励与收益' },
        ].filter((item) => (props.initialTab ? item.id === props.initialTab : item.id !== 'rewards' || (props.perspective === 'owner' && tab === 'rewards')))"
        :key="item.id"
        :aria-pressed="tab === item.id"
        @click="switchTab(item.id)"
      >
        {{ item.name }}</button
      ><button class="tab-refresh" @click="load()">刷新进度</button>
    </div>
    <p v-if="error" class="alert" role="alert">{{ error }}</p>
    <p v-if="notice" class="quiet-note" role="status">{{ notice }}</p>
    <div class="booking-workspace">
      <div class="booking-content">
        <template v-if="tab === 'bookings'"
          ><article v-for="b in bookings.items" :key="b.id" class="panel">
            <h2>
              {{ b.title }} <span class="badge">{{ stateName(b.status) }}</span>
            </h2>
            <p>预约 #{{ b.id }} · 出租对象 #{{ b.unitId }} · {{ localTime(b.startsAt) }}</p>
            <p v-if="b.address">接待地址：{{ b.address }}</p>
            <p>
              预约款：{{ stateName(b.paymentStatus)
              }}<template v-if="b.paymentDeadline"> · 付款截止 {{ localTime(b.paymentDeadline) }}</template>
            </p>
            <p
              v-if="paymentOptionsReady && !demo && b.tenantUserId === user?.id && b.status === 'ACCEPTED'"
              class="quiet-note"
            >
              当前环境未开放模拟付款。<RouterLink :to="unitPath(b.propertyId, b.unitId)" class="text-link"
                >查看房源并咨询房东</RouterLink
              >，或取消后重新安排。
            </p>
            <p class="hint">
              {{
                b.source
                  ? `固定来源：创作者 #${b.source.creatorUserId}，到场 ¥${money(b.source.arrivalFen)} / 独立成交 ¥${money(b.source.dealFen)}`
                  : '自然预约，无自动推广奖励'
              }}
            </p>
            <p v-if="b.reviewReason" class="quiet-note">核查说明：{{ b.reviewReason }}</p>
            <div class="actions">
              <button
                v-if="b.ownerUserId === user?.id && b.status === 'REQUESTED'"
                :disabled="busy"
                @click="bookingAction(b, 'accept')"
              >
                接受并预留奖励</button
              ><button
                v-if="b.tenantUserId === user?.id && b.status === 'ACCEPTED' && demo"
                :disabled="busy"
                @click="act(() => post(`/api/demo/bookings/${b.id}/pay`, {}))"
              >
                模拟支付 ¥50</button
              ><button
                v-if="
                  [b.ownerUserId, b.tenantUserId].includes(user?.id ?? 0) &&
                  ['REQUESTED', 'ACCEPTED', 'PAID'].includes(b.status)
                "
                class="secondary"
                :disabled="busy"
                @click="bookingAction(b, 'cancel')"
              >
                取消预约</button
              ><button
                v-if="b.tenantUserId === user?.id && b.status === 'PAID'"
                :disabled="busy"
                @click="showCode(b)"
              >
                出示到场码</button
              ><template v-if="b.ownerUserId === user?.id && b.status === 'PAID'"
                ><label>租客到场码<input v-model="code" maxlength="32" autocomplete="off" /></label
                ><button
                  :disabled="busy"
                  @click="act(() => post(`/api/bookings/${b.id}/verify`, { version: b.version, code }))"
                >
                  核验到场
                </button></template
              ><button
                v-if="b.tenantUserId === user?.id && b.status === 'ARRIVED' && b.paymentStatus === 'PAID'"
                :disabled="busy"
                @click="bookingAction(b, 'not-renting')"
              >
                明确不租，全额退款</button
              ><RouterLink
                v-if="b.ownerUserId === user?.id && b.status === 'ARRIVED'"
                class="button"
                :to="`${contractPath}?bookingId=${b.id}&version=${b.version}`"
              >
                发送合同签约邀请</RouterLink
              ><button
                v-if="
                  [b.ownerUserId, b.tenantUserId].includes(user?.id ?? 0) &&
                  ['PAID', 'REVIEW', 'ARRIVED'].includes(b.status)
                "
                class="secondary"
                :disabled="busy"
                @click="bookingAction(b, 'explanations')"
              >
                提交说明 / 到场争议
              </button>
            </div>
            <div v-if="issued?.bookingId === b.id" class="quiet-note" role="status">
              <p>请向接待房东出示一次性到场码：</p>
              <strong class="arrival-code">{{ issued.code }}</strong>
              <p>有效至 {{ localTime(issued.expiresAt) }}，重新生成会使旧码失效。</p>
            </div>
          </article>
          <p v-if="!error && !bookings.items.length" class="empty-state">{{ props.perspective === 'owner' ? '暂无接待预约。' : '暂无预约。可从房源详情选择出租对象。' }}</p>
          <PaginationBar :page="bookings.page" :size="bookings.size" :total="bookings.total" @change="load"
        /></template>
        <template v-if="tab === 'intents'"
          ><article v-for="i in intents.items" :key="i.id" class="panel">
            <h2>
              成交意向 #{{ i.id }} <span class="badge">{{ stateName(i.status) }}</span>
            </h2>
            <p>固定到场预约 #{{ i.bookingId }} · 出租对象 #{{ i.unitId }}</p>
            <p>办理截止：{{ localTime(i.deadline) }}；争议中预算继续冻结。</p>
            <p v-if="i.contractId">
              <RouterLink :to="`${contractPath}?id=${i.contractId}`" class="button"
                >查看线上合同与租金账单</RouterLink
              >
            </p>
            <p>
              房东确认：{{ i.ownerConfirmed ? '已确认' : '未确认' }} / 租客确认：{{
                i.tenantConfirmed ? '已确认' : '未确认'
              }}
            </p>
            <p v-if="i.source">独立成交奖励 ¥{{ money(i.source.dealFen) }}，不抵扣到场奖励。</p>
            <p v-if="i.reviewReason" class="quiet-note">{{ i.reviewReason }}</p>
            <MaterialPreview
              v-for="file in i.ownerEvidence"
              :key="`owner-${file}`"
              :id="file"
            /><MaterialPreview v-for="file in i.tenantEvidence" :key="`tenant-${file}`" :id="file" />
            <div class="actions">
              <template v-if="[i.ownerUserId, i.tenantUserId].includes(user?.id ?? 0)"
                ><button
                  v-if="i.status === 'DRAFT' && !i.contractId"
                  :disabled="busy"
                  @click="beginConfirmation(i)"
                >
                  确认签约与首租凭证</button
                ><button
                  v-if="i.status === 'DRAFT'"
                  class="secondary"
                  :disabled="busy"
                  @click="intentAction(i, 'cancel')"
                >
                  取消意向</button
                ><button
                  v-if="['DRAFT', 'REVIEW'].includes(i.status)"
                  class="secondary"
                  :disabled="busy"
                  @click="intentAction(i, 'dispute')"
                >
                  提出争议
                </button></template
              >
            </div>
          </article>
          <form v-if="confirmation" class="panel form-stack" @submit.prevent="confirm">
            <h2>本人确认成交 #{{ confirmation.id }}</h2>
            <label><input v-model="signed" type="checkbox" required />已完成线下签约</label
            ><label><input v-model="rentPaid" type="checkbox" required />首笔租金已完成线下支付</label
            ><FileUploader
              v-model="evidence"
              purpose="LEASE_EVIDENCE"
              label="本人合同 / 首租凭证（私有）"
              :max="3"
              @busy="uploading = $event"
            /><button :disabled="busy || uploading || !evidence.length">提交本人确认</button
            ><button type="button" class="secondary" @click="confirmation = null">收起</button>
          </form>
          <p v-if="!error && !intents.items.length" class="empty-state">暂无成交意向。</p>
          <PaginationBar :page="intents.page" :size="intents.size" :total="intents.total" @change="load"
        /></template>
        <template v-if="tab === 'rewards'"
          ><article v-for="r in rewards.items" :key="r.id" class="panel">
            <h2>
              {{ r.kind === 'ARRIVAL_REWARD' ? '到场奖励' : '独立成交奖励' }}
              <span class="badge">{{ stateName(r.status) }}</span>
            </h2>
            <p>
              预约 #{{ r.bookingId }} · 总额 ¥{{ money(r.grossFen) }} / 平台费 ¥{{ money(r.feeFen) }} /
              创作者实得 ¥{{ money(r.netFen) }}
            </p>
            <p class="hint">异议期截止 {{ localTime(r.eligibleAt) }}，无争议再模拟结算。</p>
            <p>{{ r.reason }}</p>
            <p v-if="r.reversed" class="quiet-note">已通过独立流水完成整笔冲正，原结算记录保留。</p>

            <div class="actions">
              <button
                v-if="r.status === 'WAITING'"
                class="secondary"
                :disabled="busy"
                @click="act(() => post(`/api/rewards/${r.id}/dispute`, action(r.version)))"
              >
                提出异议，冻结结算
              </button>
            </div>
          </article>
          <p v-if="!error && !rewards.items.length" class="empty-state">暂无奖励记录。</p>
          <PaginationBar :page="rewards.page" :size="rewards.size" :total="rewards.total" @change="load"
        /></template>
      </div>
      <aside class="booking-side">
        <section v-if="tab === 'bookings' && props.perspective === 'tenant'" class="panel">
          <details :open="!!unit">
            <summary>预约看房</summary>
            <form class="form-stack" @submit.prevent="create">
              <label>出租对象编号<input v-model.number="unit" :readonly="!!linkedUnit" type="number" min="1" required /></label
              ><label>希望看房时间（北京时间）
                <input v-model="starts" type="datetime-local" required
                  :min="beijingInput(windowRange.firstMinute)" :max="beijingInput(windowRange.lastMinute)"
                  :aria-invalid="invalidTime" :aria-describedby="invalidTime ? 'booking-window-hint' : undefined" />
              </label>
              <BookingWindowHint v-if="invalidTime" id="booking-window-hint" :range="windowRange" />
              <p class="hint">
                房东接受后15分钟内支付50元。到场不租可全退；临近取消须协商核查。推广来源在创建时固定。
              </p>
              <button :disabled="busy || !starts || invalidTime">提交预约</button>
            </form>
          </details>
        </section>
        <label class="panel form-stack"
          >操作 / 核查依据<textarea
            v-model="reason"
            maxlength="500"
            placeholder="取消、异议、人工核查等操作前，请填写至少10字的具体原因。"
          ></textarea>
        </label>
      </aside>
    </div>
  </section>
</template>
