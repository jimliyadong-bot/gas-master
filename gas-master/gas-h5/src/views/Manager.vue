<template>
  <div class="app-page">
    <van-nav-bar title="本站采购与库存" left-arrow @click-left="$router.push('/index')" />

    <section class="manager-hero">
      <div class="manager-hero__glow" aria-hidden="true"></div>
      <div class="manager-hero__top">
        <span class="manager-eyebrow"><AppIcon name="stock" :size="14" /> STATION INVENTORY</span>
        <span class="manager-badge">独立库存</span>
      </div>
      <h1>{{ overview?.stationName || '本站采购与库存' }}</h1>
      <p class="manager-sub">{{ overview ? `采购商 · ${overview.buyerName || '—'}` : '独立库存，分项记账，掌握本站补货进度。' }}</p>
      <div class="manager-hero-actions">
        <van-button block round type="primary" class="hero-create-btn" aria-label="新建采购批次" icon="plus" :disabled="!overview" @click="$router.push('/manager/batches/new')">新建采购批次</van-button>
        <van-button block round plain class="hero-staff-btn" @click="$router.push('/staff')">班次监管 / 强制交班</van-button>
      </div>
    </section>

    <van-notice-bar wrapable :scrollable="false" text="本站独立库存；CNG 与 LNG 分开记账。补货由本人确认提交，无需他人审核。" />

    <section v-for="pool in overview?.inventory || []" :key="pool.poolId" class="stock-card" :class="{ 'stock-card--lng': pool.gasType === 'LNG' }">
      <div class="stock-heading">
        <span :class="pool.gasType === 'CNG' ? 'gas-tag-cng' : 'gas-tag-lng'">{{ pool.gasType }}</span>
        <span>本站库存 · {{ unit(pool.gasType) }}</span>
        <AppIcon name="stock" :size="18" />
      </div>
      <div class="stock-main">
        <span>可用库存</span>
        <strong>{{ pool.available }}<small>{{ unit(pool.gasType) }}</small></strong>
      </div>
      <div class="stock-metrics">
        <div class="metric-tile"><span>累计入库</span><strong>{{ pool.totalIn }}</strong></div>
        <div class="metric-tile"><span>当前预占</span><strong>{{ pool.reserved }}</strong></div>
        <div class="metric-tile"><span>实际消耗</span><strong>{{ pool.consumed }}</strong></div>
        <div class="metric-tile"><span>净调整</span><strong>{{ pool.adjusted }}</strong></div>
      </div>
    </section>

    <van-empty v-if="overview && !overview.inventory.length" description="尚无入库记录，建立采购批次并补货后生成库存" />

    <van-cell-group inset title="本站采购批次">
      <van-field v-model="batchNo" label="批次号" placeholder="可输入部分批次号" maxlength="32" />
      <van-field label="气种">
        <template #input>
          <van-radio-group v-model="gasType" direction="horizontal">
            <van-radio name="">全部</van-radio>
            <van-radio name="CNG">CNG</van-radio>
            <van-radio name="LNG">LNG</van-radio>
          </van-radio-group>
        </template>
      </van-field>
    </van-cell-group>
    <div class="actions">
      <van-button block round plain type="primary" class="manager-query-btn" :loading="loading" @click="load(1)">查询 / 刷新</van-button>
    </div>

    <van-empty v-if="error" image="error" :description="error" />
    <div v-else class="batch-list">
      <RouterLink v-for="batch in rows" :key="batch.batchId" :to="`/manager/batches/${batch.batchId}`" class="batch-card">
        <div class="batch-heading">
          <strong>{{ batch.batchNo }}</strong>
          <AppIcon name="chevron" :size="16" />
        </div>
        <div class="batch-meta">
          <span :class="batch.gasType === 'CNG' ? 'gas-tag-cng' : 'gas-tag-lng'">{{ batch.gasType }}</span>
          <span>{{ batch.purchaseDate }}</span>
          <strong class="batch-amount">¥{{ batch.amount }}</strong>
        </div>
        <div class="batch-progress">
          <div class="batch-progress__bar">
            <span :class="{ 'is-lng': batch.gasType === 'LNG' }"
                  :style="{ width: `${Math.min(100, Math.max(0, Number(batch.qty) > 0 ? Math.round((Number(batch.receivedQty) / Number(batch.qty)) * 100) : 0))}%` }"></span>
          </div>
          <p>已到货 <b>{{ batch.receivedQty }}</b> / 采购 {{ batch.qty }} {{ unit(batch.gasType) }}</p>
        </div>
      </RouterLink>
    </div>

    <van-empty v-if="!loading && !error && !rows.length" description="暂无符合条件的采购批次" />
    <div class="actions" v-if="total > 10">
      <van-pagination :model-value="page" :total-items="total" :items-per-page="10" mode="simple" @change="load" />
    </div>
  </div>
