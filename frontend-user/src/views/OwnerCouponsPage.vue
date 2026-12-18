<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { request, post, put } from '../api'
import { emptyPage } from '../journey'
import { localTime, money, type Page } from '../types'
import { couponFen, type Campaign } from '../coupons'
import { beijingInput, beijingInstant } from '../business-time'
import PaginationBar from '../components/PaginationBar.vue'
import '../coupons.css'

const api = '/api/owner/coupon-campaigns'
const list = ref(emptyPage<Campaign>()),
  editing = ref(false),
  target = ref<Campaign | null>(null)
const busy = ref(false),
  loading = ref(false),
  error = ref(''),
  notice = ref(''),
  stopping = ref(0)
let generation = 0
const blank = (now = Date.now()) => ({
  name: '',
  threshold: '',
  discount: '',
  total: 100,
  start: beijingInput(now),
  end: beijingInput(now + 7 * 86400_000),
  until: beijingInput(now + 30 * 86400_000),
})
const form = ref(blank())
const labels: Record<string, string> = {
  DRAFT: '草稿',
  PREPARING: '发布中',
  OPEN: '已发布',
  STOPPED: '已停止',
}
async function load(page = 1) {
  const seq = ++generation
  loading.value = true
  try {
    const data = await request<Page<Campaign>>(api + '?page=' + page + '&size=12')
    if (seq === generation) list.value = data
  } catch (e) {
    if (seq === generation) error.value = (e as Error).message
  } finally {
    if (seq === generation) loading.value = false
  }
}
function edit(c?: Campaign) {
  notice.value = ''
  error.value = ''
  target.value = c ?? null
  editing.value = true
  stopping.value = 0
  form.value = c
    ? {
        name: c.name,
        threshold: String(c.thresholdFen / 100),
        discount: String(c.discountFen / 100),
        total: c.total,
        start: beijingInput(c.claimStart),
        end: beijingInput(c.claimEnd),
        until: beijingInput(c.useUntil),
      }
    : blank()
}
function retryList() {
  error.value = ''
  void load(list.value.page)
}
async function save() {
  if (busy.value) return
  busy.value = true
  error.value = ''
  notice.value = ''
  try {
    const f = form.value,
      id = target.value?.id
    const d = {
      name: f.name.trim(),
      thresholdFen: couponFen(f.threshold),
      discountFen: couponFen(f.discount),
      total: f.total,
      claimStart: beijingInstant(f.start, target.value?.claimStart),
      claimEnd: beijingInstant(f.end, target.value?.claimEnd),
      useUntil: beijingInstant(f.until, target.value?.useUntil),
      version: target.value?.version,
    }
    const end = Date.parse(d.claimEnd)
    if (Date.parse(d.claimStart) >= end) throw new Error('领券开始须早于结束')
    if (Date.parse(d.useUntil) < end) throw new Error('用券截止不得早于领券结束')
    if (id) await put(api + '/' + id, d)
    else await post(api, d)
    editing.value = false
    notice.value = '草稿已保存。'
    await load(id ? list.value.page : 1)
  } catch (e) {
    error.value = (e as Error).message
  } finally {
    busy.value = false
  }
}
async function action(c: Campaign, kind: 'publish' | 'stop' | 'reconcile') {
  if (busy.value) return
  busy.value = true
  error.value = ''
  notice.value = ''
  try {
    await post(api + '/' + c.id + '/' + kind, {})
    notice.value = {
      publish: '活动已发布。',
      stop: '已停止发放，已领优惠券仍可按原规则使用。',
      reconcile: '已核对库存与受理记录。',
    }[kind]
    stopping.value = 0
  } catch (e) {
    error.value = (e as Error).message
  } finally {
    await load(list.value.page)
    busy.value = false
  }
}
onMounted(() => load())
</script>
<template>
  <section class="container page coupon-page">
    <header class="page-heading">
      <div>
        <h1>优惠券活动</h1>
        <p class="muted">给租客的首期租金优惠，适用于你名下的房源。</p>
      </div>
      <button v-if="!editing" @click="edit()">创建活动</button>
    </header>
    <p v-if="error" class="alert" role="alert">
      {{ error }}
      <button class="text-button" @click="retryList">刷新活动</button>
    </p>
    <p v-if="notice" class="success" role="status">{{ notice }}</p>
    <form v-if="editing" class="panel coupon-form" @submit.prevent="save">
      <h2>{{ target ? '编辑草稿' : '创建优惠券活动' }}</h2>
      <label>活动名称<input v-model="form.name" required maxlength="80" /></label>
      <div class="coupon-fields">
        <label>原账单门槛（元）<input v-model="form.threshold" inputmode="decimal" required /></label>
        <label>优惠面额（元）<input v-model="form.discount" inputmode="decimal" required /></label>
        <label
          >发行量（张）<input v-model.number="form.total" type="number" min="1" max="2147483647" required
        /></label>
        <label>领券开始<input v-model="form.start" type="datetime-local" required /></label>
        <label>领券结束<input v-model="form.end" type="datetime-local" required /></label>
        <label>用券截止<input v-model="form.until" type="datetime-local" required /></label>
      </div>
      <p class="muted">活动时间均为北京时间。每位租客限领一张。发布后，优惠规则、时间和发行量将固定。</p>
      <div class="coupon-actions">
        <button :disabled="busy">保存草稿</button
        ><button type="button" class="secondary" :disabled="busy" @click="editing = false">取消</button>
      </div>
    </form>
    <div class="coupon-list-heading">
      <h2>我的活动</h2>
      <button class="text-button" :disabled="busy || loading" @click="load(list.page)">刷新统计</button>
    </div>
    <p v-if="loading" role="status">正在读取活动…</p>
    <p v-else-if="!list.items.length && !error" class="empty-state">
      还没有优惠券活动。创建草稿后，可以在这里发布。
    </p>
    <article v-for="c in list.items" :key="c.id" class="panel coupon-card">
      <header>
        <h3>{{ c.name }}</h3>
        <span class="badge">{{
          c.status === 'OPEN' && Date.parse(c.claimEnd) <= Date.now() ? '领券已结束' : labels[c.status]
        }}</span>
      </header>
      <p class="coupon-value">
        满 ¥{{ money(c.thresholdFen) }} 减 <b>¥{{ money(c.discountFen) }}</b>
      </p>
      <p>
        领券 {{ localTime(c.claimStart) }} 至 {{ localTime(c.claimEnd) }}<br />用券截止
        {{ localTime(c.useUntil) }}
      </p>
      <dl class="coupon-stats">
        <div
          v-for="[name, value] in [
            ['总量', c.total],
            ['剩余', c.remaining],
            ['已领', c.claimed],
            ['已用', c.used],
            ['过期', c.expired],
          ]"
          :key="name"
        >
          <dt>{{ name }}</dt>
          <dd>{{ value }}</dd>
        </div>
      </dl>
      <div class="coupon-actions">
        <button v-if="c.status === 'DRAFT'" class="secondary" :disabled="busy" @click="edit(c)">
          编辑草稿
        </button>
        <button
          v-if="['DRAFT', 'PREPARING'].includes(c.status)"
          :disabled="busy"
          @click="action(c, 'publish')"
        >
          {{ c.status === 'PREPARING' ? '继续发布' : '发布活动' }}
        </button>
        <button
          v-if="['OPEN', 'PREPARING'].includes(c.status) && stopping !== c.id"
          class="secondary"
          :disabled="busy"
          @click="stopping = c.id"
        >
          停止发放
        </button>
        <button
          v-if="['OPEN', 'STOPPED'].includes(c.status)"
          class="text-button"
          :disabled="busy"
          @click="action(c, 'reconcile')"
        >
          核对库存
        </button>
      </div>
      <div v-if="stopping === c.id" class="coupon-actions">
        <span>停止后，已领的券仍然有效。</span
        ><button :disabled="busy" @click="action(c, 'stop')">确认停止</button
        ><button class="secondary" @click="stopping = 0">取消</button>
      </div>
    </article>
    <PaginationBar v-bind="{ page: list.page, size: list.size, total: list.total }" @change="load" />
  </section>
</template>
