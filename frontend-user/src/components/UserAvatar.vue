<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { RouterLink } from 'vue-router'
const props = withDefaults(
  defineProps<{
    userId: number
    name: string
    linked?: boolean
    photoFileId?: number | null
    localPreview?: string
  }>(),
  {
    linked: true,
  },
)
const colors = ['#e4f1ec', '#f4ecdf', '#e6edf8', '#f2e7ed', '#e9edf0']
const color = computed(() => colors[Math.abs(props.userId) % colors.length])
const src = computed(
  () => props.localPreview || (props.photoFileId ? `/api/files/${props.photoFileId}/content` : ''),
)
const failed = ref(false)
watch(src, () => {
  failed.value = false
})
</script>
<template>
  <component
    :is="linked ? RouterLink : 'span'"
    :to="linked ? `/users/${userId}` : undefined"
    class="public-avatar"
    :style="{ '--avatar-color': color }"
    :aria-label="linked ? `查看${name}的主页` : undefined"
    ><img v-if="src && !failed" :key="src" :src="src" :alt="`${name}的头像`" @error="failed = true" />
    <span v-else role="img" :aria-label="`${name}的头像`">{{ Array.from(name)[0] || '用' }}</span></component
  >
</template>
<style scoped>
.public-avatar > img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  border-radius: inherit;
  display: block;
}
</style>
