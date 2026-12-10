<template>
  <div class="app-page">
    <van-nav-bar title="绑定手机号" left-arrow @click-left="$router.back()" />
    <p class="bind-intro">验证本人手机号，用于下单与会员身份识别。</p>
    <van-notice-bar v-if="fatal" :text="fatal" wrapable />
    <van-form @submit="onSubmit">
      <van-cell-group inset>
        <van-field
          v-model="phone"
          name="phone"
          label="手机号"
          placeholder="请输入 11 位手机号"
          type="digit"
          maxlength="11"
          :readonly="sending || submitting"
          :rules="[
            { required: true, message: '请输入手机号' },
            { pattern: /^1[3-9]\d{9}$/, message: '手机号格式不正确' }
          ]"
        />
        <van-field
          v-model="code"
          name="code"
          label="验证码"
          placeholder="6 位验证码"
          type="digit"
          maxlength="6"
          :readonly="submitting"
          :rules="[{ required: true, message: '请输入验证码' }, { pattern: /^\d{6}$/, message: '请输入 6 位验证码' }]"
        >
          <template #button>
            <van-button size="small" type="primary" plain class="code-btn" native-type="button" :disabled="countdown > 0 || submitting || !!fatal" :loading="sending" @click="onSend">
              {{ countdown > 0 ? `${countdown}s 后重发` : '获取验证码' }}
            </van-button>
          </template>
        </van-field>
      </van-cell-group>
      <div class="submit">
        <van-button round block type="primary" native-type="submit" :disabled="sending || !!fatal" :loading="submitting">验证并绑定</van-button>
      </div>
    </van-form>
    <div class="security-note">
      <AppIcon name="shield" :size="16" />
      <p>验证码5分钟内有效，请勿将验证码提供给他人。</p>
    </div>
  </div>
</template>

<script setup>
import AppIcon from '../components/AppIcon.vue'
import { ref, onUnmounted } from 'vue'
import { showToast } from 'vant'
import { useRoute, useRouter } from 'vue-router'
import { sendCode, bindPhone } from '../api/h5'
import { useAuthStore } from '../stores/auth'
import { createStationIdentity } from '../utils/station-identity'

const router = useRouter()
const route = useRoute()
const auth = useAuthStore()
const phone = ref('')
const code = ref('')
const sending = ref(false)
const submitting = ref(false)
const countdown = ref(0)
let timer = null
let live = true
const fatal = ref('')
let identity
try { identity = createStationIdentity(localStorage, error => { fatal.value = error.message }) }
catch { fatal.value = '登录身份不可用，请重新授权' }
const storageChanged = event => identity?.storageChanged(event)
window.addEventListener('storage', storageChanged)

async function onSend() {
  if (!live || sending.value || submitting.value || countdown.value > 0 || fatal.value) return
  if (!/^1[3-9]\d{9}$/.test(phone.value)) {
    showToast('请输入正确的手机号')
    return
  }
  sending.value = true
  try {
    await sendCode(phone.value, identity)
    if (!live) return
    identity.assertCurrent()
    showToast('验证码已发送')
    countdown.value = 60
    timer = setInterval(() => {
      countdown.value--
      if (countdown.value <= 0) clearInterval(timer)
    }, 1000)
  } catch (e) {
    /* 错误提示由拦截器统一处理 */
  } finally {
    sending.value = false
  }
}

async function onSubmit() {
  if (!live || submitting.value || sending.value || fatal.value || !/^1[3-9]\d{9}$/.test(phone.value) || !/^\d{6}$/.test(code.value)) return
  submitting.value = true
  try {
    const res = await bindPhone(phone.value, code.value, identity)
    if (!live) return
    identity.assertCurrent()
    if (typeof res.token !== 'string' || !res.token.trim()) {
      showToast('无法确认绑定结果，请重新授权查看')
      return
    }
    auth.setToken(res.token)
    showToast('绑定成功')
    const stationCode = route.query.station
    router.replace(typeof stationCode === 'string' && stationCode.trim()
      ? { name: 'station', params: { code: stationCode } } : '/mine')
  } catch (e) {
    /* 错误提示由拦截器统一处理 */
  } finally {
    submitting.value = false
  }
}

onUnmounted(() => {
  live = false
  window.removeEventListener('storage', storageChanged)
  if (timer) clearInterval(timer)
})
</script>

<style scoped>
.bind-intro { margin: 18px 20px 12px; font-size: 13px; line-height: 1.6; color: var(--muted); }
.submit { padding-top: 14px; }
.app-page :deep(.van-field__label) { width: 56px; }
.app-page :deep(.van-cell) { padding: 14px; }
.code-btn { min-width: 96px; font-weight: 600; }
.security-note {
  display: flex;
  align-items: center;
  gap: 8px;
  margin: 4px 16px 0;
  padding: 12px 14px;
  border-radius: 12px;
  background: rgba(255, 255, 255, 0.72);
  border: 1px solid var(--line);
  color: var(--muted);
  font-size: 12px;
  line-height: 1.6;
}
.security-note svg { color: var(--brand); flex-shrink: 0; }
</style>
