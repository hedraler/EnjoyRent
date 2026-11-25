<script setup lang="ts">
import { ref, onMounted, onUnmounted } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { request, post, hasRole } from '../api'
import { localTime, money, type Page } from '../types'
import { emptyPage, type Post } from '../journey'
import FileUploader from '../components/FileUploader.vue'
import MaterialPreview from '../components/MaterialPreview.vue'
import PaginationBar from '../components/PaginationBar.vue'
interface Notice {
  id: number
  title: string
  subjectType: string
  subjectId: number
  readAt: string | null
  createdAt: string
}
interface SupportCase {
  id: number
  reporterUserId: number
  subjectType: string
  subjectId: number
  reason: string
  evidenceFileIds: number[]
  status: string
  version: number
  resolution: string
  createdAt: string
}
interface Event {
  id: number
  actorUserId: number | null
  actorKind: string
  subjectType: string
  subjectId: number
  action: string
  detail: string
  createdAt: string
}
interface Deposit {
  id: number
  bookingId: number
  kind: string
  amountFen: number
  reason: string
  createdAt: string
}
const router = useRouter()
const initialTab = String(useRoute().query.tab ?? 'notifications')
const tab = ref(
    ['notifications', 'cases', 'favorites', 'deposits', 'events', 'profile'].includes(initialTab)
      ? initialTab
      : 'notifications',
  ),
  notices = ref(emptyPage<Notice>()),
  cases = ref(emptyPage<SupportCase>()),
  favorites = ref(emptyPage<Post>()),
  events = ref(emptyPage<Event>()),
  deposits = ref(emptyPage<Deposit>())
const error = ref(''),
  notice = ref(''),
  busy = ref(false),
  resolution = ref(''),
  type = ref('POST'),
  subject = ref<number | null>(null),
  reason = ref(''),
  evidence = ref<number[]>([]),
  uploading = ref(false)
const profile = ref({ displayName: '', bio: '' })
const loading = ref(false)
let loadSequence = 0
let mounted = false

