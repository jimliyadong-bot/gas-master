<template>
  <div class="app-page">
    <van-nav-bar title="会员码" left-arrow @click-left="$router.back()" />
    <van-notice-bar v-if="fatal" :text="fatal" wrapable />

    <div class="token-card">
      <div class="token-card__header">
        <div class="token-header-left">
          <div class="token-symbol"><AppIcon name="user" :size="20" /></div>
          <div>
            <div class="token-title">请向加气员出示会员码</div>
            <div class="token-subtitle">用于识别会员并代下单</div>
          </div>
        </div>
      </div>
      <div class="token-card__body">
        <DynamicQr :value="token?.token" :expires-at="token?.expireAtMillis" label="会员动态二维码" />
        <div class="token-actions">
          <span v-if="loading" class="token-load-state" role="status">正在获取会员码…</span>
          <span v-else-if="!token" class="token-load-state">会员码暂不可用，请刷新</span>
          <div v-else class="token-countdown">
            <AppIcon name="clock" :size="14" />
            <van-count-down :key="countdownKey" :time="countdownMs" format="ss 秒后刷新" @finish="onCountdownFinish" />
          </div>
          <van-button class="token-refresh" size="small" round plain type="primary" icon="replay" aria-label="刷新会员码"
                      :loading="loading" :disabled="loading || !!fatal" @click="refresh(true)">刷新会员码</van-button>
        </div>
        <p class="surface-label">请勿截图或转发给他人</p>
      </div>
    </div>
  </div>
</template>

<script setup>
import DynamicQr from '../components/DynamicQr.vue'
import AppIcon from '../components/AppIcon.vue'
import { computed, onMounted, onBeforeUnmount, ref } from 'vue'
import { memberToken } from '../api/h5'

import { createStationIdentity } from '../utils/station-identity'
const token = ref(null)
const remainSeconds = ref(0)
const countdownKey = ref(0)
const loading = ref(false)
const fatal = ref('')
const countdownMs = computed(() => remainSeconds.value * 1000)
let live = true
let identity
try {
  identity = createStationIdentity(localStorage, error => { fatal.value = error.message; token.value = null; remainSeconds.value = 0 })
} catch { fatal.value = '登录身份不可用，请重新授权' }
const storageChanged = event => identity?.storageChanged(event)
async function refresh(force = false) {
  if (!live || loading.value || fatal.value) return
  loading.value = true
  token.value = null
  try {
    const res = await memberToken(force, identity)
    if (!live) return
    identity.assertCurrent()
    token.value = res.data
    remainSeconds.value = Math.min(30, res.data.refreshAfterSeconds ?? res.data.remainSeconds)
    countdownKey.value++
  } catch {
    if (live) { token.value = null; remainSeconds.value = 0; countdownKey.value++ }
  } finally { if (live) loading.value = false }
}
function onCountdownFinish() { if (remainSeconds.value > 0) refresh() }
onMounted(() => { window.addEventListener('storage', storageChanged); refresh() })
onBeforeUnmount(() => { live = false; window.removeEventListener('storage', storageChanged) })
</script>

<style scoped>
.token-header-left {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
}
.token-card { margin-top: 16px; border-radius: 18px; box-shadow: var(--shadow-sm); }
.token-card__header { padding: 16px 16px 10px; background: none; color: var(--ink); }
.token-symbol { width: 36px; height: 36px; border-radius: 10px; color: var(--brand); background: var(--brand-soft); }
.token-title { color: var(--ink); font-size: 15px; }
.token-subtitle { margin-top: 3px; color: var(--muted); font-size: 12px; }
.token-card__body { padding: 0 16px 16px; }
.token-card :deep(.dynamic-qr) { margin: 10px auto 14px; }
.token-actions { display: flex; justify-content: center; align-items: center; flex-wrap: wrap; gap: 10px; }
.token-actions .token-countdown { margin: 0; padding: 8px 12px; }
.token-refresh { min-height: 36px; }
.token-load-state { font-size: 12px; color: var(--muted); }
.surface-label { margin: 12px 0 0; font-size: 11px; }
</style>
