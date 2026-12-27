<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { money, localTime } from '../types'
import type { Picker } from '../use-bill-coupons'
import TicketFace from './TicketFace.vue'
import OutlineIcon from './OutlineIcon.vue'

const props = defineProps<{ picker: Picker; busy?: boolean }>()
const expanded = ref(false)
const groups = computed(() => [
  { label: '可用', enabled: true, count: props.picker.eligible },
  { label: '不可用', enabled: false, count: props.picker.total - props.picker.eligible },
].map(group => ({ ...group, items: props.picker.items.filter(o => o.eligible === group.enabled) })))
watch(() => props.picker.billId, () => { expanded.value = false })
</script>

<template>
  <section v-if="picker.shown" class="bill-choice" aria-label="账单优惠券">
    <button type="button" class="bill-toggle" :aria-expanded="expanded" @click="expanded = !expanded">
      <span><OutlineIcon name="ticket" :size="17" />优惠券</span>
      <strong>{{ picker.loading ? '正在核验…' : picker.error ? '请重新核对' : picker.id ? '已选 −¥' + money(picker.discount) : picker.eligible ? picker.eligible + ' 张可用' : '无可用券' }}</strong>
      <OutlineIcon name="next" :size="17" />
    </button>
    <p v-if="picker.error" role="alert" class="alert">
      {{ picker.error }} <button class="text-button" type="button" :disabled="busy || picker.loading" @click="picker.reload">重试读取优惠券</button>
    </p>
    <div v-if="expanded && !picker.error" class="bill-choices">
      <button type="button" class="bill-skip" :aria-pressed="!picker.id" :disabled="busy || picker.loading" @click="picker.choose(0)">
        <OutlineIcon v-if="!picker.id" name="check" :size="18" />不使用优惠券
      </button>
      <section v-for="g in groups" :key="g.label" :aria-label="g.label + '优惠券'">
        <h4>{{ g.label }}（{{ g.count }}）</h4>
        <p v-if="!g.count" class="bill-none">{{ g.enabled ? '这笔账单暂时没有可用券。' : '没有不可用的券。' }}</p>
        <p v-else-if="!g.items.length" class="bill-none">继续加载可查看剩余优惠券。</p>
        <button v-for="o in g.items" :key="o.ticket.id" class="bill-pick" type="button" :data-ticket="o.ticket.id"
          :aria-pressed="picker.id === o.ticket.id" :disabled="busy || picker.loading || !o.eligible" @click="picker.choose(o.ticket.id)">
          <TicketFace :ticket="o.ticket" :muted="!o.eligible" />
          <span class="bill-copy">
            <b>{{ o.ticket.name }}</b>
            <small>房东 {{ o.ticket.ownerName }} · 券 #{{ o.ticket.id }}</small>
            <small>{{ localTime(o.ticket.useUntil) }} 截止</small>
            <strong v-if="o.eligible">{{ picker.id === o.ticket.id ? '已选 · ' : '' }}抵 ¥{{ money(o.actualDiscountFen) }}，实付 ¥{{ money(o.payableFen) }}</strong>
            <strong v-else>{{ o.reason }}</strong>
          </span>
        </button>
      </section>
      <button type="button" v-if="picker.total > picker.items.length" class="text-button" :disabled="picker.loading || busy" @click="picker.more">加载更多优惠券</button>
      <p class="bill-none">以账单原额判断门槛，抵完预约款后最多用一张券。</p>
    </div>
  </section>
</template>

<style scoped>
.bill-choice { width:100%; min-width:0; margin:10px 0; color:var(--ink); font-size:14px; }
.bill-choice button { white-space:normal; letter-spacing:normal; }
.bill-choice .bill-toggle { display:flex; width:100%; align-items:center; gap:4px; justify-content:space-between; color:var(--ink); background:var(--theme-accent-soft,#edf7f2); border:0; border-radius:10px; min-height:46px; padding:8px 10px; font-size:14px; }
.bill-toggle span { display:inline-flex; gap:5px; align-items:center; }
.bill-toggle strong { margin-left:auto; font-size:14px; font-weight:650; color:var(--green); }
.bill-toggle[aria-expanded=true] > svg { transform:rotate(90deg); }
.bill-choices { padding:10px 0; }
.bill-choices .bill-skip { display:flex; gap:6px; justify-content:center; align-items:center; width:100%; background:none; padding:8px; min-height:44px; font-size:14px; color:var(--ink); border:1px solid var(--line); border-radius:9px; }
.bill-choices h4 { margin:16px 0 10px; color:var(--ink); font-size:14px; text-align:left; }
.bill-choices .bill-pick { width:100%; min-width:0; display:grid; grid-template-columns:32% 1fr; margin:8px 0; padding:0; align-items:stretch; border:1px solid var(--line); border-radius:12px; background:var(--theme-surface,#fff); overflow:hidden; color:var(--ink); text-align:left; font-size:14px; }
.bill-choices .bill-pick:disabled { opacity:1; cursor:default; }
.bill-choices .bill-pick :deep(.ticket-face span) { font-size:21px; }
.bill-choices .bill-pick :deep(.ticket-face small) { font-size:12px; }
.bill-copy { display:grid; align-content:center; gap:4px; overflow-wrap:anywhere; padding:12px 9px; line-height:1.5; min-width:0; }
.bill-copy small,.bill-choices .bill-none { color:var(--theme-muted,#576b60); font-size:12px; text-align:left; margin:0; line-height:1.55; }
.bill-copy strong { font-size:13px; color:var(--green); }
.bill-pick:disabled .bill-copy strong { color:var(--theme-danger,#9a381d); }
.bill-choices button[aria-pressed=true] { border-color:var(--green); box-shadow:inset 0 0 0 1px var(--green); color:var(--green); }
</style>
