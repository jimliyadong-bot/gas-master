<template>
  <div class="app-page">
    <van-nav-bar :title="station.stationName || '加气下单'" left-arrow @click-left="$router.back()" />
    <van-notice-bar v-if="fatal" :text="fatal" wrapable />
    <section v-if="attempt?.pending" class="pending-order">
      <h2>订单结果待确认</h2>
      <p>已保留本次下单内容，请先重试确认结果，避免重复下单。</p>
      <dl><div><dt>站点</dt><dd>{{ attempt.fields.stationName }}</dd></div><div><dt>加气金额</dt><dd>¥{{ attempt.fields.orderAmount }}</dd></div></dl>
      <van-button block type="primary" :loading="submitting" :disabled="!!fatal" @click="onSubmit">重试原订单</van-button>
      <van-button block plain to="/orders" :disabled="submitting">查看我的订单</van-button>
    </section>
    <div v-else-if="loading" class="station-state" role="status"><van-loading>正在加载站点…</van-loading></div>
    <van-empty v-else-if="error" image="error" :description="error"><van-button size="small" type="primary" :disabled="!!fatal" @click="loadStation">重新加载</van-button></van-empty>
    <van-empty v-else-if="!station.guns?.length" description="本站暂无可用加气枪"><van-button size="small" @click="loadStation">刷新站点</van-button></van-empty>
    <template v-else>
      <p class="station-hint">请核对站点与枪号，再输入加气金额。</p>

      <van-cell-group inset title="选择枪">
        <van-radio-group v-model="gunId" direction="horizontal" class="guns" :disabled="submitting || !!fatal" @change="onGunChange">
          <van-radio v-for="g in station.guns" :key="g.gunId" :name="g.gunId" :disabled="!g.unitPrice"
                     :class="g.gasType === 'LNG' ? 'gun-lng' : 'gun-cng'">
            {{ g.gasType }} {{ g.gunNo }} 号枪
            <span class="price">{{ g.unitPrice ? `¥${g.unitPrice}/${g.gasType === 'CNG' ? 'm³' : 'kg'}` : '未定价' }}</span>
          </van-radio>
        </van-radio-group>
        <p v-if="!gunId" class="station-hint">暂无已定价加气枪，请联系站点工作人员。</p>
      </van-cell-group>

      <van-cell-group inset title="输入金额" class="amount-card">
        <van-field v-model="amount" type="number" label="金额" placeholder="请输入加气金额（元）"
                   :readonly="submitting || !!fatal" :error-message="amountError" class="amount-input" @input="debouncedPreview">
          <template #right-icon><span class="unit-badge">元</span></template>
        </van-field>
      </van-cell-group>

      <div v-if="previewLoading" class="preview-loading" role="status"><van-loading size="18">正在核算金额…</van-loading></div>
      <div v-if="preview" class="preview">
        <van-cell-group inset title="费用明细">
          <van-cell title="单价" :value="`¥${preview.unitPrice}`" />
          <van-cell title="预计气量" :value="`${preview.estVolume} ${preview.gasType === 'CNG' ? 'm³' : 'kg'}`" value-class="volume-value" />
          <van-cell v-if="!preview.rehearsal" title="优惠券" :value="couponText" :is-link="preview.coupons.length > 0" @click="showCoupons = preview.coupons.length > 0" />
          <van-cell v-if="!preview.rehearsal" title="优惠" :value="`-¥${preview.discountAmount}`" value-class="discount-value" />
          <van-cell title="应付" :value="`¥${preview.payAmount}`" value-class="amount" class="pay-total-cell" />
        </van-cell-group>
        <div v-if="!preview.rehearsal && !preview.realPaymentAvailable" class="tip">线上支付暂未开放，提交后订单将保持待支付。</div>
        <div class="tip">{{ preview.rehearsal ? '演练订单，不收款、不加气' : '预计气量按原价计算，仅供参考；每单最多使用一张优惠券' }}</div>
      </div>

      <van-popup v-model:show="showCoupons" position="bottom" round class="coupon-sheet" safe-area-inset-bottom>
        <van-nav-bar title="选择优惠券" right-text="关闭" @click-right="showCoupons = false" />
        <van-cell-group>
          <van-cell title="不使用优惠券" @click="chooseCoupon(null)">
            <template #right-icon><van-icon v-if="!selectedCouponId" name="success" color="#1b6ef3" /></template>
          </van-cell>
          <van-cell v-for="coupon in preview?.coupons || []" :key="coupon.couponId"
                    :title="`${coupon.templateName} ¥${coupon.faceValue}`"
                    :label="`${Number(coupon.thresholdAmount) > 0 ? `满${coupon.thresholdAmount}元 · ` : ''}${coupon.expireAt}到期`"
                    @click="chooseCoupon(coupon.couponId)">
            <template #right-icon><van-icon v-if="selectedCouponId === coupon.couponId" name="success" color="#1b6ef3" /></template>
          </van-cell>
        </van-cell-group>
      </van-popup>

      <div class="pad">
        <van-button round block type="primary" :disabled="!canSubmit" :loading="submitting" @click="onSubmit">
          {{ preview?.rehearsal ? '确认演练（不扣款）' : '提交订单' }}
        </van-button>
      </div>
    </template>
  </div>
