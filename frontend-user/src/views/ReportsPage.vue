<script setup lang="ts">
import { onScopeDispose, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { request, user } from '../api'
import { positiveId } from '../business-notices'
import { subjects, type Receipt } from '../cases'
import { localTime, type Page } from '../types'
import MaterialPreview from '../components/MaterialPreview.vue'
import PaginationBar from '../components/PaginationBar.vue'

const route = useRoute()
const detail = positiveId(route.query.id)
const data = ref<Page<Receipt>>()
const error = ref('')
const reading = ref(false)
const url = '/api/me/support-cases'
let seq = 0
async function load(page = 1) {
  const current = ++seq
  reading.value = true
  data.value = undefined
  error.value = ''
  try {
    const result = detail
      ? { items: [await request<Receipt>(url + '/' + detail)], page: 1, size: 1, total: 1 }
      : await request<Page<Receipt>>(url + '?page=' + page + '&size=8')
    if (current !== seq) return
    if (result.items.some(r => r.reporterUserId !== user.value?.id || (detail && r.id !== detail)))
      throw new Error('无法读取此工单。')
    data.value = result
  } catch (cause) {
    if (current === seq) error.value = (cause as Error).message
  } finally {
    if (current === seq) reading.value = false
  }
}
watch(() => user.value?.id, () => load(), { immediate: true, flush: 'sync' })
onScopeDispose(() => { seq++ })
</script>

<template>
  <section class="case-receipts">
    <RouterLink :to="detail ? '/me/cases' : '/service'">{{ detail ? '全部回执' : '业务通知' }}</RouterLink>
    <header><h1>{{ detail ? '工单详情' : '我的工单' }}</h1>
      <button type="button" class="text-button" :disabled="reading" @click="load(data?.page)">刷新进度</button>
    </header>
    <p v-if="reading" role="status">正在读取回执…</p>
    <p v-else-if="error" role="alert" class="alert">{{ error }} <button class="text-button" @click="load()">重试</button></p>
    <p v-else-if="!data?.items.length" class="empty-state">暂无回执。你可以在相关房源、帖子或订单中提交问题。</p>
    <template v-else>
      <details v-for="item in data.items" :key="item.id" :open="detail === item.id">
        <summary>
          <strong>{{ subjects[item.subjectType] }} #{{ item.subjectId }}<template v-if="item.unitId"> · 单元 #{{ item.unitId }}</template></strong>
          <span>{{ item.status === 'CLOSED' ? '已结案' : '待核查' }}</span>
          <small>工单 #{{ item.id }}　{{ localTime(item.createdAt) }}</small>
        </summary>
        <h2>我的说明</h2><p>{{ item.reason }}</p>
        <MaterialPreview v-for="id in item.evidenceFileIds" :id="id" :key="id" />
        <div v-if="item.resolution" class="case-resolution">
          <h2>平台处理结果</h2><p>{{ item.resolution }}</p>
        </div>
      </details>
      <PaginationBar :page="data.page" :size="data.size" :total="data.total" @change="load" />
    </template>
  </section>
</template>

<style scoped>
.case-receipts { max-width:800px; padding:32px 22px 98px; margin:auto; overflow-wrap:anywhere; color:var(--ink); }
.case-receipts > a,.case-receipts summary span { color:var(--green); font-weight:600; }
.case-receipts header { display:flex; align-items:center; justify-content:space-between; margin:22px 0; }
.case-receipts h1 { margin:0; font-size:28px; }
.case-receipts h2 { font-size:16px; margin:14px 0 4px; }
.case-receipts details { border-block-start:1px solid var(--line); padding:16px 0; }
.case-receipts p { white-space:pre-wrap; line-height:1.7; }
.case-receipts summary { cursor:pointer; }
.case-receipts summary span { float:right; }
.case-receipts small { display:block; color:var(--theme-muted,#586a61); margin:6px 0; }
.case-resolution { background:var(--theme-accent-soft,#edf5ef); margin-top:14px; padding:4px 16px; border-radius:12px; }
</style>
