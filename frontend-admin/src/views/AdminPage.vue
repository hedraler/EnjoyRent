<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { post, request } from '../api'
import {
  localTime,
  money,
  statusName,
  type CreatorApplication,
  type HousingApplication,
  type OwnerApplication,
  type Page,
  type Property,
} from '../types'
import MaterialPreview from '../components/MaterialPreview.vue'
import PaginationBar from '../components/PaginationBar.vue'
import RevisionHistory from '../components/RevisionHistory.vue'
type ReviewTab = 'owners' | 'housing' | 'properties' | 'creators'
const paths = {
  owners: 'owner-applications', housing: 'housing-applications', properties: 'properties', creators: 'creator-applications',
}
const subjects = { owners: '身份申请', housing: '产权申请', properties: '房源版本', creators: '创作者申请' }
const tab = ref<ReviewTab>('owners'),
  status = ref('PENDING'),
  error = ref(''),
  busy = ref(false),
  loading = ref(false)
const owners = ref<Page<OwnerApplication>>({ items: [], page: 1, size: 10, total: 0 }),
  housing = ref<Page<HousingApplication>>({ items: [], page: 1, size: 10, total: 0 }),
  creators = ref<Page<CreatorApplication>>({ items: [], page: 1, size: 10, total: 0 }),
  properties = ref<Page<Property>>({ items: [], page: 1, size: 10, total: 0 })
const reasons = ref<Record<number, string>>({}),
  identity = ref<Record<number, string>>({})
