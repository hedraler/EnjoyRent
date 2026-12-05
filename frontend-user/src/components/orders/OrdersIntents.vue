<script setup lang="ts">
import { computed, onScopeDispose, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ApiError, post, request, user } from '../../api'
import { businessDate, positiveId, timestamp } from '../../business-notices'
import { emptyPage, type Intent } from '../../journey'
import type { Page } from '../../types'
import OutlineIcon from '../OutlineIcon.vue'
import MaterialPreview from '../MaterialPreview.vue'
import PaginationBar from '../PaginationBar.vue'
import OrderIntentEvidence from './OrderIntentEvidence.vue'
import { canConfirm, dayOfMonth, dayTime, homeName, scheduleDays, stage, weekday } from './intent-schedule'
import './order-intents.css'

const router = useRouter(),
  route = useRoute()
const records = ref(emptyPage<Intent>())
const selectedId = computed(() => positiveId(route.query.id))
const currentPage = computed(() => positiveId(route.query.page) || 1)
const account = computed(() => user.value?.id)
const now = ref(Date.now())
const clock = window.setInterval(() => {
  now.value = Date.now()
}, 1000)
const selected = computed(() =>
  selectedId.value
    ? records.value.items.find((i) => i.id === selectedId.value)
    : (records.value.items.find((i) => canConfirm(i, now.value)) ?? records.value.items[0]),
)
const evidenceOpen = computed(
  () => route.query.action === 'evidence' && !!selected.value && canConfirm(selected.value, now.value),
)
const groups = computed(() => scheduleDays(records.value.items))
const reasonAction = ref<'' | 'cancel' | 'dispute'>(''),
  reason = ref('')
const busy = ref(false),
  loading = ref(false),
  error = ref(''),
  notice = ref('')
let sequence = 0,
  active = true
onScopeDispose(() => {
  active = false
  sequence++
  window.clearInterval(clock)
})

async function load() {
  const ticket = ++sequence
  loading.value = true
  error.value = ''
  try {
    const q = new URLSearchParams({ perspective: 'tenant', page: String(currentPage.value), size: '10' })
    if (selectedId.value) q.set('focusId', String(selectedId.value))
    const data = await request<Page<Intent>>('/api/intents?' + q)
    if (ticket !== sequence) return
    if (data.items.some((i) => i.tenantUserId !== account.value)) throw new Error('此记录不属于当前租客')
    records.value = data
    if (selectedId.value && !selected.value) throw new Error('未找到这笔成交意向')
  } catch (e) {
    if (ticket === sequence) {
      records.value = emptyPage<Intent>()
      error.value = (e as Error).message
    }
  } finally {
    if (ticket === sequence) loading.value = false
  }
}
watch(
  [account, currentPage, selectedId],
  ([id, page, focus], old) => {
    reasonAction.value = ''
    reason.value = ''
    notice.value = ''
    error.value = ''
    if (
      id &&
      id === old?.[0] &&
      page === records.value.page &&
      records.value.items.some((i) => i.id === focus)
    ) {
      sequence++
      loading.value = false
      return
    }
    records.value = emptyPage<Intent>()
    if (id) void load()
    else {
      sequence++
      loading.value = false
    }
  },
  { immediate: true },
)
function open(id: number, action?: string) {
  const query = {
    kind: 'intents',
    id: String(id),
    ...(records.value.page > 1 ? { page: String(records.value.page) } : {}),
    ...(action ? { action } : {}),
  }
  return router.push({ path: '/orders', query })
}
function pageChanged(page: number) {
  void router.push({ path: '/orders', query: { kind: 'intents', page: String(page) } })
}
function leases(i: Intent, bill = false) {
  return {
    path: '/orders',
    query: {
      kind: 'leases',
      id: String(i.contractId),
      ...(bill && i.firstBillId ? { view: 'bill', billId: String(i.firstBillId) } : {}),
    },
  }
}
function startReason(type: 'cancel' | 'dispute') {
  reasonAction.value = type
  reason.value = ''
  error.value = ''
}
async function act(path: 'confirm' | 'cancel' | 'dispute', body: object) {
  const item = selected.value
  if (busy.value || !item || item.tenantUserId !== account.value) return
  busy.value = true
  const id = item.id,
    actor = account.value
  const stillHere = () => active && actor === account.value && selected.value?.id === id
  error.value = ''
  notice.value = ''
  try {
    const updated = await post<Intent>('/api/intents/' + id + '/' + path, { version: item.version, ...body })
    if (!stillHere()) return
    records.value.items = records.value.items.map((i) => (i.id === id ? updated : i))
    reasonAction.value = ''
    reason.value = ''
    if (route.query.action || !selectedId.value)
      await router.replace({
        path: '/orders',
        query: { kind: 'intents', id: String(id), page: String(records.value.page) },
      })
    if (active && account.value === actor)
      notice.value =
        path === 'confirm' ? '本人确认已提交' : path === 'cancel' ? '意向已取消' : '争议已提交核查'
  } catch (e) {
    if (stillHere()) {
      if (e instanceof ApiError && e.status === 409) await load()
      if (active && account.value === actor) error.value = (e as Error).message
    }
  } finally {
    busy.value = false
  }
}
function sendReason() {
  if (reasonAction.value && reason.value.trim().length >= 10)
    void act(reasonAction.value, { reason: reason.value.trim() })
}
const months = '一 二 三 四 五 六 七 八 九 十 十一 十二'.split(' ')
const monthLabel = (iso: string) =>
  months[Number(businessDate(iso, { month: 'numeric' }).replace(/\D/g, '')) - 1] + '月'
