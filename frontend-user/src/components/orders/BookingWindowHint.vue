<script setup lang="ts">
import { computed } from 'vue'
import { beijingInput } from '../../business-time'
import type { bookingWindow } from './booking-calendar'

const props = defineProps<{ range: ReturnType<typeof bookingWindow> }>()
const first = computed(() => beijingInput(props.range.firstMinute))
const last = computed(() => beijingInput(props.range.lastMinute))
</script>

<template>
  <p class="booking-window" role="status">
    可预约时段（北京时间）
    <span>最早 <time :datetime="first + '+08:00'">{{ first.replace('T', ' ') }}</time></span>
    <span>最晚 <time :datetime="last + '+08:00'">{{ last.replace('T', ' ') }}</time></span>
  </p>
</template>

<style scoped>
.booking-window {
  display: grid;
  gap: 2px;
  margin: 0;
  color: var(--theme-text, #192e2b);
  font-size: 13px;
  line-height: 1.55;
  font-weight: 500;
}
.booking-window time {
  white-space: nowrap;
  font-variant-numeric: tabular-nums;
}
</style>