</template>

<script setup>
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { showToast } from 'vant'
import { useRoute, useRouter } from 'vue-router'
import { stationEntry, previewOrder, createOrder, payOrder } from '../api/h5'
import { createStationIdentity } from '../utils/station-identity'
import { createStationDraft } from '../utils/station-draft'
import { useAuthStore } from '../stores/auth'

const DECIMAL_PATTERN = /^(?:0|[1-9]\d*)(?:\.\d{1,2})?$/
const route = useRoute()
const router = useRouter()
const station = ref({})
const gunId = ref(null)
const amount = ref('')
const selectedCouponId = ref(null)
const attempt = ref(null)
let draft
const showCoupons = ref(false)
const preview = ref(null)
const previewLoading = ref(false)
const error = ref('')
const submitting = ref(false)
const loading = ref(true)
const fatal = ref('')
let live = true
let stationSequence = 0
let identity
try { identity = createStationIdentity(localStorage, e => { fatal.value = e.message; preview.value = null; previewSequence++ }) }
catch { fatal.value = '登录身份不可用，请重新授权' }
const storageChanged = event => identity?.storageChanged(event)
let previewTimer = null
let previewSequence = 0
try {
  const memberId = useAuthStore().me?.memberId
  if (memberId == null) throw new Error('会员身份不可用，请重新进入')
  draft = createStationDraft(`gas:consumer-order:v1:${memberId}`, { stationCode: '', stationName: '', gunId: '', orderAmount: '', couponId: '' }, sessionStorage)
  attempt.value = draft.read()
} catch (e) { fatal.value = e.message || '无法保留下单记录，请检查浏览器存储设置' }

const amountError = computed(() => amount.value && (!DECIMAL_PATTERN.test(amount.value.trim()) || Number(amount.value) < 0.01) ? '请输入大于 0 的金额，最多两位小数' : '')
const canSubmit = computed(() => preview.value && !fatal.value && !previewLoading.value && !submitting.value
  && preview.value.gunId === gunId.value && preview.value.couponId === selectedCouponId.value
  && Number(preview.value.orderAmount) === Number(amount.value))
const couponText = computed(() => {
  if (!selectedCouponId.value) return preview.value?.coupons?.length ? '不使用（可选择）' : '暂无可用'
  const coupon = preview.value?.coupons?.find(c => c.couponId === selectedCouponId.value)
  return coupon ? `${coupon.templateName} -¥${coupon.faceValue}` : '已选择一张'
})

function debouncedPreview() {
  preview.value = null
  previewSequence++
  previewLoading.value = false
  if (previewTimer) clearTimeout(previewTimer)
  previewTimer = setTimeout(doPreview, 400)
}
function onGunChange() {
  selectedCouponId.value = null
  preview.value = null
  doPreview()
}
function chooseCoupon(couponId) {
  if (submitting.value || fatal.value) return
  selectedCouponId.value = couponId
  showCoupons.value = false
  doPreview()
}

async function doPreview() {
  if (!live || fatal.value || attempt.value?.pending) return
  const sequence = ++previewSequence
  const currentGun = gunId.value
  const orderAmount = amount.value.trim()
  const couponId = selectedCouponId.value
  if (!currentGun || !DECIMAL_PATTERN.test(orderAmount) || !(Number(orderAmount) >= 0.01)) {
    preview.value = null
    previewLoading.value = false
    return
  }
  previewLoading.value = true
  try {
    const res = await previewOrder(currentGun, orderAmount, couponId, identity)
    if (!live || sequence !== previewSequence) return
    preview.value = { ...res.data, realPaymentAvailable: res.realPaymentAvailable === true }
  } catch (e) {
    if (sequence !== previewSequence) return
    preview.value = null
    const message = e.response?.data?.msg || e.message || ''
    if (couponId && /优惠券|未达门槛|折后金额/.test(message)) {
      selectedCouponId.value = null
      await doPreview()
    }
  } finally {
    if (sequence === previewSequence) previewLoading.value = false
  }
}

