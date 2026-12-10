<template>
  <div class="app-page">
    <van-nav-bar title="本站采购与库存" left-arrow @click-left="$router.push('/index')" />

    <section class="manager-hero">
      <h1>{{ overview?.stationName || '本站采购与库存' }}</h1>
      <p class="manager-sub">{{ overview ? `采购商 · ${overview.buyerName || '—'}` : '正在加载站点信息…' }}</p>
      <div class="manager-hero-actions">
        <van-button block round type="primary" class="hero-create-btn" aria-label="新建采购批次" icon="plus" :disabled="!overview" @click="$router.push('/manager/batches/new')">新建采购批次</van-button>
        <van-button block round plain class="hero-staff-btn" aria-label="班次管理" @click="$router.push('/staff')">班次管理</van-button>
      </div>
    </section>

    <div v-if="loading" class="manager-loading" role="status"><van-loading size="20">正在加载采购与库存</van-loading></div>

    <div v-if="!loading && overview" class="inventory-switcher" :class="{ 'inventory-switcher--lng': inventoryGas === 'LNG' }">
      <van-tabs v-model:active="inventoryGas" type="card" class="inventory-tabs">
        <van-tab v-for="gas in ['CNG', 'LNG']" :key="gas" :name="gas" :title="`${gas} · ${unit(gas)}`">
    <section v-if="inventoryGas === gas && pool" class="stock-card" :class="{ 'stock-card--lng': pool.gasType === 'LNG' }">
      <div class="stock-heading">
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

    <van-empty v-else-if="inventoryGas === gas" image-size="64" :description="`${gas} 尚无入库记录，补货后可查看库存`" />
        </van-tab>
      </van-tabs>
    </div>

    <section class="batch-section" aria-labelledby="batch-heading">
      <div class="batch-section-heading"><h2 id="batch-heading">本站采购批次</h2><span v-if="!loading && !error">共 {{ total }} 笔</span></div>
      <button type="button" class="filter-toggle" :aria-expanded="filtersOpen" aria-controls="batch-filter-form" @click="filtersOpen = !filtersOpen">
        <span>{{ filterSummary }}</span><strong>{{ filtersOpen ? '收起' : '筛选' }}</strong><AppIcon name="chevron" :class="{ 'is-open': filtersOpen }" :size="14" />
      </button>
      <form v-show="filtersOpen" id="batch-filter-form" class="batch-filters" @submit.prevent="search">
        <div class="filter-label-row"><span>采购日期</span><div class="date-shortcuts" aria-label="快捷日期">
          <button v-for="option in dateOptions" :key="option.value" type="button" :class="{ 'is-selected': datePreset === option.value }" :aria-pressed="datePreset === option.value" :disabled="loading" @click="setDateRange(option.value)">{{ option.label }}</button>
        </div></div>
        <div class="date-range">
          <label><input v-model="beginDate" type="date" aria-label="开始日期" :max="endDate || '9999-12-31'" min="0001-01-01" :disabled="loading" /></label>
          <span class="date-separator" aria-hidden="true">至</span>
          <label><input v-model="endDate" type="date" aria-label="结束日期" :min="beginDate || '0001-01-01'" max="9999-12-31" :disabled="loading" /></label>
        </div>
        <p v-if="dateError" class="filter-error" role="alert">{{ dateError }}</p>
        <div class="filter-gas-row"><span>气种</span><div class="gas-options" role="group" aria-label="采购气种">
          <button v-for="option in gasOptions" :key="option.value" type="button" :class="{ 'is-selected': gasType === option.value }" :aria-pressed="gasType === option.value" :disabled="loading" @click="gasType = option.value">{{ option.label }}</button>
        </div></div>
        <div class="filter-actions">
          <van-button plain :disabled="loading" @click="resetFilters" native-type="button">重置</van-button>
          <van-button type="primary" class="manager-query-btn" :loading="loading" :disabled="!!dateError" native-type="submit" aria-label="查询 / 刷新">查询</van-button>
        </div>
      </form>
    </section>

    <van-empty image-size="64" v-if="error" image="error" :description="error"><van-button size="small" plain @click="search">重新加载</van-button></van-empty>
    <div v-else-if="!loading && rows.length" class="batch-list">
      <RouterLink v-for="batch in rows" :key="batch.batchId" :to="`/manager/batches/${batch.batchId}`" class="batch-card" :aria-label="`${batch.purchaseDate} ${batch.gasType} 采购批次 ${batch.batchNo}，查看详情`">
        <div class="batch-heading">
          <strong>{{ batch.purchaseDate || '日期未记录' }}</strong>
          <span :class="batch.gasType === 'CNG' ? 'gas-tag-cng' : 'gas-tag-lng'">{{ batch.gasType }}</span>
          <b class="batch-amount">¥{{ batch.amount }}</b><AppIcon name="chevron" :size="15" />
        </div>
        <div class="batch-arrival"><span>已到货 <b>{{ batch.receivedQty }}</b> / {{ batch.qty }} {{ unit(batch.gasType) }}</span><span class="arrival-status" :class="{ 'is-complete': isComplete(batch) }">{{ isComplete(batch) ? '已到齐' : '待到齐' }}</span></div>
        <div v-if="!isComplete(batch)" class="batch-progress__bar" :aria-label="`到货进度 ${batchProgress(batch)}%`">
          <span :class="{ 'is-lng': batch.gasType === 'LNG' }" :style="{ width: `${batchProgress(batch)}%` }"></span>
        </div>
        <p class="batch-reference">批次尾号 · {{ String(batch.batchNo || '—').slice(-8) }}</p>
      </RouterLink>
    </div>

    <van-empty image-size="64" v-if="!loading && !error && !rows.length" description="暂无符合条件的采购批次" />
    <div class="batch-more" v-if="!loading && !error && rows.length">
      <p v-if="moreError" role="status">{{ moreError }}</p>
      <van-button v-if="hasMore" block plain :loading="loadingMore" @click="loadMore">{{ moreError ? '重试加载' : '加载更多' }}</van-button>
      <span v-else class="list-finished">已显示 {{ rows.length }} 笔</span>
    </div>
  </div>
