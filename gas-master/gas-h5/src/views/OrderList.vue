<template>
  <div class="app-page">
    <van-nav-bar title="我的订单" left-arrow @click-left="$router.back()" />
    <van-loading v-if="access === 'loading'" class="access-state">正在确认身份…</van-loading>
    <van-empty v-else-if="access === 'bind'" description="绑定手机号后即可查看订单">
      <van-button type="primary" round to="/bind">去绑定手机号</van-button>
    </van-empty>
    <van-empty v-else-if="access === 'role'" description="我的订单仅供消费者查看">
      <van-button round to="/index">返回首页</van-button>
    </van-empty>
    <van-empty v-else-if="access === 'error'" description="身份信息加载失败，请重试">
      <van-button round @click="checkAccess">重试</van-button>
    </van-empty>
    <van-pull-refresh v-else-if="access === 'ready'" v-model="refreshing" @refresh="onRefresh">
      <van-list v-model:loading="loading" v-model:error="loadError" error-text="订单加载失败，点击重试" :finished="finished" :finished-text="orders.length >= 10 ? '已显示全部订单' : ''" @load="load">
        <RouterLink v-for="o in orders" :key="o.orderNo" :to="`/order/${o.orderNo}`" class="order-card"
                    :aria-label="`${o.stationName || '加气站'}，${statusText(o.status)}，¥${o.payAmount}，查看订单${o.orderNo}`">
          <div class="order-heading">
            <div class="station-title">
              <strong>{{ o.stationName || '加气站' }}</strong>
            </div>
            <span :class="['status', 'st-' + o.status]">{{ statusText(o.status) }}</span>
          </div>
          <div class="order-body">
            <div class="order-spec">
              <div class="spec-tags">
                <span>{{ o.gasType }}</span><span aria-hidden="true">·</span><span>{{ o.gunNo }}号枪</span>
              </div>
              <time>{{ o.createTime }}</time>
            </div>
            <div class="order-price">
              <small>{{ o.rehearsal ? '演练收款' : '应付 / 实付' }}</small>
              <strong class="amount"><span class="yen">¥</span>{{ o.payAmount }}</strong>
            </div>
            <AppIcon class="order-chevron" name="chevron" :size="14" aria-hidden="true" />
          </div>
        </RouterLink>
        <van-empty v-if="finished && !orders.length" description="暂无订单">
          <div class="empty-actions">
            <van-button type="primary" round @click="showStationEntry = true">扫码加气下单</van-button>
            <van-button plain type="primary" round to="/member-token">出示会员码</van-button>
          </div>
        </van-empty>
      </van-list>
    </van-pull-refresh>
    <StationEntrySheet v-model:show="showStationEntry" />
  </div>
</template>

<script setup>
import { orderStatusText as statusText } from '../utils/order-status'
import AppIcon from '../components/AppIcon.vue'
import StationEntrySheet from '../components/StationEntrySheet.vue'
import { ref, onMounted, onUnmounted } from 'vue'
import { myOrders } from '../api/h5'
import { useAuthStore } from '../stores/auth'

const auth = useAuthStore()
const showStationEntry = ref(false)
const access = ref('loading')
const orders = ref([])
const loading = ref(false)
const loadError = ref(false)
const finished = ref(false)
const refreshing = ref(false)
const page = ref(0)
let requestGeneration = 0
let pendingGeneration = null

async function checkAccess() {
  const generation = ++requestGeneration
  access.value = 'loading'
  try {
    const me = await auth.loadMe()
    if (generation !== requestGeneration) return
    access.value = !me ? 'error' : me.role !== 'MEMBER' ? 'role' : me.phoneBound ? 'ready' : 'bind'
  } catch {
    if (generation === requestGeneration) access.value = 'error'
  }
}

onMounted(checkAccess)
onUnmounted(() => { requestGeneration++ })


