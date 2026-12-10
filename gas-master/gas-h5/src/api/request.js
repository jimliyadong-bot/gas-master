import axios from 'axios'
import { showDialog, showToast } from 'vant'
import router from '../router'

// Re-arm automatic OAuth only after the same authenticated endpoint has recovered.
const automaticAuthKey = 'gas-h5-pending-automatic-authorization'
const request = axios.create({
  baseURL: '/',
  timeout: 15000
})

request.interceptors.request.use(config => {
  // M1表单必须使用初始化时绑定的身份；绝不静默换用另一标签页的新账号。
  const token = config.stationIdentity ? config.stationIdentity.authorize() : localStorage.getItem('h5_token')
  config.h5RequestedToken = token || null
  if (token) {
    config.headers.Authorization = `Bearer ${token}`
  }
  // RuoYi GlobalExceptionHandler 依据 XHR/Accept 头决定 JSON 响应
  config.headers['X-Requested-With'] = 'XMLHttpRequest'
  config.headers.Accept = 'application/json'
  return config
})

request.interceptors.response.use(
  response => {
    response.config.stationIdentity?.assertCurrent()
    if (response.config.h5RequestedToken && response.config.h5RequestedToken !== localStorage.getItem('h5_token')) {
      const changed = new Error('登录身份已变化，请重新进入'); changed.code = 'STATION_IDENTITY_CHANGED'; throw changed
    }
    const body = response.data
    if (!body || !Number.isInteger(body.code)) {
      const message = '未取得有效的服务响应，请刷新后确认结果'
      showToast(message)
      const error = new Error(message)
      error.code = 'INVALID_H5_RESPONSE'
      throw error
    }
    if (body.code === 0) {
      try {
        if (response.config.h5RequestedToken && sessionStorage.getItem(automaticAuthKey) === response.config.url)
          sessionStorage.removeItem(automaticAuthKey)
      } catch { /* The user can still retry explicitly without session storage. */ }
      return body
    }

    const error = new Error(body.msg || '操作失败')
    showToast(error.message)
    error.businessCode = body.code
    // 普通业务错误无法证明先前的提交未生效。
    error.stationWriteAttemptRejected = body.stationWriteAttemptRejected === true
    error.requestId = body.requestId
    throw error
  },
  error => {
    try { error.config?.stationIdentity?.assertCurrent() }
    catch (identityError) { return Promise.reject(identityError) }
    if (error.code === 'STATION_IDENTITY_CHANGED') return Promise.reject(error)
    if (error.response && error.response.status === 401) {
      // 登录失效：清凭证后重新授权，回来时还能到当前页
      if (error.config?.h5RequestedToken !== localStorage.getItem('h5_token')) return Promise.reject(error)
      if (error.config?.url === '/api/h5/wx/exchange') return Promise.reject(error)
      localStorage.removeItem('h5_token')
      const target = router.currentRoute.value.matched.length
        ? router.currentRoute.value.fullPath : window.location.pathname + window.location.search
      let automatic = false
      try {
        automatic = !sessionStorage.getItem(automaticAuthKey)
        if (automatic) sessionStorage.setItem(automaticAuthKey, error.config.url)
      } catch { /* Explicit retry also works when session storage is unavailable. */ }
      if (automatic) goAuth(target)
      else window.location.replace(router.resolve({ name: 'oauthError', query: { target } }).href)
      return Promise.reject(error)
    }
    const msg = (error.response && error.response.data && error.response.data.msg) || '网络异常，请稍后重试'
    showToast(msg)
    return Promise.reject(error)
  }
)

/** 跳微信授权 */
export function goAuth(redirect = '/index') {
  const url = `/api/h5/wx/authorize?redirect=${encodeURIComponent(redirect)}`
  window.location.href = url
}

/** 一次性 OAuth 登录码换 JWT（令牌不经过 URL） */
export function exchangeWxCode(code) {
  return request.post('/api/h5/wx/exchange', new URLSearchParams({ code }))
}

/** 确认对话框 */
export function confirmDialog(message) {
  return new Promise(resolve => {
    showDialog({
      title: '提示',
      message,
      showCancelButton: true
    }).then(() => resolve(true)).catch(() => resolve(false))
  })
}

export default request