async function load(page = 1, background = false) {
  const sequence = ++loadSequence
  const requestedTab = tab.value
  if (!background) {
    loading.value = true
    error.value = ''
  }
  try {
    if (tab.value === 'profile') {
      const result = await request<{ displayName: string; bio: string }>('/api/profile')
      if (sequence === loadSequence) profile.value = result
      return
    }
    const path =
      tab.value === 'cases'
        ? 'support-cases'
        : tab.value === 'events'
          ? 'admin/operation-events'
          : tab.value === 'deposits'
            ? 'deposit-transactions'
            : tab.value
    const result = await request<Page<unknown>>(`/api/${path}?page=${page}`)
    if (sequence !== loadSequence || !mounted || requestedTab !== tab.value) return
    if (tab.value === 'notifications') notices.value = result as Page<Notice>
    if (tab.value === 'cases') cases.value = result as Page<SupportCase>
    if (tab.value === 'favorites') favorites.value = result as Page<Post>
    if (tab.value === 'events') events.value = result as Page<Event>
    if (tab.value === 'deposits') deposits.value = result as Page<Deposit>
  } catch (e) {
    if (sequence === loadSequence) error.value = (e as Error).message
  } finally {
    if (sequence === loadSequence) loading.value = false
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
function report() {
  return act(async () => {
    await post('/api/support-cases', {
      subjectType: type.value,
      subjectId: subject.value,
      reason: reason.value,
      evidenceFileIds: evidence.value,
    })
    reason.value = ''
    evidence.value = []
  })
}
const noticeLink = (type: string) =>
  ({
    COOPERATION: '/community?tab=cooperations',
    POST: '/community',
    CONVERSATION: '/messages',
    CASE: '/service?tab=cases',
    INTENT: '/bookings?tab=intents',
    REWARD: '/bookings?tab=rewards',
  })[type] ?? '/bookings'
const depositName = (kind: string): string =>
  ({ PAY: '模拟付款', REFUND: '全额退款', RENT_CREDIT: '抵首笔租金', COMPENSATE: '核实爽约后补偿房东' })[
    kind
  ] ?? kind
const tabs = [
  { id: 'notifications', name: '站内通知' },
  { id: 'conversations', name: '文字咨询' },
  { id: 'cases', name: '举报与申诉' },
  { id: 'favorites', name: '我的收藏' },
  { id: 'deposits', name: '预约款记录' },
  { id: 'events', name: '操作审计' },
  { id: 'profile', name: '个人资料' },
]
/** 文字咨询进入独立消息页，其余服务保留原栏目。 */
function switchTab(id: string) {
  if (id === 'conversations') {
    void router.push('/messages')
    return
  }
  tab.value = id
  notice.value = ''
  error.value = ''
  void load()
}
onMounted(() => {
  mounted = true
  void load()
})
onUnmounted(() => {
  mounted = false
  loadSequence++
})
</script>
<template>
  <section class="container page service-page">
    <header class="page-heading">
      <div>
        <h1>消息与服务</h1>
        <p class="muted">查看通知、联系房东，处理个人资料与业务事项。</p>
      </div>
      <button class="secondary" @click="load()">刷新</button>
    </header>
    <p v-if="error" role="alert" class="alert">{{ error }}</p>
    <p v-if="notice" role="status" class="quiet-note">{{ notice }}</p>
    <div class="service-layout">
      <aside class="service-nav" aria-label="服务栏目">
        <button
          v-for="t in tabs.filter((t) => t.id !== 'events' || hasRole('ADMIN'))"
          :key="t.id"
          :aria-pressed="tab === t.id"
          @click="switchTab(t.id)"
        >
          {{ t.name }}
        </button>
      </aside>
      <div class="service-content">
        <p v-if="loading" class="empty-state" role="status">正在读取服务记录…</p>
        <template v-else>
          <form
            v-if="tab === 'profile'"
            class="panel form-stack"
            @submit.prevent="
              act(() => request('/api/profile', { method: 'PUT', body: JSON.stringify(profile) }))
            "
          >
            <label>展示名称<input v-model="profile.displayName" required maxlength="40" /></label
            ><label>个人简介<textarea v-model="profile.bio" maxlength="500"></textarea></label
            ><button :disabled="busy">保存个人资料</button>
          </form>
          <template v-if="tab === 'notifications'"
            ><article v-for="n in notices.items" :key="n.id" class="panel notification-row">
              <h2>{{ n.title }}</h2>
              <p class="hint">{{ localTime(n.createdAt) }} · {{ n.readAt ? '已读' : '未读' }}</p>
              <RouterLink :to="noticeLink(n.subjectType)">查看相关进度</RouterLink
              ><button
                v-if="!n.readAt"
                class="text-button"
                :disabled="busy"
                @click="act(() => post(`/api/notifications/${n.id}/read`, {}))"
              >
                标记已读
              </button>
            </article>
            <p v-if="!notices.items.length" class="empty-state">暂无通知。</p>
            <PaginationBar :page="notices.page" :size="notices.size" :total="notices.total" @change="load"
          /></template>
          <template v-if="tab === 'cases'"
            ><details class="panel">
              <summary>提交举报 / 业务申诉</summary>
              <form class="form-stack" @submit.prevent="report">
                <label
                  >对象<select v-model="type">
                    <option value="POST">社区帖子</option>
                    <option value="BOOKING">看房预约</option>
                    <option value="INTENT">成交意向</option>
                    <option value="REWARD">推广奖励</option>
                  </select></label
                ><label>对应记录编号<input v-model.number="subject" type="number" min="1" required /></label
                ><label
                  >事实与诉求<textarea
                    v-model="reason"
                    required
                    minlength="10"
                    maxlength="1000"
                  ></textarea></label
                ><FileUploader
                  v-model="evidence"
                  purpose="LEASE_EVIDENCE"
                  label="本人业务证据（私有）"
                  :max="3"
                  @busy="uploading = $event"
                /><button :disabled="busy || uploading">提交</button>
              </form>
            </details>
            <label v-if="hasRole('ADMIN')" class="panel form-stack"
              >独立核查结论<textarea
                v-model="resolution"
                minlength="10"
                maxlength="1000"
                placeholder="说明核实了哪些证据及后续处理依据；资金操作须在对应业务中执行。"
              ></textarea>
            </label>
            <article v-for="c in cases.items" :key="c.id" class="panel">
              <h2>申诉 #{{ c.id }} · {{ c.status === 'OPEN' ? '处理中' : '已结案' }}</h2>
              <p>关联 {{ c.subjectType }} #{{ c.subjectId }}</p>
              <p class="description">{{ c.reason }}</p>
              <MaterialPreview v-for="file in c.evidenceFileIds" :key="file" :id="file" />
              <p v-if="c.resolution" class="quiet-note">处理结论：{{ c.resolution }}</p>
              <button
                v-if="hasRole('ADMIN') && c.status === 'OPEN'"
                :disabled="busy || resolution.trim().length < 10"
                @click="
                  act(() =>
                    post(`/api/admin/support-cases/${c.id}/resolve`, { version: c.version, resolution }),
                  )
                "
              >
                保存结论并结案
              </button>
            </article>
            <PaginationBar :page="cases.page" :size="cases.size" :total="cases.total" @change="load"
          /></template>
          <template v-if="tab === 'favorites'"
            ><article v-for="p in favorites.items" :key="p.id" class="panel">
              <h2>{{ p.title }}</h2>
              <p class="description">{{ p.body }}</p>
              <RouterLink to="/community">前往社区</RouterLink
              ><button
                class="text-button"
                :disabled="busy"
                @click="act(() => request(`/api/favorites/${p.id}`, { method: 'DELETE' }))"
              >
                取消收藏
              </button>
            </article>
            <p v-if="!favorites.items.length" class="empty-state">暂无仍公开的收藏内容。</p>
            <PaginationBar
              :page="favorites.page"
              :size="favorites.size"
              :total="favorites.total"
              @change="load"
          /></template>
          <template v-if="tab === 'deposits'"
            ><article v-for="d in deposits.items" :key="d.id" class="panel">
              <h2>预约 #{{ d.bookingId }} · ¥{{ money(d.amountFen) }}</h2>
              <p>{{ depositName(d.kind) }}</p>
              <p>{{ d.reason }}</p>
              <p class="hint">{{ localTime(d.createdAt) }}</p>
            </article>
            <p v-if="!deposits.items.length" class="empty-state">暂无预约款流水。</p>
            <PaginationBar :page="deposits.page" :size="deposits.size" :total="deposits.total" @change="load"
          /></template>
          <template v-if="tab === 'events' && hasRole('ADMIN')"
            ><article v-for="e in events.items" :key="e.id" class="panel">
              <h3>{{ e.subjectType }} #{{ e.subjectId }} · {{ e.action }}</h3>
              <p>{{ e.detail }}</p>
              <p class="hint">
                {{ e.actorKind === 'SYSTEM' ? '系统任务' : `操作人 #${e.actorUserId}` }} ·
                {{ localTime(e.createdAt) }}
              </p>
            </article>
            <PaginationBar :page="events.page" :size="events.size" :total="events.total" @change="load"
          /></template>
        </template>
      </div>
    </div>
  </section>
</template>
