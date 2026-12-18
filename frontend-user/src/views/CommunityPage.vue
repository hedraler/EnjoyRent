<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import { request, post, user, hasRole } from '../api'
import { localTime, money, type Page } from '../types'
import { beijingInstant } from '../business-time'
import { emptyPage, toFen, stateName, type Cooperation } from '../journey'
import PaginationBar from '../components/PaginationBar.vue'
const useRouteScope = useRoute().path.startsWith('/owner') ? 'owner' : 'creator'
const cooperations = ref(emptyPage<Cooperation>()),
  error = ref(''),
  notice = ref(''),
  busy = ref(false)
const unitId = ref<number | null>(Number(useRoute().query.unitId) || null),
  arrival = ref('20'),
  deal = ref('1000'),
  expires = ref(''),
  offerRequest = ref(crypto.randomUUID())
async function load(page = 1) {
  error.value = ''
  try {
    if (user.value && (useRouteScope === 'owner' ? hasRole('OWNER') : hasRole('CREATOR')))
      cooperations.value = await request<Page<Cooperation>>(
        `/api/cooperations?page=${page}&size=20&perspective=${useRouteScope === 'owner' ? 'owner' : 'creator'}`,
      )
  } catch (e) {
    error.value = (e as Error).message
  }
}
async function act(work: () => Promise<unknown>) {
  if (busy.value) return
  busy.value = true
  error.value = ''
  notice.value = ''
  try {
    await work()
    await load()
    notice.value = '操作已完成'
  } catch (e) {
    error.value = (e as Error).message
  } finally {
    busy.value = false
  }
}
function offer() {
  return act(async () => {
    await post('/api/cooperations', {
      unitId: unitId.value,
      arrivalFen: toFen(arrival.value),
      dealFen: toFen(deal.value),
      expiresAt: beijingInstant(expires.value),
      requestId: offerRequest.value,
    })
    offerRequest.value = crypto.randomUUID()
  })
}
onMounted(() => load())
</script>
<template>
  <section class="container page community-page">
    <header class="page-heading">
      <div>
        <h1>推广合作</h1>
        <p class="muted">管理本人授权范围内的合作、报价与奖励。</p>
      </div>
    </header>
    <p v-if="error" role="alert" class="alert">{{ error }}</p>
    <p v-if="notice" role="status" class="quiet-note">{{ notice }}</p>
    <div class="community-layout" :class="{ 'has-community-tools': useRouteScope === 'creator' && user }">
      <div class="community-cooperations">
        <section class="panel">
          <h2>我的合作</h2>
          <article v-for="c in cooperations.items" :key="c.id" class="journey-row">
            <h3>
              出租对象 #{{ c.unitId }} <span class="badge">{{ stateName(c.status) }}</span>
            </h3>
            <p>
              到场 ¥{{ money(c.arrivalFen) }}（服务费 {{ money(c.arrivalFeeFen) }}，实得
              {{ money(c.arrivalNetFen) }}）
            </p>
            <p>
              独立成交 ¥{{ money(c.dealFen) }}（服务费 {{ money(c.dealFeeFen) }}，实得
              {{ money(c.dealNetFen) }}）
            </p>
            <p class="hint">有效至 {{ localTime(c.expiresAt) }} · {{ c.reason }}</p>
            <p v-if="c.status === 'PENDING'" class="quiet-note">
              {{
                c.ownerUserId === user?.id
                  ? '请核对两种奖励金额与服务费，再接受或拒绝本次报价。'
                  : '报价已提交，等待房东确认。'
              }}
            </p>
            <div class="actions">
              <template v-if="c.status === 'PENDING' && c.ownerUserId === user?.id"
                ><button
                  :disabled="busy"
                  @click="
                    act(() =>
                      post(`/api/cooperations/${c.id}/decision`, {
                        version: c.version,
                        approve: true,
                        reason: '确认接受当前奖励及费率快照',
                      }),
                    )
                  "
                >
                  接受报价</button
                ><button
                  class="secondary"
                  :disabled="busy"
                  @click="
                    act(() =>
                      post(`/api/cooperations/${c.id}/decision`, {
                        version: c.version,
                        approve: false,
                        reason: '房东拒绝本次报价',
                      }),
                    )
                  "
                >
                  拒绝
                </button></template
              ><button
                v-if="c.status === 'ACTIVE' || (c.status === 'PENDING' && c.creatorUserId === user?.id)"
                class="secondary"
                :disabled="busy"
                @click="
                  act(() =>
                    post(`/api/cooperations/${c.id}/revoke`, {
                      version: c.version,
                      reason: '合作方取消授权，停止新推广',
                    }),
                  )
                "
              >
                撤销授权
              </button>
            </div>
          </article>
          <p v-if="!cooperations.items.length" class="muted">暂无合作申请。</p>
          <PaginationBar
            :page="cooperations.page"
            :size="cooperations.size"
            :total="cooperations.total"
            @change="load"
          />
        </section>
      </div>
      <aside v-if="useRouteScope === 'creator' && user && hasRole('CREATOR')" class="community-tools">
        <details class="panel">
          <summary>申请推广合作</summary>
          <p class="hint">在房源详情查看具体出租对象编号，向该房东提交一次报价；改价须取消后重新申请。</p>
          <form class="form-stack" @submit.prevent="offer">
            <label>出租对象编号<input v-model.number="unitId" type="number" min="1" required /></label
            ><label>到场奖励（元）<input v-model="arrival" inputmode="decimal" required /></label
            ><label>独立成交奖励（元）<input v-model="deal" inputmode="decimal" required /></label
            ><label>授权到期时间（北京时间）<input v-model="expires" type="datetime-local" required /></label>
            <p class="hint">两种奖励分别收取0.6%服务费，不相互抵扣；接受前可查看完整费用。</p>
            <button :disabled="busy">提交报价</button>
          </form>
        </details>
      </aside>
    </div>
  </section>
</template>
