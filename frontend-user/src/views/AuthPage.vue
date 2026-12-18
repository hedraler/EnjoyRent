<script setup lang="ts">
import { ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { post, saveTokens } from '../api'
import type { Tokens } from '../types'
const route = useRoute(),
  router = useRouter()
const registering = ref(false),
  username = ref(''),
  password = ref(''),
  busy = ref(false),
  error = ref(''),
  message = ref('')
function switchMode(value: boolean) {
  if (busy.value) return
  registering.value = value
  error.value = ''
  message.value = ''
  password.value = ''
}
async function submit() {
  if (busy.value) return
  busy.value = true
  error.value = ''
  message.value = ''
  try {
    if (registering.value) {
      await post('/api/auth/register', { username: username.value, password: password.value }, false)
      registering.value = false
      password.value = ''
      message.value = '注册成功，请使用新账号登录。'
    } else {
      const tokens = await post<Tokens>(
        '/api/auth/login',
        { username: username.value, password: password.value },
        false,
      )
      saveTokens(tokens)
      password.value = ''
      const redirect =
        typeof route.query.redirect === 'string' &&
        route.query.redirect.startsWith('/') &&
        !route.query.redirect.startsWith('//') &&
        !route.query.redirect.includes('\\')
          ? route.query.redirect
          : '/'
      await router.replace(redirect)
    }
  } catch (e) {
    error.value = (e as Error).message
  } finally {
    busy.value = false
  }
}
</script>
<template>
  <section class="container account-entry">
    <div class="account-entry-inner">
      <div class="account-context">
        <h1>找房和看房，在这里接着办。</h1>
        <p>登录后可以联系房东、预约看房，也可以查看自己的预约和处理进度。</p>
        <dl class="account-benefits">
          <div>
            <svg viewBox="0 0 32 32" aria-hidden="true">
              <path d="m5 15 11-9 11 9M8 13v13h16V13M13 26v-8h6v8" />
            </svg>
            <div>
              <dt>直接联系房东</dt>
              <dd>从房源详情发起留言，集中查看回复。</dd>
            </div>
          </div>
          <div>
            <svg viewBox="0 0 32 32" aria-hidden="true">
              <rect x="6" y="8" width="20" height="19" rx="2" />
              <path d="M11 5v6m10-6v6M6 14h20m-15 6 3 3 7-7" />
            </svg>
            <div>
              <dt>管理看房预约</dt>
              <dd>确认时间，查看预约与后续成交进度。</dd>
            </div>
          </div>
          <div>
            <svg viewBox="0 0 32 32" aria-hidden="true">
              <path d="m16 4 10 4v8c0 5-6 9-10 11C12 25 6 21 6 16V8l10-4Z" />
              <path d="m11 15 3 3 7-7" />
            </svg>
            <div>
              <dt>房东认证与发布</dt>
              <dd>身份和首套住房审核通过后，即可发布房源。</dd>
            </div>
          </div>
        </dl>
        <RouterLink to="/find" class="text-link">先浏览房源</RouterLink>
      </div>
      <div class="account-box">
        <div class="auth-tabs">
          <button class="text-button" :disabled="busy" :aria-pressed="!registering" :class="{ selected: !registering }" @click="switchMode(false)">
            账号登录</button
          ><button class="text-button" :disabled="busy" :aria-pressed="registering" :class="{ selected: registering }" @click="switchMode(true)">
            注册账号
          </button>
        </div>
        <h2>{{ registering ? '创建享租客账号' : '登录享租客' }}</h2>
        <p class="muted">
          {{ registering ? '填写用户名与密码，注册后即可登录。' : '使用你的用户名和密码继续。' }}
        </p>
        <form @submit.prevent="submit">
          <label
            >用户名<input
              v-model.trim="username"
              :readonly="busy"
              required
              minlength="4"
              maxlength="32"
              pattern="[a-zA-Z0-9_]+"
              autocomplete="username"
              placeholder="4–32位字母、数字或下划线" /></label
          ><label
            >密码<input
              v-model="password"
              :readonly="busy"
              type="password"
              required
              :minlength="registering ? 8 : 1"
              maxlength="64"
              :autocomplete="registering ? 'new-password' : 'current-password'"
              placeholder="请输入密码"
          /></label>
          <p v-if="error" role="alert" class="error">{{ error }}</p>
          <p v-if="message" role="status" class="success">{{ message }}</p>
          <button class="full" :disabled="busy">
            {{ busy ? '正在处理…' : registering ? '创建账号' : '登录' }}
          </button>
        </form>
        <p class="account-note">浏览公开房源无需登录。</p>
      </div>
    </div>
  </section>
</template>