</script>
<template>
  <section class="oi-schedule" aria-label="成交意向">
    <div v-if="error" class="oi-feedback error" role="alert">
      {{ error }} <button type="button" class="oi-link" @click="load()">刷新意向</button>
    </div>
    <p v-if="notice" class="oi-feedback" role="status">{{ notice }}</p>
    <OrderIntentEvidence
      v-if="evidenceOpen && selected"
      :key="selected.id"
      :intent="selected"
      :busy="busy"
      :now="now"
      @back="open(selected.id)"
      @confirm="act('confirm', $event)"
    />
    <template v-else>
      <header class="oi-heading">
        <h2>办理日程</h2>
        <span>{{ records.total }} 笔成交意向</span>
      </header>
      <p v-if="loading" class="oi-empty oi-panel" role="status">正在读取成交意向…</p>
      <p v-else-if="!error && !records.items.length" class="oi-empty oi-panel">
        暂无成交意向。房东在核验看房到场后可发起成交意向。
      </p>
      <div v-else-if="records.items.length" class="oi-schedule-layout">
        <div>
          <div class="oi-panel oi-agenda">
            <section v-for="group in groups" :key="group.day">
              <header class="oi-day">
                <div class="oi-calendar">
                  <span>{{ monthLabel(group.deadline) }}</span
                  ><b>{{ dayOfMonth(group.deadline) }}</b>
                </div>
                <div>
                  <h3>{{ weekday(group.deadline) }}</h3>
                  <p>
                    {{ businessDate(group.deadline, { year: 'numeric', month: 'long', day: 'numeric' }) }} ·
                    {{ group.items.length }} 笔意向截止
                  </p>
                </div>
              </header>
              <ol>
                <li v-for="i in group.items" :key="i.id" :class="{ picked: selected?.id === i.id }">
                  <div class="oi-hour">
                    <b>{{ dayTime(i.deadline) }}</b
                    ><span>截止</span>
                  </div>
                  <div class="oi-slot">
                    <button
                      type="button"
                      class="oi-record"
                      :aria-pressed="selected?.id === i.id"
                      :disabled="busy"
                      @click="open(i.id)"
                    >
                      <b class="oi-channel">{{ i.contractId ? '线上合同' : '线下成交' }}</b>
                      <span class="oi-hometitle"
                        ><strong>{{ homeName(i) }}</strong
                        ><span>{{ i.home?.unitName }}</span></span
                      >
                      <span class="oi-meta"
                        >意向 #{{ i.id }}　{{
                          i.contractId ? '合同 #' + i.contractId : '已到场预约 #' + i.bookingId
                        }}</span
                      >
                      <span class="oi-record-foot"
                        ><span>{{ stage(i, now) }}</span
                        ><OutlineIcon v-if="!i.contractId" name="next" :size="15"
                      /></span>
                    </button>
                    <RouterLink v-if="i.contractId" class="oi-contract-link" :to="leases(i)"
                      >查看合同 <OutlineIcon name="next" :size="14"
                    /></RouterLink>
                  </div>
                </li>
              </ol>
            </section>
          </div>
          <PaginationBar
            :page="records.page"
            :total="records.total"
            :size="records.size"
            @change="pageChanged"
          />
        </div>
        <aside v-if="selected" class="oi-panel oi-detail">
          <div class="oi-cover">
            <img
              v-if="selected.home?.coverFileId"
              :src="'/api/files/' + selected.home.coverFileId + '/content'"
              :alt="homeName(selected)"
            />
            <OutlineIcon v-else name="home" :size="36" />
            <span class="oi-status">{{ canConfirm(selected, now) ? '待我确认' : stage(selected, now) }}</span>
          </div>
          <div class="oi-detail-body">
            <h3>
              {{ homeName(selected) }} <small>{{ selected.home?.unitName }}</small>
            </h3>
            <p>{{ selected.contractId ? '线上合同' : '线下成交意向' }} #{{ selected.id }}</p>
            <dl>
              <div>
                <dt>房东{{ selected.contractId ? '签署' : '确认' }}</dt>
                <dd :class="{ done: selected.contractId ? selected.ownerSignedAt : selected.ownerConfirmed }">
                  {{
                    selected.contractId
                      ? selected.ownerSignedAt
                        ? '已签署'
                        : '待签署'
                      : selected.ownerConfirmed
                        ? '已确认'
                        : '待确认'
                  }}
                </dd>
              </div>
              <div>
                <dt>租客{{ selected.contractId ? '签署' : '确认' }}（我）</dt>
                <dd
                  :class="{ done: selected.contractId ? selected.tenantSignedAt : selected.tenantConfirmed }"
                >
                  {{
                    selected.contractId
                      ? selected.tenantSignedAt
                        ? '已签署'
                        : '待签署'
                      : selected.tenantConfirmed
                        ? '已确认'
                        : '未提交凭证'
                  }}
                </dd>
              </div>
            </dl>
            <MaterialPreview v-for="file in selected.tenantEvidence" :key="file" :id="file" />
          </div>
          <footer class="oi-detail-foot">
            <div class="oi-due">
              <span>办理截止</span><b>{{ timestamp(selected.deadline) }}</b>
            </div>
            <p v-if="selected.reviewReason">处理说明 · {{ selected.reviewReason }}</p>
            <template v-if="selected.contractId">
              <p>{{ stage(selected, now) }}</p>
              <RouterLink class="oi-primary" :to="leases(selected)">查看线上合同与租金账单</RouterLink>
              <RouterLink v-if="selected.firstBillId" class="oi-bill-link" :to="leases(selected, true)"
                >查看首期账单 <OutlineIcon name="next" :size="14"
              /></RouterLink>
            </template>
            <template v-else-if="canConfirm(selected, now)">
              <p>完成线下签约并支付首租后，提交本人的合同或首租凭证。</p>
              <button
                type="button"
                class="oi-primary"
                :disabled="busy"
                @click="open(selected.id, 'evidence')"
              >
                提交成交凭证
              </button>
            </template>
            <p v-else>{{ stage(selected, now) }}</p>
            <div class="oi-minor-actions" v-if="['DRAFT', 'REVIEW'].includes(selected.status)">
              <button type="button" :disabled="busy" @click="startReason('dispute')">提出争议</button>
              <button
                v-if="selected.status === 'DRAFT'"
                type="button"
                :disabled="busy"
                @click="startReason('cancel')"
              >
                取消意向
              </button>
            </div>
            <form v-if="reasonAction" class="oi-reason" @submit.prevent="sendReason">
              <label
                >{{ reasonAction === 'cancel' ? '取消原因' : '争议与核查依据'
                }}<textarea
                  v-model="reason"
                  minlength="10"
                  maxlength="500"
                  required
                  placeholder="请填写至少 10 字的具体原因"
                />
              </label>
              <button type="button" class="oi-secondary" :disabled="busy" @click="reasonAction = ''">
                返回
              </button>
              <button class="oi-primary" :disabled="busy || reason.trim().length < 10">
                {{ reasonAction === 'cancel' ? '确认取消意向' : '提交争议' }}
              </button>
            </form>
            <RouterLink
              v-if="['ACTIVE', 'DISPUTED', 'REVIEW', 'ENDED', 'REJECTED'].includes(selected.status)"
              class="oi-bill-link"
              :to="{
                path: '/service',
                query: { tab: 'cases', subjectType: 'INTENT', subjectId: String(selected.id) },
              }"
              >举报与业务申诉 <OutlineIcon name="next" :size="14"
            /></RouterLink>
          </footer>
        </aside>
      </div>
    </template>
  </section>
</template>
