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
