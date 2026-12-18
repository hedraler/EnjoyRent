<script setup lang="ts">
import { onBeforeUnmount, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { hasRole, post, request, user } from '../api'
import { money, localTime } from '../types'
import type { Offer, ClaimResult } from '../coupons'
import '../coupons.css'

const props = defineProps<{ propertyId: number }>()
const route = useRoute(),
  router = useRouter()
const offers = ref<Offer[]>([]),
  errors = ref<Record<number, string>>({}),
  busy = ref<Record<number, boolean>>({})
const error = ref(''),
  loading = ref(false)
let generation = 0
let listing: AbortController | undefined
const timers = new Map<number, ReturnType<typeof setTimeout>>()
const labels: Record<string, string> = {
  AVAILABLE: '领取优惠券',
  PROCESSING: '领取处理中',
  SUCCESS: '领取成功',
  CLAIMED: '已领',
  FAILED: '本次领取未成功',
  SOLD_OUT: '已抢完',
  ENDED: '活动结束',
  UPCOMING: '尚未开始',
  PAUSED: '领取暂缓',
}
function cancel() {
  ++generation
  listing?.abort()
  for (const t of timers.values()) clearTimeout(t)
  timers.clear()
}
function path(o: Offer) {
  return '/api/coupon-campaigns/' + o.id + '/claims'
}
async function poll(o: Offer, seq: number, delay = 500) {
  if (!o.claimId || seq !== generation) return
  try {
    const r = await request<ClaimResult>(path(o) + '/' + o.claimId)
    if (seq !== generation) return
    o.state = r.status
    errors.value[o.id] = r.reason || ''
    if (r.status === 'PROCESSING')
      timers.set(
        o.id,
        setTimeout(() => void poll(o, seq, Math.min(delay * 2, 4000)), delay),
      )
  } catch (e) {
    if (seq === generation) errors.value[o.id] = (e as Error).message
  }
}
async function load() {
  cancel()
  listing = new AbortController()
  const seq = generation
  offers.value = []
  busy.value = {}
  errors.value = {}
  error.value = ''
  loading.value = true
  try {
    const data = await request<Offer[]>('/api/properties/' + props.propertyId + '/coupons', { signal: listing.signal })
    if (seq !== generation) return
    offers.value = data
    for (const o of offers.value)
      if (o.claimId && ['PROCESSING', 'FAILED'].includes(o.state)) void poll(o, seq)
  } catch (e) {
    if (seq === generation) error.value = (e as Error).message
  } finally {
    if (seq === generation) loading.value = false
  }
}
async function claim(o: Offer) {
  if (!user.value) {
    await router.push({ path: '/login', query: { redirect: route.fullPath } })
    return
  }
  if (!hasRole('TENANT')) {
    errors.value[o.id] = '需要租客身份才能领取。'
    return
  }
  if (busy.value[o.id]) return
  const seq = generation
  busy.value[o.id] = true
  errors.value[o.id] = ''
  try {
    if (o.claimId) {
      await poll(o, seq)
      return
    }
    const r = await post<ClaimResult>(path(o), {})
    if (seq !== generation) return
    o.claimId = r.claimId
    o.state = r.status
    if (o.claimId) {
      await poll(o, seq)
    }
  } catch (e) {
    if (seq === generation) errors.value[o.id] = (e as Error).message
  } finally {
    if (seq === generation) busy.value[o.id] = false
  }
}
watch([() => props.propertyId, () => user.value?.id], () => void load(), { immediate: true })
onBeforeUnmount(cancel)
</script>
<template>
  <section v-if="offers.length || error" class="unit-coupons" aria-label="房东优惠券">
    <header>
      <h2>房东优惠券</h2>
      <RouterLink v-if="user" to="/me/coupons">我的优惠券</RouterLink>
    </header>
    <p v-if="error" role="alert">{{ error }} <button class="text-button" @click="load">重新读取</button></p>
    <article v-for="o in offers" :key="o.id" class="unit-coupon">
      <div>
        <strong>{{ o.name }}</strong>
        <p class="coupon-value">
          首期满 ¥{{ money(o.thresholdFen) }} 减 <b>¥{{ money(o.discountFen) }}</b>
        </p>
        <small
          >领券 {{ localTime(o.claimStart) }} 至 {{ localTime(o.claimEnd) }}<br />用券截止
          {{ localTime(o.useUntil) }}</small
        >
      </div>
      <div aria-live="polite">
        <button v-if="o.state === 'AVAILABLE'" :disabled="busy[o.id]" @click="claim(o)">
          {{ busy[o.id] ? '正在提交…' : errors[o.id] ? '重试领取' : '领取优惠券' }}
        </button>
        <span v-else class="badge">{{ labels[o.state] }}</span>
        <button v-if="o.state === 'PAUSED'" class="text-button" @click="load">重新读取</button>
        <p v-if="errors[o.id]" role="alert">
          {{ errors[o.id] }}
          <button
            v-if="o.claimId && o.state === 'PROCESSING'"
            class="text-button"
            :disabled="busy[o.id]"
            @click="claim(o)"
          >
            重试查询
          </button>
        </p>
      </div>
    </article>
  </section>
</template>