</template>

<script setup>
import AppIcon from '../components/AppIcon.vue'
import { onMounted, onUnmounted, ref } from 'vue'
import { stationOverview, stationBatches } from '../api/station'
// Reuse the read-workspace lifetime/identity guard; this page does not submit inventory writes.
import { createStaffWorkspaceGuard as createWorkspaceGuard, staffWorkspaceMessage } from '../utils/staff-workspace-guard'
const overview = ref(null), rows = ref([]), total = ref(0), page = ref(1)
const gasType = ref(''), batchNo = ref(''), loading = ref(false), error = ref('')
let guard
const clear = () => { overview.value = null; rows.value = []; total.value = 0; loading.value = false }
const invalidated = e => { clear(); error.value = staffWorkspaceMessage(e) }
const unit = gas => gas === 'CNG' ? 'm³' : 'kg'
async function load(targetPage = 1) {
  if (!guard) return
  let request
  try { request = guard.next() } catch (e) { invalidated(e); return }
  loading.value = true
  error.value = ''
  try {
    const [info, batches] = await Promise.all([stationOverview(guard), stationBatches({ page: targetPage, size: 10, gasType: gasType.value, batchNo: batchNo.value.trim() }, guard)])
    if (!guard.current(request)) return
    overview.value = info.data
    rows.value = batches.data.rows
    total.value = batches.data.total
    page.value = targetPage
  } catch (e) {
    if (guard.current(request)) invalidated(e)
  } finally { if (guard.current(request)) loading.value = false }
}
const storageChanged = event => guard?.storageChanged(event)
const pageHide = () => { guard?.close(); clear() }
const pageShow = event => { if (event.persisted) window.location.reload() }
onMounted(() => {
  try { guard = createWorkspaceGuard(localStorage, invalidated); load() } catch (e) { invalidated(e) }
  window.addEventListener('storage', storageChanged); window.addEventListener('pagehide', pageHide); window.addEventListener('pageshow', pageShow)
})
onUnmounted(() => {
  guard?.close()
  window.removeEventListener('storage', storageChanged); window.removeEventListener('pagehide', pageHide); window.removeEventListener('pageshow', pageShow)
})
</script>

