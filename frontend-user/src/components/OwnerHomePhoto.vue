<script setup lang="ts">
import { ref, watch } from 'vue'
import OutlineIcon from './OutlineIcon.vue'
const props = defineProps<{ id?: number | null; title: string }>()
const failed = ref(false)
watch(
  () => props.id,
  () => {
    failed.value = false
  },
)
</script>
<template>
  <img
    v-if="id && !failed"
    class="ow-thumb"
    :src="`/api/files/${id}/content`"
    :alt="title + '房源照片'"
    @error="failed = true"
  />
  <span v-else class="ow-thumb ow-photo-fallback" role="img" :aria-label="title + '暂无照片'"
    ><OutlineIcon name="building" :size="26"
  /></span>
</template>
