<script setup lang="ts">
defineProps<{ to: string; active: boolean }>()
</script>

<template>
  <RouterLink :to="to" custom v-slot="{ href, navigate }">
    <a
      :href="href"
      data-tab
      :class="{ active }"
      :aria-current="active ? 'page' : undefined"
      @click="navigate"
    >
      <slot />
    </a>
  </RouterLink>
</template>
