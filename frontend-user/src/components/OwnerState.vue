<script setup lang="ts">
import { ownerState } from '../owner-workspace'
defineProps<{ status: string }>()
</script>
<template>
  <span
    class="ow-state"
    :class="
      ['PENDING', 'REQUESTED', 'ACCEPTED'].includes(status)
        ? 'ow-warm'
        : ['ACTIVE', 'PAID'].includes(status)
          ? 'ow-teal'
          : 'ow-quiet'
    "
    ><i />{{ ownerState(status) }}</span
  >
</template>
