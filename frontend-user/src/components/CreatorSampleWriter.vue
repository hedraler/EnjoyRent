<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import type { WrittenSample } from '../creator-application'
import OutlineIcon from './OutlineIcon.vue'

const props = defineProps<{ draft: WrittenSample; signature: string }>()
const emit = defineEmits<{ close: []; save: [value: WrittenSample] }>()
const dialog = ref<HTMLDialogElement>()
const editor = ref<HTMLTextAreaElement>()
const title = ref(props.draft.title)
const body = ref(props.draft.body)
const count = computed(() => Array.from(body.value.replace(/\s/gu, '')).length)

onMounted(() => {
  dialog.value?.showModal()
  editor.value?.focus({ preventScroll: true })
})
function save() {
  if (!body.value.trim()) return
  emit('save', { title: title.value.trim(), body: body.value.trim() })
  dialog.value?.close()
}
</script>

<template>
  <dialog
    ref="dialog"
    id="creator-writer"
    closedby="any"
    class="ca-dialog"
    aria-labelledby="writer-heading"
    aria-describedby="writer-purpose"
    @close="emit('close')"
  >
    <header class="dialog-head">
      <div class="head-copy">
        <h2 id="writer-heading">现场写样稿</h2>
        <p id="writer-purpose">写一段自己的看房观察或租住经历，保存后回到申请页核对。</p>
      </div>
      <button type="button" class="close-button" aria-label="关闭写作浮窗" @click="dialog?.close()">
        <OutlineIcon name="close" :size="19" />
      </button>
    </header>
    <div class="writer-desk">
      <div class="writer-sheet">
        <div class="writer-title-row">
          <label for="draft-title">标题 <small aria-hidden="true">选填</small></label>
          <span class="writer-byline"
            ><OutlineIcon name="user" :size="15" />署名 <strong>{{ signature }}</strong></span
          >
        </div>
        <input
          id="draft-title"
          v-model="title"
          type="text"
          maxlength="100"
          autocomplete="off"
          placeholder="为这篇笔记起个标题"
        />
        <div class="writer-body-row">
          <label for="draft-body">样稿正文 <small aria-hidden="true">必填</small></label>
          <span id="draft-count">{{ count }} 字</span>
        </div>
        <textarea
          id="draft-body"
          ref="editor"
          v-model="body"
          required
          maxlength="5000"
          placeholder="可以从一个具体细节写起，比如你会怎样确认浴室由哪些房间共用。"
        ></textarea>
      </div>
    </div>
    <footer class="dialog-foot">
      <span class="writer-privacy"><OutlineIcon name="lock" :size="15" />仅供创作者申请审核</span>
      <button type="button" class="secondary" @click="dialog?.close()">取消</button>
      <button type="button" class="primary" :disabled="!body.trim()" @click="save">保存并使用样稿</button>
    </footer>
  </dialog>
</template>
