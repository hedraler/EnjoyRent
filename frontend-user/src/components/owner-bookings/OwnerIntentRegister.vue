<script setup lang="ts">
import { ref } from 'vue'
import type { Intent } from '../../journey'
import OutlineIcon from '../OutlineIcon.vue'
import OwnerIntentPicker from './OwnerIntentPicker.vue'
import {
  filterNames,
  intentHome,
  intentPhase,
  type FilterKind,
  type IntentFilters,
  type IntentOption,
} from './intent-filters'
const props = defineProps<{
  rows: Intent[]
  total: number
  page: number
  size: number
  selected?: number
  filters: IntentFilters
  keyword: string
  disabled: boolean
  loading: boolean
}>()
const emit = defineEmits<{
  select: [id: number]
  page: [page: number]
  filters: [filters: IntentFilters]
  search: [text: string]
  clear: []
}>()
const picker = ref<FilterKind | null>(null)
function apply(kind: FilterKind, option: IntentOption | null) {
  emit('filters', { ...props.filters, [kind]: option })
  picker.value = null
}
</script>
<template>
  <aside class="oi-register" aria-label="意向记录">
    <header>
      <h2>意向记录</h2>
      <small>{{ loading ? '读取中' : total + ' 笔' }}</small>
    </header>
    <label class="oi-search"
      ><OutlineIcon name="search" :size="16" /><input
        type="search"
        aria-label="查找房源或意向号"
        placeholder="查找房源或意向号"
        maxlength="100"
        :disabled="disabled"
        :value="keyword"
        @input="emit('search', ($event.target as HTMLInputElement).value)"
    /></label>
    <div class="oi-filters">
      <div v-for="(label, kind) in filterNames" :key="kind" :class="{ chosen: filters[kind] }">
        <button
          :disabled="disabled"
          aria-haspopup="dialog"
          :aria-label="'选择' + label + (filters[kind] ? '，当前为' + filters[kind]?.name : '')"
          @click="picker = kind"
        >
          <OutlineIcon :name="kind === 'property' ? 'building' : 'user'" :size="14" /><b>{{
            filters[kind]?.name || '选择' + label
          }}</b
          ><OutlineIcon name="chevron" :size="13" />
        </button>
        <button
          v-if="filters[kind]"
          :disabled="disabled"
          :aria-label="'移除' + label + '条件'"
          @click="apply(kind, null)"
        >
          <OutlineIcon name="close" :size="14" />
        </button>
      </div>
    </div>
    <div v-if="filters.property || filters.tenant" class="oi-condition">
      <span>已选 {{ Number(!!filters.property) + Number(!!filters.tenant) }} 项条件</span
      ><button :disabled="disabled" @click="emit('clear')">清空筛选</button>
    </div>
    <div class="oi-records" :aria-busy="loading">
      <button
        v-for="i in rows"
        :key="i.id"
        :disabled="disabled"
        :aria-pressed="selected === i.id"
        :aria-label="'成交意向 #' + i.id + ' ' + intentHome(i)"
        @click="emit('select', i.id)"
      >
        <span
          ><small>#{{ i.id }}</small
          ><b :data-status="i.status">{{ intentPhase(i) }}</b></span
        ><strong>{{ intentHome(i) }}</strong
        ><small
          >{{ i.tenantName || '租客 #' + i.tenantUserId }} ｜ {{ i.home?.unitName || '单元 #' + i.unitId }} ｜
          {{ i.contractId ? '线上合同' : '线下凭证' }}</small
        >
      </button>
    </div>
    <p v-if="!rows.length && !loading" class="oi-no-records">暂无匹配记录</p>
    <div v-if="total > size" class="oi-page-nav">
      <span>第 {{ page }} / {{ Math.ceil(total / size) }} 页</span>
      <div>
        <button
          aria-label="上一页"
          :disabled="disabled || loading || page <= 1"
          @click="emit('page', page - 1)"
        >
          ‹</button
        ><button
          aria-label="下一页"
          :disabled="disabled || loading || page * size >= total"
          @click="emit('page', page + 1)"
        >
          ›
        </button>
      </div>
    </div>
    <OwnerIntentPicker
      v-if="picker"
      :key="picker"
      :kind="picker"
      :applied="filters[picker]"
      @close="picker = null"
      @apply="apply(picker!, $event)"
    />
  </aside>
</template>
