<script setup lang="ts">
import { ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { contactLocation, workspaceOf } from '../chat-workspace'
import type { ChatContext } from '../conversations'
const props = defineProps<{ type: ChatContext['type']; id: number; label: string }>()
const route = useRoute(),
  router = useRouter()
const busy = ref(false),
  error = ref('')
async function contact() {
  if (busy.value) return
  busy.value = true
  error.value = ''
  const origin = route.fullPath
  try {
    const destination = await contactLocation(workspaceOf(route), props.type, props.id)
    if (route.fullPath === origin) await router.push(destination)
  } catch (e) {
    error.value = (e as Error).message
  } finally {
    busy.value = false
  }
}
</script>
<template>
  <button type="button" class="text-button" :disabled="busy" @click="contact">{{ label }}</button>
  <span v-if="error" role="alert">{{ error }}</span>
</template>
