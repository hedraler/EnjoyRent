<script setup lang="ts">
import { ref } from 'vue'
import { request } from '../api'
import type { FileInfo } from '../types'
const props = defineProps<{ purpose: string; label: string; max?: number }>()
const ids = defineModel<number[]>({ required: true })
const emit = defineEmits<{ busy: [value: boolean] }>()
const busy = ref(false)
const error = ref('')
async function upload(event: Event) {
  const input = event.target as HTMLInputElement
  const files = Array.from(input.files ?? [])
  error.value = ''
  if (ids.value.length + files.length > (props.max ?? 1)) {
    error.value = `最多上传${props.max ?? 1}张图片`
    input.value = ''
    return
  }
  busy.value = true
  emit('busy', true)
  try {
    for (const file of files) {
      if (file.size > 5 * 1024 * 1024) throw new Error('单张图片不能超过5 MiB')
      const body = new FormData()
      body.set('file', file)
      body.set('purpose', props.purpose)
      const result = await request<FileInfo>('/api/files', { method: 'POST', body })
      ids.value = [...ids.value, result.id]
    }
  } catch (e) {
    error.value = (e as Error).message
  } finally {
    busy.value = false
    emit('busy', false)
    input.value = ''
  }
}
</script>
<template>
  <div class="upload-box">
    <label class="upload-label"
      >{{ label
      }}<input
        type="file"
        accept=".png,.jpg,.jpeg"
        :multiple="(max ?? 1) > 1"
        :disabled="busy"
        @change="upload"
    /></label>
    <p class="hint">{{ busy ? '正在上传，请稍候…' : 'JPEG / PNG，每张不超过5 MiB' }}</p>
    <div class="file-tags">
      <span v-for="id in ids" :key="id"
        >已上传 #{{ id }}
        <button
          type="button"
          class="text-button"
          :disabled="busy"
          :aria-label="`移除文件${id}`"
          @click="ids = ids.filter((value) => value !== id)"
        >
          ×
        </button></span
      >
    </div>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
  </div>
</template>