async function onSubmit() {
  if (!live || fatal.value || submitting.value || (!attempt.value?.pending && !canSubmit.value)) return
  submitting.value = true
  let submission
  try {
    identity.assertCurrent()
    submission = draft.begin({ stationCode: String(route.params.code), stationName: station.value.stationName || '', gunId: String(gunId.value), orderAmount: amount.value.trim(), couponId: selectedCouponId.value == null ? '' : String(selectedCouponId.value) })
    attempt.value = submission
    const { gunId: savedGun, orderAmount, couponId } = submission.fields
    const created = await createOrder(Number(savedGun), orderAmount, couponId ? Number(couponId) : null, submission.requestId, identity)
    if (!live) return
    identity.assertCurrent()
    if (!created.data?.orderNo) throw new Error('订单结果待确认')
    draft.complete()
    if (!created.data.rehearsal && created.realPaymentAvailable !== true) {
      showToast('订单已创建，线上支付暂未开放')
      router.replace('/order/' + encodeURIComponent(created.data.orderNo))
      return
    }
    let pay
    try { pay = await payOrder(created.data.orderNo, identity) }
    catch (error) {
      if (live && !fatal.value) router.replace(`/order/${created.data.orderNo}`)
      return
    }
    if (!live || fatal.value) return
    if (pay.data.payUrl) {
      window.location.href = pay.data.payUrl
      return
    }
    showToast(pay.data.rehearsal ? '演练已确认，请出示核销码' : '订单已创建，请前往订单页完成支付')
    router.replace(`/order/${created.data.orderNo}`)
  } catch (e) {
    if (live) {
      try { attempt.value = submission ? draft.failed(submission, e) : draft?.read() }
      catch { fatal.value = '无法保存下单结果，请先到我的订单核查' }
      if (!submission) fatal.value = e.message || '无法保留下单记录，未提交订单'
    }
  } finally {
    submitting.value = false
  }
}

async function loadStation() {
  if (!live || fatal.value) { loading.value = false; return }
  const sequence = ++stationSequence
  loading.value = true; error.value = ''; station.value = {}; gunId.value = null; amount.value = ''; preview.value = null; selectedCouponId.value = null
  previewSequence++
  if (previewTimer) clearTimeout(previewTimer)
  try {
    const res = await stationEntry(route.params.code, identity)
    if (!live || sequence !== stationSequence) return
    station.value = res.data
    const first = (res.data.guns || []).find(g => g.unitPrice)
    if (first) gunId.value = first.gunId
  } catch (e) {
    if (live && sequence === stationSequence) error.value = '站点加载失败，请重试或重新扫描站点码'
  } finally {
    if (live && sequence === stationSequence) loading.value = false
  }
}
onMounted(() => { window.addEventListener('storage', storageChanged); loadStation() })
watch(() => route.params.code, loadStation)

onUnmounted(() => {
  live = false; stationSequence++
  window.removeEventListener('storage', storageChanged)
  previewSequence++
  if (previewTimer) clearTimeout(previewTimer)
})
</script>

<style scoped>
.pending-order { margin: 16px; padding: 18px; border-radius: 14px; background: var(--surface); border: 1px solid var(--line); }
.pending-order h2 { font-size: 17px; margin: 0 0 8px; }
.pending-order p { color: var(--muted); font-size: 12px; line-height: 1.7; }
.pending-order dl { margin: 14px 0; }
.pending-order dl div { display: flex; justify-content: space-between; gap: 12px; padding: 5px 0; font-size: 13px; }
.pending-order dt { color: var(--muted); flex-shrink: 0; }
.pending-order dd { margin: 0; overflow-wrap: anywhere; text-align: right; }
.pending-order .van-button + .van-button { margin-top: 10px; }
.station-hint { margin: 14px 20px 4px; font-size: 12px; line-height: 1.6; color: var(--muted); }
.station-state { padding: 40px 16px; text-align: center; }
.coupon-sheet { max-height: 75dvh; overflow-y: auto; }
.guns { padding: 10px; gap: 8px; }
.guns :deep(.van-radio) { padding: 10px 8px; border-radius: 10px; }
.amount-card :deep(.van-cell) { padding: 14px; }
.preview :deep(.van-cell) { padding: 10px 14px; font-size: 13px; }
.amount-input :deep(.van-field__control) {
  font-size: 20px;
  font-weight: 700;
  color: var(--ink);
}
.unit-badge {
  display: inline-flex;
  align-items: center;
  padding: 2px 8px;
  border-radius: 6px;
  background: var(--brand-soft);
  color: var(--brand-deep);
  font-size: 12px;
  font-weight: 700;
}
.preview { margin-top: 6px; }
.preview-loading { padding: 18px; text-align: center; }
.pay-total-cell { background: #fbfdff; }
:deep(.van-cell__value.volume-value) { color: var(--brand-deep); font-weight: 700; }
:deep(.van-cell__value.discount-value) { color: var(--gas-cng); font-weight: 700; }
:deep(.van-cell__value.amount) { font-size: 24px; font-weight: 800; letter-spacing: -0.03em; }
</style>
