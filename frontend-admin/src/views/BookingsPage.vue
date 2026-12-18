<script setup lang="ts">
import { computed, ref } from 'vue'
import { useRoute } from 'vue-router'
import { user } from '../api'
import { localTime, money } from '../types'
import { stateName, type Booking, type Intent, type Reward } from '../journey'
import { queryId, useAdminQueue } from '../operations'
import PaginationBar from '../components/PaginationBar.vue'
import MaterialPreview from '../components/MaterialPreview.vue'
import ReviewDecision from '../components/ReviewDecision.vue'
import QueueTab from '../components/QueueTab.vue'

const lists = {
  bookings: {
    name: '看房预约',
    label: '预约',
    states: ['REVIEW', 'REQUESTED', 'ACCEPTED', 'PAID', 'ARRIVED', 'CANCELLED', 'EXPIRED', 'NO_SHOW'],
  },
  intents: {
    name: '成交意向',
    label: '意向',
    states: [
      'PENDING_REVIEW',
      'REVIEW',
      'DISPUTED',
      'DRAFT',
      'ACTIVE',
      'REJECTED',
      'CANCELLED',
      'EXPIRED',
      'ENDED',
    ],
  },
  rewards: { name: '奖励与异议', label: '奖励', states: ['DISPUTED', 'WAITING', 'SETTLED', 'REJECTED'] },
}
const query = useRoute().query
const tab = Object.hasOwn(lists, String(query.tab)) ? (String(query.tab) as keyof typeof lists) : 'bookings'
const current = lists[tab]
const id = ref(queryId(query.id))
const status = ref(current.states.includes(String(query.status)) ? String(query.status) : '')
const { result, error, loading, load } = useAdminQueue<Booking | Intent | Reward>(
  '/api/admin/' + tab,
  () => ({ id: id.value, status: status.value }),
)
const bookings = computed(() => result.value.items as Booking[])
const intents = computed(() => result.value.items as Intent[])
const rewards = computed(() => result.value.items as Reward[])
const message = ref('')
function involved(...people: (number | undefined)[]) {
  return people.includes(user.value?.id)
}
function noShowAfter(item: Booking) {
  if (item.arrivedAt || !item.noShowReportedAt) return
  return Math.max(Date.parse(item.startsAt) + 30 * 60000, Date.parse(item.noShowReportedAt) + 48 * 3600000)
}
async function handled(feedback: string) {
  message.value = feedback
  const page = result.value.page
  await load(status.value && result.value.items.length === 1 && page > 1 ? page - 1 : page)
}
</script>
<template>
  <section class="container page operations">
    <header class="page-heading">
      <div>
        <h1>预约与成交核查</h1>
        <p class="muted">核查预约、成交和推广奖励。每条记录独立保存处理依据。</p>
      </div>
      <RouterLink class="button secondary" to="/service?tab=cases">举报与申诉</RouterLink>
    </header>
    <nav class="tabs" aria-label="预约业务分类">
      <QueueTab v-for="(list, key) in lists" :key="key" :to="'/bookings?tab=' + key" :active="tab === key">
        {{ list.name }}
      </QueueTab>
    </nav>
    <form class="op-filters" @submit.prevent="load()">
      <label
        >{{ current.label }}编号<input
          type="number"
          min="1"
          step="1"
          v-model.number="id"
          :placeholder="'全部' + current.label"
      /></label>
      <label
        >业务状态<select v-model="status">
          <option value="">全部状态</option>
          <option v-for="value in current.states" :value="value" :key="value">
            {{ value === 'PENDING_REVIEW' ? '待审核及争议' : stateName(value) }}
          </option>
        </select></label
      >
      <button :disabled="loading">筛选{{ current.label }}</button>
      <button type="button" class="secondary" :disabled="loading" @click="load(result.page)">刷新记录</button>
    </form>
    <p v-if="message" class="quiet-note" role="status">{{ message }}</p>
    <p v-if="error" class="alert" role="alert">
      {{ error }} <button class="text-button" @click="load()">重新加载</button>
    </p>
    <p v-else-if="loading" class="empty-state" role="status">正在读取{{ current.label }}…</p>
    <p v-else-if="!result.items.length" class="empty-state">没有符合条件的{{ current.label }}记录。</p>
    <template v-else>
      <div v-if="tab === 'bookings'" class="op-list booking-list">
        <article class="case-body booking-record" v-for="b in bookings" :key="b.id">
          <div class="booking-heading">
            <div class="booking-summary">
              <p class="hint record-refs">
                <strong class="booking-ref">预约 #{{ b.id }}</strong>
                <span>房源 #{{ b.propertyId }}</span>
                <span>单元 #{{ b.unitId }}</span>
              </p>
              <h2>
                <span class="booking-title">{{ b.title }}</span>
                <span v-if="b.unitName?.trim()" class="booking-unit">{{ b.unitName.trim() }}</span>
              </h2>
              <time :datetime="b.startsAt">{{ localTime(b.startsAt) }}</time>
            </div>
            <div class="booking-parties">
              <RouterLink :to="'/accounts?id=' + b.tenantUserId">租客 #{{ b.tenantUserId }}</RouterLink>
              <RouterLink :to="'/accounts?id=' + b.ownerUserId">房东 #{{ b.ownerUserId }}</RouterLink>
            </div>
            <div class="booking-funds">
              <p>预约款　{{ b.paymentStatus === 'PAID' ? '已付款，托管中' : stateName(b.paymentStatus) }}</p>
              <p class="hint" v-if="b.paymentDeadline && b.status === 'ACCEPTED'">
                付款截止 {{ localTime(b.paymentDeadline) }}
              </p>
              <p v-if="b.source" class="hint">
                <RouterLink :to="'/cooperations?id=' + b.source.cooperationId"
                  >合作 #{{ b.source.cooperationId }}</RouterLink
                >
                · 创作者 #{{ b.source.creatorUserId }}
              </p>
              <p v-else class="hint">自然预约，无自动推广奖励。</p>
            </div>
            <span
              class="badge"
              :class="{
                pending: b.status === 'REVIEW',
                neutral: ['CANCELLED', 'EXPIRED', 'NO_SHOW'].includes(b.status),
              }"
              >{{ stateName(b.status) }}</span
            >
          </div>
          <p v-if="b.reschedule" class="quiet-note">
            改约待确认　{{ localTime(b.reschedule.startsAt) }} · {{ b.reschedule.reason }}
          </p>
          <details v-if="b.address || b.source || b.arrivedAt || b.reviewReason" class="booking-more">
            <summary>查看预约详情{{ b.reviewReason ? '与核查说明' : '' }}</summary>
            <p v-if="b.address">{{ b.address }}</p>
            <p v-if="b.arrivedAt">核验到场　{{ localTime(b.arrivedAt) }}</p>
            <p v-if="b.source">
              到场 ¥{{ money(b.source.arrivalFen) }} · 成交 ¥{{ money(b.source.dealFen) }}
            </p>
            <p v-if="b.reviewReason">核查说明　{{ b.reviewReason }}</p>
          </details>
          <ReviewDecision
            v-if="b.status === 'REVIEW'"
            kind="bookings"
            :id="b.id"
            :status="b.status"
            :version="b.version"
            :involved="b.reviewBlocked || involved(b.ownerUserId, b.tenantUserId, b.source?.creatorUserId)"
            :no-show-after="noShowAfter(b)"
            @refresh="load(result.page)"
            @done="handled"
          />
        </article>
      </div>
      <div v-else-if="tab === 'intents'">
        <article class="panel case-body" v-for="i in intents" :key="i.id">
          <div class="row-between">
            <h2>成交意向 #{{ i.id }}</h2>
            <span class="badge" :class="{ pending: ['REVIEW', 'DISPUTED'].includes(i.status) }">{{
              stateName(i.status)
            }}</span>
          </div>
          <div class="actions">
            <RouterLink :to="'/bookings?id=' + i.bookingId">预约 #{{ i.bookingId }}</RouterLink>
            <RouterLink v-if="i.contractId" :to="'/contracts?id=' + i.contractId"
              >合同 #{{ i.contractId }}</RouterLink
            >
            <span>单元 #{{ i.unitId }}</span>
          </div>
          <div>
            <p>
              房东 #{{ i.ownerUserId }} · {{ i.ownerConfirmed ? '已确认' : '未确认' }}　租客 #{{
                i.tenantUserId
              }}
              · {{ i.tenantConfirmed ? '已确认' : '未确认' }}
            </p>
            <p v-if="i.status === 'DRAFT'">办理截止 {{ localTime(i.deadline) }}</p>
            <p v-if="i.source">独立成交奖励 ¥{{ money(i.source.dealFen) }}，不抵扣到场奖励。</p>
            <div v-if="i.ownerEvidence.length" class="file-tags">
              房东凭证 <MaterialPreview v-for="file in i.ownerEvidence" :key="file" :id="file" />
            </div>
            <div v-if="i.tenantEvidence.length" class="file-tags">
              租客凭证 <MaterialPreview v-for="file in i.tenantEvidence" :key="file" :id="file" />
            </div>
          </div>
          <p class="quiet-note" v-if="i.reviewReason">{{ i.reviewReason }}</p>
          <ReviewDecision
            v-if="['REVIEW', 'DISPUTED', 'ACTIVE'].includes(i.status)"
            kind="intents"
            :id="i.id"
            :status="i.status"
            :version="i.version"
            :can-approve="!i.contractId && i.ownerConfirmed && i.tenantConfirmed"
            :involved="i.reviewBlocked || involved(i.ownerUserId, i.tenantUserId, i.source?.creatorUserId)"
            @refresh="load(result.page)"
            @done="handled"
          />
        </article>
      </div>
      <div v-else>
        <article class="panel case-body" v-for="r in rewards" :key="r.id">
          <div class="row-between">
            <h2>{{ r.kind === 'ARRIVAL_REWARD' ? '到场奖励' : '成交奖励' }} #{{ r.id }}</h2>
            <span class="badge" :class="{ pending: r.status === 'DISPUTED' }">{{
              r.reversed ? '已冲正' : stateName(r.status)
            }}</span>
          </div>
          <div class="actions">
            <RouterLink :to="'/bookings?id=' + r.bookingId">预约 #{{ r.bookingId }}</RouterLink>
            <RouterLink v-if="r.intentId" :to="'/bookings?tab=intents&id=' + r.intentId"
              >意向 #{{ r.intentId }}</RouterLink
            >
            <RouterLink :to="'/wallet?userId=' + r.ownerUserId">房东 #{{ r.ownerUserId }} 账本</RouterLink>
            <RouterLink :to="'/wallet?userId=' + r.creatorUserId"
              >创作者 #{{ r.creatorUserId }} 账本</RouterLink
            >
          </div>
          <div>
            <p>
              奖励 ¥{{ money(r.grossFen) }} · 服务费 ¥{{ money(r.feeFen) }} · 创作者实得 ¥{{
                money(r.netFen)
              }}
            </p>
            <p class="hint" v-if="r.status === 'WAITING'">
              异议期截止 {{ localTime(r.eligibleAt) }}，无争议后模拟结算。
            </p>
            <p v-if="r.reason">{{ r.reason }}</p>
          </div>
          <p class="quiet-note" v-if="r.reversed">已通过独立流水整笔冲正，原结算记录保留。</p>
          <ReviewDecision
            v-else-if="['DISPUTED', 'SETTLED'].includes(r.status)"
            kind="rewards"
            :id="r.id"
            :status="r.status"
            :version="r.version"
            :involved="r.reviewBlocked || involved(r.ownerUserId, r.creatorUserId)"
            @refresh="load(result.page)"
            @done="handled"
          />
        </article>
      </div>
      <PaginationBar :page="result.page" :size="result.size" :total="result.total" @change="load" />
    </template>
  </section>
</template>
