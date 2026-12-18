<script setup lang="ts">
import { computed, onMounted, onScopeDispose, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { request, user } from '../api'
import { businessDate, positiveId } from '../business-notices'
import { dayKey } from '../components/orders/booking-calendar'
import { ownerApi, useOwnerWorkspace } from '../owner-workspace'
import { readOwnerPages, type ReceptionBooking } from '../owner-reception'
import type { Booking } from '../journey'
import OutlineIcon from '../components/OutlineIcon.vue'
import ReceptionDesk from '../components/owner-bookings/ReceptionDesk.vue'
import ReceptionSchedule from '../components/owner-bookings/ReceptionSchedule.vue'
import OwnerBookingFollowup from '../components/owner-bookings/OwnerBookingFollowup.vue'
import '../owner-reception.css'

const route = useRoute()
const router = useRouter()
const { revision } = useOwnerWorkspace()
const ownerId = user.value!.id
const storageKey = 'enjoy-rent.owner-reception.' + ownerId
const tab = route.query.tab === 'intents' || route.query.tab === 'rewards' ? route.query.tab : 'bookings'
const linkId = positiveId(route.query.id)
let needsLink = tab === 'bookings' && route.query.id !== undefined
const now = ref(new Date())
const date = ref(dayKey(now.value))
const view = ref<'schedule' | 'desk'>('schedule')
const selectedId = ref<number | null>(null)
try {
  const saved = JSON.parse(sessionStorage.getItem(storageKey) || 'null')
  if (saved && /^\d{4}-\d{2}-\d{2}$/.test(saved.date) && Number.isFinite(Date.parse(saved.date))) {
    date.value = saved.date
    view.value = saved.view === 'desk' ? 'desk' : 'schedule'
    selectedId.value = positiveId(String(saved.id)) || null
  }
} catch {
  /* 无会话存储时，两个视图仍共享当前页面的选择。 */
}
watch([date, view, selectedId], () => {
  try {
    sessionStorage.setItem(
      storageKey,
      JSON.stringify({ date: date.value, view: view.value, id: selectedId.value }),
    )
  } catch {
    /* 当前页面的选择仍有效。 */
  }
})

const bookings = ref<Booking[]>([])
const names = reactive(new Map<number, string>())
const records = computed<ReceptionBooking[]>(() =>
  bookings.value.map((b) => ({ ...b, tenantName: names.get(b.tenantUserId) })),
)
const loading = ref(true)
const error = ref('')
const linkError = ref('')
const submitting = ref(false)
const startVerify = ref(false)
let read: AbortController | undefined
let alive = true
let interval: number | undefined

function chooseDay(day: string) {
  date.value = day
  const rows = records.value.filter((b) => dayKey(b.startsAt) === day)
  if (!rows.some((b) => b.id === selectedId.value)) selectedId.value = preferred(rows)?.id ?? null
}
function preferred(rows: Booking[]) {
  const sorted = [...rows].sort((a, b) => Date.parse(a.startsAt) - Date.parse(b.startsAt) || a.id - b.id)
  return sorted.find((b) => b.status === 'REQUESTED') ?? sorted.find((b) => b.status === 'PAID') ?? sorted[0]
}
function open(id: number, verify = false) {
  selectedId.value = id
  startVerify.value = verify
  view.value = 'desk'
}
function switchView(next: 'desk' | 'schedule') {
  if (submitting.value || view.value === next) return
  startVerify.value = false
  if (next === 'desk' && !bookings.value.some((b) => b.id === selectedId.value)) {
    const currentDay = bookings.value.filter((b) => dayKey(b.startsAt) === date.value)
    selectedId.value = (preferred(currentDay) ?? preferred(bookings.value))?.id ?? null
  }
  view.value = next
}
function switchTab(next: string) {
  if (!submitting.value && (next !== tab || route.query.id !== undefined))
    void router.push({ path: '/owner/bookings', query: next === 'bookings' ? {} : { tab: next } })
}

async function load() {
  if (tab !== 'bookings' || submitting.value) return
  read?.abort()
  const controller = new AbortController()
  read = controller
  const resolveLink = needsLink
  const [list, linked] = await Promise.allSettled([
    readOwnerPages<Booking>('/api/bookings', controller.signal),
    resolveLink && linkId
      ? request<Booking>(ownerApi + '/bookings/' + linkId, { signal: controller.signal })
      : Promise.resolve(null),
  ] as const)
  if (controller.signal.aborted || !alive || user.value?.id !== ownerId) return
  loading.value = false
  error.value = list.status === 'rejected' ? (list.reason as Error).message : ''
  const next = new Map(
    (list.status === 'fulfilled' ? list.value : bookings.value)
      .filter((b) => b.ownerUserId === ownerId)
      .map((b) => [b.id, b]),
  )
  if (resolveLink) {
    const b = linked.status === 'fulfilled' ? linked.value : null
    if (!b || b.id !== linkId || b.ownerUserId !== ownerId) {
      linkError.value = linked.status === 'rejected' ? (linked.reason as Error).message : '这笔预约不可查看。'
    } else {
      linkError.value = ''
      needsLink = false
      next.set(b.id, b)
      date.value = dayKey(b.startsAt)
      open(b.id, b.status === 'PAID')
    }
  }
  bookings.value = [...next.values()]
  if (!next.has(selectedId.value ?? 0))
    selectedId.value =
      (
        preferred(bookings.value.filter((b) => dayKey(b.startsAt) === date.value)) ??
        preferred(bookings.value)
      )?.id ?? null
}
function updated(b: Booking) {
  if (b.ownerUserId !== ownerId || !alive) return
  read?.abort()
  const prior = bookings.value.find((row) => row.id === b.id)
  if (prior && prior.startsAt !== b.startsAt) date.value = dayKey(b.startsAt)
  bookings.value = [b, ...bookings.value.filter((row) => row.id !== b.id)]
}
function setBusy(value: boolean) {
  submitting.value = value
  if (value) read?.abort()
}

// 名称是公开资料。优先读取当前选中记录和当日行，同一租客只请求一次。
const requestedNames = new Set<number>()
const nameQueue = new Set<number>()
let readers = 0
async function readNames() {
  readers++
  try {
    while (alive && nameQueue.size) {
      const id = nameQueue.values().next().value!
      nameQueue.delete(id)
      try {
        const profile = await request<{ userId: number; displayName: string; username: string }>(
          `/api/users/${id}/home`,
          {},
          false,
        )
        if (alive && profile?.userId === id) {
          const name = profile.displayName?.trim() || profile.username?.trim()
          if (name) names.set(id, name)
        }
      } catch {
        /* 公开资料不可用时显示预约记录的租客编号。 */
      }
    }
  } finally {
    readers--
  }
}
watch([bookings, date, view, selectedId], () => {
  const rows = bookings.value
  const visible = view.value === 'desk' ? rows : rows.filter((b) => dayKey(b.startsAt) === date.value)
  const candidates = [
    rows.find((b) => b.id === selectedId.value),
    preferred(rows.filter((b) => b.status === 'REQUESTED')),
    ...visible,
  ]
  for (const b of candidates) {
    if (!b || requestedNames.has(b.tenantUserId)) continue
    requestedNames.add(b.tenantUserId)
    nameQueue.add(b.tenantUserId)
  }
  while (readers < 4 && nameQueue.size) void readNames()
})
watch(revision, () => {
  void load()
})
onMounted(() => {
  if (tab !== 'bookings') return
  void load()
  let lastRefresh = Date.now()
  interval = window.setInterval(() => {
    now.value = new Date()
    if (
      document.visibilityState === 'visible' &&
      !loading.value &&
      !submitting.value &&
      Date.now() - lastRefresh >= 60000
    ) {
      lastRefresh = Date.now()
      void load()
    }
  }, 10000)
})
onScopeDispose(() => {
  alive = false
  read?.abort()
  window.clearInterval(interval)
})
</script>

<template>
  <section class="ob-page">
    <header class="ob-mast">
      <h1>接待预约</h1>
      <span
        ><OutlineIcon name="calendar" :size="16" />
        {{
          businessDate(now.toISOString(), { year: 'numeric', month: 'long', day: 'numeric', weekday: 'long' })
        }}</span
      >
    </header>
    <div class="ob-toolbar">
      <nav class="ob-tabs" aria-label="预约业务分类">
        <button :aria-pressed="tab === 'bookings'" :disabled="submitting" @click="switchTab('bookings')">
          看房预约
        </button>
        <button :aria-pressed="tab === 'intents'" :disabled="submitting" @click="switchTab('intents')">
          成交意向
        </button>
        <button v-if="tab === 'rewards'" aria-pressed="true">奖励与收益</button>
      </nav>
      <div v-if="tab === 'bookings'" class="ob-view-switch" role="group" aria-label="视图">
        <button :aria-pressed="view === 'schedule'" :disabled="submitting" @click="switchView('schedule')">
          <OutlineIcon name="calendar" :size="16" />日程视图
        </button>
        <button :aria-pressed="view === 'desk'" :disabled="submitting" @click="switchView('desk')">
          <OutlineIcon name="library" :size="16" />集中处理
        </button>
      </div>
    </div>
    <OwnerBookingFollowup v-if="tab !== 'bookings'" :tab="tab" @busy="setBusy" />
    <template v-else>
      <p v-if="error || linkError" class="ob-feedback" role="alert">
        {{ linkError || error }}
        <button @click="load">重新读取预约</button>
        <RouterLink v-if="linkError" to="/owner/bookings">返回全部预约</RouterLink>
      </p>
      <p v-if="loading" class="ob-loading" role="status">正在读取接待预约…</p>
      <template v-else-if="!linkError && (!error || records.length)">
        <ReceptionSchedule
          v-if="view === 'schedule'"
          :records="records"
          :date="date"
          :selected-id="selectedId"
          :now="now"
          @date="chooseDay"
          @open="open"
        />
        <ReceptionDesk
          v-else
          :records="records"
          :selected-id="selectedId"
          :now="now"
          :start-verify="startVerify"
          @select="(id) => open(id)"
          @updated="updated"
          @busy="setBusy"
          @schedule="switchView('schedule')"
        />
      </template>
    </template>
  </section>
</template>
