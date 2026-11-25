<script setup lang="ts">
import { ref } from 'vue'
import { useRoute } from 'vue-router'
import BookingsPage from './BookingsPage.vue'
import ContractsPage from './ContractsPage.vue'
const kind = ref(useRoute().query.kind === 'leases' ? 'leases' : 'bookings')
</script>
<template>
  <section class="orders-page">
    <header class="user-workspace-heading">
      <div>
        <h1>我的订单</h1>
        <p>这里只显示本人作为租客的预约与租赁。</p>
      </div>
    </header>
    <nav class="workspace-tabs" aria-label="订单分类">
      <button :aria-pressed="kind === 'bookings'" @click="kind = 'bookings'">看房预约</button
      ><button :aria-pressed="kind === 'leases'" @click="kind = 'leases'">租赁订单</button>
    </nav>
    <BookingsPage v-if="kind === 'bookings'" perspective="tenant" /><ContractsPage
      v-else
      perspective="tenant"
    />
  </section>
</template>
