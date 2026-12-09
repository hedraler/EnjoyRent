<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { request, user } from '../../api'
import { positiveId } from '../../business-notices'
import {
  billCredit,
  canPayBill,
  payRentBill,
  signContract,
  type LeaseContract,
  type RentBill,
} from '../../contracts'
import { emptyPage, type Intent } from '../../journey'
import type { Page } from '../../types'
import { useBillCoupons } from '../../use-bill-coupons'
import LeaseSchedule from './LeaseSchedule.vue'
import LeaseFlow from './LeaseFlow.vue'
import './orders-leases.css'

const route = useRoute(),
  router = useRouter()
const items = ref(emptyPage<LeaseContract>())
const selected = ref<LeaseContract | null>(null)
const loading = ref(true),
  busy = ref(false),
  demo = ref(false)
const message = ref(''),
  error = ref('')
const now = ref(Date.now())
let generation = 0
const requestIds = new Map<number, string>()
const clock = setInterval(() => {
  now.value = Date.now()
}, 1000)
onUnmounted(() => {
  ++generation
  clearInterval(clock)
})

const contractId = computed(() => positiveId(route.query.id ?? route.query.contractId))
const leaseId = computed(() => positiveId(route.query.leaseId))
const billId = computed(() => positiveId(route.query.billId ?? route.query.bill))
const listPage = computed(() => positiveId(route.query.page) || 1)
const mode = computed(() => {
  if (route.query.view === 'sign') return 'sign'
  if (route.query.view === 'bill' || (billId.value && route.query.view !== 'schedule')) return 'bill'
  return 'schedule'
})
const bill = computed(() => {
  const rows = selected.value?.bills || []
  if (billId.value) return rows.find((row) => row.id === billId.value) || null
  return rows.find((row) => row.status === 'PENDING') || rows.at(-1) || null
})
const credit = computed(() => (selected.value && bill.value ? billCredit(selected.value, bill.value) : 0))
const {options,couponId,couponsBusy,couponError,refreshOptions,needsOptions,discount} = useBillCoupons(bill,credit,
  computed(() => mode.value==='bill' && selected.value?.status==='SIGNED' && selected.value.tenantUserId===user.value?.id))
const payable = computed(() =>
  bill.value?.status === 'PAID' ? bill.value.paidFen : (bill.value?.amountFen ?? 0) - credit.value - discount.value,
)
const canSign = computed(
  () =>
    selected.value?.status === 'PENDING_SIGNATURE' &&
    selected.value.tenantUserId === user.value?.id &&
    new Date(selected.value.deadline).getTime() > now.value,
)
const canPay = computed(
  () =>
    !!selected.value &&
    !!bill.value &&
    canPayBill(selected.value, bill.value, user.value?.id ?? 0, demo.value, now.value),
)
const paymentNote = computed(() => {
  const c = selected.value,
    b = bill.value
  if (!c || !b || b.status === 'PAID') return ''
  if (b.status === 'CANCELLED') return '本期账单已关闭。'
  if (c.status === 'DISPUTED') return '争议处理中，账单暂不可支付。'
  if (
    b.periodNo === 1 &&
    ['PENDING_SIGNATURE', 'SIGNED'].includes(c.status) &&
    new Date(c.deadline).getTime() <= now.value
  )
    return '签署及首付期限已过。'
  if (!c.tenantSignedAt) return '请先查看并签署合同。'
  if (c.bills.some((row) => row.periodNo < b.periodNo && row.status !== 'PAID')) return '请先支付前一期账单。'
  if (!demo.value) return '当前环境未开放模拟租金支付。'
  return ''
})

