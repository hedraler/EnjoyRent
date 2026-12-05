<script setup lang="ts">
import { homeLayout, homeName, type OwnerHome } from '../owner-workspace'
import OwnerHomePhoto from './OwnerHomePhoto.vue'
defineProps<{ home: OwnerHome }>()
</script>
<template>
  <div class="ow-detail-property">
    <OwnerHomePhoto :id="home.photoId" :title="home.title" />
    <div>
      <small
        >出租对象<span v-if="home.unitId"> #{{ home.unitId }}</span></small
      ><strong>{{ homeName(home) }}</strong>
      <p>{{ [home.district, homeLayout(home)].filter(Boolean).join(' · ') }}</p>
    </div>
  </div>
</template>
