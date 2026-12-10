<template>
  <div class="app-page">
    <van-nav-bar title="订单详情" left-arrow @click-left="$router.back()" />
    <van-notice-bar v-if="fatal" :text="fatal" wrapable />
    <div v-if="!order && orderLoading && !fatal" class="order-load-state" role="status"><van-loading>正在加载订单…</van-loading></div>
    <van-empty v-else-if="!order && orderError && !fatal" description="订单加载失败，请重试">
      <van-button type="primary" size="small" @click="loadOrder">重新加载</van-button>
    </van-empty>
    <template v-if="order">
      <section class="order-hero" :class="'hero-' + order.status">
        <div class="order-hero__top">
          <h1>{{ orderHeadline }}</h1>
          <div class="amount-summary">
            <span>{{ order.rehearsal ? '演练收款' : '应付 / 实付金额' }}</span>
            <strong class="amount"><small>¥</small>{{ order.payAmount }}</strong>
          </div>
        </div>
        <p v-if="order.rehearsal" class="order-hero__station">演练订单 · 无收款，无实际加气</p>
        <p class="order-hero__station"><span>{{ order.stationName }}</span><span class="order-hero__gun">{{ order.gasType }} · {{ order.gunNo }}号枪</span></p>
      </section>

      <van-notice-bar v-if="order.status === 'WAIT_CONFIRM'" type="warning"
                      :text="order.rehearsal ? '请核对本次演练的站点及枪号' : '加气员已为您代下单，请核对站点、枪号和金额。'" />

      <!-- 待使用：核销码 -->
      <div v-if="canShowCode" class="token-card">
        <div class="token-card__header">
          <div class="token-header-left">
            <AppIcon name="shield" :size="18" />
            <span class="token-title">核销码</span>
          </div>
          <span class="token-instruction">请向加气员出示</span>
        </div>
        <div class="token-card__body">
          <DynamicQr :value="token?.token" :expires-at="token?.expireAtMillis" label="订单核销动态二维码" />
          <div class="token-actions">
            <span v-if="tokenLoading" class="token-load-state" role="status">正在获取核销码…</span>
            <span v-else-if="!token" class="token-load-state">核销码暂不可用，请刷新</span>
            <div v-else class="token-countdown">
              <AppIcon name="clock" :size="14" />
              <van-count-down :key="countdownKey" :time="countdownMs" format="ss 秒后刷新" @finish="onCountdownFinish" />
            </div>
            <van-button class="token-refresh" size="small" round plain type="primary" icon="replay" aria-label="刷新核销码"
                        :loading="tokenLoading" :disabled="tokenLoading || !!fatal" @click="refreshToken(true)">刷新核销码</van-button>
          </div>
        </div>
      </div>

      <details :key="'details-' + order.orderNo" class="order-details disclosure-card">
        <summary class="disclosure-heading">
          <span class="detail-heading-title"><span class="disclosure-title">订单明细</span><span class="detail-status" :aria-label="`订单状态：${statusText(order.status)}`">{{ statusText(order.status) }}</span></span>
          <span class="disclosure-action"><span class="disclosure-expand">查看</span><span class="disclosure-close">收起</span><van-icon name="arrow-down" /></span>
        </summary>
        <div class="order-detail-content">
          <dl class="detail-group">
            <div class="detail-row">
              <dt>订单号</dt><dd class="detail-order-no">{{ order.orderNo }}</dd>
            </div>
            <div class="detail-row detail-row--station">
              <dt>站点</dt>
              <dd class="detail-station-content">
                <span class="detail-station-name">{{ order.stationName }}</span>
                <span class="detail-station-meta">{{ order.gasType }} · {{ order.gunNo }}号枪</span>
              </dd>
            </div>
          </dl>
          <dl class="detail-amounts">
            <div><dt>原价金额</dt><dd>¥{{ order.orderAmount }}</dd></div>
            <div><dt>优惠金额</dt><dd>{{ Number(order.discountAmount) > 0 ? '-¥' : '¥' }}{{ order.discountAmount || 0 }}</dd></div>
            <div><dt>应付/实付</dt><dd class="detail-paid-amount">¥{{ order.payAmount }}</dd></div>
          </dl>
          <div v-if="order.estVolume" class="detail-volume">
            <dl class="detail-group"><div class="detail-row"><dt>预计气量</dt><dd class="detail-volume-value"><span class="detail-volume-hint">以实际量为准</span><span>{{ order.estVolume }} {{ order.gasType === 'CNG' ? 'm³' : 'kg' }}</span></dd></div></dl>
          </div>
          <dl v-if="order.paidAt || (order.expireAt && order.status === 'WAIT_PAY') || order.closeReason || order.exceptionNote" class="detail-group detail-extra">
            <div v-if="order.paidAt" class="detail-row"><dt>支付时间</dt><dd>{{ order.paidAt }}</dd></div>
            <div v-if="order.expireAt && order.status === 'WAIT_PAY'" class="detail-row"><dt>支付截止</dt><dd>{{ order.expireAt }}</dd></div>
            <div v-if="order.closeReason" class="detail-row detail-row--note"><dt>关闭原因</dt><dd>{{ order.closeReason }}</dd></div>
            <div v-if="order.exceptionNote" class="detail-row detail-row--note"><dt>异常说明</dt><dd>{{ order.exceptionNote }}</dd></div>
          </dl>
        </div>
      </details>

      <div class="pad" v-if="order.status === 'WAIT_CONFIRM'">
        <van-button round block type="primary" :disabled="!!fatal" :loading="paying" @click="onConfirm">{{ order.rehearsal ? '确认演练订单' : (order.realPaymentAvailable ? '确认订单并去支付' : '确认订单') }}</van-button>
        <van-button round block plain type="danger" :disabled="paying || !!fatal" @click="onReject">拒绝代下单</van-button>
      </div>
      <div class="pad" v-if="order.status === 'WAIT_PAY'">
        <p v-if="!order.rehearsal && !order.realPaymentAvailable" role="status">线上支付暂未开放，订单到期后自动关闭。<van-button size="small" plain @click="loadOrder()">刷新状态</van-button></p>
        <van-button v-else round block type="primary" :disabled="!!fatal" :loading="paying" @click="onPay">{{ order.rehearsal ? '演练确认（不扣款）' : '继续支付' }}</van-button>
      </div>
      <details v-if="['PAID', 'REFUNDING', 'REFUNDED'].includes(order.status)"
               :key="'refund-' + order.orderNo" class="refund-panel disclosure-card">
        <summary class="disclosure-heading">
          <span class="disclosure-copy">
            <span class="disclosure-title">退款</span>
            <span v-if="refundSummary" class="disclosure-status" :class="{ 'disclosure-status--attention': refundBlocked || !!refundError || !!refundActionError }" aria-live="polite">{{ refundSummary }}</span>
          </span>
          <span class="disclosure-action"><span class="disclosure-expand">展开</span><span class="disclosure-close">收起</span><van-icon name="arrow-down" /></span>
        </summary>
      <van-cell-group :border="false">
        <van-notice-bar v-if="refundMessage" wrapable :text="refundMessage" />
        <van-cell v-if="showRefundProgress" title="退款状态" class="refund-progress" center>
          <template #value>
            <div class="refund-progress__value">
              <span class="refund-progress__text" aria-live="polite">{{ refundProgressText }}</span>
              <van-button class="refund-refresh" size="mini" plain type="primary" icon="replay" aria-label="刷新退款状态"
                          :loading="refundChecking" :disabled="refundBusy || refundChecking || !!fatal" @click="refreshRefund">刷新</van-button>
            </div>
          </template>
        </van-cell>
        <van-cell class="refund-amount" title="退款金额" :value="`¥${order.payAmount}`" />
        <van-field v-if="order.status === 'PAID'" class="refund-reason" v-model="refundReason" type="textarea" rows="1" :autosize="{ minHeight: 24, maxHeight: 96 }" label="退款原因" placeholder="请输入退款原因" maxlength="255" :readonly="!!refundState?.attempt && !canNewRefund" :disabled="refundBusy" />
        <div v-if="order.status === 'PAID' || (order.status === 'REFUNDING' && refundState?.attempt)" class="refund-actions">
          <van-button class="refund-submit" round block type="danger" :loading="refundBusy" :disabled="!refundWriteSupported || refundBusy || refundChecking || !!fatal || !!refundError || !refundReason.trim() || refundState?.summary.latest?.reviewRequired || (!refundState?.attempt && !refundState?.summary.canApply)" @click="onRefund">{{ canNewRefund ? '再次申请退款' : refundState?.attempt ? '按原请求重试 / 查询' : '申请退款' }}</van-button>
        </div>
      </van-cell-group>
      </details>

      <van-cell-group v-if="order.status === 'WAIT_CONFIRM' && !order.rehearsal" inset title="优惠券">
        <van-cell title="每单最多一张" :value="couponText" :is-link="coupons.length > 0" @click="showCoupons = coupons.length > 0" />
        <div class="coupon-tip">确认时由服务端重新校验并计算优惠，确认后不可换券</div>
      </van-cell-group>
      <van-popup v-model:show="showCoupons" position="bottom" round class="coupon-sheet" safe-area-inset-bottom>
        <van-nav-bar title="选择优惠券" right-text="关闭" @click-right="showCoupons = false" />
        <van-cell-group>
          <van-cell title="不使用优惠券" @click="selectedCouponId = null; showCoupons = false">
            <template #right-icon><van-icon v-if="!selectedCouponId" name="success" color="#1b6ef3" /></template>
          </van-cell>
          <van-cell v-for="coupon in coupons" :key="coupon.couponId"
                    :title="`${coupon.templateName} ¥${coupon.faceValue}`"
                    :label="`${Number(coupon.thresholdAmount) > 0 ? `满${coupon.thresholdAmount}元 · ` : ''}${coupon.expireAt}到期`"
                    @click="selectedCouponId = coupon.couponId; showCoupons = false">
            <template #right-icon><van-icon v-if="selectedCouponId === coupon.couponId" name="success" color="#1b6ef3" /></template>
          </van-cell>
        </van-cell-group>
      </van-popup>
    </template>
  </div>