</template>

<script setup>
import AppIcon from '../components/AppIcon.vue'
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { stationOverview, stationBatches } from '../api/station'
// Reuse the read-workspace lifetime/identity guard; this page does not submit inventory writes.
import { createStaffWorkspaceGuard as createWorkspaceGuard, staffWorkspaceMessage } from '../utils/staff-workspace-guard'
const overview = ref(null), rows = ref([]), total = ref(0), page = ref(1)
const gasType = ref(''), beginDate = ref(''), endDate = ref(''), loading = ref(false), error = ref('')
const appliedFilters = ref({ gasType: '', beginDate: '', endDate: '' })
const filtersOpen = ref(false), loadingMore = ref(false), moreError = ref(''), endOfList = ref(false)
const hasMore = computed(() => !endOfList.value && rows.value.length < total.value)
const filterSummary = computed(() => {
  const { beginDate: begin, endDate: end, gasType: gas } = appliedFilters.value
  const date = begin && end ? `${begin} 至 ${end}` : begin ? `${begin} 起` : end ? `截至 ${end}` : '全部日期'
  return `${date} · ${gas || '全部气种'}`
})
function isComplete(batch) { return Number(batch.qty) > 0 && Number(batch.receivedQty) >= Number(batch.qty) }
function batchProgress(batch) { return Math.min(100, Math.max(0, Number(batch.qty) > 0 ? Math.round(Number(batch.receivedQty) / Number(batch.qty) * 100) : 0)) }
const dateOptions = [{ label: '全部', value: 'all' }, { label: '近7天', value: 'week' }, { label: '本月', value: 'month' }]
const gasOptions = [{ label: '全部', value: '' }, { label: 'CNG', value: 'CNG' }, { label: 'LNG', value: 'LNG' }]
function localDate(date) { return `${date.getFullYear()}-${String(date.getMonth() + 1).padStart(2, '0')}-${String(date.getDate()).padStart(2, '0')}` }
function rangeFor(preset) {
  if (preset === 'all') return ['', '']
  const now = new Date(), start = new Date(now)
  if (preset === 'week') start.setDate(start.getDate() - 6)
  else start.setDate(1)
  return [localDate(start), localDate(now)]
}
const datePreset = computed(() => dateOptions.find(option => {
  const [begin, end] = rangeFor(option.value)
  return beginDate.value === begin && endDate.value === end
})?.value)
const dateError = computed(() => beginDate.value && endDate.value && beginDate.value > endDate.value ? '开始日期不能晚于结束日期' : '')
function setDateRange(preset) {
  if (loading.value) return
  ;[beginDate.value, endDate.value] = rangeFor(preset)
}
async function search() {
  if (loading.value || dateError.value) return
  if (await load(1, { gasType: gasType.value, beginDate: beginDate.value, endDate: endDate.value })) filtersOpen.value = false
}
function resetFilters() {
  if (loading.value) return
  gasType.value = ''; beginDate.value = ''; endDate.value = ''
  search()
}
const inventoryGas = ref('CNG')
const pool = computed(() => overview.value?.inventory?.find(item => item.gasType === inventoryGas.value))
let inventoryInitialized = false
let guard
const clear = () => { overview.value = null; rows.value = []; total.value = 0; loading.value = false; loadingMore.value = false; moreError.value = '' }
const invalidated = e => { clear(); error.value = staffWorkspaceMessage(e) }
const unit = gas => gas === 'CNG' ? 'm³' : 'kg'
async function load(targetPage = 1, filters = appliedFilters.value) {
  if (!guard) return
  let request
  try { request = guard.next() } catch (e) { invalidated(e); return }
  loading.value = true
  loadingMore.value = false; moreError.value = ''; endOfList.value = false
  error.value = ''
  try {
    const [info, batches] = await Promise.all([stationOverview(guard), stationBatches({ page: targetPage, size: 10, ...filters }, guard)])
    if (!guard.current(request)) return
    assertDateFilters(batches.data, filters)
    appliedFilters.value = { ...filters }
    overview.value = info.data
    if (!inventoryInitialized) {
      const inventory = info.data.inventory || []
      inventoryGas.value = inventory.some(item => item.gasType === 'CNG') ? 'CNG' : inventory.some(item => item.gasType === 'LNG') ? 'LNG' : 'CNG'
      inventoryInitialized = true
    }
    rows.value = batches.data.rows
    total.value = batches.data.total
    page.value = targetPage
    endOfList.value = !rows.value.length || targetPage * 10 >= total.value
    return true
  } catch (e) {
    if (guard.current(request)) invalidated(e)
  } finally { if (guard.current(request)) loading.value = false }
}
function assertDateFilters(data, filters) {
  if ((filters.beginDate || filters.endDate) &&
    (data.filters?.beginDate !== filters.beginDate || data.filters?.endDate !== filters.endDate)) {
    throw new Error('暂时无法按日期查询，请稍后重试')
  }
}
async function loadMore() {
  if (loading.value || loadingMore.value || !hasMore.value || !guard) return
  let request
  try { request = guard.next() } catch (e) { invalidated(e); return }
  const nextPage = page.value + 1, filters = { ...appliedFilters.value }
  loadingMore.value = true; moreError.value = ''
  try {
    const { data } = await stationBatches({ page: nextPage, size: 10, ...filters }, guard)
    if (!guard.current(request)) return
    assertDateFilters(data, filters)
    rows.value = [...new Map([...rows.value, ...data.rows].map(batch => [String(batch.batchId), batch])).values()]
    total.value = data.total; page.value = nextPage
    endOfList.value = !data.rows.length || nextPage * 10 >= total.value
  } catch (e) {
    if (guard.current(request)) moreError.value = '加载失败，已显示的批次已保留，请重试'
  } finally { if (guard.current(request)) loadingMore.value = false }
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
:deep(.van-field__label) { width: 64px; }
:deep(.van-radio--horizontal) { margin-right: 10px; }
:deep(.van-empty) { padding: 20px 12px; }
:deep(.van-empty__description) { margin-top: 12px; padding: 0; }
 .manager-hero { margin: 12px 16px; padding: 16px; border-radius: 16px; background: #fff; border: 1px solid var(--manager-border); }
.manager-hero h1 { margin: 0; font-size: 18px; overflow-wrap: anywhere; }
.manager-sub { margin: 6px 0 0; font-size: 12px; color: var(--muted); }
.manager-hero-actions { display: grid; grid-template-columns: 1fr 1fr; gap: 8px; margin-top: 14px; }
.manager-hero-actions .van-button { height: 40px; padding: 0 6px; font-size: 12px; }
.hero-create-btn { background: var(--manager-deep); border-color: var(--manager-deep); }
.hero-staff-btn { color: var(--manager-deep); border-color: var(--manager-border); }
.manager-loading { padding: 14px; text-align: center; }
.inventory-switcher { margin: 12px 16px; --inventory-color: var(--gas-cng); }
.inventory-switcher--lng { --inventory-color: var(--gas-lng); }
.inventory-tabs { --van-tabs-card-height: 44px; }
.inventory-tabs :deep(.van-tabs__wrap) { padding: 0; margin: 0 0 12px; height: 44px; }
.inventory-tabs :deep(.van-tabs__nav--card) { margin: 0; padding: 4px; border: 0; border-radius: 12px; background: #e8edf5; }
.inventory-tabs :deep(.van-tab--card) { border: 0; border-radius: 9px; color: var(--muted); font-size: 14px; font-weight: 600; }
.inventory-tabs :deep(.van-tab--card.van-tab--active) { color: var(--inventory-color); background: #fff; box-shadow: 0 2px 6px rgba(15, 31, 56, 0.08); }
.stock-card {
  margin: 0;
  padding: 14px;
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
.stock-main { margin: 12px 0; }
.stock-main > span { color: var(--muted); font-size: 11px; font-weight: 600; }
.stock-main strong {
  display: block;
  margin-top: 5px;
  color: #057a55;
  font-size: 28px;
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
  padding: 8px 10px;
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

.batch-section { margin: 20px 16px 14px; }
.batch-section-heading { display: flex; align-items: center; justify-content: space-between; margin: 0 2px 10px; }
.batch-section-heading h2 { margin: 0; font-size: 15px; color: var(--ink); }
.batch-section-heading > span { font-size: 12px; color: var(--muted); }
.batch-filters { margin-top: 10px; padding: 14px; border: 1px solid var(--line-strong); border-radius: 14px; background: var(--surface); }
.filter-label-row, .filter-gas-row { display: flex; align-items: center; justify-content: space-between; gap: 10px; font-size: 12px; color: var(--muted); }
.date-shortcuts, .gas-options { display: flex; gap: 6px; }
.date-shortcuts button, .gas-options button { min-height: 32px; padding: 5px 10px; border: 0; border-radius: 7px; background: #f2f5fa; color: var(--muted); font-size: 12px; cursor: pointer; }
.date-shortcuts .is-selected, .gas-options .is-selected { color: var(--manager-deep); background: #e9eef9; font-weight: 700; }
.date-range { display: grid; grid-template-columns: minmax(0, 1fr) 16px minmax(0, 1fr); align-items: center; gap: 6px; margin: 10px 0 14px; }
.date-range label { min-width: 0; padding: 8px; border: 1px solid var(--line-strong); border-radius: 9px; background: #f8fafc; }
.date-range input { display: block; width: 100%; min-width: 0; min-height: 24px; padding: 0; border: 0; background: transparent; font: inherit; font-size: 12px; color: var(--ink-2); }
.date-separator { text-align: center; font-size: 11px; color: var(--muted); }
.filter-error { margin: -6px 0 12px; color: #d93045; font-size: 12px; }
.gas-options { flex: 1; justify-content: flex-end; }
.gas-options button { min-width: 52px; }
.filter-actions { display: grid; grid-template-columns: 80px minmax(0, 1fr); gap: 10px; margin-top: 14px; }
.filter-actions .van-button { height: 38px; min-height: 38px; border-radius: 9px; box-shadow: none; font-size: 13px; }
.filter-actions .manager-query-btn { background: var(--manager-deep); border-color: var(--manager-deep); }
.batch-filters button:focus-visible, .date-range input:focus-visible { outline: 2px solid var(--brand); outline-offset: 2px; }
.batch-filters button:disabled { opacity: 0.6; cursor: default; }

.filter-toggle { display: flex; align-items: center; gap: 8px; width: 100%; min-height: 44px; padding: 10px 12px; border: 1px solid var(--line-strong); border-radius: 11px; background: var(--surface); color: var(--muted); font-size: 12px; text-align: left; cursor: pointer; }
.filter-toggle > span { flex: 1; min-width: 0; line-height: 1.5; overflow-wrap: anywhere; }
.filter-toggle strong { flex-shrink: 0; font-weight: 600; color: var(--manager-deep); }
.filter-toggle > svg { flex-shrink: 0; transform: rotate(90deg); }
.filter-toggle > svg.is-open { transform: rotate(-90deg); }
.batch-list { margin: 0 16px; padding: 0 14px; border: 1px solid var(--line-strong); border-radius: 14px; background: var(--surface); overflow: hidden; }
.batch-card { display: block; padding: 14px 0; color: var(--ink); text-decoration: none; border-bottom: 1px solid var(--line); }
.batch-card:last-child { border-bottom: 0; }
.batch-card:active { background: #f8fafc; }
.batch-card:focus-visible, .filter-toggle:focus-visible { outline: 2px solid var(--brand); outline-offset: -2px; }
.batch-heading { display: flex; align-items: center; gap: 8px; }
.batch-heading > strong { flex-shrink: 0; font-size: 13px; font-weight: 600; }
.batch-heading > span { font-size: 10px; padding: 2px 6px; }
.batch-heading > svg { flex-shrink: 0; color: var(--muted-2); }
.batch-amount { margin-left: auto; min-width: 0; font-size: 16px; font-weight: 700; text-align: right; overflow-wrap: anywhere; }
.batch-arrival { display: flex; justify-content: space-between; align-items: baseline; gap: 8px; margin-top: 8px; font-size: 11px; line-height: 1.6; color: var(--muted); }
.batch-arrival b { color: var(--ink-2); font-weight: 600; }
.arrival-status { flex-shrink: 0; color: var(--amber); font-size: 10px; }
.arrival-status.is-complete { color: var(--muted); }
.batch-reference { margin: 5px 0 0; font-size: 10px; color: var(--muted-2); }
.batch-progress__bar { height: 3px; margin-top: 7px; border-radius: 999px; background: #e9eff7; overflow: hidden; }
.batch-progress__bar span { display: block; height: 100%; border-radius: 999px; background: var(--gas-cng); }
.batch-progress__bar span.is-lng { background: var(--gas-lng); }
.batch-more { margin: 12px 16px 0; text-align: center; }
.batch-more .van-button { height: 38px; border-radius: 10px; border-color: var(--line-strong); color: var(--manager-deep); box-shadow: none; }
.batch-more p { margin: 0 0 8px; font-size: 12px; color: var(--muted); }
.list-finished { font-size: 11px; color: var(--muted-2); }
@media (max-width: 340px) { .batch-heading { gap: 6px; } .batch-heading > strong { font-size: 12px; } .batch-amount { font-size: 15px; } }
</style>
