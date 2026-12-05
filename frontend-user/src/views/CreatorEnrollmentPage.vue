<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { loadMe, post, request, storedTokens, user } from '../api'
import DiscoverySearch from '../components/DiscoverySearch.vue'
import OutlineIcon from '../components/OutlineIcon.vue'
import CreatorSampleWriter from '../components/CreatorSampleWriter.vue'
import CreatorSamplePicker from '../components/CreatorSamplePicker.vue'
import {
  sampleParagraphs,
  type CreatorApplication,
  type SamplePost,
  type WrittenSample,
} from '../creator-application'
import '../creator-application.css'

const search = ref({ city: '', q: '' })
const applicantId = user.value?.id
let active = true
const accountName = ref(user.value?.username ?? '')
const displayName = ref(''),
  bio = ref(''),
  agree = ref(false)
const application = ref<CreatorApplication | null>(null)
const source = ref<CreatorApplication['sampleType'] | null>(null)
const draft = ref<WrittenSample>({ title: '', body: '' })
const selectedPost = ref<Omit<SamplePost, 'createdAt'> | null>(null)
const dialog = ref<'writer' | 'picker' | null>(null)
const loading = ref(true),
  ready = ref(false),
  sending = ref(false),
  error = ref('')
const signature = computed(() => displayName.value.trim() || '待填写署名')
const chosen = computed(() => (source.value === 'DRAFT' ? draft.value : selectedPost.value))
const chosenTitle = computed(
  () => chosen.value?.title || (source.value === 'DRAFT' ? '纯文字样稿' : '无标题普通帖'),
)
const locked = computed(
  () =>
    !ready.value ||
    loading.value ||
    sending.value ||
    application.value?.status === 'PENDING' ||
    application.value?.status === 'APPROVED',
)
const canSubmit = computed(
  () =>
    !locked.value &&
    displayName.value.trim() &&
    agree.value &&
    (source.value === 'DRAFT' ? draft.value.body.trim() : selectedPost.value?.id),
)
let lastRequest: { signature: string; id: string } | undefined

function currentApplicant() {
  return (
    active && applicantId != null && storedTokens()?.user.id === applicantId && user.value?.id === applicantId
  )
}

function restore(record: CreatorApplication) {
  application.value = record
  displayName.value = record.displayName
  bio.value = record.bio ?? ''
  agree.value = record.status !== 'REJECTED' && record.agreeRules
  source.value = record.sampleType
  draft.value = { title: record.draftTitle ?? '', body: record.draftBody ?? '' }
  selectedPost.value =
    record.sampleType === 'POST' && record.postId != null
      ? {
          id: record.postId,
          title: record.sampleTitle,
          body: record.sampleBody,
          photoFileIds: record.photoFileIds,
        }
      : null
}

async function load() {
  if (!currentApplicant()) {
    loading.value = false
    error.value = '请先登录后查看创作者申请。'
    return
  }
  loading.value = true
  error.value = ''
  try {
    const [profile, latest] = await Promise.all([
      request<{ displayName: string; bio: string }>('/api/profile'),
      request<CreatorApplication | null>('/api/me/creator-enrollment'),
    ])
    if (!currentApplicant()) return
    accountName.value = profile.displayName.trim() || user.value?.username || ''
    if (latest) restore(latest)
    else {
      displayName.value = accountName.value
      bio.value = profile.bio || ''
    }
    ready.value = true
    if (latest?.status === 'APPROVED') await loadMe()
  } catch (e) {
    if (currentApplicant()) error.value = (e as Error).message
  } finally {
    loading.value = false
  }
}

