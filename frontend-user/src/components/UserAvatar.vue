<script setup lang="ts">
import { computed } from 'vue'
import { RouterLink } from 'vue-router'
const props = withDefaults(defineProps<{ userId: number; name: string; linked?: boolean }>(), {
  linked: true,
})
const colors = ['#e4f1ec', '#f4ecdf', '#e6edf8', '#f2e7ed', '#e9edf0']
const color = computed(() => colors[Math.abs(props.userId) % colors.length])
</script>
<template>
  <component
    :is="linked ? RouterLink : 'span'"
    :to="linked ? `/users/${userId}` : undefined"
    class="public-avatar"
    :style="{ '--avatar-color': color }"
    :aria-label="linked ? `查看${name}的主页` : undefined"
    ><span role="img" :aria-label="`${name}的头像`">{{ name.slice(0, 1) || '用' }}</span></component
  >
</template>
