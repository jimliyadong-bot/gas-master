import { createStationIdentity } from './station-identity.js'

export function staffWorkspaceMessage(error, fallback = '加载失败，请刷新工作台') {
  if (error?.code === 'ERR_NETWORK' || error?.message === 'Network Error') return '网络异常，请恢复连接后刷新工作台'
  if (['ECONNABORTED', 'ETIMEDOUT'].includes(error?.code)) return '请求超时，结果未确认，请刷新工作台核对'
  if (error?.isAxiosError) return '工作台请求失败，请刷新重试'
  return error?.message || fallback
}

// One page lifetime, one captured login identity. Closing never cancels a committed server command.
export function createStaffWorkspaceGuard(storage, onInvalidated = () => {}) {
  const identity = createStationIdentity(storage, onInvalidated)
  let closed = false, generation = 0
  function assertCurrent() {
    if (closed) throw new Error('工作台已关闭，请重新进入')
    identity.assertCurrent()
  }
  return {
    assertCurrent,
    authorize() { assertCurrent(); return identity.authorize() },
    storageChanged(event) { identity.storageChanged(event) },
    next() { assertCurrent(); return ++generation },
    current(ticket) {
      if (closed || ticket !== generation) return false
      try { assertCurrent(); return true } catch { return false }
    },
    close() { closed = true; generation++ }
  }
}