<style scoped>
.manager-hero {
  position: relative;
  overflow: hidden;
  margin: 12px 16px 4px;
  padding: 20px 18px 18px;
  border-radius: 22px;
  color: #ffffff;
  background: linear-gradient(135deg, #0f1b36 0%, #1d3363 58%, #2a498a 100%);
  box-shadow: 0 14px 32px rgba(15, 27, 54, 0.28);
}
.manager-hero__glow {
  position: absolute;
  top: -36px;
  right: -24px;
  width: 150px;
  height: 150px;
  border-radius: 50%;
  background: radial-gradient(circle, rgba(255, 255, 255, 0.16) 0%, transparent 72%);
  pointer-events: none;
}
.manager-hero__top {
  position: relative;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
.manager-eyebrow {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 10px;
  font-weight: 700;
  letter-spacing: 0.14em;
  color: rgba(255, 255, 255, 0.78);
}
.manager-badge {
  padding: 3px 9px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.15);
  color: #dbeafe;
  font-size: 10px;
  font-weight: 700;
}
.manager-hero h1 {
  position: relative;
  margin: 10px 0 4px;
  font-size: 20px;
  font-weight: 800;
  letter-spacing: -0.02em;
  overflow-wrap: anywhere;
}
.manager-sub {
  position: relative;
  font-size: 12px;
  line-height: 1.55;
  color: rgba(255, 255, 255, 0.8);
  overflow-wrap: anywhere;
}
.manager-hero-actions {
  position: relative;
  display: flex;
  flex-direction: column;
  gap: 9px;
  margin-top: 16px;
}
.hero-create-btn {
  background: #ffffff !important;
  color: var(--manager-deep) !important;
  font-weight: 700;
  box-shadow: 0 6px 16px rgba(8, 17, 38, 0.24) !important;
}
.hero-staff-btn {
  background: rgba(255, 255, 255, 0.12) !important;
  border-color: rgba(255, 255, 255, 0.26) !important;
  color: #ffffff !important;
  height: 40px;
  font-size: 13px;
}

.stock-card {
  margin: 12px 16px;
  padding: 18px;
  border: 1px solid #cdebe0;
  border-top: 3.5px solid var(--gas-cng);
  border-radius: 18px;
  background: linear-gradient(145deg, #f3fcf8 0%, #ffffff 62%);
  box-shadow: var(--shadow-sm);
}
.stock-card--lng {
  border-color: #dad3fc;
  border-top-color: var(--gas-lng);
  background: linear-gradient(145deg, #f6f4ff 0%, #ffffff 62%);
}
.stock-heading {
  display: flex;
  align-items: center;
  gap: 8px;
  color: var(--muted);
  font-size: 11px;
  font-weight: 600;
}
.stock-heading svg { margin-left: auto; color: var(--gas-cng); }
.stock-card--lng .stock-heading svg { color: var(--gas-lng); }
.stock-main { margin: 16px 0; }
.stock-main > span { color: var(--muted); font-size: 11px; font-weight: 600; }
.stock-main strong {
  display: block;
  margin-top: 5px;
  color: #057a55;
  font-size: 32px;
  font-weight: 800;
  line-height: 1.2;
  letter-spacing: -0.03em;
  overflow-wrap: anywhere;
}
.stock-card--lng .stock-main strong { color: #523ed8; }
.stock-main small { font-size: 13px; font-weight: 600; margin-left: 5px; letter-spacing: 0; color: var(--muted); }
.stock-metrics {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px;
}
.metric-tile {
  padding: 10px 12px;
  border-radius: 11px;
  background: rgba(242, 246, 252, 0.72);
  border: 1px solid rgba(15, 31, 56, 0.05);
}
.metric-tile span { display: block; color: var(--muted); font-size: 10.5px; }
.metric-tile strong {
  display: block;
  margin-top: 4px;
  color: var(--ink);
  font-size: 14px;
  font-weight: 700;
  overflow-wrap: anywhere;
}

.manager-query-btn {
  background: var(--manager-soft) !important;
  border-color: var(--manager-border) !important;
  color: var(--manager-deep) !important;
}

.batch-list { padding: 0 16px; }
.batch-card {
  display: block;
  margin-bottom: 12px;
  padding: 16px;
  color: var(--ink);
  background: var(--surface);
  border: 1px solid rgba(15, 31, 56, 0.06);
  border-radius: 16px;
  text-decoration: none;
  box-shadow: var(--shadow-sm);
  transition: transform 0.14s ease, box-shadow 0.16s ease;
}
.batch-card:active { transform: scale(0.985); }
.batch-heading {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 14px;
}
.batch-heading strong { flex: 1; min-width: 0; font-weight: 700; overflow-wrap: anywhere; }
.batch-heading svg { color: var(--muted-2); }
.batch-meta {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-top: 11px;
  font-size: 11px;
  color: var(--muted);
  flex-wrap: wrap;
}
.batch-amount {
  margin-left: auto;
  color: var(--ink);
  font-size: 16px;
  font-weight: 800;
  overflow-wrap: anywhere;
}
.batch-progress { margin-top: 12px; }
.batch-progress__bar {
  height: 6px;
  border-radius: 999px;
  background: #e9eff7;
  overflow: hidden;
}
.batch-progress__bar span {
  display: block;
  height: 100%;
  border-radius: 999px;
  background: linear-gradient(90deg, #10b981 0%, #059669 100%);
}
.batch-progress__bar span.is-lng {
  background: linear-gradient(90deg, #7c67f6 0%, #5b46e8 100%);
}
.batch-card p {
  font-size: 11.5px;
  line-height: 1.6;
  margin-top: 7px;
  color: var(--muted);
}
.batch-card b { color: var(--ink); font-weight: 700; }
</style>
