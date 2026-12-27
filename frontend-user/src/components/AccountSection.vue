<script setup lang="ts">
import { RouterLink } from 'vue-router'
import OutlineIcon from './OutlineIcon.vue'

defineProps<{ title: string; caption?: string }>()
const links = [
  { to: '/favorites', text: '我的收藏', icon: 'star' },
  { to: '/me/coupons', text: '我的优惠券', icon: 'ticket' },
  { to: '/me/transactions', text: '我的流水', icon: 'wallet' },
]
</script>
<template>
  <section class="account-section">
    <nav class="account-switch" aria-label="个人中心">
      <RouterLink v-for="link in links" :key="link.to" :to="link.to">
        <OutlineIcon :name="link.icon" :size="18" />{{ link.text }}
      </RouterLink>
    </nav>
    <header class="account-heading">
      <h1>{{ title }}</h1>
      <span v-if="caption">{{ caption }}</span>
      <slot name="action" />
    </header>
    <slot />
  </section>
</template>
<style>
.account-section { width: min(100% - 52px, 1080px); margin: 0 auto; padding: 26px 0 108px; color: var(--ink); }
.account-switch { display:flex; align-items:center; gap:30px; border-bottom:1px solid var(--line); }
.account-switch a { display:flex; gap:8px; align-items:center; min-height:48px; color:var(--theme-muted,#67766e); border-bottom:3px solid transparent; }
.account-switch a:hover,.account-switch .router-link-active { color:var(--green); border-color:var(--green); font-weight:700; }
.account-heading { margin:32px 0 18px; display:flex; align-items:baseline; gap:14px; flex-wrap:wrap; }
.account-heading h1 { font-size:clamp(25px,2.6vw,34px); line-height:1.35; margin:0; letter-spacing:-.04em; }
.account-heading span { color:var(--theme-muted,#63756c); font-size:14px; }
.account-filters { display:flex; gap:8px; align-items:center; flex-wrap:wrap; margin-bottom:21px; }
.account-filters button { padding:7px 19px; min-height:42px; border-radius:24px; background:transparent; border:1px solid var(--line); color:var(--ink); font-weight:500; }
.account-filters button:hover { background:var(--theme-hover,#edf2eb); }
.account-filters button[aria-pressed="true"] { background:var(--theme-action,#175d47); color:white; border-color:transparent; font-weight:700; }
.account-blank { text-align:center; padding:68px 20px; margin:24px auto; border-radius:18px; background:var(--paper); border:1px solid var(--line); }
.account-blank h2 { margin:8px 0; font-size:19px; }
.account-blank p { margin:6px 0 20px; color:var(--theme-muted,#546960); }
.account-blank > svg { display:block; margin:auto; color:var(--green); }
.account-section .pagination { gap:14px; }
@media(max-width:680px) {
  .account-section { width:calc(100% - 32px); padding-top:6px; }
  .account-switch { justify-content:space-between; gap:0; }
  .account-switch a { font-size:13px; gap:4px; }
  .account-heading { margin:22px 0 14px; }
  .account-filters { margin-bottom:16px; gap:6px; }
  .account-filters button { padding:7px 15px; min-height:44px; }
  .account-section .pagination button { padding-inline:12px; }
}
@media(max-width:355px) { .account-switch a svg { display:none; } }
</style>
