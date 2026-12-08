// Retry command only: never persist JWT, payment routes, amount or channel results.
// Context must come from the authenticated page identity, not from arbitrary form fields.
// This is not a cross-tab lock or server authorization. The UI must pin identity and serialize writes.
const requestKeyPattern = /^[0-9a-f]{32}$/
function scope(context) {
  const id = context?.memberId
  if ((typeof id === 'number' && !Number.isSafeInteger(id)) ||
      !['string', 'number'].includes(typeof id) || !/^[1-9]\d{0,18}$/.test(String(id)) ||
      typeof context?.orderNo !== 'string' || !context.orderNo.trim() || context.orderNo.length > 64 ||
      /[\x00-\x1f\x7f-\x9f]/.test(context.orderNo)) throw new Error('退款重试身份或订单不合法')
  return { memberId: String(id), orderNo: context.orderNo }
}
function storageKey(context) {
  const owner = scope(context)
  return `gas:m4:refund-attempt:${owner.memberId}:${encodeURIComponent(owner.orderNo)}`
}
function validReason(reason) {
  return typeof reason === 'string' && reason.trim().length > 0 && reason.length <= 255 &&
    !/[\x00-\x1f\x7f-\x9f]/.test(reason)
}
function generateKey() {
  const bytes = new Uint8Array(16)
  globalThis.crypto.getRandomValues(bytes) // Fail closed when secure randomness is unavailable.
  return Array.from(bytes, b => b.toString(16).padStart(2, '0')).join('')
}
export function loadRefundAttempt(storage, context) {
  const owner = scope(context)
  const raw = storage.getItem(storageKey(owner))
  if (raw === null) return null
  let saved
  try { saved = JSON.parse(raw) } catch { throw new Error('退款重试记录损坏，暂不提交；请保留记录核查') }
  if (!saved || Object.keys(saved).sort().join(',') !== 'memberId,orderNo,reason,requestKey,version' ||
      saved.version !== 1 || saved.memberId !== owner.memberId || saved.orderNo !== owner.orderNo ||
      typeof saved.requestKey !== 'string' || !requestKeyPattern.test(saved.requestKey) || !validReason(saved.reason)) {
    throw new Error('退款重试记录不匹配，暂不提交；请保留记录核查')
  }
  return Object.freeze(saved)
}
export function retainRefundAttempt(storage, context, reason, createKey = generateKey) {
  const existing = loadRefundAttempt(storage, context)
  if (existing) {
    if (existing.reason !== reason) throw new Error('原退款提交结果尚未确认，只能按原原因和请求标识重试')
    return existing
  }
  if (!validReason(reason)) throw new Error('退款原因须为1至255个字符且不能包含控制字符')
  const requestKey = createKey()
  if (typeof requestKey !== 'string' || !requestKeyPattern.test(requestKey)) throw new Error('无法生成安全的退款请求标识')
  const saved = { version: 1, ...scope(context), requestKey, reason }
  const raw = JSON.stringify(saved)
  storage.setItem(storageKey(context), raw)
  if (storage.getItem(storageKey(context)) !== raw) throw new Error('退款请求记录未可靠保存，暂不提交')
  return Object.freeze(saved)
}
// Explicit new attempt only after the caller queried this exact key under the same browser lock.
// A summary is not an authorization token: the server rechecks all facts on POST.
export function replaceFailedRefundAttempt(storage, context, expected, summary, reason, createKey = generateKey) {
  const current = loadRefundAttempt(storage, context)
  if (!current || current.requestKey !== expected?.requestKey || current.reason !== expected?.reason ||
      summary?.orderNo !== current.orderNo || summary.orderStatus !== 'PAID' || summary.canApply !== true ||
      !summary.requested?.refundNo || summary.requested.status !== 'FAILED' ||
      summary.requested.orderStatus !== 'PAID' || summary.requested.reviewRequired !== false ||
      summary.latest?.refundNo !== summary.requested.refundNo || summary.latest.status !== 'FAILED' ||
      summary.latest.orderStatus !== 'PAID' || summary.latest.reviewRequired !== false) {
    throw new Error('原请求尚未确认终态失败或订单仍被阻塞，不能创建新退款请求')
  }
  if (!validReason(reason)) throw new Error('退款原因不合法')
  const requestKey = createKey()
  if (typeof requestKey !== 'string' || !requestKeyPattern.test(requestKey) || requestKey === current.requestKey) {
    throw new Error('无法生成新的安全退款请求标识')
  }
  const next = { version: 1, ...scope(context), requestKey, reason }
  const raw = JSON.stringify(next)
  storage.setItem(storageKey(context), raw)
  if (storage.getItem(storageKey(context)) !== raw) throw new Error('新退款请求未可靠保存，暂不提交')
  return Object.freeze(next)
}
// No automatic clear/reset: null GET results, timeouts and canApply alone are not finality evidence.
