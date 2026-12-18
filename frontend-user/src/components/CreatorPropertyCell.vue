<script setup lang="ts">
import { ref, watch } from 'vue'
import type { PropertySummary } from '../creator-management'
import OutlineIcon from './OutlineIcon.vue'
const props = defineProps<{ property: PropertySummary; compact?: boolean }>()
const failed = ref(false)
watch(
  () => props.property.photoFileId,
  () => (failed.value = false),
)
</script>
<template>
  <div class="cm-property-cell">
    <div v-if="!compact" class="cm-property-photo">
      <img
        v-if="property.photoFileId && !failed"
        :src="`/api/files/${property.photoFileId}/content`"
        :alt="property.title"
        @error="failed = true"
      /><OutlineIcon v-else name="building" :size="24" />
    </div>
    <div class="cm-property-copy">
      <p class="cm-cell-title" :title="`${property.title} · ${property.unitName}`">
        {{ property.title }} <span class="cm-unit-name">·&nbsp;{{ property.unitName }}</span>
      </p>
      <p class="cm-cell-sub">
        {{
          [
            property.district,
            property.rentalMode === 'ROOM' ? '分间出租' : property.rentalMode === 'WHOLE' ? '整套出租' : '',
            property.area ? `${property.area}㎡` : '',
          ]
            .filter(Boolean)
            .join(' · ') || `出租对象 #${property.unitId}`
        }}
      </p>
      <p v-if="!compact && property.ownerName" class="cm-property-owner">
        <span>{{ property.ownerName.slice(0, 1) }}</span
        >{{ property.ownerName }}
      </p>
    </div>
  </div>
</template>
