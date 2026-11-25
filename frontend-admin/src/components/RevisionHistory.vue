<script setup lang="ts">
import { ref } from 'vue'
import { request } from '../api'
import { localTime, type Page, type Revision } from '../types'
import PaginationBar from './PaginationBar.vue'
const props = defineProps<{ id: number; admin?: boolean }>()
const result = ref<Page<Revision>>({ items: [], page: 1, size: 5, total: 0 })
const loaded = ref(false),
  busy = ref(false),
  error = ref('')
async function load(page = 1) {
  busy.value = true
  error.value = ''
  try {
    result.value = await request(
      `/api/${props.admin ? 'admin' : 'owner'}/properties/${props.id}/revisions?page=${page}&size=5`,
    )
    loaded.value = true
  } catch (e) {
    error.value = (e as Error).message
  } finally {
    busy.value = false
  }
}
</script>
<template>
  <div class="revision-history">
    <button type="button" class="text-button" :disabled="busy" @click="load()">
      {{ busy ? '读取中…' : '查看内容版本' }}
    </button>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <div v-if="loaded">
      <details v-for="revision in result.items" :key="revision.revisionNumber">
        <summary>内容版本 {{ revision.revisionNumber }} · {{ localTime(revision.createdAt) }}</summary>
        <p>{{ revision.snapshot.input.title }}</p>
        <p>
          {{ revision.snapshot.input.city }} {{ revision.snapshot.input.district }}
          {{ revision.snapshot.input.community }} {{ revision.snapshot.input.address }}
        </p>
        <p class="description">{{ revision.snapshot.input.description }}</p>
        <p v-for="unit in revision.snapshot.units" :key="unit.id">
          {{ unit.code }} · {{ unit.name }} · {{ unit.area }} m²
        </p>
      </details>
      <PaginationBar :page="result.page" :size="result.size" :total="result.total" @change="load" />
    </div>
  </div>
</template>
