<template>
  <div class="app-page">
    <van-nav-bar title="员工工作台" left-arrow @click-left="$router.push('/index')" />

    <section class="staff-hero" :class="{ 'staff-hero--active': work?.myShift, 'staff-hero--other': work && !work.myShift && work.activeShift }">
      <div class="staff-hero__glow" aria-hidden="true"></div>
      <div class="staff-hero__top">
        <div class="staff-hero__eyebrow">
          <AppIcon name="staff" :size="14" />
          <span>STAFF WORKSPACE</span>
        </div>
        <van-button size="small" class="hero-refresh-btn" :loading="loading" :disabled="operating" @click="load">刷新工作台</van-button>
      </div>
      <h1>{{ work?.stationName || '员工工作台' }}</h1>
      <p class="staff-hero__desc">本站待办跨班保留；新班次需重新扫码核验，不继承旧班凭据。</p>
      <div v-if="work" class="staff-status-row">
        <span class="shift-pill" :class="{ 'shift-pill--mine': work.myShift, 'shift-pill--other': !work.myShift && work.activeShift }">
          <i class="shift-dot" aria-hidden="true"></i>
          {{ work.myShift ? '本人当班' : work.activeShift ? '他人当班' : '无人当班' }}
        </span>
        <span class="staff-account-chip">{{ work.staffName }}</span>
      </div>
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
        <van-button block round plain type="warning" :disabled="busy" @click="onEnd">结束当班并生成汇总</van-button>
      </div>

      <van-cell-group inset title="班次概览">
        <van-cell title="所属站点" :value="work.stationName" />
        <van-cell title="当前账号" :value="work.staffName" />
        <van-cell v-if="work.role === 'STATION_ADMIN'" title="本站采购与库存（无需当班）" is-link @click="$router.push('/manager')" />
        <van-cell title="当班状态" :value="work.myShift ? '本人当班' : work.activeShift ? '他人当班' : '无人当班'" />
        <van-cell v-if="work.activeShift" title="当班人 / 开班时间" :label="work.activeShift.startedAt" :value="work.activeShift.staffName" />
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
            <select v-model="status" :disabled="busy" @change="pendingPage = 1; load()">
              <option value="PAID">已付款待核销</option>
              <option value="WAIT_CONFIRM">待司机确认</option>
              <option value="WAIT_PAY">待付款</option>
              <option value="REFUNDING">退款处理中</option>
              <option value="ALL">全部未完成</option>
            </select>
          </label>
        </div>
        <p class="hint">列表不是核销凭据。预计量仅供参考，实际量由当班员工确认；待确认、待付款及退款中订单不可核销。</p>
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
        <div class="pager">
          <van-button size="small" :disabled="busy || pendingPage <= 1" @click="pendingPage--; load()">待办上一页</van-button>
          <span>第 {{ pendingPage }} 页</span>
          <van-button size="small" :disabled="busy || pendingPage * 20 >= pending.total" @click="pendingPage++; load()">待办下一页</van-button>
        </div>
      </section>

      <section class="workspace-card" data-testid="shift-history">
        <div class="card-header">
          <div>
            <h2>本人历史班次</h2>
            <small>本站 · 共 {{ history.total }} 班</small>
          </div>
        </div>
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
        <div class="pager">
          <van-button size="small" :disabled="busy || historyPage <= 1" @click="historyPage--; load()">历史上一页</van-button>
          <span>第 {{ historyPage }} 页</span>
          <van-button size="small" :disabled="busy || historyPage * 20 >= history.total" @click="historyPage++; load()">历史下一页</van-button>
        </div>
      </section>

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

        <dl class="summary-dl">
          <div><dt>班次 / 操作人</dt><dd>{{ summary.shiftId }} / {{ summary.staffName }}</dd></div>
          <div><dt>开始 / 结束</dt><dd>{{ summary.startedAt }} / {{ summary.endedAt || '当班中' }}</dd></div>
          <div><dt>代下单数（含未完成）</dt><dd>{{ summary.proxyCount }}</dd></div>
          <div><dt>已完成核销数</dt><dd>{{ summary.redeemCount }}</dd></div>
          <div><dt>CNG 确认量</dt><dd>{{ summary.cngVolume }} m³</dd></div>
          <div><dt>LNG 确认量</dt><dd>{{ summary.lngVolume }} kg</dd></div>
          <div><dt>本班核销订单原实付</dt><dd>¥{{ summary.completedPayAmount }}</dd></div>
          <template v-if="!summary.active">
            <div><dt>交班操作人</dt><dd>{{ summary.endedBy }}</dd></div>
            <div><dt>强制交班原因</dt><dd>{{ summary.endReason || '—（正常交班）' }}</dd></div>
          </template>
        </dl>
        <p class="hint">金额按本班完成核销的订单原实付统计，不是支付日收款、渠道到账或全站营业额。CNG、LNG分别汇总；已交班使用交班时保存的摘要。</p>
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

