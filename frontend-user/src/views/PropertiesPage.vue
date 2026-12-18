<script setup lang="ts">
import { onMounted, onScopeDispose, ref } from 'vue'
import { useRoute } from 'vue-router'
import { positiveId } from '../business-notices'
import { useOwnerWorkspace } from '../owner-workspace'
import OwnerHomePhoto from '../components/OwnerHomePhoto.vue'
import { post, put, request } from '../api'
import { money, statusName, type Page, type Property } from '../types'
import PaginationBar from '../components/PaginationBar.vue'
import RevisionHistory from '../components/RevisionHistory.vue'
const result = ref<Page<Property>>({ items: [], page: 1, size: 10, total: 0 })
const expanded = ref<number | null>(null)
const narrow = window.matchMedia('(max-width: 1130px)')
const compact = ref(narrow.matches)
function adapt() { compact.value = narrow.matches }
narrow.addEventListener('change', adapt)
onScopeDispose(() => narrow.removeEventListener('change', adapt))
const recordId = positiveId(useRoute().query.id)
const workspace = useOwnerWorkspace()
function rentLabel(item: Property) {
  const amounts = item.units.map((unit) => unit.monthlyRentFen)
  if (!amounts.length) return '待补充'
  const minimum = Math.min(...amounts)
  return `¥${money(minimum)}${Math.max(...amounts) > minimum ? ' 起' : ''}`
}
const error = ref(''),
  busy = ref(false),
  loading = ref(true)
async function load(page = 1) {
  loading.value = true
  error.value = ''
  try {
    if (recordId) {
      const item = await request<Property>(`/api/owner/properties/${recordId}`)
      result.value = { items:[item], page:1, size:10, total:1 }
    } else result.value = await request(`/api/owner/properties?page=${page}&size=10`)
  } catch (e) {
    error.value = (e as Error).message
  } finally {
    loading.value = false
  }
}
async function submit(item: Property) {
  await action(() => post(`/api/owner/properties/${item.id}/submit`, { version: item.version }))
}
async function publish(item: Property) {
  await action(() =>
    put(`/api/owner/properties/${item.id}/publication`, {
      version: item.version,
      published: !item.published,
    }),
  )
}
async function action(work: () => Promise<unknown>) {
  busy.value = true
  error.value = ''
  try {
    await work()
    await load(result.value.page)
  } catch (e) {
    error.value = (e as Error).message
  } finally {
    busy.value = false
  }
}
onMounted(() => load())
</script>
<template>
  <section class="container page owner-properties">
    <header class="page-heading">
      <div>
        <h1>我的房源</h1>
        <p class="muted">管理房源内容、审核进度和上架状态。</p>
      </div>
      <RouterLink v-if="recordId" to="/owner/properties" class="button secondary">全部房源</RouterLink>
      <div v-else class="actions">
        <button type="button" class="button secondary" aria-haspopup="dialog" @click="workspace.open({ kind: 'housingCertification' })">新增住房认证</button>
        <RouterLink to="/owner/properties/new" class="button">发布已认证住房</RouterLink>
      </div>
    </header>
    <p v-if="error" role="alert" class="alert">
      {{ error }} <button class="text-button" @click="load(result.page)">刷新列表</button>
    </p>
    <p v-if="loading" class="empty-state" role="status">正在读取房源…</p>
    <div v-else-if="!error && !result.items.length" class="empty-state">
      <h2>还没有发布房源</h2>
      <p>选择已通过产权认证的住房，填写出租资料并上传实拍照片。</p>
      <RouterLink to="/owner/properties/new" class="button">创建第一套房源</RouterLink>
    </div>
    <div v-else-if="result.items.length" class="workspace-panel">
      <div class="workspace-bar">
        <h2>房源列表</h2>
        <span class="hint">共 {{ result.total }} 套房源</span>
      </div>
      <table class="data-table owner-table">
        <thead>
          <tr>
            <th>房源信息</th>
            <th>出租方式</th>
            <th>月租</th>
            <th>状态</th>
            <th>操作</th>
          </tr>
        </thead>
        <tbody>
          <template v-for="item in result.items" :key="item.id">
            <tr>
              <td class="owner-property-cell">
                <div class="owner-home-cell"><OwnerHomePhoto :id="item.photoFileIds[0]" :title="item.title" /><div>
                <h2 class="table-title">{{ item.title }}</h2>
                <p class="muted">{{ item.city }} · {{ item.district }} · {{ item.community }}</p>
                <p class="hint">房源 #{{ item.id }} · 内容版本 {{ item.revisionNumber }}</p>
                </div></div>
              </td>
              <td>{{ item.rentalMode === 'WHOLE' ? '整套出租' : '分间出租' }}</td>
              <td class="owner-table-rent">{{ rentLabel(item) }}<small> / 月</small></td>
              <td>
                <span class="badge" :class="item.status.toLowerCase()">{{
                  item.published ? '已上架' : statusName[item.status]
                }}</span>
              </td>
              <td>
                <div class="table-actions">
                  <RouterLink
                    v-if="item.status !== 'PENDING'"
                    :to="`/owner/properties/${item.id}/edit`"
                    class="secondary button small"
                    >编辑房源</RouterLink
                  >
                  <button v-if="item.status === 'DRAFT'" class="small" :disabled="busy" @click="submit(item)">
                    提交审核
                  </button>
                  <RouterLink v-if="item.published" :to="`/homes/${item.id}`" class="text-link"
                    >公开页面</RouterLink
                  >
                  <component :is="compact ? 'details' : 'div'" class="owner-table-more">
                    <summary v-if="compact">更多操作</summary>
                    <div>
                      <button
                        v-if="item.status === 'APPROVED'"
                        class="secondary small"
                        :disabled="busy"
                        @click="publish(item)"
                      >
                        {{ item.published ? '下架房源' : '上架房源' }}
                      </button>
                      <button
                        class="text-button owner-records"
                        :aria-expanded="expanded === item.id"
                        @click="expanded = expanded === item.id ? null : item.id"
                      >
                        {{ expanded === item.id ? '收起记录' : '审核与版本记录' }}
                      </button>
                    </div>
                  </component>
                </div>
              </td>
            </tr>
            <tr v-if="expanded === item.id" class="owner-expanded">
              <td colspan="5">
                <p v-if="item.status === 'REJECTED'" class="quiet-note">
                  请查看审核说明，修改并保存新版本后再提交。
                </p>
                <p v-for="event in item.history" :key="event.id" class="hint">
                  版本 {{ event.revisionNumber }} · {{ statusName[event.decision] }}：{{ event.reason }}
                </p>
                <p v-if="!item.history.length" class="hint">暂无审核记录。</p>
                <RevisionHistory :id="item.id" />
              </td>
            </tr>
          </template>
        </tbody>
      </table>
    </div>
    <PaginationBar
      v-if="!loading"
      :page="result.page"
      :size="result.size"
      :total="result.total"
      @change="load"
    />
  </section>
</template>
