<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { request, user } from '../api'
import type { PropertySocial, PublicAuthor } from '../property-post'
import OutlineIcon from './OutlineIcon.vue'
import UserAvatar from './UserAvatar.vue'

const props = defineProps<{ propertyId: number }>()
const emit = defineEmits<{ settled: []; favorite: [value:boolean] }>()
const owner = ref<PublicAuthor | null>(null)
const displayName = computed(() => owner.value?.displayName?.trim() || owner.value?.username?.trim() || '')

watch(
  () => props.propertyId,
  async (id, _, onCleanup) => {
    const controller = new AbortController()
    onCleanup(() => controller.abort())
    owner.value = null
    try {
      const data = await request<PropertySocial>(`/api/properties/${id}/social`, { signal: controller.signal }, Boolean(user.value))
      if (!controller.signal.aborted) emit('favorite', data.favorited)
      if (!controller.signal.aborted && data?.owner && Number.isSafeInteger(data.owner.userId) && data.owner.userId > 0)
        owner.value = data.owner
    } catch {
      // 公开资料不可用时仍可通过当前房源发起咨询。
    } finally {
      if (!controller.signal.aborted) emit('settled')
    }
  },
  { immediate: true },
)
</script>

<template>
  <div class="unit-landlord" role="group" aria-label="房东名片">
    <UserAvatar
      v-if="owner && displayName"
      class="unit-landlord-avatar"
      :user-id="owner.userId"
      :name="owner.username?.trim() || displayName"
    />
    <span v-else class="unit-landlord-avatar unit-landlord-placeholder" aria-hidden="true">
      <OutlineIcon name="user" :size="30" />
    </span>
    <div class="unit-landlord-identity">
      <span>房东</span>
      <strong class="unit-landlord-name" :title="displayName || undefined">{{ displayName || '该房源房东' }}</strong>
    </div>
    <slot />
  </div>
</template>

<style scoped>
.unit-landlord {
  display: flex;
  align-items: center;
  width: 100%;
  min-width: 0;
  gap: clamp(10px, 1.2vw, 18px);
  padding: 8px clamp(12px, 1.1vw, 17px);
  border-radius: 10px;
  background: var(--theme-raised, #edf3ed);
}
.unit-landlord .unit-landlord-avatar {
  display: inline-grid;
  place-items: center;
  flex: none;
  width: clamp(56px, 5.45vw, 84px);
  height: auto;
  aspect-ratio: 1;
  border-radius: 50%;
  font-size: clamp(24px, 2.25vw, 34px);
  line-height: 1;
}
.unit-landlord-placeholder {
  background: var(--theme-accent-soft, #dbe8df);
  color: var(--theme-accent, #496d5e);
}
.unit-landlord-identity {
  flex: 1;
  min-width: 0;
  color: var(--unit-muted);
  font-size: clamp(13px, 1vw, 16px);
  line-height: 1.45;
}
.unit-landlord-name {
  display: block;
  margin-top: 2px;
  overflow: hidden;
  color: var(--unit-ink);
  font-size: clamp(18px, 1.6vw, 25px);
  line-height: 1.35;
  text-overflow: ellipsis;
  white-space: nowrap;
}
@media (max-width: 600px) {
  .unit-landlord .unit-landlord-avatar { width: 48px; }
}
</style>
