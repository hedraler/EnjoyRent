<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref } from 'vue'
import { positiveId } from '../business-notices'
import { useRoute, useRouter } from 'vue-router'
import { hasRole, post, request, user } from '../api'
import { money, localTime, type Page } from '../types'
import { emptyPage, toFen } from '../journey'
import { billCredit, canPayBill, contractState, inclusiveEnd, payRentBill, signContract, type LeaseContract, type RentBill } from '../contracts'
import PaginationBar from '../components/PaginationBar.vue'

const props = withDefaults(defineProps<{ perspective?: 'tenant' | 'owner' }>(), { perspective: 'tenant' })
const route = useRoute(),
  router = useRouter()
const items = ref(emptyPage<LeaseContract>()),
  selected = ref<LeaseContract | null>(null)
const error = ref(''),
  notice = ref(''),
  busy = ref(false),
  demo = ref(false),
  acknowledged = ref(false)
const now = ref(Date.now()),
  timer = setInterval(() => {
    now.value = Date.now()
  }, 1000)
onUnmounted(() => clearInterval(timer))
const bookingId = Number(route.query.bookingId) || null
const billId = positiveId(route.query.bill)
const startDate = ref(new Date(Date.now() + 8 * 3600000).toISOString().slice(0, 10))
const months = ref(12),
  cycle = ref(1),
  monthlyRent = ref('')
const paymentRequests = new Map<number, string>()
const canSign = computed(
  () =>
    selected.value?.status === 'PENDING_SIGNATURE' &&
    selected.value.tenantUserId === user.value?.id &&
    new Date(selected.value.deadline).getTime() > now.value,
)

async function load(page = 1) {
  items.value = await request<Page<LeaseContract>>(
    `/api/contracts?page=${page}&perspective=${props.perspective}`,
  )
}
async function open(id: number) {
  try {
    const prefix = props.perspective === 'owner' ? '/api/owner/workspace' : '/api'
    const item = await request<LeaseContract>(`${prefix}/contracts/${id}`)
    if (props.perspective === 'owner' && item.ownerUserId !== user.value?.id)
      throw new Error('此合同不属于当前房东')
    selected.value = item
    acknowledged.value = false
    if (billId) {
      await nextTick()
      document.getElementById('rent-bill-' + billId)?.focus()
    }
  } catch (e) {
    error.value = (e as Error).message
  }
}
async function act(work: () => Promise<LeaseContract>, message: string) {
  if (busy.value) return
  busy.value = true
  error.value = ''
  notice.value = ''
  try {
    selected.value = await work()
    acknowledged.value = false
    await load(items.value.page)
    notice.value = message
  } catch (e) {
    error.value = (e as Error).message
  } finally {
    busy.value = false
  }
}
async function invite() {
  if (!bookingId) return
  await act(
    () =>
      post<LeaseContract>(`/api/bookings/${bookingId}/contracts`, {
        version: Number(route.query.version) || 0,
        startDate: startDate.value,
        termMonths: months.value,
        paymentCycleMonths: cycle.value,
        monthlyRentFen: toFen(monthlyRent.value),
      }),
    '合同邀请已发送，租客可在线查看并签署。',
  )
  if (selected.value && !error.value) await router.replace({ path: route.path, query: { id: selected.value.id } })
}
function sign() {
  const contract = selected.value
  if (!contract || !acknowledged.value || !canSign.value) return
  return act(
    () => signContract(contract),
    '已使用当前登录用户名签署合同，请继续支付首期租金。',
  )
}
function pay(bill: RentBill) {
  if (bill.periodNo===1 && selected.value) return router.push({path:'/orders',query:{kind:'leases',id:selected.value.id,view:'bill',billId:bill.id}})
  if (!paymentRequests.has(bill.id)) paymentRequests.set(bill.id, crypto.randomUUID())
  return act(
    () => payRentBill(bill.id, paymentRequests.get(bill.id)!),
    bill.periodNo === 1 ? '首期租金已模拟支付，成交已确认。' : '本期租金已模拟支付。',
  )
}
function cancel() {
  const contract = selected.value
  if (!contract) return
  return act(
    () =>
      post<LeaseContract>(`/api/contracts/${contract.id}/cancel`, {
        version: contract.version,
        reason: '当事人取消尚未完成首期付款的合同邀请',
      }),
    '合同邀请已取消。',
  )
}
function credit(bill: RentBill) {
  return selected.value ? billCredit(selected.value, bill) : 0
}
onMounted(async () => {
  try {
    await load()
    demo.value = (await request<{ enabled: boolean }>('/api/wallet/top-up-options')).enabled
    const id = Number(route.query.id) || items.value.items[0]?.id
    if (id && !bookingId) await open(id)
  } catch (e) {
    error.value = (e as Error).message
  }
})
</script>

