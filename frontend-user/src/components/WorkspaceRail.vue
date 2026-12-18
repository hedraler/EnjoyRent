<script lang="ts" setup>
import { onScopeDispose, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import OutlineIcon from './OutlineIcon.vue'

defineOptions({ inheritAttrs: false })
defineProps<{ label: string }>()
const route = useRoute()
const media = window.matchMedia('(max-width: 1023px)')
const compact = ref(media.matches)
const expanded = ref(false)
const panel = ref<HTMLElement>()
function open() {
  if (panel.value instanceof HTMLDialogElement) {
    panel.value.showModal()
    expanded.value = true
  }
}
function close() {
  if (panel.value instanceof HTMLDialogElement && panel.value.open) panel.value.close()
  expanded.value = false
}
function resize() {
  close()
  compact.value = media.matches
}
function click(event: MouseEvent) {
  if (!compact.value || !(event.target instanceof Element)) return
  if (event.target.closest('a')) return close()
  if (event.target === panel.value && event.clientX > panel.value.getBoundingClientRect().right) close()
}
watch(() => route.fullPath, close)
media.addEventListener('change', resize)
onScopeDispose(() => {
  media.removeEventListener('change', resize)
  close()
})
</script>

<template>
  <button v-if="compact" class="workspace-menu-toggle" type="button" :aria-expanded="expanded"
    :aria-label="'打开' + label" aria-controls="workspace-rail" aria-haspopup="dialog" @click="open">
    <OutlineIcon name="more" :size="21" />
  </button>
  <component :is="compact ? 'dialog' : 'aside'" id="workspace-rail" ref="panel" v-bind="$attrs"
    :aria-label="label" @close="expanded = false" @click="click">
    <div v-if="compact" class="workspace-menu-top">
      <RouterLink to="/"><OutlineIcon name="back" :size="17" />返回享租客</RouterLink>
      <button type="button" aria-label="关闭工作台导航" @click="close"><OutlineIcon name="close" :size="21" /></button>
    </div>
    <slot />
  </component>
</template>

<style scoped>
#workspace-rail { overflow-y: auto; }
#workspace-rail > :deep(*) { flex-shrink: 0; }
dialog#workspace-rail:not([open]) { display: none; }
dialog#workspace-rail[open] {
  position: fixed;
  inset: 0 auto 0 0;
  width: min(302px, calc(100vw - 42px));
  height: 100dvh;
  max-height: 100dvh;
  margin: 0;
  border: 0;
  border-radius: 0;
  padding: 10px 16px max(16px, env(safe-area-inset-bottom));
  color: var(--theme-text, #192e2b);
  background: var(--theme-surface, #fff);
  overscroll-behavior: contain;
}
dialog#workspace-rail::backdrop { background: #122f2b70; }
.workspace-menu-top, .workspace-menu-top a {
  display: flex;
  gap: 8px;
  justify-content: space-between;
  align-items: center;
  color: var(--theme-accent, #105f58);
}
.workspace-menu-top { margin: 0 2px 14px 8px; }
button.workspace-menu-toggle, .workspace-menu-top button {
  display: grid;
  place-items: center;
  width: 42px;
  height: 42px;
  min-height: 42px;
  padding: 0;
  border: 0;
  border-radius: 9px;
  color: var(--theme-accent, #105f58);
  background: transparent;
}
button.workspace-menu-toggle { position: fixed; z-index: 8; left: 6px; top: 7px; }
button.workspace-menu-toggle:hover, .workspace-menu-top button:hover { background: var(--theme-accent-soft, #edf7f4); }
</style>
