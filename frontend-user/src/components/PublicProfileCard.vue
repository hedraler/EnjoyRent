<script setup lang="ts">
import UserAvatar from './UserAvatar.vue'
import OutlineIcon from './OutlineIcon.vue'
import { membershipLabel } from '../personal-profile'
import skyline from '../assets/profile-skyline.svg'

defineProps<{
  userId: number
  username: string
  displayName: string
  bio: string
  avatarFileId: number | null
  localPreview?: string
  membershipYears: number
  visitor?: boolean
}>()
</script>
<template>
  <section class="profile-card" :aria-label="visitor ? '公开名片' : '公开资料预览'">
    <header>
      <h2><OutlineIcon name="frame" :size="18" />{{ visitor ? '公开名片' : '公开资料预览' }}</h2>
      <span v-if="!visitor" class="profile-live">实时</span>
    </header>
    <UserAvatar
      class="card-avatar"
      :user-id="userId"
      :name="username"
      :photo-file-id="avatarFileId"
      :local-preview="localPreview"
      :linked="false"
    />
    <div class="card-name">
      <strong>{{ displayName.trim() || username }}</strong>
      <span class="age-badge"
        ><OutlineIcon name="clock" :size="13" />{{ membershipLabel(membershipYears) }}</span
      >
    </div>
    <p class="card-handle">
      <span>@{{ username }}</span
      ><span>享租客号 {{ userId }}</span>
    </p>
    <p class="card-bio">{{ bio.trim() || '还没有简介' }}</p>
    <div class="card-skyline"><img :src="skyline" alt="" /><b>享租客</b></div>
  </section>
</template>
<style scoped>
.profile-card {
  box-sizing: border-box;
  display: flex;
  flex-direction: column;
  align-items: stretch;
  min-width: 0;
  min-height: 365px;
  margin: 0;
  padding: 22px 25px 0;
  border-radius: 16px;
  overflow: hidden;
  color: #f8fcf8;
  background: linear-gradient(125deg, #1d584e, #17493f 90%);
}
header,
h2,
.profile-live,
.card-name,
.age-badge,
.card-handle {
  display: flex;
  align-items: center;
}
header {
  justify-content: space-between;
  gap: 8px;
}
h2 {
  font-size: 16px;
  line-height: 1.5;
  gap: 9px;
  font-weight: 650;
  margin: 0;
  color: inherit;
}
.profile-live {
  color: #e1efe5;
  font-size: 12px;
  gap: 7px;
}
.profile-live::before {
  content: '';
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: #afddbc;
}
.profile-card .card-avatar {
  margin-top: 19px;
  width: 68px;
  height: 68px;
  font-size: 30px;
  border: 2px solid #e6edce;
}
.card-name {
  flex-wrap: wrap;
  gap: 6px 11px;
  margin: 10px 0 5px;
}
.card-name strong {
  font-size: 33px;
  font-weight: 650;
  line-height: 1.2;
  letter-spacing: -0.75px;
  overflow-wrap: anywhere;
  min-width: 0;
}
.age-badge {
  width: max-content;
  gap: 5px;
  padding: 3px 8px;
  font-size: 12px;
  line-height: 1.35;
  color: #eef2db;
  border: 1px solid #b5cbaa80;
  border-radius: 20px;
  background: #ffffff0b;
  white-space: nowrap;
}
.card-handle {
  gap: 11px;
  flex-wrap: wrap;
  margin: 0;
  color: #e0eee7;
  font-size: 13px;
  line-height: 1.6;
}
.card-handle span {
  overflow-wrap: anywhere;
}
.card-handle span + span {
  border-left: 1px solid #ffffff60;
  padding-left: 11px;
}
.card-bio {
  white-space: pre-line;
  overflow-wrap: anywhere;
  margin: 14px 0 0;
  padding-top: 11px;
  border-top: 1px solid #ffffff31;
  color: #f4f8f4;
  font-size: 15px;
  line-height: 1.71;
}
.card-skyline {
  flex: 1;
  position: relative;
  min-height: 76px;
  margin: 1px -25px 0;
}
.card-skyline img {
  width: 100%;
  height: 83px;
  object-fit: fill;
  position: absolute;
  inset: auto 0 0;
  pointer-events: none;
}
.card-skyline b {
  position: absolute;
  left: 25px;
  bottom: 12px;
  font-size: 13px;
  color: #d6e9da;
}
</style>
