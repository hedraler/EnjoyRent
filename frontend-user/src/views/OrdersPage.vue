<script setup lang="ts">
import { computed, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import OutlineIcon from '../components/OutlineIcon.vue'
import OrdersBookings from '../components/orders/OrdersBookings.vue'
import OrdersIntents from '../components/orders/OrdersIntents.vue'
import OrdersLeases from '../components/orders/OrdersLeases.vue'
import '../orders.css'

const route = useRoute()
const router = useRouter()
const tabs = [
  { key: 'bookings', name: '看房预约' },
  { key: 'intents', name: '成交意向' },
  { key: 'leases', name: '租赁订单' },
] as const
const kind = computed(() => tabs.find(t => t.key === route.query.kind)?.key ?? 'bookings')
const inAction = computed(() => {
  if (kind.value === 'leases') return route.query.view !== 'schedule' &&
    Boolean(route.query.view === 'sign' || route.query.view === 'bill' || route.query.billId || route.query.bill)
  return Boolean(route.query.new || route.query.action || route.query.unitId)
})
const today = new Intl.DateTimeFormat('zh-CN', {
  timeZone: 'Asia/Shanghai', year: 'numeric', month: 'long', day: 'numeric', weekday: 'long',
}).format(new Date())
function changeTab(section: string) {
  void router.push({ path: '/orders', query: { kind: section } })
}
watch([kind, inAction], () => document.getElementById('main')?.scrollTo(0, 0))
</script>

<template>
  <section class="orders-page" :class="{ 'orders-in-action': inAction }">
    <div class="orders-inside">
      <header class="orders-mast">
        <nav aria-label="面包屑"><RouterLink to="/me">我的</RouterLink><OutlineIcon name="next" :size="11" /><b aria-current="page">我的订单</b></nav>
      </header>
      <div class="orders-title">
        <h1>我的订单</h1>
        <div v-if="!inAction && kind === 'bookings'" class="orders-booking-links">
          <RouterLink class="text-link" to="/service?tab=deposits">预约款记录</RouterLink>
          <RouterLink class="orders-create"
            :to="{ path: '/orders', query: { ...route.query, kind: 'bookings', new: '1' } }">
            <OutlineIcon name="plus" :size="15" />预约看房
          </RouterLink>
        </div>
        <span v-else-if="!inAction" class="orders-today"><OutlineIcon name="calendar" :size="15" />{{ today }}</span>
      </div>
      <nav class="orders-tabs" aria-label="订单分类">
        <button v-for="tab in tabs" :key="tab.key" :aria-pressed="kind === tab.key" @click="changeTab(tab.key)">{{ tab.name }}</button>
      </nav>
      <div class="orders-content">
        <OrdersBookings v-if="kind === 'bookings'" />
        <OrdersIntents v-else-if="kind === 'intents'" />
        <OrdersLeases v-else />
      </div>
    </div>
  </section>
</template>

<style scoped>
.orders-booking-links { display:flex; align-items:center; flex-wrap:wrap; gap:12px; font-size:13px; }
</style>
