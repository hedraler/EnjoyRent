<script setup lang="ts">
import { computed, ref } from 'vue'
import { useRoute } from 'vue-router'
import { localTime, money } from '../types'
import { contractState, inclusiveEnd, type LeaseContract } from '../contracts'
import { queryId, useAdminQueue } from '../operations'
import PaginationBar from '../components/PaginationBar.vue'

const query = useRoute().query
const states = ['PENDING_SIGNATURE', 'SIGNED', 'ACTIVE', 'CANCELLED', 'EXPIRED', 'DISPUTED', 'ENDED']
const status = ref(states.includes(String(query.status)) ? String(query.status) : '')
const id = ref(queryId(query.id))
const focus = ref<number>()
const { result, loading, error, load } = useAdminQueue<LeaseContract>('/api/admin/contracts', () => ({
  id: id.value,
  status: status.value,
}))
const selected = computed(
  () => result.value.items.find((item) => item.id === focus.value) ?? result.value.items[0],
)
</script>

<template>
  <section class="container page operations">
    <header class="page-heading">
      <div>
        <h1>合同与租金</h1>
        <p class="muted">核对合同条款、双方签署记录、预约款抵扣和每期实付。签署与付款由当事人完成。</p>
      </div>
      <RouterLink to="/bookings?tab=intents" class="button secondary">成交意向</RouterLink>
    </header>
    <form class="op-filters" @submit.prevent="load()">
      <label
        >合同编号<input type="number" step="1" min="1" placeholder="全部合同" v-model.number="id"
      /></label>
      <label
        >合同状态<select v-model="status">
          <option value="">全部状态</option>
          <option v-for="state in states" :value="state" :key="state">{{ contractState(state) }}</option>
        </select></label
      >
      <button :disabled="loading">筛选合同</button>
    </form>
    <p v-if="error" role="alert" class="alert">
      {{ error }} <button class="text-button" @click="load()">重新加载</button>
    </p>
    <p v-else-if="loading" role="status" class="empty-state">正在读取合同与账单…</p>
    <p v-else-if="!selected" class="empty-state">没有符合条件的合同。房东发送签约邀请后可在此核对。</p>
    <div v-else class="review-layout">
      <aside class="review-queue" aria-label="合同列表">
        <div class="queue-heading">
          <h2>合同列表</h2>
          <span class="hint">{{ result.total }} 份</span>
        </div>
        <button
          v-for="item in result.items"
          :key="item.id"
          type="button"
          class="queue-item"
          :class="{ 'is-active': selected.id === item.id }"
          :aria-pressed="selected.id === item.id"
          @click="focus = item.id"
        >
          <strong>合同 #{{ item.id }} · {{ contractState(item.status) }}</strong>
          <span>{{ item.ownerUsername }} 与 {{ item.tenantUsername }}</span>
          <span>{{ item.startDate }} 起 · {{ item.termMonths }} 个月</span>
        </button>
        <PaginationBar :page="result.page" :size="result.size" :total="result.total" @change="load" />
      </aside>
      <section class="panel review-detail" :key="selected.id">
        <div class="row-between">
          <h2>合同 #{{ selected.id }}</h2>
          <span class="badge">{{ contractState(selected.status) }}</span>
        </div>
        <div class="actions">
          <RouterLink :to="'/bookings?id=' + selected.bookingId">预约 #{{ selected.bookingId }}</RouterLink>
          <RouterLink :to="'/bookings?tab=intents&id=' + selected.intentId"
            >成交意向 #{{ selected.intentId }}</RouterLink
          >
        </div>
        <div>
          <p>{{ selected.startDate }} 至 {{ inclusiveEnd(selected.endDate) }}</p>
          <p>
            月租 ¥{{ money(selected.monthlyRentFen) }} · 每 {{ selected.paymentCycleMonths }} 个月支付一次
          </p>
          <p>
            房东
            <RouterLink :to="'/accounts?id=' + selected.ownerUserId">{{ selected.ownerUsername }}</RouterLink>
            · {{ localTime(selected.ownerSignedAt) }} 签署
          </p>
          <p>
            租客
            <RouterLink :to="'/accounts?id=' + selected.tenantUserId">{{
              selected.tenantUsername
            }}</RouterLink>
            · {{ selected.tenantSignedAt ? localTime(selected.tenantSignedAt) + ' 签署' : '未签署' }}
          </p>
          <p v-if="['PENDING_SIGNATURE', 'SIGNED'].includes(selected.status)" class="hint">
            签约及首期付款截止 {{ localTime(selected.deadline) }}
          </p>
        </div>
        <details>
          <summary>查看固定合同文本及签名</summary>
          <p class="description">{{ selected.bodyText }}</p>
          <p class="hint">租客签名　{{ selected.tenantSignature || '未签署' }}</p>
          <p class="hint">合同摘要 SHA-256　{{ selected.bodySha256 }}</p>
        </details>
        <h3>租金账单 · {{ selected.bills.length }} 期</h3>
        <p v-if="!selected.bills.length" class="muted">当前还未生成分期账单。</p>
        <div v-else class="op-list">
          <article v-for="bill in selected.bills" :key="bill.id" class="ledger-row">
            <div>
              <h4>第 {{ bill.periodNo }} 期 · ¥{{ money(bill.amountFen) }}</h4>
              <p class="hint">{{ bill.periodStart }} 至 {{ inclusiveEnd(bill.periodEnd) }}</p>
              <p class="hint">到期 {{ localTime(bill.dueAt) }}</p>
              <p v-if="bill.status === 'PAID'">
                预约款抵扣 ¥{{ money(bill.creditFen) }} · 优惠券 ¥{{ money(bill.couponDiscountFen || 0) }}
              </p>
              <p
                v-else-if="bill.status === 'PENDING' && bill.periodNo === 1 && selected.availableCreditFen"
                class="hint"
              >
                首期可抵扣预约款 ¥{{ money(selected.availableCreditFen) }}
              </p>
            </div>
            <div class="ledger-amount">
              <strong v-if="bill.status === 'PAID'" class="positive">实付 ¥{{ money(bill.paidFen) }}</strong>
              <strong v-else>{{ bill.status === 'CANCELLED' ? '已关闭' : '待支付' }}</strong>
              <p class="hint" v-if="bill.paidAt">{{ localTime(bill.paidAt) }}</p>
              <p class="hint" v-if="bill.paymentId">支付 #{{ bill.paymentId }}</p>
            </div>
          </article>
        </div>
      </section>
    </div>
  </section>
</template>
