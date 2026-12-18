<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, shallowRef } from 'vue'
import { put, request, storedTokens, user } from '../api'
import type { FileInfo } from '../types'
import { joinedMonth, membershipLabel, type MyProfile } from '../personal-profile'
import OutlineIcon from '../components/OutlineIcon.vue'
import UserAvatar from '../components/UserAvatar.vue'
import PublicProfileCard from '../components/PublicProfileCard.vue'
import '../personal-profile.css'

const saved = shallowRef<MyProfile | null>(null)
const draft = reactive({ displayName: '', bio: '', email: '', contact: '' })
const picked = shallowRef<File | null>(null)
const localPreview = ref(''),
  uploadedId = ref<number | null>(null)
const loading = ref(true),
  saving = ref(false),
  decoding = ref(false)
const error = ref(''),
  success = ref(false)
const picker = ref<HTMLInputElement>(),
  dialog = ref<HTMLDialogElement>(),
  visitorButton = ref<HTMLButtonElement>()
const lifetime = new AbortController()
let selection = 0
const values = () => ({
  displayName: draft.displayName.trim(),
  bio: draft.bio.trim(),
  email: draft.email.trim(),
  contact: draft.contact.trim(),
})
const dirty = computed(() => {
  const current = saved.value,
    v = values()
  return (
    !!current &&
    (!!picked.value ||
      v.displayName !== current.displayName ||
      v.bio !== current.bio ||
      v.email !== (current.email ?? '') ||
      v.contact !== (current.contact ?? ''))
  )
})
const publicCard = computed(
  () =>
    saved.value && {
      userId: saved.value.userId,
      username: saved.value.username,
      displayName: draft.displayName,
      bio: draft.bio,
      avatarFileId: saved.value.avatarFileId,
      localPreview: localPreview.value,
      membershipYears: saved.value.membershipYears,
    },
)
const count = (value: string) => Array.from(value).length
function changed() {
  success.value = false
  error.value = ''
}
function limited(event: Event, field: 'displayName' | 'bio' | 'contact', max: number) {
  if ((event as InputEvent).isComposing) return
  const el = event.target as HTMLInputElement | HTMLTextAreaElement
  const chars = Array.from(el.value)
  if (chars.length > max) el.value = chars.slice(0, max).join('')
  draft[field] = el.value
  changed()
}
function apply(profile: MyProfile) {
  saved.value = profile
  Object.assign(draft, {
    displayName: profile.displayName,
    bio: profile.bio,
    email: profile.email ?? '',
    contact: profile.contact ?? '',
  })
}
async function load() {
  error.value = ''
  loading.value = true
  try {
    const current = await request<MyProfile>('/api/profile', { signal: lifetime.signal })
    if (!lifetime.signal.aborted && current.userId === user.value?.id && typeof current.joinedOn === 'string')
      apply(current)
    else if (!lifetime.signal.aborted) throw new Error('账号资料未能完整读取，请重新加载。')
  } catch (e) {
    if (!lifetime.signal.aborted) error.value = (e as Error).message
  } finally {
    loading.value = false
  }
}
function releasePhoto() {
  if (localPreview.value) URL.revokeObjectURL(localPreview.value)
  localPreview.value = ''
  picked.value = null
  uploadedId.value = null
}
async function selectPhoto(event: Event) {
  const input = event.target as HTMLInputElement,
    file = input.files?.[0]
  input.value = ''
  if (!file || saving.value) return
  const seq = ++selection
  decoding.value = true
  changed()
  let url = ''
  try {
    if (!/\.(jpe?g|png)$/i.test(file.name) || !['image/png', 'image/jpeg', ''].includes(file.type))
      throw new Error('请选择 JPG 或 PNG 头像。')
    if (file.size === 0 || file.size > 5 * 1024 * 1024) throw new Error('头像须为不超过 5 MiB 的非空图片。')
    url = URL.createObjectURL(file)
    const image = new Image()
    image.src = url
    await image.decode().catch(() => {
      throw new Error('这张图片无法打开，请重新选择。')
    })
    if (seq !== selection || lifetime.signal.aborted) return
    releasePhoto()
    picked.value = file
    localPreview.value = url
    url = ''
  } catch (e) {
    if (seq === selection) error.value = (e as Error).message
  } finally {
    if (url) URL.revokeObjectURL(url)
    if (seq === selection) decoding.value = false
  }
}
async function save() {
  const account = saved.value?.userId
  const stillEditing = () => !lifetime.signal.aborted && storedTokens()?.user.id === account
  if (
    !account ||
    !stillEditing() ||
    !dirty.value ||
    !draft.displayName.trim() ||
    saving.value ||
    decoding.value
  )
    return
  saving.value = true
  changed()
  try {
    if (picked.value && !uploadedId.value) {
      const body = new FormData()
      body.set('file', picked.value)
      body.set('purpose', 'PUBLIC_IMAGE')
      const file = await request<FileInfo>('/api/files', { method: 'POST', body, signal: lifetime.signal })
      if (!stillEditing()) return
      uploadedId.value = file.id
    }
    const result = await put<MyProfile>('/api/profile', {
      ...values(),
      avatarFileId: uploadedId.value ?? saved.value!.avatarFileId,
    })
    if (!stillEditing() || result.userId !== account) return
    apply(result)
    await nextTick()
    releasePhoto()
    success.value = true
  } catch (e) {
    if (stillEditing()) error.value = (e as Error).message
  } finally {
    saving.value = false
  }
}
function backdrop(event: MouseEvent) {
  if (event.target !== dialog.value || !dialog.value) return
  const b = dialog.value.getBoundingClientRect()
  if (event.clientX < b.left || event.clientX > b.right || event.clientY < b.top || event.clientY > b.bottom)
    dialog.value.close()
}
onMounted(load)
onBeforeUnmount(() => {
  lifetime.abort()
  selection++
  releasePhoto()
})
</script>

