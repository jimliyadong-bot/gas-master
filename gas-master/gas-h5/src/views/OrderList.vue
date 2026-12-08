<template>
  <div class="app-page">
    <van-nav-bar title="我的订单" left-arrow @click-left="$router.back()" />
    <PageIntro icon="order" eyebrow="MY ORDERS" title="每笔加气，都有记录" description="查看支付进度与历史订单，下拉即可刷新。" compact />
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
      <van-list v-model:loading="loading" v-model:error="loadError" error-text="订单加载失败，点击重试" :finished="finished" finished-text="没有更多了" @load="load">
        <RouterLink v-for="o in orders" :key="o.orderNo" :to="`/order/${o.orderNo}`" class="order-card" :class="'accent-' + o.status">
          <div class="order-heading">
            <div class="station-title">
              <span class="station-dot" aria-hidden="true"></span>
              <strong>{{ o.stationName || '加气站' }}</strong>
            </div>
            <span :class="['status', 'st-' + o.status]">{{ statusText(o.status) }}</span>
          </div>
          <div class="order-body">
            <div class="order-spec">
              <div class="spec-tags">
                <span :class="o.gasType === 'CNG' ? 'gas-tag-cng' : 'gas-tag-lng'">{{ o.gasType }}</span>
                <span class="gun-label">{{ o.gunNo }}号枪</span>
              </div>
              <p v-if="o.estVolume">预计 {{ o.estVolume }} {{ o.gasType === 'CNG' ? 'm³' : 'kg' }} · 仅供参考</p>
            </div>
            <div class="order-price">
              <small>应付 / 实付</small>
              <strong class="amount"><span class="yen">¥</span>{{ o.payAmount }}</strong>
            </div>
          </div>
          <div class="order-footer">
            <time>{{ o.createTime }}</time>
            <span>查看详情 <AppIcon name="chevron" :size="14" /></span>
          </div>
        </RouterLink>
        <van-empty v-if="finished && !orders.length" description="暂无订单，到站扫码即可快速加气下单">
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

const STATUS_TEXT = {
  WAIT_CONFIRM: '待确认',
  WAIT_PAY: '待支付',
  PAID: '待使用',
  COMPLETED: '已完成',
  CLOSED: '已关闭',
  REFUNDING: '退款中',
  REFUNDED: '已退款'
}
function statusText(s) {
  return STATUS_TEXT[s] || s
}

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
  margin: 0 16px 12px;
  padding: 15px 16px 13px;
  border: 1px solid rgba(15, 31, 56, 0.06);
  border-left: 3.5px solid #cbd5e1;
  border-radius: 16px;
  background: var(--surface);
  color: var(--ink);
  text-decoration: none;
  box-shadow: var(--shadow-sm);
  transition: transform 0.14s ease, box-shadow 0.16s ease;
}
.order-card:active { transform: scale(0.985); }
.accent-PAID { border-left-color: var(--gas-cng); }
.accent-WAIT_PAY, .accent-WAIT_CONFIRM { border-left-color: #e59326; }
.accent-REFUNDING, .accent-REFUNDED { border-left-color: var(--gas-lng); }
.accent-COMPLETED { border-left-color: var(--brand); }

.order-heading, .order-body, .order-footer {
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
.station-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: var(--brand);
  flex-shrink: 0;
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

.order-body { padding: 14px 0 13px; }
.order-spec { min-width: 0; }
.spec-tags {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}
.gun-label {
  padding: 2px 8px;
  border-radius: 6px;
  background: #f2f5fa;
  font-size: 11px;
  font-weight: 600;
  color: var(--ink-2);
}
.order-spec p {
  color: var(--muted);
  font-size: 11px;
  line-height: 1.5;
  margin-top: 8px;
}
.order-price { text-align: right; flex-shrink: 0; }
.order-price small, .order-price strong { display: block; }
.order-price small { font-size: 10px; color: var(--muted); margin-bottom: 3px; }
.order-price strong {
  font-size: 24px;
  font-weight: 800;
  letter-spacing: -0.03em;
  overflow-wrap: anywhere;
}
.order-price .yen { font-size: 14px; font-weight: 700; margin-right: 1px; }

.order-footer {
  border-top: 1px solid #eef2f8;
  padding-top: 10px;
  font-size: 11px;
  color: var(--muted-2);
}
.order-footer span {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  color: var(--brand-deep);
  font-weight: 600;
}
</style>
