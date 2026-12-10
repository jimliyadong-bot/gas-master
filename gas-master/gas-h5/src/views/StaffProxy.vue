<template>
  <div class="app-page proxy-page">
    <van-nav-bar title="会员码代下单" left-arrow @click-left="$router.push('/staff')" />
    <ol class="proxy-steps" aria-label="代下单流程">
      <li :class="{ 'is-current': !info && !created, 'is-done': info || created }" :aria-current="!info && !created ? 'step' : undefined"><span>1</span>识别会员</li>
      <li :class="{ 'is-current': !!info, 'is-done': !!created }" :aria-current="info ? 'step' : undefined"><span>2</span>选枪填金额</li>
      <li :class="{ 'is-current': !!created && !info }" :aria-current="created && !info ? 'step' : undefined"><span>3</span>司机确认</li>
    </ol>

    <van-notice-bar v-if="fatal || error" :text="fatal || error" wrapable :scrollable="false" />

    <section class="proxy-card scan-card" aria-label="司机会员码">
      <h2><label for="proxy-member-code">司机会员码</label></h2>
      <van-field id="proxy-member-code" v-model.trim="token" aria-label="司机会员码" placeholder="微信扫码或手动输入32位码" maxlength="32" class="mono-field" :disabled="busy || !!fatal" />
      <div class="scan-btn-row">
        <van-button block type="primary" icon="scan" class="staff-primary-btn" :disabled="busy || !!fatal" :loading="scanning" @click="onScan">微信扫一扫</van-button>
        <van-button block plain type="primary" class="staff-outline-btn" :disabled="busy || !!fatal || token.length !== 32" :loading="loading" @click="inspect">识别会员并选枪</van-button>
      </div>
      <p class="scan-hint">创建订单后，由司机确认并付款。</p>
    </section>

    <template v-if="info">
      <van-cell-group inset class="verified-card">
        <van-cell title="会员手机号" :value="info.memberPhone" />
        <van-cell title="下单站点" :value="info.stationName" />
      </van-cell-group>
      <section class="proxy-card order-form" aria-label="选枪与金额">
        <h2>选择加气枪</h2>
        <van-radio-group v-model="gunId" class="guns">
          <van-radio v-for="g in info.guns" :key="g.gunId" :name="g.gunId" :disabled="busy || !g.enabled">
            <span class="gun-name">{{ g.gasType }} · {{ g.gunNo }}号枪</span>
            <span class="price">{{ g.unitPrice ? `¥${g.unitPrice}` : '未定价' }}</span>
          </van-radio>
        </van-radio-group>
        <p v-if="!info.guns?.some(g => g.enabled)" class="scan-hint">暂无可用加气枪，请联系站点管理员设置当前价格。</p>
        <h2 class="amount-heading"><label for="proxy-order-amount">订单金额</label></h2>
        <van-field id="proxy-order-amount" v-model="amount" type="number" aria-label="订单金额" placeholder="请输入金额" class="amount-field" :disabled="busy || !!fatal">
          <template #right-icon><span class="unit-pill">元</span></template>
        </van-field>
      </section>
      <div class="actions submit-actions">
        <van-button block round type="primary" class="staff-primary-btn" :loading="submitting" :disabled="busy || !!fatal || !gunId" @click="submit">创建待司机确认订单</van-button>
      </div>
    </template>

    <van-empty v-if="created" class="completed-empty" :description="`订单 ${created.orderNo} 已创建，等待司机确认并付款`">
      <van-button round type="primary" size="small" class="staff-primary-btn" @click="$router.replace('/staff')">返回工作台</van-button>
    </van-empty>
  </div>
</template>

<script setup>
import { computed, onUnmounted, ref, watch } from 'vue'
import { showToast } from 'vant'
import { createStationIdentity } from '../utils/station-identity'
import { inspectMemberToken, createProxyOrder } from '../api/h5'
import { scanQrCode } from '../api/scan'

const DECIMAL_PATTERN = /^(?:0|[1-9]\d*)(?:\.\d{1,2})?$/
const token = ref(''), inspectedToken = ref(''), info = ref(null), gunId = ref(null), amount = ref('')
const loading = ref(false), submitting = ref(false), scanning = ref(false), created = ref(null)
const fatal = ref(''), error = ref('')
const busy = computed(() => loading.value || submitting.value || scanning.value)
let sequence = 0, live = true, identity
try {
  identity = createStationIdentity(localStorage, failure => {
    sequence++; fatal.value = failure.message; info.value = null; created.value = null
    loading.value = false; submitting.value = false; scanning.value = false
  })
} catch { fatal.value = '登录身份不可用，请重新授权' }
const storageChanged = event => identity?.storageChanged(event)
window.addEventListener('storage', storageChanged)
onUnmounted(() => { live = false; sequence++; window.removeEventListener('storage', storageChanged) })
function current(request) { identity.assertCurrent(); return live && request === sequence }
watch(token, () => {
  sequence++; loading.value = false; inspectedToken.value = ''; info.value = null
  gunId.value = null; amount.value = ''; created.value = null; error.value = ''
}, { flush: 'sync' })

