<script setup lang="ts">
import { ref } from 'vue'
import { useRoute } from 'vue-router'
import { post, requiresDecisionReload } from '../api'
import { localTime } from '../types'
import PaginationBar from '../components/PaginationBar.vue'
import { queryId, useAdminQueue, type ModeratedPost } from '../operations'

const route = useRoute()
const id = ref(queryId(route.query.id))
const cooperation = ref(queryId(route.query.cooperationId))
const status = ref(
  ['PUBLIC', 'HIDDEN'].includes(String(route.query.status)) ? String(route.query.status) : '',
)
const { result, loading, error, load } = useAdminQueue<ModeratedPost>('/api/admin/posts', () => ({
  id: id.value,
  cooperationId: cooperation.value,
  status: status.value,
}))
const busy = ref(false)
const selected = ref<ModeratedPost>()
const dialog = ref<HTMLDialogElement>()
const reason = ref('')
const notice = ref('')
const decisionError = ref('')
const stale = ref(false)
const photo = ref<HTMLDialogElement>()
const imageId = ref(0)
function preview(file: number) {
  imageId.value = file
  photo.value?.showModal()
}
function ask(item: ModeratedPost) {
  if (busy.value || stale.value || item.status !== 'PUBLIC') return
  selected.value = item
  reason.value = notice.value = decisionError.value = ''
  dialog.value?.showModal()
}
async function afterClose() {
  if (!stale.value) return
  selected.value = undefined
  await load(result.value.page)
  stale.value = false
}
async function hide() {
  const item = selected.value
  if (!item || busy.value || stale.value) return
  if (reason.value.trim().length < 5) {
    decisionError.value = '请填写至少 5 字的处理依据'
    return
  }
  busy.value = true
  try {
    await post('/api/posts/' + item.id + '/hide', { version: item.version, reason: reason.value.trim() })
    dialog.value?.close()
    notice.value = '帖子 #' + item.id + ' 已隐藏，审核记录已保存'
    const page = result.value.page
    await load(status.value === 'PUBLIC' && result.value.items.length === 1 && page > 1 ? page - 1 : page)
  } catch (e) {
    stale.value = requiresDecisionReload(e)
    decisionError.value = (e as Error).message
  } finally {
    busy.value = false
  }
}
</script>
<template>
  <section class="container page operations">
    <header class="page-heading">
      <div>
        <h1>社区帖子</h1>
        <p class="muted">按帖子或推广合作编号核对内容，违规处理将记入操作审计。</p>
      </div>
      <RouterLink class="button secondary" to="/service?tab=cases">查看举报</RouterLink>
    </header>
    <form class="op-filters" @submit.prevent="load()">
      <label
        >帖子编号<input type="number" v-model.number="id" step="1" min="1" placeholder="全部帖子"
      /></label>
      <label
        >合作编号<input type="number" v-model.number="cooperation" step="1" min="1" placeholder="全部合作"
      /></label>
      <label
        >可见状态<select v-model="status">
          <option value="">全部状态</option>
          <option value="PUBLIC">公开</option>
          <option value="HIDDEN">已隐藏</option>
        </select></label
      >
      <button :disabled="loading">筛选帖子</button>
    </form>
    <p v-if="notice" class="quiet-note" role="status">{{ notice }}</p>
    <p v-if="error" class="alert" role="alert">
      {{ error }} <button class="text-button" @click="load()">重新加载</button>
    </p>
    <p v-else-if="loading" class="empty-state" role="status">正在读取帖子…</p>
    <template v-else>
      <p v-if="!result.items.length" class="empty-state">暂无符合条件的帖子，请核对编号或调整可见状态。</p>
      <div v-else class="op-list">
        <article v-for="item in result.items" :key="item.id" class="moderation-row">
          <div>
            <h2>{{ item.title }} <span v-if="item.status === 'HIDDEN'" class="badge">已隐藏</span></h2>
            <p class="hint">
              帖子 #{{ item.id }} ·
              <RouterLink :to="'/accounts?id=' + item.authorUserId">{{ item.author }}</RouterLink> ·
              {{ localTime(item.createdAt) }}
            </p>
            <p class="post-body">{{ item.body }}</p>
            <div class="post-photos" v-if="item.status === 'PUBLIC' && item.photoFileIds.length">
              <button
                v-for="(file, i) in item.photoFileIds"
                :key="file"
                @click="preview(file)"
                :aria-label="'查看帖子 #' + item.id + ' 配图 ' + (i + 1)"
              >
                <img loading="lazy" :src="'/api/files/' + file + '/content'" :alt="'配图 ' + (i + 1)" />
              </button>
            </div>
            <p v-if="item.hiddenReason" class="quiet-note">隐藏依据　{{ item.hiddenReason }}</p>
          </div>
          <div class="op-actions">
            <RouterLink v-if="item.cooperationId" :to="'/cooperations?id=' + item.cooperationId"
              >合作 #{{ item.cooperationId }}</RouterLink
            >
            <button
              class="secondary danger small"
              v-if="item.status === 'PUBLIC'"
              :disabled="busy"
              @click="ask(item)"
            >
              隐藏帖子
            </button>
          </div>
        </article>
      </div>
      <PaginationBar :page="result.page" :size="result.size" :total="result.total" @change="load" />
    </template>
    <dialog class="image-dialog" ref="photo" aria-label="社区配图预览" @close="imageId = 0">
      <button class="secondary" @click="photo?.close()">关闭预览</button>
      <img v-if="imageId" :src="'/api/files/' + imageId + '/content'" alt="帖子配图" />
    </dialog>
    <dialog
      class="op-dialog"
      ref="dialog"
      aria-labelledby="hide-heading"
      @close="afterClose"
      @cancel="busy && $event.preventDefault()"
    >
      <form v-if="selected" class="form-stack" @submit.prevent="hide">
        <h2 id="hide-heading">隐藏帖子 #{{ selected.id }}</h2>
        <strong>{{ selected.title }}</strong>
        <p>帖子将从社区公开列表移除，历史推广归属保留。提交前请核实举报依据。</p>
        <label
          >隐藏原因<textarea
            v-model="reason"
            :disabled="busy || stale"
            required
            minlength="5"
            maxlength="500"
            placeholder="请填写核查事实及处理依据"
          ></textarea>
        </label>
        <p v-if="decisionError" role="alert" class="alert">{{ decisionError }}</p>
        <div class="op-actions">
          <button type="button" class="secondary" :disabled="busy" @click="dialog?.close()">
            {{ stale ? '重新核对帖子' : '取消' }}
          </button>
          <button v-if="!stale" :disabled="busy">{{ busy ? '处理中…' : '确认隐藏' }}</button>
        </div>
      </form>
    </dialog>
  </section>
</template>
