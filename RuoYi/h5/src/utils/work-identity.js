export function workIdentityKey(me) {
  const id = value => /^[1-9][0-9]{0,18}$/.test(String(value ?? ''))
  if (!me?.phoneBound || !['STAFF', 'STATION_ADMIN'].includes(me.role)
      || ![me.memberId, me.bindingId, me.authVersion, me.stationId].every(id)) {
    throw new Error('工作身份不完整，请重新授权')
  }
  return `h5v1:${me.memberId}:${me.bindingId}:${me.authVersion}:${me.stationId}`
}

// Different identity versions must never inherit an unknown write. Preserve the original record.
export function assertNoPriorWorkDraft(storage, prefix, currentKey, memberId) {
  for (let i = 0; i < storage.length; i++) {
    const key = storage.key(i)
    if (!key?.startsWith(prefix) || key === currentKey) continue
    const suffix = key.slice(prefix.length)
    if (suffix.startsWith('h5v1:') && !suffix.startsWith(`h5v1:${memberId}:`)) continue
    if (suffix.startsWith('h5v1:') && suffix.split(':').slice(0, 5).join(':') === currentKey.slice(prefix.length).split(':').slice(0, 5).join(':')) continue
    let saved
    try { saved = JSON.parse(storage.getItem(key)) } catch { throw new Error('旧身份提交记录损坏，请联系管理员核对；原记录已保留') }
    if (!saved || saved.version !== 2 || saved.pending !== false) {
      throw new Error('存在旧身份的待核对提交，请先联系管理员核对；原请求已保留')
    }
  }
}