</template>

<script setup>
import { orderStatusText } from '../utils/order-status'
function statusText(status) {
  return status === 'WAIT_CONFIRM' ? '待司机确认' : orderStatusText(status)
}
import DynamicQr from '../components/DynamicQr.vue'
import AppIcon from '../components/AppIcon.vue'
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { createStationIdentity } from '../utils/station-identity'
import { createRefundFlow } from '../utils/refund-flow'
import { useRoute } from 'vue-router'
import { orderDetail, payOrder, redeemToken, confirmProxyOrder, rejectProxyOrder, availableCoupons, refundStatus, applyRefund } from '../api/h5'
import { confirmDialog } from '../api/request'
import { closeDialog } from 'vant'

const route = useRoute()
const order = ref(null)
const orderLoading = ref(false)
const orderError = ref(false)
const token = ref(null)
const coupons = ref([])
const selectedCouponId = ref(null)
const showCoupons = ref(false)
const remainSeconds = ref(0)
const countdownKey = ref(0)
const paying = ref(false)
const tokenLoading = ref(false)
const fatal = ref('')
const refundState = ref(null)
const refundReason = ref('')
const refundBlocked = ref(true)
const canShowCode = computed(() => order.value?.rehearsal
  ? order.value.status === 'DRILL_READY'
  : order.value?.status === 'PAID' && !refundBlocked.value)
