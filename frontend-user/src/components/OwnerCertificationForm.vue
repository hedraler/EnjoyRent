<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { post } from '../api'
import type { OwnerApplication } from '../types'
import FileUploader from './FileUploader.vue'
import OutlineIcon from './OutlineIcon.vue'
import sample from '../assets/ownership-certificate-example.png'
import '../owner-certification.css'

const props = defineProps<{ owner: boolean; latest?: OwnerApplication }>()
const emit = defineEmits<{
  busy: [value: boolean]
  submitted: [application?: OwnerApplication]
}>()
const formElement = ref<HTMLFormElement>()
const busy = ref(false)
const error = ref('')
const form = reactive({
  name: '',
  portrait: [] as number[],
  emblem: [] as number[],
  evidence: [] as number[],
  number: '',
  address: '',
})
const uploads = reactive({ portrait: false, emblem: false, evidence: false })
const uploading = computed(() => Object.values(uploads).some(Boolean))
const sides = [
  { key: 'portrait', label: '身份证人像面' },
  { key: 'emblem', label: '身份证国徽面' },
] as const
let lastRequest: { signature: string; id: string } | undefined

watch(() => busy.value || uploading.value, (value) => emit('busy', value), { flush: 'sync' })

async function submit() {
  if (busy.value || uploading.value) return
  error.value = ''
  const deed = { key: 'evidence', label: '不动产权证书图片' } as const
  const requiredFiles = props.owner ? [deed] : [...sides, deed]
  const missing = requiredFiles.find((item) => !form[item.key].length)
  if (missing) {
    error.value = '请上传' + missing.label
    formElement.value?.querySelector<HTMLInputElement>('#' + missing.key)?.focus()
    return
  }
  const housing = {
    certificateFileIds: form.evidence,
    certificateNumber: form.number.trim(),
    propertyLocation: form.address.trim(),
  }
  const payload = props.owner
    ? { housing }
    : { legalName: form.name.trim(), identityFileIds: [...form.portrait, ...form.emblem], housing }
  const signature = JSON.stringify(payload)
  let application: OwnerApplication | undefined
  busy.value = true
  try {
    if (lastRequest?.signature !== signature) lastRequest = { signature, id: crypto.randomUUID() }
    const body = { ...payload, requestId: lastRequest.id }
    if (props.owner) await post('/api/owner/housing-applications', body)
    else application = await post<OwnerApplication>('/api/owner-applications', body)
    Object.assign(form, { name: '', portrait: [], emblem: [], evidence: [], number: '', address: '' })
    lastRequest = undefined
  } catch (e) {
    error.value = (e as Error).message
    return
  } finally {
    busy.value = false
  }
  emit('submitted', application)
}
</script>

