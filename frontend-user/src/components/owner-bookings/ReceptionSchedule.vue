<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import type { ReceptionBooking } from '../../owner-reception'
import { ownerState } from '../../owner-workspace'
import { money } from '../../types'
import {
  calendarDays,
  dayKey,
  displayDate,
  displayHour,
  displayWeek,
  monthOffset,
} from '../orders/booking-calendar'
import OwnerHomePhoto from '../OwnerHomePhoto.vue'
import OutlineIcon from '../OutlineIcon.vue'

const props = defineProps<{
  records: ReceptionBooking[]
  date: string
  selectedId: number | null
  now: Date
}>()
const emit = defineEmits<{ date: [date: string]; open: [id: number, verify?: boolean] }>()
const today = computed(() => dayKey(props.now))
const tomorrow = computed(() => dayKey(props.now.getTime() + 86_400_000))
const month = ref(props.date.slice(0, 7))
watch(
  () => props.date,
  (date) => {
    month.value = date.slice(0, 7)
  },
)
const calendar = computed(() => calendarDays(month.value))
const byDay = computed(() => {
  const groups = new Map<string, ReceptionBooking[]>()
  for (const record of props.records) {
    const day = dayKey(record.startsAt)
    const items = groups.get(day)
    if (items) items.push(record)
    else groups.set(day, [record])
  }
  return groups
})
const chronological = (a: ReceptionBooking, b: ReceptionBooking) =>
  Date.parse(a.startsAt) - Date.parse(b.startsAt) || a.id - b.id
const appointments = computed(() => [...(byDay.value.get(props.date) ?? [])].sort(chronological))
const requests = computed(() =>
  props.records.filter((item) => item.status === 'REQUESTED').sort(chronological),
)
const nextRequest = computed(() => requests.value[0])
const featured = computed(() => {
  const paid = appointments.value.filter((item) => item.status === 'PAID')
  // 多场待核验时突出最近一场；主动选中的待办保留在对应时间行。
  const chosen = appointments.value.find((item) => item.id === props.selectedId)
  if (chosen && (chosen.status === 'PAID' || chosen.status === 'REQUESTED')) return chosen.id
  const upcoming = paid.find((item) => Date.parse(item.startsAt) >= props.now.getTime() - 30 * 60_000)
  return (upcoming ?? paid.at(-1) ?? appointments.value.find((item) => item.status === 'REQUESTED'))?.id
})
type Stop = { time: number; record?: ReceptionBooking }
const timeline = computed(() => {
  const rows: Stop[] = appointments.value.map((record) => ({ time: Date.parse(record.startsAt), record }))
  if (rows.length && props.date === today.value) rows.push({ time: props.now.getTime() })
  return rows.sort((a, b) => a.time - b.time || Number(!!a.record) - Number(!!b.record))
})
function relativeDay(day: string) {
  return day === today.value ? '今天' : day === tomorrow.value ? '明天' : ''
}
function chooseDate(day: string) {
  month.value = day.slice(0, 7)
  emit('date', day)
}
function statusLabel(item: ReceptionBooking) {
  if (item.status === 'PAID') return '待核验到场'
  if (item.status === 'ACCEPTED') return '待付预约款'
  if (item.status === 'REQUESTED') return '待房东确认'
  if (item.status === 'CANCELLED' && item.paymentStatus === 'REFUNDED') return '已取消 · 已退款'
  return ownerState(item.status)
}
function actionLabel(item: ReceptionBooking) {
  if (item.status === 'PAID') return '核验到场码'
  if (item.status === 'REQUESTED') return '处理预约申请'
  return item.status === 'ARRIVED' ? '查看到场记录' : '查看预约'
}
function tenant(item: ReceptionBooking) {
  return item.tenantName || `租客 #${item.tenantUserId}`
}
</script>

