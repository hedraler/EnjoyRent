<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { post, requiresDecisionReload, user } from '../api'
import { localTime, money, type Page } from '../types'
import { auditDescription, actions, destination, subjectNames, queryId, useAdminQueue } from '../operations'
import MaterialPreview from '../components/MaterialPreview.vue'
import QueueTab from '../components/QueueTab.vue'
import PaginationBar from '../components/PaginationBar.vue'

interface Subject {
  id: number
  subjectType: string
  subjectId: number
  createdAt: string
}
interface Notice extends Subject {
  title: string
  readAt: string | null
}
interface SupportCase extends Subject {
  unitId?: number | null
  reviewBlocked?: boolean
  reporterUserId: number
  reason: string
  evidenceFileIds: number[]
  status: string
  version: number
  resolution: string
}
interface Operation extends Subject {
  service: string
  actorUserId: number | null
  actorKind: string
  action: string
  detail: string
}
interface Deposit {
  id: number
  bookingId: number
  kind: string
  amountFen: number
  reason: string
  createdAt: string
}

const sections = {
  notifications: ['站内通知', '仅显示发送给当前管理员账号的通知。', '/api/notifications', '暂无新通知'],
  deposits: [
    '预约款流水',
    '按付款、退款、抵租和补偿记录核对。推广奖励请前往资金核对。',
    '/api/deposit-transactions',
    '暂无预约款记录',
  ],
  cases: [
    '举报与申诉',
    '先核对证据和关联业务，再给提交人反馈。结案不会自动变更原业务。',
    '/api/admin/support-cases',
    '没有符合条件的工单',
  ],
  events: [
    '操作审计',
    '按时间倒序查看关键操作。审计记录只允许追加。',
    '/api/admin/operation-events',
    '暂无操作记录',
  ],
} as const
const query = useRoute().query
const tab = Object.hasOwn(sections, String(query.tab))
  ? (String(query.tab) as keyof typeof sections)
  : 'notifications'
const [title, subtitle, path, empty] = sections[tab]
const status = ref(['OPEN', 'CLOSED'].includes(String(query.status)) ? String(query.status) : '')
const id = ref(queryId(query.id))
const { result, loading, error, load } = useAdminQueue<SupportCase | Operation | Notice | Deposit>(
  path,
  () => (tab === 'cases' ? { status: status.value, id: id.value } : {}),
)
function records<T extends SupportCase | Operation | Notice | Deposit>() {
  return computed(() => (result.value as Page<T>).items)
}
const cases = records<SupportCase>()
const events = records<Operation>()
const notices = records<Notice>()
const deposits = records<Deposit>()
const busy = ref(false)
const feedback = ref('')
const resolutions = ref<Record<number, string>>({})
const decisionErrors = ref<Record<number, string>>({})
const stale = ref(new Set<number>())
const versions = new Map<number, number>()

