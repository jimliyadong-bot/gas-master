// Durable ADMIN retry commands only. No session/CSRF tokens, amount, or channel facts.
// Callers must pin authenticated page identity and hold the same Web Lock across query/write/POST.
const keyPattern = /^[0-9a-f]{32}$/
const invalid = () => new Error('退款重试记录异常，请保留原记录，不得重新生成请求标识')
function owner(context) {
  const actorId = context?.actorId
  if (typeof actorId !== 'string' || !/^[1-9][0-9]{0,18}$/.test(actorId)
    || (actorId.length === 19 && actorId > '9223372036854775807')
    || typeof context?.orderNo !== 'string' || !/^[A-Za-z0-9_-]{1,64}$/.test(context.orderNo)) throw invalid()
  return { actorId, orderNo: context.orderNo }
}
export function adminRefundAttemptKey(context) {
  const scope = owner(context)
  return `gas:m4:admin-refund-attempt:${scope.actorId}:${scope.orderNo}`
}
function validReason(reason) {
  return typeof reason === 'string' && reason.trim().length > 0 && reason.length <= 255
    && !/[\u0000-\u001f\u007f-\u009f]/.test(reason)
}
function generateKey() {
  const bytes = new Uint8Array(16)
  globalThis.crypto.getRandomValues(bytes)
  return Array.from(bytes, value => value.toString(16).padStart(2, '0')).join('')
}
export function loadAdminRefundAttempt(storage, context) {
  const scope = owner(context)
  const raw = storage.getItem(adminRefundAttemptKey(scope))
  if (raw === null) return null
  let saved
  try { saved = JSON.parse(raw) } catch (_) { throw invalid() }
  if (!saved || Object.keys(saved).sort().join(',') !== 'actorId,orderNo,reason,requestKey,version'
    || saved.version !== 1 || saved.actorId !== scope.actorId || saved.orderNo !== scope.orderNo
    || typeof saved.requestKey !== 'string' || !keyPattern.test(saved.requestKey) || !validReason(saved.reason)) throw invalid()
  return Object.freeze(saved)
}
function persist(storage, scope, requestKey, reason) {
  const saved = { version: 1, ...scope, requestKey, reason }
  const raw = JSON.stringify(saved)
  const key = adminRefundAttemptKey(scope)
  storage.setItem(key, raw)
  if (storage.getItem(key) !== raw) throw new Error('退款请求未可靠保存，禁止提交；请保留原记录')
  return Object.freeze(saved)
}
export function retainAdminRefundAttempt(storage, context, reason, createKey = generateKey) {
  const scope = owner(context)
  const existing = loadAdminRefundAttempt(storage, scope)
  if (existing) {
    if (existing.reason !== reason) throw new Error('原请求结果尚未确认，只能按原请求标识和原因重试')
    return existing
  }
  if (!validReason(reason)) throw invalid()
  const requestKey = createKey()
  if (typeof requestKey !== 'string' || !keyPattern.test(requestKey)) throw invalid()
  return persist(storage, scope, requestKey, reason)
}
// The controller must query this exact key under the same Web Lock and obtain explicit user confirmation.
// The summary is NOT authority; server-side authorization and financial guards still run on POST.
export function replaceFailedAdminRefundAttempt(storage, context, expected, summary, reason, createKey = generateKey) {
  const scope = owner(context)
  const current = loadAdminRefundAttempt(storage, scope)
  if (!current || expected?.version !== 1 || expected.actorId !== scope.actorId || expected.orderNo !== scope.orderNo
    || current.requestKey !== expected.requestKey || current.reason !== expected.reason
    || summary?.orderNo !== scope.orderNo || summary.orderStatus !== 'PAID' || summary.canApply !== true
    || typeof summary.requested?.refundNo !== 'string' || !summary.requested.refundNo
    || summary.requested.status !== 'FAILED' || summary.requested.orderStatus !== 'PAID' || summary.requested.reviewRequired !== false
    || summary.latest?.refundNo !== summary.requested.refundNo || summary.latest.status !== 'FAILED'
    || summary.latest.orderStatus !== 'PAID' || summary.latest.reviewRequired !== false) throw invalid()
  if (!validReason(reason)) throw invalid()
  const requestKey = createKey()
  if (typeof requestKey !== 'string' || !keyPattern.test(requestKey) || requestKey === current.requestKey) throw invalid()
  // Never remove the previous entry first. Failed write/readback must not trigger POST or cleanup.
  return persist(storage, scope, requestKey, reason)
}
// No reset/clear API. Empty GET, timeout, and canApply alone never prove a final failure.