const selectedId = ref<number | null>(null)
const selectedOwner = computed(() => owners.value.items.find((item) => item.id === selectedId.value))
const selectedHousing = computed(() => housing.value.items.find((item) => item.id === selectedId.value))
const selectedCreator = computed(() => creators.value.items.find((item) => item.id === selectedId.value))
const selectedProperty = computed(() => properties.value.items.find((item) => item.id === selectedId.value))
let generation = 0
async function load(page = 1) {
  const current = ++generation
  const requestedTab = tab.value
  loading.value = true
  error.value = ''
  try {
    const path = paths[requestedTab]
    const data = await request<Page<OwnerApplication> | Page<HousingApplication> | Page<CreatorApplication> | Page<Property>>(
      `/api/admin/${path}?status=${status.value}&page=${page}&size=10`,
    )
    if (current !== generation) return
    if (requestedTab === 'owners') owners.value = data as Page<OwnerApplication>
    else if (requestedTab === 'housing') housing.value = data as Page<HousingApplication>
    else if (requestedTab === 'creators') creators.value = data as Page<CreatorApplication>
    else properties.value = data as Page<Property>
    if (!data.items.some((item) => item.id === selectedId.value)) selectedId.value = data.items[0]?.id ?? null
  } catch (e) {
    if (current === generation) error.value = (e as Error).message
  } finally {
    if (current === generation) loading.value = false
  }
}
function switchTab(value: ReviewTab) {
  tab.value = value
  status.value = 'PENDING'
  reasons.value = {}
  identity.value = {}
  selectedId.value = null
  void load()
}
async function review(id: number, approve: boolean, version?: number) {
  error.value = ''
  const creatorReview = tab.value === 'creators'
  const reason = reasons.value[id]?.trim()
  if (!reason && (!creatorReview || !approve)) {
    error.value = creatorReview ? '请填写退回原因' : '请填写审核说明'
    return
  }
  if (tab.value === 'owners' && approve && !/^[0-9]{17}[0-9Xx]$/.test(identity.value[id] ?? '')) {
    error.value = '通过身份审核前，请填写已核实的18位身份证号码'
    return
  }
  const decision = approve ? '通过' : creatorReview ? '退回' : '拒绝'
  if (!window.confirm(`确定${decision}这份${subjects[tab.value]}？提交后不可修改本次决定。`))
    return
  busy.value = true
  try {
    const body =
      tab.value === 'owners'
        ? { approve, reason: reasons.value[id], identityNumber: approve ? identity.value[id] : null }
        : tab.value === 'properties'
          ? { approve, reason, version }
          : { approve, reason }
    await post(`/api/admin/${paths[tab.value]}/${id}/review`, body)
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
        ><button :disabled="busy" :class="{ active: tab === 'housing' }" @click="switchTab('housing')">
          住房产权</button
        ><button :disabled="busy" :class="{ active: tab === 'properties' }" @click="switchTab('properties')">
          房源资料
        </button><button :disabled="busy" :class="{ active: tab === 'creators' }" @click="switchTab('creators')">
          创作者申请
        </button>
      </div>
      <div class="review-status-field">
        <label for="review-status">审核状态</label
        ><select id="review-status" v-model="status" :disabled="busy" @change="load()">
          <option value="PENDING">待审核</option>
          <option value="APPROVED">已通过</option>
          <option value="REJECTED">{{ tab === 'creators' ? '已退回' : '未通过' }}</option>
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
            <p v-if="selectedOwner.firstHousing" class="hint">
              关联首套产权申请 #{{ selectedOwner.firstHousing.id }} ·
              {{ statusName[selectedOwner.firstHousing.status] }}。两项均通过后系统授予房东身份。
            </p>
            <p v-else-if="selectedOwner.status === 'PENDING'" class="hint">
              历史申请尚缺首套产权材料，等待申请人补齐。
            </p>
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
              <button :disabled="busy || !selectedOwner.firstHousing" @click="review(selectedOwner.id, true)">
                通过身份审核</button
              ><button class="secondary danger" :disabled="busy" @click="review(selectedOwner.id, false)">
                拒绝申请
              </button>
            </div>
          </div>
          <p v-else class="quiet-note">审核说明：{{ selectedOwner.reviewReason }}</p>
        </article>
      </div>
    </template>
    <template v-else-if="tab === 'housing'">
      <div v-if="!housing.items.length" class="empty-state">
        <h2>当前没有产权申请</h2>
        <p>首套和后续新增住房的认证申请会显示在这里。</p>
      </div>
      <div v-else class="review-layout">
        <aside class="review-queue" aria-label="产权认证队列">
          <div class="queue-heading">
            <h2>产权申请队列</h2>
            <span class="hint">{{ housing.total }} 条</span>
          </div>
          <button
            v-for="item in housing.items"
            :key="item.id"
            class="queue-item"
            :disabled="busy"
            :class="{ 'is-active': selectedId === item.id }"
            :aria-pressed="selectedId === item.id"
            @click="selectedId = item.id"
          >
            <strong>{{ item.legalName }}</strong
            ><span>{{ item.propertyLocation }}</span>
            <span
              >{{ item.identityApplicationId ? '首套住房' : '新增住房' }} ·
              {{ localTime(item.createdAt) }}</span
            >
          </button>
          <PaginationBar :page="housing.page" :size="housing.size" :total="housing.total" @change="load" />
        </aside>
        <article v-if="selectedHousing" class="panel review-detail">
          <div class="row-between">
            <div>
              <p class="hint">
                产权申请 #{{ selectedHousing.id }} ·
                {{
                  selectedHousing.identityApplicationId
                    ? '对应身份申请 #' + selectedHousing.identityApplicationId
                    : '已认证房东新增住房'
                }}
              </p>
              <h2>{{ selectedHousing.legalName }}</h2>
            </div>
            <span class="badge" :class="selectedHousing.status.toLowerCase()">{{
              statusName[selectedHousing.status]
            }}</span>
          </div>
          <p>不动产权证号 · {{ selectedHousing.certificateNumber }}</p>
          <p class="review-address">房屋坐落 · {{ selectedHousing.propertyLocation }}</p>
          <section class="review-materials">
            <h3>不动产权证书图片</h3>
            <p class="hint">
              核对证载权利人与申请人姓名一致、住房为本人单独所有并由本人直租，逐项比对证号和完整坐落。
            </p>
            <div class="file-tags">
              <MaterialPreview v-for="id in selectedHousing.certificateFileIds" :key="id" :id="id" />
            </div>
          </section>
          <div v-if="selectedHousing.status === 'PENDING'" class="review-decision">
            <h3>审核结论</h3>
            <label
              >审核说明<textarea
                v-model="reasons[selectedHousing.id]"
                maxlength="500"
                rows="3"
                placeholder="填写核对结果或需要补充的材料"
              ></textarea>
            </label>
            <div class="actions">
              <button :disabled="busy" @click="review(selectedHousing.id, true)">通过产权审核</button>
              <button class="secondary danger" :disabled="busy" @click="review(selectedHousing.id, false)">
                拒绝产权申请
              </button>
            </div>
          </div>
          <p v-else class="quiet-note">
            审核说明：{{ selectedHousing.reviewReason }} ·
            {{ selectedHousing.reviewedAt && localTime(selectedHousing.reviewedAt) }}
          </p>
        </article>
      </div>
    </template>
    <template v-else-if="tab === 'creators'">
      <div v-if="!creators.items.length" class="empty-state">当前状态下没有创作者申请</div>
      <div v-else class="review-layout">
        <aside class="review-queue" aria-label="创作者申请队列">
          <div class="queue-heading"><h2>创作者申请队列</h2><span class="hint">{{ creators.total }} 条</span></div>
          <button
            v-for="item in creators.items"
            :key="item.id"
            class="queue-item"
            :class="{ 'is-active': selectedId === item.id }"
            :aria-pressed="selectedId === item.id"
            :disabled="busy"
            @click="selectedId = item.id"
          >
            <strong>{{ item.displayName }}</strong>
            <span>{{ item.username }} · 申请 #{{ item.id }}</span>
            <span>{{ localTime(item.createdAt) }}</span>
          </button>
          <PaginationBar :page="creators.page" :size="creators.size" :total="creators.total" @change="load" />
        </aside>
        <article v-if="selectedCreator" class="panel review-detail">
          <div class="row-between">
            <div>
              <p class="hint">创作者申请 #{{ selectedCreator.id }} · {{ selectedCreator.username }}（账号 #{{ selectedCreator.applicantUserId }}）</p>
              <h2>{{ selectedCreator.displayName }}</h2>
            </div>
            <span class="badge" :class="selectedCreator.status.toLowerCase()">{{ selectedCreator.status === 'REJECTED' ? '已退回' : statusName[selectedCreator.status] }}</span>
          </div>
          <p v-if="selectedCreator.bio" class="description">{{ selectedCreator.bio }}</p>
          <p class="section-caption">提交于 {{ localTime(selectedCreator.createdAt) }} · {{ selectedCreator.agreeRules ? '已同意' : '未同意' }}推广规则 {{ selectedCreator.rulesVersion }}</p>
          <section class="review-materials">
            <h3>{{ selectedCreator.sampleType === 'DRAFT' ? '现场样稿' : '已发布普通帖' }}<small v-if="selectedCreator.postId">帖子 #{{ selectedCreator.postId }}</small></h3>
            <h4 v-if="selectedCreator.sampleTitle">{{ selectedCreator.sampleTitle }}</h4>
            <p class="creator-review-body">{{ selectedCreator.sampleBody }}</p>
            <div v-if="selectedCreator.photoFileIds.length" class="review-photos">
              <a v-for="(id, i) in selectedCreator.photoFileIds" :key="id" :href="`/api/files/${id}/content`" target="_blank" rel="noopener">
                <img :src="`/api/files/${id}/content`" :alt="`普通帖配图 ${i + 1}`" loading="lazy" />
              </a>
            </div>
          </section>
          <div v-if="selectedCreator.status === 'PENDING'" class="review-decision">
            <h3>审核结论</h3>
            <label>审核说明<textarea v-model="reasons[selectedCreator.id]" rows="3" maxlength="500" placeholder="退回时请说明需要修改的内容"></textarea></label>
            <div class="actions">
              <button :disabled="busy" @click="review(selectedCreator.id, true)">通过创作者申请</button>
              <button class="secondary danger" :disabled="busy" @click="review(selectedCreator.id, false)">退回修改</button>
            </div>
          </div>
          <div v-else class="quiet-note">
            <p v-if="selectedCreator.reviewReason">{{ selectedCreator.status === 'REJECTED' ? '退回原因' : '审核说明' }}：{{ selectedCreator.reviewReason }}</p>
            <p v-if="selectedCreator.reviewedAt">审核于 {{ localTime(selectedCreator.reviewedAt) }}</p>
          </div>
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
