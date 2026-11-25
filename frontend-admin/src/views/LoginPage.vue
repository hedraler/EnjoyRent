<script setup lang="ts">
import { ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { post, saveTokens, loadMe, hasRole } from '../api'
import type { Tokens } from '../types'
const route = useRoute(),
  router = useRouter(),
  username = ref(''),
  password = ref(''),
  error = ref(route.query.denied ? '此账号没有管理端权限' : ''),
  busy = ref(false)
async function login() {
  busy.value = true
  error.value = ''
  try {
    const tokens = await post<Tokens>(
      '/api/auth/login',
      { username: username.value, password: password.value },
      false,
    )
    if (!tokens.user.roles.includes('ADMIN')) throw new Error('此账号没有管理端权限')
    saveTokens(tokens)
    await loadMe()
    if (!hasRole('ADMIN')) {
      saveTokens(null)
      throw new Error('此账号没有管理端权限')
    }
    const redirect =
      typeof route.query.redirect === 'string' &&
      route.query.redirect.startsWith('/') &&
      !route.query.redirect.startsWith('//')
        ? route.query.redirect
        : '/admin'
    await router.push(redirect)
  } catch (e) {
    error.value = (e as Error).message
  } finally {
    password.value = ''
    busy.value = false
  }
}
</script>
<template>
  <section class="admin-login panel">
    <h1>享租客管理端登录</h1>
    <p class="muted">使用已获授权的平台工作账号登录。</p>
    <p v-if="error" role="alert" class="alert">{{ error }}</p>
    <form class="form-stack" @submit.prevent="login">
      <label>用户名<input v-model="username" required autocomplete="username" /></label
      ><label>密码<input v-model="password" type="password" required autocomplete="current-password" /></label
      ><button :disabled="busy">登录管理端</button>
    </form>
  </section>
</template>
