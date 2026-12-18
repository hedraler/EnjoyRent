<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { post, request, user } from '../api'
import { localTime, money } from '../types'
import type { Post } from '../journey'
import type { CreatorOverview } from '../creator-workspace'
import OutlineIcon from '../components/OutlineIcon.vue'
import CreatorPostCover from '../components/CreatorPostCover.vue'
import PaginationBar from '../components/PaginationBar.vue'
const data = ref<CreatorOverview | null>(null),
  filter = ref('all'),
  busy = ref(false),
  error = ref(''),
  acting = ref<number | null>(null)
let run = 0
const today = new Intl.DateTimeFormat('zh-CN', {
  timeZone: 'Asia/Shanghai',
  year: 'numeric',
  month: 'long',
  day: 'numeric',
  weekday: 'long',
}).format(new Date())
async function load(kind = filter.value, page = 1) {
  const current = ++run
  busy.value = true
  error.value = ''
  try {
    const value = await request<CreatorOverview>(`/api/creator/overview?kind=${kind}&page=${page}&size=3`)
    if (current !== run) return
    if (!value.posts.items.length && value.posts.total > 0 && page > 1)
      return await load(kind, Math.ceil(value.posts.total / 3))
    data.value = value
    filter.value = kind
  } catch (e) {
    if (current === run) error.value = (e as Error).message
  } finally {
    if (current === run) busy.value = false
  }
}
async function hide(item: Post) {
  if (acting.value !== null) return
  acting.value = item.id
  error.value = ''
  try {
    await post(`/api/posts/${item.id}/hide`, {
      version: item.version,
      reason: '作者在创作者工作台主动下架帖子',
    })
    await load(filter.value, data.value?.posts.page || 1)
  } catch (e) {
    error.value = (e as Error).message
  } finally {
    acting.value = null
  }
}
onMounted(() => load())
onBeforeUnmount(() => {
  run++
})
</script>
<template>
  <section class="cw-overview" aria-label="创作者概览">
    <header class="cw-page-heading">
      <div>
        <h1>你好，{{ user?.username }}</h1>
        <p>查看近期发布、合作进度和推荐收益。</p>
      </div>
      <div class="cw-date">
        <strong>{{ today }}</strong>北京时间
      </div>
    </header>
    <p v-if="error" class="cw-error" role="alert">
      {{ error }} <button @click="load(filter, data?.posts.page || 1)">重新加载概览</button>
    </p>
    <p v-if="busy && !data" class="cw-empty" role="status">正在读取工作台…</p>
    <template v-if="data">
      <div class="cw-stats">
        <article class="cw-stat">
          <div class="cw-stat-label">已发布内容<OutlineIcon name="file" class="cw-icon" /></div>
          <div class="cw-stat-value">{{ data.stats.publishedCount }}</div>
          <div class="cw-stat-note">
            普通帖 {{ data.stats.normalCount }} 篇 · 推广帖 {{ data.stats.promotionCount }} 篇
          </div>
        </article>
        <article class="cw-stat">
          <div class="cw-stat-label">有效合作<OutlineIcon name="cooperation" class="cw-icon" /></div>
          <div class="cw-stat-value">{{ data.stats.activeCooperations }}</div>
          <div class="cw-stat-note">
            <span>{{ data.stats.expiringCooperations }} 项</span> 即将到期
          </div>
        </article>
        <article class="cw-stat">
          <div class="cw-stat-label">待确认报价<OutlineIcon name="clock" class="cw-icon" /></div>
          <div class="cw-stat-value">{{ data.stats.pendingOffers }}</div>
          <div class="cw-stat-note">等待房东确认合作</div>
        </article>
        <article class="cw-stat">
          <div class="cw-stat-label">
            <span>累计推荐收益<em>模拟资金</em></span
            ><OutlineIcon name="chart" class="cw-icon" />
          </div>
          <div class="cw-stat-value cw-emphasis">
            <span class="cw-unit">¥</span>{{ money(data.stats.settledNetFen) }}
          </div>
          <div class="cw-stat-note">已结算净额 · 已扣除冲正</div>
        </article>
      </div>
      <div class="cw-overview-grid">
        <div>
          <section class="cw-panel">
            <div class="cw-panel-head">
              <h2>最近发布</h2>
              <RouterLink to="/creator/posts" class="cw-link"
                >管理全部内容<OutlineIcon name="arrow" class="cw-icon"
              /></RouterLink>
            </div>
            <div class="cw-tabs" role="tablist" aria-label="内容类型">
              <button
                class="cw-tab"
                :class="{ active: filter === 'all' }"
                role="tab"
                :aria-selected="filter === 'all'"
                :disabled="busy"
                @click="load('all')"
              >
                全部内容<span>{{ data.stats.publishedCount }}</span></button
              ><button
                class="cw-tab"
                :class="{ active: filter === 'normal' }"
                role="tab"
                :aria-selected="filter === 'normal'"
                :disabled="busy"
                @click="load('normal')"
              >
                普通帖<span>{{ data.stats.normalCount }}</span></button
              ><button
                class="cw-tab"
                :class="{ active: filter === 'promotion' }"
                role="tab"
                :aria-selected="filter === 'promotion'"
                :disabled="busy"
                @click="load('promotion')"
              >
                推广帖<span>{{ data.stats.promotionCount }}</span>
              </button>
            </div>
            <div class="cw-post-list" :aria-busy="busy">
              <article v-for="item in data.posts.items" :key="item.post.id" class="cw-post-row">
                <CreatorPostCover :post="item.post" />
                <div class="cw-post-details">
                  <h3 class="cw-post-title">
                    <RouterLink :to="`/posts/${item.post.id}`" target="_blank" rel="noopener">{{
                      item.post.title
                    }}</RouterLink>
                  </h3>
                  <div class="cw-post-meta">
                    <span class="cw-tag" :class="{ green: item.post.cooperationId }">{{
                      item.post.cooperationId ? '推广帖' : '普通帖'
                    }}</span
                    ><time :datetime="item.post.createdAt">{{ localTime(item.post.createdAt) }}&nbsp;发布</time>
                  </div>
                  <div class="cw-post-counts">
                    <span><OutlineIcon name="heart" class="cw-icon" />{{ item.likeCount }}</span
                    ><span><OutlineIcon name="star" class="cw-icon" />{{ item.favoriteCount }}</span
                    ><span><OutlineIcon name="message" class="cw-icon" />{{ item.commentCount }}</span>
                  </div>
                </div>
                <span class="cw-post-status"><i class="cw-dot"></i>已发布</span>
                <details class="cw-post-menu">
                  <summary :aria-label="`帖子操作：${item.post.title}`">
                    <OutlineIcon name="ellipsis" :size="20" />
                  </summary>
                  <div>
                    <RouterLink :to="`/posts/${item.post.id}`" target="_blank" rel="noopener"
                      >查看帖子</RouterLink
                    ><button :disabled="acting !== null" @click="hide(item.post)">下架帖子</button>
                  </div>
                </details>
              </article>
              <p v-if="!data.posts.items.length" class="cw-empty">
                {{
                  filter === 'promotion'
                    ? '还没有公开的推广帖'
                    : filter === 'normal'
                      ? '还没有公开的普通帖'
                      : '还没有发布内容，开始你的第一篇分享吧。'
                }}
              </p>
            </div>
            <PaginationBar
              :page="data.posts.page"
              :size="data.posts.size"
              :total="data.posts.total"
              @change="load(filter, $event)"
            />
            <RouterLink to="/creator/posts" class="cw-all-posts">查看全部内容</RouterLink>
          </section>
          <section class="cw-cooperation-summary">
            <div class="cw-cooperation-mark"><OutlineIcon name="cooperation" class="cw-icon" /></div>
            <div>
              <h3>让你的分享，连接更多好房</h3>
              <p>查看合作授权与报价，为下一篇推广做好准备。</p>
            </div>
            <RouterLink to="/creator/cooperations" class="cw-link"
              >查看我的合作<OutlineIcon name="arrow" class="cw-icon"
            /></RouterLink>
          </section>
        </div>
        <div class="cw-aside-stack">
          <section class="cw-panel">
            <div class="cw-panel-head">
              <div class="cw-todo-header">
                <h2>合作提醒</h2>
                <span class="cw-count-label">{{
                  data.stats.expiringCooperations + data.stats.pendingOffers
                }}</span>
              </div>
            </div>
            <div class="cw-todo-list">
              <RouterLink v-if="data.stats.expiringCooperations" class="cw-todo" to="/creator/cooperations"
                ><span class="cw-todo-mark warm"><OutlineIcon name="clock" class="cw-icon" /></span>
                <div>
                  <h3>{{ data.stats.expiringCooperations }} 项合作将在 3 天内到期</h3>
                  <p>查看授权详情，及时安排推广</p>
                </div>
                <OutlineIcon name="next" class="cw-icon cw-arrow" /></RouterLink
              ><RouterLink v-if="data.stats.pendingOffers" class="cw-todo" to="/creator/cooperations"
                ><span class="cw-todo-mark"><OutlineIcon name="cooperation" class="cw-icon" /></span>
                <div>
                  <h3>{{ data.stats.pendingOffers }} 份报价等待房东确认</h3>
                  <p>查看报价与授权进度</p>
                </div>
                <OutlineIcon name="next" class="cw-icon cw-arrow"
              /></RouterLink>
              <p v-if="!data.stats.expiringCooperations && !data.stats.pendingOffers" class="cw-empty">
                暂无合作提醒
              </p>
            </div>
          </section>
          <section class="cw-create-note">
            <div class="cw-eyebrow">创 作 小 贴 士</div>
            <OutlineIcon name="leaf" class="cw-icon cw-sprout" />
            <h3>好的分享，<br />从真实体验开始。</h3>
            <p>聊聊房间的采光、周边的便利，<br />也说说住在这里的小小感受。</p>
            <RouterLink class="cw-link" to="/creator/publish"
              >写一篇推广帖<OutlineIcon name="arrow" class="cw-icon"
            /></RouterLink>
          </section>
          <div class="cw-rule-note">
            <OutlineIcon name="shield" class="cw-icon" />推广内容需关联有效合作，并标明推广身份。
          </div>
        </div>
      </div>
    </template>
  </section>
</template>
