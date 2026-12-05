<script setup lang="ts">
import OutlineIcon from './OutlineIcon.vue'
defineProps<{ page: number; size: number; total: number; busy?: boolean }>()
defineEmits<{ change: [page: number] }>()
</script>
<template>
  <footer class="cm-table-footer">
    <span>共 {{ total }} 条记录</span>
    <nav class="cm-pagination" aria-label="列表分页">
      <span>第 {{ page }} / {{ Math.max(1, Math.ceil(total / size)) }} 页</span
      ><button aria-label="上一页" :disabled="busy || page <= 1" @click="$emit('change', page - 1)">
        <OutlineIcon name="previous" :size="15" /></button
      ><span class="cm-page-number" aria-current="page">{{ page }}</span
      ><button
        aria-label="下一页"
        :disabled="busy || page * size >= total"
        @click="$emit('change', page + 1)"
      >
        <OutlineIcon name="next" :size="15" />
      </button>
    </nav>
  </footer>
</template>
