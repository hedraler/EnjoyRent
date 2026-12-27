<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { request } from '../api'
import { useRoute, useRouter } from 'vue-router'
import { localTime, money, type Page } from '../types'
import { countdown, ticketStates, type Ticket } from '../coupons'
import { useAccountPage } from '../use-account-page'
import AccountSection from '../components/AccountSection.vue'
import AccountDialog from '../components/AccountDialog.vue'
import TicketFace from '../components/TicketFace.vue'
import OutlineIcon from '../components/OutlineIcon.vue'
import PaginationBar from '../components/PaginationBar.vue'

const route = useRoute(), router = useRouter()
const state = computed(() => Object.hasOwn(ticketStates, String(route.query.status)) ? String(route.query.status) : 'ALL')
const { busy, error, data, load, move } = useAccountPage<Ticket, Page<Ticket> & { serverTime: string }>(
  () => '/api/me/coupons?status=' + state.value,
)
const selected = ref<Ticket>()
interface EligibleBill { contractId: number; billId: number; amountFen: number; actualDiscountFen: number; payableFen: number }
const applying = ref<Ticket>()
const matches = ref<Page<EligibleBill>>()
const searching = ref(false)
const failed = ref('')
let sequence = 0
function dismiss() {
  sequence++
  applying.value = matches.value = undefined
  failed.value = ''
}
async function findBills(t: Ticket, page = 1) {
  selected.value = undefined
  dismiss()
  const current = sequence
  applying.value = t
  searching.value = true
  try {
    const result = await request<Page<EligibleBill>>('/api/me/coupons/' + t.id + '/bills?page=' + page)
    if (current === sequence) matches.value = result
  } catch (cause) {
    if (current === sequence) failed.value = (cause as Error).message
  } finally {
    if (current === sequence) searching.value = false
  }
}
const now = ref(Date.now())
let offset = 0
watch(data, list => {
  dismiss()
  selected.value = undefined
  if (list) {
    offset = Date.parse(list.serverTime) - Date.now()
    now.value = Date.now() + offset
  }
}, { flush: 'sync' })
const clock = setInterval(() => {
  now.value = Date.now() + offset
  if (data.value?.items.some(t => t.status === 'AVAILABLE' && Date.parse(t.useUntil) <= now.value)) void load()
}, 1000)
onBeforeUnmount(() => clearInterval(clock))
function filter(status: string) {
  void router.replace({ query: { status: status === 'ALL' ? undefined : status } })
}
function expires(ticket: Ticket) {
  if (ticket.status === 'USED' && ticket.usedAt) return '已于 ' + localTime(ticket.usedAt) + ' 使用'
  const left = Date.parse(ticket.useUntil) - now.value
  if (ticket.status === 'AVAILABLE' && left > 0 && left <= 86400000) return '即将到期 · 剩余 ' + countdown(left)
  return localTime(ticket.useUntil) + (ticket.status === 'EXPIRED' ? ' 已过期' : ' 前使用')
}
function order(ticket: Ticket) {
  return { path: '/orders', query: ticket.billId
    ? { kind: 'leases', id: ticket.contractId, view: 'bill', billId: ticket.billId }
    : { kind: 'leases' } }
}
</script>

