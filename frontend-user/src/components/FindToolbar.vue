<script lang="ts">
import type { Region } from '../location'

export interface FindFilters extends Region {
  rentalMode: string
  minRent: string
  maxRent: string
  sort: string
}
</script>
<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import OutlineIcon from './OutlineIcon.vue'
import RegionPicker from './RegionPicker.vue'
import { rentalModeName } from '../types'
import { locationDisabled } from '../location'
import { rentRange } from '../find-rent'

const form = defineModel<FindFilters>({ required: true })
const props = defineProps<{ locating: boolean; rentIssue?: boolean }>()
const emit = defineEmits<{ edit: []; apply: [rentChanged?: boolean]; locate: []; recheck: []; reset: [] }>()
type Menu = 'region' | 'rent'
const menu = ref<Menu | null>(null)
const menuForm = ref<HTMLFormElement | null>(null)
const draftRegion = ref<Region>({ province: '', city: '', district: '' })
const draftRent = ref({ minRent: '', maxRent: '' })
const rentError = ref('')
let trigger: HTMLButtonElement | null = null
const cityLabel = computed(
  () => Array.from(new Set([form.value.province, form.value.city].filter(Boolean))).join(' / ') || '选择城市',
)
const rentLabel = computed(() => {
  if (props.rentIssue) return '需修改'
  const { minRent, maxRent } = form.value
  const format = (amount: string) => Number(amount).toLocaleString('zh-CN', { maximumFractionDigits: 2 })
  if (minRent && maxRent) return `${format(minRent)} – ${format(maxRent)} 元`
  if (minRent) return `${format(minRent)} 元起`
  if (maxRent) return `${format(maxRent)} 元以内`
  return '不限'
})

function closeMenu(restoreFocus = false) {
  menu.value = null
  if (restoreFocus) trigger?.focus()
}
async function toggleMenu(kind: Menu, event: MouseEvent, focusDistrict = false) {
  if (menu.value === kind && trigger === event.currentTarget) return closeMenu()
  trigger = event.currentTarget as HTMLButtonElement
  if (kind === 'rent') {
    rentError.value = ''
    const { minRent, maxRent } = form.value
    draftRent.value = { minRent, maxRent }
  } else if (menu.value !== 'region') {
    const { province, city, district } = form.value
    draftRegion.value = { province, city, district }
    if (props.locating) emit('edit')
  }
  menu.value = kind
  await nextTick()
  const controls = menuForm.value?.querySelectorAll<HTMLInputElement | HTMLSelectElement>('input, select')
  if (!controls?.length) return
  const enabled = Array.from(controls).filter((control) => !control.disabled)
  const target = focusDistrict ? (enabled.find((control) => !control.value) ?? enabled.at(-1)) : enabled[0]
  target?.focus()
}
function applyMenu() {
  if (menu.value === 'rent') {
    const { minRent, maxRent } = draftRent.value
    const range = rentRange(minRent, maxRent)
    if (range.error) {
      rentError.value = range.error
      menuForm.value?.querySelectorAll('input')[range.focus]?.focus()
      return
    }
  }
  form.value = { ...form.value, ...(menu.value === 'region' ? draftRegion.value : draftRent.value) }
  const rentChanged = menu.value === 'rent'
  closeMenu(true)
  emit('apply', rentChanged)
}
function clearRent() {
  draftRent.value = { minRent: '', maxRent: '' }
  applyMenu()
}
function outside(event: Event) {
  const target = event.target as Element
  if (menu.value === 'region' && target.closest('[aria-controls="find-region-menu"]')) return
  if (menu.value && !trigger?.contains(target) && !menuForm.value?.contains(target)) closeMenu()
}
onMounted(() => {
  document.addEventListener('pointerdown', outside)
  document.addEventListener('focusin', outside)
})
onBeforeUnmount(() => {
  document.removeEventListener('pointerdown', outside)
  document.removeEventListener('focusin', outside)
})
</script>