const refundBusy = ref(false)
const refundChecking = ref(false)
const refundError = ref('')
const refundActionError = ref('')
const refundWriteSupported = !!navigator.locks?.request
let refundFlow = null
let refundTimer = null
let refundSequence = 0
let pollTimer = null
let orderRequestSequence = 0
let tokenRequestSequence = 0
let couponRequestSequence = 0
let paymentSequence = 0
let unmounted = false
let identity
try {
  identity = createStationIdentity(localStorage, error => {
    fatal.value = error.message
    if (refundBusy.value || paying.value) closeDialog()
    paymentSequence++; paying.value = false
    token.value = null
    order.value = null
    remainSeconds.value = 0
    orderRequestSequence++; tokenRequestSequence++; couponRequestSequence++
    if (pollTimer) clearTimeout(pollTimer)
    if (refundTimer) clearTimeout(refundTimer)
    cancelRefundInspection(); refundFlow = null; refundState.value = null; refundBlocked.value = true
  })
} catch { fatal.value = '登录身份不可用，请重新授权' }
const storageChanged = event => {
  identity?.storageChanged(event)
  if (event.key?.startsWith('gas:m4:refund-attempt:') && !fatal.value) {
    blockRefundCode()
    loadOrder().catch(() => {})
  }
}
watch(() => route.params.orderNo, () => {
  if (refundBusy.value || paying.value) closeDialog()
  paymentSequence++; paying.value = false
  orderRequestSequence++; tokenRequestSequence++; couponRequestSequence++
  tokenLoading.value = false
  token.value = null
  order.value = null
  cancelRefundInspection(); refundFlow = null; refundState.value = null; refundBlocked.value = true
  refundReason.value = ''; refundError.value = ''; refundActionError.value = ''; refundBusy.value = false; refundChecking.value = false
  if (refundTimer) clearTimeout(refundTimer)
  refundTimer = null
  if (pollTimer) clearTimeout(pollTimer)
  loadOrder().catch(() => {})
})

