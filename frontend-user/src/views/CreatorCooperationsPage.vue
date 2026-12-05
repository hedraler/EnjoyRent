<script setup lang="ts">
import ChatContactButton from "../components/ChatContactButton.vue"
import { computed, onBeforeUnmount, ref } from 'vue'
import { useRoute } from 'vue-router'
import { post } from '../api'
import { localTime } from '../types'
import {
  useCreatorQuery,
  currency,
  dateOnly,
  statusLabel,
  statusTone,
  type CooperationPage,
  type ManagedCooperation,
} from '../creator-management'
import CreatorPager from '../components/CreatorPager.vue'
import CreatorDrawer from '../components/CreatorDrawer.vue'
import CreatorPropertyCell from '../components/CreatorPropertyCell.vue'
import OutlineIcon from '../components/OutlineIcon.vue'
const route = useRoute(),
  status = ref(
    ['PENDING', 'ACTIVE', 'ended', 'expiring'].includes(String(route.query.status))
      ? String(route.query.status)
      : 'all',
  ),
  search = ref(''),
  keyword = ref('')
const url = computed(
  () => `/api/creator/cooperations?${new URLSearchParams({ status: status.value, keyword: keyword.value })}`,
)
const { data, loading, error, load } = useCreatorQuery<CooperationPage>(url, (value) => value.cooperations)
const tabs = [
  { id: 'all', label: '全部' },
  { id: 'PENDING', label: '待房东确认' },
  { id: 'ACTIVE', label: '生效中' },
  { id: 'ended', label: '已结束' },
]
const selected = ref<ManagedCooperation | null>(null),
  notice = ref(''),
  actionError = ref(''),
  busy = ref(false),
  confirmingRevoke = ref(false)
