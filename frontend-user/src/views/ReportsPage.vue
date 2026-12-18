<script lang="ts" setup>
import { computed, onMounted, onScopeDispose, ref } from 'vue'
import { useRoute } from 'vue-router'
import { post, request, user } from '../api'
import { positiveId } from '../business-notices'
import { emptyPage } from '../journey'
import { localTime, type Page } from '../types'
import FileUploader from '../components/FileUploader.vue'
import MaterialPreview from '../components/MaterialPreview.vue'
import PaginationBar from '../components/PaginationBar.vue'

const subjects = { POST: '社区帖子', BOOKING: '看房预约', INTENT: '成交意向', REWARD: '推荐奖励' }
type Subject = keyof typeof subjects
interface Report {
  id: number
  reporterUserId: number
  subjectType: Subject
  subjectId: number
  reason: string
  evidenceFileIds: number[]
  status: 'OPEN' | 'CLOSED'
  resolution: string | null
  createdAt: string
}

const route = useRoute()
const subject = route.query.subjectType
const subjectType = ref<Subject>(
  typeof subject === 'string' && Object.hasOwn(subjects, subject) ? (subject as Subject) : 'POST',
)
const subjectId = ref(String(positiveId(route.query.subjectId) || ''))
const detail = positiveId(route.query.id)
const reason = ref('')
const files = ref<number[]>([])
const uploading = ref(false)
const submitting = ref(false)
const error = ref('')
const submitted = ref(0)
const history = ref(emptyPage<Report>())
const reading = ref(false)
const readError = ref('')
const canSubmit = computed(
  () => positiveId(subjectId.value) && reason.value.trim().length >= 10 && !uploading.value && !submitting.value,
)
let sequence = 0
let requested = 1
let alive = true
const endpoint = '/api/me/support-cases'

async function load(page = requested) {
  const current = ++sequence
  requested = page
  readError.value = ''
  reading.value = true
  try {
    const result = detail
      ? { items: [await request<Report>(endpoint + '/' + detail)], page: 1, size: 1, total: 1 }
      : await request<Page<Report>>(endpoint + '?page=' + page + '&size=8')
    if (result.items.some((r) => r.reporterUserId !== user.value?.id || (detail && r.id !== detail)))
      throw new Error('无法查看这条记录，请返回本人的举报与投诉列表。')
    if (current === sequence) history.value = result
  } catch (e) {
    if (current === sequence) readError.value = (e as Error).message
  } finally {
    if (current === sequence) reading.value = false
  }
}
async function submit() {
  if (!canSubmit.value) return
  submitting.value = true
  error.value = ''
  submitted.value = 0
  try {
    const result = await post<Report>('/api/support-cases', {
      subjectType: subjectType.value,
      subjectId: positiveId(subjectId.value),
      reason: reason.value.trim(),
      evidenceFileIds: files.value,
    })
    if (!alive || result.reporterUserId !== user.value?.id) return
    submitted.value = result.id
    reason.value = ''
    files.value = []
    await load(1)
  } catch (e) {
    error.value = (e as Error).message
  } finally {
    submitting.value = false
  }
}
onMounted(() => load())
onScopeDispose(() => {
  alive = false
  sequence++
})
</script>

