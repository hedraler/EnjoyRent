<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { post, user } from '../api'
import { billCredit, canPayBill, contractState, inclusiveEnd, payRentBill, signContract } from '../contracts'
import {
  amount,
  bookingStatus,
  canPayBooking,
  depositDescription,
  firstBill,
  hasTime,
  inboxQuery,
  periodLabel,
  positiveId,
  recordLink,
  timestamp,
  useBusinessLetter,
  type RecordKind,
} from '../business-notices'
import { stateName, type Booking } from '../journey'
import { localTime } from '../types'
import OutlineIcon from '../components/OutlineIcon.vue'
import NoticeProperty from '../components/NoticeProperty.vue'
import NoticeTotal from '../components/NoticeTotal.vue'
import BillCouponChoice from '../components/BillCouponChoice.vue'
import { useBillCoupons } from '../use-bill-coupons'

const route = useRoute(),
  router = useRouter()
const noticeId = computed(() => positiveId(route.params.noticeId)),
  id = computed(() => positiveId(route.params.recordId))
const kind = computed(() => route.params.kind as RecordKind)
const { letter, now, loading, error, reload } = useBusinessLetter(noticeId)
const booking = computed(() => letter.value?.booking),
  contract = computed(() => letter.value?.contract)
const bill = computed(() => contract.value?.bills.find((b) => b.id === id.value))
const intent = computed(() => letter.value?.intent)
const allowed = computed(() => {
  if (!letter.value || booking.value?.tenantUserId !== user.value?.id) return false
  switch (kind.value) {
    case 'booking':
      return booking.value?.id === id.value
    case 'contract':
      return contract.value?.id === id.value
    case 'bill':
      return !!bill.value
    case 'intent':
      return intent.value?.id === id.value
    default:
      return false
  }
})
const back = computed(() => ({
  path: '/service',
  query: { ...inboxQuery(route.query), notice: String(noticeId.value) },
}))
function returnToLetter(event: MouseEvent) {
  if (event.ctrlKey || event.shiftKey || event.metaKey || event.altKey || event.button !== 0) return
  event.preventDefault()
  if (window.history.state?.back === router.resolve(back.value).fullPath) router.back()
  else void router.replace(back.value)
}
const link = (kind: RecordKind, id: number) => recordLink(noticeId.value, { kind, id }, route.query)
const orderLink = computed(() => {
  if (kind.value === 'bill') return { path: '/orders', query: { kind: 'leases', id: contract.value?.id, billId: id.value } }
  const section = { booking: 'bookings', contract: 'leases', intent: 'intents' }[kind.value]
  return { path: '/orders', query: { kind: section, id: id.value } }
})
const mayPayBooking = computed(() => !!letter.value && canPayBooking(letter.value, now.value))
const maySign = computed(
  () => contract.value?.status === 'PENDING_SIGNATURE' && hasTime(contract.value.deadline, now.value),
)
const mayPayBill = computed(
  () =>
    !!contract.value &&
    !!bill.value &&
    canPayBill(contract.value, bill.value, user.value?.id ?? 0, !!letter.value?.paymentsEnabled, now.value),
)
const credit = computed(() => (contract.value && bill.value ? billCredit(contract.value, bill.value) : 0))
const {options,couponId,needsOptions,discount,couponsBusy,couponError,refreshOptions} =
  useBillCoupons(bill,credit,computed(()=>allowed.value && kind.value==='bill' && mayPayBill.value))