<template>
  <section class="container page contracts-page">
    <header class="page-heading">
      <div>
        <h1>{{ props.perspective === 'owner' ? '租赁合同' : '合同与租金' }}</h1>
        <p class="muted">{{ props.perspective === 'owner' ? '查看合同签署进度与分期账单。' : '在线查看并签署合同，按约定周期主动支付租金。' }}</p>
      </div>
      <RouterLink :to="props.perspective === 'owner' ? '/owner/bookings' : '/bookings'" class="button secondary">查看看房预约</RouterLink>
    </header>
    <p v-if="error" class="alert" role="alert">{{ error }}</p>
    <p v-if="notice" class="success" role="status">{{ notice }}</p>
    <form v-if="bookingId && hasRole('OWNER')" class="panel form-stack invitation" @submit.prevent="invite">
      <h2>向已到场租客发送合同</h2>
      <p class="muted">发送时将以你的登录用户名确认房东签署，合同内容随即固定保存。</p>
      <div class="term-fields">
        <label>起租日期<input v-model="startDate" type="date" required /></label
        ><label>租期（月）<input v-model.number="months" type="number" min="1" max="36" required /></label
        ><label
          >月租金（元）<input
            v-model="monthlyRent"
            inputmode="decimal"
            placeholder="例如 2000.00"
            required /></label
        ><label
          >付款周期<select v-model.number="cycle">
            <option :value="1">每月付</option>
            <option :value="3">每季度付</option>
            <option :value="6">每半年付</option>
            <option :value="12">每年付</option>
          </select></label
        >
      </div>
      <p class="hint">
        签署和首期付款需在发送后24小时内完成。最后一期按剩余完整月份计费，未退款预约款抵扣首期租金。
      </p>
      <button :disabled="busy">确认条款并发送签约邀请</button>
    </form>
    <div class="contract-layout">
      <aside>
        <h2>我的合同</h2>
        <button
          v-for="contract in items.items"
          :key="contract.id"
          class="contract-choice panel"
          :class="{ chosen: selected?.id === contract.id }"
          @click="open(contract.id)"
        >
          <strong>租赁合同 #{{ contract.id }}</strong
          ><span>{{ contract.ownerUsername }} → {{ contract.tenantUsername }}</span
          ><span>{{ contract.startDate }} 至 {{ inclusiveEnd(contract.endDate) }}</span
          ><span class="badge">{{ contractState(contract.status) }}</span>
        </button>
        <p v-if="!items.items.length" class="empty-state">暂无合同。房东可在已到场预约中发送合同邀请。</p>
        <PaginationBar :page="items.page" :size="items.size" :total="items.total" @change="load" />
      </aside>
      <div v-if="selected" class="contract-detail">
        <section class="panel">
          <div class="page-heading">
            <h2>租赁合同 #{{ selected.id }}</h2>
            <span class="badge">{{ contractState(selected.status) }}</span>
          </div>
          <ol class="contract-stages">
            <li>
              ① 查看并签署合同<span>{{ selected.tenantSignedAt ? '已签署' : '待签署' }}</span>
            </li>
            <li>
              ② 支付首期租金<span>{{ selected.bills[0]?.status === 'PAID' ? '已支付' : '待支付' }}</span>
            </li>
            <li>
              ③ 按期支付租金<span>{{ selected.paymentCycleMonths }}个月一期</span>
            </li>
          </ol>
          <p>月租 ¥{{ money(selected.monthlyRentFen) }} · 共 {{ selected.termMonths }}个月</p>
          <p v-if="['PENDING_SIGNATURE', 'SIGNED'].includes(selected.status)" class="hint">
            签署及首期付款截止：{{ localTime(selected.deadline) }}
          </p>
          <pre class="contract-text">{{ selected.bodyText }}</pre>
          <div class="signature-record">
            <p>
              房东签名：<strong>{{ selected.ownerUsername }}</strong> ·
              {{ localTime(selected.ownerSignedAt) }}
            </p>
            <p>
              租客签名：<strong>{{ selected.tenantSignature ?? '待签署' }}</strong
              ><template v-if="selected.tenantSignedAt"> · {{ localTime(selected.tenantSignedAt) }}</template>
            </p>
          </div>
          <template v-if="canSign"
            ><label class="contract-consent"
              ><input v-model="acknowledged" type="checkbox" />我已查看并同意以上合同条款，使用用户名「{{
                user?.username
              }}」签署。</label
            ><button :disabled="busy || !acknowledged" @click="sign">确认签署合同</button></template
          >
          <button
            v-if="
              ['PENDING_SIGNATURE', 'SIGNED'].includes(selected.status) &&
              [selected.ownerUserId, selected.tenantUserId].includes(user?.id ?? 0)
            "
            class="secondary cancel-contract"
            :disabled="busy"
            @click="cancel"
          >
            取消本次合同邀请
          </button>
        </section>
        <section class="panel">
          <h2>租金账单</h2>
          <p class="muted">账单按合同自动生成，可按顺序提前支付。平台不会自动扣款。</p>
          <p v-if="!demo" class="hint">当前环境未开放模拟租金支付。</p>
          <div class="bill-scroll" role="region" aria-label="租金账单明细" tabindex="0">
            <table class="rent-bills">
              <thead>
                <tr>
                  <th>期次与租赁期间</th>
                  <th>应付租金</th>
                  <th>预约款抵扣</th>
                  <th>优惠券抵扣</th>
                  <th>付款日期</th>
                  <th>状态与操作</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="bill in selected.bills" :id="'rent-bill-' + bill.id" :key="bill.id" :class="{ 'ow-current-bill': bill.id === billId }" :tabindex="bill.id === billId ? -1 : undefined">
                  <td>
                    第{{ bill.periodNo }}期<br /><small
                      >{{ bill.periodStart }} 至 {{ inclusiveEnd(bill.periodEnd) }}</small
                    >
                  </td>
                  <td>¥{{ money(bill.amountFen) }}</td>
                  <td>¥{{ money(credit(bill)) }}</td>
                  <td>¥{{ money(bill.couponDiscountFen ?? 0) }}</td>
                  <td>{{ localTime(bill.dueAt) }}</td>
                  <td>
                    <template v-if="bill.status === 'PAID'"
                      >已支付 ¥{{ money(bill.paidFen) }}<br /><small>{{
                        localTime(bill.paidAt!)
                      }}</small></template
                    ><span v-else-if="bill.status === 'CANCELLED'">已关闭</span
                    ><template v-else
                      ><button
                        v-if="canPayBill(selected, bill, user?.id ?? 0, demo, now)"
                        :disabled="busy"
                        @click="pay(bill)"
                      >
                        {{ bill.periodNo===1 ? '核对首期账单' : '模拟支付 ¥'+money(bill.amountFen - credit(bill)) }}</button
                      ><span v-else>待支付</span></template
                    >
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
        </section>
      </div>
      <p v-else-if="items.items.length" class="empty-state">选择一份合同查看内容及账单。</p>
    </div>
  </section>
