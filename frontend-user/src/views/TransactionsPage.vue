<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import AccountSection from '../components/AccountSection.vue'
import AccountDialog from '../components/AccountDialog.vue'
import OutlineIcon from '../components/OutlineIcon.vue'
import PaginationBar from '../components/PaginationBar.vue'
import { user } from '../api'
import { localTime } from '../types'
import { useAccountPage } from '../use-account-page'
import { cny, grouped, referenceName, related, timeOf, type Entry, type Statement } from '../transactions'

const route = useRoute()
const router = useRouter()
const origins = { ALL: '全部资金', DEPOSIT: '预约款', RENT: '租金', WALLET: '推广钱包' }
const directions = { ALL: '全部方向', IN: '收入', OUT: '支出', NEUTRAL: '不计收支' }
const periods = { all: '全部时间', month: '按月份', range: '日期区间' }
const selection = computed(() => {
  const q = route.query
  const pick = (key: string) => typeof q[key] === 'string' ? q[key] : ''
  return {
    origin: Object.hasOwn(origins, pick('origin')) ? pick('origin') : 'ALL',
    direction: Object.hasOwn(directions, pick('direction')) ? pick('direction') : 'ALL',
    month: pick('month'), from: pick('from'), to: pick('to'),
  }
})
const draft = reactive({ ...selection.value, period: 'all' })
const selected = ref<Entry>()
watch(selection, value => {
  Object.assign(draft, value, { period: value.month ? 'month' : value.from || value.to ? 'range' : 'all' })
  selected.value = undefined
}, { immediate: true })
watch(() => user.value?.id, () => { selected.value = undefined }, { flush: 'sync' })
const { data, busy, error, load, move } = useAccountPage<Entry, Statement>(() => {
  const query = new URLSearchParams()
  for (const [key, value] of Object.entries(selection.value)) if (value && value !== 'ALL') query.set(key, value)
  return '/api/me/transactions?' + query.toString()
}, 12)
const days = computed(() => grouped(data.value?.items || []))
const invalidRange = computed(() => draft.period === 'range' && draft.from && draft.to && draft.from > draft.to)
function apply() {
  if (invalidRange.value) return
  void router.replace({ query: {
    origin: draft.origin === 'ALL' ? undefined : draft.origin, direction: draft.direction === 'ALL' ? undefined : draft.direction,
    month: draft.period === 'month' ? draft.month : undefined, from: draft.period === 'range' ? draft.from : undefined,
    to: draft.period === 'range' ? draft.to : undefined,
  } })
}
function reset() {
  Object.assign(draft, { origin: 'ALL', direction: 'ALL', period: 'all', month: '', from: '', to: '' })
  apply()
}
function direction(line: Entry) {
  if (!line.amountFen) return '不计收支'
  return line.amountFen > 0 ? '收入' : '支出'
}
</script>

