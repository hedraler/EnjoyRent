<script setup lang="ts">
import { onUnmounted, ref } from 'vue'
import { privateImage } from '../api'
const props = defineProps<{ id: number }>()
const dialog = ref<HTMLDialogElement>()
const image = ref('')
const error = ref('')
const busy = ref(false)
let disposed = false
function clearImage() {
  if (image.value) URL.revokeObjectURL(image.value)
  image.value = ''
}
async function open() {
  error.value = ''
  busy.value = true
  try {
    clearImage()
    const url = await privateImage(props.id)
    if (disposed) {
      URL.revokeObjectURL(url)
      return
    }
    image.value = url
    dialog.value?.showModal()
  } catch (e) {
    error.value = (e as Error).message
  } finally {
    busy.value = false
  }
}
onUnmounted(() => {
  disposed = true
  clearImage()
})
</script>
<template>
  <span class="material"
    ><button type="button" class="secondary small" :disabled="busy" @click="open">查看材料 #{{ id }}</button
    ><span v-if="error" role="alert" class="error">{{ error }}</span></span
  >
  <dialog ref="dialog" class="image-dialog" @close="clearImage">
    <button type="button" class="secondary" @click="dialog?.close()">关闭预览</button
    ><img v-if="image" :src="image" alt="私有证明材料" />
  </dialog>
</template>
