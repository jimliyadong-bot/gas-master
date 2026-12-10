<template>
  <div class="app-page staff-workbench">
    <van-nav-bar :title="pageTitle" left-arrow @click-left="$router.push('/index')" />

    <section class="staff-hero" :class="{ 'staff-hero--active': work?.myShift, 'staff-hero--other': work && !work.myShift && work.activeShift }">
      <div class="staff-hero__top">
        <h1>{{ work?.stationName || pageTitle }}</h1>
        <van-button size="small" icon="replay" aria-label="刷新工作台" class="hero-refresh-btn" :loading="loading" :disabled="operating" @click="load">刷新</van-button>
      </div>
      <div v-if="work" class="staff-status-row">
        <span class="shift-pill" :class="{ 'shift-pill--mine': work.myShift, 'shift-pill--other': !work.myShift && work.activeShift }">
          <i class="shift-dot" aria-hidden="true"></i>
          {{ work.myShift ? '本人当班' : work.activeShift ? '他人当班' : '无人当班' }}
        </span>
        <span class="staff-account-chip">当前账号 {{ work.staffName }}</span>
      </div>
      <p v-if="work?.activeShift" class="shift-started"><span v-if="!work.myShift">当班人 {{ work.activeShift.staffName }} · </span>开始于 {{ work.activeShift.startedAt }}</p>
    </section>

    <van-notice-bar v-if="error || operationError" wrapable :scrollable="false" :text="error || operationError" />

    <template v-if="work">
      <div class="actions" v-if="!work.activeShift">
        <van-button block round type="primary" class="staff-primary-btn" :disabled="busy" @click="onStart">开始当班</van-button>
      </div>

      <div class="shift-action-panel" v-if="work.myShift">
        <div class="shift-action-grid">
          <van-button block round type="primary" class="staff-primary-btn" :disabled="busy" @click="$router.push('/staff/redeem')">扫码核销</van-button>
          <van-button block round plain type="primary" class="staff-outline-btn" :disabled="busy" @click="$router.push('/staff/proxy')">扫会员码代下单</van-button>
        </div>
        <div class="shift-end-row"><span>交班后自动保存本班汇总</span><van-button size="small" plain type="warning" aria-label="结束当班并生成汇总" :disabled="busy" @click="onEnd">结束当班</van-button></div>
      </div>

      <van-cell-group v-if="work.role === 'STATION_ADMIN'" inset>
        <van-cell v-if="work.role === 'STATION_ADMIN'" title="本站采购与库存（无需当班）" is-link @click="$router.push('/manager')" />
      </van-cell-group>

      <van-notice-bar v-if="!work.myShift" wrapable :scrollable="false" text="非本人当班，仅可查看本人历史班次；不能查看待办、核验或核销。" />

      <template v-if="work.role === 'STATION_ADMIN' && work.activeShift">
        <van-cell-group inset title="站点管理员"><van-field v-model="forceReason" :disabled="busy" type="textarea" maxlength="255" label="强制原因" placeholder="强制交班原因（必填）" /></van-cell-group>
        <div class="actions"><van-button block round plain type="danger" :disabled="busy" @click="onForceEnd">强制交班</van-button></div>
      </template>

      <section v-if="work.myShift" class="workspace-card" data-testid="pending-orders">
        <div class="card-header">
          <div>
            <h2>本站待办</h2>
            <small>共 {{ pending.total }} 单</small>
          </div>
          <label class="filter-label">
            <span>订单状态</span>
            <select v-model="status" aria-label="订单状态" :disabled="busy" @change="pendingPage = 1; load()">
              <option value="PAID">已付款待核销</option>
              <option value="WAIT_CONFIRM">待司机确认</option>
              <option value="WAIT_PAY">待付款</option>
              <option value="REFUNDING">退款处理中</option>
              <option v-if="work?.rehearsal" value="DRILL_READY">演练待核销</option>
              <option value="ALL">全部未完成</option>
            </select>
          </label>
        </div>
        <details class="help-disclosure"><summary>核销说明<AppIcon name="chevron" :size="12" /></summary><p class="hint">本站待办跨班保留，新班次需重新扫码核验。列表不是核销凭据，预计量仅供参考；待确认、待付款及退款中订单不可核销。</p></details>
        <div class="row-list">
          <article v-for="row in pending.rows" :key="row.orderNo" class="pending-row">
            <div class="row-top">
              <strong>{{ row.orderNo }}</strong>
              <span class="row-badge" :class="'row-badge--' + row.status">{{ labels[row.status] || row.status }}</span>
            </div>
            <div class="row-specs">
              <span :class="row.gasType === 'CNG' ? 'gas-tag-cng' : 'gas-tag-lng'">{{ row.gasType }}</span>
              <span class="spec-chip">{{ row.gunNo }}号枪</span>
              <span class="spec-vol">预计 {{ row.estVolume ?? '—' }} {{ unit(row.gasType) }}</span>
            </div>
            <p class="row-time">创建于 {{ row.createdAt }}</p>
          </article>
        </div>
        <van-empty v-if="!pending.rows.length" description="暂无该状态的本站待办" image-size="64" />
        <div v-if="pending.total > 20 || pendingPage > 1" class="pager">
          <van-button size="small" :disabled="busy || pendingPage <= 1" @click="pendingPage--; load()">待办上一页</van-button>
          <span>第 {{ pendingPage }} 页</span>
          <van-button size="small" :disabled="busy || pendingPage * 20 >= pending.total" @click="pendingPage++; load()">待办下一页</van-button>
        </div>
      </section>

      <details class="workspace-card history-card" data-testid="shift-history" :open="!work.myShift">
        <summary class="card-header">
          <div>
            <h2>本人历史班次</h2>
            <small>本站 · 共 {{ history.total }} 班</small>
          </div>
          <AppIcon class="disclosure-chevron" name="chevron" :size="16" />
        </summary>
        <div class="row-list">
          <button v-for="row in history.rows" :key="row.shiftId" type="button" class="history-row" :disabled="busy" @click="showSummary(row.shiftId)">
            <div class="row-top">
              <strong>班次 {{ row.shiftId }}</strong>
              <span class="row-badge" :class="row.endReason ? 'row-badge--warn' : 'row-badge--ok'">{{ row.endReason ? '强制交班' : '正常交班' }}</span>
            </div>
            <p class="row-time">{{ row.startedAt }} → {{ row.endedAt }}</p>
            <p class="row-action">核销 <b>{{ row.redeemCount }}</b> 单 · 查看交班摘要 ›</p>
          </button>
        </div>
        <van-empty v-if="!history.rows.length" description="暂无本人已结束班次" image-size="64" />
        <div v-if="history.total > 20 || historyPage > 1" class="pager">
          <van-button size="small" :disabled="busy || historyPage <= 1" @click="historyPage--; load()">历史上一页</van-button>
          <span>第 {{ historyPage }} 页</span>
          <van-button size="small" :disabled="busy || historyPage * 20 >= history.total" @click="historyPage++; load()">历史下一页</van-button>
        </div>
      </details>

      <section v-if="summary" class="workspace-card summary-card" data-testid="shift-summary">
        <div class="card-header">
          <div>
            <h2>{{ summary.active ? '本人当前班次 · 实时摘要' : '本人交班摘要 · 已存档' }}</h2>
            <small>班次 #{{ summary.shiftId }} · {{ summary.staffName }}</small>
          </div>
          <span class="row-badge" :class="summary.active ? 'row-badge--ok' : 'row-badge--neutral'">{{ summary.active ? '实时' : '已存档' }}</span>
        </div>

        <div class="kpi-grid">
          <div class="kpi-tile kpi-tile--amount">
            <span>本班核销原实付</span>
            <strong>¥{{ summary.completedPayAmount }}</strong>
          </div>
          <div class="kpi-tile">
            <span>已完成核销 / 代下单</span>
            <strong>{{ summary.redeemCount }} <small>/ {{ summary.proxyCount }} 单</small></strong>
          </div>
          <div class="kpi-tile kpi-tile--cng">
            <span>CNG 确认量</span>
            <strong>{{ summary.cngVolume }} <small>m³</small></strong>
          </div>
          <div class="kpi-tile kpi-tile--lng">
            <span>LNG 确认量</span>
            <strong>{{ summary.lngVolume }} <small>kg</small></strong>
          </div>
        </div>

        <details class="summary-details" :key="String(summary.shiftId)">
        <summary>查看班次明细<AppIcon class="disclosure-chevron" name="chevron" :size="14" /></summary>
        <dl class="summary-dl">
          <div><dt>班次 / 操作人</dt><dd>{{ summary.shiftId }} / {{ summary.staffName }}</dd></div>
          <div><dt>开始 / 结束</dt><dd>{{ summary.startedAt }} / {{ summary.endedAt || '当班中' }}</dd></div>
          <template v-if="!summary.active">
            <div><dt>交班操作人</dt><dd>{{ summary.endedBy }}</dd></div>
            <div><dt>强制交班原因</dt><dd>{{ summary.endReason || '—（正常交班）' }}</dd></div>
          </template>
        </dl>
        <p class="hint">金额按本班完成核销的订单原实付统计，不是支付日收款、渠道到账或全站营业额。CNG、LNG分别汇总；已交班使用交班时保存的摘要。</p>
        </details>
      </section>
    </template>
  </div>
