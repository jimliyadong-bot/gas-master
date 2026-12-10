const labels = {
  WAIT_CONFIRM: '待确认',
  WAIT_PAY: '待支付',
  DRILL_READY: '演练待核销',
  DRILL_DONE: '演练已完成',
  PAID: '待使用',
  COMPLETED: '已完成',
  CLOSED: '已关闭',
  REFUNDING: '退款中',
  REFUNDED: '已退款'
}

export function orderStatusText(status) {
  return Object.prototype.hasOwnProperty.call(labels, status) ? labels[status] : status
}