<template>
  <div class="reception-schedule">
    <section class="agenda" aria-label="接待日程">
      <header class="agenda-head">
        <h2>{{ displayDate(date) }}</h2>
        <span>{{ displayWeek(date) }}</span>
        <small v-if="relativeDay(date)" class="relative-day">{{ relativeDay(date) }}</small>
        <span class="agenda-count"
          ><b>{{ appointments.length }}</b> 场看房</span
        >
      </header>
      <div v-if="timeline.length" class="timeline" aria-label="当日时间轴">
        <template v-for="stop in timeline" :key="stop.record?.id ?? 'now'">
          <div v-if="!stop.record" class="timeline-now">
            <span
              >现在 <b>{{ displayHour(stop.time) }}</b></span
            ><i aria-hidden="true"></i><em aria-hidden="true"></em>
          </div>
          <article
            v-else
            class="timeline-stop"
            :data-booking-id="stop.record.id"
            :data-state="stop.record.status"
            :class="{ featured: featured === stop.record.id, chosen: selectedId === stop.record.id }"
          >
            <time :datetime="stop.record.startsAt">{{ displayHour(stop.time) }}</time>
            <span class="stop-node" aria-hidden="true"
              ><OutlineIcon v-if="stop.record.status === 'ARRIVED'" name="check" :size="11"
            /></span>
            <div v-if="featured === stop.record.id" class="visit-card">
              <div class="visit-body">
                <div class="visit-copy">
                  <div class="status-line">
                    <span class="chip" :data-state="stop.record.status">{{ statusLabel(stop.record) }}</span
                    ><span>#{{ stop.record.id }}</span>
                  </div>
                  <div class="dwelling">
                    <h3>{{ stop.record.community || stop.record.title }}</h3>
                    <span>{{ stop.record.unitName }}</span>
                  </div>
                  <div v-if="stop.record.address || stop.record.city" class="address">
                    <OutlineIcon name="pin" :size="14" />{{
                      stop.record.address ||
                      [stop.record.city, stop.record.district].filter(Boolean).join(' ')
                    }}
                  </div>
                  <div class="metadata">
                    <span><OutlineIcon name="user" :size="14" />{{ tenant(stop.record) }}</span
                    ><span>{{ stop.record.source ? '创作者推荐' : '自然预约' }}</span>
                  </div>
                </div>
                <OwnerHomePhoto
                  class="visit-cover"
                  :id="stop.record.coverFileId"
                  :title="stop.record.title"
                />
              </div>
              <div class="visit-footer">
                <span v-if="stop.record.status === 'PAID'"
                  ><OutlineIcon name="bill" :size="15" />预约款
                  <b>¥{{ money(stop.record.depositFen) }}</b> 已付</span
                >
                <span v-else-if="stop.record.source"
                  ><OutlineIcon name="wallet" :size="15" />接受后预留到场奖励
                  <b>¥{{ money(stop.record.source.arrivalFen) }}</b></span
                >
                <span v-else><OutlineIcon name="calendar" :size="15" />等待房东确认接待</span>
                <button
                  type="button"
                  class="primary"
                  @click="emit('open', stop.record.id, stop.record.status === 'PAID')"
                >
                  <OutlineIcon :name="stop.record.status === 'PAID' ? 'qr' : 'calendar'" :size="15" />{{
                    actionLabel(stop.record)
                  }}
                </button>
              </div>
            </div>
            <div v-else class="visit-row">
              <div class="row-title">
                <div class="dwelling">
                  <h3>{{ stop.record.community || stop.record.title }}</h3>
                  <span>{{ stop.record.unitName }}</span>
                </div>
                <span class="chip" :data-state="stop.record.status">{{ statusLabel(stop.record) }}</span>
              </div>
              <div class="row-actions">
                <div class="metadata">
                  <span><OutlineIcon name="user" :size="14" />{{ tenant(stop.record) }}</span
                  ><span>#{{ stop.record.id }}</span>
                  <span
                    v-if="stop.record.status === 'ACCEPTED' && stop.record.paymentDeadline"
                    class="deadline"
                    >{{
                      dayKey(stop.record.paymentDeadline) === date
                        ? ''
                        : displayDate(dayKey(stop.record.paymentDeadline))
                    }}
                    {{ displayHour(stop.record.paymentDeadline) }} 付款截止</span
                  >
                </div>
                <button
                  type="button"
                  class="detail-link"
                  @click="emit('open', stop.record.id, stop.record.status === 'PAID')"
                >
                  {{ actionLabel(stop.record) }}<OutlineIcon name="next" :size="14" />
                </button>
              </div>
              <p
                v-if="
                  stop.record.id === selectedId && stop.record.status === 'ARRIVED' && stop.record.arrivedAt
                "
                class="receipt"
              >
                <OutlineIcon name="check" :size="15" />{{ displayHour(stop.record.arrivedAt) }} 已确认到场
              </p>
            </div>
          </article>
        </template>
      </div>
      <div v-else class="empty-agenda">
        <span class="empty-icon"><OutlineIcon name="calendar" :size="26" /></span>
        <h3>当天没有看房预约</h3>
        <p>{{ displayDate(date) }}（{{ displayWeek(date) }}）的接待日程为空。</p>
        <button v-if="date !== today" type="button" class="text-action" @click="chooseDate(today)">
          查看今天的日程<OutlineIcon name="next" :size="15" />
        </button>
      </div>
    </section>
    <aside class="agenda-side">
      <section class="month-panel" aria-label="看房月历">
        <header class="month-head">
          <h3>{{ month.slice(0, 4) }} 年 {{ Number(month.slice(5)) }} 月</h3>
          <button type="button" aria-label="上个月" @click="month = monthOffset(month, -1)">
            <OutlineIcon name="previous" :size="14" />
          </button>
          <button type="button" aria-label="下个月" @click="month = monthOffset(month, 1)">
            <OutlineIcon name="next" :size="14" />
          </button>
          <button type="button" class="back-today" @click="chooseDate(today)">回到今天</button>
        </header>
        <div class="month-grid">
          <small v-for="day in ['一', '二', '三', '四', '五', '六', '日']" :key="day">{{ day }}</small>
          <button
            v-for="day in calendar"
            :key="day"
            type="button"
            :data-date="day"
            :aria-pressed="day === date"
            :aria-current="day === today ? 'date' : undefined"
            :aria-label="`${displayDate(day)}，${byDay.has(day) ? '有预约' : '无预约'}`"
            :class="{ outside: !day.startsWith(month), booked: byDay.has(day) }"
            @click="chooseDate(day)"
          >
            {{ Number(day.slice(8)) }}
          </button>
        </div>
        <div class="legend">
          <span><i></i>选中日期</span><span><i></i>有看房预约</span>
        </div>
      </section>
      <section class="request-panel" aria-label="待确认的预约">
        <header>
          <h3>待确认的预约</h3>
          <span>{{ requests.length }}</span>
        </header>
        <template v-if="nextRequest">
          <div class="request-time">
            <small>{{
              relativeDay(dayKey(nextRequest.startsAt)) || displayDate(dayKey(nextRequest.startsAt))
            }}</small
            ><time :datetime="nextRequest.startsAt">{{ displayHour(nextRequest.startsAt) }}</time>
          </div>
          <h4>{{ nextRequest.community || nextRequest.title }}</h4>
          <div class="metadata">
            <span>{{ tenant(nextRequest) }}</span
            ><span v-if="nextRequest.unitName">{{ nextRequest.unitName }}</span>
          </div>
          <button type="button" class="text-action" @click="emit('open', nextRequest.id)">
            处理预约申请<OutlineIcon name="next" :size="14" />
          </button>
        </template>
        <p v-else class="no-requests"><OutlineIcon name="check" :size="15" />暂无待确认的预约</p>
      </section>
    </aside>
  </div>
