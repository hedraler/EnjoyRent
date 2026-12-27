<script setup lang="ts">
import type { Ticket } from '../coupons'
import { money } from '../types'

defineProps<{ ticket: Ticket; muted?: boolean }>()
</script>
<template>
  <span class="ticket-face" :class="{ 'ticket-muted': muted }">
    <span><i>¥</i>{{ money(ticket.discountFen) }}</span>
    <small>{{ ticket.thresholdFen ? '满 ¥' + money(ticket.thresholdFen) : '无门槛' }}</small>
  </span>
</template>
<style scoped>
.ticket-face {
  align-self:stretch; display:flex; flex-direction:column; gap:6px; align-items:center; justify-content:center;
  border-right:1px dashed var(--theme-border,#dfbd9f); background:var(--theme-warning-soft,#fff5e8);
  color:var(--theme-warning,#a73f15); text-align:center; padding:14px 8px; overflow-wrap:anywhere;
}
.ticket-face span { font-size:clamp(23px,2.3vw,35px); line-height:1.18; font-weight:750; letter-spacing:-.04em; width:100%; }
.ticket-face i { font-style:normal; font-size:15px; margin-right:3px; }
.ticket-face small { font-size:13px; line-height:1.55; font-weight:550; text-wrap:balance; }
.ticket-muted { background:var(--theme-raised,#f1f4f2); color:var(--theme-muted,#65746c); border-color:var(--line); }
</style>
