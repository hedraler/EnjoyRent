<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue'
import OutlineIcon from './OutlineIcon.vue'
import PostDetail from './PostDetail.vue'

defineProps<{ id: number }>()
const emit = defineEmits<{ close: [] }>()
const dialog = ref<HTMLDialogElement | null>(null)
onMounted(() => dialog.value?.showModal())
onBeforeUnmount(() => dialog.value?.close())
</script>

<template>
  <Teleport to="body">
    <dialog ref="dialog" class="feed-post-modal" aria-label="帖子详情" @close="emit('close')">
      <button type="button" class="post-close" aria-label="关闭帖子详情" autofocus @click="dialog?.close()">
        <OutlineIcon name="close" :size="20" />
      </button>
      <PostDetail :key="id" :id="id" @return-to-unit="dialog?.close()" />
    </dialog>
  </Teleport>
</template>

<style scoped>
@media (max-width: 720px) {
  .feed-post-modal {
    width: calc(100% - 24px);
    max-height: calc(100dvh - 24px);
    border-radius: 16px;
    overflow: auto;
    overscroll-behavior: contain;
  }
  .feed-post-modal > .post-close { top: 8px; right: 8px; }
  .feed-post-modal :deep(.post-detail-v2) {
    grid-template-columns: minmax(0, 1fr);
    grid-template-rows: min(30dvh, 240px) minmax(0, 1fr);
    height: calc(100dvh - 24px);
    min-height: 0;
    border-radius: inherit;
  }
  .feed-post-modal :deep(.user-post-media) { border-radius: 16px 16px 0 0; }
  .feed-post-modal :deep(.user-post-copy) { padding: 12px 14px 0; border-radius: 0 0 16px 16px; }
}
</style>
