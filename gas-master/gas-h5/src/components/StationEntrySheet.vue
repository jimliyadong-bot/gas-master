<template>
  <van-popup :show="show" position="bottom" round closeable @update:show="$emit('update:show', $event)">
    <div class="station-sheet">
      <div class="station-sheet__head">
        <span class="station-sheet__icon"><AppIcon name="station" :size="20" /></span>
        <div>
          <h3>扫码进站加气</h3>
          <p>扫描加气岛站点二维码，或手动输入站点码进入选枪下单。</p>
        </div>
      </div>

      <van-button block round type="primary" :loading="scanning" @click="onScan">
        <AppIcon name="scan" :size="17" /> 微信扫一扫站点码
      </van-button>

      <div class="station-sheet__divider"><span>或手动输入站点码</span></div>

      <div class="station-sheet__input-row">
        <van-field v-model.trim="stationCode" placeholder="请输入站点码（如站内二维码编号）" clearable @keyup.enter="goStation" />
        <van-button type="primary" plain round class="station-sheet__go" :disabled="!stationCode" @click="goStation">
          进入下单
        </van-button>
      </div>

      <button type="button" class="station-sheet__alt" @click="goMemberToken">
        <span>未找到站点码？出示<strong>会员码</strong>请加气员代下单</span>
        <AppIcon name="chevron" :size="15" />
      </button>
    </div>
  </van-popup>
</template>

<script setup>
import { ref, watch, onUnmounted } from 'vue'
import { useRouter } from 'vue-router'
import { showToast } from 'vant'
import AppIcon from './AppIcon.vue'
import { scanQrCode } from '../api/scan'

const props = defineProps({ show: Boolean })
const emit = defineEmits(['update:show'])

const router = useRouter()
const stationCode = ref('')
const scanning = ref(false)
let scanGeneration = 0
onUnmounted(() => { scanGeneration++ })

watch(() => props.show, open => {
  if (!open) { stationCode.value = ''; scanGeneration++ }
})

function extractStationCode(raw) {
  const text = String(raw || '').trim()
  if (!text) return ''
  const queryMatch = text.match(/[?&]station=([^&#]+)/i)
  if (queryMatch) {
    try { return decodeURIComponent(queryMatch[1]).trim() } catch { return queryMatch[1].trim() }
  }
  const pathMatch = text.match(/\/station\/([^/?#]+)/i)
  if (pathMatch) {
    try { return decodeURIComponent(pathMatch[1]).trim() } catch { return pathMatch[1].trim() }
  }
  return text
}

function navigateToStation(raw) {
  const code = extractStationCode(raw)
  if (!code) {
    showToast('请输入有效的站点码')
    return
  }
  emit('update:show', false)
  router.push(`/station/${encodeURIComponent(code)}`)
}

async function onScan() {
  if (scanning.value) return
  scanning.value = true
  const generation = ++scanGeneration
  try {
    const value = await scanQrCode()
    if (value && props.show && generation === scanGeneration) navigateToStation(value)
  } finally {
    scanning.value = false
  }
}

function goStation() {
  navigateToStation(stationCode.value)
}

function goMemberToken() {
  emit('update:show', false)
  router.push('/member-token')
}
</script>

<style scoped>
.station-sheet {
  padding: 22px 18px calc(20px + env(safe-area-inset-bottom));
}
.station-sheet__head {
  display: flex;
  align-items: flex-start;
  gap: 12px;
  padding-right: 28px;
  margin-bottom: 18px;
}
.station-sheet__icon {
  display: grid;
  place-items: center;
  width: 42px;
  height: 42px;
  border-radius: 13px;
  color: #ffffff;
  background: linear-gradient(140deg, #2b7fff 0%, #1456cc 100%);
  box-shadow: 0 6px 14px rgba(27, 110, 243, 0.24);
  flex-shrink: 0;
}
.station-sheet__head h3 {
  font-size: 16px;
  font-weight: 700;
  color: var(--ink);
}
.station-sheet__head p {
  margin-top: 4px;
  font-size: 12px;
  line-height: 1.6;
  color: var(--muted);
}
.station-sheet__divider {
  display: flex;
  align-items: center;
  gap: 10px;
  margin: 16px 0 12px;
  color: var(--muted-2);
  font-size: 11px;
}
.station-sheet__divider::before,
.station-sheet__divider::after {
  content: '';
  flex: 1;
  height: 1px;
  background: var(--line);
}
.station-sheet__input-row {
  display: flex;
  align-items: center;
  gap: 8px;
}
.station-sheet__input-row :deep(.van-field) {
  flex: 1;
  padding: 9px 12px;
  border: 1px solid var(--line-strong);
  border-radius: 12px;
  background: var(--surface-subtle);
}
.station-sheet__input-row :deep(.van-field::after) {
  display: none;
}
.station-sheet__go {
  flex-shrink: 0;
  height: 44px;
  padding: 0 16px;
}
.station-sheet__alt {
  display: flex;
  align-items: center;
  justify-content: space-between;
  width: 100%;
  margin-top: 14px;
  padding: 12px 14px;
  border: 1px solid var(--brand-border);
  border-radius: 12px;
  background: var(--brand-soft);
  color: var(--brand-deep);
  font-size: 12px;
  text-align: left;
}
.station-sheet__alt strong { font-weight: 700; margin: 0 2px; }
</style>
