<script setup lang="ts">
import { useRouter } from 'vue-router'
import OutlineIcon from './OutlineIcon.vue'

const form = defineModel<{ city: string; q: string }>({ default: () => ({ city: '', q: '' }) })
defineProps<{ busy?: boolean; compact?: boolean }>()
const router = useRouter()
function searchHomes() {
  void router.push({ path: '/find', query: { city: form.value.city.trim(), q: form.value.q.trim() } })
}
</script>

<template>
  <component :is="compact ? 'div' : 'header'" :class="compact ? 'compose-search' : 'discovery-top'">
    <form
      id="discovery-search"
      class="browse-form discovery-search"
      role="search"
      aria-label="查找房源"
      @submit.prevent="searchHomes"
    >
      <div class="discovery-city">
        <OutlineIcon name="pin" :size="19" />
        <label class="visually-hidden" for="browse-city">{{ compact ? '搜索房源的城市' : '城市' }}</label>
        <input
          id="browse-city"
          v-model="form.city"
          placeholder="全国"
          maxlength="50"
          autocomplete="address-level2"
        />
      </div>
      <span class="search-divider" aria-hidden="true"></span>
      <label class="visually-hidden" for="browse-keyword">关键词</label>
      <input
        id="browse-keyword"
        v-model="form.q"
        class="discovery-keyword"
        :placeholder="compact ? '搜索房源' : '搜索房源标题，找到喜欢的家'"
        maxlength="80"
        enterkeyhint="search"
      />
      <button class="discovery-search-button" :disabled="busy" aria-label="查找房源">
        <OutlineIcon name="search" :size="compact ? 17 : 21" /><span v-if="!compact">搜索</span>
      </button>
    </form>
  </component>
</template>
