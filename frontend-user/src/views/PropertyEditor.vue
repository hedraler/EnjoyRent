<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { post, put, request } from '../api'
import type { HousingApplication, Page, Property, PropertyContent, Unit } from '../types'
import { facilityLabels, sharedFacilities } from '../unit-details'
import { compactAttributes, editableAttributes, features, petOptions } from '../../../frontend-shared/rental-attributes'
import FileUploader from '../components/FileUploader.vue'
import MaterialPreview from '../components/MaterialPreview.vue'
import RegionPicker from '../components/RegionPicker.vue'
import type { Region } from '../location'
import { matchRegion } from '../region-options'
import { useOwnerWorkspace } from '../owner-workspace'
import UnsavedChanges from '../components/UnsavedChanges.vue'
const workspace = useOwnerWorkspace()
const route = useRoute(),
  router = useRouter(),
  editing = computed(() => Boolean(route.params.id))
const region = ref<Region>({ province: '', city: '', district: '' })
const originalRegion = ref<Region | null>(null)
const useOriginalRegion = ref(false)
function editableUnit(unit: Unit) {
  const { code, name, area, monthlyRentFen, details } = unit
  return { code, name, area, monthlyRentFen, details: {
    ...details, attributes: editableAttributes(details?.attributes),
    photoFileIds: [...(details?.photoFileIds ?? [])], wifi: details?.wifi ?? null,
    toilet: details?.toilet ?? null, shower: details?.shower ?? null, washer: details?.washer ?? null,
  } }
}
const newWhole = () => editableUnit({ code: 'WHOLE', name: '整套房屋', area: 60, monthlyRentFen: 300000 })
const uploadingRooms = reactive(new Set<string>())
function roomUpload(code: string, busy: boolean) {
  if (busy) uploadingRooms.add(code)
  else uploadingRooms.delete(code)
}
const content = reactive<Omit<PropertyContent, keyof Region | 'units'> & { units: ReturnType<typeof editableUnit>[] }>({
  rentalMode: 'WHOLE',
  title: '',
  community: '',
  address: '',
  description: '',
  ownershipFileId: null,
  photoFileIds: [],
  units: [newWhole()],
})
const available = ref<HousingApplication[]>([]),
  housingPage = ref(0),
  housingTotal = ref(0),
  housingId = ref(0)
const legacy = ref(false),
  legacyProofBusy = ref(false)
const legacyProof = computed<number[]>({
  get: () => (content.ownershipFileId ? [content.ownershipFileId] : []),
  set: (ids) => {
    content.ownershipFileId = ids[0] ?? null
  },
})
const version = ref(0),
  error = ref(''),
  busy = ref(false),
  photosUploading = ref(false),
  loading = ref(false),
  loaded = ref(false)
// 快照只在编辑器内存中存在，包含房间、图片顺序和认证住房的选择。
const snapshot = computed(() => JSON.stringify([content, region.value, useOriginalRegion.value, housingId.value]))
const saved = ref('')
const dirty = computed(() => loaded.value && (saved.value !== snapshot.value ||
  photosUploading.value || legacyProofBusy.value || uploadingRooms.size > 0))