<template>
  <AccountSection title="我的流水" caption="模拟资金 · 按北京时间统计">
    <template #action><button type="button" class="text-button statement-refresh" :disabled="busy" @click="load">刷新</button></template>
    <div class="statement-totals" aria-live="polite">
      <div><small>期间净额</small><strong>{{ data ? cny(data.netFen) : '—' }}</strong></div>
      <div><small>实际收入</small><strong>{{ data ? cny(data.incomeFen, false) : '—' }}</strong></div>
      <div><small>实际支出</small><strong>{{ data ? cny(data.expenseFen, false) : '—' }}</strong></div>
    </div>
    <form class="statement-query" aria-label="筛选流水" @submit.prevent="apply">
      <label>时间<select v-model="draft.period"><option v-for="(text, key) in periods" :key="key" :value="key">{{ text }}</option></select></label>
      <label v-if="draft.period === 'month'">月份<input required type="month" v-model="draft.month" min="1970-01" max="9998-12"></label>
      <template v-if="draft.period === 'range'">
        <label>开始日期<input type="date" v-model="draft.from" required min="1970-01-01" max="9998-12-31"></label>
        <label>结束日期<input type="date" v-model="draft.to" required min="1970-01-01" max="9998-12-31"></label>
      </template>
      <label>类型<select v-model="draft.origin"><option v-for="(text, key) in origins" :key="key" :value="key">{{ text }}</option></select></label>
      <label>方向<select v-model="draft.direction"><option v-for="(text, key) in directions" :key="key" :value="key">{{ text }}</option></select></label>
      <div><button type="submit" :disabled="!!invalidRange">筛选</button><button type="button" class="text-button" @click="reset">重置</button></div>
      <p v-if="invalidRange" role="alert" class="alert">结束日期不能早于开始日期。</p>
    </form>
    <div v-if="error" role="alert" class="account-blank"><p>{{ error }}</p><button @click="load">重新加载</button></div>
    <p v-else-if="busy" role="status" class="empty-state">正在核对入账记录…</p>
    <template v-else-if="data">
      <p v-if="!data.walletReady" class="quiet-note" role="status">钱包流水仍在同步，汇总可能不完整。请稍后刷新。</p>
      <div v-if="!days.length" class="account-blank">
        <OutlineIcon name="bill" :size="38" /><h2>没有符合条件的流水</h2>
        <p>可换个时间段，或查看所有记录。</p><button class="secondary" @click="reset">清除筛选</button>
      </div>
      <template v-else>
        <p class="statement-note">共 {{ data.total }} 笔 · 预算冻结、释放和已支付预约款的用途变更不重复计入收支。</p>
        <section v-for="group in days" :key="group.date" class="statement-day">
          <h2>{{ group.date }}</h2>
          <button v-for="line in group.items" :key="line.id" class="statement-item" @click="selected = line" aria-haspopup="dialog">
            <span class="statement-symbol"><OutlineIcon :name="line.origin === 'WALLET' ? 'wallet' : line.origin === 'RENT' ? 'bill' : 'calendar'" :size="21" /></span>
            <span class="statement-main"><b>{{ line.name }}</b><small>{{ timeOf(line) }} · {{ referenceName(line) }}</small></span>
            <span class="statement-sum" :class="{ plus: line.amountFen > 0 }">
              <b v-if="line.amountFen">{{ cny(line.amountFen) }}</b>
              <b v-else-if="line.availableDelta">可用 {{ cny(line.availableDelta) }}</b>
              <b v-else>{{ cny(line.grossFen ?? 0, false) }}</b>
              <small>{{ direction(line) }} · 已入账</small>
            </span>
            <OutlineIcon name="next" :size="16" />
          </button>
        </section>
        <PaginationBar :page="data.page" :size="data.size" :total="data.total" @change="move" />
      </template>
    </template>
    <AccountDialog v-if="selected" :title="selected.name" @close="selected = undefined">
      <div class="statement-detail">
        <strong>{{ selected.amountFen ? cny(selected.amountFen) : '不计收支' }}</strong>
        <p>模拟资金 · {{ direction(selected) }} · 已入账</p>
        <dl>
          <dt>入账时间</dt><dd>{{ localTime(selected.at) }}</dd>
          <dt>关联单据</dt><dd>{{ referenceName(selected) }}</dd>
          <dt>流水号</dt><dd>{{ selected.reference }}</dd>
          <template v-if="selected.original"><dt>原流水号</dt><dd>{{ selected.original }}</dd></template>
          <template v-if="selected.origin === 'WALLET'">
            <dt>可用变动</dt><dd>{{ cny(selected.availableDelta) }}</dd>
            <dt>冻结变动</dt><dd>{{ cny(selected.frozenDelta) }}</dd>
          </template>
          <template v-if="selected.origin === 'RENT'">
            <dt>账单原额</dt><dd>{{ cny(selected.grossFen ?? 0, false) }}</dd>
            <dt>预约款抵扣</dt><dd>{{ cny(selected.creditFen, false) }}</dd>
            <dt>优惠券抵扣</dt><dd>{{ cny(selected.discountFen, false) }}</dd>
            <dt>实际付租</dt><dd>{{ cny(Math.abs(selected.amountFen), false) }}</dd>
          </template>
          <template v-if="selected.origin === 'DEPOSIT'"><dt>预约款金额</dt><dd>{{ cny(selected.grossFen ?? 0, false) }}</dd></template>
        </dl>
        <RouterLink class="button" :to="related(selected)">{{ selected.origin === 'WALLET' ? '查看推广钱包' : '查看关联订单' }}</RouterLink>
      </div>
    </AccountDialog>
  </AccountSection>