<template>
  <section class="container page reports-page">
    <header class="reports-heading">
      <h1>举报与投诉</h1>
      <RouterLink v-if="detail" to="/reports" class="text-link">返回全部记录</RouterLink>
      <RouterLink v-else to="/orders" class="text-link">查看我的订单</RouterLink>
    </header>
    <div class="reports-content" :class="{ 'is-detail': detail }">
      <form v-if="!detail" @submit.prevent="submit">
        <h2>提交问题</h2>
        <p class="muted">平台会核对你提供的记录和凭证。如需冻结结算或发起退款，请在原业务页面办理。</p>
        <fieldset :disabled="submitting">
          <div class="reports-target">
            <label>问题类型
              <select v-model="subjectType">
                <option v-for="(name, type) in subjects" :key="type" :value="type">{{ name }}</option>
              </select>
            </label>
            <label>{{ subjects[subjectType] }}编号
              <input v-model.trim="subjectId" inputmode="numeric" required maxlength="16" pattern="[1-9][0-9]*"
                placeholder="填写数字编号" />
            </label>
          </div>
          <label>问题说明
            <textarea v-model="reason" required rows="5" minlength="10" maxlength="1000" aria-describedby="report-guidance"
              placeholder="请说明发生时间、具体情况和希望平台协助处理的问题。" />
          </label>
          <p id="report-guidance" class="reports-limit">至少 10 个字<span>{{ reason.trim().length }} / 1000</span></p>
          <FileUploader v-model="files" label="添加凭证（选填，最多 3 张）" purpose="LEASE_EVIDENCE"
            :max="3" @busy="uploading = $event">
            <template #file="{ id }"><MaterialPreview :id="id" /></template>
          </FileUploader>
          <p class="hint">凭证只用于平台核查。请遮盖与问题无关的身份证号、银行卡号等个人信息。</p>
        </fieldset>
        <p v-if="error" role="alert" class="alert">{{ error }}</p>
        <p v-if="submitted" role="status" class="quiet-note">已收到你的反馈，工单 #{{ submitted }}。可在我的记录中查看进度。</p>
        <button type="submit" :disabled="!canSubmit">
          {{ submitting ? '正在提交…' : uploading ? '正在上传凭证…' : subjectType === 'POST' ? '提交举报' : '提交投诉' }}
        </button>
      </form>
      <section aria-label="我的记录">
        <header class="reports-heading">
          <h2>{{ detail ? '工单详情' : '我的记录' }}</h2>
          <button type="button" class="text-button" :disabled="reading" @click="load()">刷新记录</button>
        </header>
        <p v-if="reading" role="status">正在读取记录…</p>
        <p v-else-if="readError" role="alert" class="alert">
          {{ readError }} <button class="text-button" @click="load()">重试</button>
        </p>
        <p v-else-if="!history.items.length" class="muted">还没有举报或投诉。提交后可在这里查看核查进度和处理结果。</p>
        <template v-else>
          <details v-for="item in history.items" :key="item.id" :open="detail === item.id || submitted === item.id">
            <summary>
              <strong>{{ subjects[item.subjectType] }} #{{ item.subjectId }}</strong>
              <span :class="{ closed: item.status === 'CLOSED' }">{{ item.status === 'CLOSED' ? '已结案' : '待核查' }}</span>
              <small>工单 #{{ item.id }}　{{ localTime(item.createdAt) }}</small>
            </summary>
            <p class="reports-reason">{{ item.reason }}</p>
            <MaterialPreview v-for="id in item.evidenceFileIds" :id="id" :key="id" />
            <div v-if="item.resolution" class="reports-resolution">
              <strong>平台处理结果</strong>
              <p class="reports-reason">{{ item.resolution }}</p>
            </div>
          </details>
          <PaginationBar v-bind="{ page: history.page, size: history.size, total: history.total }" @change="load" />
        </template>
      </section>
    </div>
  </section>
</template>

<style scoped>
.reports-page {
  width: min(1080px, calc(100% - 64px));
  color: var(--theme-text, #192e2b);
  overflow-wrap: anywhere;
}
.reports-heading, .reports-limit {
  display: flex;
  justify-content: space-between;
  align-items: baseline;
  flex-wrap: wrap;
  gap: 10px;
}
h1, h2 { margin: 0; }
h1 { font-size: 28px; }
h2 { font-size: 19px; }
.reports-content {
  display: grid;
  grid-template-columns: 1.1fr 1fr;
  gap: 48px;
  padding-top: 24px;
  margin-top: 18px;
  border-top: 1px solid var(--theme-border, #e2ebe9);
}
.reports-content.is-detail { display: block; max-width: 720px; }
.reports-content > *, fieldset { min-width: 0; }
fieldset { margin: 24px 0 16px; padding: 0; border: 0; }
.reports-target { display: grid; grid-template-columns: 1fr 1.2fr; gap: 16px; margin-bottom: 18px; }
label { display: grid; gap: 6px; font-weight: 600; min-width: 0; }
input, select, textarea { width: 100%; min-width: 0; font-weight: 400; }
.reports-limit, summary small { color: var(--theme-muted, #60716e); font-size: 13px; }
.reports-limit { margin: 5px 0 18px; }
details { padding: 16px 0; border-bottom: 1px solid var(--theme-border, #e2ebe9); }
summary { cursor: pointer; padding: 6px 0; }
summary small { display: block; margin-top: 6px; }
summary span { float: right; font-size: 13px; color: var(--theme-warning, #98641b); }
summary .closed { color: var(--theme-accent, #105f58); }
.reports-reason { white-space: pre-wrap; margin: 10px 0; }
.reports-resolution { margin-top: 12px; padding: 15px; background: var(--theme-accent-soft, #edf7f4); border-left: 3px solid var(--theme-accent, #147d73); }
.reports-resolution p { margin-bottom: 0; }
@media (max-width: 1060px) {
  .reports-content { grid-template-columns: minmax(0, 1fr); gap: 32px; }
}
@media (max-width: 700px) {
  .reports-page { width: calc(100% - 32px); }
  h1 { font-size: 23px; }
  .reports-target { gap: 10px; }
  button[type=submit] { width: 100%; }
}
</style>
