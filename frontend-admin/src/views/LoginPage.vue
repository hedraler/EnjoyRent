<script setup lang="ts">
import { ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { post, saveTokens, loadMe, hasRole, storedTokens } from '../api'
import type { Tokens } from '../types'
import OutlineIcon from '../components/OutlineIcon.vue'
const route = useRoute()
const router = useRouter()
const username = ref('')
const password = ref('')
const error = ref(route.query.denied ? '此账号没有管理端权限' : '')
const busy = ref(false)
async function login() {
  if (busy.value) return
  busy.value = true
  error.value = ''
  let issued: Tokens | undefined
  try {
    issued = await post<Tokens>(
      '/api/auth/login',
      { username: username.value.trim(), password: password.value },
      false,
    )
    if (!issued.user.roles.includes('ADMIN')) throw new Error('此账号没有管理端权限')
    saveTokens(issued)
    await loadMe()
    if (!hasRole('ADMIN')) throw new Error('此账号没有管理端权限')
    const target = route.query.redirect
    const redirect =
      typeof target === 'string' &&
      /^\/[a-z]+(?:\?|$)/.test(target) &&
      target.split('?')[0] !== '/login' &&
      !target.includes('\\')
        ? target
        : '/overview'
    await router.replace(redirect)
  } catch (e) {
    if (issued) {
      if (storedTokens()?.refreshToken === issued.refreshToken) saveTokens(null)
      await post('/api/auth/logout', { refreshToken: issued.refreshToken }, false).catch(() => {})
    }
    error.value = (e as Error).message
  } finally {
    password.value = ''
    busy.value = false
  }
}
</script>
<template>
  <section class="login-screen">
    <div class="login-workspace">
      <div class="login-window" aria-hidden="true">
        <div class="brand">
          <span class="brand-mark"><OutlineIcon name="building" /></span>享租客
        </div>
        <svg viewBox="0 0 440 400" fill="none" focusable="false">
          <defs>
            <pattern id="windows" width="54" height="45" patternUnits="userSpaceOnUse">
              <path d="M10 12h28v21H10zM24 12v21M6 37h36" stroke="currentColor" />
            </pattern>
          </defs>
          <path d="M-30 190 88 122l116 68v234H-30Z" fill="#175851" stroke="currentColor" />
          <path d="M-20 197h218v201H-20Z" fill="url(#windows)" />
          <path d="M134 440V85l177-51v404Z" fill="#134942" stroke="currentColor" stroke-width="1.5" />
          <path d="M311 34l105 62v347H311Z" fill="#103f3c" stroke="currentColor" />
          <path d="M144 108h160v288H144Z" fill="url(#windows)" />
          <path d="M172 147h28v21h-28zm54 90h28v21h-28zm54 45h24v21h-24zM64 237h28v21H64z" fill="#f4cd89" />
          <path d="M173 174h26m-13-26v20m54 70v20M332 80v336m31-318v318m30-300v300" stroke="currentColor" />
          <path d="M97 408v-88l160-31 86 30v89Z" fill="#0f3734" stroke="currentColor" />
          <path
            d="M97 339l159-29 87 28m-86-49v120m-108-2v-56l58-10v66m-29-61v61m102-54 38 8v49h-38Z"
            stroke="currentColor"
          />
          <path
            d="M33 410v-65m-18-25c1-45 35-46 36 0 0 41-37 45-36 0Z"
            fill="#28736a"
            stroke="currentColor"
          />
        </svg>
      </div>
      <div class="admin-login">
        <h1>享租客管理端登录</h1>
        <p class="muted">请使用已获授权的管理员账号。</p>
        <p v-if="error" role="alert" class="alert">{{ error }}</p>
        <form class="form-stack" @submit.prevent="login">
          <label>用户名<input v-model="username" required maxlength="32" autocomplete="username" /></label>
          <label
            >密码<input v-model="password" type="password" required autocomplete="current-password"
          /></label>
          <button :disabled="busy">{{ busy ? '正在验证…' : '登录管理端' }}</button>
        </form>
      </div>
    </div>
  </section>
</template>
