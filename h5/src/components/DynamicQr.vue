<template>
  <div class="dynamic-qr" aria-live="polite">
    <img v-if="image" :src="image" :alt="label" width="240" height="240" />
    <div v-else class="qr-placeholder">{{ error || (activeValue ? '二维码生成中…' : '二维码已失效，请刷新') }}</div>
  </div>
</template>
<script setup>
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import QRCode from 'qrcode'
const props = defineProps({ value: String, expiresAt: Number, label: { type: String, default: '动态二维码' } })
const image = ref('')
const error = ref('')
const now = ref(Date.now())
const activeValue = computed(() => Number.isFinite(props.expiresAt) && props.expiresAt > now.value ? props.value : '')
let sequence = 0
const timer = setInterval(() => { now.value = Date.now() }, 500)
watch(activeValue, async value => {
  const current = ++sequence
  image.value = ''
  error.value = ''
  if (!value) return
  try {
    const result = await QRCode.toDataURL(value, { width: 240, margin: 4, errorCorrectionLevel: 'M' })
    if (sequence === current) image.value = result
  } catch {
    if (sequence === current) error.value = '二维码生成失败，请刷新'
  }
}, { immediate: true, flush: 'sync' })
onBeforeUnmount(() => { sequence++; clearInterval(timer) })
</script>
<style scoped>
.dynamic-qr { display: flex; justify-content: center; margin: 16px auto; }
.dynamic-qr img { display: block; max-width: 100%; height: auto; background: white; border-radius: 8px; }
.qr-placeholder { width: 240px; min-height: 240px; display: grid; place-items: center; color: #64748b; background: #fff; border-radius: 8px; }
</style>
