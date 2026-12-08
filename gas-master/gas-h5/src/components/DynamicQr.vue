<template>
  <div class="dynamic-qr" aria-live="polite">
    <div class="qr-frame" :class="{ 'qr-frame--active': !!image }">
      <span class="qr-corner qr-corner--tl" aria-hidden="true"></span>
      <span class="qr-corner qr-corner--tr" aria-hidden="true"></span>
      <span class="qr-corner qr-corner--bl" aria-hidden="true"></span>
      <span class="qr-corner qr-corner--br" aria-hidden="true"></span>
      <img v-if="image" :src="image" :alt="label" width="240" height="240" />
      <div v-else class="qr-placeholder">
        <span class="qr-placeholder__dot"></span>
        <span>{{ error || (activeValue ? '二维码生成中…' : '二维码已失效，请刷新') }}</span>
      </div>
    </div>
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
.dynamic-qr { display: flex; justify-content: center; margin: 12px auto 10px; }
.qr-frame {
  position: relative;
  padding: 10px;
  border-radius: 16px;
  background: #ffffff;
  border: 1px solid #e3ebf6;
  box-shadow: 0 6px 20px rgba(15, 31, 56, 0.06);
}
.qr-corner {
  position: absolute;
  width: 14px;
  height: 14px;
  border-color: #1b6ef3;
  border-style: solid;
  border-width: 0;
  pointer-events: none;
  opacity: 0.72;
}
.qr-corner--tl { top: 4px; left: 4px; border-top-width: 2.5px; border-left-width: 2.5px; border-top-left-radius: 6px; }
.qr-corner--tr { top: 4px; right: 4px; border-top-width: 2.5px; border-right-width: 2.5px; border-top-right-radius: 6px; }
.qr-corner--bl { bottom: 4px; left: 4px; border-bottom-width: 2.5px; border-left-width: 2.5px; border-bottom-left-radius: 6px; }
.qr-corner--br { bottom: 4px; right: 4px; border-bottom-width: 2.5px; border-right-width: 2.5px; border-bottom-right-radius: 6px; }
.dynamic-qr img { display: block; max-width: 100%; height: auto; background: #ffffff; border-radius: 8px; }
.qr-placeholder {
  width: 220px;
  min-height: 220px;
  padding: 20px;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 10px;
  color: #697b94;
  font-size: 13px;
  line-height: 1.6;
  background: #f8fafd;
  border-radius: 10px;
}
.qr-placeholder__dot {
  width: 10px;
  height: 10px;
  border-radius: 50%;
  background: #cbd5e1;
}
</style>
