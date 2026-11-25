<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { hasRole, post, request, user } from '../api'
import { localTime, money, type Page } from '../types'
import {
  beginTopUp,
  clearPending,
  purposeName,
  readPending,
  walletKind,
  type PendingTopUp,
  type TopUpOptions,
  type WalletReconciliation,
  type WalletReservation,
  type WalletSummary,
  type WalletTransaction,
} from '../wallet'
import PaginationBar from '../components/PaginationBar.vue'
const router = useRouter()
const userId = user.value?.id ?? 0
const summary = ref<WalletSummary>({
  accountId: null,
  currency: 'CNY',
  availableFen: 0,
  frozenFen: 0,
  version: 0,
})
const history = ref<Page<WalletTransaction>>({ items: [], page: 1, size: 10, total: 0 })
const reservations = ref<Page<WalletReservation>>({ items: [], page: 1, size: 10, total: 0 })
const options = ref<TopUpOptions>({ enabled: false, packages: [] })
const pending = ref<PendingTopUp | null>(readPending(userId)),
  selected = ref('SMALL')
const receipt = ref<WalletTransaction | null>(null),
  error = ref(''),
  actionError = ref(''),
  loading = ref(false),
  busy = ref(false),
  ready = ref(false)
const auditUser = ref<number | null>(null),
  audit = ref<WalletReconciliation | null>(null),
  auditError = ref(''),
  auditBusy = ref(false)
