// Internal management-page transport. Never persist/log either CSRF token.
// Caller owns durable financial commands: errors never mean a refund failed finally.
const keyPattern = /^[0-9a-f]{32}$/
const controls = /[\u0000-\u001f\u007f-\u009f]/
const identity = value => typeof value === 'string' && /^[1-9][0-9]{0,18}$/.test(value)
  && (value.length < 19 || value <= '9223372036854775807')
const fail = () => new Error('退款请求结果未确认，请保留原请求标识并刷新状态')

export async function openAdminRefundApi({ expectedActorId, csrfToken, basePath = '',
  fetchImpl = globalThis.fetch, isCurrent = () => true } = {}) {
  if (!identity(expectedActorId) || typeof fetchImpl !== 'function' || typeof isCurrent !== 'function') throw fail()
  if (typeof basePath !== 'string' || !/^(\/[A-Za-z0-9_.-]+)*\/?$/.test(basePath)
    || basePath.split('/').some(part => part === '.' || part === '..')) throw fail()
  const origin = globalThis.location?.origin
  if (typeof origin !== 'string' || !/^https?:\/\//.test(origin) || new URL(origin).origin !== origin) throw fail()
  // Resolve against the real page origin, never document.baseURI (which can be changed by a base element).
  const root = new URL(basePath.replace(/\/$/, '') + '/gas/refund', origin).href
  const canSubmit = typeof csrfToken === 'string' && csrfToken.length > 0 && csrfToken.length <= 512
    && !/\s/.test(csrfToken) && !controls.test(csrfToken)
  let closed = false
  function check() {
    let current = false
    try { current = isCurrent() === true } catch (_) { /* Treat a failed page guard as invalidation. */ }
    if (closed || !current) {
      closed = true
      throw new Error('退款页面上下文已变化，请重新加载并保留原请求标识')
    }
  }
  async function request(url, method, headers, body) {
    check()
    let response, result
    try {
      response = await fetchImpl(url, {
        method, credentials: 'same-origin', redirect: 'error', cache: 'no-store',
        headers: { Accept: 'application/json', 'X-Requested-With': 'XMLHttpRequest', ...headers },
        ...(body === undefined ? {} : { body: JSON.stringify(body) })
      })
      check()
      if (!response.ok) throw fail()
      result = await response.json()
      check()
    } catch (_) {
      check()
      throw fail() // Do not expose raw transport/server errors or retry automatically.
    }
    if (!result || result.code !== 0 || !result.data || typeof result.data !== 'object' || Array.isArray(result.data)) throw fail()
    return result.data
  }
  const context = await request(root + '/context', 'GET', {})
  if (!identity(context.actorId) || context.actorId !== expectedActorId || !keyPattern.test(context.csrfToken)
    || typeof context.csrfToken !== 'string') throw fail()
  // Fixed for this page instance. Never bootstrap a replacement after a rejection or re-authentication.
  const boundHeaders = Object.freeze({ 'X-Refund-Actor': expectedActorId, 'X-Refund-Context': context.csrfToken })
  function orderUrl(orderNo) {
    if (typeof orderNo !== 'string' || !/^[A-Za-z0-9_-]{1,64}$/.test(orderNo)) throw fail()
    return root + '/order/' + encodeURIComponent(orderNo)
  }
  return Object.freeze({
    actorId: expectedActorId,
    canSubmit,
    async query(orderNo, requestKey = null) {
      check()
      if (requestKey !== null && (typeof requestKey !== 'string' || !keyPattern.test(requestKey))) throw fail()
      const url = orderUrl(orderNo) + (requestKey === null ? '' : '?requestKey=' + encodeURIComponent(requestKey))
      return request(url, 'GET', boundHeaders)
    },
    async apply(orderNo, command) {
      check()
      if (!canSubmit) throw new Error('缺少页面安全令牌，请从后台首页重新进入；保留原退款请求标识')
      if (!command || typeof command !== 'object' || Array.isArray(command)
        || Object.keys(command).sort().join(',') !== 'reason,requestKey') throw fail()
      const { requestKey, reason } = command
      if (typeof requestKey !== 'string' || !keyPattern.test(requestKey)
        || typeof reason !== 'string' || !reason.trim() || reason.length > 255 || controls.test(reason)) throw fail()
      return request(orderUrl(orderNo), 'POST', {
        ...boundHeaders, 'Content-Type': 'application/json', 'X-CSRF-Token': csrfToken
      }, { requestKey, reason })
    },
    close() { closed = true }
  })
}