</template>

<script setup>
import AppIcon from '../components/AppIcon.vue'
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { showToast } from 'vant'
import { staffWorkbench, startShift, endShift, forceEndShift, staffPending, staffShiftHistory, staffShiftSummary } from '../api/h5'
import { confirmDialog } from '../api/request'
import { createStaffWorkspaceGuard, staffWorkspaceMessage } from '../utils/staff-workspace-guard'
import { useAuthStore } from '../stores/auth'

const auth = useAuthStore()
const pageTitle = computed(() => auth.isStationAdmin ? '班次管理' : '员工工作台')
const work = ref(null), pending = ref({ rows: [], total: 0 }), history = ref({ rows: [], total: 0 }), summary = ref(null)
const loading = ref(false), operating = ref(false), error = ref(''), operationError = ref(''), forceReason = ref('')
const status = ref(''), pendingPage = ref(1), historyPage = ref(1)
const busy = computed(() => loading.value || operating.value)
const labels = { DRILL_READY: '演练待核销', DRILL_DONE: '演练已完成', PAID: '已付款待核销', WAIT_CONFIRM: '待司机确认', WAIT_PAY: '待付款', REFUNDING: '退款处理中，禁止核销' }
const unit = gas => gas === 'CNG' ? 'm³' : 'kg'
let guard
function clear() { work.value = null; summary.value = null; pending.value = { rows: [], total: 0 }; history.value = { rows: [], total: 0 } }
function invalidated(e) { clear(); error.value = e.message; loading.value = false; operating.value = false }
async function load(selectedShiftId = null) {
  if (operating.value || !guard) return
  let ticket
  try {
    ticket = guard.next(); loading.value = true; error.value = ''; clear()
    const [w, h] = await Promise.all([staffWorkbench(guard), staffShiftHistory(historyPage.value, guard)])
    if (!guard.current(ticket)) return
    if (!status.value) status.value = w.data.rehearsal ? 'DRILL_READY' : 'PAID'
    const id = typeof selectedShiftId === 'string' ? selectedShiftId : w.data.myShift ? String(w.data.activeShift.shiftId) : null
    const [p, s] = await Promise.all([
      w.data.myShift ? staffPending(status.value, pendingPage.value, guard) : Promise.resolve({ data: { rows: [], total: 0 } }),
      id ? staffShiftSummary(id, guard) : Promise.resolve({ data: null })
    ])
    if (!guard.current(ticket)) return
    work.value = w.data; history.value = h.data; pending.value = p.data; summary.value = s.data
  } catch (e) { if (guard.current(ticket)) { clear(); error.value = staffWorkspaceMessage(e); } }
  finally { if (guard.current(ticket)) loading.value = false }
}
async function showSummary(id) {
  if (busy.value) return
  let ticket
  try {
    ticket = guard.next(); summary.value = null; loading.value = true
    const result = await staffShiftSummary(id, guard)
    if (guard.current(ticket)) { summary.value = result.data; error.value = '' }
  } catch (e) { if (guard.current(ticket)) { clear(); error.value = staffWorkspaceMessage(e, '摘要加载失败，请刷新工作台') } }
  finally { if (guard.current(ticket)) loading.value = false }
}
async function operate(action, prompts, message) {
  if (busy.value || !work.value) return
  let ticket, refresh = false, selected = null
  try {
    ticket = guard.next(); operating.value = true; operationError.value = ''
    for (const prompt of prompts) {
      const confirmed = await confirmDialog(prompt)
      if (!guard.current(ticket) || !confirmed) return
    }
    guard.assertCurrent()
    const result = await action()
    if (!guard.current(ticket)) return
    selected = result?.data?.shiftId == null ? null : String(result.data.shiftId)
    forceReason.value = ''; showToast(message); refresh = true
  } catch (e) {
    if (guard.current(ticket)) { operationError.value = `${staffWorkspaceMessage(e, '操作结果未确认')}；请刷新工作台核对，勿重复提交。`; refresh = true }
  } finally {
    if (guard.current(ticket)) { operating.value = false; if (refresh) await load(selected) }
  }
}
function onStart() { if (!work.value?.activeShift) return operate(() => startShift(guard), [], '已开始当班') }
function onEnd() {
  if (!work.value?.myShift) return
  const id = work.value.activeShift.shiftId
  return operate(() => endShift(id, guard), ['确认结束当前班次？未完成订单保留在本站；旧核验凭据失效。'], '已交班，摘要已保存')
}
function onForceEnd() {
  if (work.value?.role !== 'STATION_ADMIN' || !work.value.activeShift) return
  const reason = forceReason.value.trim(), id = work.value.activeShift.shiftId
  if (!reason) return showToast('请填写强制交班原因')
  return operate(async () => { await forceEndShift(id, reason, guard); return null }, ['确认强制结束当前员工班次？', `请再次确认强制交班，原因：${reason}`], '已强制交班')
}
function storageChanged(event) { guard?.storageChanged(event) }
function pageHide() { guard?.close(); clear() }
function pageShow(event) { if (event.persisted) window.location.reload() }
onMounted(() => {
  try { guard = createStaffWorkspaceGuard(localStorage, invalidated); load() } catch (e) { invalidated(e) }
  window.addEventListener('storage', storageChanged); window.addEventListener('pagehide', pageHide); window.addEventListener('pageshow', pageShow)
})
onUnmounted(() => {
  guard?.close(); window.removeEventListener('storage', storageChanged); window.removeEventListener('pagehide', pageHide); window.removeEventListener('pageshow', pageShow)
})
</script>

