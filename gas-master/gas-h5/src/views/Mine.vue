<template>
  <div class="app-page">
    <van-nav-bar title="我的" left-arrow @click-left="$router.back()" />
    <div v-if="auth.me" class="profile-content">
      <section class="profile-hero" :class="{ 'profile-hero--staff': auth.isStaff, 'profile-hero--manager': auth.isStationAdmin }">
        <div class="profile-hero__glow" aria-hidden="true"></div>
        <div class="profile-hero__main">
          <span class="profile-avatar">
            <AppIcon :name="auth.isMember ? 'user' : 'staff'" :size="28" />
          </span>
          <div class="profile-copy">
            <p class="profile-eyebrow">MY ACCOUNT</p>
            <h1>{{ roleText }}</h1>
            <p class="profile-sub">{{ auth.isMember ? (auth.me.phone || '绑定手机，开启便捷加气') : `${auth.me.stationName || `站点 #${auth.me.stationId || '—'}`} · 移动工作账号` }}</p>
          </div>
        </div>
        <div class="profile-meta-strip">
          <div>
            <span>用户编号</span>
            <strong>#{{ auth.me.memberId || '—' }}</strong>
          </div>
          <div>
            <span>{{ auth.me.stationId ? '所属站点' : '绑定状态' }}</span>
            <strong>{{ auth.me.stationId ? (auth.me.stationName || `站点 #${auth.me.stationId}`) : (auth.phoneBound ? '已验证手机' : '待验证手机') }}</strong>
          </div>
        </div>
      </section>

      <van-cell-group inset title="账号与服务">
        <van-cell title="身份" :value="roleText" />
        <van-cell title="H5用户编号" :value="String(auth.me.memberId || '')" />
        <van-cell title="手机号" :value="auth.me.phone || '未绑定'" :is-link="!auth.phoneBound"
                  @click="!auth.phoneBound && $router.push('/bind')" />
        <van-cell v-if="auth.me.stationId" title="所属站点" :value="auth.me.stationName || `站点 #${auth.me.stationId}`" />
        <van-cell v-if="auth.isStationAdmin" icon="shop-o" title="本站采购与补货" is-link @click="$router.push('/manager')" />
        <van-cell v-if="auth.isStationAdmin" icon="clock-o" title="班次监管 / 强制交班" is-link @click="$router.push('/staff')" />
        <van-cell v-if="auth.isStaff" icon="clock-o" title="员工工作台" is-link @click="$router.push('/staff')" />
        <van-cell v-if="auth.isMember" icon="qr" title="会员码" is-link @click="$router.push('/member-token')" />
        <van-cell v-if="auth.isMember" icon="orders-o" title="我的订单" is-link @click="$router.push('/orders')" />
        <van-cell v-if="auth.isMember" icon="coupon-o" title="优惠券" is-link @click="$router.push('/coupons')" />
        <van-cell :title="auth.isMember ? '员工身份认证' : '工作身份'" is-link @click="$router.push('/staff/bind')" />
      </van-cell-group>

      <div class="actions">
        <van-button v-if="!auth.phoneBound" block round type="primary" @click="$router.push('/bind')">
          绑定手机号
        </van-button>
        <van-button block round plain hairline type="danger" @click="onLogout">退出登录</van-button>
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
  position: relative;
  overflow: hidden;
  margin: 14px 16px 4px;
  padding: 20px 18px 16px;
  border-radius: 22px;
  color: #ffffff;
  background: linear-gradient(135deg, #0b2d69 0%, #1759cc 60%, #247af6 100%);
  box-shadow: 0 12px 28px rgba(17, 74, 184, 0.24);
}
.profile-hero--staff {
  background: linear-gradient(135deg, #06332a 0%, #0b6453 60%, #128b72 100%);
  box-shadow: 0 12px 28px rgba(9, 92, 74, 0.24);
}
.profile-hero--manager {
  background: linear-gradient(135deg, #101b36 0%, #1d3363 60%, #2b4b8e 100%);
  box-shadow: 0 12px 28px rgba(16, 27, 54, 0.26);
}
.profile-hero__glow {
  position: absolute;
  top: -36px;
  right: -24px;
  width: 140px;
  height: 140px;
  border-radius: 50%;
  background: radial-gradient(circle, rgba(255, 255, 255, 0.18) 0%, transparent 72%);
  pointer-events: none;
}
.profile-hero__main {
  position: relative;
  display: flex;
  align-items: center;
  gap: 14px;
}
.profile-avatar {
  display: grid;
  place-items: center;
  flex-shrink: 0;
  width: 56px;
  height: 56px;
  border: 2px solid rgba(255, 255, 255, 0.34);
  border-radius: 18px;
  color: #ffffff;
  background: rgba(255, 255, 255, 0.16);
  backdrop-filter: blur(8px);
}
.profile-copy { min-width: 0; }
.profile-eyebrow {
  font-size: 9px;
  font-weight: 700;
  letter-spacing: 0.16em;
  color: rgba(255, 255, 255, 0.72);
}
.profile-hero h1 {
  font-size: 21px;
  font-weight: 800;
  margin: 4px 0 3px;
  letter-spacing: -0.02em;
}
.profile-sub {
  font-size: 12px;
  line-height: 1.5;
  color: rgba(255, 255, 255, 0.82);
  overflow-wrap: anywhere;
}
.profile-meta-strip {
  position: relative;
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
  margin-top: 16px;
  padding-top: 13px;
  border-top: 1px solid rgba(255, 255, 255, 0.16);
}
.profile-meta-strip span {
  display: block;
  font-size: 10px;
  color: rgba(255, 255, 255, 0.7);
}
.profile-meta-strip strong {
  display: block;
  margin-top: 3px;
  font-size: 13px;
  font-weight: 700;
  color: #ffffff;
  overflow-wrap: anywhere;
}
:deep(.van-cell__left-icon) {
  margin-right: 11px;
  color: var(--brand);
  font-size: 18px;
}
</style>
