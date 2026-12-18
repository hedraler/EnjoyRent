<template>
  <section class="missing-page" aria-labelledby="missing-title">
    <svg class="missing-door" viewBox="0 0 260 226" role="img" aria-label="404 号房门">
      <path
        fill="currentColor"
        opacity=".08"
        d="M15 206V117a83 83 0 0 1 83-83h32a112 112 0 0 1 112 112v60z"
      />
      <path fill="#154f47" d="M73 206V78a57 57 0 0 1 114 0v128z" />
      <path fill="#218071" d="M81 206V78a49 49 0 0 1 98 0v128z" />
      <path fill="#ffdfa0" d="M89 74a41 41 0 0 1 82 0z" />
      <path stroke="#218071" stroke-width="4" fill="none" d="M130 75V31m0 44-31-31m31 31 31-31" />
      <rect x="90" y="84" width="80" height="110" rx="2" fill="#166d60" />
      <text x="130" y="123" fill="#fff6d7" text-anchor="middle" font-size="27" font-weight="700">404</text>
      <circle cx="162" cy="148" r="5" fill="#ffcf7d" />
      <path d="M216 205v-72" stroke="currentColor" stroke-width="3" />
      <path fill="currentColor" d="M216 161q-32-7-26-31 25 1 26 31m0 19q1-32 26-34 3 24-26 34" />
      <path fill="#67a48a" d="M216 144q-10-31 11-39 13 20-11 39" />
      <path fill="#d4885c" d="M197 176h38l-5 30h-28z" />
      <path stroke="currentColor" stroke-width="2" stroke-linecap="round" d="M12 207h236" />
      <path fill="#dcac73" d="M96 207h68l10 11H86z" />
    </svg>
    <div>
      <h1 id="missing-title">这个页面还没有入住</h1>
      <p>链接可能已失效，请检查网址。</p>
      <div class="missing-links">
        <RouterLink to="/" class="button">返回首页</RouterLink>
        <RouterLink to="/find" class="button secondary">去找房</RouterLink>
      </div>
    </div>
  </section>
</template>

<style scoped>
.missing-page {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: clamp(32px, 5vw, 72px);
  min-height: 100%;
  padding: 32px 16px max(32px, 10dvh);
  color: var(--theme-text, #173632);
}
.missing-door {
  width: clamp(210px, 22vw, 300px);
  color: var(--theme-accent, #176b60);
}
h1 {
  font-size: clamp(24px, 2.3vw, 34px);
  line-height: 1.4;
  margin: 0;
}
p {
  margin: 10px 0 26px;
  color: var(--theme-muted, #546a65);
}
.missing-links {
  display: flex;
  gap: 12px;
}
.missing-links a {
  min-width: 106px;
  min-height: 44px;
}
@media (max-width: 680px) and (min-height: 481px), (max-width: 549px) {
  .missing-page {
    flex-direction: column;
    text-align: center;
    gap: 24px;
  }
  .missing-door {
    width: min(56vw, 220px);
  }
  .missing-links {
    justify-content: center;
  }
}
@media (max-height: 480px) {
  .missing-page {
    padding-block: 18px;
    gap: 14px;
  }
  .missing-door {
    width: min(36vw, 42dvh);
  }
}
</style>
