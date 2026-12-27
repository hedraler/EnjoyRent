<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useCouponClaims } from '../use-coupon-claims'
import { countdown, stages } from '../coupons'
import { money, localTime } from '../types'
import OutlineIcon from './OutlineIcon.vue'

const rail = ref<HTMLElement>()
const perPage = ref(window.innerWidth < 820 ? 1 : window.innerWidth < 1300 ? 2 : 3)
const { items, loading, busy, page, pages, errors, error, focus, now, claim, load } = useCouponClaims(undefined, () => perPage.value)
// 每页数量变化会同时改变栏高。在下一帧统一改列数，避免在尺寸通知里再次排版。
let frame = 0
const observer = new ResizeObserver(([box]) => {
  cancelAnimationFrame(frame)
  if (!box?.contentRect.width) return
  const columns = Math.max(1, Math.min(3, Math.floor((box.contentRect.width + 14) / 335)))
  if (columns !== perPage.value) frame = requestAnimationFrame(() => { perPage.value = columns })
})
onMounted(() => { if (rail.value) observer.observe(rail.value) })
onBeforeUnmount(() => {
  observer.disconnect()
  cancelAnimationFrame(frame)
})
watch(perPage, () => load(1, focus.value))
function due(state: string, start: string, end: string) {
  if (state === 'UPCOMING') return '距开抢 ' + countdown(Date.parse(start) - now.value)
  if (state === 'AVAILABLE') return '距结束 ' + countdown(Date.parse(end) - now.value)
  return stages[state] || '暂停领取'
}
</script>

<template>
  <div ref="rail" class="flash-rail">
    <section v-if="items.length || error" class="flash-section" aria-label="限时抢券" :aria-busy="loading">
      <header>
        <h2><OutlineIcon name="ticket" :size="22" />限时抢券</h2>
        <button type="button" class="text-button flash-refresh" :disabled="loading" @click="load(page)">刷新</button>
        <nav v-if="pages > 1" aria-label="优惠活动翻页">
          <button type="button" :disabled="page === 1 || loading" aria-label="上一页活动" @click="load(page - 1)"><OutlineIcon name="next" :size="18" /></button>
          <span>{{ page }} / {{ pages }}</span>
          <button type="button" :disabled="page === pages || loading" aria-label="下一页活动" @click="load(page + 1)"><OutlineIcon name="next" :size="18" /></button>
        </nav>
      </header>
      <p v-if="error" class="flash-error" role="alert">{{ error }} <button class="text-button" @click="load(1)">重试</button></p>
      <div v-if="items.length" class="flash-row" :style="{ '--count': perPage }">
        <article v-for="o in items" :key="o.id" :data-activity="o.id" :class="{ 'flash-focus': o.id === focus }">
          <div class="flash-head">
            <span class="flash-price">¥<b>{{ money(o.discountFen) }}</b></span>
            <div><h3 :title="o.name">{{ o.name }}</h3><p>满 ¥{{ money(o.thresholdFen) }} 可用</p></div>
          </div>
          <p class="flash-owner" :title="o.ownerName">房东 {{ o.ownerName }} · 名下房源首期租金</p>
          <small>{{ localTime(o.useUntil) }} 前使用</small>
          <div class="flash-claim">
            <div>
              <time>{{ due(o.state, o.claimStart, o.claimEnd) }}</time>
              <small>{{ o.remaining == null ? '库存核对中' : '剩余 ' + o.remaining + ' 张' }}</small>
            </div>
            <RouterLink v-if="o.state === 'SUCCESS'" to="/me/coupons" aria-label="查看我的优惠券">查看我的优惠券</RouterLink>
            <button v-else-if="o.state === 'PROCESSING' && !busy[o.id]" type="button" @click="claim(o)">查询进度</button>
            <button v-else type="button" :disabled="loading || busy[o.id] || o.state !== 'AVAILABLE'" @click="claim(o)">
              {{ o.state === 'AVAILABLE' ? (busy[o.id] ? '提交中' : '立即抢券') : stages[o.state] }}
            </button>
          </div>
          <p v-if="errors[o.id]" class="flash-error" role="status">{{ errors[o.id] }}</p>
        </article>
      </div>
    </section>
  </div>
