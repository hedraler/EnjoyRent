<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import { post, request, requiresDecisionReload, user } from '../api'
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
import { attributeLabels } from '../../../frontend-shared/rental-attributes'
import MaterialPreview from '../components/MaterialPreview.vue'
import PaginationBar from '../components/PaginationBar.vue'
import RevisionHistory from '../components/RevisionHistory.vue'
type ReviewTab = 'owners' | 'housing' | 'properties' | 'creators'
const paths = {
  owners: 'owner-applications',
  housing: 'housing-applications',
  properties: 'properties',
  creators: 'creator-applications',
}
const subjects = { owners: '身份申请', housing: '产权申请', properties: '房源版本', creators: '创作者申请' }
const query = useRoute().query
const tab = ref<ReviewTab>(
    Object.hasOwn(paths, String(query.tab)) ? (String(query.tab) as ReviewTab) : 'owners',
  ),
  status = ref(
    ['PENDING', 'APPROVED', 'REJECTED'].includes(String(query.status)) ? String(query.status) : 'PENDING',
  ),
  error = ref(''),
  busy = ref(false),
  loading = ref(false)
const owners = ref<Page<OwnerApplication>>({ items: [], page: 1, size: 10, total: 0 }),
  housing = ref<Page<HousingApplication>>({ items: [], page: 1, size: 10, total: 0 }),
  creators = ref<Page<CreatorApplication>>({ items: [], page: 1, size: 10, total: 0 }),
  properties = ref<Page<Property>>({ items: [], page: 1, size: 10, total: 0 })
const reasons = ref<Record<number, string>>({}),
  identity = ref<Record<number, string>>({})
