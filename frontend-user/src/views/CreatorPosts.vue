<script setup lang="ts">
import { computed, ref } from 'vue'
import { useRoute } from 'vue-router'
import { post } from '../api'
import {
  useCreatorQuery,
  dateOnly,
  clockOnly,
  statusLabel,
  statusTone,
  type ContentPage,
  type ManagedContent,
} from '../creator-management'
import CreatorPostCover from '../components/CreatorPostCover.vue'
import CreatorPager from '../components/CreatorPager.vue'
import CreatorDrawer from '../components/CreatorDrawer.vue'
import OutlineIcon from '../components/OutlineIcon.vue'
const route = useRoute(),
  status = ref('all'),
  kind = ref('promotion'),
  days = ref('0'),
  search = ref(''),
  keyword = ref('')
const url = computed(
  () =>
    `/api/creator/content?${new URLSearchParams({ status: status.value, kind: kind.value, days: days.value, keyword: keyword.value })}`,
)
const { data, loading, error, load } = useCreatorQuery<ContentPage>(url, (value) => value.posts)
const selected = ref<ManagedContent | null>(null),
  acting = ref(false),
  actionError = ref(''),
  notice = ref('')
const tabs = [
  { id: 'all', label: '全部内容' },
  { id: 'PUBLIC', label: '已发布' },
  { id: 'HIDDEN', label: '已下架' },
]
function open(item: ManagedContent) {
  selected.value = item
  actionError.value = ''
}
function searchContent() {
  if (keyword.value === search.value.trim()) void load(1)
  else keyword.value = search.value.trim()
}
async function hide() {
  if (!selected.value || acting.value) return
  acting.value = true
  actionError.value = ''
  try {
    await post(`/api/posts/${selected.value.post.id}/hide`, {
      version: selected.value.post.version,
      reason: '作者在创作者工作台主动下架帖子',
    })
    selected.value = null
    notice.value = '帖子已下架'
    await load()
  } catch (e) {
    actionError.value = (e as Error).message
  } finally {
    acting.value = false
  }
}
</script>
<template>
  <section class="cm-page" aria-label="内容管理">
    <header class="cw-page-heading">
      <div>
        <h1>内容管理</h1>
        <p>每一篇真实分享，都值得认真经营。</p>
      </div>
      <RouterLink to="/creator/publish" class="cm-button primary"
        ><OutlineIcon name="plus" :size="16" />发布推广帖</RouterLink
      >
    </header>
    <p v-if="route.query.published" class="cm-notice" role="status">
      推广帖发布成功。<RouterLink :to="`/posts/${route.query.published}`" target="_blank" rel="noopener"
        >查看帖子</RouterLink
      >
    </p>
    <p v-if="notice" class="cm-notice" role="status">{{ notice }}</p>
    <p v-if="error" class="cw-error" role="alert">{{ error }}<button @click="load()">重新加载内容</button></p>
    <section class="cm-sheet" :aria-busy="loading">
      <div class="cm-toolbar">
        <div class="cm-tabs" aria-label="发布状态">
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
      </div>
      <form class="cm-filter-bar" @submit.prevent="searchContent">
        <div class="cm-filter-left">
          <select v-model="kind" aria-label="内容类型">
            <option value="promotion">推广帖</option>
            <option value="normal">普通帖</option>
            <option value="all">全部类型</option></select
          ><select v-model="days" aria-label="发布时间">
            <option value="0">全部时间</option>
            <option value="7">最近 7 天</option>
            <option value="30">最近 30 天</option>
            <option value="90">最近 90 天</option>
          </select>
        </div>
        <label class="cm-search"
          ><button aria-label="搜索内容"><OutlineIcon name="search" :size="17" /></button
          ><input
            v-model="search"
            type="search"
            maxlength="100"
            placeholder="搜索标题、帖子编号"
            aria-label="搜索标题、帖子编号"
            @search="searchContent"
        /></label>
      </form>
      <div class="cm-table-wrap">
        <table class="cm-content-table">
          <colgroup>
            <col style="width: 45%" />
            <col style="width: 24%" />
            <col style="width: 12%" />
            <col style="width: 9%" />
            <col style="width: 10%" />
          </colgroup>
          <thead>
            <tr>
              <th>内容</th>
              <th>关联房源</th>
              <th>发布时间</th>
              <th>发布状态</th>
              <th class="cm-right">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr
              v-for="item in data?.posts.items"
              :key="item.post.id"
              :class="{ 'cm-unit-unavailable': item.property?.available === false }"
            >
              <td>
                <div class="cm-content-cell">
                  <div class="cm-cover">
                    <CreatorPostCover :post="item.post" /><span
                      v-if="item.imageSource !== 'TEXT'"
                      class="cm-cover-label"
                      >{{ item.imageSource === 'POST' ? '帖子图' : '房源图' }}</span
                    >
                  </div>
                  <div class="cm-post-copy">
                    <h3 :title="item.post.title">
                      <RouterLink
                        v-if="item.post.status === 'PUBLIC'"
                        :to="`/posts/${item.post.id}`"
                        target="_blank"
                        rel="noopener"
                        >{{ item.post.title }}</RouterLink
                      ><span v-else>{{ item.post.title }}</span>
                    </h3>
                    <div class="cm-post-sub">
                      <span class="cm-type-label">{{ item.post.cooperationId ? '推广帖' : '普通帖' }}</span>
                      <div class="cm-engagement">
                        <span aria-label="点赞"
                          ><OutlineIcon name="heart" :size="13" />{{ item.likeCount }}</span
                        ><span aria-label="收藏"
                          ><OutlineIcon name="star" :size="13" />{{ item.favoriteCount }}</span
                        ><span aria-label="评论"
                          ><OutlineIcon name="message" :size="13" />{{ item.commentCount }}</span
                        >
                      </div>
                    </div>
                  </div>
                </div>
              </td>
              <td>
                <template v-if="item.property">
                  <p class="cm-cell-title" :title="item.property.title">
                    {{ item.property.title }} · {{ item.property.unitName }}
                  </p>
                  <div class="cm-property-states">
                    <span v-if="item.property.available === false" class="cm-unit-status">
                      {{ item.property.unavailableReason === 'RENTED' ? '已出租' : '暂不可用' }}
                    </span>
                    <span
                      v-if="item.authorizationStatus"
                      class="cm-cell-sub"
                      :class="{ 'cm-green': item.authorizationStatus === 'ACTIVE' }"
                    >
                      {{
                        item.authorizationStatus === 'ACTIVE'
                          ? '授权有效'
                          : `合作${statusLabel(item.authorizationStatus)}`
                      }}
                    </span>
                  </div>
                </template>
                <span v-else class="cm-muted">普通生活分享</span>
              </td>
              <td class="cm-date">
                {{ dateOnly(item.post.createdAt)
                }}<span class="cm-cell-sub">{{ clockOnly(item.post.createdAt) }}</span>
              </td>
              <td>
                <span class="cm-status" :class="statusTone(item.post.status)">{{
                  statusLabel(item.post.status)
                }}</span>
              </td>
              <td>
                <div class="cm-actions">
                  <RouterLink
                    v-if="item.post.status === 'PUBLIC'"
                    class="cm-text-link"
                    :to="`/posts/${item.post.id}`"
                    target="_blank"
                    rel="noopener"
                    >查看</RouterLink
                  ><button v-else class="cm-text-link" @click="open(item)">详情</button
                  ><button v-if="item.post.status === 'PUBLIC'" class="cm-secondary-link" @click="open(item)">
                    下架
                  </button>
                </div>
              </td>
            </tr>
          </tbody>
        </table>
        <p v-if="!data?.posts.items.length" class="cm-empty">
          {{ loading ? '正在读取内容…' : error ? '内容暂不可用，请重试' : '暂无符合条件的内容'
          }}<RouterLink v-if="!loading && !error" to="/creator/publish" class="cm-text-link"
            >发布推广帖</RouterLink
          >
        </p>
      </div>
      <CreatorPager v-if="data" v-bind="data.posts" :busy="loading" @change="load" />
    </section>
    <p class="cm-footnote">
      <OutlineIcon name="help" :size="14" />推广帖图片可选；没有上传图片时使用公开房源照片，均无图则展示文字。
    </p>
    <CreatorDrawer
      :open="!!selected"
      :title="selected?.post.status === 'PUBLIC' ? '下架帖子' : '内容详情'"
      :busy="acting"
      @close="selected = null"
      ><template v-if="selected"
        ><h3>{{ selected.post.title }}</h3>
        <p class="cm-body-copy">{{ selected.post.body }}</p>
        <p class="cm-footnote">
          {{
            selected.post.status === 'PUBLIC'
              ? '下架后不再公开展示，已有合作与历史来源记录保留。'
              : '此帖已下架，内容仅在本人管理页面展示。'
          }}
        </p>
        <p v-if="actionError" role="alert" class="cw-error">{{ actionError }}</p></template
      ><template #footer
        ><button class="cm-button" :disabled="acting" @click="selected = null">取消</button
        ><button
          v-if="selected?.post.status === 'PUBLIC'"
          class="cm-button primary"
          :disabled="acting"
          @click="hide"
        >
          {{ acting ? '正在下架…' : '确认下架' }}
        </button></template
      ></CreatorDrawer
    >
  </section>
</template>
