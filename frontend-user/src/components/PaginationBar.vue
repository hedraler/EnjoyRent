<script setup lang="ts">
import { computed } from 'vue'

const props = withDefaults(defineProps<{ page: number; size: number; total?: number; hasNext?: boolean }>(), {
  // Vue 会把未提供的布尔属性转换成 false。旧接口仍按精确总数判断下一页。
  hasNext: undefined,
})
const next = computed(() => props.page < 10000 && (props.hasNext ?? props.page * props.size < (props.total ?? 0)))
defineEmits<{ change: [page: number] }>()
</script>
<template>
  <div v-if="page > 1 || next" class="pagination">
    <button class="secondary" :disabled="page <= 1" @click="$emit('change', page - 1)">上一页</button>
    <span>第 {{ page }} 页<template v-if="total != null"> · 共 {{ total }} 条</template></span>
    <button class="secondary" :disabled="!next" @click="$emit('change', page + 1)">
      下一页
    </button>
  </div>
</template>
