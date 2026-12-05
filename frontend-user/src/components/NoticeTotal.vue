<script setup lang="ts">
import { computed } from 'vue'
import { amount } from '../business-notices'
const props = defineProps<{ label: string; fen: number }>()
const parts = computed(() => amount(props.fen).slice(1).split('.'))
</script>
<template>
  <div class="bn-total">
    <span>{{ label }}</span
    ><strong
      ><small>¥</small>{{ parts[0] }}<em>.{{ parts[1] }}</em></strong
    >
  </div>
</template>