const countdownMs = computed(() => remainSeconds.value * 1000)
const couponText = computed(() => {
  if (!selectedCouponId.value) return coupons.value.length ? '不使用（可选择）' : '暂无可用'
  const coupon = coupons.value.find(c => c.couponId === selectedCouponId.value)
  return coupon ? `${coupon.templateName} -¥${coupon.faceValue}` : '已选择一张'
})


async function loadOrder() {
  if (fatal.value || unmounted) return
  const sequence = ++orderRequestSequence
  orderLoading.value = true
  orderError.value = false
  cancelRefundInspection()
  const orderNo = String(route.params.orderNo)
  if (['PAID', 'REFUNDING', 'REFUNDED'].includes(order.value?.status)) blockRefundCode()
  let res
  try { res = await orderDetail(orderNo, identity) }
  catch {
    // Failures own the same generation as successes. Never let an obsolete caller mutate UI.
    if (!unmounted && !fatal.value && sequence === orderRequestSequence) {
      orderError.value = true
      blockRefundCode(); refundError.value = '状态查询暂不可用，暂不展示核销码'
    }
    return
  } finally {
    if (!unmounted && sequence === orderRequestSequence) orderLoading.value = false
  }
  if (unmounted || sequence !== orderRequestSequence) return
  order.value = { ...res.data, realPaymentAvailable: res.realPaymentAvailable === true }
  if (['PAID', 'REFUNDING', 'REFUNDED'].includes(order.value.status)) await inspectRefund(sequence)
  if (unmounted || sequence !== orderRequestSequence || !order.value) return
  if (canShowCode.value) {
    await refreshToken()
  } else {
    tokenRequestSequence++
    token.value = null
    remainSeconds.value = 0
    countdownKey.value++
  }
  if (unmounted || sequence !== orderRequestSequence || !order.value) return
  if (order.value.status === 'WAIT_CONFIRM' && !order.value.rehearsal) {
    await loadAvailableCoupons()
  } else {
    couponRequestSequence++
    coupons.value = []
    selectedCouponId.value = null
  }
  queueRefundPoll()
}

async function loadAvailableCoupons() {
  const sequence = ++couponRequestSequence
  const orderNo = String(route.params.orderNo)
  try {
    const res = await availableCoupons(orderNo, identity)
    if (unmounted || sequence !== couponRequestSequence || order.value?.status !== 'WAIT_CONFIRM') return
    coupons.value = res.data || []
    if (!coupons.value.some(c => c.couponId === selectedCouponId.value)) selectedCouponId.value = null
  } catch (e) {
    if (sequence === couponRequestSequence) {
      coupons.value = []
      selectedCouponId.value = null
    }
  }
}

async function refreshToken(force = false) {
  if (!canShowCode.value || tokenLoading.value || fatal.value) return
  tokenLoading.value = true
  token.value = null // Automatic refresh also revokes the previous code at the server.
  const sequence = ++tokenRequestSequence
  const orderNo = String(route.params.orderNo)
  try {
    const res = await redeemToken(orderNo, force, identity)
    if (unmounted || sequence !== tokenRequestSequence || !canShowCode.value) return
    token.value = res.data
    remainSeconds.value = Math.min(30, res.data.refreshAfterSeconds ?? res.data.remainSeconds)
    countdownKey.value++
  } catch (e) {
    if (sequence !== tokenRequestSequence || unmounted) return
    token.value = null
    remainSeconds.value = 0
    countdownKey.value++
  } finally {
    if (!unmounted && sequence === tokenRequestSequence) tokenLoading.value = false
  }
}

function cancelRefundInspection() {
  refundSequence++
  refundChecking.value = false // Release loading ownership even if the replacement GET fails.
}
function blockRefundCode() {
  refundBlocked.value = true
  tokenRequestSequence++; tokenLoading.value = false; token.value = null; remainSeconds.value = 0
}
function getRefundFlow() {
  if (!refundFlow) {
    const owner = { memberId: order.value.memberId, orderNo: order.value.orderNo }
    const candidate = createRefundFlow({ storage: localStorage, locks: navigator.locks, identity, context: owner,
      assertPage() {
        if (unmounted || fatal.value || refundFlow !== candidate || String(route.params.orderNo) !== owner.orderNo || String(order.value?.memberId) !== String(owner.memberId)) throw new Error('订单页面已变化，原退款请求已保留')
      },
      query: async (...args) => (await refundStatus(...args)).data,
      apply: async (...args) => (await applyRefund(...args)).data
    })
    refundFlow = candidate
  }
  return refundFlow
}
const canNewRefund = computed(() => {
  const s = refundState.value?.summary
  return !!refundState.value?.attempt && s?.orderStatus === 'PAID' && s.canApply === true &&
    s.requested?.status === 'FAILED' && s.requested.reviewRequired === false &&
    s.latest?.refundNo === s.requested.refundNo && s.latest.status === 'FAILED' && s.latest.reviewRequired === false
})
const orderHeadline = computed(() => order.value?.status === 'PAID' && refundBlocked.value
  ? (refundState.value?.attempt ? '退款结果待确认' : '状态待确认') : statusText(order.value?.status))