<template>
  <form ref="formElement" class="application" @submit.prevent="submit">
    <p v-if="!owner && latest?.status === 'PENDING' && !latest.firstHousing" class="notice">
      请补齐两面身份证和首套住房材料，继续原申请。
    </p>
    <fieldset :disabled="busy" class="cert-fields" :class="{ twin: !owner, additional: owner }">
      <section v-if="!owner" class="cert-panel applicant" aria-label="房东身份认证">
        <header class="part-heading">
          <div class="part-name">
            <span class="part-icon"><OutlineIcon name="identity" :size="21" /></span>
            <h2>房东身份认证</h2>
          </div>
          <p>请使用有效居民身份证，人像面、国徽面各一张。</p>
        </header>
        <div class="field name-field">
          <label class="field-label" for="legal-name"
            >真实姓名<span class="required" aria-hidden="true">*</span></label
          >
          <input
            id="legal-name"
            v-model.trim="form.name"
            required
            maxlength="80"
            autocomplete="name"
            placeholder="与本人身份证上的姓名一致"
            aria-describedby="name-help"
          />
          <small id="name-help" class="helper">用于核对证书上的权利人姓名。</small>
        </div>
        <div class="side-stack">
          <div v-for="side in sides" :key="side.key" class="field identity-side">
            <label class="field-label" :for="side.key"
              >{{ side.label }}<span class="required" aria-hidden="true">*</span></label
            >
            <FileUploader
              v-model="form[side.key]"
              :input-id="side.key"
              :label="side.label"
              purpose="OWNER_IDENTITY"
              @busy="uploads[side.key] = $event"
            >
              <template #control>
                <svg
                  class="id-art"
                  aria-hidden="true"
                  viewBox="0 0 66 43"
                  fill="none"
                  stroke="#709783"
                  stroke-width="1.25"
                  stroke-linecap="round"
                  stroke-linejoin="round"
                >
                  <rect x="4" y="4" width="58" height="35" rx="4.5" fill="#e4efe7" />
                  <path d="M9 10h9" stroke="#95b7a2" />
                  <g v-if="side.key === 'portrait'">
                    <circle cx="23" cy="18" r="4" fill="#a9c9b7" stroke="none" />
                    <path d="M15.5 30c.3-4.3 3.3-7 7.5-7s7.1 2.7 7.5 7" fill="#c1d8ca" stroke="none" />
                    <path d="M37 17h14m-14 5h11m-11 5h8" />
                  </g>
                  <g v-else>
                    <path
                      d="m25 12 6.5 2.8v4.8c0 3.8-4.3 6.4-6.5 7.5-2.2-1.1-6.5-3.7-6.5-7.5v-4.8z"
                      fill="#c1d8ca"
                    />
                    <path d="M37 17h13m-13 6h10m-30 8h32" />
                  </g>
                </svg>
                <span class="upload-verb">选择图片</span>
              </template>
            </FileUploader>
          </div>
        </div>
        <p class="privacy">
          <OutlineIcon name="lock" :size="16" />证件图片仅本人及获授权的审核人员可见。
        </p>
      </section>
      <section class="cert-panel property" aria-label="房源认证">
        <header class="part-heading">
          <div class="part-name">
            <span class="part-icon"><OutlineIcon name="home" :size="21" /></span>
            <h2>房源认证</h2>
          </div>
          <p>拟出租的住房须由你单独所有，并由你本人直租。</p>
        </header>
        <div class="photo-pair">
          <div class="field evidence-field">
            <label class="field-label" for="evidence"
              >不动产权证书图片<span class="required" aria-hidden="true">*</span></label
            >
            <FileUploader
              v-model="form.evidence"
              input-id="evidence"
              label="不动产权证书图片"
              purpose="PROPERTY_OWNERSHIP"
              :max="10"
              @busy="uploads.evidence = $event"
            >
              <template #control>
                <span class="upload-glyph"><OutlineIcon name="uploadDocument" :size="27" /></span>
                <span class="upload-words"><b>选择证书图片</b><small>可选择一张或多张</small></span>
              </template>
            </FileUploader>
          </div>
          <figure class="sample-inline">
            <figcaption>
              <span class="sample-tag">示例</span
              ><a class="zoom" :href="sample" target="_blank" rel="noreferrer"
                ><OutlineIcon name="expand" :size="13" />查看大图</a
              >
            </figcaption>
            <div class="sample-image">
              <img class="official" :src="sample" alt="上海市住房租赁公共服务平台不动产权证书官方样张" />
            </div>
          </figure>
        </div>
        <p class="guidance">
          <span>请拍摄登记信息页，确保能看清证号、权利人姓名和房屋坐落。</span
          ><span>信息分布在不同页时，可上传多张。</span>
        </p>
        <div class="text-fields">
          <div class="field">
            <label class="field-label" for="cert-no"
              >不动产权证号<span class="required" aria-hidden="true">*</span></label
            >
            <input
              id="cert-no"
              v-model.trim="form.number"
              required
              maxlength="160"
              placeholder="按证书原文填写完整证号"
            />
          </div>
          <div class="field">
            <label class="field-label" for="cert-address"
              >房屋坐落<span class="required" aria-hidden="true">*</span></label
            >
            <textarea
              id="cert-address"
              v-model.trim="form.address"
              required
              maxlength="200"
              rows="2"
              placeholder="按证书原文填写，含楼栋、单元和室号"
            ></textarea>
          </div>
        </div>
        <p v-if="owner" class="privacy">
          <OutlineIcon name="lock" :size="16" />证件图片仅本人及获授权的审核人员可见。
        </p>
      </section>
    </fieldset>
    <p v-if="error" class="alert" role="alert">{{ error }}</p>
    <footer class="submit-footer">
      <p class="review-rule">
        {{
          owner
            ? '产权审核通过后，即可填写租金、户型及照片并创建房源。'
            : '身份与房源审核均通过后，即可成为认证房东。'
        }}
      </p>
      <button class="submit" type="submit" :disabled="busy || uploading">
        {{ busy ? '正在提交…' : owner ? '提交房源认证' : '提交认证申请' }}
      </button>
    </footer>
  </form>
</template>
