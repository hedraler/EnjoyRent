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