const refundStatusText = computed(() => ({ PROCESSING: '处理中（尚未确认到账）', SUCCESS: '退款成功', FAILED: '本次退款未成功' }[refundState.value?.summary.latest?.status] || '待确认'))
const showRefundProgress = computed(() => !!(refundState.value?.summary.latest || refundState.value?.attempt ||
  refundError.value || refundActionError.value || ['REFUNDING', 'REFUNDED'].includes(order.value?.status)))
const refundProgressText = computed(() => {
  if (refundChecking.value) return '查询中'
  if (refundError.value) return '查询失败'
  if (refundState.value?.summary.latest) return refundStatusText.value
  return '结果待确认'
})
const refundMessage = computed(() => {
  if (refundError.value) return refundError.value
  if (refundChecking.value) return '正在核对退款状态，暂不展示核销码'
  if (refundState.value?.summary.latest?.reviewRequired) return '退款结果需核查，暂不能核销或重新申请，请联系站点'
  if (order.value?.status === 'REFUNDED') return '退款已成功；仍有效的优惠券退回原账户，过期券不延期、不补发'
  if (refundActionError.value) return refundActionError.value + (refundBlocked.value ? '；暂不展示核销码' : '')
  if (order.value?.status === 'REFUNDING') return '退款处理中，请勿核销；受理或超时不代表资金已退'
  if (canNewRefund.value) return '原请求已确认未退款。可重新申请；继续加气须使用重新获取的核销码'
  if (refundState.value?.attempt && refundBlocked.value) return '原提交结果尚未确认，只能按原请求重试；暂不展示核销码'
  if (!refundWriteSupported) return '当前浏览器仅支持查询退款状态；申请退款请更新浏览器或联系站点'
  return ''
})
const refundSummary = computed(() => {
  if (refundError.value) return '退款状态待确认 · 暂不可核销'
  if (refundChecking.value) return '正在核对退款状态'
  if (refundState.value?.summary.latest?.reviewRequired) return '退款结果需核查 · 暂不可核销'
  if (order.value?.status === 'REFUNDED') return '已退款'
  if (order.value?.status === 'REFUNDING') return '退款处理中 · 暂不可核销'
  if (refundBlocked.value) return '退款结果待确认 · 暂不可核销'
  if (refundActionError.value) return '退款操作异常 · 点击查看'
  if (refundState.value?.summary.latest) return refundStatusText.value
  return ''
})
async function inspectRefund(orderSequence) {
  const sequence = ++refundSequence
  refundChecking.value = true
  blockRefundCode()
  try {
    const state = await getRefundFlow().inspect()
    if (sequence !== refundSequence || orderSequence !== orderRequestSequence || unmounted) return
    const previousKey = refundState.value?.attempt?.requestKey
    refundState.value = state
    if (state.attempt && (previousKey !== state.attempt.requestKey || !canNewRefund.value)) refundReason.value = state.attempt.reason
    if (state.summary.requested) refundActionError.value = ''
    refundError.value = ''
    order.value = { ...order.value, status: state.summary.orderStatus }
    const restored = state.summary.requested?.status === 'FAILED' && state.summary.requested.orderStatus === 'PAID' && state.summary.requested.reviewRequired === false
    refundBlocked.value = !(state.summary.orderStatus === 'PAID' && state.summary.canApply === true &&
      !state.summary.latest?.reviewRequired && (!state.attempt || restored))
  } catch (error) {
    if (sequence === refundSequence && orderSequence === orderRequestSequence && !unmounted) {
      blockRefundCode(); refundError.value = error.message || '退款状态未知，请保留原请求并刷新查询'
    }
  } finally {
    if (sequence === refundSequence && !unmounted) refundChecking.value = false
  }
}
async function refreshRefund() {
  await loadOrder() // loadOrder owns generation-bound failure handling.
}
async function onRefund() {
  if (!refundWriteSupported || refundBusy.value || refundChecking.value || fatal.value || refundError.value) return
  refundActionError.value = ''
  const flow = getRefundFlow()
  const reason = refundReason.value
  const newAfterFailure = canNewRefund.value
  refundBusy.value = true
  try {
    if (!await confirmDialog(`${newAfterFailure ? '重新申请' : '申请/重试'}原路全额退款 ¥${order.value.payAmount}？成功后有效券退回，过期券不延期。`)) return
    if (flow !== refundFlow || unmounted) return
    identity.assertCurrent()
    orderRequestSequence++; cancelRefundInspection(); blockRefundCode()
    await flow.submit(reason, { newAfterFailure })
  } catch (error) {
    if (flow === refundFlow && !unmounted) {
      blockRefundCode()
      refundActionError.value = /[\u4e00-\u9fff]/.test(error.message || '') ? error.message : '未能确认提交结果，请刷新查询；不要清理本地记录或更换请求标识'
    }
  } finally {
    if (flow === refundFlow && !unmounted) {
      refundBusy.value = false
      await refreshRefund()
      queueRefundPoll()
    }
  }
}
function queueRefundPoll() {
  if (unmounted || fatal.value || refundTimer || !(order.value?.status === 'REFUNDING' ||
      (order.value?.status === 'PAID' && refundState.value?.attempt && refundBlocked.value))) return
  refundTimer = setTimeout(async () => {
    refundTimer = null
    try { if (!refundBusy.value) await loadOrder() } catch { /* Do not mutate from an unowned outer catch. */ }
    finally { queueRefundPoll() }
  }, 5000)
}

