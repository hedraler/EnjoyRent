<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { amount, businessDate, monthDay } from '../business-notices'
import { money } from '../types'
import {
  dayOf,
  homeLayout,
  homeName,
  ownerApi,
  ownerClock,
  useOwnerRead,
  useOwnerWorkspace,
  type OwnerOverview,
} from '../owner-workspace'
import OutlineIcon from '../components/OutlineIcon.vue'
import OwnerHomePhoto from '../components/OwnerHomePhoto.vue'
import OwnerState from '../components/OwnerState.vue'
import PaginationBar from '../components/PaginationBar.vue'
const { open, revision } = useOwnerWorkspace()
const day = ref(0),
  page = ref(1)
const { data, loading, error, reload } = useOwnerRead<OwnerOverview>(
  () => `${ownerApi}/overview?day=${day.value}&page=${page.value}&size=3`,
  revision,
  true,
)
const next = computed(() => data.value?.nextVisit)
const noTasks = computed(() => data.value && !data.value.pendingVisits &&
  !data.value.pendingOffers && data.value.bills?.pendingCount === 0)
watch(data, (value) => {
  if (value && page.value > 1 && !value.schedule.items.length)
    page.value = Math.max(1, Math.ceil(value.schedule.total / value.schedule.size))
})
function selectDay(value: number) {
  page.value = 1
  day.value = value
}
</script>
<template>
  <section class="ow-view">
    <header class="ow-page-heading">
      <h1>今日房务</h1>
      <span v-if="data" class="ow-date-line"
        ><OutlineIcon name="calendar" :size="17" /> {{ businessDate(data.today, { dateStyle: 'long' })
        }}<span />{{ businessDate(data.today, { weekday: 'long' }) }}</span
      >
      <RouterLink to="/owner/coupons" class="ow-coupon-link"><OutlineIcon name="ticket" :size="19" />优惠券活动</RouterLink>
    </header>
    <p v-if="error" class="ow-feedback" role="alert">
      {{ error }} <button @click="reload">重新加载工作台</button>
    </p>
    <p v-else-if="!data" class="ow-empty" role="status">正在读取接待和待办…</p>
    <template v-if="data">
      <div class="ow-dashboard-grid" :class="{ 'ow-compact': !next && noTasks }">
        <article class="ow-next-visit" aria-label="下一场看房">
          <div v-if="next" class="ow-next-copy">
            <span class="ow-next-label"
              ><OutlineIcon name="clock" :size="16" />下一场看房
              <b v-if="dayOf(next.startsAt) !== data.today">{{ monthDay(next.startsAt) }}</b></span
            >
            <time class="ow-hero-time" :datetime="next.startsAt">{{ ownerClock(next.startsAt) }}</time>
            <h2>{{ homeName(next.home) }}</h2>
            <p>{{ next.tenant }}<span v-if="next.home.address">·</span>{{ next.home.address }}</p>
            <button class="ow-hero-action" @click="open({ kind: 'visit', id: next.id })">
              查看接待安排 <OutlineIcon name="arrow" :size="16" />
            </button>
          </div>
          <div v-else class="ow-next-copy ow-no-visit">
            <span class="ow-next-label"><OutlineIcon name="clock" :size="16" />下一场看房</span>
            <h2>暂无待到场的预约</h2>
            <p v-if="noTasks">预约和报价都已处理，当前没有待收租金。</p>
            <p v-else>租客支付预约款后，接待时间会出现在这里。</p>
            <RouterLink to="/owner/bookings" class="ow-hero-action"
              >查看接待预约 <OutlineIcon name="arrow" :size="16"
            /></RouterLink>
          </div>
          <figure v-if="next">
            <OwnerHomePhoto :id="next.home.photoId" :title="next.home.title" />
            <figcaption v-if="next.home.city || next.home.district">
              <OutlineIcon name="pin" :size="13" />{{
                [next.home.city, next.home.district].filter(Boolean).join(' · ')
              }}
            </figcaption>
          </figure>
          <div v-else class="ow-quiet-calendar" aria-hidden="true">
            <OutlineIcon name="calendar" :size="78" />
          </div>
        </article>
        <section v-if="next || !noTasks" class="ow-pending-panel">
          <div class="ow-section-head">
            <h2>待我处理</h2>
            <span class="ow-task-count">{{ data.pendingOffers + data.pendingVisits }} 项</span>
          </div>
          <button v-if="data.firstOffer" class="ow-task-row" @click="open({ kind: 'offers' })">
            <span class="ow-task-count-big">{{ data.pendingOffers }}<small>份</small></span>
            <span class="ow-row-copy"
              ><strong>创作者报价待确认</strong
              ><small>最近来自{{ data.firstOffer.creator }} · {{ data.firstOffer.home.title }}</small></span
            ><OutlineIcon name="next" :size="16" />
          </button>
          <button
            v-if="data.firstRequest"
            class="ow-task-row"
            @click="
              open(
                data.pendingVisits === 1 ? { kind: 'visit', id: data.firstRequest.id } : { kind: 'requests' },
              )
            "
          >
            <span class="ow-task-count-big">{{ data.pendingVisits }}<small>组</small></span>
            <span class="ow-row-copy"
              ><strong>看房预约待确认</strong
              ><small
                ><time :datetime="data.firstRequest.startsAt"
                  >{{
                    dayOf(data.firstRequest.startsAt) === data.today
                      ? '今天'
                      : monthDay(data.firstRequest.startsAt)
                  }}
                  {{ ownerClock(data.firstRequest.startsAt) }}</time
                >
                · {{ data.firstRequest.home.title }}</small
              ></span
            ><OutlineIcon name="next" :size="16" />
          </button>
          <p v-if="!data.pendingOffers && !data.pendingVisits" class="ow-empty">当前待办已处理完。</p>
          <p v-if="data.bills?.pendingCount" class="ow-empty">待收租金 {{ data.bills.pendingCount }} 期，合计 {{ amount(data.bills.pendingFen) }}</p>
        </section>
        <section class="ow-schedule ow-panel" :aria-busy="loading">
          <div class="ow-section-head">
            <h2>接待日程</h2>
            <div class="ow-switcher" role="group" aria-label="日程日期">
              <button
                v-for="(label, index) in ['今天', '明天']"
                :key="label"
                :aria-pressed="day === index"
                @click="selectDay(index)"
              >
                {{ label }}
              </button>
            </div>
          </div>
          <p v-if="loading" class="ow-empty" role="status">正在读取日程…</p>
          <template v-else>
            <div v-if="data.schedule.items.length">
              <button
                v-for="v in data.schedule.items"
                :key="v.id"
                class="ow-visit-row"
                :class="{ 'ow-upcoming': v.status === 'PAID' }"
                @click="open({ kind: 'visit', id: v.id })"
              >
                <time :datetime="v.startsAt">{{ ownerClock(v.startsAt) }}</time
                ><span class="ow-track"><i /></span>
                <span class="ow-row-copy"
                  ><strong>{{ homeName(v.home) }}</strong
                  ><small>{{ [v.tenant, v.home.address].filter(Boolean).join(' · ') }}</small></span
                >
                <OwnerState :status="v.status" /><OutlineIcon name="next" :size="15" />
              </button>
            </div>
            <p v-else class="ow-empty">{{ day === 0 ? '今天' : '明天' }}暂无接待安排。</p>
            <PaginationBar
              :page="data.schedule.page"
              :size="data.schedule.size"
              :total="data.schedule.total"
              @change="page = $event"
            />
          </template>
          <RouterLink to="/owner/bookings" class="ow-panel-footer"
            >全部接待预约 <OutlineIcon name="arrow" :size="15"
          /></RouterLink>
        </section>
        <section class="ow-portfolio ow-panel">
          <div class="ow-section-head">
            <h2>我的房源</h2>
            <RouterLink to="/owner/properties" class="ow-small-link"
              >管理房源 <OutlineIcon name="arrow" :size="14"
            /></RouterLink>
          </div>
          <button
            v-for="h in data.homes"
            :key="h.propertyId"
            class="ow-home-row"
            @click="open({ kind: 'home', home: h })"
          >
            <OwnerHomePhoto :id="h.photoId" :title="h.title" /><span class="ow-row-copy"
              ><strong>{{ h.title }}</strong
              ><small>{{ homeLayout(h) }}</small></span
            >
            <span class="ow-home-price"
              >{{ h.rentFen == null ? '待报价' : '¥' + money(h.rentFen)
              }}<small v-if="h.rentFen != null">/ 月{{ h.units > 1 ? '起' : '' }}</small></span
            >
          </button>
          <p v-if="!data.homes.length" class="ow-empty">
            还没有房源。<RouterLink class="ow-inline-link" to="/owner/properties/new"
              >发布第一套房源</RouterLink
            >
          </p>
        </section>
      </div>
      <RouterLink class="ow-budget-strip" to="/owner/wallet">
        <span class="ow-budget-icon"><OutlineIcon name="wallet" :size="21" /></span
        ><span class="ow-strip-title">推广预算 <small>模拟资金</small></span>
        <span class="ow-strip-value"><small>可用</small>{{ amount(data.budget.availableFen) }}</span
        ><span class="ow-strip-value"><small>已预留</small>{{ amount(data.budget.frozenFen) }}</span>
        <span class="ow-strip-link">查看明细 <OutlineIcon name="arrow" :size="15" /></span>
      </RouterLink>
    </template>
  </section>
</template>

<style scoped>
.ow-view .ow-page-heading { flex-wrap:wrap; }
.ow-coupon-link { display:inline-flex; align-items:center; gap:8px; padding:0 16px; min-height:44px; border-radius:12px; background:var(--theme-action,#126c5e); color:white; font-size:15px; font-weight:600; margin-left:auto; }
.ow-coupon-link:hover { background:var(--theme-action-hover,#0d574b); }
@media(max-width:600px) { .ow-coupon-link { margin-left:0; } }
</style>
