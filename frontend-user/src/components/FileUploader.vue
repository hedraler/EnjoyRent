<script setup lang="ts">
import { onBeforeUnmount, ref } from 'vue'
import { request, user } from '../api'
import type { FileInfo } from '../types'
import OutlineIcon from './OutlineIcon.vue'
import MaterialPreview from './MaterialPreview.vue'
const props = defineProps<{
  purpose: string
  label: string
  max?: number
  thumbnails?: boolean
  inputId?: string
}>()
const ids = defineModel<number[]>({ required: true })
const emit = defineEmits<{ busy: [value: boolean]; uploaded: [file: FileInfo, bytes: number] }>()
const busy = ref(false)
const error = ref('')
let active = true
onBeforeUnmount(() => {
  active = false
})
async function upload(event: Event) {
  const input = event.target as HTMLInputElement
  const files = Array.from(input.files ?? [])
  if (!files.length || busy.value) return
  error.value = ''
  if (ids.value.length + files.length > (props.max ?? 1)) {
    error.value = `最多上传${props.max ?? 1}张图片`
    input.value = ''
    return
  }
  busy.value = true
  emit('busy', true)
  const account = user.value?.id
  try {
    for (const file of files) {
      if (!/\.(jpe?g|png)$/i.test(file.name)) throw new Error('请选择 JPG 或 PNG 图片')
      if (file.size > 5 * 1024 * 1024) throw new Error('单张图片不能超过5 MiB')
      const body = new FormData()
      body.set('file', file)
      body.set('purpose', props.purpose)
      const result = await request<FileInfo>('/api/files', { method: 'POST', body })
      if (!active || user.value?.id !== account) return
      ids.value = [...ids.value, result.id]
      emit('uploaded', result, file.size)
    }
  } catch (e) {
    error.value = (e as Error).message
  } finally {
    busy.value = false
    if (active) emit('busy', false)
    input.value = ''
  }
}
</script>
<template>
  <div :class="$slots.control ? 'cert-upload' : thumbnails ? 'compose-photos' : 'upload-box'">
    <template v-if="thumbnails">
      <figure v-for="(id, index) in ids" :key="id" class="compose-thumb" :class="{ 'is-cover': index === 0 }">
        <img :src="`/api/files/${id}/content`" :alt="`第 ${index + 1} 张帖子图片`" />
        <span v-if="index === 0" class="compose-cover-label"
          ><OutlineIcon name="image" :size="11" />封面</span
        >
        <button
          type="button"
          class="compose-remove"
          :disabled="busy"
          :aria-label="`移除第 ${index + 1} 张图片`"
          @click="ids = ids.filter((value) => value !== id)"
        >
          <OutlineIcon name="close" :size="12" />
        </button>
      </figure>
    </template>
    <label
      v-if="(!$slots.control && !thumbnails) || ids.length < (max ?? 1)"
      :class="$slots.control ? 'upload-well' : thumbnails ? 'compose-add' : 'upload-label'"
    >
      <OutlineIcon v-if="thumbnails" name="plus" :size="23" />
      <slot name="control">{{ label }}</slot>
      <input
        :id="inputId"
        :aria-label="inputId ? label : undefined"
        :aria-required="inputId && !ids.length ? true : undefined"
        type="file"
        accept=".png,.jpg,.jpeg"
        :multiple="(max ?? 1) > 1"
        :disabled="busy"
        @change="upload"
      />
    </label>
    <p v-if="!$slots.control || busy" class="hint" :role="busy ? 'status' : undefined">
      {{
        busy
          ? '正在上传，请稍候…'
          : thumbnails
            ? '首张图片作为封面。支持 JPG、PNG，每张最多 5 MiB。'
            : 'JPEG / PNG，每张不超过5 MiB'
      }}
    </p>
    <div v-if="!thumbnails && ids.length" class="file-tags">
      <span v-for="id in ids" :key="id"
        ><slot name="file" :id="id"><MaterialPreview v-if="$slots.control" :id="id" /><template v-else>已上传 #{{ id }}</template></slot>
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