<template>
  <AccountSection title="我的优惠券" caption="用于发行房东的首期租金">
    <template #action><button class="text-button ticket-reload" :disabled="busy" @click="load">刷新</button></template>
    <nav aria-label="优惠券状态" class="account-filters">
      <button v-for="(label, key) in ticketStates" :key="key" :aria-pressed="state === key" @click="filter(String(key))">{{ label }}</button>
    </nav>
    <div v-if="error" role="alert" class="account-blank">
      <h2>暂时无法读取券包</h2><p>{{ error }}</p><button @click="load">重新加载</button>
    </div>
    <p v-else-if="busy" class="empty-state" role="status">正在读取优惠券…</p>
    <div v-else-if="!data?.items.length" class="account-blank">
      <OutlineIcon name="ticket" :size="42" />
      <h2>{{ state === 'ALL' ? '还没有优惠券' : '暂无' + ticketStates[state] + '的优惠券' }}</h2>
      <p>首页的限时活动可以领取首租优惠。</p>
      <RouterLink class="button" to="/">去首页看看</RouterLink>
    </div>
    <template v-else>
      <p class="ticket-caption">共 {{ data.total }} 张 · 可用券尚未核销且在有效期内，每笔账单的适用条件以选券时的核验结果为准。</p>
      <div class="ticket-grid">
        <article v-for="t in data.items" :key="t.id" class="ticket-card" :data-ticket="t.id">
          <TicketFace :ticket="t" :muted="t.status !== 'AVAILABLE'" />
          <div class="ticket-copy">
            <header><h2>{{ t.name }}</h2><span>{{ ticketStates[t.status] }}</span></header>
            <p>房东 {{ t.ownerName }} · 首期租金</p>
            <p :class="{ expiring: expires(t).startsWith('即将') }">{{ expires(t) }}</p>
            <div>
              <button class="text-button" @click="selected = t">查看规则</button>
              <RouterLink v-if="t.billId" :to="order(t)">查看账单 #{{ t.billId }}</RouterLink>
              <button v-else-if="t.status === 'AVAILABLE'" class="text-button" @click="findBills(t)">查看适用订单</button>
            </div>
          </div>
        </article>
      </div>
      <PaginationBar :page="data.page" :size="data.size" :total="data.total" @change="move" />
    </template>
    <AccountDialog v-if="selected" title="使用规则" @close="selected = undefined">
      <section class="ticket-rules">
        <h3>{{ selected.name }} · {{ ticketStates[selected.status] }}</h3>
        <p>券号 #{{ selected.id }} · 房东 {{ selected.ownerName }}</p>
        <p>适用于该房东名下房源的首期线上租金。原账单满 ¥{{ money(selected.thresholdFen) }}，最多减 ¥{{ money(selected.discountFen) }}。</p>
        <p>先抵预约款，再用一张券。优惠以剩余应付额为限，抵清后不耗券。提前停止发放不影响已领券。</p>
        <p>请在 {{ localTime(selected.useUntil) }} 前使用（北京时间）。</p>
        <RouterLink v-if="selected.billId" class="button" :to="order(selected)">查看已付账单</RouterLink>
        <button v-else-if="selected.status === 'AVAILABLE'" @click="findBills(selected)">查看适用订单</button>
      </section>
    </AccountDialog>
    <AccountDialog v-if="applying" title="适用订单" @close="dismiss">
      <div class="ticket-rules">
        <h3>{{ applying.name }} · 券 #{{ applying.id }}</h3>
        <p v-if="searching" role="status">正在核对首期账单…</p>
        <p v-else-if="failed" role="alert">{{ failed }} <button @click="findBills(applying)">重试</button></p>
        <template v-else-if="matches?.items.length">
          <p>选中账单后，请在优惠券栏选择这张券并核对实付。</p>
          <RouterLink v-for="row in matches.items" :key="row.billId" class="applicable-bill"
            :to="{ path: '/orders', query: { kind: 'leases', id: row.contractId, billId: row.billId, view: 'schedule' } }">
            <strong>合同 #{{ row.contractId }} · 首期账单 #{{ row.billId }}</strong>
            <span>抵 ¥{{ money(row.actualDiscountFen) }}，预计实付 ¥{{ money(row.payableFen) }}</span>
          </RouterLink>
          <PaginationBar :page="matches.page" :size="matches.size" :total="matches.total" @change="findBills(applying, $event)" />
        </template>
        <template v-else>
          <p>暂无可以使用这张券的待付首期账单。请确认发行房东、金额门槛和签约状态。</p>
          <RouterLink class="button" to="/orders?kind=leases">查看租赁订单</RouterLink>
        </template>
      </div>
    </AccountDialog>
  </AccountSection>
</template>

<style scoped>
.ticket-reload { margin-left:auto; color:var(--green); min-height:42px; }
.ticket-caption,.ticket-copy p { color:var(--theme-muted,#5e6c63); font-size:14px; line-height:1.6; }
.ticket-grid { display:grid; grid-template-columns:repeat(auto-fit,minmax(min(420px,100%),1fr)); gap:18px; margin:16px 0 26px; }
.ticket-card { display:grid; grid-template-columns:30% 1fr; background:var(--theme-surface,#fff); border:1px solid var(--line); border-radius:16px; overflow:hidden; min-width:0; }
.ticket-copy { padding:18px 18px 10px; min-width:0; overflow-wrap:anywhere; }
.ticket-copy header { display:flex; justify-content:space-between; gap:6px; align-items:flex-start; }
.ticket-copy h2 { margin:0 0 7px; font-size:18px; line-height:1.45; }
.ticket-copy header span { color:var(--green); white-space:nowrap; font-size:13px; line-height:25px; }
.ticket-copy p { margin:2px 0; }
.ticket-copy p.expiring { color:var(--theme-warning,#a83f19); font-weight:600; font-variant-numeric:tabular-nums; }
.ticket-copy > div { display:flex; flex-wrap:wrap; align-items:center; justify-content:space-between; margin-top:6px; }
.ticket-copy :is(a,button) { padding:0; min-height:44px; font-size:14px; display:inline-flex; align-items:center; color:var(--green); }
.ticket-copy a { font-weight:650; }
.ticket-rules { line-height:1.7; overflow-wrap:anywhere; }
.applicable-bill { display:grid; padding:14px 0; color:var(--green); border-top:1px solid var(--line); }
.ticket-rules h3 { margin:0; }
@media(max-width:680px) {
  .ticket-grid { gap:12px; }
  .ticket-caption,.ticket-copy p { font-size:13px; }
  .ticket-copy { padding:12px 12px 6px; }
  .ticket-copy h2 { font-size:16px; }
  .ticket-copy :is(a,button) { font-size:13px; }
  .ticket-reload { padding-inline:6px; order:1; }
  :deep(.account-heading) { gap:2px 8px; align-items:center; }
  :deep(.account-heading > span) { order:2; width:100%; }
}
</style>