<style scoped>
.staff-hero { margin: 12px 16px; padding: 14px 16px; border: 1px solid var(--line-strong); border-radius: 14px; background: var(--surface); color: var(--ink); }
.staff-hero--active { border-color: var(--staff-border); }
.staff-hero__top { display: flex; align-items: center; justify-content: space-between; gap: 12px; }
.staff-hero h1 { min-width: 0; margin: 0; font-size: 17px; line-height: 1.5; font-weight: 700; overflow-wrap: anywhere; }
.hero-refresh-btn { flex-shrink: 0; height: 30px; min-height: 30px; padding: 0 9px; border-radius: 8px; background: var(--staff-soft); border: 0; color: var(--staff-deep); font-size: 11px; box-shadow: none; }
.staff-status-row { display: flex; align-items: center; justify-content: space-between; flex-wrap: wrap; gap: 8px; margin-top: 10px; }
.shift-pill { display: inline-flex; align-items: center; gap: 5px; padding: 3px 8px; border-radius: 6px; background: #edf2f8; color: var(--muted); font-size: 11px; font-weight: 600; }
.shift-dot { width: 5px; height: 5px; border-radius: 50%; background: currentColor; }
.shift-pill--mine { background: var(--staff-soft); color: var(--staff-deep); }
.shift-pill--other { background: var(--amber-bg); color: #a95f08; }
.staff-account-chip, .shift-started { font-size: 11px; line-height: 1.6; color: var(--muted); overflow-wrap: anywhere; }
.shift-started { margin: 8px 0 0; }
.shift-end-row { display: flex; align-items: center; justify-content: space-between; gap: 10px; }
.shift-end-row > span { color: var(--muted); font-size: 11px; }
.shift-end-row .van-button { min-height: 32px; height: 32px; font-size: 12px; border-radius: 8px; box-shadow: none; }
.shift-action-grid .van-button, .staff-workbench > .actions .van-button { height: 42px; min-height: 42px; border-radius: 10px; font-size: 13px; }
.help-disclosure { margin: -4px 0 10px; }
.help-disclosure > summary { display: inline-flex; align-items: center; gap: 4px; min-height: 26px; font-size: 11px; color: var(--muted); }
.help-disclosure .hint { margin: 6px 0 0; }
summary { cursor: pointer; list-style: none; }
summary::-webkit-details-marker { display: none; }
.disclosure-chevron { color: var(--muted); flex-shrink: 0; }
details[open] > summary .disclosure-chevron, .help-disclosure[open] > summary svg { transform: rotate(90deg); }
.history-card > summary { align-items: center; margin-bottom: 0; }
.history-card[open] > summary { margin-bottom: 12px; }
.summary-details { border-top: 1px solid var(--line); padding-top: 10px; }
.summary-details > summary { display: flex; align-items: center; justify-content: space-between; font-size: 12px; color: var(--muted); }
.workspace-card :deep(.van-empty) { margin: 6px 0; padding: 14px 8px; border: 0; background: transparent; }
.workspace-card :deep(.van-empty__image) { width: 48px; height: 48px; }
.workspace-card :deep(.van-empty__description) { font-size: 12px; margin-top: 8px; }

.shift-action-panel {
  padding: 0 16px 6px;
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.shift-action-grid {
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

.workspace-card {
  margin: 12px 16px;
  padding: 14px;
  background: var(--surface);
  border: 1px solid rgba(15, 31, 56, 0.06);
  border-radius: 14px;
  box-shadow: none;
}
.card-header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
  margin-bottom: 12px;
}
h2 { font-size: 15px; font-weight: 700; color: var(--ink); margin: 0; }
.card-header small { display: block; margin-top: 3px; font-size: 11px; color: var(--muted); font-weight: 500; }

.filter-label {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 11px;
  color: var(--muted);
  font-weight: 600;
  max-width: 100%;
}
select {
  max-width: 150px;
  padding: 6px 10px;
  border: 1px solid var(--line-strong);
  border-radius: 9px;
  background: #f8fafd;
  color: var(--ink);
  font-size: 12px;
  font-weight: 600;
}

.row-list { display: flex; flex-direction: column; gap: 10px; }
.pending-row, .history-row {
  display: block;
  width: 100%;
  text-align: left;
  padding: 10px 12px;
  border: 1px solid var(--line);
  border-radius: 13px;
  background: #fafcff;
  color: var(--ink);
  font-size: 12px;
  overflow-wrap: anywhere;
  transition: border-color 0.15s ease, background-color 0.15s ease;
}
.history-row:hover { border-color: var(--staff-border); background: #f4fbf8; }
.row-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
}
.row-top strong { font-size: 12px; font-weight: 600; color: var(--ink); }
.row-badge {
  padding: 2px 8px;
  border-radius: 999px;
  font-size: 10.5px;
  font-weight: 700;
  background: var(--brand-soft);
  color: var(--brand-deep);
}
.row-badge--PAID, .row-badge--ok { background: var(--gas-cng-bg); color: #057a55; }
.row-badge--WAIT_CONFIRM, .row-badge--WAIT_PAY, .row-badge--warn { background: var(--amber-bg); color: #a95f08; }
.row-badge--REFUNDING { background: var(--danger-bg); color: #c22737; }
.row-badge--neutral { background: #edf2f8; color: var(--muted); }

.row-specs {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
  margin-top: 7px;
}
.spec-chip {
  padding: 2px 7px;
  border-radius: 6px;
  background: #edf2f8;
  color: var(--ink-2);
  font-size: 11px;
  font-weight: 600;
}
.spec-vol { font-size: 12px; font-weight: 600; color: var(--ink-2); }
.row-time { font-size: 11px; color: var(--muted); margin-top: 7px; line-height: 1.5; }
.row-action { font-size: 12px; color: var(--staff-deep); font-weight: 600; margin-top: 6px; }
.row-action b { color: var(--ink); }

.hint {
  color: var(--muted);
  font-size: 11.5px;
  line-height: 1.65;
  margin: 0 0 12px;
  padding: 9px 11px;
  border-radius: 10px;
  background: #f5f8fc;
}
.summary-card .hint { margin: 12px 0 0; }
.pager {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  font-size: 12px;
  color: var(--muted);
  margin-top: 14px;
  padding-top: 12px;
  border-top: 1px solid #eef2f8;
}

.kpi-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 9px;
  margin-bottom: 14px;
}
.kpi-tile {
  padding: 10px;
  border-radius: 10px;
  background: #f6f9fd;
  border: 1px solid #e6edf7;
}
.kpi-tile--amount {
  background: #fff7f3;
  border-color: #fadbd0;
}
.kpi-tile--cng {
  background: #f1fbf7;
  border-color: #cdeee1;
}
.kpi-tile--lng {
  background: #f5f3ff;
  border-color: #dfd9fe;
}
.kpi-tile span {
  display: block;
  font-size: 10.5px;
  color: var(--muted);
  font-weight: 600;
}
.kpi-tile strong {
  display: block;
  margin-top: 5px;
  font-size: 18px;
  font-weight: 800;
  color: var(--ink);
  letter-spacing: -0.02em;
  overflow-wrap: anywhere;
}
.kpi-tile--amount strong { color: var(--gas-amount); }
.kpi-tile--cng strong { color: #057a55; }
.kpi-tile--lng strong { color: var(--gas-lng); }
.kpi-tile small { font-size: 11px; font-weight: 600; color: var(--muted); }

.summary-dl {
  margin: 0;
  font-size: 12.5px;
  border-top: 1px solid #eef2f8;
}
.summary-dl > div {
  display: flex;
  justify-content: space-between;
  align-items: baseline;
  gap: 12px;
  padding: 9px 0;
  border-bottom: 1px solid #f2f5fa;
}
.summary-dl dt { color: var(--muted); flex-shrink: 0; font-size: 12px; }
.summary-dl dd { margin: 0; color: var(--ink); font-weight: 600; text-align: right; overflow-wrap: anywhere; }

@media (max-width: 340px) {
  .filter-label > span { display: none; }
  select { max-width: 138px; padding-inline: 6px; }
  .shift-action-grid { gap: 8px; }
  .shift-action-grid .van-button { padding-inline: 8px; font-size: 12px; }
}
</style>
