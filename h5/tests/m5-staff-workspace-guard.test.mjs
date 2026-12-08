import { test } from 'node:test'
import assert from 'node:assert/strict'
import { createStaffWorkspaceGuard, staffWorkspaceMessage } from '../src/utils/staff-workspace-guard.js'
function fixture() {
  let token = 'owner-A', invalidations = 0
  const guard = createStaffWorkspaceGuard({ getItem: () => token }, () => invalidations++)
  return { guard, set: value => { token = value }, invalidations: () => invalidations }
}
test('transport errors use business wording without claiming a write failed finally', () => { assert.match(staffWorkspaceMessage({ code: 'ERR_NETWORK', message: 'Network Error' }), /网络异常/); for (const code of ['ECONNABORTED', 'ETIMEDOUT']) assert.match(staffWorkspaceMessage({ code }), /结果未确认/); assert.equal(staffWorkspaceMessage({ isAxiosError: true, message: 'Request failed' }), '工作台请求失败，请刷新重试') })
test('fresh identity and business rejections retain their explanatory message', () => { assert.equal(staffWorkspaceMessage(new Error('绑定已变更')), '绑定已变更'); assert.equal(staffWorkspaceMessage(null, '结果未确认'), '结果未确认') })
test('missing initial identity fails closed', () => assert.throws(() => createStaffWorkspaceGuard({ getItem: () => null })))
test('all requests retain captured owner', () => { const f = fixture(); assert.equal(f.guard.authorize(), 'owner-A'); f.set('owner-B'); assert.throws(() => f.guard.authorize()); assert.equal(f.invalidations(), 1) })
test('latest load alone may render success error or finally', () => { const { guard } = fixture(); const old = guard.next(), fresh = guard.next(); assert.equal(guard.current(old), false); assert.equal(guard.current(fresh), true) })
test('unmount rejects late continuations and writes', () => { const { guard } = fixture(), ticket = guard.next(); guard.close(); assert.equal(guard.current(ticket), false); assert.throws(() => guard.authorize()); assert.throws(() => guard.next()) })
test('identity switch poisons even if switched back', () => { const f = fixture(), ticket = f.guard.next(); f.guard.storageChanged({ key: 'h5_token', newValue: 'owner-B' }); assert.equal(f.guard.current(ticket), false); f.set('owner-A'); assert.throws(() => f.guard.assertCurrent()); assert.equal(f.invalidations(), 1) })
test('storage clear invalidates while unrelated key does not', () => { const f = fixture(), ticket = f.guard.next(); f.guard.storageChanged({ key: 'unrelated', newValue: 'x' }); assert.equal(f.guard.current(ticket), true); f.guard.storageChanged({ key: null }); assert.equal(f.guard.current(ticket), false) })
test('confirmation continuation cannot send after owner changes', async () => { const f = fixture(), ticket = f.guard.next(); let sent = 0, resolve; const confirmation = new Promise(r => { resolve = r }); const task = (async () => { await confirmation; if (f.guard.current(ticket)) { f.guard.assertCurrent(); sent++ } })(); f.set('owner-B'); resolve(true); await task; assert.equal(sent, 0) })
test('closed page rejects a late 401 before a new owner can be cleared', () => { const f = fixture(); f.guard.close(); f.set('owner-B'); assert.throws(() => f.guard.assertCurrent()); assert.equal(f.invalidations(), 0) })
