<script setup lang="ts">
import { useRoute } from 'vue-router'
import PostDetail from '../components/PostDetail.vue'
const route = useRoute()
</script>
<template>
  <section class="container page single-post-page"><PostDetail :id="Number(route.params.id)" /></section>
</template>