let alive = true
function searchCooperations() {
  if (keyword.value === search.value.trim()) void load(1)
  else keyword.value = search.value.trim()
}
function openDetail(item: ManagedCooperation) {
  selected.value = item
  actionError.value = ''
  confirmingRevoke.value = false
}
async function revoke() {
  if (!selected.value || busy.value) return
  busy.value = true
  actionError.value = ''
  try {
    await post(`/api/cooperations/${selected.value.cooperation.id}/revoke`, {
      version: selected.value.cooperation.version,
      reason: '创作者撤销本次合作授权，停止新推广',
    })
    if (!alive) return
    selected.value = null
    notice.value = '合作已撤销，历史内容与收益记录保留'
    await load()
  } catch (e) {
    if (alive) actionError.value = (e as Error).message
  } finally {
    busy.value = false
  }
}
function expiring(item: ManagedCooperation) {
  const delta = new Date(item.cooperation.expiresAt).getTime() - Date.now()
  return item.cooperation.status === 'ACTIVE' && delta > 0 && delta <= 3 * 86400000
}
onBeforeUnmount(() => {
  alive = false
})
</script>
<template>
  <section class="cm-page" aria-label="合作房源">
    <header class="cw-page-heading">
      <div>
        <h1>合作房源</h1>
        <p>管理合作申请与已授权房源，让每一次推荐都有清晰约定。</p>
      </div>
      <RouterLink class="cm-button primary" to="/creator/discover">
        <OutlineIcon name="search" :size="16" />寻找合作
      </RouterLink>
    </header>
    <p v-if="notice" class="cm-notice" role="status">{{ notice }}</p>
    <p v-if="error" class="cw-error" role="alert">{{ error }}<button @click="load()">重新加载合作</button></p>
    <div v-if="data?.expiringCount" class="cm-notice-strip">
      <OutlineIcon name="clock" :size="17" /><span
        ><strong>{{ data.expiringCount }} 项合作</strong>将在 3 天内到期，发布前请留意授权期限。</span
      ><button class="cm-text-link" @click="status = 'expiring'">
        查看即将到期<OutlineIcon name="arrow" :size="16" />
      </button>
    </div>
    <section class="cm-sheet" :aria-busy="loading">
      <div class="cm-toolbar">
        <div class="cm-tabs" aria-label="合作状态">
          <button
            v-for="tab in tabs"
            :key="tab.id"
            :aria-pressed="status === tab.id"
            :class="{ active: status === tab.id }"
            @click="status = tab.id"
          >
            {{ tab.label }}<span v-if="data">{{ data.counts[tab.id] || 0 }}</span></button
          ><button v-if="status === 'expiring'" class="active" aria-pressed="true">
            即将到期<span>{{ data?.expiringCount }}</span>
          </button>
        </div>
        <form class="cm-search" @submit.prevent="searchCooperations">
          <button aria-label="搜索合作"><OutlineIcon name="search" :size="17" /></button
          ><input
            v-model="search"
            type="search"
            maxlength="100"
            aria-label="搜索房源、房东或出租对象编号"
            placeholder="搜索房源、房东"
            @search="searchCooperations"
          />
        </form>
      </div>
      <div class="cm-table-wrap">
        <table class="cm-cooperation-table">
          <colgroup>
            <col style="width: 31%" />
            <col style="width: 15%" />
            <col style="width: 12%" />
            <col style="width: 14%" />
            <col style="width: 15%" />
            <col style="width: 13%" />
          </colgroup>
          <thead>
            <tr>
              <th>合作房源</th>
              <th>合作状态</th>
              <th class="cm-right">到场实得</th>
              <th class="cm-right">独立成交实得</th>
              <th>授权截止</th>
              <th class="cm-right">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="item in data?.cooperations.items" :key="item.cooperation.id">
              <td><CreatorPropertyCell :property="item.property" /></td>
              <td>
                <span class="cm-status" :class="statusTone(item.cooperation.status)">{{
                  statusLabel(item.cooperation.status)
                }}</span
                ><span v-if="item.cooperation.status === 'ACTIVE' && !item.publishable" class="cm-cell-sub"
                  >房源暂不可推广</span
                >
              </td>
              <td class="cm-right cm-amount">¥{{ currency(item.cooperation.arrivalNetFen) }}</td>
              <td class="cm-right cm-amount">¥{{ currency(item.cooperation.dealNetFen) }}</td>
              <td class="cm-date">
                {{ dateOnly(item.cooperation.expiresAt) }}<br /><span
                  v-if="expiring(item)"
                  class="cm-expiring"
                  >3 天内到期</span
                >
              </td>
              <td>
                <div class="cm-row-action">
                  <RouterLink
                    v-if="item.publishable"
                    class="cm-button soft small"
                    :to="`/creator/publish?cooperationId=${item.cooperation.id}`"
                    >发布推广帖</RouterLink
                  ><button class="cm-text-link" @click="openDetail(item)">
                    {{ item.cooperation.status === 'PENDING' ? '查看报价' : '查看详情'
                    }}<OutlineIcon name="next" :size="14" />
                  </button>
                </div>
              </td>
            </tr>
          </tbody>
        </table>
        <p v-if="!data?.cooperations.items.length" class="cm-empty">
          {{ loading ? '正在读取合作…' : error ? '合作暂不可用，请重试' : '暂无符合条件的合作' }}
        </p>
      </div>
      <CreatorPager v-if="data" v-bind="data.cooperations" :busy="loading" @change="load" />
    </section>
    <p class="cm-footnote">
      <OutlineIcon name="help" :size="14" />实得金额已扣除 0.6%
      服务费；到场与独立成交奖励分别计算。金额为模拟资金。
    </p>
    <CreatorDrawer
      :open="!!selected"
      title="合作详情"
      :subtitle="
        selected ? `合作 #${selected.cooperation.id} · ${statusLabel(selected.cooperation.status)}` : ''
      "
      :busy="busy"
      @close="selected = null"
      ><template v-if="selected"
        ><div class="cm-selected-property"><CreatorPropertyCell :property="selected.property" /></div>
        <h3 class="cm-detail-heading">奖励与服务费</h3>
        <div v-for="kind in ['arrival', 'deal'] as const" :key="kind" class="cm-estimate">
          <h3>{{ kind === 'arrival' ? '到场奖励' : '独立成交奖励' }}</h3>
          <div class="cm-detail-pair">
            <span>奖励总额</span><strong>¥{{ currency(selected.cooperation[`${kind}Fen`]) }}</strong>
          </div>
          <div class="cm-detail-pair">
            <span>服务费</span><strong>−¥{{ currency(selected.cooperation[`${kind}FeeFen`]) }}</strong>
          </div>
          <div class="cm-detail-pair net">
            <span>实得金额</span><strong>¥{{ currency(selected.cooperation[`${kind}NetFen`]) }}</strong>
          </div>
        </div>
        <div class="cm-detail-pair">
          <span>授权截止</span><strong>{{ localTime(selected.cooperation.expiresAt) }}</strong>
        </div>
        <ChatContactButton type="COOPERATION" :id="selected.cooperation.id" label="联系房东"/>
        <p v-if="selected.cooperation.reason" class="cm-body-copy">{{ selected.cooperation.reason }}</p>
        <p v-if="selected.cooperation.status === 'PENDING'" class="cm-drawer-note">
          报价已提交，等待房东确认。当前不能发布关联此合作的推广帖。
        </p>
        <p v-if="confirmingRevoke" class="cm-drawer-note">
          确认撤销本次合作？撤销后不能再产生新推广，历史内容与奖励记录保留。
        </p>
        <p v-if="actionError" class="cw-error" role="alert">{{ actionError }}</p></template
      ><template #footer
        ><button
          v-if="selected && ['ACTIVE', 'PENDING'].includes(selected.cooperation.status)"
          class="cm-button"
          :disabled="busy"
          @click="confirmingRevoke ? revoke() : (confirmingRevoke = true)"
        >
          {{ busy ? '处理中…' : confirmingRevoke ? '确认撤销合作' : '撤销合作' }}</button
        ><RouterLink
          v-if="selected?.publishable && !confirmingRevoke"
          class="cm-button primary"
          :to="`/creator/publish?cooperationId=${selected.cooperation.id}`"
          >发布推广帖</RouterLink
        ><button v-else class="cm-button" :disabled="busy" @click="selected = null">关闭</button></template
      ></CreatorDrawer
    >
  </section>
</template>
