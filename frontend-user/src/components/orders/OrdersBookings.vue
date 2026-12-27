<script setup lang="ts">
import ReportButton from '../ReportButton.vue'
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { request, user } from '../../api'
import { positiveId } from '../../business-notices'
import { stateName, type Booking } from '../../journey'
import { unitPath } from '../../unit-details'
import OutlineIcon from '../OutlineIcon.vue'
import BookingActionPage from './BookingActionPage.vue'
import BookingReschedule from './BookingReschedule.vue'
import BookingRewards from './BookingRewards.vue'
import {
  calendarDays,
  dayKey,
  depositAmount,
  displayDate,
  displayHour,
  displayWeek,
  mayOpen,
  monthOffset,
  type BookingAction,
} from './booking-calendar'
import './orders-booking.css'

const route = useRoute(),
  router = useRouter()
const now = ref(Date.now())
const today = computed(() => dayKey(now.value))
const month = ref(today.value.slice(0, 7))
const day = ref(today.value)
// 仅采用用户明确选中的日期，避免日历加载时默认的今天或第一笔预约改变新预约的时间。
const requestedDay = computed(() => typeof route.query.date === 'string' ? route.query.date : '')
const selectedId = ref<number>()
const items = ref<Booking[]>([])
const loading = ref(true),
  error = ref(''),
  notice = ref('')
const demo = ref(false),
  optionError = ref('')
const record = computed(() => items.value.find((item) => item.id === selectedId.value) ?? null)
const calendarExpanded = ref(false)
const emptyMonth = computed(() => !items.value.length && !loading.value && !error.value)
const days = computed(() => calendarDays(month.value))
const groups = computed(() => {
  const map = new Map<string, Booking[]>()
  for (const item of items.value) {
    const date = dayKey(item.startsAt)
    if (!map.has(date)) map.set(date, [])
    map.get(date)!.push(item)
  }
  return map
})
const actions = ['deposit', 'arrival', 'cancel', 'refund', 'explain'] as const
const action = computed<BookingAction | null>(() => {
  if (route.query.new === '1' || positiveId(route.query.unitId)) return 'new'
  return actions.find((key) => route.query.action === key) ?? null
})
const legend = ['PAID', 'REQUESTED', 'ARRIVED', 'ACCEPTED']
let requestNumber = 0
let lastMonth = ''
let timer: number
let unmounted = false

