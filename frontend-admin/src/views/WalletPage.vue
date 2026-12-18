<script setup lang="ts">
import { onMounted, ref, shallowRef } from 'vue'
import { useRoute } from 'vue-router'
import { request } from '../api'
import { localTime, money, type Page } from '../types'
import { queryId } from '../operations'
import { walletKind, purposeName, type WalletReconciliation, type WalletTransaction } from '../wallet'
import PaginationBar from '../components/PaginationBar.vue'

const id = ref(queryId(useRoute().query.userId))
const audit = shallowRef<WalletReconciliation>()
const records = shallowRef<Page<WalletTransaction>>()
const error = ref('')
const ledgerError = ref('')
const checking = ref(false)
const fetching = ref(false)
let revision = 0
async function history(page = 1) {
  const userId = audit.value?.userId
  if (!userId) return
  const current = ++revision
  fetching.value = true
  ledgerError.value = ''
  try {
    const data = await request<Page<WalletTransaction>>(
      '/api/admin/wallet/' + userId + '/transactions?page=' + page + '&size=10',
    )
    if (current === revision) records.value = data
  } catch (e) {
    if (current === revision) ledgerError.value = (e as Error).message
  } finally {
    if (current === revision) fetching.value = false
  }
}
async function check() {
  if (checking.value) return
  ++revision
  audit.value = records.value = undefined
  error.value = ledgerError.value = ''
  fetching.value = false
  const target = queryId(id.value)
  if (!target) {
    error.value = '请输入有效的用户编号'
    return
  }
  checking.value = true
  try {
    const result = await request<WalletReconciliation>('/api/admin/wallet/reconciliation/' + target)
    if (result.userId !== target) throw new Error('核对结果与用户编号不符，请重新核对')
    audit.value = result
    if (result.account.accountId) void history()
  } catch (e) {
    error.value = (e as Error).message
  } finally {
    checking.value = false
  }
}
onMounted(() => {
  if (id.value) void check()
})
</script>
<template>
  <section class="container page operations">
    <header class="page-heading">
      <div>
        <h1>管理员账本核对</h1>
        <p class="muted">只读核对指定用户的推广资金、冻结预留和全局账本平衡。所有金额均为模拟资金。</p>
      </div>
      <RouterLink class="button secondary" to="/service?tab=deposits">预约款流水</RouterLink>
    </header>
    <form class="op-filters" @submit.prevent="check">
      <label
        >用户ID<input
          type="number"
          inputmode="numeric"
          min="1"
          step="1"
          required
          v-model.number="id"
          :disabled="checking"
          placeholder="输入用户编号"
      /></label>
      <button :disabled="checking">{{ checking ? '正在核对…' : '核对账户' }}</button>
    </form>
    <p v-if="error" class="alert" role="alert">{{ error }}</p>
    <p v-else-if="checking" role="status" class="empty-state">正在核对账户与分录…</p>
    <div v-else-if="!audit" class="empty-state">
      <h2>选择要核对的账号</h2>
      <p>
        输入用户编号，或在<RouterLink to="/accounts">用户与角色</RouterLink>中选择<span class="action-name"
          >「核对资金」</span
        >。
      </p>
    </div>
    <template v-else>
      <section class="panel">
        <div class="row-between">
          <h2>
            <RouterLink :to="'/accounts?id=' + audit.userId">用户 #{{ audit.userId }}</RouterLink>
            <span class="hint">
              ·
              {{
                audit.account.accountId ? '资金账户 #' + audit.account.accountId : '尚未开立推广资金账户'
              }}</span
            >
          </h2>
          <strong
            :class="audit.consistent ? 'positive' : 'danger'"
            :role="audit.consistent ? 'status' : 'alert'"
            >{{ audit.consistent ? '账本核对一致' : '发现差异，请人工核查' }}</strong
          >
        </div>
        <dl class="amounts">
          <div>
            <dt>可用余额</dt>
            <dd>¥{{ money(audit.account.availableFen) }}</dd>
          </div>
          <div>
            <dt>可用分录合计</dt>
            <dd :class="{ danger: audit.account.availableFen !== audit.ledgerAvailableFen }">
              ¥{{ money(audit.ledgerAvailableFen) }}
            </dd>
          </div>
          <div>
            <dt>冻结余额</dt>
            <dd>¥{{ money(audit.account.frozenFen) }}</dd>
          </div>
          <div>
            <dt>冻结分录合计</dt>
            <dd :class="{ danger: audit.account.frozenFen !== audit.ledgerFrozenFen }">
              ¥{{ money(audit.ledgerFrozenFen) }}
            </dd>
          </div>
          <div>
            <dt>在途预留合计</dt>
            <dd :class="{ danger: audit.reservedFen !== audit.account.frozenFen }">
              ¥{{ money(audit.reservedFen) }}
            </dd>
          </div>
        </dl>
        <dl class="amounts">
          <div>
            <dt>全局不平衡交易</dt>
            <dd :class="{ danger: audit.unbalancedTransactions }">{{ audit.unbalancedTransactions }} 笔</dd>
          </div>
          <div>
            <dt>全局账户差异</dt>
            <dd :class="{ danger: audit.mismatchedAccounts }">{{ audit.mismatchedAccounts }} 户</dd>
          </div>
          <div>
            <dt>全局账户净额</dt>
            <dd :class="{ danger: audit.globalAccountNetFen }">¥{{ money(audit.globalAccountNetFen) }}</dd>
          </div>
        </dl>
      </section>
      <template v-if="audit.account.accountId">
        <h2>用户 #{{ audit.userId }} 的交易流水</h2>
        <p v-if="ledgerError" class="alert" role="alert">
          流水读取失败 · {{ ledgerError }} <button class="text-button" @click="history()">重新读取</button>
        </p>
        <p v-else-if="fetching" role="status" class="empty-state">正在读取分录…</p>
        <template v-else-if="records?.items.length">
          <div class="op-list">
            <article class="ledger-row" v-for="tx in records.items" :key="tx.id">
              <div>
                <h2>{{ walletKind[tx.kind] || tx.kind }} · 流水 #{{ tx.id }}</h2>
                <p class="hint">
                  {{ localTime(tx.createdAt) }} · {{ purposeName[tx.businessType] ?? tx.businessType }}
                </p>
                <p>{{ tx.note }}</p>
              </div>
              <div class="ledger-amount">
                <strong>¥{{ money(tx.amountFen) }}</strong>
                <p class="hint">可用 ¥{{ money(tx.availableAfter) }} · 冻结 ¥{{ money(tx.frozenAfter) }}</p>
              </div>
              <details>
                <summary>查看分录与业务编号</summary>
                <p class="hint">业务编号　{{ tx.businessKey }}</p>
                <p v-for="(entry, index) in tx.entries" :key="index">
                  {{ entry.bucket === 'AVAILABLE' ? '可用' : '冻结' }}　{{ entry.deltaFen > 0 ? '+' : ''
                  }}{{ money(entry.deltaFen) }} 元　变动后 ¥{{ money(entry.balanceAfter) }}
                </p>
              </details>
            </article>
          </div>
          <PaginationBar :page="records.page" :size="records.size" :total="records.total" @change="history" />
        </template>
        <p v-else class="empty-state">该账户尚无资金流水。</p>
      </template>
    </template>
  </section>
</template>
