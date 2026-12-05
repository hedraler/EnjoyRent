<script setup lang="ts">
import { computed, ref } from 'vue'
import OutlineIcon from './OutlineIcon.vue'
const props = defineProps<{ ids: number[]; title: string; label: string }>()
const selected = ref<number | null>(null)
const failed = ref(new Set<number>())
const dialog = ref<HTMLDialogElement | null>(null)
const photos = computed(() => props.ids.filter((id) => !failed.value.has(id)))
const index = computed(() => Math.max(0, photos.value.indexOf(selected.value ?? -1)))
const current = computed(() => photos.value[index.value])
const alt = computed(() => `${props.title}，第 ${index.value + 1} 张照片`)
function change(step: number) {
  const count = photos.value.length
  if (count) selected.value = photos.value[(index.value + step + count) % count]!
}
function failedPhoto(event: Event) {
  failed.value.add(Number((event.currentTarget as HTMLImageElement).dataset.fileId))
  if (!photos.value.length) dialog.value?.close()
}
</script>

<template>
  <figure class="unit-gallery" :aria-label="label">
    <button v-if="current" type="button" class="unit-photo-open" aria-label="查看大图" @click="dialog?.showModal()">
      <img :key="current" :src="`/api/files/${current}/content`" :alt="alt" :data-file-id="current" @error="failedPhoto" />
      <span class="unit-enlarge"><OutlineIcon name="expand" :size="17" /></span>
    </button>
    <div v-else class="unit-photo-empty" aria-hidden="true"></div>
    <figcaption>
      <OutlineIcon name="image" :size="19" />
      <span>{{ current ? label : label + '待补充' }}</span>
      <span v-if="photos.length > 1">· {{ index + 1 }} / {{ photos.length }}</span>
    </figcaption>
    <div v-if="photos.length > 1" class="unit-photo-arrows">
      <button type="button" aria-label="上一张照片" @click="change(-1)"><OutlineIcon name="previous" :size="20" /></button>
      <button type="button" aria-label="下一张照片" @click="change(1)"><OutlineIcon name="next" :size="20" /></button>
    </div>
    <dialog ref="dialog" class="unit-lightbox" :aria-label="`${title}照片大图`"
      @click.self="dialog?.close()" @keydown.left.prevent="change(-1)" @keydown.right.prevent="change(1)">
      <header><strong>{{ title }}</strong><button type="button" aria-label="关闭大图" @click="dialog?.close()"><OutlineIcon name="close" :size="18" /></button></header>
      <img v-if="current" :key="current" :src="`/api/files/${current}/content`" :alt="alt" :data-file-id="current" @error="failedPhoto" />
      <footer v-if="photos.length > 1"><button type="button" @click="change(-1)">上一张</button><span>{{ index + 1 }} / {{ photos.length }}</span><button type="button" @click="change(1)">下一张</button></footer>
    </dialog>
  </figure>
</template>

<style scoped>
.unit-gallery { position: relative; min-width: 0; min-height: 0; margin: 0; overflow: hidden; border-radius: 13px; background: var(--theme-raised, #e7ede7); }
.unit-photo-open, .unit-photo-empty { position: absolute; inset: 0; display: block; width: 100%; height: 100%; padding: 0; border: 0; border-radius: 0; }
.unit-photo-open { background: transparent; cursor: zoom-in; }
.unit-photo-empty { background: url('../assets/unit-window.webp') center / cover no-repeat; }
.unit-photo-empty::after { content: ''; position: absolute; inset: 70% 0 0; background: linear-gradient(transparent, #103e37bd); }
.unit-photo-open:focus-visible { outline-offset: -4px; }
.unit-photo-open img { display: block; width: 100%; height: 100%; object-fit: cover; object-position: 50% 53%; }
.unit-enlarge, .unit-photo-arrows button { position: absolute; bottom: 14px; border: 1px solid var(--theme-border, #ffffff91); border-radius: 5px; color: var(--theme-text, #304b3e); background: var(--theme-raised, #fdfef9f0); }
figcaption { position: absolute; left: 14px; bottom: 12px; display: flex; align-items: center; gap: 7px; padding: 4px 9px; border-radius: 5px; pointer-events: none; background: #113e37db; color: white; font-size: 15px; line-height: 1.45; }
.unit-enlarge, .unit-photo-arrows button { display: grid; place-items: center; width: 30px; height: 30px; }
.unit-enlarge { right: 14px; }
.unit-photo-arrows button { top: 50%; bottom: auto; min-height: 0; padding: 0; transform: translateY(-50%); }
.unit-photo-arrows button:first-child { left: 12px; }
.unit-photo-arrows button:last-child { right: 12px; }
.unit-lightbox { max-width: min(94vw, 1080px); max-height: 90dvh; padding: 18px; border: 1px solid var(--theme-border, #cbd9ce); border-radius: 12px; color: var(--theme-text, #253d31); background-color: var(--theme-surface, Canvas); }
.unit-lightbox::backdrop { background: #15231ccb; }
.unit-lightbox header, .unit-lightbox footer { display: flex; align-items: center; justify-content: space-between; gap: 24px; }
.unit-lightbox img { display: block; max-width: 100%; max-height: 68vh; margin: 12px auto; object-fit: contain; }
.unit-lightbox button { min-height: 32px; padding: 4px 10px; background: var(--theme-raised, #eff5ef); color: var(--theme-accent, #275844); }
</style>