</template>

<style scoped>
.statement-refresh { margin-left:auto; color:var(--green); min-height:40px; }
.statement-totals { display:grid; grid-template-columns:1.25fr 1fr 1fr; align-items:center; padding:26px 0; background:var(--theme-accent-soft,#ecf5ef); border-radius:18px; }
.statement-totals div { min-width:0; padding:0 9%; color:var(--ink); }
.statement-totals div + div { border-left:1px solid var(--theme-border,#c9dbce); }
.statement-totals small { font-size:14px; }
.statement-totals strong { display:block; margin-top:6px; font-size:clamp(19px,2vw,27px); letter-spacing:-.02em; font-variant-numeric:tabular-nums; overflow-wrap:anywhere; line-height:1.3; }
.statement-totals div:first-child strong { font-size:clamp(26px,2.45vw,36px); color:var(--green); }
.statement-query { display:flex; flex-wrap:wrap; gap:14px; margin:24px 0 20px; align-items:end; }
.statement-query label { display:grid; gap:5px; color:var(--theme-muted,#576a60); font-size:13px; }
.statement-query :is(select,input) { width:100%; min-width:136px; background:var(--theme-surface,#fff); color:var(--ink); border:1px solid var(--line); padding:0 12px; border-radius:10px; min-height:44px; font-size:15px; }
.statement-query > div { display:flex; gap:6px; }
.statement-query button { min-height:44px; }
.statement-note,.statement-item small,.statement-detail p { font-size:13px; color:var(--theme-muted,#5d7167); line-height:1.6; }
.statement-day { margin:26px 0; }
.statement-day h2 { font-size:15px; margin:0 0 6px; }
.statement-day .statement-item { display:grid; width:100%; grid-template-columns:auto 1fr auto auto; gap:14px; padding:16px 4px; text-align:left; color:var(--ink); background:none; border:0; border-bottom:1px solid var(--line); border-radius:0; font-weight:400; align-items:center; white-space:normal; }
.statement-item:hover { background:var(--theme-hover,#f4f8f6); }
.statement-symbol { display:grid; place-items:center; width:42px; height:42px; border-radius:50%; background:var(--theme-accent-soft,#ebf4ee); color:var(--green); }
.statement-item small { display:block; margin-top:3px; }
.statement-item b { font-size:16px; font-variant-numeric:tabular-nums; font-weight:650; }
.statement-sum { text-align:right; }
.statement-sum.plus { color:var(--green); }
.statement-detail strong { font-size:28px; line-height:1.3; }
.statement-detail p { margin:4px 0; }
.statement-detail dl { display:grid; grid-template-columns:auto 1fr; gap:12px; border-block:1px solid var(--line); padding:18px 0; margin:18px 0 24px; font-size:14px; }
.statement-detail dt { color:var(--theme-muted,#576a60); }
.statement-detail dd { margin:0; text-align:right; overflow-wrap:anywhere; font-variant-numeric:tabular-nums; }
.statement-detail .button { display:flex; justify-content:center; min-height:44px; align-items:center; }
@media(max-width:680px) {
  .statement-totals { grid-template-columns:1fr 1fr; padding:18px 0; row-gap:13px; }
  .statement-totals div:first-child { grid-column:1/-1; padding-inline:4.5%; }
  .statement-totals div:nth-child(2) { border:0; }
  .statement-totals strong { margin-top:3px; font-size:18px; }
  .statement-refresh { padding-inline:0; font-size:13px; }
  .statement-query { display:grid; grid-template-columns:repeat(2,minmax(0,1fr)); gap:10px; margin:16px 0; }
  .statement-query :is(select,input) { min-width:0; padding-inline:8px; }
  .statement-query button { flex:1; padding:0 5px; }
  .statement-query p { grid-column:1/-1; }
  .statement-day .statement-item { grid-template-columns:minmax(0,1fr) minmax(min-content,auto) 13px; padding:15px 0; gap:6px; }
  .statement-item small { font-size:12px; }
  .statement-item b { font-size:15px; }
  .statement-symbol { display:none; }
}
</style>