function onCountdownFinish() {
  if (remainSeconds.value > 0) refreshToken()
}

async function onConfirm() {
  if (unmounted || fatal.value || paying.value || order.value?.status !== 'WAIT_CONFIRM') return
  const operation = beginPayment()
  const couponId = selectedCouponId.value
  try {
    let confirmed
    try { confirmed = await confirmProxyOrder(operation.orderNo, couponId, identity) }
    catch (error) {
      await loadOrder().catch(() => {})
      throw error
    }
    if (!operation.current()) return
    order.value = { ...confirmed.data, realPaymentAvailable: confirmed.realPaymentAvailable === true }
    coupons.value = []
    selectedCouponId.value = null
    if (!order.value.rehearsal && !order.value.realPaymentAvailable) return
    if (!await confirmDialog(order.value.rehearsal ? '确认本次演练？收款为零。' : `原价 ¥${order.value.orderAmount}，优惠 ¥${order.value.discountAmount}，确认支付 ¥${order.value.payAmount}？`)) {
      if (operation.current()) await loadOrder()
      return
    }
    if (!operation.current()) return
    let res
    try { res = await payOrder(operation.orderNo, identity) }
    catch (error) {
      await loadOrder().catch(() => {})
      throw error
    }
    if (!operation.current()) return
    if (res.data.payUrl) {
      window.location.href = res.data.payUrl
      return
    }
    await loadOrder()
  } catch { /* API errors are presented by the request interceptor. */ }
  finally { operation.finish() }
}

async function onReject() {
  if (unmounted || fatal.value || paying.value || order.value?.status !== 'WAIT_CONFIRM') return
  const operation = beginPayment()
  try {
    if (!await confirmDialog('确认拒绝这笔代下单？订单将关闭且不会扣款。') || !operation.current()) return
    try { await rejectProxyOrder(operation.orderNo, identity) }
    finally { if (operation.current()) await loadOrder().catch(() => {}) }
  } catch { /* API errors are presented by the request interceptor. */ }
  finally { operation.finish() }
}

async function onPay() {
  if (unmounted || fatal.value || paying.value || order.value?.status !== 'WAIT_PAY' || (!order.value.rehearsal && !order.value.realPaymentAvailable)) return
  const operation = beginPayment()
  try {
    const res = await payOrder(operation.orderNo, identity)
    if (!operation.current()) return
    if (res.data.payUrl) {
      window.location.href = res.data.payUrl
      return
    }
    await loadOrder()
  } catch { /* API errors are presented by the request interceptor. */ }
  finally { operation.finish() }
}

function beginPayment() {
  const sequence = ++paymentSequence
  const orderNo = String(route.params.orderNo)
  paying.value = true
  return {
    orderNo,
    current() {
      if (unmounted || fatal.value || sequence !== paymentSequence || String(route.params.orderNo) !== orderNo) return false
      identity.assertCurrent()
      return true
    },
    finish() { if (!unmounted && sequence === paymentSequence) paying.value = false }
  }
}

