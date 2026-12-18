<script setup lang="ts">
import { computed, ref } from 'vue'
import type { Booking } from '../../journey'
import { ownerState } from '../../owner-workspace'
import type { ReceptionBooking } from '../../owner-reception'
import { dayKey, displayDate, displayHour } from '../orders/booking-calendar'
import OutlineIcon from '../OutlineIcon.vue'
import ReceptionRecord from './ReceptionRecord.vue'

const props = defineProps<{
  records: ReceptionBooking[]
  selectedId: number | null
  now: Date
  startVerify?: boolean
}>()
const emit = defineEmits<{
  select: [id: number]
  updated: [record: Booking]
  schedule: []
  busy: [value: boolean]
}>()
const busy = ref(false)
const groups = computed(() => {
  const todo: ReceptionBooking[] = [],
    other: ReceptionBooking[] = []
  for (const record of props.records) {
    if (record.status === 'REQUESTED' || record.status === 'PAID') todo.push(record)
    else other.push(record)
  }
  todo.sort(
    (a, b) =>
      Number(b.status === 'REQUESTED') - Number(a.status === 'REQUESTED') ||
      Date.parse(a.startsAt) - Date.parse(b.startsAt),
  )
  other.sort((a, b) => Date.parse(b.startsAt) - Date.parse(a.startsAt))
  return [
    { title: '待我处理', items: todo },
    { title: '其他预约', items: other },
  ]
})
const selected = computed(() => props.records.find((b) => b.id === props.selectedId))
// 成交按预约创建时间确定来源。核验时间与看房时间都不参与排序。
const latestArrival = computed(() => {
  const current = selected.value
  if (!current || current.status !== 'ARRIVED') return
  return props.records
    .filter((b) => b.status === 'ARRIVED' && b.ownerUserId === current.ownerUserId &&
      b.tenantUserId === current.tenantUserId && b.unitId === current.unitId)
    .sort((a, b) => Date.parse(b.createdAt) - Date.parse(a.createdAt) || b.id - a.id)[0]
})
const next = computed(() => groups.value[0]?.items.find((b) => b.id !== props.selectedId))
function shortDay(at: string) {
  const date = dayKey(at)
  if (date === dayKey(props.now)) return '今天'
  if (date === dayKey(props.now.getTime() + 86400000)) return '明天'
  return displayDate(date)
}
function setBusy(value: boolean) {
  busy.value = value
  emit('busy', value)
}
</script>

<template>
  <div class="ob-desk">
    <section class="ob-queue" aria-label="预约队列">
      <header class="ob-queue-head">
        <h2>预约队列</h2>
        <small>共 {{ records.length }} 笔</small>
      </header>
      <div v-for="(group, i) in groups" :key="group.title" class="ob-queue-group">
        <h3>
          {{ group.title }} <span :class="{ 'ob-todo-count': i === 0 }">{{ group.items.length }}</span>
        </h3>
        <p v-if="!group.items.length" class="ob-queue-empty">{{ i === 0 ? '待办已清空' : '暂无其他预约' }}</p>
        <button
          v-for="b in group.items"
          :key="b.id"
          type="button"
          class="ob-queue-item"
          :data-booking-id="b.id"
          :aria-pressed="selectedId === b.id"
          :disabled="busy && selectedId !== b.id"
          @click="emit('select', b.id)"
        >
          <span class="ob-queue-line"
            ><strong>{{ b.tenantName || '租客 #' + b.tenantUserId }}</strong>
            <span class="ob-booking-tag" :data-state="b.status">{{
              b.status === 'PAID' ? '待核验' : ownerState(b.status)
            }}</span></span
          >
          <span class="ob-queue-home"
            >{{ b.community || b.title }} <small>{{ b.unitName }}</small></span
          >
          <small class="ob-queue-time"
            ><OutlineIcon name="clock" :size="13" />{{ shortDay(b.startsAt) }}
            {{ displayHour(b.startsAt) }}</small
          >
        </button>
      </div>
    </section>
    <ReceptionRecord
      v-if="selected"
      :key="selected.id"
      :record="selected"
      :latest-arrival="latestArrival"
      :now="now"
      :start-verify="startVerify"
      :has-next="!!next"
      @updated="emit('updated', $event)"
      @schedule="emit('schedule')"
      @next="next && emit('select', next.id)"
      @busy="setBusy"
    />
    <div v-else class="ob-none">
      <OutlineIcon name="calendar" :size="32" />
      <h2>{{ records.length ? '请选择一笔预约' : '暂无接待预约' }}</h2>
      <button type="button" @click="emit('schedule')">返回日程</button>
    </div>
  </div>