let generation = 0
async function load(transactionPage = 1, reservationPage = 1) {
  if (!userId) {
    await router.replace({ path: '/login', query: { redirect: '/wallet' } })
    return
  }
  const current = ++generation
  loading.value = true
  error.value = ''
  ready.value = false
  try {
    const [balance, transactions, holds, capabilities] = await Promise.all([
      request<WalletSummary>('/api/wallet'),
      request<Page<WalletTransaction>>(`/api/wallet/transactions?page=${transactionPage}&size=10`),
      request<Page<WalletReservation>>(`/api/wallet/reservations?page=${reservationPage}&size=10`),
      request<TopUpOptions>('/api/wallet/top-up-options'),
    ])
    if (current !== generation) return
    summary.value = balance
    history.value = transactions
    reservations.value = holds
    options.value = capabilities
    ready.value = true
  } catch (e) {
    if (current === generation) error.value = (e as Error).message
  } finally {
    if (current === generation) loading.value = false
  }
}
/** 只有服务端确认本次结果后才允许创建下一次充值意图。 */
async function accept(result: WalletTransaction, original: PendingTopUp) {
  clearPending(userId, original.requestId)
  pending.value = null
  receipt.value = result
  await load()
}
async function topUp() {
  if (busy.value || !options.value.enabled || !hasRole('OWNER')) return
  busy.value = true
  actionError.value = ''
  try {
    // 另一个标签页可能已发起充值，先复用持久化的待确认操作。
    const continuing = Boolean(pending.value)
    const operation = pending.value ?? (await beginTopUp(userId, selected.value))
    pending.value = operation
    if (!continuing && operation.packageCode !== selected.value)
      throw new Error('另一个页面已有待确认充值，请先确认该次结果')
    const result = await post<WalletTransaction>('/api/demo/wallet/top-ups', operation)
    await accept(result, operation)
  } catch (e) {
    actionError.value = (e as Error).message
  } finally {
    busy.value = false
  }
}
async function confirm() {
  const operation = pending.value ?? readPending(userId)
  if (!operation || busy.value) return
  busy.value = true
  actionError.value = ''
  try {
    await accept(await request<WalletTransaction>(`/api/wallet/top-ups/${operation.requestId}`), operation)
  } catch (e) {
    actionError.value = (e as Error).message
  } finally {
    busy.value = false
  }
}
function nextTopUp() {
  receipt.value = null
  pending.value = readPending(userId)
  actionError.value = ''
}
async function reconcile() {
  if (!auditUser.value || !Number.isSafeInteger(auditUser.value) || auditUser.value < 1) {
    auditError.value = '请输入有效用户ID'
    return
  }
  auditBusy.value = true
  auditError.value = ''
  audit.value = null
  try {
    audit.value = await request<WalletReconciliation>(`/api/admin/wallet/reconciliation/${auditUser.value}`)
  } catch (e) {
    auditError.value = (e as Error).message
  } finally {
    auditBusy.value = false
  }
}
onMounted(() => load())
const ledgerTab = ref('transactions')
</script>
<template>
  <section class="container page wallet-page">
    <div class="section-title">
      <div>
        <h1>推广资金</h1>
        <p class="muted">查看可用余额、资金预留和每笔资金变动。</p>
      </div>
      <button class="secondary" :disabled="loading || busy" @click="load(history.page, reservations.page)">
        刷新账户
      </button>
    </div>
    <p class="quiet-note">此账户用于推广奖励资金，与50元预约款分开。当前为模拟资金，不支持真实支付或提现。</p>
    <div v-if="error" class="alert" role="alert">
      {{ error }} <button class="text-button" @click="load()">重新读取</button>
    </div>
    <p v-if="loading" class="empty-state">正在读取资金记录…</p>
    <template v-if="ready"
      ><div class="wallet-balances">
        <article class="panel balance-card">
          <span class="muted">可用余额</span><strong>¥{{ money(summary.availableFen) }}</strong>
          <p class="hint">可用于后续奖励资金预留</p>
        </article>
        <article class="panel balance-card">
          <span class="muted">冻结余额</span><strong>¥{{ money(summary.frozenFen) }}</strong>
          <p class="hint">由有效业务预留组成</p>
        </article>
        <article class="panel balance-card">
          <span class="muted">账户总额</span
          ><strong>¥{{ money(summary.availableFen + summary.frozenFen) }}</strong>
          <p class="hint">可用余额与冻结余额之和</p>
        </article>
      </div>

      <div class="wallet-workspace">
        <div class="wallet-ledger">
          <div class="page-tabs" aria-label="资金记录分类">
            <button :aria-pressed="ledgerTab === 'transactions'" @click="ledgerTab = 'transactions'">
              资金流水</button
            ><button :aria-pressed="ledgerTab === 'reservations'" @click="ledgerTab = 'reservations'">
              业务预留
            </button>
          </div>
          <section v-if="ledgerTab === 'transactions'" class="panel wallet-ledger-panel">
            <div class="row-between">
              <h2>资金流水</h2>
              <span class="hint">共 {{ history.total }} 笔</span>
            </div>
            <p v-if="!history.items.length" class="muted">暂无流水。资金发生变化后，会在这里留下记录。</p>
            <article v-for="item in history.items" :key="item.id" class="wallet-transaction">
              <div class="row-between">
                <div>
                  <strong>{{ walletKind[item.kind] }}</strong>
                  <p class="hint">流水 #{{ item.id }} · {{ localTime(item.createdAt) }}</p>
                </div>
                <span class="wallet-amount"
                  >{{ item.kind === 'RESERVE' ? '预留 ' : '' }}¥{{ money(item.amountFen) }}</span
                >
              </div>
              <p>{{ item.note }}</p>
              <div class="wallet-entry-list">
                <span v-for="entry in item.entries" :key="entry.bucket"
                  >{{ entry.bucket === 'AVAILABLE' ? '可用' : '冻结' }}
                  {{ entry.deltaFen > 0 ? '+' : '−' }}¥{{ money(Math.abs(entry.deltaFen)) }}</span
                >
              </div>
              <p class="hint">
                操作后可用 ¥{{ money(item.availableAfter) }}，冻结 ¥{{ money(item.frozenAfter) }}
              </p>
            </article>
            <PaginationBar
              :page="history.page"
              :size="history.size"
              :total="history.total"
              @change="load($event, reservations.page)"
            />
          </section>
          <section v-else class="panel wallet-ledger-panel">
            <h2>业务预留</h2>
            <p v-if="!reservations.items.length" class="muted">
              暂无预留。后续预约与租赁业务会自动建立或释放资金预留。
            </p>
            <article v-for="item in reservations.items" :key="item.id" class="wallet-transaction">
              <div class="row-between">
                <div>
                  <strong>{{ purposeName[item.purpose] }}</strong>
                  <p class="hint">业务 {{ item.businessKey }} · {{ localTime(item.createdAt) }}</p>
                </div>
                <span class="badge" :class="{ approved: item.status === 'RELEASED' }">{{
                  item.status === 'RESERVED' ? '预留中' : item.status === 'SETTLED' ? '已结算' : '已释放'
                }}</span>
              </div>
              <p>
                ¥{{ money(item.amountFen) }} · 预留流水 #{{ item.reserveTransactionId
                }}<template v-if="item.releaseTransactionId">
                  · 释放流水 #{{ item.releaseTransactionId }}</template
                >
              </p>
            </article>
            <PaginationBar
              :page="reservations.page"
              :size="reservations.size"
              :total="reservations.total"
              @change="load(history.page, $event)"
            />
          </section>
        </div>
        <aside class="wallet-tools">
          <section class="panel">
            <div class="row-between">
              <h2>演示充值</h2>
              <span class="badge">模拟资金</span>
            </div>
            <p v-if="!options.enabled" class="muted">当前环境未开放模拟充值。</p>
            <p v-else-if="!hasRole('OWNER')" class="muted">
              完成房东身份认证后，可以在演示环境体验推广资金充值。
            </p>
            <div v-if="receipt" role="status" class="wallet-receipt">
              <h3>模拟充值已确认</h3>
              <p>本次金额 ¥{{ money(receipt.amountFen) }} · 流水 #{{ receipt.id }}</p>
              <button
                v-if="options.enabled && hasRole('OWNER')"
                class="secondary"
                :disabled="busy"
                @click="nextTopUp"
              >
                进行下一次模拟充值
              </button>
            </div>
            <template v-else
              ><div v-if="pending" class="quiet-note">
                <strong>本次充值结果待确认</strong>
                <p>请先确认结果，避免重复充值。刷新或重新登录后，本次操作仍会保留。</p>
                <div class="actions">
                  <button :disabled="busy" @click="confirm">确认充值结果</button
                  ><button
                    v-if="options.enabled && hasRole('OWNER')"
                    class="secondary"
                    :disabled="busy"
                    @click="topUp"
                  >
                    重试本次模拟充值
                  </button>
                </div>
              </div>
              <form
                v-else-if="options.enabled && hasRole('OWNER')"
                class="wallet-topup"
                @submit.prevent="topUp"
              >
                <fieldset :disabled="busy">
                  <legend>选择模拟充值金额</legend>
                  <div class="wallet-packages">
                    <label v-for="option in options.packages" :key="option.code"
                      ><input v-model="selected" type="radio" name="topup-package" :value="option.code" />{{
                        option.label
                      }}</label
                    >
                  </div>
                </fieldset>
                <button :disabled="busy">{{ busy ? '正在确认…' : '模拟充值' }}</button>
              </form></template
            >
            <p v-if="actionError" role="alert" class="error">{{ actionError }}</p>
          </section>
        </aside>
      </div>
    </template>
    <details v-if="hasRole('ADMIN')" class="panel wallet-audit">
      <summary>管理员账本核对</summary>
      <h2>账本核对</h2>
      <p class="muted">只读检查余额、有效预留与分录是否一致，不会自动修改账户。</p>
      <form class="wallet-audit-form" @submit.prevent="reconcile">
        <label>用户ID<input v-model.number="auditUser" type="number" required min="1" step="1" /></label
        ><button :disabled="auditBusy">{{ auditBusy ? '核对中…' : '核对账户' }}</button>
      </form>
      <p v-if="auditError" role="alert" class="error">{{ auditError }}</p>
      <div v-if="audit" class="quiet-note">
        <strong>{{ audit.consistent ? '核对一致' : '发现差异，请人工核查' }}</strong>
        <p>
          用户 #{{ audit.userId }} · 可用分录净额 ¥{{ money(audit.ledgerAvailableFen) }} · 冻结分录净额 ¥{{
            money(audit.ledgerFrozenFen)
          }}
          · 有效预留 ¥{{ money(audit.reservedFen) }}
        </p>
        <p>
          全局分录不平衡 {{ audit.unbalancedTransactions }} 笔 · 投影或预留不一致
          {{ audit.mismatchedAccounts }} 个账户 · 账户总净额 {{ audit.globalAccountNetFen }} 分
        </p>
      </div>
    </details>
  </section>
</template>
