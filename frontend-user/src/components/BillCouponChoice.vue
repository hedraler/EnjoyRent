<script setup lang="ts">
import type { Ticket } from '../coupons'
import { money } from '../types'
import '../coupons.css'
defineProps<{ options: Ticket[]; couponId: number; busy: boolean; loading: boolean; error: string }>()
defineEmits<{ choose: [id: number]; reload: [] }>()
</script>
<template>
  <p v-if="loading" role="status">正在读取本账单可用的优惠券…</p>
  <p v-else-if="error" class="alert" role="alert">
    {{ error }} <button class="text-button" @click="$emit('reload')">重试读取优惠券</button>
  </p>
  <label v-else-if="options.length" class="coupon-select"
    >选择首期优惠券
    <select
      :value="couponId"
      :disabled="busy"
      @change="$emit('choose', Number(($event.target as HTMLSelectElement).value))"
    >
      <option :value="0">不使用优惠券</option>
      <option v-for="u in options" :key="u.id" :value="u.id">
        {{ u.name }} · 满 ¥{{ money(u.thresholdFen) }} 减 ¥{{ money(u.discountFen) }}
      </option>
    </select>
  </label>
  <p v-else class="muted">本账单暂无可用优惠券。</p>
</template>
