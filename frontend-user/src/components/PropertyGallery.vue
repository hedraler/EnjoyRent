<script setup lang="ts">
import { computed, ref } from 'vue'
const props = defineProps<{ ids: number[]; title: string }>()
const selected = ref(0)
const failed = ref(new Set<number>())
const current = computed(() => props.ids[selected.value] ?? props.ids[0])
</script>
<template>
  <div class="property-gallery" aria-label="房源照片">
    <div class="gallery-main">
      <img
        v-if="current && !failed.has(current)"
        :src="`/api/files/${current}/content`"
        :alt="`${title}，第 ${selected + 1} 张房源照片`"
        @error="failed.add(current!)"
      />
      <div v-else class="gallery-placeholder" role="img" aria-label="暂无可用房源照片">
        <svg viewBox="0 0 40 40" aria-hidden="true">
          <path d="m6 19 14-12 14 12M10 16v17h20V16M17 33V23h6v10" />
        </svg>
        <span>暂无可用房源照片</span>
      </div>
      <span v-if="ids.length" class="gallery-counter">{{ selected + 1 }} / {{ ids.length }}</span>
    </div>
    <div v-if="ids.length > 1" class="gallery-thumbnails" aria-label="选择房源照片">
      <button
        v-for="(id, index) in ids"
        :key="id"
        type="button"
        :aria-label="`查看第 ${index + 1} 张房源照片`"
        :aria-pressed="selected === index"
        @click="selected = index"
      >
        <img
          v-if="!failed.has(id)"
          :src="`/api/files/${id}/content`"
          alt=""
          loading="lazy"
          @error="failed.add(id)"
        />
        <span v-else class="gallery-thumb-placeholder">图片 {{ index + 1 }}</span>
      </button>
    </div>
  </div>
</template>
