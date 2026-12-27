<script setup lang="ts">
import type { Picker } from '../../use-bill-coupons'
import BillCouponChoice from '../BillCouponChoice.vue'
import { computed } from 'vue'
import { contractState, inclusiveEnd, type LeaseContract, type RentBill } from '../../contracts'
import { money, type Page } from '../../types'
import OutlineIcon from '../OutlineIcon.vue'
import OwnerHomePhoto from '../OwnerHomePhoto.vue'
import PaginationBar from '../PaginationBar.vue'
import {
  amount,
  billState,
  dotted,
  homeTitle,
  monthDay,
  monthIndex,
  monthPosition,
  periodLabel,
  range,
  shortTime,
} from './lease-display'

const props = defineProps<{
  contract: LeaseContract
  bill: RentBill | null
  credit: number
  payable: number
  list: Page<LeaseContract>
  canSign: boolean
  canPay: boolean
  paymentNote: string
  picker: Picker
}>()
defineEmits<{
  inspect: []
  openBill: []
  select: [bill: RentBill]
  switchContract: [id: number]
  page: [page: number]
}>()
const months = computed(() => {
  const first = monthIndex(props.contract.startDate)
  const last = monthIndex(inclusiveEnd(props.contract.endDate))
  return Array.from({ length: last - first + 1 }, (_, i) => ({
    index: first + i,
    year: Math.floor((first + i) / 12),
    label: ((first + i) % 12) + 1,
  }))
})
const otherContracts = computed(() => props.list.items.filter((c) => c.id !== props.contract.id))
function barStyle(b: RentBill) {
  const pos = monthPosition(b.periodStart)
  const count = months.value.length
  return {
    left: ((pos - monthIndex(props.contract.startDate)) * 100) / count + '%',
    width: ((monthPosition(b.periodEnd) - pos) * 100) / count + '%',
  }
}
</script>
<template>
  <header class="ol-section-heading">
    <h2>租金日程</h2>
    <span
      >{{
        contract.paymentCycleMonths === 1 ? '按月支付' : '每 ' + contract.paymentCycleMonths + ' 个月支付'
      }}，共 {{ contract.bills.length }} 期</span
    >
  </header>
  <div class="ol-schedule">
    <section class="ol-card ol-overview">
      <div class="ol-main-inset">
        <div class="ol-property-line">
          <div>
            <div class="ol-subline">
              租赁合同 #{{ contract.id }} <i />
              {{ contract.tenantSignedAt ? '双方已签署' : contractState(contract.status) }}
            </div>
            <h3 class="ol-title">
              {{ homeTitle(contract) }} <small>{{ contract.home?.unitName }}</small>
            </h3>
          </div>
          <button class="ol-link" @click="$emit('inspect')">
            查看合同原文 <OutlineIcon name="next" :size="15" />
          </button>
        </div>
        <div class="ol-terms">
          <span
            >完整租期 <b>{{ range(contract.startDate, contract.endDate) }}</b></span
          ><span
            >月租 <b>¥{{ money(contract.monthlyRentFen) }}</b></span
          >
        </div>
        <div class="ol-chart-scroll" tabindex="0" aria-label="各期租金覆盖日期">
          <div
            class="ol-chart"
            :style="{ '--ol-months': months.length, minWidth: 80 + months.length * 94 + 'px' }"
          >
            <div class="ol-chart-caption">租金账期</div>
            <div class="ol-months">
              <span v-for="m in months" :key="m.index"
                ><small>{{ m.index === months[0]?.index || m.label === 1 ? m.year + ' 年' : ' ' }}</small
                ><b>{{ m.label }} 月</b></span
              >
            </div>
            <template v-for="row in contract.bills" :key="row.id">
              <button class="ol-row-name" @click="$emit('select', row)" :aria-pressed="row.id === bill?.id">
                <strong>第 {{ row.periodNo }} 期</strong><small>{{ billState(contract, row) }}</small>
              </button>
              <div class="ol-track">
                <button
                  class="ol-bar"
                  :style="barStyle(row)"
                  :class="{ 'is-chosen': bill?.id === row.id }"
                  :aria-label="'第 ' + row.periodNo + ' 期，' + range(row.periodStart, row.periodEnd)"
                  @click="$emit('select', row)"
                >
                  {{ dotted(row.periodStart).slice(5) }} — {{ dotted(inclusiveEnd(row.periodEnd)).slice(5) }}
                </button>
              </div>
            </template>
          </div>
        </div>
      </div>
      <div v-if="otherContracts.length || list.total > list.size" class="ol-history">
        <b>其他合同</b>
        <button v-for="other in otherContracts" :key="other.id" @click="$emit('switchContract', other.id)">
          {{ homeTitle(other) }} {{ other.home?.unitName }}
          <small>#{{ other.id }} · {{ contractState(other.status) }}</small>
        </button>
        <PaginationBar
          :page="list.page"
          :size="list.size"
          :total="list.total"
          @change="$emit('page', $event)"
        />
      </div>
    </section>
    <section v-if="bill" class="ol-card ol-detail" aria-label="选中账单">
      <div class="ol-cover">
        <OwnerHomePhoto :id="contract.home?.coverFileId" :title="homeTitle(contract)" />
        <span class="ol-chip">{{ billState(contract, bill) }}</span>
      </div>
      <div class="ol-detail-body">
        <span class="ol-muted">第 {{ bill.periodNo }} 期租金</span>
        <h3 class="ol-title">
          {{ monthDay(bill.periodStart) }} <small>{{ bill.periodNo === 1 ? '起租' : '起算' }}</small>
        </h3>
        <p class="ol-range">{{ range(bill.periodStart, bill.periodEnd) }}</p>
        <div class="ol-row">
          <span>本期租金</span><strong>{{ amount(bill.amountFen) }}</strong>
        </div>
        <div class="ol-row">
          <span>预约款抵扣</span><strong>{{ credit ? '−' : '' }}{{ amount(credit) }}</strong>
        </div>
          <BillCouponChoice :picker="picker" />
          <div v-if="bill.status === 'PAID' && bill.couponId" class="ol-row"><span>已用优惠券</span><strong>#{{ bill.couponId }}</strong></div>
          <div v-if="bill.periodNo === 1" class="ol-row">
            <span>优惠券抵扣</span>
            <strong>{{ (bill.status === 'PAID' ? bill.couponDiscountFen : picker.discount) ? '−' : '' }}{{ amount(bill.status === 'PAID' ? bill.couponDiscountFen ?? 0 : picker.discount) }}</strong>
          </div>
      </div>
      <div class="ol-summary">
        <div class="ol-total">
          <span>{{ bill.status === 'PAID' ? '本期实付' : '本期应付' }}</span
          ><strong>{{ amount(payable) }}</strong>
        </div>
        <p v-if="bill.status === 'PAID' && bill.paidAt">已于 {{ shortTime(bill.paidAt) }} 支付。</p>
        <p v-else-if="paymentNote">{{ paymentNote }}</p>
        <p v-else>请在 {{ shortTime(bill.dueAt) }} 前付款。</p>
        <button v-if="canSign" class="ol-button" @click="$emit('inspect')">查看并签署合同</button>
        <button v-else class="ol-button" @click="$emit('openBill')">
          {{ canPay ? '模拟支付' + periodLabel(bill) : '查看本期账单' }}
        </button>
      </div>
    </section>
  </div>
</template>
