<script setup lang="ts">
import { onBeforeUnmount, ref, watch } from 'vue'
import { onBeforeRouteLeave, onBeforeRouteUpdate } from 'vue-router'
import { user } from '../api'

const props = defineProps<{ dirty: boolean; saving?: boolean }>()
const dialog = ref<HTMLDialogElement>()
let decide: ((discard: boolean) => void) | undefined

function finish(discard: boolean) {
  const resolve = decide
  decide = undefined
  dialog.value?.close()
  resolve?.(discard)
}

function confirmLeave() {
  if (!user.value || !props.dirty) return true
  if (props.saving || !dialog.value) return false
  // 连续后退时只保留最后一次导航，不能留下未决的路由守卫。
  decide?.(false)
  if (!dialog.value.open) dialog.value.showModal()
  return new Promise<boolean>(resolve => { decide = resolve })
}

function beforeUnload(event: BeforeUnloadEvent) {
  if (!props.dirty) return
  event.preventDefault()
  event.returnValue = true
}
watch(() => props.dirty, dirty => {
  if (dirty) window.addEventListener('beforeunload', beforeUnload)
  else window.removeEventListener('beforeunload', beforeUnload)
}, { immediate: true })
onBeforeRouteLeave(confirmLeave)
onBeforeRouteUpdate((to, from) => to.fullPath === from.fullPath || confirmLeave())
onBeforeUnmount(() => {
  window.removeEventListener('beforeunload', beforeUnload)
  finish(false)
})
</script>

<template>
  <Teleport to="body">
    <dialog ref="dialog" class="unsaved-changes" aria-labelledby="unsaved-title"
      aria-describedby="unsaved-description" @cancel.prevent="finish(false)">
      <h2 id="unsaved-title">要放弃未保存的修改吗？</h2>
      <p id="unsaved-description">离开后，本次编辑的内容将丢失。</p>
      <div>
        <button type="button" class="secondary" @click="finish(true)">放弃修改</button>
        <button type="button" autofocus @click="finish(false)">继续编辑</button>
      </div>
    </dialog>
  </Teleport>
</template>

<style scoped>
.unsaved-changes {
  width: min(380px, calc(100vw - 32px));
  margin: auto;
  padding: 24px;
  border: 0;
  border-radius: 18px;
  color: var(--ink);
  background: var(--surface, Canvas);
  box-shadow: 0 16px 64px #10292538;
}
.unsaved-changes::backdrop { background: #091c1c66; }
h2 { font-size: 19px; margin: 0; }
p { margin: 10px 0 24px; }
div { display: flex; gap: 12px; justify-content: flex-end; flex-wrap: wrap; }
</style>
