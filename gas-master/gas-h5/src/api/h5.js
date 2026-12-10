import request from '../api/request'

/** 当前登录身份（role: MEMBER/STAFF/STATION_ADMIN，phoneBound，memberId/bindingId/authVersion...） */
export function fetchMe() {
  return request.get('/api/h5/c/me')
}

/** 扫码进站：站点信息 + 在线枪列表（含当前价） */
export function stationEntry(code, stationIdentity) {
  return request.get(`/api/h5/c/station/${encodeURIComponent(code)}`, { stationIdentity })
}

/** 试算：枪价 / 预计气量 / 应付金额 */
export function previewOrder(gunId, orderAmount, couponId = null, stationIdentity) {
  return request.post('/api/h5/c/order/preview', { gunId, orderAmount, couponId }, { stationIdentity })
}

/** 创建订单（WAIT_PAY），每单可选一张本人优惠券 */
export function createOrder(gunId, orderAmount, couponId = null, requestId = null, stationIdentity) {
  return request.post('/api/h5/c/order', { gunId, orderAmount, couponId, requestId }, { stationIdentity })
}

/** 我的订单列表 */
export function myOrders(page = 1, size = 10) {
  return request.get('/api/h5/c/order/list', { params: { page, size } })
}

/** 订单详情 */
export function orderDetail(orderNo, stationIdentity) {
  return request.get(`/api/h5/c/order/${orderNo}`, { stationIdentity })
}

/** Refund endpoints never fall back to whichever account is currently in global storage. */
export function refundStatus(orderNo, requestKey, stationIdentity) {
  if (!stationIdentity) throw new Error('退款查询必须绑定登录身份')
  stationIdentity.assertCurrent()
  return request.get(`/api/h5/c/order/${encodeURIComponent(orderNo)}/refund`, { params: { requestKey }, stationIdentity })
}
export function applyRefund(orderNo, command, stationIdentity) {
  if (!stationIdentity) throw new Error('退款申请必须绑定登录身份')
  stationIdentity.assertCurrent()
  return request.post(`/api/h5/c/order/${encodeURIComponent(orderNo)}/refund`,
    { requestKey: command.requestKey, reason: command.reason }, { stationIdentity })
}

/** 发起支付：返回 payUrl（收银台）或 payParams（JSAPI） */
export function payOrder(orderNo, stationIdentity) {
  return request.post(`/api/h5/c/order/${orderNo}/pay`, null, { stationIdentity })
}

/** 订单核销码（30 秒刷新、60 秒有效） */
export function redeemToken(orderNo, refresh = false, stationIdentity) {
  return request.get(`/api/h5/c/order/${orderNo}/token`, { params: { refresh }, stationIdentity })
}

/** 会员码 */
export function memberToken(refresh = false, stationIdentity) {
  return request.get('/api/h5/c/member/token', { params: { refresh }, stationIdentity })
}

/** 发送绑定验证码 */
export function sendCode(phone, stationIdentity) {
  return request.post('/api/h5/sms/send-code', { phone }, { stationIdentity })
}

/** 绑定手机号（成功返回新 token） */
export function bindPhone(phone, code, stationIdentity) {
  return request.post('/api/h5/sms/bind-phone', { phone, code }, { stationIdentity })
}

/** 阶段6：员工工作台与班次 */
export function staffWorkbench(stationIdentity) { return request.get('/api/h5/s/workbench', { stationIdentity }) }
export function startShift(stationIdentity) { return request.post('/api/h5/s/shift/start', null, { stationIdentity }) }
export function endShift(shiftId, stationIdentity) { return request.post(`/api/h5/s/shift/${shiftId}/end`, null, { stationIdentity }) }
export function forceEndShift(shiftId, reason, stationIdentity) { return request.post(`/api/h5/s/shift/${shiftId}/force-end`, { reason }, { stationIdentity }) }
export function staffPending(status, page, stationIdentity) { return request.get('/api/h5/s/orders/pending', { params: { status, page }, stationIdentity }) }
export function staffShiftHistory(page, stationIdentity) { return request.get('/api/h5/s/shifts/history', { params: { page }, stationIdentity }) }
export function staffShiftSummary(shiftId, stationIdentity) { return request.get(`/api/h5/s/shift/${encodeURIComponent(shiftId)}/summary`, { stationIdentity }) }

/** 在线核销与会员码代下单 */
export function inspectRedeemToken(token, stationIdentity) { return request.post('/api/h5/s/redeem/inspect', { token }, { stationIdentity }) }
export function openRedeemVerifications(page = 1, stationIdentity) { return request.get('/api/h5/s/redeem/contexts', { params: { page }, stationIdentity }) }
export function recoverRedeemVerification(orderNo, stationIdentity) { return request.get('/api/h5/s/redeem/context', { params: { orderNo }, stationIdentity }) }
export function redeemOrder(data, stationIdentity) { return request.post('/api/h5/s/redeem', data, { stationIdentity }) }
export function inspectMemberToken(token, stationIdentity) { return request.post('/api/h5/s/proxy/inspect', { token }, { stationIdentity }) }
export function createProxyOrder(data, stationIdentity) { return request.post('/api/h5/s/proxy/order', data, { stationIdentity }) }

/** 司机确认/拒绝代下单 */
export function confirmProxyOrder(orderNo, couponId = null, stationIdentity) { return request.post(`/api/h5/c/order/${orderNo}/confirm`, { couponId }, { stationIdentity }) }
export function rejectProxyOrder(orderNo, stationIdentity) { return request.post(`/api/h5/c/order/${orderNo}/reject`, null, { stationIdentity }) }

/** 阶段7：本人券包与待确认代下单可用券 */
export function myCoupons(status = '') { return request.get('/api/h5/c/coupon/list', { params: { status } }) }
export function availableCoupons(orderNo, stationIdentity) { return request.get('/api/h5/c/coupon/available', { params: { orderNo }, stationIdentity }) }

/** 微信 JS-SDK 扫一扫签名 */
export function jsSdkConfig(url) { return request.get('/api/h5/wx/jssdk-config', { params: { url } }) }
