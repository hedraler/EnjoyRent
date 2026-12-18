<script setup lang="ts">
import { homeLayout, type OwnerHome } from '../owner-workspace'
import OwnerHomePhoto from './OwnerHomePhoto.vue'
defineProps<{ home: OwnerHome }>()
</script>
<template>
  <div class="ow-detail-property">
    <OwnerHomePhoto :id="home.photoId" :title="home.title" />
    <div>
      <small
        >出租对象<span v-if="home.unitId"> #{{ home.unitId }}</span></small
      ><strong>
        {{ home.title }}
        <span v-if="home.unit" class="ow-unit-name">{{ home.title ? '·\u00a0' : '' }}{{ home.unit }}</span>
      </strong>
      <p>{{ [home.district, homeLayout(home)].filter(Boolean).join(' · ') }}</p>
    </div>
  </div>
</template>