</template>

<style scoped>
.flash-rail { width:100%; min-width:0; }
.flash-section { --deal:var(--theme-warning,#a64218); margin:8px 0 14px; color:var(--ink); }
.flash-section > header,.flash-section h2,.flash-section nav,.flash-head,.flash-claim { display:flex; align-items:center; }
.flash-section > header { gap:12px; margin-bottom:8px; }
.flash-section h2 { gap:8px; font-size:20px; margin:0; line-height:1.5; }
.flash-section h2 svg { color:var(--deal); }
.flash-section nav { gap:4px; margin-left:auto; font-size:13px; color:var(--theme-muted,#59675f); font-variant-numeric:tabular-nums; }
.flash-section nav button,.flash-section .flash-refresh { padding:0 8px; border:0; background:none; color:var(--theme-muted,#5c6e64); font-size:13px; min-height:40px; }
.flash-section nav button { display:grid; place-items:center; width:40px; border-radius:50%; }
.flash-section nav button:disabled { opacity:.34; }
.flash-section nav button:first-child svg { transform:rotate(180deg); }
.flash-section nav button:hover:not(:disabled) { background:var(--theme-hover,#edf5ef); }
.flash-row { display:grid; grid-template-columns:repeat(var(--count),minmax(0,1fr)); gap:14px; }
.flash-section article { min-width:0; padding:14px 18px; background:var(--theme-warning-soft,#fff6eb); border:1px solid var(--theme-border,#f4dcc1); border-radius:16px; }
.flash-section article.flash-focus { border-color:var(--deal); }
.flash-head { gap:14px; }
.flash-head > div { min-width:0; }
.flash-price { display:flex; align-items:baseline; gap:2px; max-width:48%; font-weight:700; color:var(--deal); line-height:1.2; }
.flash-price b { overflow-wrap:anywhere; font-size:31px; letter-spacing:-.04em; }
.flash-head h3,.flash-owner { text-overflow:ellipsis; overflow:hidden; white-space:nowrap; }
.flash-head h3 { font-size:16px; margin:0; line-height:1.4; }
.flash-section p,.flash-section small { margin:0; font-size:13px; line-height:1.55; color:var(--theme-muted,#695844); }
.flash-section .flash-owner { margin-top:8px; }
.flash-claim { gap:8px; justify-content:space-between; padding-top:10px; margin-top:10px; border-top:1px dashed var(--theme-border,#dfc6a6); }
.flash-claim time { display:block; font-variant-numeric:tabular-nums; font-weight:650; font-size:13px; color:var(--deal); }
.flash-claim button,.flash-claim a { min-height:42px; background:#a53e14; color:white; border:0; padding:0 14px; border-radius:12px; display:inline-flex; align-items:center; font-size:14px; font-weight:600; }
.flash-claim button:hover:not(:disabled) { background:#8c300e; }
.flash-claim button:disabled { color:var(--theme-muted,#6f5545); background:var(--theme-hover,#f2e4d3); opacity:1; }
.flash-claim a { background:var(--theme-surface,#fff); color:var(--deal); }
.flash-section .flash-error { color:var(--theme-danger,#9c3215); margin-top:8px; }
@media(max-width:680px){
  .flash-section { margin:0 0 8px; }
  .flash-section h2 { font-size:18px; }
  .flash-section > header { gap:4px; margin-bottom:4px; }
  .flash-section nav { gap:0; }
  .flash-section nav button,.flash-claim button,.flash-claim a { min-height:44px; }
  .flash-section article { padding:13px 16px; }
  .flash-head h3 { font-size:15px; }
  .flash-section .flash-owner { margin-top:5px; }
}
</style>