</template>

<style scoped>
.contract-layout {
  display: grid;
  grid-template-columns: minmax(230px, 0.75fr) minmax(0, 2.25fr);
  gap: 24px;
  align-items: start;
}
.contract-choice {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 10px;
  width: 100%;
  margin-bottom: 12px;
  text-align: left;
  color: var(--theme-text, #253b30);
  background: var(--theme-surface, white);
}
.contract-choice.chosen {
  border-color: var(--theme-accent, #267551);
  box-shadow: 0 0 0 1px var(--theme-accent, #267551);
}
.contract-detail {
  min-width: 0;
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: 20px;
}
.contract-detail > .panel, .contract-layout > aside {
  min-width: 0;
  overflow-wrap: anywhere;
}
.term-fields {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 16px;
}
.invitation {
  margin-bottom: 24px;
}
.contract-stages {
  display: flex;
  gap: 12px;
  padding: 0;
  list-style: none;
}
.contract-stages li {
  flex: 1;
  background: var(--theme-raised, #f1f6f2);
  padding: 12px;
  border-radius: 6px;
  font-size: 14px;
}
.contract-stages span {
  display: block;
  color: var(--theme-muted, #617367);
  margin-top: 6px;
}
.contract-text {
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  font: inherit;
  font-size: 14px;
  line-height: 1.9;
  background: var(--theme-raised, #fafbf8);
  border: 1px solid var(--theme-border, #dde5dc);
  padding: 22px;
  max-height: 460px;
  overflow-y: auto;
}
.signature-record {
  border-bottom: 1px solid var(--theme-border, #e0e6df);
  margin-bottom: 16px;
}
.contract-consent {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  margin: 16px 0;
}
.contract-consent input {
  width: auto;
  margin-top: 5px;
}
.cancel-contract {
  margin: 12px 0 0 10px;
}
.bill-scroll {
  overflow-x: auto;
}
.rent-bills {
  width: 100%;
  min-width: 630px;
  border-collapse: collapse;
  font-size: 14px;
}
.rent-bills td,
.rent-bills th {
  text-align: left;
  padding: 14px 8px;
  border-bottom: 1px solid var(--theme-border, #e0e6df);
}
.rent-bills small {
  color: var(--theme-muted, #65756b);
}
@media (max-width: 910px) {
  .contracts-page .contract-layout { grid-template-columns: minmax(0, 1fr); gap: 16px; }
  .contract-detail { min-width: 0; }
}
@media (max-width: 540px) {
  .term-fields { grid-template-columns: minmax(0, 1fr); }
  .contract-stages { flex-direction: column; gap: 6px; }
  .contract-text { padding: 12px; }
}
</style>
