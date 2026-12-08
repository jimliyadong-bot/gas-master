<template>
  <div class="app-page">
    <van-nav-bar title="会员码代下单" left-arrow @click-left="$router.push('/staff')" />
    <PageIntro icon="scan" tone="green" eyebrow="ASSISTED ORDER" title="识别会员，协助下单" description="扫码或输入会员码，创建后仍需司机确认并付款。" compact />
    <div class="steps-strip steps-strip--staff"><b>01 识别会员</b><i></i><span>02 核对金额</span><i></i><span>03 司机确认</span></div>

    <van-cell-group inset title="司机会员码">
      <van-field v-model.trim="token" label="会员码" placeholder="微信扫码或手动输入32位码" maxlength="32" class="mono-field" />
    </van-cell-group>
    <div class="actions">
      <div class="scan-btn-row">
        <van-button block round type="primary" plain class="staff-outline-btn" @click="onScan">微信扫一扫</van-button>
        <van-button block round type="primary" class="staff-primary-btn" :disabled="token.length !== 32" :loading="loading" @click="inspect">识别会员并选枪</van-button>
      </div>
    </div>

    <template v-if="info">
      <van-cell-group inset title="会员与站点" class="verified-card">
        <van-cell title="会员手机号" :value="info.memberPhone" />
        <van-cell title="下单站点" :value="info.stationName" />
      </van-cell-group>
      <van-cell-group inset title="选择枪">
        <van-radio-group v-model="gunId" class="guns">
          <van-radio v-for="g in info.guns" :key="g.gunId" :name="g.gunId" :disabled="!g.enabled">
            {{ g.gasType }} {{ g.gunNo }}号枪
            <span class="price">{{ g.unitPrice ? `¥${g.unitPrice}` : '未定价' }}</span>
          </van-radio>
        </van-radio-group>
      </van-cell-group>
      <van-cell-group inset title="订单金额">
        <van-field v-model="amount" type="number" label="金额" placeholder="请输入金额" class="amount-field">
          <template #right-icon><span class="unit-pill">元</span></template>
        </van-field>
      </van-cell-group>
      <div class="actions">
        <van-button block round type="primary" class="staff-primary-btn" :loading="submitting" @click="submit">创建待司机确认订单</van-button>
      </div>
    </template>

    <van-empty v-if="created" class="completed-empty" :description="`订单 ${created.orderNo} 已创建，等待司机在H5确认并支付`">
      <van-button round type="primary" size="small" class="staff-primary-btn" @click="$router.replace('/staff')">返回工作台</van-button>
    </van-empty>
  </div>
</template>

<script setup>
import { ref, watch } from 'vue'
import { showToast } from 'vant'
import { onUnmounted } from 'vue'
import { createStationIdentity } from '../utils/station-identity'
import { inspectMemberToken, createProxyOrder } from '../api/h5'
import { scanQrCode } from '../api/scan'

const DECIMAL_PATTERN = /^(?:0|[1-9]\d*)(?:\.\d{1,2})?$/
const token = ref('')
const inspectedToken = ref('')
const info = ref(null)
const gunId = ref(null)
const amount = ref('')
const loading = ref(false)
const submitting = ref(false)
const created = ref(null)
let inspectSequence = 0
let live = true
const identity = createStationIdentity(localStorage, () => { inspectSequence++; info.value = null; created.value = null })
const storageChanged = event => identity.storageChanged(event)
window.addEventListener('storage', storageChanged)
onUnmounted(() => { live = false; inspectSequence++; window.removeEventListener('storage', storageChanged) })

watch(token, () => {
  inspectSequence++
  loading.value = false
  inspectedToken.value = ''
  info.value = null
  gunId.value = null
}, { flush: 'sync' })

async function inspect() {
  identity.assertCurrent()
  const requestedToken = token.value.trim()
  if (requestedToken.length !== 32) return
  const sequence = ++inspectSequence
  inspectedToken.value = ''
  info.value = null
  created.value = null
  loading.value = true
  try {
    const data = (await inspectMemberToken(requestedToken, identity)).data
    if (!live || sequence !== inspectSequence || requestedToken !== token.value) return
    inspectedToken.value = requestedToken
    info.value = data
    gunId.value = (data.guns || []).find(g => g.enabled)?.gunId || null
  } finally {
    if (sequence === inspectSequence) loading.value = false
  }
}
async function onScan() {
  const value = await scanQrCode()
  if (value) { token.value = value.trim(); await inspect() }
}
async function submit() {
  identity.assertCurrent()
  if (!info.value || inspectedToken.value !== token.value) { showToast('会员码已变化，请重新识别'); return }
  if (!gunId.value) { showToast('请选择有当前价格的加气枪'); return }
  const orderAmount = amount.value.trim()
  if (!DECIMAL_PATTERN.test(orderAmount) || !(Number(orderAmount) >= 0.01)) { showToast('金额至少0.01元且最多两位小数'); return }
  const submittedToken = inspectedToken.value
  const submittedInfo = info.value
  submitting.value = true
  try {
    const result = (await createProxyOrder({ token: submittedToken, shiftId: submittedInfo.shiftId, gunId: gunId.value, orderAmount }, identity)).data
    identity.assertCurrent()
    if (!live) return
    if (info.value === submittedInfo) info.value = null
    if (token.value === submittedToken) token.value = ''
    created.value = result
    showToast('已创建，等待司机确认')
  } finally { submitting.value = false }
}
</script>

<style scoped>
.scan-btn-row {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
}
.staff-primary-btn {
  background: linear-gradient(135deg, #129c7c 0%, #0a6d57 100%) !important;
  box-shadow: var(--shadow-staff) !important;
}
.staff-outline-btn {
  background: var(--staff-soft) !important;
  border-color: var(--staff-border) !important;
  color: var(--staff-deep) !important;
}
.mono-field :deep(.van-field__control) {
  font-family: ui-monospace, SFMono-Regular, Consolas, monospace;
  font-size: 13px;
}
.verified-card { border-color: var(--staff-border); }
.amount-field :deep(.van-field__control) {
  font-size: 20px;
  font-weight: 800;
  color: var(--ink);
}
.unit-pill {
  display: inline-flex;
  align-items: center;
  padding: 2px 9px;
  border-radius: 6px;
  background: var(--staff-soft);
  color: var(--staff-deep);
  font-size: 12px;
  font-weight: 700;
}
.completed-empty {
  border-color: var(--staff-border);
  background: #f3fbf8;
}
@media (max-width: 340px) {
  .scan-btn-row { grid-template-columns: 1fr; }
}
</style>
