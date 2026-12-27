<script setup lang="ts">
import { computed, ref, onBeforeUnmount } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ApiError, request, user } from '../api'
import { type Post } from '../journey'
import { money, type Property } from '../types'
import { unitPath } from '../unit-details'
import { useAccountPage } from '../use-account-page'
import { type Category, observeFavorites } from '../favorites'
import AccountSection from '../components/AccountSection.vue'
import OutlineIcon from '../components/OutlineIcon.vue'
import PaginationBar from '../components/PaginationBar.vue'

const route = useRoute(), router = useRouter()
const category = computed<Category>(() => route.query.tab === 'properties' ? 'properties' : 'posts')
const homes = computed(() => category.value === 'properties')
const { data, error, busy, load, move } = useAccountPage<Post | Property>(
  () => homes.value ? '/api/me/favorite-properties' : '/api/favorites',
)
const removing = ref<number>()
const issue = ref('')
const feedback = ref('')
const unavailable = ref(new Set<number>())
let live = true
onBeforeUnmount(() => { live = false })
const signal = observeFavorites(kind => { if (kind === category.value) void load() })

function select(tab: Category) {
  if (category.value !== tab) {
    feedback.value = issue.value = ''
    void router.replace({ query: { tab } })
  }
}
function toCard(item: Post | Property) {
  const base = {
    id: item.id, title: item.title, image: item.photoFileIds[0],
    area: [item.city, item.district, item.community].filter(Boolean).join(' · '),
  }
  if ('units' in item) {
    const eligible = item.units.filter(unit => unit.available === true)
    const units = eligible.length ? eligible : item.units
    const unit = [...units].sort((a,b) => a.monthlyRentFen - b.monthlyRentFen)[0]
    return { ...base,
      to: unit?.id ? unitPath(item.id, unit.id) : '/homes/' + item.id,
      label: item.rentalMode === 'ROOM' ? '分间出租' : '整租',
      status: eligible.length ? '可预约' : '已出租',
      rent: unit ? money(unit.monthlyRentFen) : '', from: units.length > 1,
      body: '', author: '',
    }
  }
  return { ...base, to: '/posts/' + item.id, body: item.body, author: item.authorUsername || '社区用户',
    rent: '', from: false, status: '', label: item.cooperationId ? '看房分享' : '' }
}
const cards = computed(() => data.value?.items.map(toCard) ?? [])
async function remove(id: number) {
  if (removing.value || busy.value) return
  removing.value = id
  const kind = category.value
  const identity = user.value?.id
  issue.value = feedback.value = ''
  try {
    await request(kind === 'posts' ? '/api/favorites/' + id : '/api/properties/' + id + '/favorite', { method: 'DELETE' })
    if (!live || identity !== user.value?.id) return
    signal(kind,id)
    if (category.value === kind) {
      feedback.value = '已取消收藏'
      await load()
    }
  } catch (e) {
    if (!live || identity !== user.value?.id || category.value !== kind) return
    if (e instanceof ApiError && [404, 410].includes(e.status)) {
      feedback.value = '内容已不可见，已更新收藏'
      await load()
    } else issue.value = (e as Error).message
  } finally { removing.value = undefined }
}
</script>
<template>
  <AccountSection title="我的收藏" :caption="data ? '共 ' + data.total + (homes ? ' 套房源' : ' 篇帖子') : ''">
    <div class="account-filters" role="group" aria-label="收藏分类">
      <button :aria-pressed="!homes" @click="select('posts')">帖子</button>
      <button :aria-pressed="homes" @click="select('properties')">房源</button>
      <span class="saved-feedback" role="status">{{ feedback }}</span>
    </div>
    <p v-if="issue" role="alert" class="alert">{{ issue }}</p>
    <div v-if="error" class="account-blank" role="alert">
      <h2>暂时无法读取收藏</h2><p>{{ error }}</p><button @click="load()">重试</button>
    </div>
    <p v-else-if="busy" role="status" class="empty-state">正在读取收藏…</p>
    <template v-else-if="data">
      <div v-if="cards.length" class="saved-grid">
        <article v-for="item in cards" :key="item.id" class="saved-card">
          <RouterLink :to="item.to" class="saved-link">
            <div v-if="item.image && !unavailable.has(item.image)" class="saved-photo">
              <img :src="'/api/files/' + item.image + '/content'" alt="" loading="lazy"
                @error="unavailable.add(item.image)" />
              <span v-if="item.label">{{ item.label }}</span>
            </div>
            <div v-else class="saved-quote">
              <OutlineIcon :name="homes ? 'home' : 'file'" :size="22" />
              <p>{{ item.body || item.area || '暂无图片' }}</p>
            </div>
            <div class="saved-info">
              <h2>{{ item.title }}</h2>
              <p v-if="item.area"><OutlineIcon name="pin" :size="15" />{{ item.area }}</p>
              <p v-if="!homes && item.image" class="saved-excerpt">{{ item.body }}</p>
              <div v-if="homes" class="saved-rent">
                <strong>¥{{ item.rent }}</strong><span>/ 月{{ item.from ? '起' : '' }}</span>
                <span class="saved-availability">{{ item.status }}</span>
              </div>
              <div v-else class="saved-author">{{ item.author }}</div>
            </div>
          </RouterLink>
          <button class="saved-remove" :disabled="!!removing" :aria-label="'取消收藏' + item.title"
            title="取消收藏" @click="remove(item.id)"><OutlineIcon name="star" :size="21" /></button>
        </article>
      </div>
      <div v-else class="account-blank">
        <OutlineIcon name="star" :size="36" /><h2>还没有收藏{{ homes ? '房源' : '帖子' }}</h2>
        <p>在详情页点亮星标，就能在这里找到它。</p>
        <RouterLink class="button" :to="homes ? '/find' : '/'">{{ homes ? '去找房' : '逛逛社区' }}</RouterLink>
      </div>
      <PaginationBar :page="data.page" :size="data.size" :total="data.total" @change="move" />
    </template>
  </AccountSection>
