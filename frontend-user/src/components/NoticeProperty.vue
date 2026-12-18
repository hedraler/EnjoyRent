<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import type { NoticeHome } from '../business-notices'
import OutlineIcon from './OutlineIcon.vue'
const props = defineProps<{ home: NoticeHome; layout: 'letter' | 'wide' | 'compact' }>()
const failed = ref(false)
watch(
  () => props.home.photoId,
  () => {
    failed.value = false
  },
)
const location = computed(() =>
  [props.home.city, props.home.district, props.home.community].filter(Boolean).join(' · '),
)
</script>
<template>
  <figure :class="['bn-property', layout, { 'no-photo': !home.photoId || failed }]">
    <img
      v-if="home.photoId && !failed"
      :src="`/api/files/${home.photoId}/content`"
      :alt="home.title"
      @error="failed = true"
    />
    <figcaption>
      <span v-if="layout === 'letter'">关联房源</span>
      <strong
        >{{ home.title }} <span v-if="home.unit">·&nbsp;{{ home.unit }}</span></strong
      >
      <small v-if="location"><OutlineIcon name="pin" :size="14" />{{ location }}</small>
    </figcaption>
  </figure>
</template>