function title(b: Booking) {
  return b.community || b.title || '房源 #' + b.propertyId
}
function unitName(b: Booking) {
  return b.unitName || '单元 #' + b.unitId
}
function queryFor(date: string, id?: number) {
  return { kind: 'bookings', month: date.slice(0, 7), date, id: id ? String(id) : undefined }
}
async function load(force = false) {
  const current = ++requestNumber
  const id = positiveId(route.query.id)
  const dateParam = String(route.query.date ?? '')
  let requested = String(route.query.month ?? '')
  if (!/^\d{4}-(0[1-9]|1[0-2])$/.test(requested)) requested = today.value.slice(0, 7)
  error.value = ''
  loading.value = true
  try {
    let target = items.value.find((b) => b.id === id)
    if (id && !target) {
      target = await request<Booking>('/api/bookings/' + id)
      if (target.tenantUserId !== user.value?.id) throw new Error('当前账号无法查看这笔租客预约')
    }
    if (target) requested = dayKey(target.startsAt).slice(0, 7)
    const result =
      force || requested !== lastMonth
        ? await request<Booking[]>('/api/bookings/calendar?month=' + requested)
        : items.value
    if (current !== requestNumber) return
    if (id && !result.some((b) => b.id === id)) throw new Error('此预约已不可查看')
    items.value = result
    lastMonth = requested
    month.value = requested
    const validDate = calendarDays(requested).includes(dateParam) && dateParam.startsWith(requested)
    const selected = id
      ? result.find((b) => b.id === id)
      : validDate
        ? result.find((b) => dayKey(b.startsAt) === dateParam)
        : (result.find((b) => Date.parse(b.startsAt) >= now.value) ?? result.at(-1))
    selectedId.value = selected?.id
    day.value = selected
      ? dayKey(selected.startsAt)
      : validDate
        ? dateParam
        : requested === today.value.slice(0, 7)
          ? today.value
          : requested + '-01'
  } catch (e) {
    if (current === requestNumber) {
      lastMonth = ''
      items.value = []
      selectedId.value = undefined
      month.value = requested
      error.value = (e as Error).message
    }
  } finally {
    if (current === requestNumber) loading.value = false
  }
}
function selectDay(date: string, id?: number) {
  calendarExpanded.value = true
  notice.value = ''
  void router.replace({ path: route.path, query: queryFor(date, id) })
}
async function selectMonth(target: string) {
  calendarExpanded.value = true
  notice.value = ''
  const unchanged = route.query.month === target && !route.query.id && !route.query.date
  if (target === month.value) lastMonth = ''
  await router.replace({ path: route.path, query: { kind: 'bookings', month: target } })
  if (unchanged) await load(true)
}
function open(value: BookingAction) {
  const selected = record.value
  if (!selected) return
  notice.value = ''
  void router.push({
    path: route.path,
    query: { ...queryFor(dayKey(selected.startsAt), selected.id), action: value },
  })
}
async function close() {
  const selected = record.value
  const sameTarget = Number(route.query.id) === selected?.id
  await router.replace({ path: route.path, query: queryFor(day.value, selected?.id) })
  if (sameTarget) await load(true)
}
async function completed(item: Booking, message: string) {
  lastMonth = ''
  // 改约可以跨月。先替换当前记录，避免旧日历将请求月份改回原月份。
  items.value = items.value.map((row) => row.id === item.id ? item : row)
  notice.value = message
  await router.replace({ path: route.path, query: queryFor(dayKey(item.startsAt), item.id) })
  await load(true)
}
async function paymentOptions() {
  try {
    demo.value = (await request<{ enabled: boolean }>('/api/wallet/top-up-options')).enabled
    optionError.value = ''
  } catch {
    demo.value = false
    optionError.value = '暂时无法读取模拟付款开关'
  }
}
function refresh() {
  if (document.visibilityState !== 'visible' || unmounted || action.value) return
  // 日历重新读取时会卸载详情。改约、奖励异议的原生模态框打开期间不能丢弃草稿。
  if (document.querySelector('dialog[open]')) return
  void load(true)
  void paymentOptions()
}
watch(
  () => [route.query.id, route.query.month, route.query.date],
  () => load(),
  { immediate: true },
)
onMounted(() => {
  void paymentOptions()
  timer = window.setInterval(() => {
    now.value = Date.now()
  }, 1000)
  window.addEventListener('focus', refresh)
})
onBeforeUnmount(() => {
  unmounted = true
  requestNumber++
  window.clearInterval(timer)
  window.removeEventListener('focus', refresh)
})
</script>