function chooseHousing() {
  const chosen = available.value.find((item) => item.id === housingId.value)
  content.address = chosen?.propertyLocation ?? ''
  content.ownershipFileId = chosen?.certificateFileIds[0] ?? null
}
async function loadAvailable() {
  const page = await request<Page<HousingApplication>>(
    `/api/owner/housing-applications?available=true&page=${housingPage.value + 1}&size=30`,
  )
  available.value.push(...page.items)
  housingPage.value = page.page
  housingTotal.value = page.total
  if (page.total === 1) {
    housingId.value = page.items[0]?.id ?? 0
    chooseHousing()
  }
}
async function loadMore() {
  loading.value = true
  error.value = ''
  try {
    await loadAvailable()
  } catch (e) {
    error.value = (e as Error).message
  } finally {
    loading.value = false
  }
}
onMounted(async () => {
  loading.value = true
  try {
    if (!editing.value) {
      await loadAvailable()
      saved.value = snapshot.value
      loaded.value = true
      return
    }
    const item = await request<Property>(`/api/owner/properties/${route.params.id}`)
    if (item.status === 'PENDING') throw new Error('房源正在审核，请等待审核完成')
    legacy.value = !item.housingApplicationId
    version.value = item.version
    region.value = { province: item.province ?? '', city: item.city ?? '', district: item.district ?? '' }
    if (!matchRegion(region.value).district) originalRegion.value = { ...region.value }
    Object.assign(content, {
      rentalMode: item.rentalMode,
      title: item.title,
      community: item.community,
      address: item.address ?? '',
      description: item.description,
      ownershipFileId: item.ownershipFileId,
      photoFileIds: [...item.photoFileIds],
      units: item.units.map(editableUnit),
    })
    saved.value = snapshot.value
    loaded.value = true
  } catch (e) {
    error.value = (e as Error).message
  } finally {
    loading.value = false
  }
})
function modeChanged() {
  content.units = content.rentalMode === 'WHOLE' ? [newWhole()] : []
  if (content.rentalMode === 'ROOM') addRoom()
}
function addRoom() {
  // 新增房间不能复用已从旧版本移除的房间编码和预约对象。
  const code = 'R_' + crypto.randomUUID().replaceAll('-', '').slice(0, 22).toUpperCase()
  content.units.push(editableUnit({ code, name: `房间${content.units.length + 1}`, area: 15, monthlyRentFen: 150000 }))
}
function setMonthlyRent(index: number, event: Event) {
  content.units[index]!.monthlyRentFen = Math.round(Number((event.target as HTMLInputElement).value) * 100)
}
async function save() {
  if (busy.value || photosUploading.value || legacyProofBusy.value || uploadingRooms.size) return
  busy.value = true
  error.value = ''
  try {
    if (!content.ownershipFileId) throw new Error('请选择一套已通过产权认证的住房')
    if (!content.photoFileIds.length) throw new Error('请上传至少一张公开房源照片')
    const confirmedRegion = useOriginalRegion.value ? originalRegion.value : null
    if (!confirmedRegion && !matchRegion(region.value).district) throw new Error('请选择完整的省、市和区县')
    const payload = {
      ...content,
      units: content.units.map(unit => ({
        ...unit,
        details: { ...unit.details, attributes: compactAttributes(unit.details.attributes) },
      })),
      ...(confirmedRegion ?? region.value),
    }
    if (editing.value)
      await put(`/api/owner/properties/${route.params.id}`, { version: version.value, content: payload })
    else await post('/api/owner/properties', payload)
    saved.value = snapshot.value
    await router.push('/owner/properties')
  } catch (e) {
    error.value = (e as Error).message
  } finally {
    busy.value = false
  }
}
</script>
<template>
  <section class="container page property-editor">
    <UnsavedChanges :dirty="dirty" :saving="busy" />
    <RouterLink to="/owner/properties" class="back-link">返回我的房源</RouterLink>
    <div class="section-title">
      <div>
        <h1>{{ editing ? '编辑房源' : '创建房源' }}</h1>
        <p class="muted">保存为草稿后，可在房源列表提交审核。</p>
      </div>
    </div>
    <p v-if="loading">正在读取房源…</p>
    <p v-if="error" role="alert" class="alert">{{ error }}</p>
    <div v-if="loaded && !editing && !available.length" class="empty-state">
      <h2>暂无可发布的已认证住房</h2>
      <p>本人的住房通过产权审核后，即可在这里填写出租资料。</p>
      <button type="button" class="button" aria-haspopup="dialog" @click="workspace.open({ kind: 'housingCertification' })">新增住房认证</button>
    </div>
    <div v-else-if="loaded" class="editor-layout">
      <form class="editor-form" :inert="busy" @submit.prevent="save">
        <section id="property-basic" class="panel form-panel">
          <h2>基本信息</h2>
          <template v-if="!editing">
            <label
              >已认证住房<select v-model="housingId" required @change="chooseHousing">
                <option :value="0" disabled>选择要发布的住房</option>
                <option v-for="home in available" :key="home.id" :value="home.id">
                  {{ home.propertyLocation }} · {{ home.certificateNumber }}
                </option>
              </select></label
            >
            <button
              v-if="available.length < housingTotal"
              type="button"
              class="text-button"
              :disabled="loading"
              @click="loadMore"
            >
              加载更多已认证住房
            </button>
          </template>
          <label
            >房源标题<input
              v-model="content.title"
              required
              minlength="3"
              maxlength="80"
              placeholder="如：近地铁，朝南明亮的两居室"
          /></label>
          <div v-if="originalRegion" class="legacy-region">
            <p>
              原地区：{{ originalRegion.province || '未填写省份' }} /
              {{ originalRegion.city || '未填写城市' }} /
              {{ originalRegion.district || '未填写区县' }}
            </p>
            <label v-if="originalRegion.city.trim() && originalRegion.district.trim()">
              <input v-model="useOriginalRegion" type="checkbox" />确认沿用原地区
            </label>
          </div>
          <RegionPicker v-if="!useOriginalRegion" v-model="region" required />
          <label>小区 / 社区<input v-model="content.community" required maxlength="80" /></label
          ><label
            >详细地址<input
              v-model="content.address"
              readonly
              required
              maxlength="200"
              placeholder="街道、楼栋、门牌；仅本人和管理员可见" /></label
          ><label
            >房源介绍<textarea
              v-model="content.description"
              required
              maxlength="2000"
              rows="5"
              placeholder="介绍采光、配套和居住体验"
            ></textarea>
          </label>
        </section>
        <section id="property-rental" class="panel form-panel">
          <h2>出租方式与租金</h2>
          <label
            >出租方式<select
              aria-label="出租方式"
              v-model="content.rentalMode"
              :disabled="editing || !!uploadingRooms.size"
              @change="modeChanged"
            >
              <option value="WHOLE">整套出租</option>
              <option value="ROOM">分间出租</option>
            </select></label
          >
          <p class="hint">创建后出租方式固定。月租以元填写，最多两位小数。</p>
          <div v-for="(unit, index) in content.units" :key="unit.code" class="unit-editor">
            <div class="form-grid">
              <label>名称<input v-model="unit.name" required maxlength="40" /></label
              ><label
                >面积（m²）<input
                  v-model.number="unit.area"
                  type="number"
                  required
                  min="0.1"
                  max="10000"
                  step="0.01" /></label
              ><label
                >月租金（元）<input
                  :value="unit.monthlyRentFen / 100"
                  @input="setMonthlyRent(index, $event)"
                  type="number"
                  required
                  min="0.01"
                  max="1000000"
                  step="0.01"
              /></label>
            </div>
            <label>朝向<input v-model.trim="unit.details.orientation" maxlength="20" placeholder="如：朝南、南北通透" /></label>
            <div class="form-grid">
              <label v-for="facility in sharedFacilities" :key="facility.key">{{ facility.name }}
                <select v-model="unit.details[facility.key]">
                  <option :value="null">待补充</option>
                  <option v-for="(label, value) in facilityLabels" :key="value" :value="value">{{ label }}</option>
                </select>
              </label>
              <label>Wi-Fi<select v-model="unit.details.wifi">
                <option :value="null">待补充</option><option :value="true">已接入</option><option :value="false">未接入</option>
              </select></label>
            </div>
            <details class="unit-attributes">
              <summary>户型、养宠与配套<span>选填</span></summary>
              <p class="hint">只填写这{{ content.rentalMode === 'ROOM' ? '间房' : '套房' }}的情况。审核通过后，租客可以按这些条件找房。拿不准的项目请保留“待补充”。</p>
              <div class="attribute-grid">
                <label>卧室数
                  <select v-model="unit.details.attributes.rooms">
                    <option :value="null">待补充</option>
                    <option v-for="n in 9" :key="n" :value="n">{{ n }} 室</option>
                  </select>
                </label>
                <label>客厅数
                  <select v-model="unit.details.attributes.halls">
                    <option :value="null">待补充</option>
                    <option v-for="n in 5" :key="n" :value="n - 1">{{ n - 1 }} 厅</option>
                  </select>
                </label>
                <label>养宠政策
                  <select v-model="unit.details.attributes.petPolicy">
                    <option :value="null">待补充</option>
                    <option v-for="(label, code) in petOptions" :key="code" :value="code">{{ label }}</option>
                  </select>
                </label>
                <label v-for="item in features" :key="item.key">{{ item.name }}
                  <select v-model="unit.details.attributes[item.key]">
                    <option :value="null">待补充</option>
                    <option :value="true">{{ item.yes }}</option>
                    <option :value="false">{{ item.no }}</option>
                  </select>
                </label>
              </div>
            </details>
            <label>单元介绍<textarea v-model.trim="unit.details.description" rows="3" maxlength="2000" /></label>
            <FileUploader v-model="unit.details.photoFileIds" purpose="PUBLIC_IMAGE" label="上传本单元照片（公开）"
              :max="10" @busy="roomUpload(unit.code, $event)" />
            <p v-if="content.rentalMode === 'WHOLE'" class="hint">整套照片和介绍留空时，详情页使用房源照片和介绍。</p>
            <button
              v-if="content.rentalMode === 'ROOM' && content.units.length > 1"
              type="button"
              class="text-button danger"
              :disabled="uploadingRooms.has(unit.code)"
              @click="content.units.splice(index, 1)"
            >
              移除房间
            </button>
          </div>
          <button
            v-if="content.rentalMode === 'ROOM'"
            type="button"
            class="secondary"
            :disabled="content.units.length >= 20"
            @click="addRoom"
          >
            ＋ 添加房间
          </button>
        </section>
        <section id="property-materials" class="panel form-panel">
          <h2>产权材料与房源照片</h2>
          <FileUploader
            v-if="legacy"
            v-model="legacyProof"
            purpose="PROPERTY_OWNERSHIP"
            label="上传产权证明（私有）"
            @busy="legacyProofBusy = $event"
          />
          <div v-else-if="content.ownershipFileId" class="file-tags">
            <span>已关联的产权证明</span><MaterialPreview :id="content.ownershipFileId" />
          </div>
          <FileUploader
            v-model="content.photoFileIds"
            purpose="PUBLIC_IMAGE"
            label="上传房源照片（公开）"
            :max="10"
            @busy="photosUploading = $event"
          />
          <p class="quiet-note">
            房源照片上传后即允许公开读取，请勿在公开图片中包含身份证明、产权材料或其他敏感信息。
          </p>
        </section>
        <div class="editor-actions">
          <p class="hint">
            {{ editing ? '修改已审核房源会立即下架，并需要重新审核。' : '保存后，可到“我的房源”提交审核。' }}
          </p>
          <button :disabled="busy || !content.ownershipFileId || legacyProofBusy || photosUploading || !!uploadingRooms.size">
            {{ busy ? '保存中…' : '保存草稿' }}
          </button>
        </div>
      </form>
      <aside class="editor-guide">
        <h2>填写房源资料</h2>
        <nav aria-label="房源资料分区">
          <a href="#property-basic">基本信息</a><a href="#property-rental">出租方式与租金</a
          ><a href="#property-materials">产权材料与照片</a>
        </nav>
        <dl>
          <div>
            <dt>产权证明</dt>
            <dd>{{ content.ownershipFileId ? '已关联' : '待选择住房' }}</dd>
          </div>
          <div>
            <dt>房源照片</dt>
            <dd>{{ content.photoFileIds.length }} / 10 张</dd>
          </div>
          <div>
            <dt>出租方式</dt>
            <dd>{{ content.rentalMode === 'WHOLE' ? '整套出租' : '分间出租' }}</dd>
          </div>
        </dl>
        <p class="quiet-note">先保存草稿，再到“我的房源”提交审核。审核通过后可自行上架。</p>
      </aside>
    </div>
  </section>
