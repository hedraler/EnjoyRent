<script setup lang="ts">
import { ref } from 'vue'
import { useRouter } from 'vue-router'
import { hasRole, loadMe, post } from '../api'

const router = useRouter()
const displayName = ref(''),
  bio = ref(''),
  agree = ref(false),
  busy = ref(false),
  error = ref('')

/** 本人确认规则后开通身份，刷新实际角色，再进入受保护的创作者工作台。 */
async function enroll() {
  if (busy.value) return
  busy.value = true
  error.value = ''
  try {
    await post('/api/me/creator-enrollment', {
      displayName: displayName.value.trim(),
      bio: bio.value.trim(),
      agreeRules: agree.value,
    })
    await loadMe()
    if (!hasRole('CREATOR')) throw new Error('暂未确认创作者身份，请稍后重试。')
    await router.replace('/creator/cooperations')
  } catch (e) {
    error.value = (e as Error).message
  } finally {
    busy.value = false
  }
}
</script>
<template>
  <section class="container page narrow">
    <header class="page-heading">
      <div>
        <h1>申请成为创作者</h1>
        <p class="muted">填写展示资料并确认规则，开通后可申请房源推广合作。</p>
      </div>
    </header>
    <p v-if="error" role="alert" class="alert">{{ error }}</p>
    <form class="panel form-stack" :aria-busy="busy" @submit.prevent="enroll">
      <label>展示名称<input v-model="displayName" required maxlength="40" /></label>
      <label>个人介绍<textarea v-model="bio" maxlength="500"></textarea></label>
      <label>
        <input v-model="agree" type="checkbox" required />
        我确认：只推广已授权房源，不代收租金，不向租客收取带看费；奖励按核查结果独立结算。
      </label>
      <button :disabled="busy">{{ busy ? '正在开通…' : '确认申请' }}</button>
    </form>
  </section>
</template>
