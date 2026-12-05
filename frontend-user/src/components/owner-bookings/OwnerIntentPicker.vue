<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { ApiError, request } from '../../api'
import { ownerApi, ownerState } from '../../owner-workspace'
import { localTime } from '../../types'
import OutlineIcon from '../OutlineIcon.vue'
import { filterNames, type FilterKind, type IntentOption, type OptionPage } from './intent-filters'

const props = defineProps<{ kind: FilterKind; applied: IntentOption | null }>()
const emit = defineEmits<{ close: []; apply: [option: IntentOption] }>()
const label = filterNames[props.kind],
  property = props.kind === 'property'
const dialog = ref<HTMLDialogElement>(),
  searchBox = ref<HTMLInputElement>()
const draft = ref(props.applied),
  query = ref(''),
  result = ref<OptionPage | null>(null)
const busy = ref(false),
  error = ref(''),
  expired = ref(false)
const size = 4
const pages = computed(() => Math.max(1, Math.ceil((result.value?.total || 0) / size)))
const numbers = computed(() => {
  const first = Math.max(1, Math.min((result.value?.page || 1) - 1, pages.value - 2))
  return Array.from({ length: Math.min(3, pages.value) }, (_, i) => first + i)
})
let token = '',
  read: AbortController | undefined
async function load(page = 1) {
  if (expired.value) return
  read?.abort()
  const controller = new AbortController()
  read = controller
  busy.value = true
  error.value = ''
  const args = new URLSearchParams({ page: String(page), size: String(size), q: query.value.trim() })
  if (token) args.set('snapshotToken', token)
  try {
    const rows = await request<OptionPage>(`${ownerApi}/intents/${props.kind}-options?${args}`, {
      signal: controller.signal,
    })
    if (controller.signal.aborted) return
    token = rows.snapshotToken
    result.value = rows
  } catch (e) {
    if (controller.signal.aborted) return
    if (token && e instanceof ApiError && e.status === 410) {
      expired.value = true
      error.value = '本次候选列表已过期，重新打开后可查看最新顺序。'
    } else {
      error.value = (e as Error).message
    }
  } finally {
    if (read === controller) busy.value = false
  }
}
function clearSearch() {
  query.value = ''
  void load()
  searchBox.value?.focus()
}
onMounted(() => {
  dialog.value?.showModal()
  void load()
  searchBox.value?.focus()
})
onBeforeUnmount(() => {
  read?.abort()
  dialog.value?.close()
})
</script>
<template>
  <dialog
    ref="dialog"
    class="oi-picker"
    aria-labelledby="oi-picker-title"
    @cancel.prevent="emit('close')"
    @click="$event.target === dialog && emit('close')"
  >
    <header class="oi-picker-head">
      <span class="oi-symbol"><OutlineIcon :name="property ? 'building' : 'user'" :size="26" /></span>
      <div>
        <h2 id="oi-picker-title">选择{{ label }}</h2>
        <p>
          {{ property ? '本账号下的全部房源' : '与我有过成交意向的租客'
          }}<template v-if="result">，共 {{ result.scopeTotal }} {{ property ? '套' : '位' }}</template
          >。
        </p>
      </div>
      <button aria-label="关闭选择浮窗" @click="emit('close')">
        <OutlineIcon name="close" :size="18" />
      </button>
    </header>
    <div class="oi-picker-body">
      <label class="oi-search"
        ><OutlineIcon name="search" :size="17" /><input
          ref="searchBox"
          v-model="query"
          type="search"
          maxlength="100"
          :readonly="expired || (!result && busy)"
          :aria-label="'搜索' + label"
          :placeholder="property ? '搜索房源名称或地址' : '搜索租客姓名或用户编号'"
          @input="load(1)"
      /></label>
      <div class="oi-columns">
        <span>{{ label }}</span
        ><span>{{ property ? '最近预约变动' : '最近聊天' }} ↓</span>
      </div>
      <p v-if="error" role="alert">
        {{ error }} <button v-if="expired" @click="emit('close')">返回筛选</button
        ><button v-else @click="load()">重新读取</button>
      </p>
      <div v-else role="radiogroup" :aria-label="'选择' + label" :aria-busy="busy">
        <label
          v-for="o in result?.items"
          :key="o.id"
          class="oi-option"
          :class="{ chosen: draft?.id === o.id }"
        >
          <span class="oi-option-subject">
            <img v-if="property && o.photoFileId" :src="'/api/files/' + o.photoFileId + '/content'" alt="" />
            <span v-else class="oi-option-icon"
              ><OutlineIcon v-if="property" name="building" /><template v-else>{{
                o.name.slice(0, 1)
              }}</template></span
            >
            <span
              ><strong>{{ o.name }}</strong
              ><small>{{ property ? o.description : '用户 #' + o.id }}</small></span
            >
          </span>
          <span class="oi-activity"
            ><b>{{ o.activityAt ? localTime(o.activityAt) : property ? '暂无预约' : '暂无聊天记录' }}</b
            ><small v-if="property && o.bookingStatus">{{ ownerState(o.bookingStatus) }}</small></span
          >
          <input
            type="radio"
            name="intent-option"
            :aria-label="o.name"
            :checked="draft?.id === o.id"
            :disabled="busy"
            @change="draft = o"
          />
        </label>
        <p v-if="!result?.items.length" class="oi-no-options">
          {{ busy ? '正在读取…' : '没有匹配的' + label }}
          <button v-if="!busy && query" @click="clearSearch">清除搜索</button>
        </p>
      </div>
      <div v-if="result && !error" class="oi-page-nav">
        <span
          >{{ result.total ? (result.page - 1) * size + 1 : 0 }}–{{
            Math.min(result.page * size, result.total)
          }}
          / {{ result.total }} {{ property ? '套' : '位' }}</span
        >
        <div>
          <button aria-label="上一页" :disabled="busy || result.page <= 1" @click="load(result.page - 1)">
            ‹
          </button>
          <button
            v-for="n in numbers"
            :key="n"
            :aria-label="'第 ' + n + ' 页'"
            :aria-current="result.page === n ? 'page' : undefined"
            :disabled="busy"
            @click="load(n)"
          >
            {{ n }}
          </button>
          <button aria-label="下一页" :disabled="busy || result.page >= pages" @click="load(result.page + 1)">
            ›
          </button>
        </div>
      </div>
    </div>
    <footer>
      <span aria-live="polite">{{ draft ? '已选：' + draft.name : '尚未选择' + label }}</span
      ><button class="oi-secondary" @click="emit('close')">取消</button
      ><button
        class="oi-primary"
        :disabled="!draft || busy || !!error"
        @click="draft && emit('apply', draft)"
      >
        应用筛选
      </button>
    </footer>
  </dialog>
</template>