// 读取成功才解除该行的提交限制。相邻工单的未提交意见按各自的版本保留。
watch(cases, (items) => {
  for (const item of items) {
    if (
      stale.value.delete(item.id) ||
      versions.get(item.id) !== item.version ||
      item.reviewBlocked ||
      item.status !== 'OPEN'
    ) {
      delete resolutions.value[item.id]
      delete decisionErrors.value[item.id]
    }
    versions.set(item.id, item.version)
  }
})
const kinds: Record<string, string> = {
  PAY: '模拟付款',
  REFUND: '全额退款',
  RENT_CREDIT: '抵首笔租金',
  COMPENSATE: '补偿房东',
}
async function read(item: Notice) {
  if (busy.value || item.readAt) return
  busy.value = true
  try {
    await post('/api/notifications/' + item.id + '/read', {})
    await load(result.value.page)
    feedback.value = '通知已标为已读'
  } catch (e) {
    error.value = (e as Error).message
  } finally {
    busy.value = false
  }
}
async function resolve(item: SupportCase) {
  if (
    busy.value ||
    loading.value ||
    item.status !== 'OPEN' ||
    item.reporterUserId === user.value?.id ||
    item.reviewBlocked ||
    stale.value.has(item.id)
  )
    return
  const resolution = resolutions.value[item.id]?.trim()
  feedback.value = ''
  delete decisionErrors.value[item.id]
  if (!resolution || resolution.length < 10) {
    decisionErrors.value[item.id] = '请填写至少 10 字的具体结案意见'
    return
  }
  if (!window.confirm('确认结束工单 #' + item.id + ' 并通知提交人？结案意见将保留在记录中。')) return
  busy.value = true
  try {
    await post('/api/admin/support-cases/' + item.id + '/resolve', { version: item.version, resolution })
    delete resolutions.value[item.id]
    feedback.value = '工单 #' + item.id + ' 已结案，已向提交人发送通知'
    const page = result.value.page
    await load(status.value === 'OPEN' && page > 1 && result.value.items.length === 1 ? page - 1 : page)
  } catch (e) {
    if (requiresDecisionReload(e)) stale.value.add(item.id)
    decisionErrors.value[item.id] = (e as Error).message
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <section class="container page operations">
    <header class="page-heading">
      <div>
        <h1>{{ title }}</h1>
        <p class="muted">{{ subtitle }}</p>
      </div>
      <button class="secondary" :disabled="busy || loading" @click="load(result.page)">刷新记录</button>
    </header>
    <nav class="tabs" v-if="tab === 'notifications' || tab === 'deposits'" aria-label="通知与流水">
      <QueueTab to="/service?tab=notifications" :active="tab === 'notifications'">站内通知</QueueTab>
      <QueueTab to="/service?tab=deposits" :active="tab === 'deposits'">预约款流水</QueueTab>
    </nav>
    <form v-if="tab === 'cases'" class="op-filters" @submit.prevent="load()">
      <label
        >工单编号<input type="number" min="1" step="1" v-model.number="id" placeholder="全部工单"
      /></label>
      <label
        >办理状态<select v-model="status">
          <option value="">全部状态</option>
          <option value="OPEN">待核查</option>
          <option value="CLOSED">已结案</option>
        </select></label
      >
      <button :disabled="busy || loading">筛选工单</button>
    </form>
    <p v-if="feedback" class="quiet-note" role="status">{{ feedback }}</p>
    <p v-if="error" role="alert" class="alert">
      {{ error }} <button class="text-button" @click="load()">重新加载</button>
    </p>
    <p v-else-if="loading" role="status" class="empty-state">正在读取记录…</p>
    <p v-else-if="!result.items.length" class="empty-state">{{ empty }}</p>
    <template v-else>
      <div class="op-list" v-if="tab === 'cases'">
        <article class="record-row" v-for="item in cases" :key="item.id">
          <div>
            <h2>
              工单 #{{ item.id }}
              <span class="badge" :class="{ pending: item.status === 'OPEN' }">{{
                item.status === 'OPEN' ? '待核查' : '已结案'
              }}</span>
            </h2>
            <p class="hint">
              <RouterLink :to="'/accounts?id=' + item.reporterUserId"
                >提交人 #{{ item.reporterUserId }}</RouterLink
              >
              · {{ localTime(item.createdAt) }}
            </p>
            <p class="hint">{{ subjectNames[item.subjectType] }} #{{ item.subjectId }}<span v-if="item.unitId"> · 出租单元 #{{ item.unitId }}</span></p>
            <p class="description">{{ item.reason }}</p>
            <div v-if="item.evidenceFileIds.length" class="file-tags">
              <MaterialPreview v-for="file in item.evidenceFileIds" :key="file" :id="file" />
            </div>
          </div>
          <RouterLink v-if="destination(item)" :to="destination(item)"
            >核对{{ subjectNames[item.subjectType] }} #{{ item.subjectId }}</RouterLink
          >
          <div v-if="item.status === 'CLOSED'" class="resolution">
            <p class="quiet-note">结案意见　{{ item.resolution }}</p>
          </div>
          <p v-else-if="item.reporterUserId === user?.id" class="resolution hint">
            本人提交的工单由其他管理员核查。
          </p>
          <p v-else-if="item.reviewBlocked" class="resolution hint">
            涉及本人业务，请由其他无利益关系的管理员核查。
          </p>
          <form v-else class="resolution" @submit.prevent="resolve(item)">
            <label
              >工单 #{{ item.id }} 结案意见<textarea
                rows="3"
                minlength="10"
                maxlength="1000"
                required
                :disabled="busy || stale.has(item.id)"
                v-model="resolutions[item.id]"
                placeholder="填写核查事实及结论，至少 10 个字，提交人可见"
              ></textarea>
            </label>
            <p v-if="decisionErrors[item.id]" class="alert" role="alert">{{ decisionErrors[item.id] }}</p>
            <div class="actions">
              <button :disabled="busy || stale.has(item.id)">结案并通知</button>
              <button
                v-if="stale.has(item.id)"
                type="button"
                class="secondary"
                :disabled="busy"
                @click="load(result.page)"
              >
                重新读取工单 #{{ item.id }}
              </button>
            </div>
          </form>
        </article>
      </div>
      <div v-else-if="tab === 'events'" class="op-list">
        <article class="record-row" v-for="event in events" :key="event.service + '-' + event.id">
          <div>
            <h2>
              {{ actions[event.action] || event.action }} ·
              {{ subjectNames[event.subjectType] || event.subjectType }} #{{ event.subjectId }}
            </h2>
            <p class="hint record-refs">
              <span>{{ event.service }} · 记录 #{{ event.id }}</span>
              <span>{{ event.actorUserId ? '账号 #' + event.actorUserId : '系统' }}</span>
              <time :datetime="event.createdAt">{{ localTime(event.createdAt) }}</time>
            </p>
            <p class="description">{{ auditDescription(event.action, event.detail) }}</p>
            <details
              v-if="auditDescription(event.action, event.detail) !== event.detail"
              class="event-record"
            >
              <summary>查看原始记录</summary>
              <p class="description">{{ event.detail }}</p>
            </details>
          </div>
          <RouterLink v-if="destination(event)" :to="destination(event)">查看关联记录</RouterLink>
        </article>
      </div>
      <div v-else-if="tab === 'deposits'" class="op-list">
        <article class="record-row" v-for="item in deposits" :key="item.id">
          <div>
            <h2>{{ kinds[item.kind] || item.kind }} · ¥{{ money(item.amountFen) }}</h2>
            <p class="hint">流水 #{{ item.id }} · {{ localTime(item.createdAt) }}</p>
            <p>{{ item.reason }}</p>
          </div>
          <RouterLink :to="'/bookings?id=' + item.bookingId">预约 #{{ item.bookingId }}</RouterLink>
        </article>
      </div>
      <div v-else class="op-list">
        <article class="record-row" v-for="item in notices" :key="item.id">
          <div>
            <h2>{{ item.title }}</h2>
            <p class="hint">{{ item.readAt ? '已读' : '未读' }} · {{ localTime(item.createdAt) }}</p>
          </div>
          <div class="op-actions">
            <RouterLink v-if="destination(item)" :to="destination(item)">查看关联记录</RouterLink>
            <button v-if="!item.readAt" class="secondary small" :disabled="busy" @click="read(item)">
              标为已读
            </button>
          </div>
        </article>
      </div>
      <PaginationBar :page="result.page" :size="result.size" :total="result.total" @change="load" />
    </template>
  </section>
</template>