<template>
  <section class="ob" aria-label="看房预约">
    <p v-if="error" class="ob-alert" role="alert">
      {{ error }} <button class="ob-link" @click="load(true)">重新加载</button>
    </p>
    <template v-if="action">
      <button class="ob-back" @click="close"><OutlineIcon name="previous" :size="14" />返回看房预约</button>
      <BookingActionPage
        v-if="action === 'new' || (!loading && mayOpen(action, record))"
        :key="
          [action, action === 'new' ? requestedDay : record?.id, route.query.unitId, route.query.propertyId].join('-')
        "
        :action="action"
        :record="record"
        :demo="demo"
        :option-error="optionError"
        :now="now"
        :initial-day="requestedDay"
        @close="close"
        @completed="completed"
      />
      <p v-else class="ob-empty" role="status">
        {{ loading ? '正在读取预约…' : '此预约目前无法办理这项操作。' }}
      </p>
    </template>
    <template v-else>
      <header class="ob-heading">
        <h2>看房日历</h2>
        <span>{{ items.length }} 次预约</span>
      </header>
      <p v-if="notice" class="ob-notice" role="status">{{ notice }}</p>
      <section v-if="emptyMonth && !calendarExpanded" class="ob-month-empty">
        <OutlineIcon name="calendar" :size="30" />
        <h3>{{ Number(month.slice(5)) }} 月暂无看房安排</h3>
        <p>选好房源和时间后，房东会收到你的预约。</p>
        <div>
          <RouterLink class="ob-secondary" to="/find">去找房</RouterLink>
          <button type="button" class="ob-link" @click="calendarExpanded = true">展开看房日历</button>
        </div>
      </section>
      <div v-else class="ob-columns" :aria-busy="loading">
        <article class="ob-calendar" aria-label="看房月历">
          <header class="ob-month">
            <div class="ob-month-title">
              <strong>{{ Number(month.slice(5)) }}</strong>
              <div>
                <b>月</b><span>{{ month.slice(0, 4) }} 年</span>
              </div>
            </div>
            <div class="ob-navigation">
              <button aria-label="上个月" @click="selectMonth(monthOffset(month, -1))">
                <OutlineIcon name="previous" :size="15" /></button
              ><button @click="selectMonth(today.slice(0, 7))">本月</button
              ><button aria-label="下个月" @click="selectMonth(monthOffset(month, 1))">
                <OutlineIcon name="next" :size="15" />
              </button>
            </div>
          </header>
          <div class="ob-week">
            <b v-for="w in ['一', '二', '三', '四', '五', '六', '日']" :key="w">周{{ w }}</b>
          </div>
          <div class="ob-days">
            <div
              v-for="date in days"
              :key="date"
              class="ob-day"
              :class="{ 'ob-day-out': !date.startsWith(month), 'ob-day-picked': date === day }"
            >
              <button
                class="ob-number"
                :aria-label="date"
                :aria-description="groups.get(date)?.length ? groups.get(date)?.length + ' 笔预约' : undefined"
                :aria-pressed="day === date"
                @click="selectDay(date)"
              >
                <span :class="{ 'ob-today': date === today }">{{ Number(date.slice(8)) }}</span
                ><small v-if="date === today">今天</small
                ><small v-if="(groups.get(date)?.length ?? 0) > 1" class="ob-day-count"
                  >{{ groups.get(date)?.length }} 笔</small
                >
                <span v-if="groups.has(date)" class="ob-day-markers" aria-hidden="true">
                  <i v-for="b in groups.get(date)?.slice(0, 3)" :key="b.id" :data-state="b.status" />
                </span>
              </button>
              <div
                v-if="groups.get(date)?.length"
                class="ob-events"
                :class="{ compact: (groups.get(date)?.length ?? 0) > 1 }"
              >
                <button
                  v-for="b in groups.get(date)"
                  :key="b.id"
                  class="ob-event"
                  :data-state="b.status"
                  :class="{ chosen: b.id === selectedId }"
                  :aria-label="
                    displayHour(b.startsAt) + ' ' + title(b) + ' ' + unitName(b) + ' 预约 #' + b.id
                  "
                  :aria-pressed="b.id === selectedId"
                  @click="selectDay(date, b.id)"
                >
                  <b>{{ displayHour(b.startsAt) }}</b
                  ><span>{{ title(b) }}</span>
                </button>
              </div>
            </div>
          </div>
          <footer class="ob-legend">
            <button v-if="emptyMonth" type="button" class="ob-link" @click="calendarExpanded = false">收起日历</button>
            <span v-for="s in legend" :key="s" :data-state="s"
              ><i />{{ s === 'ARRIVED' ? '已到场' : stateName(s) }}</span
            >
          </footer>
          <div v-if="groups.has(day)" class="ob-day-list" role="group" aria-label="当日预约">
            <button
              v-for="b in groups.get(day)"
              :key="b.id"
              class="ob-event"
              :data-state="b.status"
              :class="{ chosen: b.id === selectedId }"
              :aria-pressed="b.id === selectedId"
              @click="selectDay(day, b.id)"
            >
              <b>{{ displayHour(b.startsAt) }}</b>
              <span>{{ title(b) }} · {{ unitName(b) }}</span>
              <span>{{ stateName(b.status) }}</span>
            </button>
          </div>
        </article>
        <article v-if="record && !loading" :key="record.id" class="ob-detail" aria-label="选中预约详情">
          <div class="ob-cover">
            <img
              v-if="record.coverFileId"
              :src="'/api/files/' + record.coverFileId + '/content'"
              alt="预约房间照片"
            /><OutlineIcon v-else name="building" :size="46" />
            <span class="ob-state" :data-state="record.status"><i />{{ stateName(record.status) }}</span>
          </div>
          <div class="ob-detail-body">
            <div class="ob-home-name">
              <h3>{{ record.title || title(record) }}</h3>
              <span>
                <template v-if="record.title && record.community && !record.title.includes(record.community)">
                  {{ record.community }} ·
                </template>
                {{ unitName(record) }}
              </span>
            </div>
            <div class="ob-when">
              <strong>{{ displayHour(record.startsAt) }}</strong>
              <div>
                <b>{{ displayDate(dayKey(record.startsAt)) }}</b
                ><small>{{ displayWeek(dayKey(record.startsAt)) }}</small>
              </div>
            </div>
            <div class="ob-address">
              <OutlineIcon name="pin" :size="16" />
              <div>
                <small>接待地址</small>
                <p>
                  {{
                    record.address ||
                    (record.paymentStatus === 'NONE' ? '支付预约款后可查看' : '暂无接待地址')
                  }}
                </p>
              </div>
            </div>
            <p v-if="record.reviewReason" class="ob-hint">
              {{ record.status === 'CANCELLED' ? '取消原因' : '核查说明' }}：{{ record.reviewReason }}
            </p>
          </div>
          <footer class="ob-detail-footer">
            <div class="ob-pair">
              <span
                >预约款{{ record.paymentStatus === 'PAID' ? '已付' : stateName(record.paymentStatus) }}</span
              ><b>{{ depositAmount(record.depositFen) }}</b>
            </div>
            <template v-if="record.status === 'ACCEPTED'">
              <p
                v-if="!demo || (record.paymentDeadline && now >= Date.parse(record.paymentDeadline))"
                class="ob-hint"
              >
                {{ !demo ? optionError || '当前环境未开放模拟付款' : '付款时限已到，请刷新预约状态' }}
              </p>
              <button v-else class="ob-primary ob-main-action" @click="open('deposit')">支付预约款</button>
            </template>
            <button
              v-if="record.status === 'PAID'"
              class="ob-primary ob-main-action"
              @click="open('arrival')"
            >
              <OutlineIcon name="qr" :size="16" />出示到场码
            </button>
            <button
              v-if="mayOpen('refund', record)"
              class="ob-primary ob-main-action"
              @click="open('refund')"
            >
              明确不租，全额退款
            </button>
            <div class="ob-detail-links">
              <span>预约单 #{{ record.id }}</span
              ><BookingReschedule :record="record" :now="now" @updated="completed" />
              <BookingRewards
                v-if="record.source && (record.status === 'ARRIVED' || record.arrivedAt) && record.tenantUserId === user?.id"
                :record="record"
              />
              <button v-if="mayOpen('cancel', record)" class="ob-link" @click="open('cancel')">
                取消预约
              </button>
            </div>
            <details class="ob-more">
              <summary>更多操作</summary>
              <button v-if="mayOpen('explain', record)" class="ob-link" @click="open('explain')">提交说明 / 到场争议</button
              ><RouterLink :to="unitPath(record.propertyId, record.unitId)">查看房源</RouterLink>
              <ReportButton subject="BOOKING" :id="record.id" :summary="record.title">投诉预约</ReportButton>
            </details>
          </footer>
        </article>
        <article v-else class="ob-detail ob-empty">
          <OutlineIcon name="calendar" :size="34" />
          <h3>{{ loading ? '正在读取预约…' : '当天暂无预约' }}</h3>
          <p v-if="!loading">{{ displayDate(day) }}</p>
        </article>
      </div>
    </template>
  </section>
</template>
