<script setup lang="ts">
import { useRouter } from 'vue-router'
import { privateTabOwner, sessionFetch, storedTokens, user } from '../api'
import { unitPath } from '../unit-details'
import { toggleTheme } from '../theme'
import Conversation from '../../../../rent-agent/web/src/Conversation.vue'
import { RequestError, type Host } from '../../../../rent-agent/web/src/api'

const router = useRouter()
const account = user.value!.id
const owner = privateTabOwner()
const host: Host = {
  account: String(account),
  draftOwner: () => owner === privateTabOwner() ? owner : undefined,
  async transport(path, options) {
    if (storedTokens()?.user.id !== account || user.value?.id !== account)
      throw new RequestError('账号已变更，请重新登录。', 401)
    const response = await sessionFetch(path,options)
    if (storedTokens()?.user.id !== account || user.value?.id !== account) {
      await response.body?.cancel().catch(() => undefined)
      throw new RequestError('账号已变更，请重新登录。',401)
    }
    return response
  },
  openUnit(property, unit) {
    void router.push(unitPath(property, unit))
  },
  orders(id) {
    void router.push({ path: '/orders', query: { kind: 'bookings', id } })
  },
  back() {
    if (window.history.state?.back?.split('?')[0] === '/find') router.back()
    else void router.push('/find')
  },
  theme: toggleTheme,
}
</script>

<template>
  <Conversation v-if="user?.id === account" :host="host" :key="account" />
</template>
