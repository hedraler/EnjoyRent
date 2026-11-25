<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { hasRole, loadMe, post, request } from '../api'
import { localTime, statusName, type OwnerApplication, type Page } from '../types'
import FileUploader from '../components/FileUploader.vue'
import MaterialPreview from '../components/MaterialPreview.vue'
import PaginationBar from '../components/PaginationBar.vue'
const name = ref(''),
  ids = ref<number[]>([]),
  error = ref(''),
  busy = ref(false),
  uploading = ref(false),
  loading = ref(false)
const result = ref<Page<OwnerApplication>>({ items: [], page: 1, size: 10, total: 0 })
async function load(page = 1) {
  loading.value = true
  error.value = ''
  try {
    result.value = await request(`/api/owner-applications?page=${page}&size=10`)
    await loadMe()
  } catch (e) {
    error.value = (e as Error).message
  } finally {
    loading.value = false
  }
}
async function submit() {
  busy.value = true
  error.value = ''
  try {
    if (!ids.value.length) throw new Error('请先上传身份材料')
    await post('/api/owner-applications', { legalName: name.value, identityFileIds: ids.value })
    ids.value = []
    name.value = ''
    await load()
  } catch (e) {
    error.value = (e as Error).message
  } finally {
    busy.value = false
  }
}
onMounted(() => load())
</script>
<template>
  <section class="container page narrow owner-verification">
    <div class="section-title">
      <div>
        <h1>成为认证房东</h1>
        <p class="muted">提交本人身份材料，审核通过后即可发布房源。</p>
      </div>
      <button class="secondary" :disabled="loading" @click="load(result.page)">刷新状态</button>
    </div>
    <p v-if="error" role="alert" class="alert">{{ error }}</p>
    <div v-if="hasRole('OWNER')" class="panel verified-panel">
      <span class="verified-check">✓</span>
      <h2>你已通过房东身份审核</h2>
      <p>可以创建房源，提交产权资料进行审核。</p>
      <RouterLink to="/owner/properties" class="button">管理我的房源</RouterLink>
    </div>
    <div v-else-if="result.items.some((item) => item.status === 'PENDING')" class="panel">
      <span class="badge">审核中</span>
      <h2>材料已收到，请等待审核</h2>
      <p class="muted">审核结果会显示在下方记录中，请勿重复提交。</p>
    </div>
    <form v-else-if="!loading" class="panel form-panel" @submit.prevent="submit">
      <h2>提交身份申请</h2>
      <label
        >真实姓名<input
          v-model="name"
          required
          maxlength="80"
          autocomplete="name"
          placeholder="与证明材料保持一致" /></label
      ><FileUploader
        v-model="ids"
        purpose="OWNER_IDENTITY"
        label="上传身份材料"
        :max="3"
        @busy="uploading = $event"
      />
      <p class="quiet-note">材料为私有文件，仅本人及有权限的管理员可以查看。开发测试请使用虚构材料。</p>
      <button :disabled="busy || uploading">{{ busy ? '正在提交…' : '提交审核' }}</button>
    </form>
    <h2 class="subheading">申请记录</h2>
    <p v-if="loading">正在读取申请…</p>
    <p v-else-if="!result.items.length" class="muted">还没有提交过申请。</p>
    <article v-for="item in result.items" :key="item.id" class="panel application-card">
      <div class="row-between">
        <strong>{{ item.legalName }}</strong
        ><span class="badge" :class="item.status.toLowerCase()">{{ statusName[item.status] }}</span>
      </div>
      <p class="hint">申请 #{{ item.id }} · {{ localTime(item.createdAt) }}</p>
      <div class="file-tags"><MaterialPreview v-for="id in item.identityFileIds" :key="id" :id="id" /></div>
      <p v-if="item.reviewReason" class="quiet-note">审核说明：{{ item.reviewReason }}</p>
    </article>
    <PaginationBar :page="result.page" :size="result.size" :total="result.total" @change="load" />
  </section>
</template>
