/* Scoped management downloads: no public download files, no automatic retries or writes. */
(function () {
  'use strict'
  let live = true, busy = false, controller
  window.addEventListener('pagehide', function () { live = false; controller?.abort() })
  window.addEventListener('pageshow', function (event) { if (event.persisted) location.reload() })
  const text = value => String(value ?? '').replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]))
  window.gasManagement = { text }
  document.querySelectorAll('[data-gas-today]').forEach(button => button.addEventListener('click', () => {
    if (!live) return
    const parts = Object.fromEntries(new Intl.DateTimeFormat('en', { timeZone: 'Asia/Shanghai', year: 'numeric', month: '2-digit', day: '2-digit' }).formatToParts(new Date()).map(p => [p.type, p.value]))
    button.closest('form')?.querySelectorAll('input[type="date"]').forEach(input => { input.value = `${parts.year}-${parts.month}-${parts.day}` })
    window.$?.table?.search()
  }))
  document.querySelectorAll('[data-gas-export]').forEach(button => {
    const message = document.createElement('p'); message.setAttribute('role', 'status'); message.className = 'help-block'; button.parentNode.after(message)
    button.addEventListener('click', async event => {
      event.preventDefault()
      if (!live || busy) return
      const csrf = document.querySelector('meta[name="csrf-token"]')?.content
      if (!csrf) { message.textContent = '缺少页面安全令牌，请先登录后台首页后重新进入。'; return }
      busy = true; button.setAttribute('disabled', 'disabled'); controller = new AbortController()
      message.textContent = '正在导出当前筛选（最多5000条）'
      try {
        const url = new URL(window.ctx + button.dataset.gasExport, location.origin)
        if (url.origin !== location.origin) throw new Error('cross origin')
        const form = document.getElementById(button.dataset.exportForm)
        const response = await fetch(url, { method: 'POST', credentials: 'same-origin', cache: 'no-store', signal: controller.signal,
          headers: { 'X-CSRF-Token': csrf, 'X-Requested-With': 'XMLHttpRequest' }, body: new URLSearchParams(form ? new FormData(form) : undefined) })
        if (!response.ok || !response.headers.get('Content-Type')?.includes('application/vnd.openxmlformats-officedocument.spreadsheetml.sheet')) throw new Error('export rejected')
        const blob = await response.blob()
        if (!live) return
        const href = URL.createObjectURL(blob), link = document.createElement('a')
        link.href = href; link.download = (button.dataset.exportName || '业务记录') + '.xlsx'; link.click()
        setTimeout(() => URL.revokeObjectURL(href), 1000)
        message.textContent = '导出完成，仅包含当前权限与筛选交集内的记录。'
      } catch (_) { if (live) message.textContent = '导出失败，请核对权限、筛选与5000条上限后重试。' }
      finally { busy = false; if (live) button.removeAttribute('disabled') }
    })
  })
})()