async function load() {
  if (access.value !== 'ready' || refreshing.value || finished.value || loadError.value || pendingGeneration === requestGeneration) return
  const generation = requestGeneration
  pendingGeneration = generation
  loading.value = true
  const nextPage = page.value + 1
  try {
    const res = await myOrders(nextPage)
    if (generation !== requestGeneration) return
    const rows = res.rows || []
    orders.value.push(...rows)
    page.value = nextPage
    finished.value = rows.length < 10
  } catch {
    // Vant会在loading恢复false时重新检查底部；失败必须进入error态，等待手动重试。
    if (generation === requestGeneration) loadError.value = true
  } finally {
    if (generation === requestGeneration) {
      pendingGeneration = null
      loading.value = false
    }
  }
}

async function onRefresh() {
  if (access.value !== 'ready') return
  const generation = ++requestGeneration
  pendingGeneration = generation
  page.value = 0
  orders.value = []
  finished.value = false
  loading.value = true
  loadError.value = false
  try {
    const res = await myOrders(1)
    if (generation !== requestGeneration) return
    const rows = res.rows || []
    orders.value = rows
    page.value = 1
    finished.value = rows.length < 10
  } catch {
    if (generation === requestGeneration) loadError.value = true
  } finally {
    if (generation === requestGeneration) {
      pendingGeneration = null
      loading.value = false
      refreshing.value = false
    }
  }
}
</script>

<style scoped>
.access-state { padding: 36px 16px; text-align: center; }
.van-pull-refresh { padding-top: 12px; }
.van-pull-refresh :deep(.van-pull-refresh__track) { min-height: calc(100dvh - 160px); }
.empty-actions {
  display: flex;
  flex-direction: column;
  gap: 10px;
  width: 210px;
  margin: 0 auto;
}
.order-card {
  position: relative;
  display: block;
  margin: 0 16px 10px;
  padding: 12px 14px;
  border: 1px solid rgba(15, 31, 56, 0.06);
  border-radius: 14px;
  background: var(--surface);
  color: var(--ink);
  text-decoration: none;
  box-shadow: var(--shadow-sm);
  transition: transform 0.14s ease, box-shadow 0.16s ease;
}
.order-card:active { transform: scale(0.985); }
.order-heading, .order-body {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}
.station-title {
  display: flex;
  align-items: center;
  gap: 7px;
  min-width: 0;
}
.order-heading strong {
  min-width: 0;
  font-size: 14px;
  font-weight: 700;
  color: var(--ink);
  overflow-wrap: anywhere;
}
.status {
  flex-shrink: 0;
  padding: 3px 9px;
  font-size: 11px;
  font-weight: 700;
  border-radius: 999px;
  background: #eff3f8;
  color: var(--muted);
}
.st-WAIT_PAY, .st-WAIT_CONFIRM { color: #a95f08; background: var(--amber-bg); }
.st-PAID { color: #057a55; background: var(--gas-cng-bg); }
.st-COMPLETED { color: var(--brand-deep); background: var(--brand-soft); }
.st-REFUNDING, .st-REFUNDED { color: #5b46e8; background: var(--gas-lng-bg); }

.order-body { padding-top: 10px; gap: 8px; }
.order-spec { min-width: 0; flex: 1; }
.spec-tags {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
  color: var(--ink-2);
  font-size: 12px;
  line-height: 1.5;
}
.order-spec time {
  display: block;
  color: var(--muted);
  font-size: 11px;
  line-height: 1.5;
  margin-top: 3px;
  overflow-wrap: anywhere;
}
.order-price { text-align: right; min-width: 0; max-width: 45%; }
.order-price small, .order-price strong { display: block; }
.order-price small { font-size: 10px; color: var(--muted); margin-bottom: 3px; }
.order-price strong {
  font-size: 22px;
  font-weight: 800;
  letter-spacing: -0.03em;
  overflow-wrap: anywhere;
}
.order-price .yen { font-size: 14px; font-weight: 700; margin-right: 1px; }

.order-chevron { flex-shrink: 0; color: var(--muted-2); }
</style>
