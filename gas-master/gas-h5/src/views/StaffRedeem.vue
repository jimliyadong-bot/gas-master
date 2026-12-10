<template>
  <div class="app-page redeem-page">
    <van-nav-bar title="扫码核销" left-arrow @click-left="$router.push('/staff')" />
    <ol class="redeem-steps" aria-label="核销流程">
      <li :class="{ 'is-current': !order && !completed, 'is-done': order || completed }" :aria-current="!order && !completed ? 'step' : undefined"><span>1</span>扫码核验</li>
      <li :class="{ 'is-current': !!order, 'is-done': !!completed }" :aria-current="order ? 'step' : undefined"><span>2</span>确认实际量</li>
      <li :class="{ 'is-current': !!completed }" :aria-current="completed ? 'step' : undefined"><span>3</span>完成核销</li>
    </ol>
    <van-notice-bar v-if="fatal" color="#b91c1c" :text="fatal" wrapable />

    <section class="scan-card" aria-label="司机核销码">
      <h2><label for="redeem-driver-code">司机核销码</label></h2>
      <van-field id="redeem-driver-code" v-model.trim="token" placeholder="微信扫码或手动输入32位码" aria-label="司机核销码" maxlength="32" class="mono-field" :disabled="busy || !!fatal" />
      <div class="scan-btn-row">
        <van-button block type="primary" icon="scan" class="staff-primary-btn" :disabled="busy || !!fatal" @click="onScan">微信扫一扫</van-button>
        <van-button block plain type="primary" class="staff-outline-btn" :disabled="busy || !!fatal || token.length !== 32" :loading="loading" @click="inspect">扫码核验订单</van-button>
      </div>
      <p class="scan-hint">核验不扣库存，加气后按实际量完成核销。</p>
      <van-button v-if="route.query.orderNo" block plain class="recover-button" :disabled="busy || !!fatal" @click="recover">恢复／查询本单结果</van-button>
    </section>

    <template v-if="order">
      <van-cell-group inset title="已核验，请与司机核对" class="verified-card">
        <van-cell title="订单号" :value="order.orderNo" />
        <van-cell title="站点/枪号" :value="`${order.stationName} / ${order.gunNo}号枪`" />
        <van-cell title="会员手机号" :value="order.memberPhone || '-'" />
        <van-cell title="实付金额" :value="`¥${order.payAmount}`" value-class="amount" />
        <van-cell title="预计气量" :label="order.rehearsal ? '演练订单，无实际加气' : '仅供参考，请填写实际量'" :value="`${order.estVolume} ${unit}`" />
        <van-cell title="核验截止" :value="deadline(order.expiresAtMillis)" label="刷新页面不续期；交班后须重新扫码" />
      </van-cell-group>
      <van-notice-bar v-if="pending" text="已有提交记录：保留原实际量，重试不会重复记账。也可查询服务器结果。" wrapable />
      <van-notice-bar v-if="draftError" :text="draftError" wrapable />
      <van-cell-group inset v-if="!order.rehearsal" title="实际加气量" class="volume-card">
        <van-field v-model="actualVolume" type="number" label="确认量" placeholder="请输入实际加气量" class="volume-field" :disabled="busy || !!pending || !!draftError">
          <template #right-icon><span class="unit-pill">{{ unit }}</span></template>
        </van-field>
      </van-cell-group>
      <div class="actions">
        <van-button block round type="primary" class="staff-primary-btn" :loading="submitting" :disabled="busy || !!fatal || !!draftError" @click="submit">{{ order.rehearsal ? '完成演练核销' : pending ? '按原实际量重试完成' : '在线完成核销' }}</van-button>
      </div>
    </template>

    <van-empty v-if="completed" class="completed-empty" :description="completed.rehearsal ? '演练核销完成，无实际加气' : `核销完成，实际量 ${completed.actualVolume} ${completed.gasType === 'CNG' ? 'm³' : 'kg'} 已记账`">
      <van-button round type="primary" size="small" class="staff-primary-btn" @click="$router.replace('/staff')">返回工作台</van-button>
    </van-empty>

    <section class="records-card" aria-label="本班核验记录">
      <div class="records-heading"><h2>本班核验记录</h2><van-button size="small" plain icon="replay" aria-label="刷新本班记录" :disabled="busy || !!fatal" @click="loadOpen(1)">刷新</van-button></div>
      <p class="records-hint">刷新或断线后，可从记录继续处理订单。</p>
      <p v-if="recordsError" class="records-hint" role="alert">{{ recordsError }}</p>
      <p v-else-if="recordsLoaded && !openRows.length" class="records-hint">本页暂无核验记录</p>
      <van-cell-group v-if="openRows.length || openPage > 1 || hasMore" :border="false">
        <van-cell v-for="row in openRows" :key="row.orderNo" :title="row.orderNo" :label="`${row.gasType} / ${row.gunNo}号枪 · ${['COMPLETED', 'DRILL_DONE'].includes(row.verificationStatus) ? '已完成，可查询回执' : '截止 ' + deadline(row.expiresAtMillis)}`" is-link :clickable="!busy && !fatal" @click="selectOpen(row)" />
        <van-cell v-if="openPage > 1" title="上一页" is-link :clickable="!busy && !fatal" @click="loadOpen(openPage - 1)" />
        <van-cell v-if="hasMore" title="下一页" is-link :clickable="!busy && !fatal" @click="loadOpen(openPage + 1)" />
      </van-cell-group>
    </section>
  </div>
