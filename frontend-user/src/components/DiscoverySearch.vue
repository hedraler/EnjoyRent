<script setup lang="ts">
import OutlineIcon from './OutlineIcon.vue'

const form = defineModel<{ city: string; q: string }>({ required: true })
defineProps<{ busy?: boolean }>()
defineEmits<{ search: [] }>()
</script>

<template>
  <header class="discovery-top">
    <form
      id="discovery-search"
      class="browse-form discovery-search"
      role="search"
      aria-label="查找房源"
      @submit.prevent="$emit('search')"
    >
      <div class="discovery-city">
        <OutlineIcon name="pin" :size="19" />
        <label class="visually-hidden" for="browse-city">城市</label>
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
        placeholder="搜索房源标题，找到喜欢的家"
        maxlength="80"
        enterkeyhint="search"
      />
      <button class="discovery-search-button" :disabled="busy" aria-label="查找房源">
        <OutlineIcon name="search" :size="21" /><span>搜索</span>
      </button>
    </form>
  </header>
</template>