async function pollWaitPay() {
  if (unmounted || order.value?.status !== 'WAIT_PAY' || (!order.value.rehearsal && !order.value.realPaymentAvailable)) return
  try { await loadOrder() } catch (e) { /* 保留当前页面，下轮继续 */ }
  if (!unmounted && order.value?.status === 'WAIT_PAY') pollTimer = setTimeout(pollWaitPay, 3000)
}

onMounted(async () => {
  window.addEventListener('storage', storageChanged)
  await loadOrder()
  // 待支付订单：支付完成跳回后串行轮询，避免请求重叠
  if (order.value?.status === 'WAIT_PAY' && (order.value.rehearsal || order.value.realPaymentAvailable)) pollTimer = setTimeout(pollWaitPay, 3000)
})

onUnmounted(() => {
  if (refundBusy.value || paying.value) closeDialog()
  paymentSequence++
  window.removeEventListener('storage', storageChanged)
  unmounted = true
  orderRequestSequence++
  tokenRequestSequence++
  couponRequestSequence++
  if (pollTimer) clearTimeout(pollTimer)
  if (refundTimer) clearTimeout(refundTimer)
  cancelRefundInspection(); refundFlow = null
})
</script>

<style scoped>
.order-load-state { padding: 40px 16px; text-align: center; }
.coupon-sheet { max-height: 75dvh; overflow-y: auto; }
.order-hero {
  position: relative;
  overflow: hidden;
  margin: 12px 16px;
  padding: 14px 16px 12px;
  border-radius: 18px;
  color: #ffffff;
  background: linear-gradient(135deg, #0d326d 0%, #1a62db 100%);
  box-shadow: 0 12px 28px rgba(17, 74, 184, 0.24);
}
.hero-PAID {
  background: linear-gradient(135deg, #06392f 0%, #0d7a62 100%);
  box-shadow: 0 12px 28px rgba(9, 92, 74, 0.24);
}
.hero-WAIT_PAY, .hero-WAIT_CONFIRM {
  background: linear-gradient(135deg, #8c4807 0%, #cf7412 100%);
  box-shadow: 0 12px 28px rgba(169, 95, 8, 0.24);
}
.hero-REFUNDING, .hero-REFUNDED {
  background: linear-gradient(135deg, #322473 0%, #5c46d8 100%);
  box-shadow: 0 12px 28px rgba(77, 58, 209, 0.24);
}
.hero-CLOSED {
  background: linear-gradient(135deg, #2e3b4e 0%, #4b5d75 100%);
  box-shadow: 0 10px 24px rgba(46, 59, 78, 0.22);
}
.order-hero__top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}
.order-hero h1 {
  min-width: 0;
  font-size: 20px;
  font-weight: 700;
  margin: 0;
  line-height: 1.4;
  overflow-wrap: anywhere;
  letter-spacing: -0.02em;
}
.order-hero__station {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  gap: 4px 10px;
  margin: 10px 0 0;
  padding-top: 9px;
  border-top: 1px solid rgba(255, 255, 255, 0.15);
  font-size: 12px;
  line-height: 1.5;
  overflow-wrap: anywhere;
  color: rgba(255, 255, 255, 0.82);
}
.order-hero__station > span { min-width: 0; }
.order-hero__gun { white-space: nowrap; }
.amount-summary {
  min-width: 0;
  max-width: 62%;
  text-align: right;
}
.amount-summary > span {
  font-size: 11px;
  color: rgba(255, 255, 255, 0.8);
}
.amount-summary > strong {
  display: block;
  color: #ffffff;
  font-size: 30px;
  font-weight: 800;
  letter-spacing: -0.03em;
  margin: 2px 0 0;
  line-height: 1.1;
  overflow-wrap: anywhere;
}
.amount-summary small { font-size: 16px; margin-right: 3px; font-weight: 700; }

.token-header-left {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
  color: #0b705a;
}
.token-card__header { padding: 12px 16px 6px; background: none; color: var(--ink); }
.token-title { color: var(--ink); font-size: 14px; }
.token-instruction { color: var(--muted); font-size: 12px; }
.token-card__body { padding: 0 16px 12px; }
.token-card :deep(.dynamic-qr) { margin: 6px auto 8px; }
.token-actions {
  display: flex;
  justify-content: center;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
  margin-top: 8px;
}
.token-actions .token-countdown { margin: 0; }
.token-refresh { min-height: 36px; }
.token-load-state { font-size: 12px; color: var(--muted); }
.order-details > .disclosure-heading { min-height: 48px; padding: 12px 16px; }
.detail-heading-title { display: flex; align-items: center; gap: 8px; min-width: 0; flex-wrap: wrap; }
.order-detail-content { padding: 6px 16px 8px; }
.order-detail-content dl, .order-detail-content dd { margin: 0; }
.detail-row { display: grid; grid-template-columns: 56px minmax(0, 1fr); gap: 10px; align-items: center; padding: 5px 0; font-size: 13px; line-height: 1.6; }
.detail-row dt, .detail-amounts dt { color: var(--muted); font-weight: 400; }
.detail-row dd { min-width: 0; text-align: right; color: var(--ink-2); overflow-wrap: anywhere; font-variant-numeric: tabular-nums; }
.detail-order-no { user-select: all; }
.detail-status { display: inline-block; padding: 2px 9px; border-radius: 6px; background: #f1f5fb; font-size: 12px; font-weight: 600; }
.detail-row--station, .detail-row--note { align-items: start; }
.detail-station-content { display: flex; align-items: baseline; justify-content: flex-end; flex-wrap: wrap; gap: 2px 8px; }
.detail-station-name { min-width: 0; font-weight: 500; }
.detail-station-meta { color: var(--muted); font-size: 11px; white-space: nowrap; }
.order-detail-content .detail-amounts { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 8px; margin: 6px 0; padding: 8px; border-radius: 8px; background: #f7f9fc; text-align: center; }
.detail-amounts dt { margin-bottom: 2px; font-size: 12px; line-height: 1.5; }
.detail-amounts dd { font-size: 15px; font-weight: 600; line-height: 1.5; color: var(--ink-2); overflow-wrap: anywhere; font-variant-numeric: tabular-nums; }
.detail-amounts .detail-paid-amount { color: #dc4b12; }
.detail-volume-value { display: flex; align-items: baseline; justify-content: flex-end; flex-wrap: wrap; gap: 2px 8px; }
.detail-volume-hint { color: var(--muted); font-size: 11px; }
.detail-extra { padding-top: 3px; border-top: 1px solid var(--line, #edf1f5); }
.refund-panel > .disclosure-heading { min-height: 48px; padding: 12px 16px; gap: 10px; }
.refund-amount { padding: 6px 16px; font-size: 13px; }
.refund-reason { padding: 8px 16px; }
.refund-reason :deep(.van-field__label) { width: 64px; margin-right: 10px; font-size: 13px; }
.refund-reason :deep(.van-field__control) { font-size: 13px; }
.refund-progress :deep(.van-cell__title) { flex: 0 0 72px; }
.refund-progress__value { display: flex; align-items: center; gap: 10px; }
.refund-progress__text { flex: 1; min-width: 0; }
.refund-refresh { flex-shrink: 0; min-width: 60px; min-height: 32px; border-radius: 8px; }
.refund-actions { padding: 6px 16px 12px; }
.refund-submit { height: 36px; min-height: 36px; border-radius: 10px; font-size: 13px; }
.refund-submit.van-button--disabled {
  color: #8a94a4;
  background: #f0f2f5;
  border-color: #f0f2f5;
  box-shadow: none;
  opacity: 1;
}
.disclosure-card {
  margin: 12px 16px;
  overflow: hidden;
  border-radius: 16px;
  background: var(--surface, #fff);
  box-shadow: var(--shadow-sm);
}
.disclosure-heading {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  min-height: 58px;
  padding: 16px;
  list-style: none;
  cursor: pointer;
  -webkit-tap-highlight-color: transparent;
}
.disclosure-heading::-webkit-details-marker { display: none; }
.disclosure-heading:focus-visible { outline: 2px solid var(--brand, #1b6ef3); outline-offset: -3px; }
.disclosure-title { font-size: 15px; font-weight: 600; color: var(--ink); }
.disclosure-copy { display: flex; flex-direction: column; gap: 5px; min-width: 0; }
.disclosure-status { font-size: 12px; line-height: 1.6; color: var(--ink-2); overflow-wrap: anywhere; }
.disclosure-status--attention { color: #a04b08; }
.disclosure-action { display: flex; align-items: center; gap: 6px; flex-shrink: 0; color: var(--ink-2); font-size: 12px; }
.disclosure-close, details[open] > summary .disclosure-expand { display: none; }
details[open] > summary .disclosure-close { display: inline; }
details[open] > summary .van-icon { transform: rotate(180deg); }
details[open] > .disclosure-heading { border-bottom: 1px solid var(--line, #edf1f5); }
</style>