</template>

<style scoped>
.reception-schedule {
  --agenda-number: Bahnschrift, 'Segoe UI', 'Microsoft YaHei', sans-serif;
  --track-size: 18px;
  --time-size: 79px;
  --track-gap: 14px;
  display: grid;
  grid-template-columns: minmax(0, 1fr) 286px;
  gap: 28px;
  color: var(--ob-ink);
}
.agenda,
.agenda-side,
.visit-copy {
  min-width: 0;
}
.reception-schedule :is(h2, h3, h4, p) {
  margin: 0;
}
.reception-schedule button {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 5px;
  min-height: 0;
  padding: 0;
  border: 0;
  background: transparent;
  color: inherit;
  font: inherit;
  cursor: pointer;
}
.reception-schedule button:hover {
  color: var(--ob-mint);
}
.reception-schedule button:focus-visible {
  outline: 2px solid var(--ob-mint);
  outline-offset: 3px;
}
.agenda-head,
.dwelling,
.row-title,
.row-actions,
.status-line,
.metadata,
.metadata > span,
.address,
.visit-body,
.visit-footer,
.visit-footer > span,
.month-head,
.legend,
.legend span,
.request-panel > header,
.request-time,
.receipt,
.no-requests {
  display: flex;
  align-items: center;
}
.agenda-head {
  gap: 13px;
  padding: 16px 0 21px;
  border-bottom: 1px solid var(--ob-line);
  color: var(--ob-muted);
  font-size: 15px;
}
.agenda-head h2 {
  color: var(--ob-ink);
  font-size: 30px;
  font-weight: 650;
  letter-spacing: -0.035em;
  line-height: 1.35;
}
.relative-day {
  padding: 2px 7px;
  border: 1px solid color-mix(in srgb, var(--ob-mint) 45%, var(--ob-line));
  border-radius: 4px;
  color: var(--ob-mint);
  font-size: 12px;
}
.agenda-count {
  margin-left: auto;
  white-space: nowrap;
  font-size: 13px;
}
.agenda-count b {
  color: var(--ob-ink);
  font: 600 19px var(--agenda-number);
}
.timeline-stop,
.timeline-now {
  position: relative;
  display: grid;
  grid-template-columns: var(--time-size) var(--track-size) minmax(0, 1fr);
  column-gap: var(--track-gap);
  align-items: start;
}
.timeline-stop {
  padding: 25px 0 22px;
}
.timeline-stop::before,
.timeline-now::before {
  position: absolute;
  content: '';
  inset-block: 0;
  left: calc(var(--time-size) + var(--track-gap) + var(--track-size) / 2);
  border-left: 1px solid var(--ob-line);
}
.timeline-stop:first-child::before {
  top: 40px;
}
.timeline-stop:last-child::before {
  height: 38px;
  bottom: auto;
}
.timeline-stop:only-child::before {
  display: none;
}
.timeline-stop > time {
  white-space: nowrap;
  font: 550 31px/1 var(--agenda-number);
  letter-spacing: -0.035em;
}
.timeline-stop[data-state='ARRIVED'] > time {
  color: var(--ob-muted);
}
.timeline-stop.featured[data-state='PAID'] > time,
.timeline-stop.chosen > time {
  color: var(--ob-mint);
}
.stop-node {
  z-index: 1;
  display: grid;
  place-items: center;
  justify-self: center;
  width: 12px;
  height: 12px;
  margin-top: 8px;
  border: 2px solid var(--ob-muted);
  border-radius: 50%;
  background: var(--ob-bg);
}
[data-state='ARRIVED'] > .stop-node {
  width: 17px;
  height: 17px;
  margin-top: 6px;
  color: var(--ob-muted);
  background: var(--ob-raised);
  border-color: var(--ob-raised);
}
[data-state='REQUESTED'] > .stop-node {
  border-color: var(--ob-amber);
}
.featured[data-state='PAID'] > .stop-node {
  background: var(--ob-mint);
  border-color: var(--ob-mint);
  outline: 4px solid var(--ob-soft);
}
.timeline-now {
  align-items: center;
  padding-block: 1px;
}
.timeline-now > span {
  justify-self: start;
  padding: 2px 5px;
  color: var(--ob-mint);
  border: 1px solid color-mix(in srgb, var(--ob-mint) 55%, var(--ob-line));
  border-radius: 4px;
  font-size: 12px;
  white-space: nowrap;
}
.timeline-now i {
  z-index: 1;
  justify-self: center;
  width: 6px;
  height: 6px;
  background: var(--ob-mint);
  border-radius: 50%;
}
.timeline-now em {
  border-top: 1px dashed color-mix(in srgb, var(--ob-mint) 50%, transparent);
}
.visit-row {
  min-width: 0;
  padding: 1px 0;
}
.timeline-stop + .timeline-stop .visit-row {
  border-top: 1px solid var(--ob-line);
  padding-top: 20px;
  margin-top: -18px;
}
.row-title,
.row-actions,
.visit-footer {
  justify-content: space-between;
  gap: 10px;
}
.dwelling {
  flex-wrap: wrap;
  gap: 4px 10px;
  align-items: baseline;
  overflow-wrap: anywhere;
}
.dwelling h3 {
  font-size: 21px;
  font-weight: 650;
  line-height: 1.45;
  letter-spacing: -0.02em;
}
.dwelling > span {
  font-size: 14px;
  color: var(--ob-muted);
}
.row-actions {
  margin-top: 13px;
}
.metadata,
.address,
.status-line {
  color: var(--ob-muted);
  font-size: 13px;
}
.metadata {
  flex-wrap: wrap;
  gap: 7px 12px;
}
.metadata > span,
.address {
  gap: 5px;
}
.metadata > span + span {
  border-left: 1px solid var(--ob-line);
  padding-left: 12px;
}
.deadline {
  color: var(--ob-amber);
}
.chip {
  flex: none;
  padding: 3px 8px;
  border-radius: 5px;
  background: var(--ob-raised);
  color: var(--ob-muted);
  font-size: 12px;
  font-weight: 600;
  line-height: 18px;
}
.chip[data-state='PAID'] {
  color: var(--ob-mint);
  background: var(--ob-soft);
}
.chip[data-state='REQUESTED'],
.chip[data-state='ACCEPTED'],
.chip[data-state='REVIEW'] {
  color: var(--ob-amber);
  background: color-mix(in srgb, var(--ob-amber) 13%, var(--ob-panel));
}
.reception-schedule .detail-link {
  flex: none;
  font-size: 13px;
  color: var(--ob-muted);
}
.receipt {
  gap: 6px;
  padding-top: 9px;
  color: var(--ob-mint);
  font-size: 13px;
}
.visit-card {
  min-width: 0;
  margin-top: -6px;
  overflow: hidden;
  border: 1px solid color-mix(in srgb, var(--ob-mint) 35%, var(--ob-line));
  border-radius: 9px;
  background: color-mix(in srgb, var(--ob-soft) 65%, var(--ob-panel));
}
[data-state='REQUESTED'] > .visit-card {
  background: var(--ob-raised);
  border-color: var(--ob-line);
}
.visit-body {
  justify-content: space-between;
  gap: 17px;
  padding: 19px 20px 16px;
}
.status-line {
  gap: 10px;
  margin-bottom: 9px;
}
.visit-card .dwelling h3 {
  font-size: 24px;
}
.address {
  margin-top: 5px;
  overflow-wrap: anywhere;
}
.visit-card .metadata {
  margin-top: 13px;
}
.visit-cover {
  flex: none;
  display: grid;
  place-items: center;
  width: clamp(90px, 10vw, 148px);
  height: 104px;
  object-fit: cover;
  border-radius: 4px;
}
.visit-footer {
  padding: 11px 20px;
  border-top: 1px solid var(--ob-line);
}
.visit-footer > span {
  flex-wrap: wrap;
  gap: 5px;
  color: var(--ob-muted);
  font-size: 13px;
}
.visit-footer b {
  color: var(--ob-ink);
  font: 600 16px var(--agenda-number);
}
.reception-schedule .primary,
.month-grid button[aria-pressed='true'] {
  background: var(--ob-mint);
  color: var(--ob-bg);
}
.reception-schedule .primary {
  flex: none;
  gap: 6px;
  padding: 8px 12px;
  border-radius: 5px;
  font-size: 13px;
  font-weight: 650;
}
.reception-schedule .primary:hover {
  filter: brightness(0.94);
}
.agenda-side {
  padding-top: 7px;
}
.month-panel,
.request-panel {
  padding: 18px;
  border: 1px solid var(--ob-line);
  border-radius: 10px;
}
.month-panel {
  background: var(--ob-panel);
}
.month-head {
  gap: 4px;
}
.month-head h3,
.request-panel h3 {
  font-size: 17px;
  font-weight: 650;
  line-height: 1.4;
}
.month-head h3 {
  flex: 1;
}
.month-head button {
  min-width: 19px;
  min-height: 24px;
  color: var(--ob-muted);
}
.month-head .back-today {
  margin-left: 3px;
  color: var(--ob-mint);
  font-size: 12px;
}
.month-grid {
  display: grid;
  grid-template-columns: repeat(7, minmax(0, 1fr));
  grid-auto-rows: 31px;
  place-items: center;
  margin: 13px -2px 7px;
}
.month-grid small {
  font-size: 12px;
  color: var(--ob-muted);
}
.month-grid button {
  position: relative;
  width: 27px;
  height: 27px;
  border-radius: 50%;
  font:
    14px/1 'Segoe UI',
    sans-serif;
}
.month-grid button.outside {
  color: var(--ob-muted);
}
.month-grid button[aria-current='date']:not([aria-pressed='true']) {
  font-weight: 700;
  color: var(--ob-mint);
}
.month-grid .booked::after {
  position: absolute;
  content: '';
  bottom: 1px;
  left: calc(50% - 2px);
  width: 4px;
  height: 4px;
  border-radius: 50%;
  background: var(--ob-mint);
}
.month-grid button[aria-pressed='true'] {
  font-weight: 700;
  color: var(--ob-bg);
}
.month-grid [aria-pressed='true']::after {
  background: currentColor;
}
.legend {
  gap: 13px;
  border-top: 1px solid var(--ob-line);
  padding-top: 11px;
  color: var(--ob-muted);
  font-size: 12px;
}
.legend span {
  gap: 5px;
}
.legend i {
  width: 9px;
  height: 9px;
  border-radius: 50%;
  background: var(--ob-mint);
}
.legend span + span i {
  width: 4px;
  height: 4px;
}
.request-panel {
  margin-top: 15px;
}
.request-panel > header {
  gap: 8px;
}
.request-panel header > span {
  padding: 1px 6px;
  border-radius: 4px;
  font-size: 12px;
  color: var(--ob-amber);
  background: color-mix(in srgb, var(--ob-amber) 15%, var(--ob-bg));
}
.request-time {
  gap: 7px;
  margin-top: 14px;
}
.request-time small {
  color: var(--ob-muted);
}
.request-time time {
  font: 550 23px/1.2 var(--agenda-number);
}
.request-panel h4 {
  margin: 8px 0 4px;
  font-size: 16px;
}
.reception-schedule .text-action {
  gap: 4px;
  margin-top: 13px;
  color: var(--ob-mint);
  font-size: 13px;
}
.no-requests {
  gap: 6px;
  margin-top: 15px !important;
  color: var(--ob-muted);
  font-size: 13px;
}
.empty-agenda {
  display: grid;
  justify-items: center;
  align-content: center;
  min-height: 318px;
  margin-top: 22px;
  border: 1px dashed var(--ob-line);
  border-radius: 9px;
  text-align: center;
}
.empty-icon {
  display: grid;
  place-items: center;
  width: 54px;
  height: 54px;
  margin-bottom: 15px;
  border-radius: 12px;
  background: var(--ob-soft);
  color: var(--ob-mint);
}
.empty-agenda h3 {
  font-size: 20px;
}
.empty-agenda p {
  margin-top: 7px;
  color: var(--ob-muted);
  font-size: 14px;
}
@media (max-width: 1240px) {
  .reception-schedule {
    grid-template-columns: minmax(0, 1fr) 242px;
    gap: 18px;
    --time-size: 62px;
    --track-gap: 8px;
    --track-size: 16px;
  }
  .timeline-stop > time {
    font-size: 26px;
  }
  .visit-body,
  .visit-footer {
    padding-inline: 14px;
  }
  .visit-cover {
    width: 92px;
    height: 82px;
  }
  .month-panel,
  .request-panel {
    padding: 13px;
  }
}
@media (max-width: 980px) {
  .reception-schedule {
    grid-template-columns: 1fr;
  }
  .agenda-side {
    display: grid;
    grid-template-columns: repeat(2, minmax(0, 1fr));
    align-items: start;
    gap: 15px;
  }
  .request-panel {
    margin: 0;
  }
}
@media (max-width: 650px) {
  .reception-schedule {
    --time-size: 46px;
    --track-gap: 6px;
    --track-size: 12px;
  }
  .agenda-head {
    gap: 8px;
  }
  .agenda-head h2 {
    font-size: 23px;
  }
  .agenda-side {
    grid-template-columns: 1fr;
  }
  .timeline-stop > time {
    font-size: 20px;
  }
  .timeline-now > span {
    white-space: normal;
  }
  .visit-cover {
    display: none;
  }
  .visit-footer,
  .row-title,
  .row-actions {
    flex-wrap: wrap;
  }
}
</style>
