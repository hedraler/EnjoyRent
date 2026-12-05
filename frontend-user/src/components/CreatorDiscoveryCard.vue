<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { rentLabel, type DiscoveryProperty } from '../creator-discovery'
import { dateOnly } from '../creator-management'
import OutlineIcon from './OutlineIcon.vue'
const props = defineProps<{ property: DiscoveryProperty; matchedRegion: boolean; matchedBudget: boolean }>()
defineEmits<{ apply: [property: DiscoveryProperty] }>()
const failed = ref(false)
watch(
  () => props.property.photoFileIds[0],
  () => {
    failed.value = false
  },
)
const rent = computed(() => Math.min(...props.property.units.map((unit) => unit.monthlyRentFen)))
const area = computed(() => {
  const areas = props.property.units.map((unit) => unit.area),
    min = Math.min(...areas),
    max = Math.max(...areas)
  return min === max ? `${min}㎡` : `${min}–${max}㎡`
})
const reason = computed(() => {
  const units = props.property.units
  if (units.every((unit) => unit.previouslyCooperated)) return '曾合作 · 上次授权已结束'
  if (units.some((unit) => unit.previouslyCooperated)) return '含曾合作房间，可重新申请'
  if (props.matchedRegion && props.matchedBudget) return '符合所选区域与预算'
  if (props.matchedRegion) return '符合所选区域'
  if (props.matchedBudget) return '符合所选预算'
  return `更新于 ${dateOnly(props.property.updatedAt)}`
})
</script>
<template>
  <article class="cd-card" :aria-label="property.title">
    <div class="cd-photo">
      <img
        v-if="property.photoFileIds[0] && !failed"
        :src="`/api/files/${property.photoFileIds[0]}/content`"
        :alt="property.title"
        loading="lazy"
        @error="failed = true"
      />
      <div v-else class="cd-photo-fallback">
        <OutlineIcon name="building" :size="40" /><span>房源图片暂不可用</span>
      </div>
      <span class="cd-photo-tag">{{ property.rentalMode === 'ROOM' ? '分间出租' : '整套出租' }}</span>
      <span v-if="property.photoFileIds.length && !failed" class="cd-photo-count"
        ><OutlineIcon name="image" :size="13" />{{ property.photoFileIds.length }} 张</span
      >
    </div>
    <div class="cd-card-body">
      <div class="cd-card-title">
        <h2 :title="property.title">{{ property.title }}</h2>
        <span>{{ property.rentalMode === 'ROOM' ? `${property.units.length} 间可申请` : '可申请整套' }}</span>
      </div>
      <p class="cd-meta">
        <span>{{ property.district || property.city }}</span
        ><i></i><span>{{ property.units.length === 1 ? property.units[0]?.name : '分间出租' }}</span
        ><i></i><span>{{ area }}</span>
      </p>
      <p class="cd-price">
        <em>¥</em><strong>{{ rentLabel(rent) }}</strong
        ><span>{{ property.units.length > 1 ? '起 / 月' : '/ 月' }}</span>
      </p>
      <p class="cd-reason"><OutlineIcon name="shield" :size="14" />{{ reason }}</p>
    </div>
    <div class="cd-card-footer">
      <div class="cd-owner">
        <span class="cd-owner-avatar">{{ property.ownerName.slice(0, 1) }}</span
        ><span>{{ property.ownerName }}<small>房东</small></span>
      </div>
      <button class="cm-button primary" @click="$emit('apply', property)">
        申请合作<OutlineIcon name="arrow" :size="14" />
      </button>
    </div>
  </article>
</template>
