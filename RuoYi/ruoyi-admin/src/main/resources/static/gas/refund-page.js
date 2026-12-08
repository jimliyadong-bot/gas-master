import { openAdminRefundApi } from './refund-api.js'
import { createAdminRefundFlow } from './refund-flow.js'

const root = document.getElementById('refund-page')
const element = id => document.getElementById(id)
const actorId = root.dataset.actorId, orderNo = root.dataset.orderNo, basePath = root.dataset.basePath
const input = element('order-input'), reason = element('refund-reason'), message = element('refund-message')
const refresh = element('refresh-refund'), apply = element('apply-refund'), anew = element('new-refund')
const dialog = element('refund-confirm')
let active = true, busy = false, generation = 0, api, flow, view = null
const current = () => active && root.isConnected && root.dataset.actorId === actorId
  && root.dataset.orderNo === orderNo && input.value === orderNo
const amount = value => value === null ? '—' : '¥' + Number(value).toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
function gates() {
  if (!view) return { original: false, replacement: false }
  const { attempt, summary: s } = view
  const held = s.latest?.reviewRequired || s.requested?.reviewRequired
  const paid = s.orderStatus === 'PAID' && s.canApply === true && !held
  return {
    original: paid && s.requested === null && (!s.latest || s.latest.status === 'FAILED'),
    replacement: paid && !!attempt && s.requested?.status === 'FAILED' && s.latest?.status === 'FAILED'
      && s.requested.refundNo === s.latest.refundNo
  }
}
function controls() {
  const enabled = current() && !busy && !!flow
  const writable = enabled && api.canSubmit && typeof navigator.locks?.request === 'function' && typeof dialog.showModal === 'function'
  const gate = gates()
  refresh.disabled = !enabled
  apply.disabled = !writable || !gate.original
  anew.disabled = !writable || !gate.replacement
  reason.disabled = !writable || (!gate.original && !gate.replacement)
  reason.readOnly = !!view?.attempt && !gate.replacement
  apply.textContent = view?.attempt ? '按原标识重试原申请' : '确认全额退款'
}
function invalidate() {
  active = false; generation++; busy = false
  flow?.close(); api?.close(); controls()
  message.textContent = '页面上下文已失效，请查询订单重新载入。原请求已保留；已受理的退款不会因此撤销。'
}
function present(result) {
  view = result
  const s = result.summary
  element('pay-amount').textContent = amount(s.payAmount)
  element('request-key').textContent = result.attempt?.requestKey ?? '—'
  if (result.attempt) reason.value = result.attempt.reason
  const latest = s.latest
  element('refund-state').textContent = latest?.reviewRequired || s.requested?.reviewRequired ? '需人工核查，禁止发起新退款'
    : latest?.status === 'SUCCESS' && s.orderStatus === 'REFUNDED' ? '退款成功'
      : s.orderStatus === 'REFUNDING' || latest?.status === 'PROCESSING' ? '退款处理中，禁止核销；请刷新状态'
        : result.attempt && s.requested === null ? '原请求结果待确认'
          : latest?.status === 'FAILED' ? '已确认最终未退'
            : s.orderStatus === 'PAID' ? '尚无退款记录（不证明没有在途请求）' : '当前订单不可申请退款'
  message.textContent = api.canSubmit && typeof navigator.locks?.request === 'function'
    ? '状态已刷新。退款受理不等于到账；未知结果不得换请求标识。'
    : '当前仅允许查询：缺少页面安全令牌或浏览器安全锁。请保留原记录，从后台首页重新进入或使用支持的浏览器。'
}
function confirm(snapshot, signal) {
  if (!current() || signal.aborted) return Promise.resolve(false)
  element('confirm-copy').textContent = `订单：${snapshot.orderNo}\n原实付金额（提示）：${amount(snapshot.summary.payAmount)}\n操作：${snapshot.newAfterFailure ? '最终未退后创建新尝试' : snapshot.attempt ? '按原标识和原原因重试' : '首次申请'}\n原因：${snapshot.reason}`
  return new Promise(resolve => {
    let done = false
    const finish = accepted => {
      if (done) return
      done = true
      signal.removeEventListener('abort', cancel)
      dialog.removeEventListener('cancel', escape); dialog.removeEventListener('close', cancel)
      element('confirm-yes').removeEventListener('click', accept); element('confirm-no').removeEventListener('click', cancel)
      if (dialog.open) dialog.close()
      resolve(accepted && current() && !signal.aborted)
    }
    const cancel = () => finish(false), accept = () => finish(true)
    const escape = event => { event.preventDefault(); cancel() }
    signal.addEventListener('abort', cancel, { once: true })
    dialog.addEventListener('cancel', escape); dialog.addEventListener('close', cancel)
    element('confirm-yes').addEventListener('click', accept); element('confirm-no').addEventListener('click', cancel)
    try { dialog.showModal(); if (!current() || signal.aborted) cancel() }
    catch (_) { finish(false) }
  })
}
async function run(action) {
  if (!current() || busy || !flow) return
  const own = ++generation
  busy = true; controls()
  try {
    await action()
  } catch (_) {
    if (current() && own === generation) {
      view = null // Never leave a prior writable summary enabled after an uncertain response.
      message.textContent = '当前结果未确认。请保留原请求标识和原原因，刷新状态；不要清理记录或改键重试。'
    }
  } finally {
    if (current() && own === generation) { busy = false; controls() }
  }
}
async function inspect() {
  const own = generation, result = await flow.inspect()
  if (current() && own === generation) present(result)
}
refresh.addEventListener('click', () => run(inspect))
function submit(replacement) {
  const gate = gates()
  if (replacement ? !gate.replacement : !gate.original) return
  const capturedReason = reason.value
  if (!capturedReason.trim() || capturedReason.length > 255 || /[\u0000-\u001f\u007f-\u009f]/.test(capturedReason)) {
    message.textContent = '请填写1—255字符的单行退款原因，不得包含控制字符。'
    return
  }
  return run(async () => {
    const own = generation
    const result = await flow.submit(capturedReason, { newAfterFailure: replacement })
    if (!current() || own !== generation) return
    if (!result.cancelled) await inspect() // Only a fresh status query drives the displayed outcome.
  })
}
apply.addEventListener('click', () => submit(false)); anew.addEventListener('click', () => submit(true))
input.addEventListener('input', () => { if (orderNo && input.value !== orderNo) invalidate() })
window.addEventListener('pagehide', invalidate)
window.addEventListener('beforeunload', invalidate)
new MutationObserver(invalidate).observe(root, { attributes: true, attributeFilter: ['data-actor-id', 'data-order-no', 'data-base-path'] })
async function start() {
  if (!orderNo) { message.textContent = '请输入订单号查询。'; return }
  try {
    api = await openAdminRefundApi({ expectedActorId: actorId, csrfToken: document.querySelector('meta[name="csrf-token"]')?.content,
      basePath, isCurrent: current })
    if (!current()) { api.close(); return }
    flow = createAdminRefundFlow({ storage: window.localStorage, locks: navigator.locks, api, context: { actorId, orderNo },
      assertPage: () => { if (!current()) throw new Error('页面已失效') }, confirm })
    await run(inspect)
  } catch (_) {
    if (current()) { message.textContent = '无法安全加载退款页面，请保留原记录并从后台首页重新进入。'; controls() }
  }
}
start()