function saveDraft(value: WrittenSample) {
  draft.value = value
  source.value = 'DRAFT'
}
function selectPost(value: SamplePost) {
  selectedPost.value = value
  source.value = 'POST'
}
async function submit() {
  if (!canSubmit.value || !currentApplicant()) return
  const fields = {
    displayName: displayName.value.trim(),
    bio: bio.value.trim(),
    agreeRules: agree.value,
    sampleType: source.value,
    draftTitle: draft.value.title,
    draftBody: draft.value.body,
    postId: source.value === 'POST' ? selectedPost.value!.id : null,
  }
  const key = JSON.stringify(fields)
  if (lastRequest?.signature !== key) lastRequest = { signature: key, id: crypto.randomUUID() }
  sending.value = true
  error.value = ''
  try {
    const saved = await post<CreatorApplication>('/api/me/creator-enrollment', {
      ...fields,
      requestId: lastRequest.id,
    })
    if (!currentApplicant()) return
    restore(saved)
    lastRequest = undefined
    if (saved.status === 'APPROVED') await loadMe()
  } catch (e) {
    if (currentApplicant()) error.value = (e as Error).message
  } finally {
    sending.value = false
  }
}
onMounted(load)
onBeforeUnmount(() => {
  active = false
})
</script>

<template>
  <section class="creator-apply" aria-labelledby="creator-application-title">
    <div class="ca-inside">
      <header class="ca-mast">
        <nav class="ca-crumb" aria-label="面包屑">
          <span>更多</span><OutlineIcon name="next" :size="12" /><span aria-current="page">创作者申请</span>
        </nav>
        <DiscoverySearch v-model="search" compact />
      </header>
      <div class="c-enrollment">
        <header class="c-page-title">
          <h1 id="creator-application-title">申请成为创作者</h1>
          <p>提交一份自己的租房笔记，审核通过后即可申请房源推广合作。</p>
        </header>
        <p v-if="loading" class="ca-notice" role="status">正在读取申请资料…</p>
        <div v-if="error" class="ca-notice ca-error" role="alert">
          {{ error }}
          <RouterLink v-if="!user" class="text-button" to="/login?redirect=/creator-application"
            >登录</RouterLink
          >
          <button v-else-if="!ready" class="text-button" type="button" @click="load">重试</button>
        </div>
        <div
          v-if="application"
          class="ca-status"
          :class="{ 'ca-returned': application.status === 'REJECTED' }"
          role="status"
        >
          <OutlineIcon
            :name="
              application.status === 'PENDING'
                ? 'clock'
                : application.status === 'REJECTED'
                  ? 'info'
                  : 'check'
            "
            :size="19"
          />
          <div v-if="application.status === 'PENDING'">
            <strong>申请已提交，待审核</strong>
            <p>审核结果将在此处显示。</p>
          </div>
          <div v-else-if="application.status === 'REJECTED'">
            <strong>申请已退回</strong>
            <p>退回原因：{{ application.reviewReason }}</p>
          </div>
          <div v-else>
            <strong>审核已通过</strong>
            <p>已开通创作者身份，可前往工作台申请房源推广合作。</p>
          </div>
          <button
            v-if="application.status === 'PENDING'"
            type="button"
            class="text-button"
            :disabled="loading"
            @click="load"
          >
            刷新状态
          </button>
          <RouterLink v-if="application.status === 'APPROVED'" to="/creator" class="text-button"
            >进入创作者工作台</RouterLink
          >
        </div>
        <div class="c-columns">
          <form
            class="c-application"
            aria-label="创作者申请资料"
            :aria-busy="sending || loading"
            @submit.prevent="submit"
          >
            <div class="c-field">
              <label for="c-signature">展示名称<span class="c-required" aria-hidden="true">必填</span></label>
              <input
                id="c-signature"
                v-model="displayName"
                name="displayName"
                required
                maxlength="40"
                :disabled="locked"
                autocomplete="nickname"
                aria-describedby="signature-hint"
              />
              <p id="signature-hint" class="c-hint">默认使用账号昵称，可改为你的创作署名。</p>
            </div>
            <div class="c-field">
              <label for="c-bio">个人简介<span class="c-optional" aria-hidden="true">选填</span></label>
              <textarea
                id="c-bio"
                v-model="bio"
                name="bio"
                rows="2"
                maxlength="500"
                :disabled="locked"
              ></textarea>
            </div>
            <fieldset class="c-origin" :disabled="locked">
              <legend>原创样稿<span class="c-required">必填</span></legend>
              <div class="source-actions">
                <button
                  type="button"
                  class="source-action"
                  :class="{ 'active-source': source === 'DRAFT' }"
                  aria-label="现场写样稿"
                  aria-haspopup="dialog"
                  @click="dialog = 'writer'"
                >
                  <OutlineIcon name="pencil" :size="20" /><span
                    ><strong>现场写样稿</strong><small>撰写或修改纯文字样稿</small></span
                  >
                </button>
                <button
                  type="button"
                  class="source-action"
                  :class="{ 'active-source': source === 'POST' }"
                  aria-label="选择我的普通帖"
                  aria-haspopup="dialog"
                  @click="dialog = 'picker'"
                >
                  <OutlineIcon name="book" :size="20" /><span
                    ><strong>选择我的普通帖</strong><small>从本人已发布的帖子中选一篇</small></span
                  >
                </button>
              </div>
              <div class="current-sample" aria-live="polite">
                <span>当前样稿</span><strong>{{ chosen ? chosenTitle : '尚未选择样稿' }}</strong>
              </div>
            </fieldset>
            <fieldset class="c-terms" :disabled="locked">
              <legend>推广规则<span class="c-required">必填</span></legend>
              <label
                ><input v-model="agree" type="checkbox" required aria-label="同意推广规则" /><span
                  >我确认只推广已授权房源，不代收租金，不向租客收取带看费。奖励按核查结果独立结算。</span
                ></label
              >
            </fieldset>
            <div v-if="!application || application.status === 'REJECTED'" class="c-submit">
              <button type="submit" :disabled="!canSubmit">
                {{ sending ? '正在提交…' : application ? '重新提交申请' : '提交申请' }}
              </button>
            </div>
          </form>
          <div class="c-preview-column">
            <section class="c-manuscript" aria-label="审核稿件预览">
              <div class="c-proof-top">
                <h2><OutlineIcon name="book" :size="20" />样稿预览</h2>
                <span v-if="source === 'POST'">已发布普通帖</span
                ><span v-else><OutlineIcon name="lock" :size="14" />仅供审核</span>
              </div>
              <div class="c-proof-tray">
                <article v-if="chosen" class="c-paper">
                  <h3 v-if="chosen.title">{{ chosen.title }}</h3>
                  <div class="c-signature">
                    <span class="c-author-monogram" aria-hidden="true">{{ Array.from(signature)[0] }}</span
                    ><strong>{{ signature }}</strong
                    ><span>{{ source === 'DRAFT' ? '现场撰写' : '选自本人普通帖' }}</span>
                  </div>
                  <img
                    v-if="source === 'POST' && selectedPost?.photoFileIds[0]"
                    class="ca-cover"
                    :src="`/api/files/${selectedPost.photoFileIds[0]}/content`"
                    :alt="chosenTitle + '封面'"
                  />
                  <div class="c-text">
                    <p v-for="(paragraph, index) in sampleParagraphs(chosen.body)" :key="index">
                      {{ paragraph }}
                    </p>
                  </div>
                </article>
                <article v-else class="c-paper ca-empty">
                  <OutlineIcon name="book" :size="32" />
                  <h3>尚未选择样稿</h3>
                  <p>现场写一份样稿，或选择一篇已发布的普通帖，即可在这里预览。</p>
                </article>
              </div>
            </section>
            <aside class="c-after">
              <OutlineIcon name="clock" :size="18" />
              <div>
                <h2>提交之后</h2>
                <p>平台审核通过后开通创作者身份。若被退回，可按审核意见修改原稿再提交。</p>
              </div>
            </aside>
          </div>
        </div>
      </div>
    </div>
    <CreatorSampleWriter
      v-if="dialog === 'writer'"
      :draft="draft"
      :signature="signature"
      @save="saveDraft"
      @close="dialog = null"
    />
    <CreatorSamplePicker
      v-if="dialog === 'picker'"
      :account-name="accountName"
      :saved-post-id="selectedPost?.id ?? null"
      @use="selectPost"
      @close="dialog = null"
      @write="dialog = 'writer'"
    />
  </section>
</template>
