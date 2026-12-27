<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { request, user } from '../api'
import { followLabel, type FollowState } from '../social'

const props = defineProps<{ userId: number; initial?: FollowState }>()
const emit = defineEmits<{ change: [value: FollowState] }>()
const state = ref<FollowState | null>(props.initial ?? null)
const busy = ref(false)
const error = ref('')
let sequence = 0
let alive = true
const label = computed(() => (state.value ? followLabel(state.value) : '加载中…'))

/** 列表传入服务器当前关系；其他入口按目标账号读取，忽略旧请求。 */
async function load() {
  const current = ++sequence
  if (!user.value || user.value.id === props.userId) return
  error.value = ''
  busy.value = true
  try {
    const value = await request<FollowState>(`/api/users/${props.userId}/follow`)
    if (alive && current === sequence) state.value = value
  } catch (failure) {
    if (alive && current === sequence) error.value = (failure as Error).message
  } finally {
    if (alive && current === sequence) busy.value = false
  }
}
/** 明确设置关注或取消状态，使用写入响应中的双向关系更新界面。 */
async function change() {
  if (busy.value) return
  if (!state.value) return load()
  busy.value = true
  error.value = ''
  const current = ++sequence
  try {
    const value = await request<FollowState>(`/api/users/${props.userId}/follow`, {
      method: state.value.following ? 'DELETE' : 'PUT',
    })
    if (alive && current === sequence) {
      state.value = value
      emit('change', value)
    }
  } catch (failure) {
    if (alive && current === sequence) error.value = (failure as Error).message
  } finally {
    if (alive && current === sequence) busy.value = false
  }
}
watch(
  () => [props.userId, props.initial, user.value?.id] as const,
  (current, previous) => {
    // 同一账号正在写入时，背景列表刷新不能覆盖即将返回的写入结果。
    if (busy.value && previous && current[0] === previous[0] && current[2] === previous[2]) return
    sequence++
    busy.value = false
    error.value = ''
    state.value = props.initial ?? null
    if (!props.initial) void load()
  },
  { immediate: true },
)
onBeforeUnmount(() => {
  alive = false
  sequence++
})
</script>

<template>
  <div v-if="user && user.id !== userId" class="follow-control">
    <button
      class="follow-button"
      :class="{ 'is-following': state?.following }"
      :disabled="busy"
      :aria-label="`${label}，${state?.following ? '点击取消关注' : '点击关注'}`"
      @click="change"
    >
      {{ error && !state ? '重试' : label }}
    </button>
    <span v-if="error" class="follow-error" role="alert">{{ error }}</span>
  </div>
</template>

<style>
.follow-control {
  flex-shrink: 0;
  position: relative;
  align-self: flex-start;
  padding-top: 4px;
}
.follow-button {
  min-width: 104px;
  min-height: 38px;
  padding: 5px 21px;
  border: 1px solid var(--theme-border, #e5e8e6);
  border-radius: 22px;
  color: var(--theme-accent, #147d73);
  background: var(--theme-surface, #fff);
  font-size: 14px;
  font-weight: 600;
}
.follow-button:hover {
  border-color: var(--theme-accent, #b6d3c9);
  background: var(--theme-accent-soft, #edf7f4);
}
.follow-button.is-following {
  color: var(--theme-muted, #888);
  background: var(--theme-raised, #fafafa);
  font-weight: 400;
}
.follow-error {
  display: block;
  max-width: 180px;
  padding-top: 5px;
  color: var(--theme-danger, #a24435);
  font-size: 11px;
}
.post-owner .follow-button {
  min-width: 72px;
  padding-inline: 13px;
  font-size: 12px;
}
</style>
