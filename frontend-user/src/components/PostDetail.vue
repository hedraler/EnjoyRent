<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { post, request, user } from '../api'
import { type Post } from '../journey'
import { localTime } from '../types'
import OutlineIcon from './OutlineIcon.vue'
import { rememberView, viewerScope } from '../browsing'
const props = defineProps<{ id: number }>()
const router = useRouter(),
  item = ref<Post | null>(null),
  error = ref(''),
  busy = ref(false),
  notice = ref(''),
  photo = ref(0)
let alive = true
async function load() {
  const account = viewerScope()
  try {
    const data = await request<Post>(`/api/posts/${props.id}`, {}, false)
    if (alive && account === viewerScope()) {
      item.value = data
      void rememberView('posts', data.id, account)
    }
  } catch (e) {
    if (alive) error.value = (e as Error).message
  }
}
/** 写操作先登录；推广来源只在主动打开有效房源卡时记录。 */
async function act(kind: 'favorite' | 'contact' | 'card') {
  if (!item.value || busy.value) return
  if (!user.value) {
    void router.push({ path: '/login', query: { redirect: `/posts/${props.id}` } })
    return
  }
  busy.value = true
  error.value = ''
  try {
    if (kind === 'favorite') {
      await request(`/api/favorites/${props.id}`, { method: 'PUT' })
      notice.value = '已加入帖子收藏'
    }
    if (kind === 'contact') {
      await post('/api/conversations', { contextType: 'POST', contextId: props.id })
      await router.push('/messages')
    }
    if (kind === 'card') {
      await post(`/api/posts/${props.id}/touch`, {})
      await router.push(`/homes/${item.value.propertyId}`)
    }
  } catch (e) {
    if (alive) error.value = (e as Error).message
  } finally {
    if (alive) busy.value = false
  }
}
onMounted(load)
onBeforeUnmount(() => {
  alive = false
})
</script>
<template>
  <div v-if="item" class="user-post-detail">
    <div class="user-post-media">
      <img
        v-if="item.photoFileIds.length"
        :src="`/api/files/${item.photoFileIds[photo]}/content`"
        alt="帖子图片"
      />
      <div v-else class="feed-text-cover">
        <OutlineIcon name="file" :size="48" />
        <p>租住生活 · 文字分享</p>
      </div>
      <div v-if="item.photoFileIds.length > 1" class="user-post-thumbs">
        <button
          v-for="(id, index) in item.photoFileIds"
          :key="id"
          :aria-label="`查看第${index + 1}张图片`"
          @click="photo = index"
        >
          <img :src="`/api/files/${id}/content`" alt="" />
        </button>
      </div>
    </div>
    <div class="user-post-copy">
      <header>
        <span class="feed-promotion" v-if="item.cooperationId">合作推广</span
        ><strong>用户 #{{ item.authorUserId }}</strong
        ><time>{{ localTime(item.createdAt) }}</time>
      </header>
      <article>
        <h1>{{ item.title }}</h1>
        <p class="description">{{ item.body }}</p>
        <button v-if="item.cardActive" class="secondary" :disabled="busy" @click="act('card')">
          查看关联好房
        </button>
        <p v-else-if="item.cooperationId" class="muted">推广合作已结束，房源卡停止新推广。</p>
      </article>
      <p v-if="error" role="alert" class="alert">{{ error }}</p>
      <p v-if="notice" role="status">{{ notice }}</p>
      <footer>
        <button :disabled="busy" @click="act('favorite')">
          <OutlineIcon name="star" :size="18" />收藏帖子</button
        ><button
          v-if="item.authorUserId !== user?.id"
          class="secondary"
          :disabled="busy"
          @click="act('contact')"
        >
          <OutlineIcon name="message" :size="18" />咨询作者
        </button>
      </footer>
    </div>
  </div>
  <div v-else class="browse-state">
    <p v-if="error" role="alert">{{ error }}</p>
    <p v-else role="status">正在读取帖子…</p>
    <button v-if="error" class="secondary" @click="load">重新加载帖子</button>
  </div>
</template>
