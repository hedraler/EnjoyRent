<script setup lang="ts">
import { computed, ref } from 'vue'
import { useRoute } from 'vue-router'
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
import CreatorCooperationDetail from '../components/CreatorCooperationDetail.vue'
import CreatorPropertyCell from '../components/CreatorPropertyCell.vue'
import OutlineIcon from '../components/OutlineIcon.vue'
const route = useRoute(),
  status = ref(
    ['PENDING', 'ACTIVE', 'ended', 'expiring'].includes(String(route.query.status))
      ? String(route.query.status)
      : 'all',
  )
const url = computed(
  () => `/api/creator/cooperations?${new URLSearchParams({ status: status.value })}`,
)
const { data, loading, error, load } = useCreatorQuery<CooperationPage>(url, (value) => value.cooperations)
const tabs = [
  { id: 'all', label: '全部' },
  { id: 'PENDING', label: '待房东确认' },
  { id: 'ACTIVE', label: '生效中' },
  { id: 'ended', label: '已结束' },
]
const selected = ref<ManagedCooperation | null>(null),
  notice = ref('')
function revoked() {
  selected.value = null
  notice.value = '合作已撤销，历史内容与收益记录保留'
  void load()
}
function expiring(item: ManagedCooperation) {
  const delta = new Date(item.cooperation.expiresAt).getTime() - Date.now()
  return item.cooperation.status === 'ACTIVE' && delta > 0 && delta <= 3 * 86400000
}
</script>
<template>
  <section class="cm-page" aria-label="合作房源">
    <header class="cw-page-heading">
      <div>
        <h1>合作房源</h1>
        <p>核对报价、授权期限和每笔合作的实得金额。</p>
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
              <td data-label="合作状态">
                <span class="cm-status" :class="statusTone(item.cooperation.status)">{{
                  statusLabel(item.cooperation.status)
                }}</span
                ><span v-if="item.cooperation.status === 'ACTIVE' && !item.publishable" class="cm-cell-sub"
                  >房源暂不可推广</span
                >
              </td>
              <td data-label="到场实得" class="cm-right cm-amount">¥{{ currency(item.cooperation.arrivalNetFen) }}</td>
              <td data-label="独立成交实得" class="cm-right cm-amount">¥{{ currency(item.cooperation.dealNetFen) }}</td>
              <td data-label="授权截止" class="cm-date">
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
                  ><button class="cm-text-link" @click="selected = item">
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
    <CreatorCooperationDetail :selected="selected" @close="selected = null" @revoked="revoked" />
  </section>
</template>
