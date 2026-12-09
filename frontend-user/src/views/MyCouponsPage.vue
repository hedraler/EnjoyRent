<script setup lang="ts">
import { ref, onMounted } from 'vue'
import { request } from '../api'
import { emptyPage } from '../journey'
import { money, localTime, type Page } from '../types'
import { ticketStates, type Ticket } from '../coupons'
import PaginationBar from '../components/PaginationBar.vue'
import '../coupons.css'
const state = ref('ALL'),
  list = ref(emptyPage<Ticket>()),
  error = ref(''),
  busy = ref(false)
let generation = 0
async function load(page = 1) {
  const seq = ++generation
  busy.value = true
  error.value = ''
  try {
    const data = await request<Page<Ticket>>(
      '/api/me/coupons?status=' + state.value + '&page=' + page + '&size=12',
    )
    if (seq === generation) list.value = data
  } catch (e) {
    if (seq === generation) error.value = (e as Error).message
  } finally {
    if (seq === generation) busy.value = false
  }
}
function filter(s: string) {
  state.value = s
  void load()
}
onMounted(() => load())
</script>
<template>
  <section class="container page coupon-page">
    <header class="page-heading">
      <div>
        <h1>我的优惠券</h1>
        <p class="muted">在对应房东的首期线上租金账单中选择使用。</p>
      </div>
      <RouterLink to="/orders?kind=leases" class="text-link">查看租赁订单</RouterLink>
    </header>
    <nav aria-label="优惠券状态" class="coupon-actions">
      <button
        v-for="(label, key) in ticketStates"
        :key="key"
        :aria-pressed="state === key"
        :class="{ secondary: state !== key }"
        @click="filter(key)"
      >
        {{ label }}
      </button>
    </nav>
    <p v-if="busy" role="status">正在读取优惠券…</p>
    <p v-else-if="error" class="alert" role="alert">
      {{ error }} <button class="text-button" @click="load()">重新读取</button>
    </p>
    <p v-else-if="!list.items.length" class="empty-state">
      这里还没有{{ state === 'ALL' ? '' : ticketStates[state] }}优惠券。<RouterLink to="/find"
        >去找房</RouterLink
      >
    </p>
    <template v-else
      ><article v-for="u in list.items" :key="u.id" class="panel coupon-card">
        <header>
          <h2>{{ u.name }}</h2>
          <span class="badge">{{ ticketStates[u.status] }}</span>
        </header>
        <p class="coupon-value">
          满 ¥{{ money(u.thresholdFen) }} 减 <b>¥{{ money(u.discountFen) }}</b>
        </p>
        <p>
          适用房东　<strong>{{ u.ownerName }}</strong
          ><br />用券截止　{{ localTime(u.useUntil) }}
        </p>
      </article>
      <PaginationBar v-bind="{ page: list.page, size: list.size, total: list.total }" @change="load"
    /></template>
  </section>
</template>
