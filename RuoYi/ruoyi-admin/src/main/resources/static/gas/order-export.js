const button = document.getElementById('export-orders')
const message = document.getElementById('export-message')
let live = true, busy = false, controller
window.addEventListener('pagehide', () => { live = false; controller?.abort() })
window.addEventListener('pageshow', event => { if (event.persisted) location.reload() })
button?.addEventListener('click', async () => {
  if (!live || busy) return
  const token = document.querySelector('meta[name="csrf-token"]')?.content
  if (!token) { message.textContent = '缺少页面安全令牌，请先从后台首页进入；不会绕过CSRF校验。'; return }
  busy = true; button.disabled = true; controller = new AbortController()
  message.textContent = '正在导出当前筛选条件'
  try {
    const response = await fetch(`${window.ctx}gas/order/export`, {
      method: 'POST', credentials: 'same-origin', cache: 'no-store', signal: controller.signal,
      headers: { 'X-CSRF-Token': token, 'X-Requested-With': 'XMLHttpRequest' },
      body: new URLSearchParams(new FormData(document.getElementById('order-search')))
    })
    if (!response.ok || !response.headers.get('Content-Type')?.includes('application/vnd.openxmlformats-officedocument.spreadsheetml.sheet')) throw new Error('export rejected')
    const data = await response.blob()
    if (!live) return
    const url = URL.createObjectURL(data), link = document.createElement('a')
    link.href = url; link.download = '销售订单.xlsx'; link.click()
    setTimeout(() => URL.revokeObjectURL(url), 1000)
    message.textContent = '导出完成；仅包含当前授权范围内匹配条件的订单。'
  } catch (_) { if (live) message.textContent = '导出失败：请检查权限、筛选条件及5000条上限后重试。' }
  finally { busy = false; if (live) button.disabled = false }
})
