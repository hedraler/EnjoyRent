<script setup lang="ts">
import { computed, onScopeDispose, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { ApiError, post, user } from '../../api'
import { positiveId } from '../../business-notices'
import { stateName, type Intent, type Reward } from '../../journey'
import { ownerApi, useOwnerRead, useOwnerWorkspace } from '../../owner-workspace'
import { localTime, money, type Page } from '../../types'
import FileUploader from '../FileUploader.vue'
import MaterialPreview from '../MaterialPreview.vue'
import OutlineIcon from '../OutlineIcon.vue'
import PaginationBar from '../PaginationBar.vue'
import OwnerIntentRegister from './OwnerIntentRegister.vue'
import { intentHome, intentPhase, type IntentFilters } from './intent-filters'
import './owner-intent-filters.css'

type Row = Intent | Reward
type Action = 'confirm' | 'cancel' | 'dispute'
const props = defineProps<{ tab: 'intents' | 'rewards' }>()
const emit = defineEmits<{ busy: [value: boolean] }>()
const route = useRoute()
const { revision, open } = useOwnerWorkspace()
const linked = route.query.id !== undefined
const linkedId = positiveId(route.query.id)
const isIntent = computed(() => props.tab === 'intents')
const showRegister = computed(() => isIntent.value && !linked)
const filters = ref<IntentFilters>({ property: null, tenant: null })
const keyword = ref('')
const conditionNames = computed(() =>
  [filters.value.property?.name, filters.value.tenant?.name, keyword.value.trim()]
    .filter(Boolean)
    .join('」和「'),
)
const intentSize = 4
const recordLabel = computed(() => (isIntent.value ? '成交意向' : '奖励'))
const page = ref(1),
  selectedId = ref(0)
const { data, loading, error, reload } = useOwnerRead<Row | Page<Row>>(
  () => {
    if (!user.value || (linked && !linkedId)) return ''
    if (showRegister.value) {
      const args = new URLSearchParams({
        perspective: 'owner',
        page: String(page.value),
        size: String(intentSize),
      })
      if (keyword.value.trim()) args.set('keyword', keyword.value.trim())
      if (filters.value.property) args.set('propertyId', String(filters.value.property.id))
      if (filters.value.tenant) args.set('tenantUserId', String(filters.value.tenant.id))
      return '/api/intents?' + args
    }
    return linked
      ? `${ownerApi}/${props.tab}/${linkedId}`
      : `/api/${props.tab}?perspective=owner&page=${page.value}`
  },
  revision,
  !isIntent.value,
)
function belongs(row: Row) {
  return row.ownerUserId === user.value?.id && (isIntent.value ? 'ownerConfirmed' in row : 'kind' in row)
}
const listing = computed(() =>
  data.value && 'items' in data.value && !linked && data.value.page === page.value ? data.value : null,
)
const linkedRecord = computed(() => {
  const row = data.value
  return linked && row && 'id' in row && row.id === linkedId && belongs(row) ? row : null
})
const records = computed(() =>
  linkedRecord.value ? [linkedRecord.value] : (listing.value?.items.filter(belongs) ?? []),
)
const problem = computed(
  () =>
    error.value ||
    (linked && (!linkedId || (data.value && !linkedRecord.value))
      ? `无法查看这条${recordLabel.value}。`
      : ''),
)
const selected = computed(() => records.value.find((row) => row.id === selectedId.value) ?? records.value[0])
const intent = computed(() => (selected.value && 'ownerConfirmed' in selected.value ? selected.value : null))
const intentRows = computed(() => records.value.filter((r): r is Intent => 'ownerConfirmed' in r))
const confirmed = computed(() => {
  const i = intent.value
  return {
    owner: !!(i?.contractId ? i.ownerSignedAt : i?.ownerConfirmed),
    tenant: !!(i?.contractId ? i.tenantSignedAt : i?.tenantConfirmed),
  }
})
const reward = computed(() => (selected.value && 'kind' in selected.value ? selected.value : null))
const rewardName = (r: Reward) => (r.kind === 'ARRIVAL_REWARD' ? '到场奖励' : '独立成交奖励')
const house = (i: Intent) =>
  [i.home?.title || i.home?.community, i.home?.unitName].filter(Boolean).join(' · ') ||
  `出租对象 #${i.unitId}`
const bookingLink = (bookingId: number) => ({ path: '/owner/bookings', query: { id: bookingId } })

const form = ref<Action | null>(null),
  reason = ref(''),
  signed = ref(false),
  paid = ref(false)
const formTarget = ref<{ id: number; version?: number } | null>(null)
const evidence = ref<number[]>([]),
  uploading = ref(false),
  saving = ref(false)
const failure = ref(''),
  receipt = ref('')
const formTitle = computed(() =>
  form.value === 'confirm'
    ? '确认签约与首租凭证'
    : form.value === 'cancel'
      ? '取消成交意向'
      : isIntent.value
        ? '提交成交意向争议'
        : '提出奖励异议',
)
let active = true
onScopeDispose(() => {
  active = false
})
function resetForm() {
  form.value = null
  formTarget.value = null
  signed.value = false
  paid.value = false
  evidence.value = []
  reason.value = ''
  uploading.value = false
}
function select(id: number) {
  resetForm()
  selectedId.value = id
  failure.value = ''
  receipt.value = ''
}
function changePage(value: number) {
  select(0)
  page.value = value
}
function changeFilters(value: IntentFilters) {
  filters.value = value
  changePage(1)
}
function search(value: string) {
  keyword.value = value
  changePage(1)
}
function clearFilters() {
  keyword.value = ''
  changeFilters({ property: null, tenant: null })
}
watch(listing, (value) => {
  if (showRegister.value && value && value.page > 1 && !value.items.length)
    changePage(Math.max(1, Math.ceil(value.total / value.size)))
})
function canApply(action: Action) {
  const i = intent.value
  if (i) {
    if (action === 'confirm')
      return i.status === 'DRAFT' && !i.contractId && !i.ownerConfirmed && Date.parse(i.deadline) > Date.now()
    return action === 'cancel' ? i.status === 'DRAFT' : ['DRAFT', 'REVIEW'].includes(i.status)
  }
  return action === 'dispute' && reward.value?.status === 'WAITING'
}
function begin(action: Action) {
  const row = selected.value
  if (loading.value || !row || !canApply(action)) return
  resetForm()
  failure.value = ''
  receipt.value = ''
  formTarget.value = { id: row.id, version: 'version' in row ? row.version : undefined }
  form.value = action
}
function formMatches(row: Row | undefined) {
  return (
    !!row &&
    row.id === formTarget.value?.id &&
    (!('version' in row) || row.version === formTarget.value.version)
  )
}
watch([selected, loading], () => {
  if (
    form.value &&
    !saving.value &&
    !loading.value &&
    (!formMatches(selected.value) || !canApply(form.value))
  ) {
    resetForm()
    failure.value = '记录已变化，请核对后重新办理。'
  }
})
async function submit() {
  const row = selected.value,
    action = form.value
  if (!row || !action || loading.value || saving.value || uploading.value || !belongs(row)) return
  if (!formMatches(row) || !canApply(action)) {
    resetForm()
    failure.value = '办理条件已变化，请核对最新记录。'
    reload()
    return
  }
  if (
    action === 'confirm'
      ? !signed.value || !paid.value || !evidence.value.length
      : reason.value.trim().length < 10
  )
    return
  const account = user.value?.id
  saving.value = true
  emit('busy', true)
  failure.value = ''
  try {
    const version = 'version' in row ? row.version : 0
    const payload =
      action === 'confirm'
        ? { version, signed: signed.value, firstRentPaid: paid.value, evidenceFileIds: evidence.value }
        : { version, reason: reason.value.trim() }
    await post(`/api/${props.tab}/${row.id}/${action}`, payload)
    if (!active || user.value?.id !== account) return
    selectedId.value = row.id
    resetForm()
    receipt.value =
      action === 'confirm'
        ? '本人签约与首租凭证已提交。'
        : action === 'cancel'
          ? '成交意向已取消。'
          : isIntent.value
            ? '成交意向争议已提交。'
            : '奖励异议已提交。'
    revision.value++
  } catch (e) {
    if (!active || user.value?.id !== account) return
    failure.value = (e as Error).message
    if (e instanceof ApiError && [0, 403, 404, 409].includes(e.status)) {
      resetForm()
      reload()
    }
  } finally {
    if (active) {
      saving.value = false
      emit('busy', false)
    }
  }
}
</script>

<template>
  <div class="followup" :class="{ 'oi-page': isIntent }">
    <header v-if="!isIntent || linked" class="fu-title">
      <div>
        <h2>{{ isIntent ? '成交意向记录' : reward ? rewardName(reward) + '详情' : '奖励记录' }}</h2>
        <p v-if="isIntent">查看房东和租客的办理进度。</p>
        <p v-else-if="reward">奖励 #{{ reward.id }}　/　预约 #{{ reward.bookingId }}</p>
      </div>
      <button v-if="linked" class="fu-quiet" @click="open({ kind: 'notices' })">返回业务通知</button>
    </header>
    <p v-if="failure" class="fu-feedback" role="alert">{{ failure }}</p>
    <p v-if="receipt" class="fu-feedback" role="status">{{ receipt }}</p>
    <p v-if="problem" class="fu-feedback" role="alert">
      {{ problem }} <button v-if="!linked || linkedId" class="fu-quiet" @click="reload">重新读取</button>
      <RouterLink v-if="linked" :to="{ path: '/owner/bookings', query: { tab } }"
        >查看全部{{ recordLabel }}</RouterLink
      >
    </p>
    <p v-else-if="!showRegister && loading && !records.length" class="fu-empty" role="status">
      正在读取{{ recordLabel }}…
    </p>
    <p v-else-if="!showRegister && !records.length" class="fu-empty">暂无{{ recordLabel }}记录。</p>
    <div
      v-if="showRegister || (!problem && records.length)"
      class="fu-layout"
      :class="{ 'fu-reward-layout': reward && linked, 'oi-layout': showRegister }"
    >
      <OwnerIntentRegister
        v-if="showRegister"
        :rows="intentRows"
        :total="listing?.total || 0"
        :size="listing?.size || intentSize"
        :page="page"
        :selected="selected?.id"
        :filters="filters"
        :keyword="keyword"
        :disabled="saving || uploading"
        :loading="loading"
        @select="select"
        @page="changePage"
        @filters="changeFilters"
        @search="search"
        @clear="clearFilters"
      />
      <aside v-else-if="!reward || !linked" class="fu-card fu-list">
        <div class="fu-card-title">
          <h3><OutlineIcon name="file" :size="19" />{{ isIntent ? '我的意向' : '奖励记录' }}</h3>
          <small>{{ listing?.total ?? records.length }} 条记录</small>
        </div>
        <button
          v-for="row in records"
          :key="row.id"
          type="button"
          :aria-pressed="selected?.id === row.id"
          :disabled="saving || uploading"
          @click="select(row.id)"
        >
          <span
            ><small>{{ recordLabel }} #{{ row.id }}</small
            ><b>{{ 'ownerConfirmed' in row ? intentPhase(row) : stateName(row.status) }}</b></span
          >
          <strong>{{ 'ownerConfirmed' in row ? house(row) : rewardName(row) }}</strong>
          <small>{{
            'ownerConfirmed' in row
              ? '租客 #' + row.tenantUserId + '　/　' + (row.contractId ? '线上合同' : '线下凭证')
              : '关联预约 #' + row.bookingId
          }}</small>
        </button>
        <PaginationBar
          v-if="listing && !saving && !uploading"
          :page="page"
          :size="listing.size"
          :total="listing.total"
          @change="changePage"
        />
      </aside>
      <article v-if="selected" class="fu-card fu-detail">
        <header class="fu-hero">
          <template v-if="intent"
            ><div class="oi-cover-copy">
              <small
                ><OutlineIcon name="book" :size="15" />
                {{ intent.contractId ? '线上' : '线下' }}成交意向　│　#{{ intent.id }}</small
              >
              <h3 :aria-label="'成交意向 #' + intent.id + ' · ' + intentPhase(intent)">
                {{ intentHome(intent) }}
              </h3>
              <p>
                {{ intent.home?.unitName || '单元 #' + intent.unitId }}　│　{{
                  intent.tenantName || '租客 #' + intent.tenantUserId
                }}
              </p>
            </div>
            <img
              v-if="intent.home?.coverFileId"
              :src="'/api/files/' + intent.home.coverFileId + '/content'"
              alt="出租单元照片"
            />
          </template>
          <template v-else-if="reward"
            ><small
              >房东出资金额 <b>{{ stateName(reward.status) }}</b></small
            >
            <h3 class="fu-amount">¥ {{ money(reward.grossFen) }}</h3>
            {{ rewardName(reward) }}总额</template
          >
        </header>
        <form v-if="form" class="fu-form" @submit.prevent="submit">
          <h3>{{ formTitle }}</h3>
          <template v-if="form === 'confirm'">
            <label
              ><input v-model="signed" type="checkbox" required :disabled="saving" /> 已完成线下签约</label
            >
            <label
              ><input v-model="paid" type="checkbox" required :disabled="saving" />
              首笔租金已完成线下支付</label
            >
            <fieldset :disabled="saving">
              <FileUploader
                v-model="evidence"
                purpose="LEASE_EVIDENCE"
                label="本人合同 / 首租凭证（私有）"
                :max="3"
                @busy="uploading = $event"
              />
            </fieldset>
          </template>
          <label v-else
            >{{ form === 'cancel' ? '取消原因' : '核查依据' }}
            <textarea
              v-model="reason"
              required
              minlength="10"
              maxlength="500"
              :disabled="saving"
              placeholder="填写至少 10 字的具体原因"
            />
          </label>
          <div class="fu-actions">
            <button
              class="fu-primary"
              :disabled="
                loading ||
                saving ||
                uploading ||
                (form === 'confirm' ? !signed || !paid || !evidence.length : reason.trim().length < 10)
              "
            >
              {{
                saving
                  ? '正在提交…'
                  : form === 'confirm'
                    ? '提交本人确认'
                    : form === 'cancel'
                      ? '确认取消意向'
                      : isIntent
                        ? '提交争议'
                        : '提交异议，冻结结算'
              }}</button
            ><button type="button" class="fu-quiet" :disabled="saving || uploading" @click="resetForm">
              返回详情
            </button>
          </div>
        </form>
        <template v-else>
          <div v-if="intent" class="fu-body">
            <header class="oi-progress-head">
              <h3>双方确认进度</h3>
              <span
                >已有 {{ Number(confirmed.owner) + Number(confirmed.tenant) }} 方{{
                  intent.contractId ? '签署' : '提交'
                }}</span
              >
            </header>
            <div class="oi-comparison">
              <section
                v-for="side in ['owner', 'tenant'] as const"
                :key="side"
                :class="{ done: confirmed[side] }"
              >
                <small
                  ><OutlineIcon :name="side === 'owner' ? 'building' : 'user'" :size="15" />
                  {{ side === 'owner' ? '房东（我）' : '租客' }}</small
                >
                <div>
                  <strong>{{
                    side === 'owner'
                      ? intent.ownerName || user?.username
                      : intent.tenantName || '租客 #' + intent.tenantUserId
                  }}</strong>
                  <b
                    ><OutlineIcon :name="confirmed[side] ? 'check' : 'clock'" :size="13" />{{
                      confirmed[side]
                        ? intent.contractId
                          ? '已签署'
                          : '已提交确认'
                        : intent.contractId
                          ? '待签署'
                          : side === 'owner' && canApply('confirm')
                            ? '待我确认'
                            : '未确认'
                    }}</b
                  >
                </div>
                <p>
                  {{
                    intent.contractId
                      ? confirmed[side]
                        ? '已签署线上合同。'
                        : '请在合同中核对并签署。'
                      : confirmed[side]
                        ? '本人凭证仅对提交方和平台可见。'
                        : '需提交本人签约及首租凭证。'
                  }}
                </p>
              </section>
            </div>
            <p class="oi-rule">
              <OutlineIcon name="shield" :size="15" />{{
                intent.contractId
                  ? '双方签署后，按合同账单办理首租。'
                  : '双方提交齐备后，平台核查签约与首租凭证。'
              }}
            </p>
            <dl>
              <div>
                <dt>意向办理截止</dt>
                <dd>{{ localTime(intent.deadline) }}</dd>
              </div>
              <div>
                <dt>独立成交奖励</dt>
                <dd>{{ intent.source ? '¥' + money(intent.source.dealFen) : '无推广奖励' }}</dd>
              </div>
              <div>
                <dt>到场预约</dt>
                <dd>
                  <RouterLink :to="bookingLink(intent.bookingId)">#{{ intent.bookingId }} ›</RouterLink>
                </dd>
              </div>
            </dl>
            <div v-if="intent.ownerEvidence?.length" class="fu-evidence">
              <strong>本人凭证</strong
              ><MaterialPreview v-for="file in intent.ownerEvidence" :key="file" :id="file" />
            </div>
            <p v-if="intent.reviewReason" class="fu-note">{{ intent.reviewReason }}</p>
          </div>
          <div v-else-if="reward" class="fu-body">
            <h3>金额明细</h3>
            <dl>
              <div>
                <dt>推广奖励总额</dt>
                <dd>¥{{ money(reward.grossFen) }}</dd>
              </div>
              <div>
                <dt>平台服务费</dt>
                <dd>¥{{ money(reward.feeFen) }}</dd>
              </div>
              <div>
                <dt>创作者实得</dt>
                <dd>¥{{ money(reward.netFen) }}</dd>
              </div>
              <div>
                <dt>异议期截止</dt>
                <dd>{{ localTime(reward.eligibleAt) }}</dd>
              </div>
            </dl>
            <p v-if="reward.reason" class="fu-note">{{ reward.reason }}</p>
            <p v-if="reward.reversed" class="fu-note">本笔奖励已冲正。</p>
          </div>
          <footer class="fu-actions">
            <button
              v-if="canApply('confirm')"
              class="fu-primary"
              aria-label="确认签约与首租凭证"
              :disabled="loading"
              @click="begin('confirm')"
            >
              提交本人凭证
            </button>
            <RouterLink
              v-if="intent?.contractId"
              class="fu-primary"
              :to="{ path: '/owner/contracts', query: { id: intent.contractId } }"
              >查看线上合同与租金账单</RouterLink
            >
            <RouterLink
              v-if="intent?.contractId && intent.firstBillId"
              :to="{ path: '/owner/contracts', query: { id: intent.contractId, bill: intent.firstBillId } }"
              >查看首租账单</RouterLink
            >
            <button v-if="canApply('cancel')" class="fu-quiet" :disabled="loading" @click="begin('cancel')">
              取消意向
            </button>
            <button v-if="canApply('dispute')" class="fu-quiet" :disabled="loading" @click="begin('dispute')">
              {{ intent ? '提出争议' : '提出异议，冻结结算' }}
            </button>
            <RouterLink v-if="!isIntent" :to="bookingLink(selected.bookingId)">查看到场预约</RouterLink>
            <RouterLink
              v-if="!linked && reward?.intentId"
              :to="{ path: '/owner/bookings', query: { tab: 'intents', id: reward.intentId } }"
              >查看成交意向</RouterLink
            >
          </footer>
        </template>
      </article>
      <div v-else-if="showRegister" class="oi-empty-detail">
        <span class="oi-empty-icon"><OutlineIcon name="filter" :size="25" /></span>
        <h3>
          {{
            loading
              ? '正在读取成交意向…'
              : problem
                ? '暂时无法读取成交意向'
                : filters.property && filters.tenant && !keyword.trim()
                  ? '该房源与租客暂无成交意向'
                  : '暂无符合条件的成交意向'
          }}
        </h3>
        <template v-if="!loading && !problem && conditionNames">
          <p>当前条件为「{{ conditionNames }}」。</p>
          <div class="oi-empty-actions">
            <button
              v-if="filters.tenant"
              class="oi-primary"
              @click="changeFilters({ ...filters, tenant: null })"
            >
              移除租客条件
            </button>
            <button
              v-else-if="filters.property"
              class="oi-primary"
              @click="changeFilters({ ...filters, property: null })"
            >
              移除房源条件
            </button>
            <button class="oi-secondary" @click="clearFilters">清空筛选</button>
          </div>
        </template>
      </div>
      <aside v-if="reward && linked" class="fu-card">
        <div class="fu-card-title">
          <h3><OutlineIcon name="calendar" :size="18" />关联预约</h3>
        </div>
        <dl class="fu-body">
          <div>
            <dt>关联预约</dt>
            <dd>
              <RouterLink :to="bookingLink(reward.bookingId)">#{{ reward.bookingId }}</RouterLink>
            </dd>
          </div>
          <div v-if="reward.intentId">
            <dt>成交意向</dt>
            <dd>
              <RouterLink :to="{ path: '/owner/bookings', query: { tab: 'intents', id: reward.intentId } }"
                >#{{ reward.intentId }}</RouterLink
              >
            </dd>
          </div>
          <div>
            <dt>奖励记录</dt>
            <dd>#{{ reward.id }}</dd>
          </div>
          <div>
            <dt>预算出资方</dt>
            <dd>房东（本人）</dd>
          </div>
        </dl>
      </aside>
    </div>
  </div>
</template>
<style scoped>
.fu-title,
.fu-card-title,
.fu-list button > span,
.fu-actions,
dl > div {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}
.fu-title {
  margin: 0 0 20px;
}
.followup :is(h2, h3, p, dl, dd) {
  margin: 0;
}
.followup h2 {
  font-size: 26px;
  line-height: 1.35;
}
.followup h3 {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 18px;
}
.fu-title p,
.followup small,
.followup dt {
  color: var(--ob-muted);
}
.fu-title p {
  margin-top: 4px;
}
.fu-layout {
  display: grid;
  grid-template-columns: minmax(205px, 0.47fr) minmax(0, 1fr);
  align-items: start;
  gap: 18px;
}
.fu-reward-layout {
  grid-template-columns: minmax(0, 1.7fr) minmax(225px, 1fr);
}
.fu-card,
.fu-empty {
  background: var(--ob-panel);
  border: 1px solid var(--ob-line);
  border-radius: 9px;
  overflow: hidden;
}
.fu-card-title,
.fu-actions {
  padding: 16px 22px;
}
.fu-card-title {
  border-bottom: 1px solid var(--ob-line);
}
.followup small {
  font-size: 12px;
}
.fu-list > button {
  display: grid;
  gap: 7px;
  width: 100%;
  text-align: left;
  background: transparent;
  color: var(--ob-ink);
  border: 0;
  border-radius: 0;
  padding: 16px 18px;
}
.fu-list > button + button {
  border-top: 1px solid var(--ob-line);
}
.fu-list > button[aria-pressed='true'] {
  background: var(--ob-soft);
  box-shadow: inset 3px 0 var(--ob-mint);
}
.fu-list b,
.fu-hero b {
  font-size: 12px;
  font-weight: 600;
  background: var(--ob-raised);
  color: var(--ob-sand);
  padding: 3px 7px;
  border-radius: 4px;
}
.fu-hero {
  padding: 23px;
  background: var(--ob-soft);
  border-bottom: 1px solid var(--ob-line);
}
.fu-hero h3 {
  font-size: 24px;
  line-height: 1.4;
  margin: 4px 0;
}
.fu-hero h3.fu-amount {
  font-size: 38px;
}
.fu-hero p {
  color: var(--ob-muted);
  overflow-wrap: anywhere;
}
.fu-hero > small {
  display: flex;
  align-items: center;
  justify-content: space-between;
}
.fu-body,
.fu-form {
  padding: 14px 23px 18px;
}
.fu-body dl > div,
dl.fu-body > div {
  padding: 11px 0;
}
.fu-body dl > div + div,
dl.fu-body > div + div {
  border-top: 1px solid var(--ob-line);
}
.followup dd {
  text-align: end;
  font-weight: 650;
}
.fu-form {
  display: grid;
  gap: 16px;
}
.fu-form label {
  display: block;
}
.fu-form input[type='checkbox'] {
  width: auto;
  vertical-align: middle;
}
.fu-form textarea {
  display: block;
  width: 100%;
  min-height: 90px;
  margin-top: 8px;
  background: var(--ob-bg);
  color: var(--ob-ink);
  border: 1px solid var(--ob-line);
  padding: 10px;
  border-radius: 5px;
}
.fu-form fieldset {
  min-width: 0;
  margin: 0;
  padding: 0;
  border: 0;
}
.fu-form .fu-actions {
  padding: 0;
  border: 0;
}
.fu-evidence {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
  margin-top: 12px;
}
.followup :is(.fu-note, .fu-feedback) {
  padding: 12px 16px;
  border-radius: 5px;
  background: var(--ob-raised);
  color: var(--ob-ink);
}
.followup .fu-feedback {
  margin-bottom: 12px;
}
.fu-actions {
  flex-wrap: wrap;
  justify-content: flex-start;
  border-top: 1px solid var(--ob-line);
}
.followup a,
.followup button.fu-quiet {
  display: inline-flex;
  align-items: center;
  min-height: 34px;
  background: transparent;
  border: 0;
  padding: 3px 0;
  color: var(--ob-mint);
  font-size: 14px;
}
.followup .fu-primary {
  display: inline-flex;
  align-items: center;
  background: var(--ob-mint);
  color: var(--ob-on-accent);
  font-weight: 650;
  border: 0;
  border-radius: 5px;
  padding: 9px 14px;
}
.fu-empty {
  padding: 28px;
}
@media (max-width: 760px) {
  .fu-layout,
  .fu-reward-layout {
    grid-template-columns: minmax(0, 1fr);
  }
  .fu-title,
  .fu-card-title {
    flex-wrap: wrap;
  }
  .fu-hero,
  .fu-body,
  .fu-form,
  .fu-actions,
  .fu-card-title {
    padding: 16px;
  }
}
</style>
