<template>
  <div class="app-page">
    <van-nav-bar title="我的优惠券" left-arrow @click-left="$router.back()" />
    <van-tabs v-model:active="active" class="coupon-tabs" @change="load">
      <van-tab title="未使用" />
      <van-tab title="已使用" />
      <van-tab title="已过期" />
    </van-tabs>
    <van-list :loading="loading" :finished="true">
      <van-cell-group v-for="coupon in coupons" :key="coupon.couponId" inset class="coupon-card" :class="{ 'coupon-card--inactive': active !== 0 }">
        <div class="coupon-heading">
          <div class="coupon-value">
            <div class="coupon-amount"><small>¥</small>{{ coupon.faceValue }}</div>
            <span>{{ Number(coupon.thresholdAmount) > 0 ? `满${coupon.thresholdAmount}元可用` : '无门槛' }}</span>
          </div>
          <div class="coupon-copy">
            <h2>{{ coupon.templateName }}</h2>
            <p v-if="coupon.buyerName">限 {{ coupon.buyerName }} 使用</p>
          </div>
        </div>
        <div class="coupon-validity"><AppIcon name="clock" :size="13" /><span>有效期至 {{ coupon.expireAt }}</span></div>
        <van-cell v-if="coupon.orderNo" title="使用订单" :value="coupon.orderNo" is-link @click="$router.push(`/order/${coupon.orderNo}`)" />
        <van-cell v-if="coupon.usedAt" title="锁券/使用时间" :value="coupon.usedAt" />
      </van-cell-group>
    </van-list>
    <van-empty v-if="loaded && !loading && !loadError && coupons.length === 0" class="coupon-empty" description="暂无此类优惠券">
      <template #image><AppIcon name="ticket" :size="34" /></template>
    </van-empty>
    <van-empty v-if="loadError && !loading" class="coupon-empty" description="优惠券加载失败">
      <van-button round type="primary" size="small" @click="load">重新加载</van-button>
    </van-empty>
    <div v-if="active === 0 && coupons.length" class="coupon-tip">每单限用一张，下单时选择符合条件的优惠券。</div>
  </div>
</template>

<script setup>
import { onMounted, onUnmounted, ref } from 'vue'
import { myCoupons } from '../api/h5'
import AppIcon from '../components/AppIcon.vue'

const active = ref(0)
const coupons = ref([])
const loading = ref(false)
const loaded = ref(false)
const loadError = ref(false)
let requestSequence = 0
const statuses = ['UNUSED', 'USED', 'EXPIRED']

async function load() {
  const sequence = ++requestSequence
  loading.value = true
  loadError.value = false
  coupons.value = []
  try {
    const res = await myCoupons(statuses[active.value])
    if (sequence === requestSequence) coupons.value = res.data || []
  } catch (e) {
    if (sequence === requestSequence) loadError.value = true
  } finally {
    if (sequence === requestSequence) {
      loading.value = false
      loaded.value = true
    }
  }
}
onMounted(load)
onUnmounted(() => { requestSequence++ })
</script>

<style scoped>
.coupon-tabs { margin-top: 12px; }
.coupon-tabs :deep(.van-tabs__nav) { padding: 4px; height: 44px; box-sizing: border-box; }
.coupon-tabs :deep(.van-tabs__wrap) { height: 44px; }
.coupon-tabs :deep(.van-tab) { height: 34px; min-height: 34px; font-size: 13px; }
.coupon-tabs :deep(.van-tabs__content) { display: none; }
.coupon-empty { margin: 28px 16px 0; padding: 24px 16px; border: 0; background: transparent; box-shadow: none; }
.coupon-empty :deep(.van-empty__image) { display: grid; place-items: center; width: 64px; height: 64px; border-radius: 50%; background: #e8eef6; color: #8b9bb2; opacity: 1; }
.coupon-empty :deep(.van-empty__description) { margin-top: 14px; padding: 0; font-size: 13px; }
.coupon-validity { display: flex; align-items: center; gap: 6px; padding: 10px 14px; font-size: 11px; line-height: 1.6; color: var(--muted); }
.coupon-validity svg { flex-shrink: 0; }
.coupon-validity span { min-width: 0; overflow-wrap: anywhere; }
.coupon-card :deep(.van-cell) { padding: 8px 14px; font-size: 12px; }
.coupon-tip { margin: 14px 20px; padding: 0; font-size: 11px; line-height: 1.6; color: var(--muted); }
.coupon-card {
  margin-top: 12px;
  border: 1px solid #f2dec7;
  overflow: hidden;
  border-radius: 14px;
  box-shadow: none;
}
.coupon-heading {
  position: relative;
  display: flex;
  gap: 12px;
  align-items: center;
  padding: 16px 14px;
  background: #fff9f1;
  border-bottom: 1px dashed #ebd2b5;
}
.coupon-value {
  min-width: 80px;
  max-width: 44%;
  padding-right: 12px;
  border-right: 1px dashed #ebd2b5;
}
.coupon-amount {
  color: #cf5614;
  font-size: 30px;
  font-weight: 800;
  letter-spacing: -0.04em;
  line-height: 1.1;
  overflow-wrap: anywhere;
}
.coupon-value small { font-size: 16px; margin-right: 2px; font-weight: 700; }
.coupon-value span {
  display: block;
  color: #9e6d3f;
  font-size: 10px;
  font-weight: 600;
  letter-spacing: 0.04em;
  margin-top: 5px;
}
.coupon-copy { min-width: 0; flex: 1; }
.coupon-copy h2 { font-size: 14px; font-weight: 700; color: var(--ink); margin: 0 0 5px; overflow-wrap: anywhere; }
.coupon-copy p { font-size: 11px; color: var(--muted); overflow-wrap: anywhere; }
.coupon-card--inactive { border-color: var(--line); }
.coupon-card--inactive .coupon-heading {
  background: #f7f9fc;
  border-bottom-color: #d6dfeb;
}
.coupon-card--inactive .coupon-value { border-right-color: #d6dfeb; }
.coupon-card--inactive .coupon-amount,
.coupon-card--inactive .coupon-value span { color: #748499; border-color: #d6dfeb; }
</style>
