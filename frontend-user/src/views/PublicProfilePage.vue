<script setup lang="ts">
import { useRoute } from 'vue-router'
import UserHome from '../components/UserHome.vue'
const route = useRoute()
</script>
<template><UserHome :user-id="Number(route.params.id)" /></template>
