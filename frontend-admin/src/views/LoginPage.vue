<script setup lang="ts">
import { ref, nextTick } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { post, saveTokens, storedTokens } from '../api'
import type { Tokens } from '../types'
import OutlineIcon from '../components/OutlineIcon.vue'
const route = useRoute()
const router = useRouter()
const username = ref('')
const password = ref('')
const error = ref(route.query.denied ? '此账号没有管理端权限' : '')
const busy = ref(false)
const alert = ref<HTMLElement>()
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
    // 由目标页路由守卫统一复核，不在登录成功后重复发起身份查询。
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
    await nextTick()
    alert.value?.focus()
  } finally {
    password.value = ''
    busy.value = false
  }
}
</script>
<template>
  <section class="login-screen">
      <div class="admin-login">
        <span class="brand-mark" aria-hidden="true"><OutlineIcon name="building" /></span>
        <h1>享租客管理端登录</h1>
        <p class="muted">请使用已获授权的管理员账号。</p>
        <p v-if="error" ref="alert" tabindex="-1" role="alert" class="alert">{{ error }}</p>
        <form class="form-stack" @submit.prevent="login">
          <label>用户名<input v-model="username" required maxlength="32" autocomplete="username" /></label>
          <label
            >密码<input v-model="password" type="password" required autocomplete="current-password"
          /></label>
          <button :disabled="busy">{{ busy ? '正在验证…' : '登录管理端' }}</button>
        </form>
      </div>
  </section>
</template>

<style scoped>
.login-screen {
  min-height: 100vh;
  min-height: 100dvh;
  grid-template-columns: minmax(0, 1fr);
  padding: clamp(16px, 4vh, 40px) 16px;
}
.login-screen .admin-login {
  width: min(100%, 432px);
  border: 1px solid #dbe7e2;
  padding: clamp(24px, 5vw, 38px);
  background: white;
  border-radius: 20px;
  box-shadow: 0 24px 65px -34px rgb(10 65 55 / 24%);
}
.admin-login .brand-mark { margin-bottom: 24px; }
.admin-login .form-stack { gap: 18px; margin-top: 24px; }
.admin-login input { font-size: 16px; min-height: 46px; }
.admin-login :focus-visible { outline: 3px solid #15736b; outline-offset: 3px; }
</style>
