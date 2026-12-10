import { createRouter, createWebHistory } from 'vue-router'
import { useAuthStore } from '../stores/auth'
import { exchangeWxCode, goAuth } from '../api/request'

const routes = [
  { path: '/', redirect: '/index' },
  { path: '/index', name: 'index', component: () => import('../views/Index.vue'), meta: { public: true } },
  { path: '/oauth-error', name: 'oauthError', component: () => import('../views/OAuthError.vue'), meta: { public: true } },
  { path: '/bind', name: 'bind', component: () => import('../views/BindPhone.vue') },
  { path: '/mine', name: 'mine', component: () => import('../views/Mine.vue') },
  { path: '/staff/bind', name: 'staffBind', component: () => import('../views/StaffBind.vue') },
  { path: '/station/:code', name: 'station', component: () => import('../views/Station.vue') },
  { path: '/orders', name: 'orders', component: () => import('../views/OrderList.vue') },
  { path: '/order/:orderNo', name: 'orderDetail', component: () => import('../views/OrderDetail.vue') },
  { path: '/member-token', name: 'memberToken', component: () => import('../views/MemberToken.vue') },
  { path: '/coupons', name: 'coupons', component: () => import('../views/CouponList.vue') },
  { path: '/manager', name: 'manager', component: () => import('../views/Manager.vue') },
  { path: '/manager/batches/new', name: 'managerBatchCreate', component: () => import('../views/ManagerBatchCreate.vue') },
  { path: '/manager/batches/:batchId', name: 'managerBatch', component: () => import('../views/ManagerBatch.vue') },
  { path: '/staff', name: 'staffWorkbench', component: () => import('../views/StaffWorkbench.vue') },
  { path: '/staff/redeem', name: 'staffRedeem', component: () => import('../views/StaffRedeem.vue') },
  { path: '/staff/proxy', name: 'staffProxy', component: () => import('../views/StaffProxy.vue') }
]

const router = createRouter({
  history: createWebHistory(),
  routes,
  scrollBehavior(to, from, savedPosition) { return savedPosition || { top: 0 } }
})

router.beforeEach(async (to, from) => {
  // OAuth 回跳：一次性登录码经 XHR 换 JWT，随后立即摘除参数
  if (to.query.h5_code) {
    try {
      const res = await exchangeWxCode(String(to.query.h5_code))
      const auth = useAuthStore()
      if (typeof res.data !== 'string' || !res.data.trim()) throw new Error('登录凭证缺失')
      auth.setToken(res.data)
      const query = { ...to.query }
      delete query.h5_code
      return { path: to.path, query, replace: true }
    } catch (e) {
      const query = { ...to.query }
      delete query.h5_code
      const target = router.resolve({ path: to.path, query }).fullPath
      return { name: 'oauthError', query: { target }, replace: true }
    }
  }
  if (to.query.oauth_error) return { name: 'oauthError', query: { target: '/index' }, replace: true }
  // Printed station QR codes use /?station=...; keep the existing direct route too.
  if (to.name === 'index' && typeof to.query.station === 'string' && to.query.station.trim()) {
    return { name: 'station', params: { code: to.query.station.trim() }, replace: true }
  }
  // 受保护页无 token → 授权后回来
  if (!to.meta.public && !localStorage.getItem('h5_token')) {
    goAuth(to.fullPath)
    return false
  }
  if (!to.meta.public) {
    const auth = useAuthStore()
    try { await auth.loadMe() } catch {
      // A failed first identity lookup must leave a recoverable page, not an empty router-view.
      return from.matched.length ? false : '/index'
    }
    if (!auth.me) return false
    if (!auth.phoneBound && !['bind', 'mine', 'staffBind'].includes(to.name)) {
      return to.name === 'station' ? { name: 'bind', query: { station: to.params.code } } : '/bind'
    }
    if (to.path.startsWith('/manager') && !auth.isStationAdmin) return '/index'
    if (['staffWorkbench', 'staffRedeem', 'staffProxy'].includes(to.name) && !(auth.isStaff || auth.isStationAdmin)) return '/staff/bind'
    if (['station', 'orders', 'orderDetail', 'memberToken', 'coupons'].includes(to.name) && !auth.isMember) return '/index'
  }
  return true
})

export default router
