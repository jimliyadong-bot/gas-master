<template>
  <div class="app-page">
    <van-nav-bar title="会员码" left-arrow @click-left="$router.back()" />
    <PageIntro icon="scan" eyebrow="MEMBER PASS" title="你的会员身份凭据" description="到站后向加气员出示，便于识别会员并代下单。" compact />
    <van-notice-bar v-if="fatal" :text="fatal" wrapable />

    <div class="token-card">
      <div class="token-card__header">
        <div class="token-header-left">
          <div class="token-symbol"><AppIcon name="user" :size="21" /></div>
          <div>
            <div class="token-title">请向加气员出示会员码</div>
            <div class="token-subtitle">加气会员电子通行证</div>
          </div>
        </div>
        <span class="token-card__badge"><i class="token-card__dot" aria-hidden="true"></i>动态加密</span>
      </div>
      <div class="token-card__divider" aria-hidden="true"></div>
      <div class="token-card__body">
        <DynamicQr :value="token?.token" :expires-at="token?.expireAtMillis" label="会员动态二维码" />
        <p class="surface-label">动态凭据 · 请勿向无关人员转发</p>
        <div class="token-countdown">
          <AppIcon name="clock" :size="14" />
          <van-count-down :key="countdownKey" :time="countdownMs" format="ss 秒后刷新" @finish="onCountdownFinish" />
        </div>
      </div>
    </div>

    <div class="pad">
      <van-button round block plain type="primary" :loading="loading" :disabled="loading || !!fatal" @click="refresh(true)">刷新会员码</van-button>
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
  gap: 11px;
  min-width: 0;
}
.token-card { margin-top: 2px; }
</style>