</template>

<style scoped>
.ob-desk {
  display: grid;
  grid-template-columns: minmax(220px, 0.44fr) minmax(0, 1fr);
  gap: clamp(20px, 2.1vw, 36px);
  align-items: start;
}
.ob-queue {
  min-width: 0;
}
.ob-queue-head,
.ob-queue-line {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}
.ob-queue-head h2,
.ob-none h2 {
  margin: 0;
  font-size: 22px;
  line-height: 1.25;
  color: var(--ob-ink);
}
.ob-queue-head small,
.ob-queue-home small,
.ob-queue-time,
.ob-queue-empty {
  color: var(--ob-muted);
}
.ob-queue-head {
  padding: 0 0 16px;
  border-bottom: 1px solid var(--ob-line);
}
.ob-queue-group + .ob-queue-group {
  margin-top: 12px;
  border-top: 1px solid var(--ob-line);
}
.ob-queue-group h3 {
  margin: 10px 0 8px;
  font-size: 13px;
  color: var(--ob-muted);
}
.ob-queue-group h3 span {
  display: inline-block;
  margin-left: 3px;
  padding: 0 5px;
  border-radius: 4px;
  background: var(--ob-raised);
  font-variant-numeric: tabular-nums;
}
button.ob-queue-item {
  display: flex;
  flex-flow: column;
  align-items: stretch;
  gap: 4px;
  width: 100%;
  min-height: 0;
  text-align: left;
  padding: 12px 13px;
  color: var(--ob-ink);
  border: 1px solid transparent;
  border-left: 3px solid transparent;
  border-radius: 5px;
  background: transparent;
  font-weight: 400;
}
button.ob-queue-item + button {
  margin-top: 3px;
}
button.ob-queue-item:hover {
  background: var(--ob-panel);
}
button.ob-queue-item[aria-pressed='true'] {
  background: var(--ob-soft);
  border-left-color: var(--ob-mint);
}
.ob-queue-line strong {
  font-size: 19px;
  line-height: 1.4;
  overflow-wrap: anywhere;
}
.ob-queue-home,
.ob-queue-home small {
  font-size: 14px;
  overflow-wrap: anywhere;
}
.ob-queue-time {
  display: flex;
  align-items: center;
  gap: 5px;
  font-size: 12px;
}
.ob-queue-empty {
  padding: 11px 12px;
  font-size: 13px;
}
.ob-desk :deep(.ob-booking-tag) {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  flex: none;
  padding: 1px 6px;
  font-size: 11px;
  line-height: 1.65;
  font-weight: 650;
  white-space: nowrap;
  color: var(--ob-muted);
  background: color-mix(in srgb, currentColor 12%, var(--ob-panel));
  border: 1px solid color-mix(in srgb, currentColor 27%, transparent);
  border-radius: 4px;
}
.ob-desk :deep(.ob-booking-tag::before) {
  content: '';
  height: 5px;
  width: 5px;
  border-radius: 50%;
  background: currentColor;
}
.ob-desk :deep(.ob-booking-tag[data-state='REQUESTED']),
.ob-desk :deep(.ob-booking-tag[data-state='ACCEPTED']) {
  color: var(--ob-amber);
}
.ob-desk :deep(.ob-booking-tag[data-state='REVIEW']) {
  color: var(--ob-sand);
}
.ob-desk :deep(.ob-booking-tag[data-state='PAID']) {
  color: var(--ob-mint);
}
.ob-none {
  text-align: center;
  padding: 64px 16px;
  border: 1px solid var(--ob-line);
  background: var(--ob-panel);
  border-radius: 10px;
  color: var(--ob-muted);
}
.ob-none h2 {
  margin: 12px 0 18px;
}
.ob-none button {
  color: var(--ob-ink);
  border: 1px solid var(--ob-line);
  background: transparent;
}
@media (max-width: 960px) {
  .ob-desk {
    grid-template-columns: minmax(175px, 0.38fr) minmax(0, 1fr);
    gap: 16px;
  }
}
@media (max-width: 740px) {
  .ob-desk {
    grid-template-columns: 1fr;
  }
  .ob-queue {
    max-height: 35dvh;
    overflow: auto;
    border-bottom: 1px solid var(--ob-line);
    padding-bottom: 8px;
  }
}
</style>
