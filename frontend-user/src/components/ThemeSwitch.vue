<script setup lang="ts">
import { darkMode, toggleTheme } from '../theme'
import OutlineIcon from './OutlineIcon.vue'

defineProps<{ showLabel?: boolean }>()
</script>

<template>
  <button
    class="theme-switch"
    :class="{ 'theme-switch-labeled': showLabel }"
    type="button"
    role="switch"
    aria-label="夜间模式"
    :aria-checked="darkMode"
    :title="darkMode ? '切换到白天模式' : '切换到夜间模式'"
    @click="toggleTheme"
  >
    <span v-if="showLabel">夜间模式</span>
    <span class="theme-track" aria-hidden="true">
      <span class="theme-thumb"><OutlineIcon :name="darkMode ? 'moon' : 'sun'" :size="14" /></span>
    </span>
  </button>
</template>
