<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { request } from '../../api'
import type { Page, Property, Unit } from '../../types'
import type { BookingHome } from './booking-calendar'

const props = defineProps<{ linkedUnit?: number; propertyId?: number }>()
const emit = defineEmits<{ choose: [home: BookingHome | null] }>()
const query = ref(''),
  list = ref<Property[]>([]),
  page = ref(1),
  total = ref(0)
const chosen = ref<BookingHome | null>(null),
  selected = ref(''),
  error = ref(''),
  loading = ref(false)
let revision = 0

type Choice = BookingHome & { propertyId: number }

function summary(property: Property, unit: Unit): Choice {
  return {
    propertyId: property.id,
    unitId: unit.id!,
    unitName: unit.name,
    title: property.title,
    community: property.community,
    city: property.city,
    district: property.district,
    coverFileId: unit.details?.photoFileIds?.[0] ?? property.photoFileIds?.[0] ?? null,
  }
}
const options = computed(() =>
  list.value.flatMap((property) =>
    property.units.filter((unit) => unit.id).map((unit) => summary(property, unit)),
  ),
)
function choose(home: BookingHome | null) {
  chosen.value = home
  emit('choose', home)
}
async function available(home: Choice) {
  const states = await request<{ unitId: number; status: string }[]>(
    '/api/properties/' + home.propertyId + '/availability',
    {},
    false,
  )
  if (!states.some((item) => item.unitId === home.unitId && item.status === 'AVAILABLE'))
    throw new Error('该出租单元当前不可预约，请选择其他单元')
  return home
}
async function selectUnit() {
  const sequence = ++revision
  const home = options.value.find((u) => String(u.unitId) === selected.value)
  choose(null)
  error.value = ''
  if (!home) return
  loading.value = true
  try {
    const verified = await available(home)
    if (sequence === revision) choose(verified)
  } catch (e) {
    if (sequence === revision) error.value = (e as Error).message
  } finally {
    if (sequence === revision) loading.value = false
  }
}
async function load(pageNumber = 1) {
  const sequence = ++revision
  loading.value = true
  error.value = ''
  choose(null)
  try {
    if (props.linkedUnit) {
      if (!props.propertyId) {
        choose({
          unitId: props.linkedUnit,
          unitName: '单元 #' + props.linkedUnit,
          title: '',
          community: '',
          city: '',
          district: '',
          coverFileId: null,
        })
        return
      }
      const property = await request<Property>('/api/properties/' + props.propertyId, {}, false)
      const unit = property.units?.find((u) => u.id === props.linkedUnit)
      if (!unit) throw new Error('这个出租单元当前不可预约，请重新选择房源')
      const verified = await available(summary(property, unit))
      if (sequence === revision) choose(verified)
    } else {
      const params = new URLSearchParams({ q: query.value.trim(), page: String(pageNumber), size: '12' })
      const result = await request<Page<Property>>('/api/properties?' + params, {}, false)
      if (sequence !== revision) return
      list.value = result.items
      page.value = result.page
      total.value = result.total
      selected.value = ''
    }
  } catch (e) {
    if (sequence === revision) error.value = (e as Error).message
  } finally {
    if (sequence === revision) loading.value = false
  }
}
watch(
  () => [props.propertyId, props.linkedUnit],
  () => load(),
  { immediate: true },
)
</script>
<template>
  <div class="ob-unit-picker">
    <template v-if="!linkedUnit">
      <div class="ob-unit-search">
        <input
          v-model="query"
          aria-label="搜索小区或房源"
          placeholder="搜索小区或房源"
          @keydown.enter.prevent="load()"
        /><button type="button" @click="load()">搜索</button>
      </div>
      <label
        >出租单元<select v-model="selected" required :disabled="loading" @change="selectUnit">
          <option value="" disabled>{{ loading ? '正在读取出租单元…' : '请选择出租单元' }}</option>
          <option v-for="u in options" :key="u.unitId" :value="String(u.unitId)">
            {{ u.community || u.title }}　{{ u.unitName }} · #{{ u.unitId }}
          </option>
        </select></label
      >
      <div v-if="total > 12" class="ob-picker-pages">
        <button type="button" :disabled="loading || page === 1" @click="load(page - 1)">上一页</button
        >{{ page }} / {{ Math.ceil(total / 12)
        }}<button type="button" :disabled="loading || page * 12 >= total" @click="load(page + 1)">
          下一页
        </button>
      </div>
      <p v-else-if="!loading && !options.length && !error" class="ob-hint">未找到可选房源，请更换关键词。</p>
    </template>
    <template v-else
      ><b>出租单元</b>
      <div class="ob-unit-fixed">
        <strong>{{
          chosen
            ? [chosen.community || chosen.title, chosen.unitName].filter(Boolean).join('　')
            : loading
              ? '正在读取…'
              : '暂不可选'
        }}</strong
        ><span>单元 #{{ linkedUnit }}</span>
      </div></template
    >
    <p v-if="error" role="alert" class="ob-alert">
      {{ error }} <button type="button" class="ob-link" @click="load(page)">重试</button>
    </p>
  </div>
</template>
