<template>
  <div class="app-page">
    <van-nav-bar title="员工工作台" left-arrow @click-left="$router.push('/index')" />
    <PageIntro icon="staff" tone="green" eyebrow="STAFF WORKSPACE" :title="work?.stationName || '员工工作台'" description="本站待办跨班保留；新班次需重新扫码核验，不继承旧班凭据。" />
    <div class="actions"><van-button block plain :loading="loading" :disabled="operating" @click="load">刷新工作台</van-button></div>
    <van-notice-bar v-if="error || operationError" wrapable :scrollable="false" :text="error || operationError" />
    <template v-if="work">
      <van-cell-group inset>
        <van-cell title="所属站点" :value="work.stationName" />
        <van-cell title="当前账号" :value="work.staffName" />
        <van-cell v-if="work.role === 'STATION_ADMIN'" title="本站采购与库存（无需当班）" is-link @click="$router.push('/manager')" />
        <van-cell title="当班状态" :value="work.myShift ? '本人当班' : work.activeShift ? '他人当班' : '无人当班'" />
        <van-cell v-if="work.activeShift" title="当班人 / 开班时间" :label="work.activeShift.startedAt" :value="work.activeShift.staffName" />
      </van-cell-group>
      <div class="actions" v-if="!work.activeShift">
        <van-button block round type="primary" :disabled="busy" @click="onStart">开始当班</van-button>
      </div>
      <div class="actions" v-if="work.myShift">
        <van-button block round type="primary" :disabled="busy" @click="$router.push('/staff/redeem')">扫码核销</van-button>
        <van-button block round plain type="primary" :disabled="busy" @click="$router.push('/staff/proxy')">扫会员码代下单</van-button>
        <van-button block round plain type="warning" :disabled="busy" @click="onEnd">结束当班并生成汇总</van-button>
      </div>
      <van-notice-bar v-if="!work.myShift" wrapable :scrollable="false" text="非本人当班，仅可查看本人历史班次；不能查看待办、核验或核销。" />
      <template v-if="work.role === 'STATION_ADMIN' && work.activeShift">
        <van-cell-group inset title="站点管理员"><van-field v-model="forceReason" :disabled="busy" type="textarea" maxlength="255" label="强制原因" placeholder="强制交班原因（必填）" /></van-cell-group>
        <div class="actions"><van-button block plain type="danger" :disabled="busy" @click="onForceEnd">强制交班</van-button></div>
      </template>

      <section v-if="work.myShift" class="workspace-card" data-testid="pending-orders">
        <h2>本站待办 <small>共 {{ pending.total }} 单</small></h2>
        <label>订单状态
          <select v-model="status" :disabled="busy" @change="pendingPage = 1; load()">
            <option value="PAID">已付款待核销</option><option value="WAIT_CONFIRM">待司机确认</option>
            <option value="WAIT_PAY">待付款</option><option value="REFUNDING">退款处理中</option><option value="ALL">全部未完成</option>
          </select>
        </label>
        <p class="hint">列表不是核销凭据。预计量仅供参考，实际量由当班员工确认；待确认、待付款及退款中订单不可核销。</p>
        <article v-for="row in pending.rows" :key="row.orderNo" class="pending-row">
          <strong>{{ row.orderNo }}</strong><span>{{ labels[row.status] || row.status }}</span>
          <p>{{ row.gunNo }}号枪 · {{ row.gasType }} · 预计 {{ row.estVolume ?? '—' }} {{ unit(row.gasType) }}</p>
          <p>创建于 {{ row.createdAt }}</p>
        </article>
        <van-empty v-if="!pending.rows.length" description="暂无该状态的本站待办" image-size="64" />
        <div class="pager"><van-button size="small" :disabled="busy || pendingPage <= 1" @click="pendingPage--; load()">待办上一页</van-button><span>第 {{ pendingPage }} 页</span><van-button size="small" :disabled="busy || pendingPage * 20 >= pending.total" @click="pendingPage++; load()">待办下一页</van-button></div>
      </section>

      <section class="workspace-card" data-testid="shift-history">
        <h2>本人历史班次 <small>本站 · 共 {{ history.total }} 班</small></h2>
        <button v-for="row in history.rows" :key="row.shiftId" type="button" class="history-row" :disabled="busy" @click="showSummary(row.shiftId)">
          <strong>班次 {{ row.shiftId }}</strong><span>{{ row.endReason ? '强制交班' : '正常交班' }}</span>
          <p>{{ row.startedAt }} → {{ row.endedAt }}</p><p>核销 {{ row.redeemCount }} 单 · 查看交班摘要 ›</p>
        </button>
        <van-empty v-if="!history.rows.length" description="暂无本人已结束班次" image-size="64" />
        <div class="pager"><van-button size="small" :disabled="busy || historyPage <= 1" @click="historyPage--; load()">历史上一页</van-button><span>第 {{ historyPage }} 页</span><van-button size="small" :disabled="busy || historyPage * 20 >= history.total" @click="historyPage++; load()">历史下一页</van-button></div>
      </section>
      <section v-if="summary" class="workspace-card" data-testid="shift-summary">
        <h2>{{ summary.active ? '本人当前班次 · 实时摘要' : '本人交班摘要 · 已存档' }}</h2>
        <dl>
          <dt>班次 / 操作人</dt><dd>{{ summary.shiftId }} / {{ summary.staffName }}</dd>
          <dt>开始 / 结束</dt><dd>{{ summary.startedAt }} / {{ summary.endedAt || '当班中' }}</dd>
          <dt>代下单数（含未完成）</dt><dd>{{ summary.proxyCount }}</dd>
          <dt>已完成核销数</dt><dd>{{ summary.redeemCount }}</dd>
          <dt>CNG 确认量</dt><dd>{{ summary.cngVolume }} m³</dd>
          <dt>LNG 确认量</dt><dd>{{ summary.lngVolume }} kg</dd>
          <dt>本班核销订单原实付</dt><dd>¥{{ summary.completedPayAmount }}</dd>
          <template v-if="!summary.active"><dt>交班操作人</dt><dd>{{ summary.endedBy }}</dd><dt>强制交班原因</dt><dd>{{ summary.endReason || '—（正常交班）' }}</dd></template>
        </dl>
        <p class="hint">金额按本班完成核销的订单原实付统计，不是支付日收款、渠道到账或全站营业额。CNG、LNG分别汇总；已交班使用交班时保存的摘要。</p>
      </section>
    </template>
  </div>
</template>

<script setup>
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
.workspace-card { margin: 16px; padding: 16px; background: white; border: 1px solid var(--line); border-radius: 16px; }
h2 { font-size: 16px; margin: 0 0 16px; } h2 small { display: block; margin-top: 6px; font-size: 12px; color: var(--muted); font-weight: normal; }
select { margin-left: 8px; max-width: 70%; padding: 8px; border: 1px solid var(--line); border-radius: 8px; background: white; }
.pending-row, .history-row { display: block; width: 100%; text-align: left; padding: 14px 0; border: 0; border-top: 1px solid var(--line); background: none; color: var(--ink); font-size: 12px; overflow-wrap: anywhere; }
.pending-row strong, .history-row strong { display: block; margin-bottom: 6px; } .pending-row span, .history-row span { color: var(--brand-deep); }
p { line-height: 1.7; margin: 6px 0; } .hint { color: var(--muted); font-size: 12px; margin: 12px 0; }
.pager { display: flex; align-items: center; justify-content: space-between; gap: 6px; font-size: 12px; margin-top: 12px; }
dl { font-size: 13px; } dt { color: var(--muted); margin-top: 12px; } dd { margin: 5px 0; overflow-wrap: anywhere; }
</style>
