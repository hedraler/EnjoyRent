<script setup lang="ts">
import { ref } from 'vue'
import { useRoute } from 'vue-router'
import { queryId, useAdminQueue, type Partnership } from '../operations'
import { localTime, money } from '../types'
import PaginationBar from '../components/PaginationBar.vue'
const query = useRoute().query
const states: Record<string, string> = {
  PENDING: '待房东确认',
  ACTIVE: '合作中',
  EXPIRED: '已到期',
  REJECTED: '已拒绝',
  REVOKED: '已撤销',
}
const status = ref(Object.hasOwn(states, String(query.status)) ? String(query.status) : '')
const id = ref(queryId(query.id))
const userId = ref(queryId(query.userId))
const { result, loading, error, load } = useAdminQueue<Partnership>('/api/admin/cooperations', () => ({
  id: id.value,
  userId: userId.value,
  status: status.value,
}))
</script>
<template>
  <section class="container page operations">
    <header class="page-heading">
      <div>
        <h1>推广合作</h1>
        <p class="muted">核对双方授权、独立奖励报价及推广内容。报价由房东和创作者确认。</p>
      </div>
      <RouterLink class="button secondary" to="/bookings?tab=rewards">奖励与异议</RouterLink>
    </header>
    <form class="op-filters" @submit.prevent="load()">
      <label
        >合作编号<input type="number" min="1" step="1" v-model.number="id" placeholder="全部合作"
      /></label>
      <label
        >参与用户编号<input type="number" min="1" step="1" v-model.number="userId" placeholder="房东或创作者"
      /></label>
      <label
        >合作状态<select v-model="status">
          <option value="">全部状态</option>
          <option v-for="(label, key) in states" :key="key" :value="key">{{ label }}</option>
        </select></label
      >
      <button :disabled="loading">筛选合作</button>
    </form>
    <p v-if="error" role="alert" class="alert">
      {{ error }} <button class="text-button" @click="load()">重新加载</button>
    </p>
    <p v-else-if="loading" class="empty-state" role="status">正在读取合作记录…</p>
    <template v-else>
      <p v-if="!result.items.length" class="empty-state">暂无符合条件的合作，试试其他状态或用户编号。</p>
      <div v-else class="op-list">
        <article v-for="item in result.items" :key="item.id" class="op-row partnership">
          <div>
            <h2>
              合作 #{{ item.id }} <span class="badge">{{ states[item.status] }}</span>
            </h2>
            <span class="hint">房源 #{{ item.propertyId }} · 单元 #{{ item.unitId }}</span>
          </div>
          <div class="party">
            <span
              >房东 <RouterLink :to="'/accounts?id=' + item.ownerUserId">{{ item.owner }}</RouterLink></span
            ><span
              >创作者
              <RouterLink :to="'/accounts?id=' + item.creatorUserId">{{ item.creator }}</RouterLink></span
            >
          </div>
          <div>
            <strong>到场 ¥{{ money(item.arrivalFen) }}　成交 ¥{{ money(item.dealFen) }}</strong>
            <p class="hint">到期 {{ localTime(item.expiresAt) }}</p>
            <p v-if="item.reason">{{ item.reason }}</p>
          </div>
          <RouterLink class="text-link" :to="'/posts?cooperationId=' + item.id">查看关联帖子</RouterLink>
        </article>
      </div>
      <PaginationBar :page="result.page" :size="result.size" :total="result.total" @change="load" />
    </template>
  </section>
</template>
