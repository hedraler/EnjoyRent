<script setup lang="ts">
import { computed, onMounted, onBeforeUnmount, ref } from 'vue'
import { hasRole, request } from '../api'
import type { Page } from '../types'
import { localTime } from '../types'
import {
  walletKind,
  purposeName,
  type WalletSummary,
  type WalletTransaction,
  type WalletReservation,
} from '../wallet'
import { currency, dateOnly, clockOnly, useCreatorQuery } from '../creator-management'
import CreatorPager from '../components/CreatorPager.vue'
import CreatorDrawer from '../components/CreatorDrawer.vue'
import OutlineIcon from '../components/OutlineIcon.vue'
const tab = ref('transactions'),
  search = ref(''),
  keyword = ref(''),
  summary = ref<WalletSummary | null>(null),
  balanceError = ref(''),
  balanceLoading = ref(false)
const url = computed(() =>
  tab.value === 'transactions'
    ? `/api/wallet/transactions?keyword=${encodeURIComponent(keyword.value)}`
    : '/api/wallet/reservations?',
)
const { data, loading, error, load } = useCreatorQuery<Page<WalletTransaction | WalletReservation>>(
  url,
  (value) => value,
)
const transactions = computed(() =>
  tab.value === 'transactions' ? ((data.value?.items || []) as WalletTransaction[]) : [],
)
const reservations = computed(() =>
  tab.value === 'reservations' ? ((data.value?.items || []) as WalletReservation[]) : [],
)
const selected = ref<WalletTransaction | null>(null)
let sequence = 0
function delta(item: WalletTransaction, bucket: 'AVAILABLE' | 'FROZEN') {
  return item.entries
    .filter((entry) => entry.bucket === bucket)
    .reduce((sum, entry) => sum + entry.deltaFen, 0)
}
function signed(value: number) {
  return value ? `${value > 0 ? '+' : '−'}${currency(Math.abs(value))}` : '—'
}
function rewardId(item: WalletTransaction) {
  return /^(REWARD|REVERSE)_([1-9]\d*)(?:_NET)?$/.exec(item.businessKey)?.[2]
}
function canViewReward(item: WalletTransaction) {
  return (
    rewardId(item) &&
    ((item.kind === 'REWARD_NET' && delta(item, 'AVAILABLE') > 0) ||
      (item.kind === 'REVERSAL' && delta(item, 'AVAILABLE') < 0))
  )
}
function business(item: WalletTransaction) {
  return rewardId(item) ? `奖励 #${rewardId(item)}` : item.businessKey
}
function kindLabel(item: WalletTransaction) {
  if (item.kind === 'REWARD_NET' && purposeName[item.businessType])
    return `${purposeName[item.businessType]}结算`
  return walletKind[item.kind] || item.kind
}
function searchLedger() {
  if (keyword.value === search.value.trim()) void load(1)
  else keyword.value = search.value.trim()
}
async function loadBalance() {
  const run = ++sequence
  balanceLoading.value = true
  balanceError.value = ''
  try {
    const value = await request<WalletSummary>('/api/wallet')
    if (run === sequence) summary.value = value
  } catch (e) {
    if (run === sequence) balanceError.value = (e as Error).message
  } finally {
    if (run === sequence) balanceLoading.value = false
  }
}
async function refresh() {
  await Promise.all([loadBalance(), load()])
}
onMounted(loadBalance)
onBeforeUnmount(() => sequence++)
</script>
<template>
  <section class="cm-page" aria-label="我的资金">
    <header class="cw-page-heading">
      <div>
        <h1>我的资金</h1>
        <p>查看账户余额，核对每一次资金变化。</p>
      </div>
      <button class="cm-button small" :disabled="loading || balanceLoading" @click="refresh">
        <OutlineIcon name="refresh" :size="16" />刷新账户
      </button>
    </header>
    <p v-if="balanceError" class="cw-error" role="alert">
      {{ balanceError }}<button @click="loadBalance">重新读取余额</button>
    </p>
    <p v-if="balanceLoading && !summary" class="cm-empty" role="status">正在读取账户余额…</p>
    <section v-if="summary" class="cm-balance">
      <div class="cm-balance-top">
        <div class="cm-balance-primary">
          <div class="cm-balance-label">可用余额<span class="cm-simulation">模拟资金</span></div>
          <div class="cm-balance-number"><em>¥</em>{{ currency(summary.availableFen) }}</div>
        </div>
        <div class="cm-balance-secondary">
          <div>
            <h3>冻结余额</h3>
            <strong>¥ {{ currency(summary.frozenFen) }}</strong>
            <p>{{ summary.frozenFen ? '由有效业务预留组成' : '当前无资金预留' }}</p>
          </div>
          <div>
            <h3>账户总额</h3>
            <strong>¥ {{ currency(summary.availableFen + summary.frozenFen) }}</strong>
            <p>可用余额 + 冻结余额</p>
          </div>
        </div>
      </div>
      <div class="cm-balance-foot">
        <span><OutlineIcon name="shield" :size="14" />当前为模拟资金，暂不支持真实支付或提现。</span
        ><RouterLink to="/creator/rewards">异议期奖励请前往「推荐收益」查看</RouterLink>
      </div>
    </section>
    <p v-if="error" class="cw-error" role="alert">{{ error }}<button @click="load()">重新读取流水</button></p>
    <section class="cm-sheet cm-wallet-sheet" :aria-busy="loading">
      <div class="cm-toolbar">
        <div class="cm-tabs" aria-label="资金记录分类">
          <button
            :class="{ active: tab === 'transactions' }"
            :aria-pressed="tab === 'transactions'"
            @click="tab = 'transactions'"
          >
            资金流水</button
          ><button
            :class="{ active: tab === 'reservations' }"
            :aria-pressed="tab === 'reservations'"
            @click="tab = 'reservations'"
          >
            业务预留
          </button>
        </div>
        <form v-if="tab === 'transactions'" class="cm-search" @submit.prevent="searchLedger">
          <button aria-label="搜索流水"><OutlineIcon name="search" :size="17" /></button
          ><input
            v-model="search"
            type="search"
            maxlength="100"
            placeholder="搜索流水号、关联业务"
            aria-label="搜索流水号、关联业务"
            @search="searchLedger"
          />
        </form>
      </div>
      <div class="cm-table-wrap">
        <table v-if="tab === 'transactions'" class="cm-wallet-table">
          <colgroup>
            <col style="width: 20%" />
            <col style="width: 19%" />
            <col style="width: 13%" />
            <col style="width: 12%" />
            <col style="width: 14%" />
            <col style="width: 14%" />
            <col style="width: 8%" />
          </colgroup>
          <thead>
            <tr>
              <th>业务类型</th>
              <th>关联业务</th>
              <th class="cm-right">可用变动（元）</th>
              <th class="cm-right">冻结变动（元）</th>
              <th class="cm-right">操作后可用</th>
              <th>发生时间</th>
              <th class="cm-right">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="item in transactions" :key="item.id">
              <td>
                <div class="cm-wallet-type">
                  <span class="cm-transaction-icon" :class="{ reverse: item.kind === 'REVERSAL' }"
                    ><OutlineIcon :name="item.kind === 'REVERSAL' ? 'back' : 'wallet'" :size="17"
                  /></span>
                  <div>
                    <p>{{ kindLabel(item) }}</p>
                    <span class="cm-cell-sub">流水 #{{ item.id }}</span>
                  </div>
                </div>
              </td>
              <td>
                <p class="cm-cell-title" :title="business(item)">{{ business(item) }}</p>
                <span class="cm-cell-sub">{{
                  item.kind === 'REVERSAL' ? '独立冲正 · 原记录保留' : item.note
                }}</span>
              </td>
              <td
                class="cm-right cm-amount"
                :class="
                  delta(item, 'AVAILABLE') > 0
                    ? 'cm-green'
                    : delta(item, 'AVAILABLE') < 0
                      ? 'cm-red'
                      : 'cm-muted'
                "
              >
                {{ signed(delta(item, 'AVAILABLE')) }}
              </td>
              <td
                class="cm-right cm-amount"
                :class="
                  delta(item, 'FROZEN') > 0 ? 'cm-green' : delta(item, 'FROZEN') < 0 ? 'cm-red' : 'cm-muted'
                "
              >
                {{ signed(delta(item, 'FROZEN')) }}
              </td>
              <td class="cm-right cm-amount">¥{{ currency(item.availableAfter) }}</td>
              <td class="cm-date">
                {{ dateOnly(item.createdAt) }}<span class="cm-cell-sub">{{ clockOnly(item.createdAt) }}</span>
              </td>
              <td class="cm-right">
                <button class="cm-text-link" @click="selected = item">
                  详情<OutlineIcon name="next" :size="14" />
                </button>
              </td>
            </tr>
          </tbody>
        </table>
        <table v-else class="cm-wallet-table">
          <thead>
            <tr>
              <th>预留业务</th>
              <th>业务编号</th>
              <th class="cm-right">预留金额</th>
              <th>状态</th>
              <th>创建时间</th>
              <th>关联流水</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="item in reservations" :key="item.id">
              <td>{{ purposeName[item.purpose] }}</td>
              <td>{{ item.businessKey }}</td>
              <td class="cm-right cm-amount">¥{{ currency(item.amountFen) }}</td>
              <td>
                <span class="cm-status" :class="item.status === 'RESERVED' ? 'amber' : 'gray'">{{
                  item.status === 'RESERVED' ? '预留中' : item.status === 'SETTLED' ? '已结算' : '已释放'
                }}</span>
              </td>
              <td class="cm-date">{{ localTime(item.createdAt) }}</td>
              <td>
                <span class="cm-cell-sub">预留 #{{ item.reserveTransactionId }}</span
                ><span v-if="item.releaseTransactionId" class="cm-cell-sub"
                  >释放 #{{ item.releaseTransactionId }}</span
                >
              </td>
            </tr>
          </tbody>
        </table>
        <div v-if="!data?.items.length" class="cm-empty">
          <OutlineIcon :name="tab === 'transactions' ? 'wallet' : 'shield'" :size="36" />
          <h3>
            {{
              loading
                ? '正在读取记录…'
                : error
                  ? '记录暂不可用，请重试'
                  : tab === 'transactions'
                    ? '暂无资金流水'
                    : '暂无业务预留'
            }}
          </h3>
          <p v-if="!loading && !error">
            {{
              tab === 'transactions'
                ? '资金发生变化后，会在这里留下记录。'
                : '业务预留由相关业务建立或释放，异议期奖励不计入本人冻结余额。'
            }}
          </p>
        </div>
      </div>
      <CreatorPager v-if="data" v-bind="data" :busy="loading" @change="load" />
    </section>
    <p v-if="hasRole('OWNER')" class="cm-footnote">
      需要演示充值时，可前往<RouterLink to="/owner/wallet" target="_blank" rel="noopener" class="cm-text-link"
        >房东资金账户</RouterLink
      >。
    </p>
    <CreatorDrawer
      :open="!!selected"
      title="资金流水详情"
      :subtitle="selected ? `流水 #${selected.id} · ${walletKind[selected.kind]}` : ''"
      @close="selected = null"
      ><template v-if="selected"
        ><div class="cm-detail-pair">
          <span>关联业务</span><strong>{{ business(selected) }}</strong>
        </div>
        <div class="cm-detail-pair">
          <span>发生时间</span><strong>{{ localTime(selected.createdAt) }}</strong>
        </div>
        <h3 class="cm-detail-heading">本次资金变化</h3>
        <div v-for="bucket in ['AVAILABLE', 'FROZEN'] as const" :key="bucket" class="cm-detail-pair">
          <span>{{ bucket === 'AVAILABLE' ? '可用余额变动' : '冻结余额变动' }}</span
          ><strong :class="delta(selected, bucket) < 0 ? 'cm-red' : 'cm-green'"
            >{{ signed(delta(selected, bucket)) }} 元</strong
          >
        </div>
        <h3 class="cm-detail-heading">操作后账户余额</h3>
        <div class="cm-detail-pair">
          <span>可用余额</span><strong>¥{{ currency(selected.availableAfter) }}</strong>
        </div>
        <div class="cm-detail-pair">
          <span>冻结余额</span><strong>¥{{ currency(selected.frozenAfter) }}</strong>
        </div>
        <p class="cm-drawer-note">{{ selected.note }}</p>
        <p v-if="selected.kind === 'REVERSAL'" class="cm-body-copy">
          本次冲正以独立流水记录，原结算记录保留。
        </p></template
      ><template #footer
        ><button class="cm-button" @click="selected = null">关闭</button
        ><RouterLink
          v-if="selected && canViewReward(selected)"
          class="cm-button primary"
          :to="`/creator/rewards?rewardId=${rewardId(selected)}`"
          >查看关联奖励</RouterLink
        ></template
      ></CreatorDrawer
    >
  </section>
</template>
