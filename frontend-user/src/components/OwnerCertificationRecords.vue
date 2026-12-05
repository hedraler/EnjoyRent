<script setup lang="ts">
import { ref, useId } from 'vue'
import { request } from '../api'
import { localTime, statusName, type HousingApplication, type OwnerApplication, type Page } from '../types'
import MaterialPreview from './MaterialPreview.vue'
import OutlineIcon from './OutlineIcon.vue'
import PaginationBar from './PaginationBar.vue'

const props = defineProps<{ owner: boolean; disabled?: boolean }>()
const dialog = ref<HTMLDialogElement>()
const headingId = useId()
const tab = ref<'housing' | 'identity'>('identity')
const busy = ref(false)
const error = ref('')
const identities = ref<Page<OwnerApplication>>({ items: [], total: 0, page: 1, size: 10 })
const homes = ref<Page<HousingApplication>>({ items: [], total: 0, page: 1, size: 10 })
let requestedPage = 1
let requestId = 0

async function loadPage(page: number) {
  const id = ++requestId
  requestedPage = page
  busy.value = true
  error.value = ''
  try {
    if (tab.value === 'housing') {
      const result = await request<Page<HousingApplication>>(
        `/api/owner/housing-applications?page=${page}&size=10`,
      )
      if (id === requestId) homes.value = result
    } else {
      const result = await request<Page<OwnerApplication>>(`/api/owner-applications?page=${page}&size=10`)
      if (id === requestId) identities.value = result
    }
  } catch (e) {
    if (id === requestId) error.value = (e as Error).message
  } finally {
    if (id === requestId) busy.value = false
  }
}

function showTab(next: 'housing' | 'identity') {
  tab.value = next
  void loadPage(1)
}

function openRecords() {
  dialog.value?.showModal()
  showTab(props.owner ? 'housing' : 'identity')
}
</script>

<template>
  <button class="history" type="button" aria-haspopup="dialog" :disabled="disabled" @click="openRecords">
    <OutlineIcon name="history" :size="17" />申请记录
  </button>
  <dialog ref="dialog" class="cert-records" :aria-labelledby="headingId">
    <header>
      <h2 :id="headingId">申请记录</h2>
      <button type="button" class="secondary small" @click="dialog?.close()">关闭</button>
    </header>
    <nav v-if="owner" class="tabs" aria-label="认证记录类型">
      <button
        v-for="item in ['housing', 'identity'] as const"
        :key="item"
        type="button"
        :disabled="busy"
        :aria-pressed="tab === item"
        :class="{ active: tab === item }"
        @click="showTab(item)"
      >
        {{ item === 'housing' ? '住房产权' : '房东身份' }}
      </button>
    </nav>
    <p v-if="busy" role="status">正在读取申请记录…</p>
    <p v-else-if="error" role="alert">
      {{ error }} <button type="button" class="text-button" @click="loadPage(requestedPage)">重试</button>
    </p>
    <template v-else-if="tab === 'identity'">
      <p v-if="!identities.total">还没有提交过认证申请。</p>
      <article v-for="row in identities.items" :key="row.id" class="record">
        <h3>房东身份认证 · {{ statusName[row.status] }}</h3>
        <p>{{ row.legalName }} · {{ localTime(row.createdAt) }}</p>
        <div class="file-tags">
          <MaterialPreview v-for="id in row.identityFileIds" :key="id" :id="id" />
        </div>
        <p v-if="row.reviewReason">审核说明：{{ row.reviewReason }}</p>
        <template v-if="row.firstHousing">
          <h3>首套房源认证 · {{ statusName[row.firstHousing.status] }}</h3>
          <p>{{ row.firstHousing.certificateNumber }} · {{ row.firstHousing.propertyLocation }}</p>
          <div class="file-tags">
            <MaterialPreview v-for="id in row.firstHousing.certificateFileIds" :key="id" :id="id" />
          </div>
          <p v-if="row.firstHousing.reviewReason">审核说明：{{ row.firstHousing.reviewReason }}</p>
        </template>
      </article>
      <PaginationBar
        :page="identities.page"
        :size="identities.size"
        :total="identities.total"
        @change="loadPage"
      />
    </template>
    <template v-else>
      <p v-if="!homes.total">还没有住房产权认证记录。</p>
      <article v-for="home in homes.items" :key="home.id" class="record">
        <h3>{{ home.identityApplicationId ? '首套住房' : '新增住房' }} · {{ statusName[home.status] }}</h3>
        <p>{{ home.propertyLocation }}</p>
        <p>{{ home.certificateNumber }} · {{ localTime(home.createdAt) }}</p>
        <div class="file-tags">
          <MaterialPreview v-for="id in home.certificateFileIds" :key="id" :id="id" />
        </div>
        <p v-if="home.reviewReason">审核说明：{{ home.reviewReason }}</p>
      </article>
      <PaginationBar :page="homes.page" :size="homes.size" :total="homes.total" @change="loadPage" />
    </template>
  </dialog>
</template>
