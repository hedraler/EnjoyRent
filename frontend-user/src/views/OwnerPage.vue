<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { hasRole, loadMe, request } from '../api'
import { statusName, type OwnerApplication, type Page } from '../types'
import OwnerCertificationForm from '../components/OwnerCertificationForm.vue'
import OwnerCertificationRecords from '../components/OwnerCertificationRecords.vue'

const owner = computed(() => hasRole('OWNER'))
const latest = ref<OwnerApplication>()
const waiting = computed(
  () =>
    latest.value?.firstHousing &&
    (latest.value.status === 'PENDING' ||
      (latest.value.status === 'APPROVED' && latest.value.firstHousing.status === 'PENDING')),
)
const loading = ref(true),
  ready = ref(false),
  busy = ref(false)
const error = ref(''),
  notice = ref('')

async function load() {
  loading.value = true
  error.value = ''
  try {
    await loadMe()
    const data = await request<Page<OwnerApplication>>('/api/owner-applications?page=1&size=1')
    latest.value = data.items[0]
    ready.value = true
  } catch (e) {
    ready.value = false
    error.value = (e as Error).message
  } finally {
    loading.value = false
  }
}

function submitted(application?: OwnerApplication) {
  if (application) latest.value = application
  notice.value = application
    ? '身份与首套住房材料已一起提交。'
    : '新增住房已提交，可在申请记录中查看产权审核进度。'
}

function updateBusy(value: boolean) {
  busy.value = value
  if (value) notice.value = ''
}

onMounted(load)
</script>

<template>
  <section class="owner-cert">
    <div class="cert-inner">
      <header class="application-head">
        <div>
          <h1>{{ owner ? '新增住房认证' : '成为认证房东' }}</h1>
          <p>
            {{
              owner
                ? '提交这套住房的产权材料，审核人员将使用已认证的真实姓名核对权利人。'
                : '首次申请，请同时提交本人身份材料和一套拟出租住房的产权材料。'
            }}
          </p>
        </div>
        <div class="cert-actions">
          <RouterLink v-if="owner" to="/owner/properties/new" class="history">发布已认证住房</RouterLink>
          <OwnerCertificationRecords :owner="owner" :disabled="loading || busy" />
        </div>
      </header>
      <p v-if="error" class="alert" role="alert">
        {{ error }} <button v-if="!ready" class="text-button" @click="load">重试</button>
      </p>
      <p v-if="notice" class="notice" role="status">{{ notice }}</p>
      <p v-if="loading" class="cert-state" role="status">正在读取认证状态…</p>
      <section v-else-if="ready && !owner && waiting && latest?.firstHousing" class="cert-state">
        <h2>材料已收到，请等待审核</h2>
        <p>
          房东身份认证 · {{ statusName[latest.status] }}　 首套房源认证 ·
          {{ statusName[latest.firstHousing.status] }}
        </p>
        <p>两项审核均通过后，即可成为认证房东。</p>
        <button type="button" class="secondary" @click="load">刷新状态</button>
      </section>
      <OwnerCertificationForm
        v-else-if="ready"
        :owner="owner"
        :latest="latest"
        @busy="updateBusy"
        @submitted="submitted"
      />
    </div>
  </section>
</template>
