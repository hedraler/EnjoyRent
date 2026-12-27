<script setup lang="ts">
import '../user-home.css'
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { post, request, user } from '../api'
import { emptyPage } from '../journey'
import type { Page } from '../types'
import type { HomePost, UserHome } from '../user-home'
import type { PostSocial } from '../sharing'
import {contactLocation,workspaceOf} from '../chat-workspace'
import type { FollowState } from '../social'
import UserAvatar from './UserAvatar.vue'
import { membershipLabel } from '../personal-profile'
import OutlineIcon from './OutlineIcon.vue'
import FollowButton from './FollowButton.vue'
import ProfilePostCard from './ProfilePostCard.vue'
import PaginationBar from './PaginationBar.vue'
import PostDetail from './PostDetail.vue'

const props = defineProps<{ userId: number }>()
const router = useRouter(), workspace=workspaceOf(useRoute())
const isSelf = computed(() => Boolean(user.value && user.value.id === props.userId))
const profile = ref<UserHome | null>(null),
  posts = ref(emptyPage<HomePost>()),
  tab = ref<'posts' | 'likes'>('posts')
const profileBusy = ref(false),
  postsBusy = ref(false),
  profileError = ref(''),
  postsError = ref(''),
  actionError = ref(''),
  notice = ref('')
const acting = ref<number | null>(null),
  contacting = ref(false),
  copiedUrl = ref('')
const dialog = ref<HTMLDialogElement | null>(null),
  selected = ref<number | null>(null),
  more = ref<HTMLDetailsElement | null>(null)
const grid = ref<HTMLElement | null>(null),
  columnCount = ref(5)
const columns = computed(() => {
  const groups: HomePost[][] = Array.from({ length: columnCount.value }, () => [])
  posts.value.items.forEach((item, index) => groups[index % columnCount.value]!.push(item))
  return groups.filter((group) => group.length)
})
let alive = true,
  epoch = 0,
  listRun = 0,
  attemptedPage = 1
