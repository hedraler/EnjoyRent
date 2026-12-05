<script setup lang="ts">
import { computed, ref } from 'vue'
import FileUploader from '../FileUploader.vue'
import OutlineIcon from '../OutlineIcon.vue'
import { businessDate } from '../../business-notices'
import type { FileInfo } from '../../types'
import type { Intent } from '../../journey'
import { canConfirm, dayOfMonth, dayTime, homeName, weekday } from './intent-schedule'

const props = defineProps<{ intent: Intent; busy: boolean; now: number }>()
const emit = defineEmits<{
  back: []
  confirm: [payload: { signed: boolean; firstRentPaid: boolean; evidenceFileIds: number[] }]
}>()
const signed = ref(false),
  paid = ref(false),
  evidence = ref<number[]>([]),
  uploading = ref(false)
const attachments = ref<Record<number, { filename: string; bytes: number }>>({})
const ready = computed(
  () =>
    !props.busy &&
    !uploading.value &&
    signed.value &&
    paid.value &&
    evidence.value.length > 0 &&
    canConfirm(props.intent, props.now),
)
function uploaded(file: FileInfo, bytes: number) {
  attachments.value[file.id] = { filename: file.originalFilename, bytes }
}
function filesize(bytes: number) {
  return bytes >= 1024 * 1024
    ? (bytes / 1024 / 1024).toFixed(1) + ' MiB'
    : Math.max(1, Math.round(bytes / 1024)) + ' KiB'
}
function submit() {
  if (ready.value)
    emit('confirm', { signed: signed.value, firstRentPaid: paid.value, evidenceFileIds: [...evidence.value] })
}
</script>
<template>
  <button class="oi-back" type="button" :disabled="busy" @click="emit('back')">
    <OutlineIcon name="previous" :size="15" />返回成交意向
  </button>
  <div class="oi-evidence-layout">
    <aside class="oi-panel oi-datecard">
      <header>
        <b>{{ businessDate(intent.deadline, { year: 'numeric', month: 'long' }) }}</b>
        <p class="oi-large-date">
          <span>{{ dayOfMonth(intent.deadline) }}</span
          >{{ weekday(intent.deadline) }}
        </p>
        <div class="oi-due">
          <span>办理截止</span><strong>{{ dayTime(intent.deadline) }}</strong>
        </div>
      </header>
      <ol class="oi-steps">
        <li><small>已完成</small><strong>看房到场已核验</strong></li>
        <li>
          <small>{{ intent.ownerConfirmed ? '已完成' : '待确认' }}</small
          ><strong>房东确认线下成交</strong>
        </li>
        <li class="current">
          <small
            >{{ businessDate(intent.deadline, { month: 'numeric', day: 'numeric' }) }}　{{
              dayTime(intent.deadline)
            }}
            前</small
          ><strong>提交本人确认</strong>
        </li>
      </ol>
      <footer>
        <img
          v-if="intent.home?.coverFileId"
          :src="'/api/files/' + intent.home.coverFileId + '/content'"
          alt=""
        />
        <div>
          <strong>{{ homeName(intent) }}</strong> {{ intent.home?.unitName }}
          <p>{{ [intent.home?.city, intent.home?.district].filter(Boolean).join(' · ') }}</p>
        </div>
      </footer>
    </aside>
    <form class="oi-panel oi-form" @submit.prevent="submit">
      <div class="oi-form-content">
        <b class="oi-muted">成交意向 #{{ intent.id }}</b>
        <h2>提交成交凭证</h2>
        <fieldset :disabled="busy">
          <legend>确认线下成交情况</legend>
          <label><input type="checkbox" required v-model="signed" /> 已完成线下签约</label>
          <label><input type="checkbox" required v-model="paid" /> 已支付首笔租金</label>
        </fieldset>
        <div class="oi-evidence-label">
          <strong>本人合同或首租凭证</strong><span>已上传 {{ evidence.length }} / 3 张</span>
        </div>
        <FileUploader
          class="oi-uploads"
          v-model="evidence"
          input-id="oi-evidence-files"
          label="添加本人合同或首租凭证"
          purpose="LEASE_EVIDENCE"
          :max="3"
          @busy="uploading = $event"
          @uploaded="uploaded"
        >
          <template #control><OutlineIcon name="plus" :size="17" /><span>添加图片</span></template>
          <template #file="{ id }"
            ><span v-if="attachments[id]" class="oi-file">
              <small>{{ attachments[id]!.filename.split('.').pop()?.toUpperCase() }}</small>
              <strong :title="attachments[id]!.filename">{{ attachments[id]!.filename }}</strong>
              <span>{{ filesize(attachments[id]!.bytes) }}</span>
            </span></template
          >
        </FileUploader>
        <p class="oi-upload-hint">支持 JPG、PNG，最多 3 张，每张不超过 5 MiB。</p>
      </div>
      <footer class="oi-form-actions">
        <button type="button" class="oi-secondary" :disabled="busy" @click="emit('back')">返回意向</button>
        <button type="submit" class="oi-primary" :disabled="!ready">
          {{ busy ? '正在提交…' : '提交本人确认' }}
        </button>
      </footer>
    </form>
  </div>
</template>
