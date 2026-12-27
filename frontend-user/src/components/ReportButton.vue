<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { post, user } from '../api'
import { subjects, type Receipt, type Subject } from '../cases'
import AccountDialog from './AccountDialog.vue'
import FileUploader from './FileUploader.vue'
import MaterialPreview from './MaterialPreview.vue'
import OutlineIcon from './OutlineIcon.vue'

const props = defineProps<{ subject: Subject; id: number; unitId?: number; summary?: string }>()
const route = useRoute(), router = useRouter()
const opened = ref(false), sending = ref(false), uploading = ref(false)
const files = ref<number[]>([])
const reason = ref(''), error = ref('')
const receipt = ref<Receipt>()
const ready = computed(() => reason.value.trim().length >= 10 && !uploading.value && !sending.value)
const key = computed(() => [props.subject, props.id, props.unitId || 0].join('-'))
let requestId = ''
let payload = ''
let epoch = 0
function reset() {
  epoch++
  reason.value = error.value = requestId = payload = ''
  receipt.value = undefined
  files.value = []
  opened.value = sending.value = uploading.value = false
}
watch([key, () => user.value?.id], reset, { flush: 'sync' })
onBeforeUnmount(() => { epoch++ })
function start() {
  if (user.value) {
    opened.value = true
    return
  }
  const target = props.subject === 'POST' ? { path: '/posts/' + props.id, query: { complaint: key.value } }
    : { path: route.path, query: { ...route.query, complaint: key.value } }
  void router.push({ path: '/login', query: { redirect: router.resolve(target).fullPath } })
}
onMounted(() => {
  if (route.query.complaint === key.value && user.value) opened.value = true
})
function close() {
  if (sending.value || uploading.value) return
  opened.value = false
  if (!receipt.value) reset()
  if (route.query.complaint === key.value) void router.replace({ query: { ...route.query, complaint: undefined } })
}
async function submit() {
  if (!ready.value || !user.value || receipt.value) return
  const current = epoch
  const reporter = user.value.id
  const data = {
    subjectType: props.subject, subjectId: props.id, unitId: props.unitId,
    reason: reason.value.trim(), evidenceFileIds: [...files.value],
  }
  const body = JSON.stringify(data)
  if (body !== payload) { payload = body; requestId = crypto.randomUUID() }
  sending.value = true
  error.value = ''
  try {
    const result = await post<Receipt>('/api/support-cases', { ...data, requestId })
    if (current !== epoch || user.value?.id !== reporter) return
    if (result.reporterUserId !== reporter || result.subjectId !== props.id || result.subjectType !== props.subject ||
        (result.unitId || 0) !== (props.unitId || 0)) throw new Error('回执与当前对象不一致，请从本人工单核查。')
    receipt.value = result
    files.value = []
    reason.value = ''
  } catch (cause) {
    if (current === epoch) error.value = (cause as Error).message
  } finally {
    if (current === epoch) sending.value = false
  }
}
</script>

<template>
  <button type="button" class="report-trigger" aria-haspopup="dialog" @click="start">
    <OutlineIcon name="shield" :size="16" /><span v-if="receipt">查看回执</span><slot v-else>投诉</slot>
  </button>
  <AccountDialog v-if="opened" :title="receipt ? '投诉回执' : '投诉' + subjects[subject]" :locked="sending || uploading" @close="close">
    <div v-if="receipt" class="report-success" role="status">
      <OutlineIcon name="check" :size="36" />
      <h3>已收到你的投诉</h3>
      <p>工单 #{{ receipt.id }} · {{ receipt.status === 'CLOSED' ? '已结案' : '待核查' }}</p>
      <p>处理完成后，会通过业务通知告知你结果。</p>
      <RouterLink :to="{ path: '/me/cases', query: { id: receipt.id } }" class="button">查看处理进度</RouterLink>
      <button type="button" class="text-button" @click="close">返回原页面</button>
    </div>
    <form v-else class="case-form" @submit.prevent="submit">
      <div class="case-target">
        <small>{{ subjects[subject] }} #{{ id }}<template v-if="unitId"> · 出租单元 #{{ unitId }}</template></small>
        <strong v-if="summary">{{ summary }}</strong>
      </div>
      <fieldset :disabled="sending">
        <label>问题说明
          <textarea v-model="reason" required autofocus rows="4" minlength="10" maxlength="1000"
            placeholder="请描述发生时间、具体情况和希望平台协助处理的问题。" />
        </label>
        <p class="case-count">至少 10 个字<span>{{ reason.trim().length }} / 1000</span></p>
        <FileUploader v-model="files" label="上传凭证（选填，最多 3 张）" purpose="LEASE_EVIDENCE"
          :max="3" @busy="uploading = $event">
          <template #file="{ id: file }"><MaterialPreview :id="file" /></template>
        </FileUploader>
      </fieldset>
      <p>请遮盖与核查无关的个人信息。投诉不会自动取消订单或冻结结算。</p>
      <p v-if="error" role="alert" class="alert">{{ error }}</p>
      <footer>
        <button type="button" class="secondary" :disabled="sending || uploading" @click="close">取消</button>
        <button type="submit" :disabled="!ready">{{ sending ? '正在提交…' : uploading ? '正在上传…' : '提交投诉' }}</button>
      </footer>
    </form>
  </AccountDialog>
</template>

<style scoped>
button.report-trigger { display:inline-flex; gap:4px; align-items:center; justify-content:center; color:var(--theme-muted,#586960); background:none; padding:0 6px; font-size:14px; border:0; min-height:42px; line-height:1.4; font-weight:500; white-space:nowrap; }
button.report-trigger:hover { color:var(--green); text-decoration:underline; }
.case-target { display:grid; gap:5px; background:var(--theme-accent-soft,#eff5f1); border-radius:12px; padding:13px 15px; overflow-wrap:anywhere; }
.case-target small { color:var(--theme-muted,#51655c); font-size:13px; }
.case-target strong { line-height:1.55; display:-webkit-box; -webkit-box-orient:vertical; -webkit-line-clamp:2; overflow:hidden; }
.case-form fieldset { margin:18px 0 10px; border:0; min-width:0; padding:0; }
.case-form label { display:grid; gap:8px; font-weight:600; }
.case-form textarea { width:100%; resize:vertical; font-size:15px; font-weight:400; line-height:1.65; padding:10px 12px; }
.case-form p:not(.alert) { font-size:13px; color:var(--theme-muted,#52665a); line-height:1.6; }
.case-count { display:flex; justify-content:space-between; margin:6px 0 13px; }
.case-form footer { display:flex; gap:12px; margin-top:18px; }
.case-form footer button { min-height:44px; flex:1; }
.report-success { text-align:center; padding:12px 0; }
.report-success svg { color:var(--green); }
.report-success h3 { margin:8px 0; }
.report-success p { font-size:14px; color:var(--theme-muted,#52665a); }
.report-success .button { display:block; margin:24px 0 8px; }
@media(max-width:600px) { button.report-trigger { min-height:44px; } }
</style>