</template>
<script setup>
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { showToast } from 'vant'
import { inspectRedeemToken, recoverRedeemVerification, openRedeemVerifications, redeemOrder } from '../api/h5'
import { scanQrCode } from '../api/scan'
import { confirmDialog } from '../api/request'
import { createStationIdentity } from '../utils/station-identity'
import { loadRedeemAttempt, retainRedeemAttempt, clearRedeemAttempt } from '../utils/redeem-attempt'
const route = useRoute()
const router = useRouter()
const token = ref('')
const order = ref(null)
const actualVolume = ref('')
const loading = ref(false)
const submitting = ref(false)
const completed = ref(null)
const pending = ref(null)
const draftError = ref('')
const fatal = ref('')
const openRows = ref([])
const openPage = ref(1)
const hasMore = ref(false)
const recordsError = ref(''), recordsLoaded = ref(false)
const busy = computed(() => loading.value || submitting.value)
const unit = computed(() => order.value?.gasType === 'CNG' ? 'm³' : 'kg')
let live = true
let sequence = 0
let identity
try {
  identity = createStationIdentity(localStorage, error => {
    sequence++
    fatal.value = error.message
    order.value = null
    completed.value = null
    openRows.value = []
  })
} catch { fatal.value = '登录身份不可用，请重新授权' }
const storageChanged = event => identity?.storageChanged(event)
watch(token, () => {
  order.value = null
  completed.value = null
  actualVolume.value = ''
  pending.value = null
  draftError.value = ''
}, { flush: 'sync' })
watch(() => route.query.orderNo, value => {
  if (value === order.value?.orderNo || value === completed.value?.orderNo) return
  sequence++
  order.value = null
  completed.value = null
  loading.value = false
  submitting.value = false
  recover()
})
function current(request) {
  identity.assertCurrent()
  return live && request === sequence
}
function deadline(millis) {
  const value = Number(millis)
  return Number.isFinite(value) && value > 0 ? new Date(value).toLocaleString('zh-CN', { timeZone: 'Asia/Shanghai', hour12: false }) : '-'
}
function display(data) {
  pending.value = null
  draftError.value = ''
  completed.value = null
  order.value = null
  if (!data) { showToast('本班无可恢复核验，请重新扫码'); return }
  if (['COMPLETED', 'DRILL_DONE'].includes(data.verificationStatus)) {
    completed.value = data
    openRows.value = openRows.value.map(row => row.orderNo === data.orderNo ? { ...row, verificationStatus: 'COMPLETED' } : row)
    try { clearRedeemAttempt(sessionStorage, data) } catch { showToast('已完成，原重试记录未能清理') }
    return
  }
  order.value = data
  actualVolume.value = '' // Never silently use estimated quantity as confirmed actual quantity.
  try {
    pending.value = loadRedeemAttempt(sessionStorage, data)
    if (pending.value) actualVolume.value = pending.value.actualVolume
  } catch (error) { draftError.value = error.message }
}
async function inspect() {
  if (busy.value || fatal.value) return
  if (!/^[0-9a-f]{32}$/.test(token.value)) { showToast('请输入正确的32位核销码'); return }
  const requested = token.value
  const request = ++sequence
  loading.value = true
  try {
    const data = (await inspectRedeemToken(requested, identity)).data
    if (!current(request)) return
    // Persist the recovery route before showing editable state. Async identity guards may delay navigation.
    // Only a non-secret order number goes into the URL; recovery reauthorizes at the server.
    await router.replace({ query: { ...route.query, orderNo: data.orderNo } })
    if (current(request) && route.query.orderNo === data.orderNo) display(data)
  } catch { /* request interceptor reports errors; preserve the existing verified context */ }
  finally { if (live && request === sequence) loading.value = false }
}
async function recover() {
  if (busy.value || fatal.value || typeof route.query.orderNo !== 'string') return
  const request = ++sequence
  loading.value = true
  try {
    const data = (await recoverRedeemVerification(route.query.orderNo, identity)).data
    if (current(request)) display(data)
  } catch { if (live && request === sequence) order.value = null }
  finally { if (live && request === sequence) loading.value = false }
}
async function loadOpen(page = 1) {
  if (busy.value || fatal.value) return
  recordsError.value = ''; recordsLoaded.value = false
  const request = ++sequence
  loading.value = true
  try {
    const data = (await openRedeemVerifications(page, identity)).data
    if (current(request)) { openRows.value = data.rows; openPage.value = data.page; hasMore.value = data.hasMore; recordsLoaded.value = true }
  } catch { if (live && request === sequence) { openRows.value = []; recordsError.value = '核验记录加载失败，请点击刷新重试' } }
  finally { if (live && request === sequence) loading.value = false }
}
async function selectOpen(row) {
  if (busy.value || fatal.value) return
  if (route.query.orderNo === row.orderNo) await recover()
  else await router.replace({ query: { ...route.query, orderNo: row.orderNo } })
}
async function onScan() {
  if (busy.value || fatal.value) return
  const request = ++sequence
  loading.value = true
  let value
  try { value = await scanQrCode(); if (!current(request)) return }
  catch { return }
  finally { if (live && request === sequence) loading.value = false }
  if (value) { token.value = value.trim(); await inspect() }
}
async function submit() {
  if (busy.value || fatal.value || !order.value || draftError.value) return
  const submitted = order.value
  const volume = submitted.rehearsal ? '0' : actualVolume.value.trim()
  if (!/^(?:0|[1-9]\d*)(?:\.\d{1,2})?$/.test(volume) || (!submitted.rehearsal && !(Number(volume) > 0))) {
    showToast('实际加气量须大于0且最多两位小数'); return
  }
  const request = ++sequence
  submitting.value = true // Includes the confirmation dialog, preventing double-click races.
  try {
    identity.assertCurrent()
    if (!await confirmDialog(submitted.rehearsal ? '确认完成本次演练？实际加气量为零。' : `确认实际加气量为 ${volume} ${unit.value}？`)) return
    if (!current(request) || order.value !== submitted) return
    let attempt
    try { attempt = retainRedeemAttempt(sessionStorage, submitted, volume) }
    catch (error) { draftError.value = error.message; return }
    pending.value = attempt
    const data = (await redeemOrder({ verificationId: attempt.verificationId, shiftId: attempt.shiftId, actualVolume: attempt.actualVolume }, identity)).data
    if (!current(request)) return
    token.value = ''
    display({ ...submitted, actualVolume: data.actualVolume, verificationStatus: 'COMPLETED' })
    showToast('核销成功')
  } catch { /* Unknown outcome: preserve the exact submitted quantity for retry/recovery. */ }
  finally { if (live && request === sequence) submitting.value = false }
}
onMounted(async () => {
  window.addEventListener('storage', storageChanged)
  await recover()
  if (live && !fatal.value) await loadOpen(1)
})
onBeforeUnmount(() => { live = false; sequence++; window.removeEventListener('storage', storageChanged) })
</script>