<template>
  <div class="profile-editor">
    <header class="pe-bar">
      <nav aria-label="当前位置"><span>更多</span><OutlineIcon name="next" :size="14" /><b>个人资料</b></nav>
      <button ref="visitorButton" type="button" :disabled="!saved" @click="dialog?.showModal()">
        查看访客视角<OutlineIcon class="diagonal-arrow" name="arrow" :size="17" />
      </button>
    </header>
    <section class="pe-screen" aria-labelledby="profile-title">
      <h1 id="profile-title">个人资料</h1>
      <p class="pe-lead">编辑你的公开名片和私人联系信息。</p>
      <p v-if="loading" role="status">正在读取个人资料…</p>
      <p v-else-if="!saved" class="alert" role="alert">
        {{ error }} <button type="button" class="text-button" @click="load">重新加载</button>
      </p>
      <div v-if="saved && publicCard" class="pe-grid">
        <form class="pe-form" @submit.prevent="save">
          <section class="pe-public" aria-labelledby="pe-public-title">
            <header class="pe-head">
              <h2 id="pe-public-title">公开资料</h2>
              <span><OutlineIcon name="globe" :size="15" />主页可见</span>
            </header>
            <div class="pe-identity">
              <div>
                <span class="pe-label">头像</span>
                <div class="pe-avatar-row">
                  <UserAvatar
                    class="pe-avatar"
                    :user-id="saved.userId"
                    :name="saved.username"
                    :photo-file-id="saved.avatarFileId"
                    :local-preview="localPreview"
                    :linked="false"
                  />
                  <button type="button" class="pe-photo-button" :disabled="saving" @click="picker?.click()">
                    <OutlineIcon name="image" :size="15" />更换头像
                  </button>
                  <input
                    ref="picker"
                    type="file"
                    hidden
                    accept=".png,.jpg,.jpeg,image/png,image/jpeg"
                    aria-label="选择头像文件"
                    :disabled="saving"
                    @change="selectPhoto"
                  />
                </div>
              </div>
              <div>
                <div class="pe-fieldhead">
                  <label for="profile-display-name"
                    >展示名称<span aria-hidden="true" class="pe-required"> *</span></label
                  ><small id="pe-name-count">{{ count(draft.displayName) }} / 40</small>
                </div>
                <div class="pe-name-row">
                  <input
                    id="profile-display-name"
                    aria-label="展示名称"
                    :value="draft.displayName"
                    required
                    maxlength="80"
                    :disabled="saving"
                    aria-describedby="pe-name-count"
                    @input="limited($event, 'displayName', 40)"
                    @compositionend="limited($event, 'displayName', 40)"
                  />
                </div>
              </div>
            </div>
            <div class="pe-fieldhead">
              <label for="profile-bio">个人简介</label><span class="pe-optional">选填</span>
            </div>
            <div class="pe-textarea">
              <textarea
                id="profile-bio"
                :value="draft.bio"
                maxlength="1000"
                :disabled="saving"
                aria-describedby="pe-bio-count"
                @input="limited($event, 'bio', 500)"
                @compositionend="limited($event, 'bio', 500)"
              /><small id="pe-bio-count">{{ count(draft.bio) }} / 500</small>
            </div>
          </section>
          <section class="pe-private" aria-labelledby="pe-private-title">
            <header class="pe-head">
              <h2 id="pe-private-title">联系信息</h2>
              <span class="pe-private-tag"><OutlineIcon name="lock" :size="14" />仅自己可见</span>
            </header>
            <div class="pe-contact-grid">
              <div>
                <label for="profile-email">邮箱</label
                ><input
                  id="profile-email"
                  v-model="draft.email"
                  type="email"
                  maxlength="254"
                  autocomplete="email"
                  spellcheck="false"
                  placeholder="输入邮箱地址"
                  :disabled="saving"
                  @input="changed"
                />
              </div>
              <div>
                <label for="profile-contact">联系方式</label
                ><input
                  id="profile-contact"
                  :value="draft.contact"
                  maxlength="200"
                  placeholder="手机号或微信号"
                  aria-describedby="pe-contact-note"
                  :disabled="saving"
                  @input="limited($event, 'contact', 100)"
                  @compositionend="limited($event, 'contact', 100)"
                />
                <p id="pe-contact-note">可填写手机号或微信号。</p>
              </div>
            </div>
          </section>
          <footer class="pe-actions">
            <span v-if="error" class="pe-error" role="alert">{{ error }}</span>
            <span v-else role="status" class="pe-state" :class="{ dirty }">{{
              saving
                ? '正在保存…'
                : decoding
                  ? '正在读取头像…'
                  : dirty
                    ? '有未保存的修改'
                    : success
                      ? '个人资料已保存'
                      : '没有待保存的修改'
            }}</span>
            <button class="pe-save" :disabled="saving || decoding || !dirty || !draft.displayName.trim()">
              保存修改
            </button>
          </footer>
        </form>
        <aside class="pe-aside">
          <PublicProfileCard v-bind="publicCard" />
          <section class="pe-account" aria-labelledby="pe-account-title">
            <header>
              <h2 id="pe-account-title">账号信息</h2>
              <span><OutlineIcon name="lock" :size="14" />只读</span>
            </header>
            <dl>
              <div>
                <dt>登录名</dt>
                <dd>{{ saved.username }}</dd>
              </div>
              <div>
                <dt>享租客号</dt>
                <dd>{{ saved.userId }}</dd>
              </div>
              <div>
                <dt>使用年限</dt>
                <dd>{{ membershipLabel(saved.membershipYears) }}</dd>
              </div>
            </dl>
            <p>
              <OutlineIcon name="calendar" :size="15" />自
              {{ joinedMonth(saved.joinedOn) }}加入，按注册周年计算。
            </p>
          </section>
        </aside>
      </div>
    </section>
    <dialog
      ref="dialog"
      class="pe-dialog"
      aria-labelledby="pe-dialog-title"
      @click="backdrop"
      @close="visitorButton?.focus()"
    >
      <header>
        <h2 id="pe-dialog-title">访客视角</h2>
        <button type="button" aria-label="关闭预览" @click="dialog?.close()">
          <OutlineIcon name="close" :size="19" />
        </button>
      </header>
      <PublicProfileCard v-if="publicCard" v-bind="publicCard" visitor />
      <p><OutlineIcon name="lock" :size="14" />访客看不到你的邮箱和联系方式。</p>
    </dialog>
  </div>
</template>
