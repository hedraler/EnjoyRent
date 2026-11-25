<script setup lang="ts">
defineProps<{ page: number; size: number; total: number }>()
defineEmits<{ change: [page: number] }>()
</script>
<template>
  <div v-if="total > size" class="pagination">
    <button class="secondary" :disabled="page <= 1" @click="$emit('change', page - 1)">上一页</button
    ><span>第 {{ page }} 页 · 共 {{ total }} 条</span
    ><button class="secondary" :disabled="page * size >= total" @click="$emit('change', page + 1)">
      下一页
    </button>
  </div>
</template>