const heading = computed(() => profile.value?.displayName || profile.value?.username || '')
const listLabel = computed(() =>
  tab.value === 'likes' ? '点赞的帖子' : isSelf.value ? '我的帖子' : '公开帖子',
)
function login() {
  void router.push({ path: '/login', query: { redirect: `/users/${props.userId}` } })
}
/** 头部与卡片独立读取，列表失败不会丢失已经成功读取的资料。 */
async function loadProfile() {
  const current = epoch
  profileBusy.value = true
  profileError.value = ''
  try {
    if (!Number.isSafeInteger(props.userId) || props.userId <= 0) throw new Error('用户不存在')
    const value = await request<UserHome>(`/api/users/${props.userId}/home`, {}, false)
    if (alive && current === epoch) profile.value = value
  } catch (e) {
    if (alive && current === epoch) profileError.value = (e as Error).message
  } finally {
    if (alive && current === epoch) profileBusy.value = false
  }
}
/** 点赞列表始终调用本人接口，外部主页没有目标账号点赞历史入口。 */
async function loadPosts(page = 1) {
  const current = ++listRun
  attemptedPage = page
  postsBusy.value = true
  postsError.value = ''
  const endpoint =
    tab.value === 'likes' && isSelf.value
      ? '/api/me/liked-posts'
      : isSelf.value
        ? '/api/me/home/posts'
        : `/api/users/${props.userId}/home/posts`
  try {
    if (!Number.isSafeInteger(props.userId) || props.userId <= 0) throw new Error('用户不存在')
    const value = await request<Page<HomePost>>(`${endpoint}?page=${page}&size=15`, {}, Boolean(user.value))
    if (alive && current === listRun) {
      if (!value.items.length && value.total > 0 && page > 1)
        return await loadPosts(Math.ceil(value.total / 15))
      posts.value = value
    }
  } catch (e) {
    if (alive && current === listRun) postsError.value = (e as Error).message
  } finally {
    if (alive && current === listRun) postsBusy.value = false
  }
}
function switchTab(value: 'posts' | 'likes') {
  if (value === tab.value || (value === 'likes' && !isSelf.value)) return
  tab.value = value
  posts.value = emptyPage()
  actionError.value = ''
  void loadPosts()
}
function followChanged(value: FollowState) {
  if (profile.value)
    profile.value.followerCount = Math.max(0, profile.value.followerCount + (value.following ? 1 : -1))
}
/** 只打开会话，不发送问候或帖子消息；数据库以用户对复用主页私信。 */
async function contact() {
  if (!user.value) return login()
  if (isSelf.value || contacting.value) return
  const current = epoch
  contacting.value = true
  actionError.value = ''
  try {
    const destination=await contactLocation(workspace,'USER',props.userId)
    if(alive && current===epoch) await router.push(destination)
  } catch (e) {
    if (alive && current === epoch) actionError.value = (e as Error).message
  } finally {
    if (alive && current === epoch) contacting.value = false
  }
}
async function copyHome() {
  const url = new URL(`/users/${props.userId}`, location.origin).href
  try {
    await navigator.clipboard.writeText(url)
    notice.value = '主页链接已复制'
    more.value?.removeAttribute('open')
  } catch {
    copiedUrl.value = url
    notice.value = '请选中链接复制'
  }
}
/** 以服务器响应更新点赞数；在点赞栏目取消后重新分页，避免漏项。 */
async function like(item: HomePost) {
  if (!user.value) return login()
  if (acting.value !== null) return
  const current = epoch
  acting.value = item.id
  actionError.value = ''
  try {
    const value = await request<PostSocial>(`/api/posts/${item.id}/like`, {
      method: item.liked ? 'DELETE' : 'PUT',
    })
    if (!alive || current !== epoch) return
    if (tab.value === 'likes' && !value.liked)
      await loadPosts(
        posts.value.items.length === 1 && posts.value.page > 1 ? posts.value.page - 1 : posts.value.page,
      )
    else
      posts.value.items = posts.value.items.map((row) =>
        row.id === item.id ? { ...row, liked: value.liked, likeCount: value.likeCount } : row,
      )
  } catch (e) {
    if (alive && current === epoch) actionError.value = (e as Error).message
  } finally {
    if (alive && current === epoch) acting.value = null
  }
}
/** 保留普通用户管理本人帖子的能力，下架仅调用既有作者权限接口。 */
async function hide(item: HomePost) {
  if (!isSelf.value || acting.value !== null) return
  const current = epoch
  acting.value = item.id
  actionError.value = ''
  try {
    await post(`/api/posts/${item.id}/hide`, { version: item.version, reason: '作者主动下架本人帖子' })
    if (alive && current === epoch) await loadPosts(posts.value.page)
  } catch (e) {
    if (alive && current === epoch) actionError.value = (e as Error).message
  } finally {
    if (alive && current === epoch) acting.value = null
  }
}
function open(id: number) {
  selected.value = id
  dialog.value?.showModal()
}
function close() {
  dialog.value?.close()
  selected.value = null
}
function finishReading() {
  close()
  void loadPosts(posts.value.page)
}
function outside(event: Event) {
  if (more.value && !more.value.contains(event.target as Node)) more.value.open = false
}
function escape(event: KeyboardEvent) {
  if (event.key === 'Escape' && more.value?.open) {
    more.value.open = false
    more.value.querySelector('summary')?.focus()
  }
}
watch(
  () => [props.userId, isSelf.value],
  () => {
    epoch++
    listRun++
    profile.value = null
    posts.value = emptyPage()
    tab.value = 'posts'
    actionError.value = ''
    notice.value = ''
    copiedUrl.value = ''
    acting.value = null
    contacting.value = false
    close()
    void loadProfile()
    void loadPosts()
  },
  { immediate: true },
)
watch(
  grid,
  (element, _previous, onCleanup) => {
    if (!element) return
    const columnsForWidth = () => Math.max(1, Math.min(5, Math.floor((element.clientWidth + 24) / 224)))
    columnCount.value = columnsForWidth()
    let frame: number | undefined
    const observer = new ResizeObserver(() => {
      // 重排会改变容器高度。在下一帧更新列数，避免在同一轮尺寸通知中再次改动容器。
      if (frame !== undefined || columnCount.value === columnsForWidth()) return
      frame = requestAnimationFrame(() => {
        frame = undefined
        columnCount.value = columnsForWidth()
      })
    })
    observer.observe(element)
    onCleanup(() => {
      observer.disconnect()
      if (frame !== undefined) cancelAnimationFrame(frame)
    })
  },
  { flush: 'post' },
)
onMounted(() => {
  document.addEventListener('pointerdown', outside)
  document.addEventListener('keydown', escape)
})
onBeforeUnmount(() => {
  alive = false
  epoch++
  listRun++
  document.removeEventListener('pointerdown', outside)
  document.removeEventListener('keydown', escape)
  close()
})
</script>
<template>
  <section class="user-home-page" :aria-label="isSelf ? '本人主页' : '他人主页'">
    <header v-if="profile" class="user-home-header">
      <UserAvatar
        class="user-home-avatar"
        :user-id="profile.userId"
        :photo-file-id="profile.avatarFileId"
        :name="profile.username || profile.displayName"
      />
      <div class="user-home-info">
        <div class="user-home-title-row">
          <div class="home-display"><h1>{{ heading }}</h1>
            <span v-if="profile.membershipYears != null" class="home-tenure"><OutlineIcon name="clock" :size="13" />{{ membershipLabel(profile.membershipYears) }}</span>
          </div>
          <div class="user-home-actions" :class="{ 'is-self': isSelf }">
            <div v-if="!isSelf" class="user-home-other-actions">
              <FollowButton v-if="user" :user-id="profile.userId" @change="followChanged" />
              <button v-else class="user-home-follow" @click="login">关注</button>
              <button
                class="user-home-message"
                aria-label="私信联系"
                title="私信联系"
                :disabled="contacting"
                @click="contact"
              >
                <OutlineIcon name="message" :size="23" />
              </button>
              <details ref="more" class="user-home-more">
                <summary aria-label="更多主页操作" title="更多">
                  <OutlineIcon name="ellipsis" :size="25" />
                </summary>
                <div class="user-home-more-menu">
                  <button @click="copyHome"><OutlineIcon name="link" :size="18" />复制主页链接</button>
                </div>
              </details>
            </div>
            <div v-else class="profile-actions-mask" aria-hidden="true"></div>
          </div>
        </div>
        <p class="user-home-account">
          享租客号：{{ profile.userId
          }}<span v-if="profile.username !== heading">@{{ profile.username }}</span
          ><RouterLink v-if="isSelf" to="/me/profile">编辑资料</RouterLink>
        </p>
        <nav v-if="isSelf" class="account-shortcuts" aria-label="个人服务">
          <RouterLink to="/orders">我的订单</RouterLink>
          <RouterLink to="/favorites">我的收藏</RouterLink>
          <RouterLink to="/me/coupons">我的优惠券</RouterLink>
          <RouterLink to="/me/transactions">我的流水</RouterLink>
        </nav>
        <p class="user-home-bio">{{ profile.bio || '还没有简介' }}</p>
        <div class="user-home-stats" aria-label="关注与粉丝">
          <span
            ><strong>{{ profile.followingCount }}</strong> 关注</span
          ><span
            ><strong>{{ profile.followerCount }}</strong> 粉丝</span
          >
        </div>
      </div>
    </header>
    <div v-else-if="profileBusy" class="user-home-loading" role="status">正在读取用户主页…</div>
    <div v-if="profileError" class="user-home-state" role="alert">
      <p>{{ profileError }}</p>
      <button class="secondary" @click="loadProfile">重新加载主页</button>
    </div>
    <p v-if="actionError" class="user-home-action-error" role="alert">{{ actionError }}</p>
    <p v-if="notice" class="user-home-notice" role="status">
      {{ notice
      }}<input
        v-if="copiedUrl"
        :value="copiedUrl"
        readonly
        aria-label="主页链接"
        @focus="($event.target as HTMLInputElement).select()"
      />
    </p>
    <template v-if="profile">
      <nav class="user-home-tabs" role="tablist" aria-label="主页内容">
        <button
          id="home-posts-tab"
          role="tab"
          :aria-selected="tab === 'posts'"
          aria-controls="home-posts-panel"
          @click="switchTab('posts')"
        >
          帖子
        </button>
        <button
          v-if="isSelf"
          id="home-likes-tab"
          role="tab"
          :aria-selected="tab === 'likes'"
          aria-controls="home-posts-panel"
          @click="switchTab('likes')"
        >
          点赞
        </button>
      </nav>
      <section
        id="home-posts-panel"
        role="tabpanel"
        :aria-labelledby="tab === 'likes' ? 'home-likes-tab' : 'home-posts-tab'"
        :aria-busy="postsBusy"
      >
        <h2 class="visually-hidden">{{ listLabel }}</h2>
        <p v-if="postsBusy" class="user-home-list-status" role="status">正在读取{{ listLabel }}…</p>
        <div v-if="postsError" class="user-home-state" role="alert">
          <p>{{ postsError }}</p>
          <button class="secondary" @click="loadPosts(attemptedPage)">重新加载帖子</button>
        </div>
        <div v-else-if="!postsBusy && !posts.items.length" class="user-home-state">
          <OutlineIcon :name="tab === 'likes' ? 'heart' : 'file'" :size="36" />
          <h2>{{ tab === 'likes' ? '还没有点赞过帖子' : isSelf ? '还没有发布帖子' : '暂时没有公开帖子' }}</h2>
          <RouterLink v-if="isSelf && tab === 'posts'" to="/posts/new" class="button"
            >发布第一篇分享</RouterLink
          >
        </div>
        <div
          v-else
          ref="grid"
          class="user-home-posts"
          :aria-label="listLabel"
          :style="{ '--profile-cols': columnCount }"
        >
          <div v-for="(column, index) in columns" :key="index" class="profile-post-column">
            <ProfilePostCard
              v-for="item in column"
              :key="item.id"
              :item="item"
              :own="isSelf && tab === 'posts'"
              :busy="acting !== null || postsBusy"
              @open="open"
              @like="like"
              @hide="hide"
            />
          </div>
        </div>
        <PaginationBar :page="posts.page" :size="posts.size" :total="posts.total" @change="loadPosts" />
      </section>
    </template>
    <dialog ref="dialog" class="feed-post-modal" aria-label="帖子详情" @cancel.prevent="finishReading">
      <button class="post-close" aria-label="关闭帖子详情" @click="finishReading">
        <OutlineIcon name="close" :size="20" /></button
      ><PostDetail v-if="selected" :key="selected" :id="selected" />
    </dialog>
  </section>
</template>
<style scoped>
.account-shortcuts { display:flex; flex-wrap:wrap; gap:0 18px; margin:5px 0; }
.account-shortcuts a { display:inline-flex; align-items:center; min-height:40px; color:var(--green); font-size:14px; font-weight:600; }
@media(max-width:600px) { .account-shortcuts { gap:0 12px; } .account-shortcuts a { min-height:44px; font-size:13px; } }
</style>
