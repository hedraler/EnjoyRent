<script setup lang="ts">
import { useCouponClaims } from '../use-coupon-claims'
import { stages } from '../coupons'
import { money, localTime } from '../types'
import '../coupons.css'

const props = defineProps<{ propertyId: number }>()
const { items, busy, loading, error, errors, focus, claim, load } = useCouponClaims(() => props.propertyId)
</script>

<template>
  <section v-if="items.length || error" class="unit-coupons" aria-label="房东优惠券">
    <header>
      <h2>房东优惠券</h2>
      <button class="text-button" :disabled="loading" @click="load()">刷新状态</button>
    </header>
    <p v-if="error" role="alert">{{ error }}</p>
    <article v-for="row in items" :key="row.id" class="unit-coupon" :class="{ focused: focus === row.id }">
      <div>
        <b>{{ row.name }}</b>
        <p class="coupon-value">首期满 ¥{{ money(row.thresholdFen) }} 减 <b>¥{{ money(row.discountFen) }}</b></p>
        <small v-if="row.state === 'UPCOMING'">{{ localTime(row.claimStart) }} 开抢 · </small>
        <small>{{ localTime(row.useUntil) }} 前使用</small>
      </div>
      <RouterLink v-if="['CLAIMED','SUCCESS'].includes(row.state)" to="/me/coupons">已领取 · 查看我的优惠券</RouterLink>
      <button v-else :disabled="loading || busy[row.id] || !['AVAILABLE','PROCESSING'].includes(row.state)" @click="claim(row)">
        {{ row.state === 'AVAILABLE' ? '领取优惠券' : row.state === 'PROCESSING' && !busy[row.id] ? '查询进度' : stages[row.state] }}
      </button>
      <p v-if="errors[row.id]" role="status" class="unit-warning">{{ errors[row.id] }}</p>
    </article>
  </section>
</template>
<style scoped>
.unit-coupon.focused { border-inline-start:3px solid var(--green); padding-left:12px; }
.unit-coupon .unit-warning { flex-basis:100%; }
</style>
