<script setup lang="ts">
import ReportButton from '../components/ReportButton.vue'
import { computed, onMounted, onBeforeUnmount, ref } from 'vue'
import { useRoute } from 'vue-router'
import { post, request } from '../api'
import { localTime } from '../types'
import {
  useCreatorQuery,
  currency,
  dateOnly,
  clockOnly,
  statusLabel,
  statusTone,
  type RewardPage,
  type ManagedReward,
} from '../creator-management'
import CreatorPager from '../components/CreatorPager.vue'
import CreatorDrawer from '../components/CreatorDrawer.vue'
import OutlineIcon from '../components/OutlineIcon.vue'
const route = useRoute(),
  status = ref('all'),
  kind = ref('all')
const url = computed(
  () =>
    `/api/creator/rewards?${new URLSearchParams({ status: status.value, kind: kind.value })}`,
)
const { data, loading, error, load } = useCreatorQuery<RewardPage>(url, (value) => value.rewards, 6)
const selected = ref<ManagedReward | null>(null),
  actionError = ref(''),
  busy = ref(false),
  disputing = ref(false),
  reason = ref(''),
  notice = ref('')
const reasonLength = computed(() => reason.value.trim().length)
const validReason = computed(() => reasonLength.value >= 10 && reasonLength.value <= 500)
const tabs = [
  { id: 'all', label: '全部' },
  { id: 'WAITING', label: '异议期' },
  { id: 'SETTLED', label: '已结算' },
  { id: 'DISPUTED', label: '争议中' },
  { id: 'REVERSED', label: '已冲正' },
  { id: 'REJECTED', label: '未通过' },
]
let alive = true
function open(item: ManagedReward) {
  selected.value = item
  disputing.value = false
  reason.value = ''
  actionError.value = ''
}
function eventTime(item: ManagedReward) {
  return item.reversedAt || item.settledAt || (item.status === 'WAITING' ? item.eligibleAt : null)
}
async function dispute() {
  if (busy.value || selected.value?.status !== 'WAITING' || !disputing.value || !validReason.value) return
  busy.value = true
  actionError.value = ''
  try {
    await post(`/api/rewards/${selected.value.id}/dispute`, { version: selected.value.version, reason: reason.value.trim() })
    if (!alive) return
    selected.value = { ...selected.value, status: 'DISPUTED', reason: reason.value.trim() }
    disputing.value = false
    notice.value = '异议已提交，该笔奖励暂停结算'
    // 写入已确认，允许立即关闭详情。旧明细和金额已失效，刷新失败时只允许重新读取。
    data.value = null
    void load()
  } catch (e) {
    if (alive) actionError.value = (e as Error).message
  } finally {
    busy.value = false
  }
}
onMounted(async () => {
  if (/^[1-9]\d*$/.test(String(route.query.rewardId || ''))) {
    try {
      const item = await request<ManagedReward>(`/api/creator/rewards/${route.query.rewardId}`)
      if (alive) open(item)
    } catch (e) {
      if (alive) error.value = (e as Error).message
    }
  }
})
onBeforeUnmount(() => (alive = false))
</script>
<template>
  <section class="cm-page cm-rewards-page" aria-label="推荐收益">
    <header class="cw-page-heading">
      <div>
        <h1>推荐收益</h1>
        <p>每一次推荐的价值，都有清晰的记录。</p>
      </div>
      <RouterLink to="/creator/wallet" class="cm-text-link"
        >查看我的资金<OutlineIcon name="arrow" :size="16"
      /></RouterLink>
    </header>
    <p v-if="error" class="cw-error" role="alert">{{ error }}<button @click="load()">重新加载收益</button></p>
    <p v-if="notice" class="cm-notice" role="status">{{ notice }}</p>
    <div v-if="data" class="cm-summary">
      <article>
        <div class="cm-summary-label">累计已结算净收益<span class="cm-simulation">模拟资金</span></div>
        <div class="cm-summary-value cm-green"><em>¥</em>{{ currency(data.summary.settledNetFen) }}</div>
        <p>已扣除服务费与冲正金额</p>
      </article>
      <article>
        <div class="cm-summary-label">异议期内预计净收益</div>
        <div class="cm-summary-value"><em>¥</em>{{ currency(data.summary.waitingNetFen) }}</div>
        <p>异议期结束且无争议后结算</p>
      </article>
      <article>
        <div class="cm-summary-label">争议中金额</div>
        <div class="cm-summary-value"><em>¥</em>{{ currency(data.summary.disputedNetFen) }}</div>
        <p>暂停结算，等待核查结果</p>
      </article>
    </div>
    <section class="cm-sheet" :aria-busy="loading">
      <div class="cm-toolbar">
        <div class="cm-tabs" aria-label="奖励状态">
          <button
            v-for="tab in tabs"
            :key="tab.id"
            :aria-pressed="status === tab.id"
            :class="{ active: status === tab.id }"
            @click="status = tab.id"
          >
            {{ tab.label }}<span v-if="data">{{ data.counts[tab.id] || 0 }}</span>
          </button>
        </div>
        <div class="cm-toolbar-controls">
          <select v-model="kind" aria-label="奖励类型">
            <option value="all">全部奖励</option>
            <option value="ARRIVAL_REWARD">到场奖励</option>
            <option value="DEAL_REWARD">独立成交奖励</option>
          </select>
        </div>
      </div>
      <div class="cm-table-wrap">
        <table class="cm-rewards-table">
          <colgroup>
            <col style="width: 25%" />
            <col style="width: 12%" />
            <col style="width: 11%" />
            <col style="width: 9%" />
            <col style="width: 12%" />
            <col style="width: 10%" />
            <col style="width: 14%" />
            <col style="width: 7%" />
          </colgroup>
          <thead>
            <tr>
              <th>关联房源 / 预约</th>
              <th>奖励类型</th>
              <th class="cm-right">奖励总额</th>
              <th class="cm-right">服务费</th>
              <th class="cm-right">净收益</th>
              <th>状态</th>
              <th>状态时间</th>
              <th class="cm-right">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="item in data?.rewards.items" :key="item.id">
              <td>
                <p class="cm-cell-title" :title="item.propertyTitle">{{ item.propertyTitle }}</p>
                <span class="cm-cell-sub">预约 #{{ item.bookingId }} · 奖励 #{{ item.id }}</span>
              </td>
              <td data-label="奖励类型">
                <span class="cm-kind"
                  ><OutlineIcon :name="item.kind === 'ARRIVAL_REWARD' ? 'pin' : 'cooperation'" :size="14" />{{
                    item.kind === 'ARRIVAL_REWARD' ? '到场奖励' : '独立成交'
                  }}</span
                >
              </td>
              <td data-label="奖励总额" class="cm-amount cm-right">¥{{ currency(item.grossFen) }}</td>
              <td data-label="服务费" class="cm-amount cm-right cm-muted">¥{{ currency(item.feeFen) }}</td>
              <td data-label="净收益" class="cm-amount cm-right cm-net">¥{{ currency(item.netFen) }}</td>
              <td data-label="状态">
                <span class="cm-status" :class="statusTone(item.status)">{{ statusLabel(item.status) }}</span>
              </td>
              <td data-label="状态时间" class="cm-date">
                <template v-if="eventTime(item)"
                  >{{ dateOnly(eventTime(item)!)
                  }}<span class="cm-cell-sub"
                    >{{ clockOnly(eventTime(item)!) }}{{ item.status === 'WAITING' ? ' 截止' : '' }}</span
                  ></template
                ><span v-else class="cm-cell-sub">{{
                  item.status === 'DISPUTED' ? '等待核查结果' : '核查未通过'
                }}</span>
              </td>
              <td class="cm-right">
                <button class="cm-text-link" @click="open(item)">
                  详情<OutlineIcon name="next" :size="14" />
                </button>
              </td>
            </tr>
          </tbody>
        </table>
        <p v-if="!data?.rewards.items.length" class="cm-empty">
          {{ loading ? '正在读取收益…' : error ? '收益暂不可用，请重试' : '暂无符合条件的奖励记录' }}
        </p>
      </div>
      <CreatorPager v-if="data" v-bind="data.rewards" :busy="loading" @change="load" />
    </section>
    <p class="cm-footnote">
      <OutlineIcon
        name="help"
        :size="14"
      />两种奖励独立计算，逐笔扣除服务费。异议期与争议中的金额尚未进入账户余额。
    </p>
    <CreatorDrawer
      :open="!!selected"
      title="收益详情"
      :subtitle="
        selected
          ? `奖励 #${selected.id} · ${selected.kind === 'ARRIVAL_REWARD' ? '到场奖励' : '独立成交奖励'}`
          : ''
      "
      :busy="busy"
      @close="selected = null"
      ><template v-if="selected"
        ><div class="cm-reward-hero">
          <span class="cm-status" :class="statusTone(selected.status)">{{
            statusLabel(selected.status)
          }}</span>
          <p>
            {{
              selected.status === 'REVERSED'
                ? '原结算净收益 · 已冲正'
                : selected.status === 'SETTLED'
                  ? '已结算净收益'
                  : '预计净收益'
            }}
          </p>
          <strong><em>¥</em>{{ currency(selected.netFen) }}</strong
          ><small>模拟资金 · 已扣除服务费</small>
        </div>
        <div class="cm-detail-pair">
          <span>奖励总额</span><strong>¥{{ currency(selected.grossFen) }}</strong>
        </div>
        <div class="cm-detail-pair">
          <span>平台服务费</span><strong>−¥{{ currency(selected.feeFen) }}</strong>
        </div>
        <div class="cm-detail-pair net">
          <span>创作者实得</span><strong>¥{{ currency(selected.netFen) }}</strong>
        </div>
        <h3 class="cm-detail-heading">关联业务</h3>
        <div class="cm-related-business">
          <h4>{{ selected.propertyTitle }}</h4>
          <p>预约 #{{ selected.bookingId }} · 出租对象 #{{ selected.unitId }}</p>
          <p v-if="selected.intentId">成交意向 #{{ selected.intentId }}</p>
        </div>
        <h3 class="cm-detail-heading">结算进度</h3>
        <div class="cm-timeline">
          <div class="cm-timeline-item" :class="{ active: selected.status === 'WAITING' }">
            <h4>
              {{
                ['WAITING', 'DISPUTED', 'REJECTED'].includes(selected.status)
                  ? '本轮异议期截止'
                  : '异议期结束'
              }}
            </h4>
            <p>{{ localTime(selected.eligibleAt) }}</p>
          </div>
          <div v-if="selected.status === 'DISPUTED'" class="cm-timeline-item active">
            <h4>争议核查中</h4>
            <p>暂停结算，等待核查结果</p>
          </div>
          <div
            v-if="selected.settledAt"
            class="cm-timeline-item"
            :class="{ active: selected.status === 'SETTLED' }"
          >
            <h4>已模拟结算</h4>
            <p>{{ localTime(selected.settledAt) }}</p>
          </div>
          <div v-if="selected.reversedAt" class="cm-timeline-item active">
            <h4>已通过独立流水冲正</h4>
            <p>{{ localTime(selected.reversedAt) }} · 原结算记录保留</p>
          </div>
          <div v-if="selected.status === 'REJECTED'" class="cm-timeline-item active">
            <h4>核查未通过</h4>
            <p>奖励不再结算</p>
          </div>
        </div>
        <p v-if="selected.reason || selected.reversalReason" class="cm-drawer-note">
          {{ selected.reversalReason || selected.reason }}
        </p>
        <p v-if="selected.status === 'WAITING'" class="cm-drawer-note">
          异议期结束且没有争议后进行模拟结算，当前金额未计入账户余额。
        </p>
        <ReportButton v-if="!disputing" subject="REWARD" :id="selected.id" :summary="selected.propertyTitle">投诉推荐奖励</ReportButton>
        <form v-if="disputing" id="reward-dispute" class="cm-field" @submit.prevent="dispute">
          <label for="reward-reason">异议依据</label
          ><textarea
            id="reward-reason"
            v-model="reason"
            required
            minlength="10"
            rows="4"
            :disabled="busy"
            :aria-invalid="reason.length > 0 && !validReason"
            aria-describedby="reward-reason-hint"
            placeholder="请说明具体问题，10 至 500 字"
            @input="actionError = ''"
          />
          <p v-if="reasonLength > 500" id="reward-reason-hint" class="cw-error" role="alert">
            最多 500 字，请删减 {{ reasonLength - 500 }} 字
          </p>
          <p v-else id="reward-reason-hint" class="cm-tip">请填写 10 至 500 字，已填 {{ reasonLength }} 字</p>
        </form>
        <p v-if="actionError" class="cw-error" role="alert">{{ actionError }}</p></template
      ><template #footer
        ><button
          v-if="selected?.status === 'WAITING' && !disputing"
          class="cm-button"
          @click="disputing = true"
        >
          提出异议</button
        ><button v-if="disputing" class="cm-button primary" form="reward-dispute" :disabled="busy || !validReason">
          {{ busy ? '提交中…' : '提交异议，暂停结算' }}</button
        ><RouterLink v-else class="cm-button primary" to="/creator/wallet">查看资金流水</RouterLink></template
      ></CreatorDrawer
    >
  </section>
</template>
