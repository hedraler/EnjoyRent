<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { post, request } from '../api'
import { localTime, money, statusName, type OwnerApplication, type Page, type Property } from '../types'
import MaterialPreview from '../components/MaterialPreview.vue'
import PaginationBar from '../components/PaginationBar.vue'
import RevisionHistory from '../components/RevisionHistory.vue'
const tab = ref<'owners' | 'properties'>('owners'),
  status = ref('PENDING'),
  error = ref(''),
  busy = ref(false),
  loading = ref(false)
const owners = ref<Page<OwnerApplication>>({ items: [], page: 1, size: 10, total: 0 }),
  properties = ref<Page<Property>>({ items: [], page: 1, size: 10, total: 0 })
const reasons = ref<Record<number, string>>({}),
  identity = ref<Record<number, string>>({})
const selectedId = ref<number | null>(null)
const selectedOwner = computed(() => owners.value.items.find((item) => item.id === selectedId.value))
const selectedProperty = computed(() => properties.value.items.find((item) => item.id === selectedId.value))
let generation = 0
async function load(page = 1) {
  const current = ++generation
  const requestedTab = tab.value
  loading.value = true
  error.value = ''
  try {
    const path = tab.value === 'owners' ? 'owner-applications' : 'properties'
    const data = await request<Page<OwnerApplication> | Page<Property>>(
      `/api/admin/${path}?status=${status.value}&page=${page}&size=10`,
    )
    if (current !== generation) return
    if (requestedTab === 'owners') owners.value = data as Page<OwnerApplication>
    else properties.value = data as Page<Property>
    if (!data.items.some((item) => item.id === selectedId.value)) selectedId.value = data.items[0]?.id ?? null
  } catch (e) {
    if (current === generation) error.value = (e as Error).message
  } finally {
    if (current === generation) loading.value = false
  }
}
function switchTab(value: 'owners' | 'properties') {
  tab.value = value
  status.value = 'PENDING'
  reasons.value = {}
  identity.value = {}
  selectedId.value = null
  void load()
}
async function review(id: number, approve: boolean, version?: number) {
  error.value = ''
  if (!reasons.value[id]?.trim()) {
    error.value = '请填写审核说明'
    return
  }
  if (tab.value === 'owners' && approve && !/^[0-9]{17}[0-9Xx]$/.test(identity.value[id] ?? '')) {
    error.value = '通过身份审核前，请填写已核实的18位身份证号码'
    return
  }
  if (
    !window.confirm(
      `确定${approve ? '通过' : '拒绝'}这份${tab.value === 'owners' ? '身份申请' : '房源版本'}？提交后不可修改本次决定。`,
    )
  )
    return
  busy.value = true
  try {
    const body =
      tab.value === 'owners'
        ? { approve, reason: reasons.value[id], identityNumber: approve ? identity.value[id] : null }
        : { approve, reason: reasons.value[id], version }
    await post(
      `/api/admin/${tab.value === 'owners' ? 'owner-applications' : 'properties'}/${id}/review`,
      body,
    )
    delete identity.value[id]
    delete reasons.value[id]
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
  <section class="container page admin-workspace">
    <header class="page-heading">
      <div>
        <h1>审核工作台</h1>
        <p class="muted">选择待处理记录，核对材料后填写审核结论。</p>
      </div>
      <button class="secondary" :disabled="loading || busy" @click="load()">刷新队列</button>
    </header>
    <div class="review-toolbar">
      <div class="tabs">
        <button :disabled="busy" :class="{ active: tab === 'owners' }" @click="switchTab('owners')">
          房东身份</button
        ><button :disabled="busy" :class="{ active: tab === 'properties' }" @click="switchTab('properties')">
          房源资料
        </button>
      </div>
      <div class="review-status-field">
        <label for="review-status">审核状态</label
        ><select id="review-status" v-model="status" :disabled="busy" @change="load()">
          <option value="PENDING">待审核</option>
          <option value="APPROVED">已通过</option>
          <option value="REJECTED">未通过</option>
        </select>
      </div>
    </div>
    <p v-if="error" role="alert" class="alert">{{ error }}</p>
    <p v-if="loading" class="empty-state" role="status">正在读取审核队列…</p>
    <template v-else-if="tab === 'owners'">
      <div v-if="!owners.items.length" class="empty-state">
        <h2>当前队列已处理完毕</h2>
        <p>新的房东身份申请会显示在这里。</p>
      </div>
      <div v-else class="review-layout">
        <aside class="review-queue" aria-label="身份申请队列">
          <div class="queue-heading">
            <h2>申请队列</h2>
            <span class="hint">{{ owners.total }} 条</span>
          </div>
          <button
            v-for="item in owners.items"
            :key="item.id"
            class="queue-item"
            :class="{ 'is-active': selectedId === item.id }"
            :aria-pressed="selectedId === item.id"
            :disabled="busy"
            @click="selectedId = item.id"
          >
            <strong>{{ item.legalName }}</strong
            ><span>申请 #{{ item.id }} · {{ statusName[item.status] }}</span
            ><span>{{ localTime(item.createdAt) }}</span>
          </button>
          <PaginationBar :page="owners.page" :size="owners.size" :total="owners.total" @change="load" />
        </aside>
        <article v-if="selectedOwner" class="panel review-detail">
          <div class="row-between">
            <div>
              <p class="hint">身份申请 #{{ selectedOwner.id }} · 账号 #{{ selectedOwner.applicantUserId }}</p>
              <h2>{{ selectedOwner.legalName }}</h2>
            </div>
            <span class="badge" :class="selectedOwner.status.toLowerCase()">{{
              statusName[selectedOwner.status]
            }}</span>
          </div>
          <p class="section-caption">提交于 {{ localTime(selectedOwner.createdAt) }}</p>
          <section class="review-materials">
            <h3>
              身份材料 <small>共 {{ selectedOwner.identityFileIds.length }} 份</small>
            </h3>
            <p class="hint">逐项打开证明材料，核对姓名与证件信息。</p>
            <div class="file-tags">
              <div
                v-for="(id, index) in selectedOwner.identityFileIds"
                :key="id"
                class="review-material-card"
              >
                <span>身份证明材料 {{ index + 1 }}</span
                ><MaterialPreview :id="id" />
              </div>
            </div>
          </section>
          <div v-if="selectedOwner.status === 'PENDING'" class="review-decision">
            <h3>审核结论</h3>
            <label
              >已核实的身份证号码<input
                v-model="identity[selectedOwner.id]"
                autocomplete="off"
                inputmode="text"
                maxlength="18"
                placeholder="填写已核对的18位证件号码"
            /></label>
            <label
              >审核说明<textarea
                v-model="reasons[selectedOwner.id]"
                maxlength="500"
                rows="3"
                placeholder="记录材料核对结果，或明确说明拒绝原因"
              ></textarea>
            </label>
            <div class="actions">
              <button :disabled="busy" @click="review(selectedOwner.id, true)">通过并授予房东身份</button
              ><button class="secondary danger" :disabled="busy" @click="review(selectedOwner.id, false)">
                拒绝申请
              </button>
            </div>
          </div>
          <p v-else class="quiet-note">审核说明：{{ selectedOwner.reviewReason }}</p>
        </article>
      </div>
    </template>
    <template v-else>
      <div v-if="!properties.items.length" class="empty-state">
        <h2>当前没有待处理房源</h2>
        <p>房东提交的房源版本会显示在这里。</p>
      </div>
      <div v-else class="review-layout">
        <aside class="review-queue" aria-label="房源审核队列">
          <div class="queue-heading">
            <h2>房源队列</h2>
            <span class="hint">{{ properties.total }} 条</span>
          </div>
          <button
            v-for="item in properties.items"
            :key="item.id"
            class="queue-item"
            :class="{ 'is-active': selectedId === item.id }"
            :aria-pressed="selectedId === item.id"
            :disabled="busy"
            @click="selectedId = item.id"
          >
            <strong>{{ item.title }}</strong
            ><span>{{ item.city }} · {{ item.district }}</span
            ><span>房源 #{{ item.id }} · 内容版本 {{ item.revisionNumber }}</span>
          </button>
          <PaginationBar
            :page="properties.page"
            :size="properties.size"
            :total="properties.total"
            @change="load"
          />
        </aside>
        <article v-if="selectedProperty" class="panel review-detail">
          <div class="row-between">
            <div>
              <p class="hint">
                房源 #{{ selectedProperty.id }} · 内容版本 {{ selectedProperty.revisionNumber }}
              </p>
              <h2>{{ selectedProperty.title }}</h2>
            </div>
            <span class="badge" :class="selectedProperty.status.toLowerCase()">{{
              statusName[selectedProperty.status]
            }}</span>
          </div>
          <p class="review-address">
            {{ selectedProperty.city }} {{ selectedProperty.district }} {{ selectedProperty.community }}
            {{ selectedProperty.address }}
          </p>
          <div class="review-photos">
            <img
              v-for="id in selectedProperty.photoFileIds"
              :key="id"
              :src="`/api/files/${id}/content`"
              alt="待审核房源图片"
              loading="lazy"
            />
          </div>
          <section class="review-materials">
            <h3>产权材料</h3>
            <div v-if="selectedProperty.ownershipFileId" class="review-material-card">
              <span>产权证明 · 1 份</span><MaterialPreview :id="selectedProperty.ownershipFileId" />
            </div>
          </section>
          <table class="data-table review-unit-table">
            <thead>
              <tr>
                <th>出租房间 / 房屋</th>
                <th>面积</th>
                <th>月租</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="unit in selectedProperty.units" :key="unit.id">
                <td>
                  {{ unit.name }}
                  <p class="hint">{{ unit.code }}</p>
                </td>
                <td>{{ unit.area }} ㎡</td>
                <td>¥{{ money(unit.monthlyRentFen) }} / 月</td>
              </tr>
            </tbody>
          </table>
          <details class="review-description">
            <summary>查看完整房源介绍</summary>
            <p class="description">{{ selectedProperty.description }}</p>
          </details>
          <div v-if="selectedProperty.status === 'PENDING'" class="review-decision">
            <h3>审核结论</h3>
            <label
              >审核说明<textarea
                v-model="reasons[selectedProperty.id]"
                maxlength="500"
                rows="3"
                placeholder="核对产权、地址、出租方式及图片后填写"
              ></textarea>
            </label>
            <div class="actions">
              <button :disabled="busy" @click="review(selectedProperty.id, true, selectedProperty.version)">
                通过此版本</button
              ><button
                class="secondary danger"
                :disabled="busy"
                @click="review(selectedProperty.id, false, selectedProperty.version)"
              >
                拒绝此版本
              </button>
            </div>
          </div>
          <details v-if="selectedProperty.history.length" class="review-description">
            <summary>审核记录</summary>
            <p v-for="event in selectedProperty.history" :key="event.id" class="hint">
              版本 {{ event.revisionNumber }} · {{ statusName[event.decision] }}：{{ event.reason }}
            </p>
          </details>
          <RevisionHistory :id="selectedProperty.id" admin />
        </article>
      </div>
    </template>
  </section>
</template>