const net = computed(() =>
  !bill.value ? 0 : bill.value.status === 'PAID' ? bill.value.paidFen : bill.value.amountFen - credit.value - discount.value,
)
const first = computed(() => contract.value && firstBill(contract.value))
const closedContract = computed(
  () =>
    contract.value &&
    (['CANCELLED', 'EXPIRED', 'DISPUTED'].includes(contract.value.status) ||
      (['SIGNED', 'PENDING_SIGNATURE'].includes(contract.value.status) &&
        !hasTime(contract.value.deadline, now.value))),
)
const firstPending = computed(() => contract.value?.status === 'SIGNED' && !closedContract.value)
const heading = computed(() => {
  if (kind.value === 'booking')
    return mayPayBooking.value
      ? '支付预约款'
      : booking.value?.status === 'PAID'
        ? '查看看房安排'
        : '查看预约记录'
  if (kind.value === 'contract')
    return maySign.value
      ? '签署租赁合同'
      : firstPending.value
        ? '租赁合同已签署'
        : closedContract.value
          ? '合同记录'
          : '租赁合同'
  if (kind.value === 'intent') return '成交意向记录'
  if (bill.value?.status === 'PAID') return '账单已缴清'
  return mayPayBill.value ? (bill.value?.periodNo === 1 ? '支付首期租金' : '缴纳本期租金') : '账单明细'
})
const subject = computed(
  () => ({ booking: '看房预约', contract: '租赁合同', bill: '租金账单', intent: '成交意向' })[kind.value],
)
const intro = computed(() => {
  if (kind.value === 'booking')
    return mayPayBooking.value
      ? '核对这次看房的时间与房源，再确认付款。'
      : booking.value?.status === 'PAID'
        ? '预约款已支付，请按约定时间前往接待地址。'
        : booking.value && bookingStatus(booking.value, now.value)
  if (kind.value === 'contract') {
    if (maySign.value) return '请核对租期、月租与付款约定，确认后以本人姓名签署。'
    if (firstPending.value) return '双方已签署，请在约定时间内支付首期租金。'
    return closedContract.value
      ? '可查看本次合同的条款和已完成的签署记录。'
      : '可查看租期、双方签署记录及分期账单。'
  }
  if (kind.value === 'intent') return '查看本次成交意向的确认与处理进度。'
  return bill.value?.status === 'PAID'
    ? '这笔租金已缴清，可核对实付金额与付款时间。'
    : '请核对本期账单与实付金额。'
})
const blockedBill = computed(() => {
  const c = contract.value,
    b = bill.value
  if (!c || !b || mayPayBill.value || b.status === 'PAID') return ''
  if (closedContract.value || b.status !== 'PENDING') return '当前合同或账单状态无法付款。'
  if (c.status === 'PENDING_SIGNATURE') return '请先完成合同签署。'
  if (c.bills.some((prev) => prev.periodNo < b.periodNo && prev.status !== 'PAID'))
    return '请先在合同中支付前一期账单。'
  return letter.value?.paymentsEnabled ? '账单尚未进入可付款阶段。' : '当前环境未开放模拟支付。'
})
const consent = ref(false),
  busy = ref(false),
  outcome = ref(''),
  actionError = ref('')