</template>

<style scoped>
.unit-attributes {
  margin-block: 14px;
  border-block: 1px solid var(--line, #d9e4de);
}
.unit-attributes summary {
  padding: 13px 2px;
  color: var(--green, #186952);
  font-weight: 650;
  cursor: pointer;
}
.unit-attributes summary:focus-visible {
  outline: 2px solid var(--green, #186952);
  outline-offset: 3px;
}
.unit-attributes summary span {
  margin-left: 10px;
  color: var(--theme-muted, #50645b);
  font-weight: 400;
  font-size: 0.85em;
}
.unit-attributes .hint { margin: 0 0 14px; line-height: 1.6; }
.attribute-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 150px), 1fr));
  gap: 12px 16px;
  margin-bottom: 16px;
}
.attribute-grid :is(label, select) { min-width: 0; width: 100%; }
.unit-attributes :is(summary, select) { scroll-margin-block: 92px 150px; }
@media (max-width: 700px) {
  .attribute-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 10px 12px;
  }
  .attribute-grid select { padding-inline: 8px 4px; font-size: 14px; }
  .attribute-grid label:nth-child(3) { grid-column: 1 / -1; }
}
.legacy-region {
  display: grid;
  gap: 8px;
  padding: 12px 16px;
  border-left: 3px solid var(--green);
  background: var(--theme-accent-soft, #f3f7f3);
}
.legacy-region p {
  margin: 0;
}
.legacy-region label {
  flex-direction: row;
  align-items: center;
}
</style>
