// Non-authentication retry payload, scoped by the server's opaque verification ID.
// No driver QR token or JWT is persisted. Corrupt/unavailable storage must not be overwritten.
const quantity = /^(?:0|[1-9]\d*)(?:\.\d{1,2})?$/
function validVolume(context, value) {
  return typeof value === 'string' && quantity.test(value) && (context.rehearsal ? value === '0' : Number(value) > 0)
}
function key(context) {
  if (!/^[0-9a-f]{32}$/.test(context?.verificationId || '')) throw new Error('核验凭据无效，请重新扫码')
  return `gas:m3:attempt:${context.verificationId}`
}
export function loadRedeemAttempt(storage, context) {
  const raw = storage.getItem(key(context))
  if (raw === null) return null
  let saved
  try { saved = JSON.parse(raw) } catch { throw new Error('核销重试记录损坏，请重新扫码核验') }
  if (saved?.version !== 1 || saved.verificationId !== context.verificationId ||
      String(saved.shiftId) !== String(context.shiftId) || !validVolume(context, saved.actualVolume)) {
    throw new Error('核销重试记录不匹配，请重新扫码核验')
  }
  return saved
}
export function retainRedeemAttempt(storage, context, actualVolume) {
  const existing = loadRedeemAttempt(storage, context)
  if (existing) {
    if (existing.actualVolume !== actualVolume) throw new Error('原提交结果尚未确认，只能按原实际量重试')
    return existing
  }
  if (!validVolume(context, actualVolume)) throw new Error('实际气量无效')
  const saved = { version: 1, verificationId: context.verificationId, shiftId: context.shiftId, actualVolume }
  const raw = JSON.stringify(saved)
  storage.setItem(key(context), raw)
  if (storage.getItem(key(context)) !== raw) throw new Error('核销重试记录未保存，暂不提交')
  return saved
}
export function clearRedeemAttempt(storage, context) {
  if (loadRedeemAttempt(storage, context)) storage.removeItem(key(context))
}