async function inspect() {
  if (busy.value || fatal.value) return
  const requestedToken = token.value.trim()
  if (!/^[0-9a-f]{32}$/.test(requestedToken)) { showToast('请输入正确的32位会员码'); return }
  const request = ++sequence
  inspectedToken.value = ''; info.value = null; created.value = null; error.value = ''; loading.value = true
  try {
    const data = (await inspectMemberToken(requestedToken, identity)).data
    if (!current(request) || requestedToken !== token.value) return
    inspectedToken.value = requestedToken; info.value = data
    gunId.value = (data.guns || []).find(g => g.enabled)?.gunId ?? null
  } catch (failure) {
    if (live && request === sequence && !fatal.value) error.value = failure.message || '会员识别失败，请重试'
  } finally { if (live && request === sequence) loading.value = false }
}
async function onScan() {
  if (busy.value || fatal.value) return
  const request = ++sequence
  scanning.value = true
  let value
  try { value = await scanQrCode(); if (!current(request)) return }
  catch { return }
  finally { if (live && request === sequence) scanning.value = false }
  if (value) { token.value = value.trim(); await inspect() }
}
async function submit() {
  if (busy.value || fatal.value) return
  if (!info.value || inspectedToken.value !== token.value) { showToast('会员码已变化，请重新识别'); return }
  if (!info.value.guns?.some(g => g.gunId === gunId.value && g.enabled)) { showToast('请选择有当前价格的加气枪'); return }
  const orderAmount = amount.value.trim()
  if (!DECIMAL_PATTERN.test(orderAmount) || !(Number(orderAmount) >= 0.01)) { showToast('金额至少0.01元且最多两位小数'); return }
  const request = ++sequence
  const command = { token: inspectedToken.value, shiftId: info.value.shiftId, gunId: gunId.value, orderAmount }
  submitting.value = true; error.value = ''
  try {
    const result = (await createProxyOrder(command, identity)).data
    if (!current(request)) return
    token.value = ''; info.value = null; created.value = result
    showToast('已创建，等待司机确认')
  } catch (failure) {
    if (live && request === sequence && !fatal.value) error.value = `${failure.message || '提交结果未确认'}；请先到工作台核对待司机确认订单，再决定是否重试。`
  } finally { if (live) submitting.value = false }
}
</script>

<style scoped>
.proxy-steps { display: flex; align-items: center; justify-content: space-between; gap: 8px; margin: 18px 16px; padding: 0; list-style: none; }
.proxy-steps li { display: flex; align-items: center; gap: 5px; font-size: 11px; line-height: 1.5; color: var(--muted); }
.proxy-steps li span { display: grid; place-items: center; width: 20px; height: 20px; flex-shrink: 0; border-radius: 50%; background: #e5ebf4; font-size: 10px; }
.proxy-steps li.is-current { color: var(--staff-deep); font-weight: 700; }
.proxy-steps li.is-current span { background: var(--staff); color: #fff; }
.proxy-steps li.is-done span { background: var(--staff-soft); color: var(--staff-deep); }
.proxy-card { margin: 0 16px 14px; padding: 16px; border: 1px solid var(--line-strong); border-radius: 14px; background: var(--surface); }
.proxy-card h2 { margin: 0; font-size: 15px; color: var(--ink); }
.scan-card .mono-field, .amount-field { margin: 14px 0 12px; padding: 11px 12px; border: 1px solid var(--line-strong); border-radius: 9px; background: #f8fafc; }
.scan-card .mono-field::after, .amount-field::after { display: none; }
.scan-card .van-button, .submit-actions .van-button { height: 40px; min-height: 40px; border-radius: 10px; font-size: 13px; }
.scan-hint { margin: 12px 0 0; font-size: 11px; line-height: 1.7; color: var(--muted); }
.verified-card { margin-bottom: 14px; border-radius: 14px; box-shadow: none; }
.verified-card :deep(.van-cell) { padding: 10px 14px; font-size: 13px; }
.order-form .guns { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 8px; padding: 0; margin: 12px 0 18px; }
.order-form .guns :deep(.van-radio) { min-width: 0; margin: 0; padding: 12px 10px; border: 1px solid var(--line-strong); border-radius: 10px; background: #f8fafc; }
.order-form .guns :deep(.van-radio:has(.van-radio__icon--checked)) { border-color: var(--staff); background: var(--staff-soft); box-shadow: none; }
.order-form .guns :deep(.van-radio:has(.van-radio__icon--disabled)) { opacity: 0.55; }
.order-form .guns :deep(.van-radio__label) { min-width: 0; margin-left: 7px; font-size: 12px; line-height: 1.5; overflow-wrap: anywhere; }
.order-form .guns :deep(.van-radio__icon--checked .van-icon) { background: var(--staff); border-color: var(--staff); }
.gun-name, .price { display: block; }
.order-form .guns .price { display: block; margin: 3px 0 0; padding: 0; background: none; font-size: 11px; color: var(--muted); }
.order-form .amount-field { margin-bottom: 0; }
.submit-actions { padding-top: 0; }
.scan-btn-row {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
}
.staff-primary-btn {
  background: var(--staff) !important;
  border-color: var(--staff) !important;
  box-shadow: none !important;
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
  .scan-btn-row { gap: 8px; }
  .scan-btn-row .van-button { padding-inline: 8px; font-size: 12px; }
}
</style>
