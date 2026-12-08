const root = document.getElementById('order-detail')
const kind = document.getElementById('record-kind'), message = document.getElementById('records-message')
const table = document.getElementById('records-table')
const prev = document.getElementById('records-prev'), next = document.getElementById('records-next'), refresh = document.getElementById('records-refresh')
const columns = {
  PAYMENTS: [['id', '支付流水ID'], ['outTradeNo', '交易号'], ['channelTradeNo', '渠道交易号'], ['amount', '金额(元)'], ['status', '支付状态'], ['gatewayMode', '渠道模式'], ['paidAt', '支付时间'], ['createTime', '创建时间']],
  REFUNDS: [['refundNo', '退款号'], ['amount', '退款金额(元)'], ['status', '本地状态'], ['channelStatus', '渠道状态'], ['reviewRequired', '需核查(1=是)'], ['source', '来源'], ['reason', '原因'], ['createTime', '申请时间'], ['refundedAt', '成功时间']],
  VERIFICATIONS: [['status', '核验状态'], ['actorType', '人员来源'], ['actorId', '人员ID'], ['actorName', '当班姓名'], ['shiftId', '班次ID'], ['verifiedAt', '核验时间'], ['expiresAt', '核验截止'], ['completedAt', '完成时间'], ['actualVolume', '确认实际量']],
  LOGS: [['fromStatus', '原状态'], ['toStatus', '新状态'], ['action', '动作'], ['operatorType', '操作者类型'], ['operator', '操作者'], ['reason', '原因'], ['createTime', '发生时间']],
  ALLOCATIONS: [['id', '分摊ID'], ['receiptId', '到货ID'], ['qty', '分摊量'], ['allocationKind', '分摊来源'], ['sourceLedgerId', '源流水ID'], ['operator', '操作者'], ['allocatedAt', '分摊时间']]
}
const labels = { WAIT_CONFIRM: '待司机确认', WAIT_PAY: '待付款', PAID: '已付款待核销', COMPLETED: '已核销完成', CLOSED: '已关闭', REFUNDING: '退款处理中', REFUNDED: '已退款' }
const status = document.getElementById('order-status')
status.textContent = labels[status.textContent] || status.textContent
let currentPage = 1, sequence = 0, controller, live = true
function cell(tag, value) { const element = document.createElement(tag); element.textContent = value == null ? '—' : String(value); return element }
async function load(page) {
  const own = ++sequence, selected = kind.value
  controller?.abort(); controller = new AbortController()
  prev.disabled = next.disabled = refresh.disabled = true
  table.tHead.replaceChildren(); table.tBodies[0].replaceChildren(); message.textContent = '正在查询'
  try {
    const response = await fetch(`${window.ctx}gas/order/records/${encodeURIComponent(root.dataset.orderNo)}?kind=${selected}&pageNum=${page}&pageSize=20`, {
      credentials: 'same-origin', cache: 'no-store', headers: { Accept: 'application/json', 'X-Requested-With': 'XMLHttpRequest' }, signal: controller.signal
    })
    if (!response.ok) throw new Error('query failed')
    const data = await response.json()
    if (!live || own !== sequence) return
    if (String(data.code) !== '0' || !Array.isArray(data.rows) || !Number.isSafeInteger(data.total) || data.total < 0) throw new Error('invalid response')
    const fields = columns[selected], header = document.createElement('tr')
    for (const [, title] of fields) header.append(cell('th', title))
    table.tHead.append(header)
    for (const row of data.rows) { const tr = document.createElement('tr'); for (const [field] of fields) tr.append(cell('td', field === 'actorType' ? ({ H5: 'H5用户', BACKEND: '历史后台员工' }[row[field]] || row[field]) : row[field])); table.tBodies[0].append(tr) }
    currentPage = page
    message.textContent = `第${page}页，共${data.total}条${data.total === 0 ? '；暂无记录' : ''}`
    prev.disabled = page <= 1; next.disabled = page * 20 >= data.total
  } catch (_) { if (live && own === sequence) message.textContent = '查询失败或权限已变化，请重试；未展示旧结果。' }
  finally { if (live && own === sequence) refresh.disabled = false }
}
kind.addEventListener('change', () => { currentPage = 1; load(1) })
prev.addEventListener('click', () => load(currentPage - 1)); next.addEventListener('click', () => load(currentPage + 1))
refresh.addEventListener('click', () => load(currentPage))
window.addEventListener('pagehide', () => { live = false; sequence++; controller?.abort() })
window.addEventListener('pageshow', event => { if (event.persisted) location.reload() })
load(1)