<style scoped>
.redeem-steps { display: flex; align-items: center; justify-content: space-between; gap: 8px; margin: 18px 16px; padding: 0; list-style: none; }
.redeem-steps li { display: flex; align-items: center; gap: 5px; font-size: 11px; line-height: 1.5; color: var(--muted); }
.redeem-steps li span { display: grid; place-items: center; width: 20px; height: 20px; flex-shrink: 0; border-radius: 50%; background: #e5ebf4; font-size: 10px; }
.redeem-steps li.is-current { color: var(--staff-deep); font-weight: 700; }
.redeem-steps li.is-current span { background: var(--staff); color: #fff; }
.redeem-steps li.is-done span { background: var(--staff-soft); color: var(--staff-deep); }
.scan-card, .records-card { margin: 0 16px 14px; padding: 16px; border: 1px solid var(--line-strong); border-radius: 14px; background: var(--surface); }
.scan-card h2, .records-heading h2 { margin: 0; font-size: 15px; color: var(--ink); }
.scan-card .mono-field { margin: 14px 0 12px; padding: 11px 12px; border: 1px solid var(--line-strong); border-radius: 9px; background: #f8fafc; }
.scan-card .mono-field::after { display: none; }
.scan-card .van-button, .redeem-page > .actions .van-button { min-height: 40px; height: 40px; border-radius: 10px; font-size: 13px; }
.scan-hint, .records-hint { margin: 12px 0 0; font-size: 11px; line-height: 1.7; color: var(--muted); }
.scan-card .recover-button { margin-top: 12px; color: var(--ink-2); border-color: var(--line-strong); background: var(--surface); box-shadow: none; }
.records-heading { display: flex; align-items: center; justify-content: space-between; gap: 10px; }
.records-heading .van-button { min-height: 30px; height: 30px; padding: 0 10px; border-radius: 8px; box-shadow: none; }
.records-card :deep(.van-cell) { padding: 10px 0; font-size: 12px; }
.records-card :deep(.van-cell__label) { font-size: 11px; }
.records-card .van-cell-group { margin-top: 8px; border-radius: 0; box-shadow: none; }
.verified-card :deep(.van-cell), .volume-card :deep(.van-cell) { padding: 10px 14px; font-size: 13px; }
.verified-card :deep(.van-cell__label) { font-size: 11px; }
.verified-card, .volume-card { border-radius: 14px; box-shadow: none; }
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
.verified-card {
  border-color: var(--staff-border);
}
.volume-field :deep(.van-field__control) {
  font-size: 20px;
  font-weight: 800;
  color: var(--staff-deep);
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
</style>
