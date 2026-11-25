<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { post, put, request } from '../api'
import type { Property, PropertyContent } from '../types'
import FileUploader from '../components/FileUploader.vue'
const route = useRoute(),
  router = useRouter(),
  editing = computed(() => Boolean(route.params.id))
const content = reactive<PropertyContent>({
  rentalMode: 'WHOLE',
  title: '',
  city: '',
  province: '',
  district: '',
  community: '',
  address: '',
  description: '',
  ownershipFileId: null,
  photoFileIds: [],
  units: [{ code: 'WHOLE', name: '整套房屋', area: 60, monthlyRentFen: 300000 }],
})
const proof = ref<number[]>([]),
  version = ref(0),
  error = ref(''),
  busy = ref(false),
  proofUploading = ref(false),
  photosUploading = ref(false),
  loading = ref(false),
  loaded = ref(!editing.value)
onMounted(async () => {
  if (!editing.value) return
  loading.value = true
  try {
    const item = await request<Property>(`/api/owner/properties/${route.params.id}`)
    if (item.status === 'PENDING') throw new Error('房源正在审核，请等待审核完成')
    version.value = item.version
    Object.assign(content, {
      rentalMode: item.rentalMode,
      title: item.title,
      city: item.city,
      province: item.province ?? '',
      district: item.district,
      community: item.community,
      address: item.address ?? '',
      description: item.description,
      ownershipFileId: item.ownershipFileId,
      photoFileIds: [...item.photoFileIds],
      units: item.units.map((u) => ({ ...u })),
    })
    proof.value = item.ownershipFileId ? [item.ownershipFileId] : []
    loaded.value = true
  } catch (e) {
    error.value = (e as Error).message
  } finally {
    loading.value = false
  }
})
function modeChanged() {
  content.units =
    content.rentalMode === 'WHOLE'
      ? [{ code: 'WHOLE', name: '整套房屋', area: 60, monthlyRentFen: 300000 }]
      : [{ code: 'ROOM_1', name: '房间一', area: 15, monthlyRentFen: 150000 }]
}
function addRoom() {
  const codes = new Set(content.units.map((u) => u.code))
  let n = 1
  while (codes.has(`ROOM_${n}`)) n++
  content.units.push({ code: `ROOM_${n}`, name: `房间${n}`, area: 15, monthlyRentFen: 150000 })
}
function setMonthlyRent(index: number, event: Event) {
  content.units[index]!.monthlyRentFen = Math.round(Number((event.target as HTMLInputElement).value) * 100)
}
async function save() {
  busy.value = true
  error.value = ''
  try {
    if (proof.value.length !== 1) throw new Error('请上传一张产权证明')
    if (!content.photoFileIds.length) throw new Error('请上传至少一张公开房源照片')
    content.ownershipFileId = proof.value[0]!
    const payload = {
      ...content,
      units: content.units.map(({ code, name, area, monthlyRentFen }) => ({
        code,
        name,
        area,
        monthlyRentFen,
      })),
    }
    if (editing.value)
      await put(`/api/owner/properties/${route.params.id}`, { version: version.value, content: payload })
    else await post('/api/owner/properties', payload)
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
    <RouterLink to="/owner/properties" class="back-link">返回我的房源</RouterLink>
    <div class="section-title">
      <div>
        <h1>{{ editing ? '编辑房源' : '创建房源' }}</h1>
        <p class="muted">保存为草稿后，可在房源列表提交审核。</p>
      </div>
    </div>
    <p v-if="loading">正在读取房源…</p>
    <p v-if="error" role="alert" class="alert">{{ error }}</p>
    <div v-if="loaded" class="editor-layout">
      <form class="editor-form" @submit.prevent="save">
        <section id="property-basic" class="panel form-panel">
          <h2>基本信息</h2>
          <label
            >房源标题<input
              v-model="content.title"
              required
              minlength="3"
              maxlength="80"
              placeholder="如：近地铁，朝南明亮的两居室"
          /></label>
          <div class="form-grid">
            <label
              >省份<input v-model="content.province" required maxlength="50" placeholder="如：浙江省"
            /></label>
            <label
              >城市<input v-model="content.city" required maxlength="50" placeholder="如：杭州市" /></label
            ><label
              >城区<input v-model="content.district" required maxlength="50" placeholder="如：西湖区"
            /></label>
          </div>
          <label>小区 / 社区<input v-model="content.community" required maxlength="80" /></label
          ><label
            >详细地址<input
              v-model="content.address"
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
              :disabled="editing"
              @change="modeChanged"
            >
              <option value="WHOLE">整套出租</option>
              <option value="ROOM">分间出租</option>
            </select></label
          >
          <p class="hint">创建后出租方式固定。月租以元填写，最多两位小数。</p>
          <div v-for="(unit, index) in content.units" :key="index" class="unit-editor">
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
            <button
              v-if="content.rentalMode === 'ROOM' && content.units.length > 1"
              type="button"
              class="text-button danger"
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
            v-model="proof"
            purpose="PROPERTY_OWNERSHIP"
            label="上传产权证明（私有）"
            @busy="proofUploading = $event"
          /><FileUploader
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
          <button :disabled="busy || proofUploading || photosUploading">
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
            <dd>{{ proof.length ? '已上传' : '待上传' }}</dd>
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
