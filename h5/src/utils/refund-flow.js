import { loadRefundAttempt, retainRefundAttempt, replaceFailedRefundAttempt } from './refund-attempt.js'

// Internal page adapter. query/apply resolve unwrapped response.data, and must use the supplied
// pinned identity in the HTTP interceptor (never a global-current-token fallback).
// assertPage must reject after unmount or a route change; no global-current-token fallback is safe.
export function createRefundFlow({ storage, locks, identity, context, assertPage, query, apply }) {
  const owner = Object.freeze({ memberId: context.memberId, orderNo: context.orderNo })
  const assertCurrent = () => { identity.assertCurrent(); assertPage(owner) }
  const locked = async action => {
    assertCurrent()
    if (!locks?.request) throw new Error('当前浏览器不支持安全退款提交，请更新浏览器或联系站点')
    const name = `gas:m4:refund:${String(owner.memberId)}:${encodeURIComponent(owner.orderNo)}`
    return locks.request(name, { mode: 'exclusive' }, async () => {
      assertCurrent() // May have waited for another tab while the route/account changed.
      return action()
    })
  }
  const inspectLocked = async () => {
    const attempt = loadRefundAttempt(storage, owner)
    const summary = await query(owner.orderNo, attempt?.requestKey, identity)
    assertCurrent()
    if (summary?.orderNo !== owner.orderNo) throw new Error('退款查询订单不匹配')
    if (JSON.stringify(loadRefundAttempt(storage, owner)) !== JSON.stringify(attempt)) throw new Error('退款记录已变化，请重新查询')
    return { attempt, summary }
  }
  return {
    // Read-only fallback preserves ordinary M3 viewing on browsers without Web Locks.
    // It never creates/replaces a command; changed storage during the read is rejected.
    async inspect() {
      assertCurrent()
      return locks?.request ? locked(inspectLocked) : inspectLocked()
    },
    submit(reason, { newAfterFailure = false } = {}) {
      return locked(async () => {
        const { attempt, summary } = await inspectLocked()
        let command
        if (newAfterFailure) {
          command = replaceFailedRefundAttempt(storage, owner, attempt, summary, reason)
        } else if (attempt) {
          command = retainRefundAttempt(storage, owner, reason) // Original command even when requested=null.
        } else {
          if (summary.canApply !== true || summary.orderStatus !== 'PAID') throw new Error('当前订单不能申请退款，请查询状态')
          command = retainRefundAttempt(storage, owner, reason)
        }
        assertCurrent()
        // The saved record contains scope/version; NEVER submit it as the request body.
        const receipt = await apply(owner.orderNo, { requestKey: command.requestKey, reason: command.reason }, identity)
        assertCurrent()
        return { attempt: command, receipt } // Retain even after success; no exception path discards the key.
      })
    }
  }
}
