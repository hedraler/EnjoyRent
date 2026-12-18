<script setup lang="ts">
import { nextTick, ref } from 'vue'
import { useRoute } from 'vue-router'
import { put, requiresDecisionReload } from '../api'
import { localTime } from '../types'
import { queryId, useAdminQueue, type Account } from '../operations'
import PaginationBar from '../components/PaginationBar.vue'
const roleNames: Record<string, string> = {
  TENANT: '租客',
  OWNER: '房东',
  CREATOR: '创作者',
  ADMIN: '管理员',
}
const role = ref('')
const status = ref('')
const id = ref<number | undefined>(queryId(useRoute().query.id))
const { result, loading, error, load } = useAdminQueue<Account>('/api/admin/accounts', () => ({
  role: role.value,
  enabled: status.value,
  id: id.value,
}))
const dialog = ref<HTMLDialogElement>()
const selected = ref<Account>()
const reason = ref('')
const busy = ref(false)
const message = ref('')
const promptError = ref('')
const conflict = ref(false)
async function ask(account: Account) {
  if (busy.value || conflict.value || account.roles.includes('ADMIN')) return
  selected.value = account
  conflict.value = false
  promptError.value = reason.value = message.value = ''
  await nextTick()
  dialog.value?.showModal()
}
async function afterClose() {
  if (!conflict.value) return
  selected.value = undefined
  await load(result.value.page)
  conflict.value = false
}
async function decide() {
  const target = selected.value
  if (!target || busy.value || conflict.value) return
  promptError.value = ''
  if (reason.value.trim().length < 5) {
    promptError.value = '请填写至少 5 字的处理依据'
    return
  }
  busy.value = true
  try {
    await put<Account>('/api/admin/accounts/' + target.id + '/status', {
      enabled: !target.enabled,
      revision: target.revision,
      reason: reason.value.trim(),
    })
    dialog.value?.close()
    message.value = target.username + (target.enabled ? ' 已停用，原登录已撤销' : ' 已启用，请重新登录')
    await load(
      status.value && result.value.items.length === 1 && result.value.page > 1
        ? result.value.page - 1
        : result.value.page,
    )
  } catch (e) {
    conflict.value = requiresDecisionReload(e)
    promptError.value = (e as Error).message
  } finally {
    busy.value = false
  }
}
</script>
<template>
  <section class="container page operations">
    <header class="page-heading">
      <div>
        <h1>用户与角色</h1>
        <p class="muted">房东和创作者通过资质审核开通。管理员由独立授权流程管理。</p>
      </div>
      <RouterLink class="button secondary" to="/admin">前往审核</RouterLink>
    </header>
    <form class="op-filters" @submit.prevent="load()">
      <label
        >用户编号<input type="number" min="1" step="1" v-model.number="id" placeholder="全部用户"
      /></label>
      <label
        >角色<select v-model="role">
          <option value="">全部角色</option>
          <option v-for="(name, key) in roleNames" :value="key" :key="key">{{ name }}</option>
        </select></label
      >
      <label
        >账号状态<select v-model="status">
          <option value="">全部状态</option>
          <option value="true">已启用</option>
          <option value="false">已停用</option>
        </select></label
      >
      <button :disabled="loading">筛选用户</button>
    </form>
    <p v-if="message" role="status" class="quiet-note">{{ message }}</p>
    <p v-if="error" role="alert" class="alert">
      {{ error }} <button class="text-button" @click="load()">重新加载</button>
    </p>
    <p v-else-if="loading" role="status" class="empty-state">正在读取用户…</p>
    <template v-else>
      <p v-if="!result.items.length" class="empty-state">没有符合条件的账号，请调整编号或筛选项。</p>
      <div v-else class="op-list">
        <article v-for="account in result.items" :key="account.id" class="op-row">
          <div>
            <h2>{{ account.username }}</h2>
            <span class="hint">#{{ account.id }} · 注册于 {{ localTime(account.createdAt) }}</span>
          </div>
          <div class="role-set">
            <span v-for="access in account.roles" :key="access">{{ roleNames[access] ?? access }}</span>
          </div>
          <strong :class="account.enabled ? 'positive' : 'danger'">{{
            account.enabled ? '已启用' : '已停用'
          }}</strong>
          <div class="op-actions">
            <RouterLink :to="'/wallet?userId=' + account.id">核对资金</RouterLink>
            <RouterLink
              v-if="account.roles.includes('OWNER') || account.roles.includes('CREATOR')"
              :to="'/cooperations?userId=' + account.id"
              >推广合作</RouterLink
            >
            <button
              v-if="!account.roles.includes('ADMIN')"
              type="button"
              :class="['small', 'secondary', { danger: account.enabled }]"
              @click="ask(account)"
            >
              {{ account.enabled ? '停用' : '启用' }}
            </button>
          </div>
        </article>
      </div>
      <PaginationBar v-bind="{ page: result.page, size: result.size, total: result.total }" @change="load" />
    </template>
    <dialog
      class="op-dialog"
      ref="dialog"
      aria-labelledby="account-title"
      @close="afterClose"
      @cancel="busy && $event.preventDefault()"
    >
      <form v-if="selected" class="form-stack" @submit.prevent="decide">
        <h2 id="account-title">{{ selected.enabled ? '停用' : '启用' }}账号 {{ selected.username }}</h2>
        <p>更改状态将撤销该账号在所有设备上的登录，并保存本次审计记录。</p>
        <label
          >处理依据<textarea
            autofocus
            required
            minlength="5"
            maxlength="500"
            :disabled="busy || conflict"
            v-model="reason"
            placeholder="至少 5 个字，请勿填写敏感证件信息"
          ></textarea>
        </label>
        <p v-if="promptError" role="alert" class="alert">{{ promptError }}</p>
        <div class="op-actions">
          <button v-if="!conflict" class="secondary" type="button" :disabled="busy" @click="dialog?.close()">
            取消
          </button>
          <button v-if="conflict" type="button" @click="dialog?.close()">重新核对账号</button>
          <button v-else :disabled="busy">
            {{ busy ? '提交中…' : selected.enabled ? '确认停用' : '确认启用' }}
          </button>
        </div>
      </form>
    </dialog>
  </section>
</template>