const linkedHome = ref(tab.value === 'properties' && /^[1-9]\d*$/.test(String(query.id || '')) ? Number(query.id) : 0)
const selectedId = ref<number | null>(linkedHome.value || null)
const confirmation = ref('')
const failed = ref(false)
const expanded = ref(false)
const photo = ref<HTMLDialogElement>()
const photoId = ref<number>()
function preview(id: number) {
  photoId.value = id
  photo.value?.showModal()
}
const queue = computed(
  () =>
    ({
      owners: owners.value,
      housing: housing.value,
      properties: properties.value,
      creators: creators.value,
    })[tab.value],
)
const index = computed(() => queue.value.items.findIndex((item) => item.id === selectedId.value))
const position = computed(() => (queue.value.page - 1) * queue.value.size + index.value + 1)
function select(id: number) {
  if (busy.value) return
  selectedId.value = id
  expanded.value = false
  error.value = ''
}
async function move(delta: number) {
  if (busy.value || loading.value) return
  const next = queue.value.items[index.value + delta]
  if (next) {
    select(next.id)
    return
  }
  const nextPage = queue.value.page + delta
  if (nextPage < 1 || (nextPage - 1) * queue.value.size >= queue.value.total) return
  await load(nextPage)
  const target = queue.value.items.at(delta === 1 ? 0 : -1)
  if (!failed.value && target) select(target.id)
}
const selectedOwner = computed(() => owners.value.items.find((item) => item.id === selectedId.value))
const selectedHousing = computed(() => housing.value.items.find((item) => item.id === selectedId.value))
const selectedCreator = computed(() => creators.value.items.find((item) => item.id === selectedId.value))
const selectedProperty = computed(() => properties.value.items.find((item) => item.id === selectedId.value))
const reviewBlocked = computed(() => {
  const selected = queue.value.items[index.value]
  if (!selected || !user.value) return true
  return (
    ('applicantUserId' in selected && selected.applicantUserId === user.value.id) ||
    ('reviewBlocked' in selected && selected.reviewBlocked === true)
  )
})
const propertyAddress = computed(() => {
  const home = selectedProperty.value
  if (!home) return ''
  const prefix = [home.city, home.district, home.community].filter(Boolean)
  const address = home.address?.trim() || ''
  const compact = address.replace(/\s+/g, '')
  const city = home.city?.replace(/市$/, '') || ''
  if (city && [city, city + '市'].some((name) => compact.startsWith(name + home.district + home.community)))
    return address
  if (home.district && compact.startsWith(home.district + home.community)) return home.city + ' ' + address
  if (home.community && compact.startsWith(home.community))
    return [home.city, home.district, address].join(' ')
  return [...prefix, address].filter(Boolean).join(' ')
})
let generation = 0
async function load(page = 1) {
  const current = ++generation
  const requestedTab = tab.value
  failed.value = false
  expanded.value = false
  loading.value = true
  error.value = ''
  try {
    const path = paths[requestedTab]
    if (requestedTab === 'properties' && linkedHome.value) {
      const home = await request<Property>('/api/admin/properties/' + linkedHome.value)
      if (current !== generation) return
      properties.value = { items: [home], total: 1, size: 1, page: 1 }
      selectedId.value = home.id
      status.value = home.status
      return
    }
    const data = await request<
      Page<OwnerApplication> | Page<HousingApplication> | Page<CreatorApplication> | Page<Property>
    >(`/api/admin/${path}?status=${status.value}&page=${page}&size=10`)
    if (current !== generation) return
    if (!data.items.length && page > 1 && data.size > 0 && data.total <= (page - 1) * data.size) {
      await load(Math.max(1, Math.ceil(data.total / data.size)))
      return
    }
    if (requestedTab === 'owners') owners.value = data as Page<OwnerApplication>
    else if (requestedTab === 'housing') housing.value = data as Page<HousingApplication>
    else if (requestedTab === 'creators') creators.value = data as Page<CreatorApplication>
    else {
      const latest = data as Page<Property>
      for (const item of latest.items) {
        if (properties.value.items.find((old) => old.id === item.id)?.version !== item.version) {
          delete reasons.value[item.id]
        }
      }
      properties.value = latest
    }
    if (!data.items.some((item) => item.id === selectedId.value)) selectedId.value = data.items[0]?.id ?? null
  } catch (e) {
    if (current === generation) {
      failed.value = true
      error.value = (e as Error).message
    }
  } finally {
    if (current === generation) loading.value = false
  }
}
function switchTab(value: ReviewTab) {
  linkedHome.value = 0
  confirmation.value = ''
  tab.value = value
  status.value = 'PENDING'
  reasons.value = {}
  identity.value = {}
  selectedId.value = null
  void load()
}
async function review(id: number, approve: boolean, version?: number) {
  if (
    busy.value ||
    loading.value ||
    failed.value ||
    reviewBlocked.value ||
    selectedId.value !== id ||
    queue.value.items[index.value]?.status !== 'PENDING'
  )
    return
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
  if (!window.confirm(`确定${decision}这份${subjects[tab.value]}？提交后不可修改本次决定。`)) return
  busy.value = true
  try {
    const body =
      tab.value === 'owners'
        ? { approve, reason: reasons.value[id], identityNumber: approve ? identity.value[id] : null }
        : tab.value === 'properties'
          ? { approve, reason, version }
          : { approve, reason }
    await post(`/api/admin/${paths[tab.value]}/${id}/review`, body)
    confirmation.value = subjects[tab.value] + ' #' + id + ' 已' + decision
    delete identity.value[id]
    delete reasons.value[id]
    await load(queue.value.page)
  } catch (e) {
    if (requiresDecisionReload(e)) {
      failed.value = true
      delete identity.value[id]
      delete reasons.value[id]
    }
    error.value = (e as Error).message
  } finally {
    busy.value = false
  }
}
onMounted(() => load())
</script>
<template>
  <section class="container page admin-workspace" :class="{ 'is-expanded': expanded }">
    <header class="page-heading">
      <div>
        <h1>审核工作台</h1>
        <p v-if="status === 'PENDING'" class="muted">选择待处理记录，核对材料后填写审核结论。</p>
      </div>
      <button class="secondary" :disabled="loading || busy" @click="load()">刷新队列</button>
    </header>
    <div class="review-toolbar">
      <label class="review-category"
        >审核类别
        <select
          :value="tab"
          :disabled="busy"
          @change="switchTab(($event.target as HTMLSelectElement).value as ReviewTab)"
        >
          <option value="owners">房东身份</option>
          <option value="housing">住房产权</option>
          <option value="properties">房源资料</option>
          <option value="creators">创作者申请</option>
        </select>
      </label>
      <div class="tabs">
        <button
          :disabled="busy"
          :aria-pressed="tab === 'owners'"
          :class="{ active: tab === 'owners' }"
          @click="switchTab('owners')"
        >
          房东身份</button
        ><button
          :disabled="busy"
          :aria-pressed="tab === 'housing'"
          :class="{ active: tab === 'housing' }"
          @click="switchTab('housing')"
        >
          住房产权</button
        ><button
          :disabled="busy"
          :aria-pressed="tab === 'properties'"
          :class="{ active: tab === 'properties' }"
          @click="switchTab('properties')"
        >
          房源资料</button
        ><button
          :disabled="busy"
          :aria-pressed="tab === 'creators'"
          :class="{ active: tab === 'creators' }"
          @click="switchTab('creators')"
        >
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
    <p v-if="confirmation" class="quiet-note" role="status">{{ confirmation }}</p>
    <p v-if="error" role="alert" class="alert">{{ error }}</p>
    <div v-if="!failed && !loading && queue.items.length && queue.total > 1" class="queue-switch">
      <button type="button" class="secondary small" :disabled="busy || position <= 1" @click="move(-1)">
        上一条
      </button>
      <button
        type="button"
        class="text-button"
        :disabled="busy"
        :aria-expanded="expanded"
        @click="expanded = !expanded"
      >
        {{ expanded ? '收起' : '切换' }} · {{ position }}/{{ queue.total }}
      </button>
      <button
        type="button"
        class="secondary small"
        :disabled="busy || position >= queue.total"
        @click="move(1)"
      >
        下一条
      </button>
    </div>
    <p v-if="loading" class="empty-state" role="status">正在读取审核队列…</p>
    <button v-else-if="failed" class="secondary" @click="load()">重新加载审核队列</button>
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
            @click="select(item.id)"
          >
            <strong>{{ item.legalName }}</strong
            ><span>申请 #{{ item.id }} · {{ statusName[item.status] }}</span
            ><span>{{ localTime(item.createdAt) }}</span>
          </button>
          <PaginationBar :page="owners.page" :size="owners.size" :total="owners.total" @change="load" />
        </aside>
        <article v-if="selectedOwner" :key="selectedOwner.id" class="panel review-detail">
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
                ><MaterialPreview :key="id" :id="id" />
              </div>
            </div>
          </section>
          <p v-if="selectedOwner.status === 'PENDING' && reviewBlocked" class="quiet-note">
            涉及本人业务，请由其他无利益关系的管理员核查。
          </p>
          <div v-else-if="selectedOwner.status === 'PENDING'" class="review-decision">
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
            @click="select(item.id)"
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
          <p v-if="selectedHousing.status === 'PENDING' && reviewBlocked" class="quiet-note">
            涉及本人业务，请由其他无利益关系的管理员核查。
          </p>
          <div v-else-if="selectedHousing.status === 'PENDING'" class="review-decision">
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
          <div class="queue-heading">
            <h2>创作者申请队列</h2>
            <span class="hint">{{ creators.total }} 条</span>
          </div>
          <button
            v-for="item in creators.items"
            :key="item.id"
            class="queue-item"
            :class="{ 'is-active': selectedId === item.id }"
            :aria-pressed="selectedId === item.id"
            :disabled="busy"
            @click="select(item.id)"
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
              <p class="hint">
                创作者申请 #{{ selectedCreator.id }} · {{ selectedCreator.username }}（账号 #{{
                  selectedCreator.applicantUserId
                }}）
              </p>
              <h2>{{ selectedCreator.displayName }}</h2>
            </div>
            <span class="badge" :class="selectedCreator.status.toLowerCase()">{{
              selectedCreator.status === 'REJECTED' ? '已退回' : statusName[selectedCreator.status]
            }}</span>
          </div>
          <p v-if="selectedCreator.bio" class="description">{{ selectedCreator.bio }}</p>
          <p class="section-caption">
            提交于 {{ localTime(selectedCreator.createdAt) }} ·
            {{ selectedCreator.agreeRules ? '已同意' : '未同意' }}推广规则 {{ selectedCreator.rulesVersion }}
          </p>
          <section class="review-materials">
            <h3>
              {{ selectedCreator.sampleType === 'DRAFT' ? '现场样稿' : '已发布普通帖'
              }}<small v-if="selectedCreator.postId">帖子 #{{ selectedCreator.postId }}</small>
            </h3>
            <h4 v-if="selectedCreator.sampleTitle">{{ selectedCreator.sampleTitle }}</h4>
            <p class="creator-review-body">{{ selectedCreator.sampleBody }}</p>
            <div v-if="selectedCreator.photoFileIds.length" class="review-photos">
              <a
                v-for="(id, i) in selectedCreator.photoFileIds"
                :key="id"
                :href="`/api/files/${id}/content`"
                target="_blank"
                rel="noopener"
              >
                <img :src="`/api/files/${id}/content`" :alt="`普通帖配图 ${i + 1}`" loading="lazy" />
              </a>
            </div>
          </section>
          <p v-if="selectedCreator.status === 'PENDING' && reviewBlocked" class="quiet-note">
            涉及本人业务，请由其他无利益关系的管理员核查。
          </p>
          <div v-else-if="selectedCreator.status === 'PENDING'" class="review-decision">
            <h3>审核结论</h3>
            <label
              >审核说明<textarea
                v-model="reasons[selectedCreator.id]"
                rows="3"
                maxlength="500"
                placeholder="退回时请说明需要修改的内容"
              ></textarea>
            </label>
            <div class="actions">
              <button :disabled="busy" @click="review(selectedCreator.id, true)">通过创作者申请</button>
              <button class="secondary danger" :disabled="busy" @click="review(selectedCreator.id, false)">
                退回修改
              </button>
            </div>
          </div>
          <div v-else class="quiet-note">
            <p v-if="selectedCreator.reviewReason">
              {{ selectedCreator.status === 'REJECTED' ? '退回原因' : '审核说明' }}：{{
                selectedCreator.reviewReason
              }}
            </p>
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
            @click="select(item.id)"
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
        <button v-if="linkedHome" class="secondary" @click="switchTab('properties')">返回房源审核列表</button>
        <article v-if="selectedProperty" :key="selectedProperty.id" class="panel review-detail">
          <div class="row-between">
            <div>
              <p class="hint">
                房源 #{{ selectedProperty.id }} ·
                {{ selectedProperty.rentalMode === 'ROOM' ? '分间' : '整租' }} · 内容版本
                {{ selectedProperty.revisionNumber }}
              </p>
              <h2>{{ selectedProperty.title }}</h2>
            </div>
            <span class="badge" :class="selectedProperty.status.toLowerCase()">{{
              statusName[selectedProperty.status]
            }}</span>
          </div>
          <p class="review-address">{{ propertyAddress }}</p>
          <div class="review-photos">
            <button
              v-for="(id, i) in selectedProperty.photoFileIds"
              :key="id"
              type="button"
              :aria-label="'查看房源图片 ' + (i + 1)"
              @click="preview(id)"
            >
              <img :src="`/api/files/${id}/content`" :alt="'房源图片 ' + (i + 1)" loading="lazy" />
            </button>
          </div>
          <section class="review-materials">
            <h3>产权材料</h3>
            <p v-if="!selectedProperty.ownershipFileId" class="hint">
              请在「住房产权」中核对该房源的产权申请。
            </p>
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
                  <p v-if="unit.details?.attributes" class="hint review-attributes">
                    {{ attributeLabels(unit.details.attributes).join(' · ') }}
                  </p>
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
          <p v-if="selectedProperty.status === 'PENDING' && reviewBlocked" class="quiet-note">
            涉及本人业务，请由其他无利益关系的管理员核查。
          </p>
          <div v-else-if="selectedProperty.status === 'PENDING'" class="review-decision">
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
          <RevisionHistory :key="selectedProperty.id" :id="selectedProperty.id" admin />
        </article>
      </div>
    </template>
    <dialog class="image-dialog" ref="photo" aria-label="房源图片预览" @close="photoId = undefined">
      <button type="button" class="secondary" @click="photo?.close()">关闭预览</button>
      <img v-if="photoId" :src="'/api/files/' + photoId + '/content'" alt="房源原图" />
    </dialog>
  </section>
</template>
