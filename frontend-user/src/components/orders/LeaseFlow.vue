<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import type { LeaseContract, RentBill } from '../../contracts'
import { user } from '../../api'
import { localTime } from '../../types'
import type { Ticket } from '../../coupons'
import BillCouponChoice from '../BillCouponChoice.vue'
import OutlineIcon from '../OutlineIcon.vue'
import OwnerHomePhoto from '../OwnerHomePhoto.vue'
import {
  amount,
  billState,
  dotted,
  homeTitle,
  periodLabel,
  range,
  shanghaiTime,
  shortTime,
} from './lease-display'

const props = defineProps<{
  mode: 'sign' | 'bill'
  contract: LeaseContract
  bill: RentBill | null
  credit: number
  payable: number
  canSign: boolean
  canPay: boolean
  paymentNote: string
  busy: boolean
  options: Ticket[]
  couponId: number
  discount: number
  needsOptions: boolean
  couponsBusy: boolean
  couponError: string
}>()
defineEmits<{ back: []; sign: []; pay: []; choose:[id:number]; reloadCoupons:[] }>()
const consent = ref(false)
watch(
  () => [props.contract.id, props.contract.bodySha256, props.mode],
  () => {
    consent.value = false
  },
)
const deadline = computed(() =>
  props.mode === 'sign' ? props.contract.deadline : props.bill?.dueAt || props.contract.deadline,
)
const stamp = (options: Intl.DateTimeFormatOptions) => shanghaiTime(deadline.value, options)
const billTitle = computed(() => (props.bill ? periodLabel(props.bill) : '租金账单'))
const nextBill = computed(() =>
  props.contract.bills.find((b) => b.periodNo === (props.bill?.periodNo ?? 0) + 1),
)
const bodyLines = computed(() => props.contract.bodyText.split(/\r?\n/))
</script>
<template>
  <button class="ol-link ol-back" @click="$emit('back')" :disabled="busy">
    <OutlineIcon name="previous" :size="15" /> 返回租赁订单
  </button>
  <div class="ol-flow">
    <aside class="ol-card ol-agenda">
      <div class="ol-day">
        <b>{{ stamp({ year: 'numeric', month: 'long' }) }}</b>
        <div>
          <strong>{{ stamp({ day: '2-digit' }).replace(/日$/, '') }}</strong> {{ stamp({ weekday: 'long' }) }}
        </div>
        <div class="ol-deadline-row">
          <span>{{
            mode === 'sign' ? '签署及首付截止' : bill?.periodNo === 1 ? '付款截止' : '约定付款时间'
          }}</span
          ><b>{{ stamp({ hour: '2-digit', minute: '2-digit', hour12: false }) }}</b>
        </div>
      </div>
      <ol class="ol-events">
        <li>
          <small>{{
            mode === 'sign'
              ? shortTime(contract.ownerSignedAt)
              : contract.tenantSignedAt
                ? '已完成'
                : '待租客签署'
          }}</small
          ><b>{{ mode === 'sign' ? '房东已签署' : '双方签署合同' }}</b>
        </li>
        <li class="is-current">
          <small>{{ shortTime(deadline) }}</small
          ><b>{{ mode === 'sign' ? '本人签署并支付首租' : '支付' + billTitle }}</b>
        </li>
        <li v-if="mode === 'sign'">
          <small>{{ dotted(contract.startDate) }}</small
          ><b>租期开始</b>
        </li>
        <li v-else-if="nextBill">
          <small>{{ dotted(nextBill.periodStart) }}</small
          ><b>第 {{ nextBill.periodNo }} 期开始</b>
        </li>
      </ol>
      <div class="ol-small-home">
        <OwnerHomePhoto :id="contract.home?.coverFileId" :title="homeTitle(contract)" />
        <div>
          <b>{{ homeTitle(contract) }}</b> {{ contract.home?.unitName }}
          <small>{{ [contract.home?.city, contract.home?.district].filter(Boolean).join(' · ') }}</small>
        </div>
      </div>
    </aside>
    <section class="ol-card ol-transaction">
      <div class="ol-trans-inner">
        <b class="ol-muted">租赁合同 #{{ contract.id }}</b>
        <h2 class="ol-action-heading">
          {{
            mode === 'sign'
              ? canSign
                ? '查看并签署合同'
                : '查看合同原文'
              : canPay
                ? '支付' + billTitle
                : billTitle + '账单'
          }}
        </h2>
        <template v-if="mode === 'sign'">
          <article class="ol-document" tabindex="0" aria-label="合同原文">
            <h3>{{ bodyLines[0] }}</h3>
            <p>{{ bodyLines.slice(1).join('\n') }}</p>
          </article>
          <div class="ol-signatures">
            <span
              >房东 <b>{{ contract.ownerUsername }}</b
              >　已签署</span
            ><span
              >租客 <b>{{ contract.tenantSignature || contract.tenantUsername }}</b
              >　{{ contract.tenantSignedAt ? '已签署' : '待签署' }}</span
            >
          </div>
          <label v-if="canSign" class="ol-consent"
            ><input v-model="consent" type="checkbox" :disabled="busy" />我已阅读并同意以上条款，使用账号「{{
              user?.username
            }}」签署。</label
          >
          <p v-else-if="contract.tenantSignedAt" class="ol-muted">
            租客签署时间 {{ localTime(contract.tenantSignedAt) }}
          </p>
        </template>
        <template v-else-if="bill">
          <div class="ol-first-row">
            <b>第 {{ bill.periodNo }} 期租金</b><span>共 {{ contract.bills.length }} 期</span>
          </div>
          <div class="ol-row">
            <span>{{ bill.periodNo === 1 ? '首期' : '本期' }}租赁期间</span
            ><strong>{{ range(bill.periodStart, bill.periodEnd) }}</strong>
          </div>
          <div class="ol-row">
            <span>本期租金</span><strong>{{ amount(bill.amountFen) }}</strong>
          </div>
          <div class="ol-row">
            <span>预约款抵扣</span><strong>{{ credit ? '−' : '' }}{{ amount(credit) }}</strong>
          </div>
          <BillCouponChoice v-if="needsOptions" :options="options" :coupon-id="couponId" :loading="couponsBusy" :busy="busy"
            :error="couponError" @choose="$emit('choose',$event)" @reload="$emit('reloadCoupons')" />
          <div v-if="bill.periodNo===1" class="ol-row"><span>优惠券抵扣</span><strong>{{ discount ? '−' : '' }}{{ amount(discount) }}</strong></div>
          <div class="ol-bill-total">
            <b>{{ bill.status === 'PAID' ? '本期实付' : '本次模拟支付' }}</b
            ><strong>{{ amount(payable) }}</strong>
          </div>
          <p class="ol-bill-note">
            {{
              bill.paidAt
                ? '已支付于 ' + localTime(bill.paidAt)
                : paymentNote || '本期约定付款时间为 ' + shortTime(bill.dueAt) + '。'
            }}
          </p>
        </template>
      </div>
      <footer class="ol-actions">
        <button class="ol-button secondary" :disabled="busy" @click="$emit('back')">
          {{ mode === 'sign' ? (canSign ? '稍后签署' : '返回租赁订单') : '返回账单' }}
        </button>
        <button
          v-if="mode === 'sign' && canSign"
          class="ol-button"
          :disabled="!consent || busy"
          @click="$emit('sign')"
        >
          确认签署合同
        </button>
        <button
          v-else-if="mode === 'bill' && canPay"
          class="ol-button"
          :disabled="busy || couponsBusy || !!couponError"
          @click="$emit('pay')"
        >
          确认模拟支付 {{ amount(payable) }}
        </button>
        <span v-else-if="mode === 'bill' && bill" class="ol-muted">{{ billState(contract, bill) }}</span>
      </footer>
    </section>
  </div>
</template>
