<script setup lang="ts">
import { computed, ref } from 'vue'
import { post, requiresDecisionReload } from '../api'
import FileUploader from './FileUploader.vue'
import MaterialPreview from './MaterialPreview.vue'
import { localTime } from '../types'

const props = defineProps<{
  kind: 'bookings' | 'intents' | 'rewards'
  id: number
  status: string
  version: number
  involved: boolean
  canApprove?: boolean
  noShowAfter?: number
}>()
const emit = defineEmits<{ done: [message: string]; refresh: [] }>()
const reason = ref('')
const evidence = ref<number[]>([])
const uploading = ref(false)
const busy = ref(false)
const error = ref('')
const stale = ref(false)
const invalidVersion = computed(() => !Number.isSafeInteger(props.version) || props.version < 0)
const choices = computed(() => {
  if (props.kind === 'bookings')
    return [
      { key: 'ARRIVED', label: '核实有效到场' },
      { key: 'REFUND', label: '核查全额退款' },
      ...(props.noShowAfter ? [{ key: 'NO_SHOW', label: '核实无故爽约' }] : []),
    ]
  if (props.kind === 'intents')
    return props.status === 'ACTIVE'
      ? [{ key: 'end', label: '确认终止租赁' }]
      : [
          ...(props.canApprove ? [{ key: 'approve', label: '审核成交通过' }] : []),
          { key: 'reject', label: '审核不通过' },
        ]
  if (props.status === 'SETTLED') return [{ key: 'reverse', label: '结案后整笔冲正' }]
  return [
    { key: 'approve', label: '核查通过，重开异议期' },
    { key: 'reject', label: '拒绝奖励并释放预留' },
  ]
})
const subject = computed(
  () => ({ bookings: '预约', intents: '意向', rewards: '奖励' })[props.kind] + ' #' + props.id,
)
async function decide(choice: { key: string; label: string }) {
  if (busy.value || uploading.value || props.involved || stale.value || invalidVersion.value) return
  const text = reason.value.trim()
  error.value = ''
  if (text.length < 10) {
    error.value = '请填写至少 10 字的具体核查依据'
    return
  }
  if (choice.key === 'NO_SHOW') {
    if (!props.noShowAfter || Date.now() < props.noShowAfter) {
      error.value = '说明期尚未结束，暂时不能判定爽约'
      return
    }
    if (!evidence.value.length) {
      error.value = '请上传独立核查凭证，不能只凭未回复或未扫码判责'
      return
    }
  }
  const message = subject.value + ' 已办理 · ' + choice.label
  if (!window.confirm(subject.value + ' 确认执行「' + choice.label + '」？核查结论将写入审计记录。')) return
  busy.value = true
  try {
    const action = ['end', 'reverse'].includes(choice.key) ? choice.key : 'review'
    const common = { version: props.version, reason: text }
    const body =
      props.kind === 'bookings'
        ? { ...common, outcome: choice.key, evidenceFileIds: [...evidence.value] }
        : action === 'end'
          ? common
          : { ...common, approve: choice.key !== 'reject' }
    await post('/api/admin/' + props.kind + '/' + props.id + '/' + action, body)
    emit('done', message)
  } catch (e) {
    stale.value = requiresDecisionReload(e)
    error.value = (e as Error).message
  } finally {
    busy.value = false
  }
}
</script>
<template>
  <p v-if="involved" class="quiet-note">涉及本人业务，请由其他无利益关系的管理员核查。</p>
  <details v-else>
    <summary>办理{{ subject }}</summary>
    <form class="form-stack" @submit.prevent>
      <template v-if="kind === 'bookings'">
        <p class="hint" v-if="noShowAfter">
          最早可判定爽约的时间为 {{ localTime(new Date(noShowAfter).toISOString()) }}。必须另附独立凭证。
        </p>
        <p class="hint" v-else>未收到有效爽约报告或已有到场记录，不能判定爽约。</p>
        <FileUploader
          v-if="!busy && !stale && !invalidVersion"
          :max="3"
          purpose="LEASE_EVIDENCE"
          label="独立核查凭证"
          v-model="evidence"
          @busy="uploading = $event"
        />
        <div v-if="evidence.length" class="file-tags">
          <MaterialPreview v-for="file in evidence" :key="file" :id="file" />
        </div>
      </template>
      <p v-else-if="kind === 'intents' && status === 'ACTIVE'" class="hint">
        提前终止将关闭尚未到期的待付账单，已结算收益保留。
      </p>
      <p v-else-if="kind === 'intents' && !canApprove" class="hint">
        线上合同以首期付款确认成交。线下意向须双方确认并提交凭证，才能人工通过。
      </p>
      <p v-else-if="kind === 'rewards' && status === 'SETTLED'" class="hint">
        须先完成该奖励的独立申诉核查。冲正将新增反向分录，原始流水保留。
        <RouterLink to="/service?tab=cases&status=CLOSED">核对已结案工单</RouterLink>
      </p>
      <p v-else-if="kind === 'rewards'" class="hint">
        通过后重新开始 48 小时异议期。拒绝后将释放对应的房东资金预留。
      </p>
      <label
        >{{ subject }} 核查依据<textarea
          v-model="reason"
          :disabled="busy || stale || invalidVersion"
          rows="3"
          required
          minlength="10"
          maxlength="500"
          placeholder="请记录具体核查事实和依据，至少 10 个字"
        ></textarea>
      </label>
      <p v-if="error" class="alert" role="alert">{{ error }}</p>
      <p v-if="stale || invalidVersion" class="quiet-note">
        {{ invalidVersion ? '缺少可核对的记录版本。' : '请先核对最新办理结果。' }}
        <button type="button" class="text-button" @click="emit('refresh')">重新读取{{ subject }}</button>
      </p>
      <div class="actions">
        <button
          v-for="choice in choices"
          :key="choice.key"
          :disabled="busy || uploading || stale || invalidVersion"
          type="button"
          :class="{ 'secondary danger': ['reverse', 'end', 'NO_SHOW', 'reject'].includes(choice.key) }"
          @click="decide(choice)"
        >
          {{ choice.label }}
        </button>
      </div>
    </form>
  </details>
</template>
