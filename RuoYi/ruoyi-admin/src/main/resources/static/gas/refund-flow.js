import { adminRefundAttemptKey, loadAdminRefundAttempt, retainAdminRefundAttempt, replaceFailedAdminRefundAttempt } from './refund-attempt.js'

// One pinned API client per flow. The page must close this flow on owner/order/lifecycle changes.
// Browser locks do not replace server authorization, order locks or provider financial idempotence.
export function createAdminRefundFlow({ storage, locks, api, context, assertPage, confirm }) {
  const owner = Object.freeze({ actorId: context?.actorId, orderNo: context?.orderNo })
  const lockName = adminRefundAttemptKey(owner) + ':lock'
  if (!api || api.actorId !== owner.actorId || typeof api.query !== 'function' || typeof api.apply !== 'function'
    || typeof api.close !== 'function' || typeof assertPage !== 'function' || typeof confirm !== 'function') throw new Error('退款页面上下文不完整')
  let closed = false
  const abort = new AbortController()
  let releaseWaiters
  const cancelled = new Promise(resolve => { releaseWaiters = resolve })
  function close() {
    closed = true; releaseWaiters(); abort.abort(); api.close()
  }
  function check() {
    if (closed) throw new Error('退款页面已失效，请保留原请求标识并重新加载')
    try {
      const proof = assertPage(owner) // Synchronous assertion: void or explicit true only.
      if ((proof !== undefined && proof !== true) || api.actorId !== owner.actorId) throw new Error()
    }
    catch (_) { close(); throw new Error('退款页面已失效，请保留原请求标识并重新加载') }
  }
  async function wait(operation) {
    try { const result = await Promise.race([operation, cancelled]); check(); return result }
    catch (error) { check(); throw error }
  }
  function money(value) {
    return (typeof value === 'number' || typeof value === 'string') && /^(0|[1-9][0-9]{0,9})(\.[0-9]{1,2})?$/.test(String(value))
  }
  function summaryCopy(value) {
    if (!value || value.orderNo !== owner.orderNo || typeof value.orderStatus !== 'string'
      || !value.orderStatus || typeof value.canApply !== 'boolean'
      || (value.payAmount !== null && !money(value.payAmount))) throw new Error('退款查询内容不一致，请重新查询')
    function receipt(row) {
      if (row === null) return null
      if (!row || typeof row.refundNo !== 'string' || !row.refundNo || !['PROCESSING', 'SUCCESS', 'FAILED'].includes(row.status)
        || row.orderStatus !== value.orderStatus || typeof row.reviewRequired !== 'boolean' || !money(row.amount) || Number(row.amount) <= 0) throw new Error('退款收据不一致，请重新查询')
      return Object.freeze({ refundNo: row.refundNo, status: row.status, orderStatus: row.orderStatus, reviewRequired: row.reviewRequired, amount: String(row.amount) })
    }
    return Object.freeze({ orderNo: value.orderNo, orderStatus: value.orderStatus, payAmount: value.payAmount === null ? null : String(value.payAmount),
      canApply: value.canApply, latest: receipt(value.latest), requested: receipt(value.requested) })
  }
  const same = (left, right) => JSON.stringify(left) === JSON.stringify(right)
  async function inspectCore() {
    check()
    const attempt = loadAdminRefundAttempt(storage, owner)
    const result = await wait(api.query(owner.orderNo, attempt?.requestKey ?? null))
    check()
    const summary = summaryCopy(result)
    if (!same(attempt, loadAdminRefundAttempt(storage, owner))) throw new Error('退款命令已变化，请重新查询')
    return Object.freeze({ attempt, summary })
  }
  async function locked(action) {
    check()
    if (typeof locks?.request !== 'function') throw new Error('当前浏览器不支持安全退款提交，请使用支持Web Locks的浏览器')
    const result = await wait(locks.request(lockName, { mode: 'exclusive', signal: abort.signal }, async () => { check(); return action() }))
    check()
    return result
  }
  return Object.freeze({
    async inspect() {
      // Read-only fallback cannot generate, replace or send a command.
      const result = typeof locks?.request === 'function' ? await locked(inspectCore) : await inspectCore()
      check(); return result
    },
    submit(reason, { newAfterFailure = false } = {}) {
      return locked(async () => {
        if (api.canSubmit !== true) throw new Error('缺少有效页面安全令牌，禁止提交')
        if (typeof reason !== 'string' || !reason.trim() || reason.length > 255 || /[\u0000-\u001f\u007f-\u009f]/.test(reason)
          || typeof newAfterFailure !== 'boolean') throw new Error('退款原因或操作不合法')
        const before = await inspectCore()
        check() // The caller continuation may resume after a lifecycle microtask closed the flow.
        if (!newAfterFailure && before.attempt && before.attempt.reason !== reason) throw new Error('只能按原原因重试原请求')
        if (!money(before.summary.payAmount) || Number(before.summary.payAmount) <= 0) throw new Error('原付款金额提示不可用，禁止提交')
        // Confirmation has no authority fields or security tokens. The page must display this snapshot as text.
        const decision = await wait(confirm(Object.freeze({ ...owner, reason, newAfterFailure, attempt: before.attempt, summary: before.summary }), abort.signal))
        check()
        if (decision !== true) return Object.freeze({ cancelled: true })
        // A human may take time to confirm. Re-query before changing storage or issuing POST.
        const after = await inspectCore()
        check() // Recheck before any durable creation/replacement, not merely before POST.
        if (!same(before, after)) throw new Error('确认期间退款事实或命令已变化，请重新确认')
        let command
        if (newAfterFailure) {
          command = replaceFailedAdminRefundAttempt(storage, owner, after.attempt, after.summary, reason)
        } else {
          if (!after.attempt && (after.summary.orderStatus !== 'PAID' || after.summary.canApply !== true)) throw new Error('当前订单不能申请退款')
          command = retainAdminRefundAttempt(storage, owner, reason)
        }
        check()
        const receipt = await wait(api.apply(owner.orderNo, { requestKey: command.requestKey, reason: command.reason }))
        check()
        return Object.freeze({ attempt: command, receipt }) // An HTTP receipt is not proof of financial success.
      })
    },
    close // Stops local waits only: an already dispatched financial request is NOT cancelled.
  })
}
