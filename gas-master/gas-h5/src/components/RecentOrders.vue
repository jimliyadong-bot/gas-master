<template>
  <section class="recent-orders" aria-label="最近订单">
    <div class="recent-heading">
      <h2>最近订单</h2>
      <RouterLink to="/orders">查看全部<AppIcon name="chevron" :size="13" /></RouterLink>
    </div>
    <div class="recent-content" :aria-busy="loading">
      <div v-if="loading" class="recent-state" role="status"><van-loading size="18">正在加载订单…</van-loading></div>
      <div v-else-if="failed" class="recent-state" role="status">
        <span>订单暂时加载失败</span><button type="button" @click="load">重试</button>
      </div>
      <template v-else-if="orders.length">
        <RouterLink v-for="order in orders" :key="order.orderNo" :to="`/order/${order.orderNo}`" class="recent-order">
          <div class="recent-order-top">
            <strong>{{ order.stationName || '加气站' }}</strong>
            <span :class="['recent-status', 'st-' + order.status]">{{ statusText(order.status) }}</span>
          </div>
          <div class="recent-order-bottom">
            <div class="recent-order-info"><span>{{ order.gasType }} · {{ order.gunNo }}号枪</span><time>{{ order.createTime }}</time></div>
            <div class="recent-amount"><small>{{ order.rehearsal ? '演练收款' : '应付 / 实付' }}</small><strong>¥{{ order.payAmount }}</strong></div>
            <AppIcon name="chevron" :size="14" />
          </div>
        </RouterLink>
      </template>
      <div v-else class="recent-state recent-empty"><AppIcon name="order" :size="24" /><strong>暂无订单</strong><span>加气订单会显示在这里</span></div>
    </div>
  </section>
</template>

<script setup>
import { orderStatusText as statusText } from '../utils/order-status'
import { computed, ref, watch, onUnmounted } from 'vue'
import AppIcon from './AppIcon.vue'
import { myOrders } from '../api/h5'
import { useAuthStore } from '../stores/auth'

const auth = useAuthStore()
const orders = ref([])
const loading = ref(false)
const failed = ref(false)
const identity = computed(() => JSON.stringify([auth.token, auth.me?.memberId, auth.me?.authVersion, auth.isMember, auth.phoneBound]))
let generation = 0

async function load() {
  const requestGeneration = ++generation
  const requestedIdentity = identity.value
  orders.value = []
  failed.value = false
  loading.value = false
  if (!auth.loggedIn || !auth.isMember || !auth.phoneBound) return
  loading.value = true
  const current = () => generation === requestGeneration && requestedIdentity === identity.value
  try {
    const response = await myOrders(1, 2)
    if (current()) orders.value = (response.rows || []).slice(0, 2)
  } catch {
    if (current()) failed.value = true
  } finally {
    if (current()) loading.value = false
  }
}

watch(identity, load, { immediate: true })
onUnmounted(() => { generation++ })
</script>

<style scoped>
.recent-orders { margin: 24px 16px 0; }
.recent-heading { display: flex; align-items: center; justify-content: space-between; gap: 12px; margin-bottom: 10px; }
.recent-heading h2 { margin: 0; font-size: 16px; color: var(--ink); }
.recent-heading a { display: inline-flex; align-items: center; gap: 3px; padding: 6px 0 6px 8px; color: var(--muted); font-size: 12px; text-decoration: none; }
.recent-content { overflow: hidden; border: 1px solid var(--line-strong); border-radius: 14px; background: var(--surface); }
.recent-order { display: block; padding: 15px 16px; text-decoration: none; color: var(--ink); }
.recent-order + .recent-order { border-top: 1px solid var(--line-strong); }
.recent-order:active { background: var(--brand-soft); }
.recent-order-top, .recent-order-bottom { display: flex; align-items: center; gap: 10px; }
.recent-order-top { justify-content: space-between; }
.recent-order-top > strong { min-width: 0; font-size: 14px; line-height: 1.5; overflow-wrap: anywhere; }
.recent-status { flex-shrink: 0; font-size: 11px; font-weight: 600; color: var(--muted); background: #eff3f8; border-radius: 6px; padding: 3px 7px; }
.st-PAID { color: #057a55; background: var(--gas-cng-bg); }
.st-WAIT_PAY, .st-WAIT_CONFIRM { color: #a95f08; background: var(--amber-bg); }
.st-COMPLETED { color: var(--brand-deep); background: var(--brand-soft); }
.st-REFUNDING, .st-REFUNDED { color: #5b46e8; background: var(--gas-lng-bg); }
.recent-order-bottom { margin-top: 10px; }
.recent-order-info { flex: 1; min-width: 0; font-size: 12px; color: var(--ink-2); line-height: 1.6; }
.recent-order-info time { display: block; font-size: 11px; color: var(--muted); overflow-wrap: anywhere; }
.recent-amount { max-width: 45%; text-align: right; }
.recent-amount small { display: block; font-size: 10px; color: var(--muted); }
.recent-amount strong { display: block; font-size: 20px; line-height: 1.5; color: var(--gas-amount); overflow-wrap: anywhere; }
.recent-order-bottom > svg { flex-shrink: 0; color: var(--muted); }
.recent-state { display: flex; align-items: center; justify-content: center; gap: 10px; min-height: 112px; padding: 18px; color: var(--muted); font-size: 12px; }
.recent-state button { border: 1px solid var(--line-strong); border-radius: 8px; background: var(--surface); color: var(--brand); padding: 8px 14px; cursor: pointer; }
.recent-empty { flex-direction: column; gap: 5px; }
.recent-empty strong { color: var(--ink-2); font-size: 13px; font-weight: 500; }
</style>