</template>
<style scoped>
.saved-feedback { color:var(--green); margin-left:6px; }
.saved-grid { display:grid; grid-template-columns:repeat(auto-fill,minmax(min(292px,100%),1fr)); gap:22px; }
.saved-card { display:flex; position:relative; border:1px solid var(--line); border-radius:17px; background:var(--paper); min-width:0; }
.saved-link { width:100%; display:flex; flex-direction:column; overflow:hidden; border-radius:inherit; }
.saved-link:hover h2 { color:var(--green); text-decoration:underline; text-underline-offset:4px; }
.saved-photo,.saved-quote { position:relative; aspect-ratio:16/9; overflow:hidden; background:var(--theme-raised,#e6eee6); }
.saved-photo img { width:100%; height:100%; object-fit:cover; }
.saved-photo span { position:absolute; left:13px; bottom:13px; background:#0e302ad9; color:white; padding:3px 10px; border-radius:6px; font-size:13px; }
.saved-quote { padding:20px 25px; color:var(--green); }
.saved-card:nth-child(even) .saved-quote { background:var(--theme-raised,#f1ecdc); }
.saved-quote p { margin:10px 0; font-size:17px; line-height:1.7; font-weight:500; display:-webkit-box; -webkit-line-clamp:3; -webkit-box-orient:vertical; overflow:hidden; overflow-wrap:anywhere; }
.saved-info { flex:1; padding:16px 18px 18px; display:flex; flex-direction:column; }
.saved-info h2 { margin:0; font-size:18px; line-height:1.55; overflow:hidden; overflow-wrap:anywhere; display:-webkit-box; -webkit-line-clamp:2; -webkit-box-orient:vertical; }
.saved-info p { display:flex; gap:5px; align-items:center; font-size:13px; color:var(--theme-muted,#596d62); margin:6px 0; overflow-wrap:anywhere; }
.saved-info p svg { flex-shrink:0; }
.saved-info .saved-excerpt { display:block; white-space:nowrap; overflow:hidden; text-overflow:ellipsis; font-size:14px; }
.saved-author,.saved-rent { margin-top:auto; padding-top:14px; color:var(--theme-muted,#607268); }
.saved-author::before { content:'@'; margin-right:2px; }
.saved-rent { display:flex; align-items:baseline; gap:4px; }
.saved-rent strong { font-size:22px; color:var(--green); }
.saved-availability { margin-left:auto; font-size:13px; color:var(--ink); }
.saved-remove { position:absolute; top:12px; right:12px; background:var(--paper); border:1px solid var(--line); width:44px; height:44px; border-radius:50%; padding:0; color:var(--theme-warning,#916415); }
.saved-remove :deep(path) { fill:var(--theme-warning,#e4ae42); }
.saved-remove:hover { background:var(--cream); }
@media(max-width:680px) { .saved-grid {grid-template-columns:1fr; gap:16px;} }
</style>
