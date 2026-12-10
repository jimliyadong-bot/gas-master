<template>
  <div class="app-page">
    <van-nav-bar title="我的" left-arrow @click-left="$router.back()" />
    <div v-if="auth.me" class="profile-content">
      <section class="profile-hero" :class="{ 'profile-hero--staff': auth.isStaff, 'profile-hero--manager': auth.isStationAdmin }">
        <div class="profile-hero__main">
          <span class="profile-avatar">
            <AppIcon :name="auth.isMember ? 'user' : 'staff'" :size="28" />
          </span>
          <div class="profile-copy">
            <div class="profile-heading"><h1>{{ roleText }}</h1><span v-if="auth.phoneBound" class="profile-bound">手机已验证</span></div>
            <p class="profile-sub">{{ auth.me.phone || '暂未绑定手机号' }}</p>
          </div>
        </div>
        <div v-if="!auth.phoneBound" class="profile-meta-strip">
          <van-button size="small" type="primary" @click="$router.push('/bind')">绑定手机号</van-button>
        </div>
        <div v-if="auth.me.stationId" class="profile-station"><span>所属站点</span><strong>{{ auth.me.stationName || `站点 #${auth.me.stationId}` }}</strong></div>
      </section>

      <van-cell-group inset class="profile-services">
        <van-cell v-if="auth.isStationAdmin" icon="shop-o" title="本站采购与补货" is-link @click="$router.push('/manager')" />
        <van-cell v-if="auth.isStationAdmin" icon="clock-o" title="班次管理" is-link @click="$router.push('/staff')" />
        <van-cell v-if="auth.isStaff" icon="clock-o" title="员工工作台" is-link @click="$router.push('/staff')" />
        <van-cell v-if="auth.isMember" icon="qr" title="会员码" is-link @click="$router.push('/member-token')" />
        <van-cell v-if="auth.isMember" icon="orders-o" title="我的订单" is-link @click="$router.push('/orders')" />
        <van-cell v-if="auth.isMember" icon="coupon-o" title="优惠券" is-link @click="$router.push('/coupons')" />
        <van-cell icon="user-o" :title="auth.isMember ? '员工身份认证' : '工作身份'" is-link @click="$router.push('/staff/bind')" />
      </van-cell-group>

      <div class="profile-actions">
        <van-button block plain type="danger" @click="onLogout">退出登录</van-button>
      </div>
    </div>
  </div>
</template>

<script setup>
import AppIcon from '../components/AppIcon.vue'
import { computed, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { useAuthStore } from '../stores/auth'

const auth = useAuthStore()
const router = useRouter()

const ROLE_TEXT = {
  MEMBER: '消费者',
  STAFF: '加气员',
  STATION_ADMIN: '站点管理员'
}
const roleText = computed(() => (auth.me ? ROLE_TEXT[auth.me.role] || auth.me.role : ''))

function onLogout() {
  auth.logout()
  router.replace('/index')
}

onMounted(() => {
  auth.loadMe().catch(() => {})
})
</script>

<style scoped>
.profile-hero {
  margin: 14px 16px;
  padding: 16px;
  border: 1px solid var(--line-strong);
  border-radius: 14px;
  background: var(--surface);
  color: var(--ink);
}
.profile-hero__main { display: flex; align-items: center; gap: 12px; }
.profile-avatar { display: grid; place-items: center; flex-shrink: 0; width: 48px; height: 48px; border-radius: 14px; color: var(--brand); background: var(--brand-soft); }
.profile-hero--staff .profile-avatar { color: var(--staff); background: var(--staff-soft); }
.profile-hero--manager .profile-avatar { color: var(--manager); background: var(--manager-soft); }
.profile-copy { min-width: 0; flex: 1; }
.profile-heading { display: flex; align-items: center; flex-wrap: wrap; gap: 6px 10px; }
.profile-heading h1 { font-size: 18px; font-weight: 700; line-height: 1.4; margin: 0; }
.profile-bound { font-size: 10px; line-height: 1.5; color: #057a55; background: var(--gas-cng-bg); border-radius: 5px; padding: 2px 6px; }
.profile-sub { margin: 4px 0 0; font-size: 13px; line-height: 1.5; color: var(--ink-2); overflow-wrap: anywhere; }
.profile-meta-strip { display: flex; align-items: center; justify-content: space-between; gap: 10px; margin-top: 12px; font-size: 11px; line-height: 1.5; color: var(--muted); }
.profile-meta-strip .van-button { flex-shrink: 0; }
.profile-station { display: flex; align-items: baseline; gap: 12px; margin-top: 10px; padding-top: 10px; border-top: 1px solid var(--line); font-size: 12px; line-height: 1.6; }
.profile-station span { flex-shrink: 0; color: var(--muted); }
.profile-station strong { font-weight: 500; overflow-wrap: anywhere; }
.profile-services { border: 1px solid var(--line-strong); border-radius: 14px; box-shadow: none; }
.profile-services :deep(.van-cell) { align-items: center; min-height: 48px; padding: 12px 16px; font-size: 14px; }
.profile-services :deep(.van-cell__left-icon) { margin-right: 10px; color: var(--brand); font-size: 18px; }
.profile-services :deep(.van-cell__right-icon) { color: var(--muted-2); }
.profile-actions { margin: 16px; }
.profile-actions .van-button { height: 42px; border: 1px solid var(--line-strong); border-radius: 12px; background: var(--surface); box-shadow: none; font-size: 14px; font-weight: 500; }
</style>