<template>
  <header class="find-header" @keydown.esc="menu && closeMenu(true)">
    <div class="find-mast">
      <div class="find-mast-left">
        <h1>找房</h1>
        <div class="find-control">
          <button
            class="find-city"
            aria-label="选择省份和城市"
            :aria-description="cityLabel"
            :title="cityLabel"
            :aria-expanded="menu === 'region'"
            aria-controls="find-region-menu"
            @click="toggleMenu('region', $event)"
          >
            <OutlineIcon name="pin" :size="17" /><span>{{ cityLabel }}</span
            ><OutlineIcon name="chevron" :size="14" />
          </button>
        </div>
      </div>
      <slot name="assistant" />
    </div>
    <div class="find-band" role="group" aria-label="房源筛选">
      <span class="find-filter-name"><OutlineIcon name="filter" :size="18" />筛选</span>
      <div class="find-control">
        <button
          class="find-pick"
          aria-label="选择区县"
          :aria-description="form.district || '全部区县'"
          :aria-expanded="menu === 'region'"
          aria-controls="find-region-menu"
          @click="toggleMenu('region', $event, true)"
        >
          <span>区县</span><b :title="form.district">{{ form.district || '全部区县' }}</b
          ><OutlineIcon name="chevron" :size="13" />
        </button>
      </div>
      <label class="find-pick find-mode">
        <span>租赁方式</span><b aria-hidden="true">{{ rentalModeName[form.rentalMode] || '不限' }}</b>
        <OutlineIcon name="chevron" :size="13" />
        <select v-model="form.rentalMode" aria-label="租赁方式" @change="emit('apply')">
          <option value="">不限</option>
          <option value="WHOLE">整租</option>
          <option value="ROOM">分间</option>
        </select>
      </label>
      <div class="find-control">
        <button
          class="find-pick"
          aria-label="选择月租范围"
          :aria-description="rentLabel"
          :aria-expanded="menu === 'rent'"
          @click="toggleMenu('rent', $event)"
        >
          <span>月租</span><b>{{ rentLabel }}</b
          ><OutlineIcon name="chevron" :size="13" />
        </button>
        <form
          v-if="menu === 'rent'"
          ref="menuForm"
          class="find-popover find-rent-menu"
          @submit.prevent="applyMenu()"
          @input="rentError = ''; emit('edit')"
        >
          <label
            >最低月租（元）<input
              :value="draftRent.minRent"
              type="number"
              min="0"
              max="1000000"
              step="0.01"
              placeholder="不限"
              @input="draftRent.minRent = ($event.target as HTMLInputElement).value"
          /></label>
          <label
            >最高月租（元）<input
              :value="draftRent.maxRent"
              type="number"
              min="0"
              max="1000000"
              step="0.01"
              placeholder="不限"
              @input="draftRent.maxRent = ($event.target as HTMLInputElement).value"
          /></label>
          <p v-if="rentError" role="alert" class="find-rent-error">{{ rentError }}</p>
          <div class="find-menu-actions">
            <button type="button" @click="clearRent">不限月租</button><button>应用筛选</button>
          </div>
        </form>
      </div>
      <div class="find-tools">
        <button v-if="locationDisabled" class="find-locate" :disabled="locating" @click="emit('recheck')">
          <OutlineIcon name="locate" :size="15" />{{ locating ? '检测中…' : '重新检测定位' }}
        </button>
        <button v-else class="find-locate" :disabled="locating" @click="emit('locate')">
          <OutlineIcon name="locate" :size="15" />{{ locating ? '定位中…' : '使用当前位置' }}
        </button>
        <button class="find-reset" @click="emit('reset')">重置</button>
      </div>
    </div>
    <form
      v-if="menu === 'region'"
      id="find-region-menu"
      ref="menuForm"
      aria-label="地区筛选"
      class="find-popover find-region-menu"
      @submit.prevent="applyMenu()"
    >
      <RegionPicker v-model="draftRegion" @update:model-value="emit('edit')" />
      <div class="find-menu-actions">
        <button type="button" @click="draftRegion = { province: '', city: '', district: '' }">
          清空地区
        </button>
        <button>应用筛选</button>
      </div>
    </form>
  </header>
</template>
