<script setup lang="ts">
import { onBeforeUnmount, ref, watch, useId } from 'vue'
import OutlineIcon from './OutlineIcon.vue'
const props = defineProps<{ open: boolean; title: string; subtitle?: string; busy?: boolean }>()
const emit = defineEmits<{ close: [] }>()
const dialog = ref<HTMLDialogElement | null>(null),
  titleId = useId()
watch(
  () => props.open,
  (value) => {
    if (value && !dialog.value?.open) dialog.value?.showModal()
    else if (!value) dialog.value?.close()
  },
  { flush: 'post', immediate: true },
)
function close() {
  if (!props.busy) emit('close')
}
onBeforeUnmount(() => dialog.value?.close())
</script>
<template>
  <dialog
    ref="dialog"
    class="cm-drawer"
    :aria-labelledby="titleId"
    @cancel.prevent="close"
    @click="
      (event) => {
        if (event.target === dialog) close()
      }
    "
  >
    <div class="cm-drawer-shell">
      <header class="cm-drawer-header">
        <h2 :id="titleId">{{ title }}</h2>
        <p v-if="subtitle">{{ subtitle }}</p>
        <button class="cm-close" :disabled="busy" aria-label="关闭抽屉" @click="close">
          <OutlineIcon name="close" :size="20" />
        </button>
      </header>
      <div class="cm-drawer-body"><slot /></div>
      <footer class="cm-drawer-footer">
        <slot name="footer"><button class="cm-button" @click="close">关闭</button></slot>
      </footer>
    </div>
  </dialog>
</template>
