<script setup lang="ts">
import { ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { amount, positiveId } from '../business-notices'
import {
  ownerApi,
  useOwnerRead,
  useOwnerWorkspace,
  offerStates,
  homeName,
  type OwnerOffer,
} from '../owner-workspace'
import type { Page } from '../types'
import OwnerHomePhoto from '../components/OwnerHomePhoto.vue'
import OutlineIcon from '../components/OutlineIcon.vue'
import OwnerState from '../components/OwnerState.vue'
import PaginationBar from '../components/PaginationBar.vue'
const route = useRoute(),
  { open, revision } = useOwnerWorkspace()
const status = ref(String(route.query.status) in offerStates ? String(route.query.status) : 'all'),
  page = ref(1)
const { data, loading, error, reload } = useOwnerRead<Page<OwnerOffer>>(
  () => `${ownerApi}/offers?status=${status.value}&page=${page.value}&size=8`,
  revision,
)
watch(data, (value) => {
  if (value && page.value > 1 && !value.items.length)
    page.value = Math.max(1, Math.ceil(value.total / value.size))
})
function filter(key: string) {
  page.value = 1
  status.value = key
}
const requested = positiveId(route.query.id)
if (requested) open({ kind: 'offer', id: requested })
</script>
<template>
  <section class="ow-view">
    <header class="ow-page-heading">
      <h1>推广合作</h1>
      <span class="ow-date-line">房东收到的创作者报价</span>
    </header>
    <section class="ow-records-panel ow-panel" :aria-busy="loading">
      <div class="ow-section-head">
        <h2>合作申请</h2>
        <div class="ow-switcher" role="group" aria-label="申请状态">
          <button
            v-for="(label, key) in { all: '全部', ...offerStates }"
            :key="key"
            :aria-pressed="status === key"
            @click="filter(key)"
          >
            {{ label }}
          </button>
        </div>
      </div>
      <p v-if="error" class="ow-feedback" role="alert">
        {{ error }} <button @click="reload">重新加载</button>
      </p>
      <p v-else-if="loading" class="ow-empty" role="status">正在读取合作申请…</p>
      <template v-else-if="data">
        <button
          v-for="row in data.items"
          :key="row.quote.id"
          class="ow-record-row"
          @click="open({ kind: 'offer', id: row.quote.id })"
        >
          <OwnerHomePhoto :id="row.home.photoId" :title="row.home.title" />
          <span class="ow-row-copy"
            ><strong>{{ homeName(row.home) }}</strong
            ><small>{{ row.creator }} · 报价 #{{ row.quote.id }}</small></span
          >
          <span>到场 {{ amount(row.quote.arrivalFen) }}</span
          ><span>成交 {{ amount(row.quote.dealFen) }}</span
          ><OwnerState :status="row.quote.status" /><OutlineIcon name="next" :size="16" />
        </button>
        <p v-if="!data.items.length" class="ow-empty">该状态下暂无合作申请。</p>
        <PaginationBar
          v-bind="{ page: data.page, size: data.size, total: data.total }"
          @change="page = $event"
        />
      </template>
    </section>
  </section>
</template>
