<script setup lang="ts">
import { ref, onBeforeUnmount, watch, nextTick } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { post, saveTokens } from '../api'
import type { Tokens } from '../types'
import ThemeSwitch from '../components/ThemeSwitch.vue'
const route = useRoute(),
  router = useRouter()
const registering = ref(false),
  username = ref(''),
  password = ref(''),
  busy = ref(false),
  error = ref(''),
  message = ref('')
const email = ref('')
const code = ref('')
const batchId = ref('')
const sending = ref(false)
const wait = ref(0)
const emailInput = ref<HTMLInputElement>()
const codeInput = ref<HTMLInputElement>()
const alert = ref<HTMLElement>()
const resend = new Map<string, number>()
function updateWait() {
  wait.value = Math.max(0, Math.ceil(((resend.get(email.value.toLowerCase()) ?? 0) - Date.now()) / 1000))
}
const clock = window.setInterval(updateWait, 500)
onBeforeUnmount(() => window.clearInterval(clock))
watch(email, () => {
  batchId.value = code.value = message.value = ''
  updateWait()
})
watch(error, async (value) => {
  if (value) {
    await nextTick()
    alert.value?.focus()
  }
})
async function sendCode() {
  if (sending.value || wait.value || busy.value || !emailInput.value?.reportValidity()) return
  sending.value = true
  message.value = error.value = ''
  try {
    const info = await post<{ batchId: string; resendIn: number }>(
      '/api/auth/register/email-code', { email: email.value }, false,
    )
    batchId.value = info.batchId
    resend.set(email.value.toLowerCase(), Date.now() + info.resendIn * 1000)
    updateWait()
    code.value = ''
    message.value = '验证码已发送，5 分钟内有效。'
    codeInput.value?.focus()
  } catch (e) {
    error.value = (e as Error).message
  } finally {
    sending.value = false
  }
}
function switchMode(value: boolean) {
  if (busy.value || sending.value) return
  registering.value = value
  error.value = ''
  message.value = ''
  password.value = ''
}
async function submit() {
  if (busy.value || sending.value) return
  busy.value = true
  error.value = ''
  message.value = ''
  try {
    if (registering.value) {
      if (!batchId.value) throw new Error('请先获取邮箱验证码。')
      await post('/api/auth/register', {
        username: username.value, password: password.value, email: email.value,
        code: code.value, batchId: batchId.value,
      }, false)
      email.value = code.value = batchId.value = ''
      await nextTick()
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
        !/^\/login(?:[/?#]|$)/.test(route.query.redirect) &&
        !/[\u0000-\u001F\u007f]/.test(route.query.redirect) &&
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
  <section class="entry-frame">
    <div class="account-box">
        <div class="entry-tools">
          <RouterLink class="entry-logo" to="/" aria-label="享租客首页">
          <svg width="32" height="32" viewBox="0 0 32 32" aria-hidden="true">
            <rect width="32" height="32" rx="10" fill="currentColor"/>
            <path d="M6 15 16 7l10 8M9 14v10h5v-6h4v6h5V14" stroke="white" fill="none" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"/>
          </svg>享租客
          </RouterLink>
          <ThemeSwitch />
        </div>
        <div class="auth-tabs">
          <button class="text-button" :disabled="busy || sending" :aria-pressed="!registering" :class="{ selected: !registering }" @click="switchMode(false)">
            账号登录</button
          ><button class="text-button" :disabled="busy || sending" :aria-pressed="registering" :class="{ selected: registering }" @click="switchMode(true)">
            注册账号
          </button>
        </div>
        <h2>{{ registering ? '创建享租客账号' : '登录享租客' }}</h2>
        <p class="muted">
          {{ registering ? '请使用邮箱接收注册验证码。' : '使用你的用户名和密码继续。' }}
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
               :placeholder="registering ? '8–64 位可见字符，不含空格' : '请输入密码'"
          /></label>
          <template v-if="registering">
            <label>邮箱
              <input ref="emailInput" v-model.trim="email" type="email" required maxlength="254"
                :readonly="busy || sending" placeholder="请输入邮箱地址" autocomplete="email" />
            </label>
            <div class="code-row">
              <label>邮箱验证码
                <input ref="codeInput" v-model.trim="code" :readonly="busy" required inputmode="numeric"
                  pattern="[0-9]{6}" maxlength="6" placeholder="6 位数字" autocomplete="one-time-code" />
              </label>
              <button type="button" class="secondary" :disabled="sending || busy || wait > 0" @click="sendCode">
                {{ sending ? '发送中…' : wait ? wait + ' 秒后重发' : batchId ? '重新发送' : '发送验证码' }}
              </button>
            </div>
          </template>
          <p v-if="error" ref="alert" tabindex="-1" role="alert" class="error">{{ error }}</p>
          <p v-if="message" role="status" class="success">{{ message }}</p>
          <button class="full" :disabled="busy || sending">
            {{ busy ? '正在处理…' : registering ? '创建账号' : '登录' }}
          </button>
        </form>
        <RouterLink class="entry-link" to="/find">先浏览房源 →</RouterLink>
    </div>
  </section>
</template>
<style scoped>
.entry-frame {
  display: grid;
  place-items: center;
  grid-template-columns: minmax(0, 1fr);
  min-height: 100vh;
  min-height: 100dvh;
  padding: clamp(16px, 4vh, 40px) 16px;
  background: var(--theme-canvas, #eef5f1);
}
.entry-frame .account-box {
  width: min(100%, 432px);
  min-width: 0;
  border-radius: 20px;
  padding: clamp(22px, 5vw, 36px);
  box-shadow: 0 24px 65px -34px rgb(10 65 55 / 24%);
}
.entry-tools { display: flex; align-items: center; justify-content: space-between; gap: 12px; margin-bottom: 16px; }
.entry-logo { display: inline-flex; gap: 10px; align-items: center; color: var(--green); font-weight: 700; font-size: 20px; }
.entry-frame .auth-tabs { margin-bottom: 20px; }
.entry-frame p { margin: 0; }
.entry-frame form { margin-top: 18px; gap: 16px; }
.entry-frame :is(input,button:not(.text-button)) { height: 46px; padding-block: 0; }
.entry-frame input { min-width: 0; width: 100%; font-size: 16px; }
.code-row { display: grid; grid-template-columns: minmax(0,1fr) auto; gap: 10px; align-items: end; }
.code-row label { min-width: 0; }
.code-row button { min-width: 110px; padding-inline: 10px; }
.entry-link { display: block; text-align: center; margin-top: 18px; color: var(--green); }
@media (max-height: 760px) {
  .entry-frame .account-box { padding-block: 18px; }
  .entry-frame .entry-tools, .entry-frame .auth-tabs { margin-bottom: 12px; }
  .entry-frame form { margin-top: 12px; gap: 12px; }
}
</style>
