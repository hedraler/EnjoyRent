<script setup lang="ts">
import { computed } from 'vue'
import type { Region } from '../location'
import { matchRegion, provinces } from '../region-options'

const model = defineModel<Region>({ required: true })
defineProps<{ required?: boolean }>()

const fields = computed(() => {
  const { province, city, district } = matchRegion(model.value)
  return [
    { key: 'province', label: '省份', options: provinces, selected: province, disabled: false },
    { key: 'city', label: '城市', options: province?.children ?? [], selected: city, disabled: !province },
    { key: 'district', label: '区县', options: city?.children ?? [], selected: district, disabled: !city },
  ] as const
})

function change(field: (typeof fields.value)[number], event: Event) {
  const code = (event.target as HTMLSelectElement).value
  const name = field.options.find((item) => item.value === code)?.text ?? ''
  const { province, city } = model.value
  if (field.key === 'province') model.value = { province: name, city: '', district: '' }
  else if (field.key === 'city') model.value = { province, city: name, district: '' }
  else model.value = { province, city, district: name }
}
</script>

<template>
  <div class="region-picker">
    <label v-for="field in fields" :key="field.key">
      <span>{{ field.label }}</span>
      <select
        :aria-label="field.label"
        :title="model[field.key] || undefined"
        :value="field.selected?.value ?? (model[field.key] ? 'unlisted' : '')"
        :disabled="field.disabled"
        :required="required"
        @change="change(field, $event)"
      >
        <option value="">{{ required ? '请选择' : '全部' }}{{ field.label }}</option>
        <!-- 旧地址、定位结果和仅含城市的链接可能没有对应的目录编码。 -->
        <option v-if="model[field.key] && !field.selected" value="unlisted" disabled>
          {{ model[field.key] }}
        </option>
        <option v-for="item in field.options" :key="item.value" :value="item.value">{{ item.text }}</option>
      </select>
    </label>
  </div>
</template>

<style scoped>
.region-picker {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: var(--region-gap, 12px);
}
label,
select {
  min-width: 0;
}
select {
  width: 100%;
  text-overflow: ellipsis;
}
</style>