const work = ref(null), pending = ref({ rows: [], total: 0 }), history = ref({ rows: [], total: 0 }), summary = ref(null)
const loading = ref(false), operating = ref(false), error = ref(''), operationError = ref(''), forceReason = ref('')
const status = ref('PAID'), pendingPage = ref(1), historyPage = ref(1)
const busy = computed(() => loading.value || operating.value)
const labels = { PAID: '已付款待核销', WAIT_CONFIRM: '待司机确认', WAIT_PAY: '待付款', REFUNDING: '退款处理中，禁止核销' }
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
.staff-hero {
  position: relative;
  overflow: hidden;
  margin: 12px 16px 14px;
  padding: 18px 18px 16px;
  border-radius: 22px;
  color: #ffffff;
  background: linear-gradient(135deg, #1b3147 0%, #2b4c6b 100%);
  box-shadow: 0 12px 28px rgba(27, 49, 71, 0.24);
}
.staff-hero--active {
  background: linear-gradient(135deg, #06392f 0%, #0d7a62 100%);
  box-shadow: 0 12px 28px rgba(9, 92, 74, 0.28);
}
.staff-hero--other {
  background: linear-gradient(135deg, #6e3d0a 0%, #b86a14 100%);
  box-shadow: 0 12px 28px rgba(140, 77, 10, 0.24);
}
.staff-hero__glow {
  position: absolute;
  top: -36px;
  right: -24px;
  width: 140px;
  height: 140px;
  border-radius: 50%;
  background: radial-gradient(circle, rgba(255, 255, 255, 0.16) 0%, transparent 72%);
  pointer-events: none;
}
.staff-hero__top {
  position: relative;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
.staff-hero__eyebrow {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 10px;
  font-weight: 700;
  letter-spacing: 0.14em;
  color: rgba(255, 255, 255, 0.8);
}
.hero-refresh-btn {
  height: 30px;
  min-height: 30px;
  padding: 0 11px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.16);
  border: 1px solid rgba(255, 255, 255, 0.26);
  color: #ffffff;
  font-size: 11px;
  font-weight: 600;
  box-shadow: none;
}
.staff-hero h1 {
  position: relative;
  margin: 10px 0 4px;
  font-size: 20px;
  font-weight: 800;
  letter-spacing: -0.02em;
  overflow-wrap: anywhere;
}
.staff-hero__desc {
  position: relative;
  font-size: 11.5px;
  line-height: 1.6;
  color: rgba(255, 255, 255, 0.8);
}
.staff-status-row {
  position: relative;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
  margin-top: 14px;
  padding-top: 12px;
  border-top: 1px solid rgba(255, 255, 255, 0.16);
}
.shift-pill {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 10px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.16);
  color: #ffffff;
  font-size: 11px;
  font-weight: 700;
}
.shift-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: #cbd5e1;
}
.shift-pill--mine .shift-dot {
  background: #5ef2be;
  box-shadow: 0 0 0 3px rgba(94, 242, 190, 0.28);
}
.shift-pill--other .shift-dot {
  background: #fcd34d;
  box-shadow: 0 0 0 3px rgba(252, 211, 77, 0.28);
}
.staff-account-chip {
  font-size: 11px;
  font-weight: 600;
  color: rgba(255, 255, 255, 0.9);
}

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
  background: linear-gradient(135deg, #129c7c 0%, #0a6d57 100%) !important;
  box-shadow: var(--shadow-staff) !important;
}
.staff-outline-btn {
  background: var(--staff-soft) !important;
  border-color: var(--staff-border) !important;
  color: var(--staff-deep) !important;
}

.workspace-card {
  margin: 14px 16px;
  padding: 16px;
  background: var(--surface);
  border: 1px solid rgba(15, 31, 56, 0.06);
  border-radius: 18px;
  box-shadow: var(--shadow-sm);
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
  padding: 13px 14px;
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
.row-top strong { font-size: 13px; font-weight: 700; color: var(--ink); }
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
  margin-top: 9px;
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
  padding: 12px;
  border-radius: 13px;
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
  .shift-action-grid { grid-template-columns: 1fr; }
}
</style>