const code = ref<{ code: string; expiresAt: string } | null>(null)
const validCode = computed(() => (code.value && hasTime(code.value.expiresAt, now.value) ? code.value : null))
const requests = new Map<number, string>()
watch(
  () => [contract.value?.id, contract.value?.bodySha256, contract.value?.version].join('/'),
  () => {
    consent.value = false
  },
)
watch(
  () => booking.value?.status,
  (status) => {
    if (status !== 'PAID') code.value = null
  },
)
const kindNames: Record<string, string> = {
  PAY: '支付预约款',
  REFUND: '全额退款',
  RENT_CREDIT: '抵扣首期租金',
  COMPENSATE: '转付房东',
}
async function act(action: 'booking' | 'sign' | 'bill' | 'code') {
  const current = letter.value
  if (!current || !allowed.value || busy.value) return
  const c = contract.value,
    b = bill.value
  busy.value = true
  actionError.value = ''
  outcome.value = ''
  try {
    if (action === 'booking' && kind.value === 'booking' && canPayBooking(current, Date.now())) {
      current.booking = await post<Booking>(`/api/demo/bookings/${current.booking.id}/pay`, {})
      outcome.value = '预约款已模拟支付。'
    } else if (action === 'code' && kind.value === 'booking' && current.booking.status === 'PAID') {
      code.value = await post(`/api/bookings/${current.booking.id}/arrival-code`, {})
      outcome.value = '到场码已生成。'
    } else if (action === 'sign' && kind.value === 'contract' && c && consent.value && maySign.value) {
      current.contract = await signContract(c)
      consent.value = false
      outcome.value = '合同已签署，请继续支付首期租金。'
    } else if (
      action === 'bill' &&
      kind.value === 'bill' &&
      c &&
      b &&
      !couponsBusy.value && !couponError.value &&
      canPayBill(c, b, user.value?.id ?? 0, current.paymentsEnabled, Date.now())
    ) {
      if (!requests.has(b.id)) requests.set(b.id, crypto.randomUUID())
      current.contract = await payRentBill(b.id, requests.get(b.id)!, credit.value > 0, couponId.value || undefined, net.value)
      outcome.value = '本期租金已模拟支付。'
    }
  } catch (e) {
    actionError.value = (e as Error).message
    if(action==='bill') refreshOptions.value++
  } finally {
    await reload()
    busy.value = false
  }
}
onMounted(() => {
  document.getElementById('main')?.scrollTo(0, 0)
})
</script>
<template>
  <section class="bn-ui bn-page">
    <nav class="bn-crumb">
      <a class="bn-back" :href="router.resolve(back).href" @click="returnToLetter"
        ><OutlineIcon name="back" :size="16" />返回通知详情</a
      ><span>/</span>{{ subject }}
    </nav>
    <template v-if="letter && allowed && booking">
      <header class="bn-record-head">
        <div>
          <h1>{{ heading }}</h1>
          <p>{{ intro }}</p>
        </div>
        <div class="bn-folio">
          <span>{{ subject }}编号</span><strong>#{{ id }}</strong>
          <RouterLink :to="orderLink">在我的订单中查看</RouterLink>
        </div>
      </header>
      <p v-if="actionError" class="alert" role="alert">{{ actionError }}</p>
      <p v-if="outcome" class="bn-outcome" role="status">
        <OutlineIcon name="check" :size="16" />{{ outcome }}
      </p>
      <div class="bn-layout">
        <div>
          <NoticeProperty :home="letter.home" :layout="kind === 'booking' ? 'wide' : 'compact'" />
          <section v-if="kind === 'booking'" class="bn-section">
            <h2>看房安排</h2>
            <dl class="bn-fields">
              <div>
                <dt>到访时间</dt>
                <dd>{{ localTime(booking.startsAt) }}</dd>
              </div>
              <div>
                <dt>接待人</dt>
                <dd>{{ letter.home.owner }}</dd>
              </div>
              <div v-if="booking.address">
                <dt>接待地址</dt>
                <dd>{{ booking.address }}</dd>
              </div>
              <div v-if="booking.reviewReason">
                <dt>处理说明</dt>
                <dd>{{ booking.reviewReason }}</dd>
              </div>
            </dl>
          </section>
          <template v-else-if="kind === 'contract' && contract"
            ><section class="bn-section">
              <h2>合同正文</h2>
              <p class="bn-contract-body">{{ contract.bodyText }}</p>
            </section>
            <details v-if="contract.bills.length" class="bn-schedule">
              <summary>
                分期账单
                <small>共 {{ contract.bills.length }} 期 <OutlineIcon name="chevron" :size="16" /></small>
              </summary>
              <table>
                <thead>
                  <tr>
                    <th>期数</th>
                    <th>账期</th>
                    <th>应收租金</th>
                    <th>状态</th>
                  </tr>
                </thead>
                <tbody>
                  <tr v-for="entry in contract.bills" :key="entry.id">
                    <th>{{ periodLabel(entry) }}</th>
                    <td>{{ entry.periodStart }} 至 {{ inclusiveEnd(entry.periodEnd) }}</td>
                    <td>{{ amount(entry.amountFen) }}</td>
                    <td>
                      <RouterLink
                        replace
                        :to="link('bill', entry.id)"
                        :aria-label="`查看${periodLabel(entry)}账单${entry.id}`"
                        >{{
                          entry.status === 'PAID'
                            ? '已缴清'
                            : entry.status === 'PENDING'
                              ? '待缴纳'
                              : '已关闭'
                        }}
                        ›</RouterLink
                      >
                    </td>
                  </tr>
                </tbody>
              </table>
            </details></template
          >
          <section v-else-if="kind === 'bill' && bill && contract" class="bn-section">
            <h2>
              账单明细 <small>{{ periodLabel(bill) }}</small>
            </h2>
            <p class="bn-period">{{ bill.periodStart }} — {{ inclusiveEnd(bill.periodEnd) }}</p>
            <dl class="bn-fields">
              <div>
                <dt>本期租金</dt>
                <dd>{{ amount(bill.amountFen) }}</dd>
              </div>
              <div v-if="credit || bill.periodNo===1">
                <dt>预约款抵扣</dt>
                <dd class="bn-credit">{{ credit ? '−' : '' }}{{ amount(credit) }}</dd>
              </div>
              <div v-if="bill.periodNo===1"><dt>优惠券抵扣</dt><dd class="bn-credit">{{ discount ? '−' : '' }}{{ amount(discount) }}</dd></div>
              <div>
                <dt>{{ bill.status === 'PAID' ? '本期实付' : '实际应付' }}</dt>
                <dd>{{ amount(net) }}</dd>
              </div>
            </dl>
            <p v-if="credit" class="bn-credit-note">
              预约 #{{ contract.bookingId }} 的 {{ amount(credit) }} 预约款{{
                bill.status === 'PAID' ? '已抵扣' : '可抵扣'
              }}首期租金。
            </p>
          </section>
          <section v-else-if="intent" class="bn-section">
            <h2>意向进度</h2>
            <dl class="bn-fields">
              <div>
                <dt>房东确认</dt>
                <dd>{{ intent.ownerConfirmed ? '已确认' : '待确认' }}</dd>
              </div>
              <div>
                <dt>租客确认</dt>
                <dd>{{ intent.tenantConfirmed ? '已确认' : '待确认' }}</dd>
              </div>
              <div>
                <dt>关联预约</dt>
                <dd>#{{ booking.id }}</dd>
              </div>
            </dl>
          </section>
        </div>
        <aside class="bn-panel" :aria-busy="busy">
          <template v-if="kind === 'booking'">
            <h2>
              <OutlineIcon :name="booking.status === 'PAID' ? 'calendar' : 'bill'" :size="18" />{{
                mayPayBooking ? '付款确认' : booking.status === 'PAID' ? '到场核验' : '预约款记录'
              }}
            </h2>
            <template v-if="mayPayBooking"
              ><NoticeTotal label="本次应付" :fen="letter.depositFen" />
              <dl class="bn-fields">
                <div>
                  <dt>款项</dt>
                  <dd>看房预约款</dd>
                </div>
                <div>
                  <dt>付款截止</dt>
                  <dd>{{ timestamp(booking.paymentDeadline!) }}</dd>
                </div>
              </dl>
              <button class="bn-primary" :disabled="busy" @click="act('booking')">
                确认模拟支付 {{ amount(letter.depositFen) }}<OutlineIcon name="arrow" :size="16" />
              </button>
              <p>付款后可查看接待地址，到场时可出示核验码。</p></template
            >
            <template v-else-if="booking.status === 'PAID'"
              ><p class="bn-panel-intro">到达接待地址后，向房东出示一次性到场码。</p>
              <dl class="bn-fields">
                <div>
                  <dt>预约款已付</dt>
                  <dd>{{ amount(letter.depositFen) }}</dd>
                </div>
                <div v-if="letter.deposits.find((d) => d.kind === 'PAY')">
                  <dt>支付时间</dt>
                  <dd>{{ timestamp(letter.deposits.find((d) => d.kind === 'PAY')!.createdAt) }}</dd>
                </div>
              </dl>
              <div v-if="validCode" class="bn-code" role="status">
                <span>本次到场码</span><code>{{ validCode.code }}</code
                ><small>有效至 {{ timestamp(validCode.expiresAt) }}</small>
              </div>
              <button v-else class="bn-primary" :disabled="busy" @click="act('code')">
                出示到场码<OutlineIcon name="arrow" :size="16" />
              </button>
              <p>到场码有效期为 10 分钟，供接待房东核验一次。</p></template
            >
            <template v-else
              ><p class="bn-panel-intro">{{ depositDescription(booking.paymentStatus) }}</p>
              <dl class="bn-fields">
                <div>
                  <dt>预约状态</dt>
                  <dd>{{ bookingStatus(booking, now) }}</dd>
                </div>
                <div v-for="entry in letter.deposits" :key="entry.id">
                  <dt>{{ kindNames[entry.kind] ?? entry.kind }}</dt>
                  <dd>
                    {{ amount(entry.amountFen) }}<small>{{ timestamp(entry.createdAt) }}</small>
                  </dd>
                </div>
              </dl>
              <p
                v-if="
                  booking.status === 'ACCEPTED' &&
                  !letter.paymentsEnabled &&
                  hasTime(booking.paymentDeadline, now)
                "
              >
                当前环境未开放模拟支付。
              </p></template
            >
          </template>
          <template v-else-if="kind === 'contract' && contract"
            ><h2><OutlineIcon name="file" :size="18" />签署记录</h2>
            <ol class="bn-signatures">
              <li
                v-for="entry in [
                  { name: '房东签署', who: contract.ownerUsername, at: contract.ownerSignedAt },
                  { name: '租客签署', who: contract.tenantSignature, at: contract.tenantSignedAt },
                  { name: '首期租金', who: '已缴清', at: first?.paidAt },
                ]"
                :key="entry.name"
                :class="{ done: entry.at }"
              >
                <i><OutlineIcon v-if="entry.at" name="check" :size="12" /></i>
                <div>
                  <strong>{{ entry.name }}</strong
                  ><small>{{
                    entry.at ? `${entry.who} · ${timestamp(entry.at)}` : closedContract ? '已关闭' : '待完成'
                  }}</small>
                </div>
              </li>
            </ol>
            <template v-if="maySign"
              ><label class="bn-consent"
                ><input v-model="consent" type="checkbox" />我已阅读合同全文，同意以「{{
                  contract.tenantUsername
                }}」签署。</label
              >
              <button class="bn-primary" :disabled="busy || !consent" @click="act('sign')">
                确认签署合同<OutlineIcon name="arrow" :size="16" />
              </button>
              <p>签署及首期付款截止 {{ timestamp(contract.deadline) }}。</p></template
            >
            <RouterLink
              v-else-if="first"
              replace
              :class="firstPending && letter.paymentsEnabled ? 'bn-primary' : 'bn-secondary'"
              :to="link('bill', first.id)"
            >
              {{ firstPending && letter.paymentsEnabled ? '去支付首期租金' : '查看首期账单'
              }}<OutlineIcon name="arrow" :size="16"
            /></RouterLink>
            <p v-if="closedContract">
              {{
                ['PENDING_SIGNATURE', 'SIGNED'].includes(contract.status)
                  ? '邀请已到期'
                  : contractState(contract.status)
              }}
            </p>
          </template>
          <template v-else-if="kind === 'bill' && bill && contract"
            ><h2>
              <OutlineIcon name="bill" :size="18" />{{ bill.status === 'PAID' ? '付款记录' : '付款确认' }}
            </h2>
            <NoticeTotal :label="bill.status === 'PAID' ? '本次实付' : '本次应付'" :fen="net" />
            <dl class="bn-fields">
              <div>
                <dt>关联合同</dt>
                <dd>#{{ contract.id }}</dd>
              </div>
              <div>
                <dt>账单期数</dt>
                <dd>{{ periodLabel(bill) }} / 共 {{ contract.bills.length }} 期</dd>
              </div>
              <div>
                <dt>{{ bill.paidAt ? '支付时间' : bill.periodNo === 1 ? '付款截止' : '应付日期' }}</dt>
                <dd>{{ timestamp(bill.paidAt ?? bill.dueAt) }}</dd>
              </div>
            </dl>
            <BillCouponChoice v-if="needsOptions" :options="options" :coupon-id="couponId" :busy="busy" :loading="couponsBusy"
              :error="couponError" @choose="couponId=$event" @reload="refreshOptions++" />
            <template v-if="mayPayBill"
              ><button class="bn-primary" :disabled="busy || couponsBusy || !!couponError" @click="act('bill')">
                确认模拟支付 {{ amount(net) }}<OutlineIcon name="arrow" :size="16" />
              </button>
              <p>
                {{
                  bill.periodNo === 1
                    ? '首期付款完成后，租赁合同生效。'
                    : '付款将计入这张账单，并更新本期缴费记录。'
                }}
              </p></template
            >
            <template v-else
              ><p v-if="blockedBill">{{ blockedBill }}</p>
              <RouterLink replace class="bn-secondary" :to="link('contract', contract.id)"
                >{{ maySign ? '查看并签署合同' : '查看租赁合同'
                }}<OutlineIcon name="arrow" :size="16" /></RouterLink
            ></template>
          </template>
          <template v-else-if="intent"
            ><h2><OutlineIcon name="file" :size="18" />意向记录</h2>
            <p class="bn-panel-intro">{{ stateName(intent.status) }}</p>
            <p>意向截止 {{ localTime(intent.deadline) }}</p>
            <RouterLink
              v-if="['DRAFT', 'REVIEW'].includes(intent.status)"
              class="bn-secondary"
              :to="{ path: '/orders', query: { kind: 'intents', id: String(intent.id) } }"
              >查看意向办理记录<OutlineIcon name="arrow" :size="16" /></RouterLink
          ></template>
        </aside>
      </div>
    </template>
    <div v-else class="bn-empty" role="status">
      <h1>{{ loading ? '正在读取业务记录…' : '业务记录暂不可用' }}</h1>
      <p v-if="error">{{ error }}</p>
      <button v-if="error" class="bn-secondary" @click="reload()">重新读取</button>
    </div>
  </section>
</template>
