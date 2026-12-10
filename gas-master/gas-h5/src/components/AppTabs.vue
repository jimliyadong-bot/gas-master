<template>
  <nav v-if="visible" class="app-tabs" :class="roleClass" aria-label="主导航">
    <RouterLink v-for="item in items" :key="item.to" :to="item.to" class="app-tab" :class="{ 'is-active': activeTab === item.to }" :aria-current="activeTab === item.to ? 'page' : undefined">
      <span class="app-tab__icon" aria-hidden="true"><AppIcon :name="item.icon" :size="22" /></span>
      <span class="app-tab__label">{{ item.label }}</span>
    </RouterLink>
  </nav>
</template>

<script setup>
import { computed } from 'vue'
import { useRoute } from 'vue-router'
import { useAuthStore } from '../stores/auth'
import AppIcon from './AppIcon.vue'
const route = useRoute()
const auth = useAuthStore()
// Cover registered pages, including parameterized detail routes and future pages.
const visible = computed(() => auth.loggedIn && route.matched.length > 0)
const activeTab = computed(() => {
  if (['mine', 'bind', 'staffBind', 'memberToken', 'coupons'].includes(route.name)) return '/mine'
  if (auth.isMember && ['orders', 'orderDetail'].includes(route.name)) return '/orders'
  if (auth.isStaff && ['staffWorkbench', 'staffRedeem', 'staffProxy'].includes(route.name)) return '/staff'
  if (auth.isStationAdmin && route.path.startsWith('/manager')) return '/manager'
  return '/index'
})
const roleClass = computed(() => auth.isStationAdmin ? 'app-tabs--manager' : auth.isStaff ? 'app-tabs--staff' : '')
const items = computed(() => [
  { to: '/index', label: '首页', icon: 'home' },
  ...(auth.isStationAdmin ? [{ to: '/manager', label: '本站采购', icon: 'stock' }]
    : auth.isStaff ? [{ to: '/staff', label: '工作台', icon: 'staff' }]
      : auth.isMember ? [{ to: '/orders', label: '订单', icon: 'order' }] : []),
  { to: '/mine', label: '我的', icon: 'user' }
])
</script>

<style scoped>
.app-tabs--staff {
  --tab-active-color: var(--staff-deep);
  --tab-active-bg: var(--staff-soft);
}
.app-tabs--manager {
  --tab-active-color: var(--manager-deep);
  --tab-active-bg: var(--manager-soft);
}
</style>
