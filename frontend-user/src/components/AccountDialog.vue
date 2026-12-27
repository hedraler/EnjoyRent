<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, useId } from 'vue'
import OutlineIcon from './OutlineIcon.vue'

defineProps<{ title: string; locked?: boolean }>()
defineEmits<{ close: [] }>()
const panel = ref<HTMLDialogElement>()
const heading = useId()
const previous = document.activeElement
onMounted(() => panel.value?.showModal())
onBeforeUnmount(() => {
  panel.value?.close()
  if (previous instanceof HTMLElement && previous.isConnected) previous.focus({ preventScroll: true })
})
</script>

<template>
  <Teleport to="body">
    <dialog ref="panel" class="account-dialog" :aria-labelledby="heading"
      @cancel.prevent="!locked && $emit('close')" @click.self="!locked && $emit('close')">
      <div class="account-sheet">
        <header>
          <h2 :id="heading">{{ title }}</h2>
          <button type="button" aria-label="关闭" :disabled="locked" @click="$emit('close')">
            <OutlineIcon name="close" :size="21" />
          </button>
        </header>
        <div class="account-sheet-body"><slot /></div>
      </div>
    </dialog>
  </Teleport>
</template>

<style>
body:has(.account-dialog[open]) { overflow: hidden; }
.account-dialog {
  margin: auto; padding: 0; border: 0; width: min(500px, 100% - 28px);
  max-width: 100%; max-height: min(92dvh, 860px); background: var(--theme-surface, #fff); color: var(--ink);
  border-radius: 20px; box-shadow: 0 20px 80px #08261f26; overscroll-behavior: contain;
}
.account-dialog::backdrop { background: rgb(5 22 16 / .48); }
.account-sheet > header {
  display: flex; align-items: center; justify-content: space-between; padding: 12px 16px 12px 25px;
  position: sticky; top: 0; z-index: 1; background: var(--theme-surface, #fff); border-bottom: 1px solid var(--line);
}
.account-sheet > header h2 { font-size: 20px; margin: 0; }
.account-sheet > header button { display: grid; place-items: center; padding: 0; height: 44px; width: 44px; color: var(--ink); background: none; border: 0; }
.account-sheet > header button:hover { background: var(--theme-hover, #eff4f0); }
.account-sheet-body { padding: 22px 26px 26px; }
@media(max-width: 600px) {
  .account-dialog { width: 100%; margin: auto 0 0; border-radius: 22px 22px 0 0; }
  .account-sheet > header { padding: 8px 10px 8px 20px; }
  .account-sheet-body { padding: 18px 20px max(24px, env(safe-area-inset-bottom)); }
}
</style>
