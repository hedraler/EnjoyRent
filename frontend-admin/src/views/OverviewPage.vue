<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { eventsPath, overviewPath, usePageRead } from '../page-reads'
import { localTime, type Page } from '../types'
import { actions, subjectNames, destination } from '../operations'
import OutlineIcon from '../components/OutlineIcon.vue'
interface Overview {
  owners: number
  housing: number
  properties: number
  creators: number
  bookingReviews: number
  intentReviews: number
  rewardDisputes: number
  openCases: number
  accounts: number
  published: number
  publicPosts: number
  activeCooperations: number
  bookings: number
  contracts: number
  waitingRewards: number
  asOf: string
}
const summary = ref<Overview>()
interface Recent {
  service: string
  id: number
  action: string
  subjectType: string
  subjectId: number
  createdAt: string
}
const recent = ref<Recent[]>([])
const request = usePageRead()
const lifetime = new AbortController()
const recentBusy = ref(false)
const recentError = ref('')
const showAll = ref(false)
const error = ref('')
const busy = ref(false)
const queues = [
  ['owners', '房东身份', '/admin?tab=owners', 'user'],
  ['housing', '住房产权', '/admin?tab=housing', 'building'],
  ['properties', '房源资料', '/admin?tab=properties', 'home'],
  ['creators', '创作者申请', '/admin?tab=creators', 'file'],
  ['bookingReviews', '预约核查', '/bookings?status=REVIEW', 'calendar'],
  ['intentReviews', '成交审核与争议', '/bookings?tab=intents&status=PENDING_REVIEW', 'file'],
  ['rewardDisputes', '奖励异议', '/bookings?tab=rewards&status=DISPUTED', 'wallet'],
  ['openCases', '举报与申诉', '/service?tab=cases&status=OPEN', 'shield'],
] as const
const stats = [
  ['accounts', '注册用户', '/accounts'],
  ['published', '上架房源', '/admin?tab=properties&status=APPROVED'],
  ['publicPosts', '公开帖子', '/posts?status=PUBLIC'],
  ['activeCooperations', '有效合作', '/cooperations?status=ACTIVE'],
  ['bookings', '累计预约', '/bookings'],
  ['contracts', '履行中合同', '/contracts?status=ACTIVE'],
  ['waitingRewards', '异议期内奖励', '/bookings?tab=rewards&status=WAITING'],
] as const
const total = computed(() => queues.reduce((sum, [key]) => sum + (summary.value?.[key] || 0), 0))
const sorted = computed(() =>
  [...queues].sort(([a], [b]) => (summary.value?.[b] || 0) - (summary.value?.[a] || 0)),
)
const waiting = computed(() => sorted.value.filter(([key]) => summary.value?.[key]))
const hidden = computed(() => queues.length - waiting.value.length)
async function loadRecent() {
  if (recentBusy.value) return
  recentBusy.value = true
  recentError.value = ''
  try {
    const events = await request<Page<Recent>>(eventsPath, { signal: lifetime.signal })
    if (!Array.isArray(events?.items)) throw new Error('操作记录格式无效')
    recent.value = events.items
  } catch {
    recentError.value = '暂时无法读取最近操作。'
  } finally {
    recentBusy.value = false
  }
}
async function loadSummary() {
  if (busy.value) return
  busy.value = true
  error.value = ''
  try {
    const counts = await request<Overview>(overviewPath, { signal: lifetime.signal })
    if ([...queues, ...stats].some(([key]) => !Number.isSafeInteger(counts?.[key]) || counts[key] < 0))
      throw new Error('统计数据不完整，请稍后重试。')
    summary.value = counts
  } catch (e) {
    error.value = (e as Error).message
  } finally {
    busy.value = false
  }
}
function load() {
  void loadSummary()
  void loadRecent()
}
onMounted(load)
onBeforeUnmount(() => lifetime.abort())
</script>
<template>
  <section class="container page operations">
    <header class="page-heading">
      <div>
        <h1>业务概览</h1>
        <p class="muted" v-if="summary">更新于 {{ localTime(summary.asOf) }}</p>
      </div>
      <button class="secondary" :disabled="busy" @click="load">
        <OutlineIcon name="refresh" :size="17" />{{ busy ? '正在更新' : '刷新数据' }}
      </button>
    </header>
    <p v-if="error" class="alert" role="alert">{{ error }}</p>
    <p v-if="!summary && busy" role="status" class="empty-state">正在汇总各项业务…</p>
    <div v-if="summary" class="overview-body">
      <div class="overview-inbox">
        <section class="queue-board">
          <header class="queue-summary">
            <div>
              <h2>待办事项</h2>
              <strong>{{ total }}</strong> 项待处理
              <p>
                {{
                  total
                    ? '分布在 ' + waiting.length + ' 类业务中，按待处理数量排列。'
                    : '各项审核与争议都已处理完毕。'
                }}
              </p>
            </div>
            <OutlineIcon name="shield" :size="58" />
          </header>
          <RouterLink
            v-for="[key, label, path, icon] in showAll ? sorted : waiting"
            :key="key"
            :to="path"
            class="queue-link"
          >
            <OutlineIcon :name="icon" :size="19" /><span>{{ label }}</span>
            <b :class="{ pending: summary[key] > 0 }">{{ summary[key] }}</b
            ><OutlineIcon name="next" :size="17" />
          </RouterLink>
          <button v-if="hidden" class="queue-toggle" :aria-expanded="showAll" @click="showAll = !showAll">
            {{
              showAll
                ? '收起暂无待办的队列'
                : '查看' + (total ? '其他 ' : '全部 ') + hidden + ' 类暂无待办的业务'
            }}
            <OutlineIcon name="chevron" :size="18" />
          </button>
        </section>
        <section class="panel recent-operations">
          <header class="row-between">
            <h2>最近操作</h2>
            <RouterLink to="/service?tab=events">全部审计记录</RouterLink>
          </header>
          <p v-if="recentBusy" class="muted" role="status">正在加载最近操作…</p>
          <p v-else-if="recentError" class="error" role="alert">{{ recentError }}
            <button class="text-button" @click="loadRecent">重试最近操作</button>
          </p>
          <p v-else-if="!recent.length" class="muted">还没有操作记录。</p>
          <RouterLink
            v-else
            v-for="event in recent"
            :key="event.service + '-' + event.id"
            :to="destination(event) || '/service?tab=events'"
            class="recent-link"
          >
            <span
              >{{ actions[event.action] || event.action }} ·
              {{ subjectNames[event.subjectType] || event.subjectType }} #{{ event.subjectId }}</span
            >
            <time :datetime="event.createdAt">{{ localTime(event.createdAt) }}</time>
          </RouterLink>
        </section>
      </div>
      <section class="compact-stats">
        <h2>平台业务</h2>
        <RouterLink v-for="[key, label, path] in stats" :key="key" :to="path" class="stat-link">
          {{ label }}<strong>{{ summary[key].toLocaleString('zh-CN') }}</strong>
        </RouterLink>
        <RouterLink class="audit-link" to="/service?tab=events"
          ><OutlineIcon name="history" :size="19" />查看操作审计<OutlineIcon name="next" :size="16"
        /></RouterLink>
      </section>
    </div>
  </section>
</template>