async function load() {
  const current = ++generation
  const tenant = user.value?.id
  const requestedContract = contractId.value,
    requestedLease = leaseId.value,
    requestedBill = billId.value
  loading.value = true
  selected.value = null
  error.value = ''
  try {
    const list = await request<Page<LeaseContract>>(
      '/api/contracts?perspective=tenant&page=' + listPage.value,
    )
    if (current !== generation) return
    items.value = list
    let id = requestedContract
    if (!id && requestedLease) {
      const lease = await request<Intent>('/api/intents/' + requestedLease)
      if (lease.tenantUserId !== tenant || !lease.contractId)
        throw new Error('该成交意向没有属于当前租客的线上合同。')
      id = lease.contractId
    }
    let c: LeaseContract | undefined
    if (id)
      c = list.items.find((row) => row.id === id) ?? (await request<LeaseContract>('/api/contracts/' + id))
    else if (requestedBill)
      c = await request<LeaseContract>('/api/me/rent-bills/' + requestedBill + '/contract')
    else c = list.items[0]
    if (c && c.tenantUserId !== tenant) throw new Error('该合同不属于当前租客。')
    if (requestedBill && !c?.bills.some((row) => row.id === requestedBill))
      throw new Error('所选账单不属于此合同。')
    if (current === generation) selected.value = c || null
  } catch (e) {
    if (current === generation) error.value = (e as Error).message
  } finally {
    if (current === generation) loading.value = false
  }
}
watch(
  [contractId, leaseId, listPage, () => (!contractId.value ? billId.value : 0), () => user.value?.id],
  () => {
    message.value = ''
    void load()
  },
  { immediate: true },
)
onMounted(async () => {
  try {
    demo.value = (await request<{ enabled: boolean }>('/api/wallet/top-up-options')).enabled
  } catch (e) {
    error.value = (e as Error).message
  }
})
function navigate(id: number, view: 'schedule' | 'sign' | 'bill', rowId?: number, page = listPage.value) {
  return router.push({
    path: '/orders',
    query: {
      kind: 'leases',
      id: String(id),
      view,
      billId: rowId ? String(rowId) : undefined,
      page: page > 1 ? String(page) : undefined,
    },
  })
}
function gotoPage(page: number) {
  void router.push({ path: '/orders', query: { kind: 'leases', page: String(page) } })
}
function changeView(view: 'schedule' | 'sign' | 'bill') {
  if (selected.value) void navigate(selected.value.id, view, bill.value?.id)
}
async function confirm(action: 'sign' | 'pay') {
  const c = selected.value,
    b = bill.value
  if (!c || busy.value || (action === 'sign' ? !canSign.value : !canPay.value || !b)) return
  const current = generation
  busy.value = true
  error.value = ''
  message.value = ''
  try {
    let updated: LeaseContract
    if (action === 'sign') updated = await signContract(c)
    else {
      const id = b!.id
      const key = requestIds.get(id) || crypto.randomUUID()
      requestIds.set(id, key)
      if(couponsBusy.value || couponError.value) return
      updated = await payRentBill(id, key, credit.value > 0, couponId.value || undefined, payable.value)
    }
    if (current !== generation || updated.tenantUserId !== user.value?.id) return
    selected.value = updated
    items.value.items = items.value.items.map((row) => (row.id === c.id ? updated : row))
    await navigate(updated.id, 'schedule', b?.id)
    if (selected.value?.id === c.id)
      message.value = action === 'sign' ? '合同已签署。' : '本期租金已模拟支付。'
  } catch (e) {
    if (current === generation) {
      const feedback = (e as Error).message
      await load()
      if (selected.value?.id === c.id) error.value = feedback
    }
  } finally {
    busy.value = false
  }
}
</script>
<template>
  <section class="ol-leases" aria-label="租赁订单">
    <p v-if="error" class="alert" role="alert">
      {{ error }} <button class="ol-link" @click="load">重新读取</button>
    </p>
    <p v-if="message" class="success" role="status">{{ message }}</p>
    <p v-if="loading" class="ol-empty" role="status">正在读取租赁订单…</p>
    <template v-else-if="selected">
      <p v-if="billId && !bill" class="alert" role="alert">
        所选账单不属于此合同。
        <button class="ol-link" @click="navigate(selected.id, 'schedule')">返回租赁订单</button>
      </p>
      <LeaseSchedule
        v-else-if="mode === 'schedule'"
        :contract="selected"
        :bill="bill"
        :credit="credit"
        :payable="payable"
        :list="items"
        :can-sign="canSign"
        :can-pay="canPay"
        :payment-note="paymentNote"
        @inspect="changeView('sign')"
        @open-bill="changeView('bill')"
        @select="navigate(selected.id, 'schedule', $event.id)"
        @switch-contract="navigate($event, 'schedule')"
        @page="gotoPage"
      />
      <LeaseFlow
        v-else
        :mode="mode"
        :contract="selected"
        :bill="bill"
        :credit="credit"
        :payable="payable"
        :can-sign="canSign"
        :can-pay="canPay"
        :payment-note="paymentNote"
        :busy="busy"
        :options="options"
        :coupon-id="couponId"
        :discount="discount"
        :needs-options="needsOptions"
        :coupons-busy="couponsBusy"
        :coupon-error="couponError"
        @choose="couponId=$event"
        @reload-coupons="refreshOptions++"
        @back="changeView('schedule')"
        @sign="confirm('sign')"
        @pay="confirm('pay')"
      />
    </template>
    <p v-else-if="!error" class="ol-empty">暂无租赁订单。房东发送签约邀请后，可以在这里查看合同与账单。</p>
  </section>
</template>
