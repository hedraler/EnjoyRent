<script setup lang="ts">
import { user } from '../api'
import UserHome from '../components/UserHome.vue'
</script>
<template><UserHome v-if="user" :user-id="user.id" /></template>
