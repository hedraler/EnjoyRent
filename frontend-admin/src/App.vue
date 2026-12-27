<script setup lang="ts">
import { computed, ref, watch, onUnmounted } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { loginVersion, logout, user } from './api'
import OutlineIcon from './components/OutlineIcon.vue'
const route = useRoute()
const router = useRouter()
const authorized = computed(() =>
  route.meta.loginVersion === loginVersion.value && user.value?.roles.includes('ADMIN'),
)
const checking = ref(false)
async function recheckIdentity() {
  if (checking.value) return
  checking.value = true
  try {
    await router.replace({ path: route.path, query: route.query, hash: route.hash, force: true })
  } finally {
    checking.value = false
  }
}
const menu = ref<HTMLDialogElement>()
const compact = window.matchMedia('(max-width: 940px)')
const layout = ref(compact.matches ? 'dialog' : 'aside')
function bindMenu(element: unknown) {
  menu.value = element instanceof HTMLDialogElement ? element : undefined
}
function follow(event: MouseEvent, navigate: (event: MouseEvent) => unknown) {
  navigate(event)
  menu.value?.close()
}
function onLayoutChange() {
  menu.value?.close()
  layout.value = compact.matches ? 'dialog' : 'aside'
}
compact.addEventListener('change', onLayoutChange)
onUnmounted(() => compact.removeEventListener('change', onLayoutChange))
const error = ref('')
const leaving = ref(false)
const groups = [
  {
    title: '工作台',
    items: [
      ['业务概览', '/overview', 'home'],
      ['身份与房源审核', '/admin', 'shield'],
      ['用户与角色', '/accounts', 'user'],
    ],
  },
  {
    title: '租赁与推广',
    items: [
      ['预约与成交核查', '/bookings', 'calendar'],
      ['合同与租金', '/contracts', 'file'],
      ['推广合作', '/cooperations', 'building'],
      ['资金核对', '/wallet', 'wallet'],
    ],
  },
  {
    title: '社区与服务',
    items: [
      ['社区帖子', '/posts', 'comment'],
      ['举报与申诉', '/service?tab=cases', 'message'],
      ['通知与流水', '/service?tab=notifications', 'bell'],
      ['操作审计', '/service?tab=events', 'history'],
    ],
  },
]
const active = computed(() => {
  if (route.path !== '/service') return route.path
  const tab = ['events', 'cases'].includes(String(route.query.tab)) ? route.query.tab : 'notifications'
  return '/service?tab=' + tab
})
watch(
  () => route.fullPath,
  () => {
    menu.value?.close()
    error.value = ''
  },
)
watch(loginVersion, () => {
  if (!route.matched.length || route.path === '/login' || !user.value?.roles.includes('ADMIN')) return
  if (route.meta.loginVersion !== loginVersion.value)
    void router.replace({ path: route.path, query: route.query, hash: route.hash, force: true })
}, { flush: 'post' })
watch(user, (account) => {
  if (route.matched.length && !account?.roles.includes('ADMIN') && route.path !== '/login') {
    void router.replace({ path: '/login', query: { redirect: route.fullPath } })
  }
})
async function leave() {
  if (leaving.value) return
  leaving.value = true
  try {
    await logout()
    await router.replace('/login')
  } catch (e) {
    menu.value?.close()
    error.value = (e as Error).message
  } finally {
    leaving.value = false
  }
}
</script>
<template>
  <main v-if="route.meta.identityIssue" class="container page empty-state">
    <h1>验证登录状态</h1>
    <p role="alert">{{ route.meta.identityIssue === 'denied'
      ? '当前账号没有权限访问此页面。' : '暂时无法确认登录状态，请检查网络或稍后重试。' }}</p>
    <button type="button" class="secondary" :disabled="checking" @click="recheckIdentity">
      {{ checking ? '正在验证…' : '重新验证' }}
    </button>
    <RouterLink class="text-button" to="/login">切换账号</RouterLink>
  </main>
  <template v-else>
    <template v-if="route.matched.length && route.path !== '/login' && authorized && user">
      <header class="compact-heading">
        <RouterLink class="brand" to="/overview"
          ><span class="brand-mark"><OutlineIcon name="building" /></span>享租客</RouterLink
        >
        <button type="button" class="secondary small" aria-haspopup="dialog" @click="menu?.showModal()">
          <OutlineIcon name="more" :size="19" />菜单
        </button>
      </header>
      <component
        :is="layout"
        :key="layout"
        :ref="bindMenu"
        :class="['admin-sidebar', layout === 'aside' ? 'desktop-rail' : 'mobile-rail']"
        aria-label="管理端菜单"
        @click.self="layout === 'dialog' && menu?.close()"
      >
        <div class="rail-inner">
          <div class="rail-top">
            <RouterLink class="brand" to="/overview" @click="menu?.close()"
              ><span class="brand-mark"><OutlineIcon name="building" /></span>享租客<small
                >管理端</small
              ></RouterLink
            >
            <button
              v-if="layout === 'dialog'"
              type="button"
              class="rail-close"
              aria-label="关闭菜单"
              @click="menu?.close()"
            >
              <OutlineIcon name="close" />
            </button>
          </div>
          <nav aria-label="管理端导航">
            <section v-for="group in groups" :key="group.title">
              <h2>{{ group.title }}</h2>
              <RouterLink
                v-for="[label, path, icon] in group.items"
                :key="path"
                :to="path"
                custom
                v-slot="{ href, navigate }"
              >
                <a
                  :href="href"
                  :class="{ current: active === path }"
                  :aria-current="active === path ? 'page' : undefined"
                  @click="follow($event, navigate)"
                >
                  <OutlineIcon :name="icon" :size="19" />{{ label }}
                </a>
              </RouterLink>
            </section>
          </nav>
          <footer class="rail-footer">
            <span>{{ user.username }}</span>
            <button class="text-button" type="button" :disabled="leaving" @click="leave">退出管理端</button>
          </footer>
        </div>
      </component>
    </template>
    <main :class="{ 'admin-main': route.path !== '/login' }">
      <p v-if="error" role="alert" class="alert">{{ error }}</p>
      <RouterView
        v-if="route.path === '/login' || authorized"
        :key="`${route.fullPath}:${user?.id}`"
      />
    </main>
  </template>
</template>
