<template>
  <div class="app-page home-page" :class="{ 'consumer-home': !isWorkRole, 'staff-home': auth.isStaff, 'manager-home': auth.isStationAdmin }">
    <header class="home-header">
      <div class="brand">
        <span class="brand-mark" :class="{ 'brand-mark--staff': auth.isStaff, 'brand-mark--manager': auth.isStationAdmin }">
          <AppIcon name="flame" :size="22" />
        </span>
        <div>
          <strong>加气站</strong>
        </div>
      </div>
      <span class="header-role" :class="{ 'header-role--staff': auth.isStaff, 'header-role--manager': auth.isStationAdmin, 'header-role--guest': !auth.me }">
        <i class="role-dot" aria-hidden="true"></i>
        {{ auth.me ? roleText : '欢迎使用' }}
      </span>
    </header>

    <section v-if="identityError" class="account-prompt identity-error" role="status">
      <strong>身份信息加载失败</strong>
      <p>请重试后继续操作。</p>
      <van-button size="small" :loading="identityLoading" @click="loadIdentity">重新加载</van-button>
    </section>
    <section v-if="!identityError && !isWorkRole && (!auth.me || !auth.phoneBound)" class="account-prompt">
      <template v-if="!auth.loggedIn">
        <strong>登录后开始加气</strong>
        <p>使用微信登录，查看订单和会员码。</p>
        <van-button block type="primary" :disabled="loginBusy" @click="onAuth">
          微信授权登录
        </van-button>
      </template>
      <template v-else-if="auth.me">
        <div><strong>绑定手机号</strong><p>绑定后即可下单和使用会员码。</p></div>
        <van-button size="small" type="primary" to="/bind">验证手机号</van-button>
      </template>
      <p v-else role="status">正在读取身份信息…</p>
    </section>

    <template v-if="!identityError">
    <section v-if="auth.isMember" class="consumer-services" aria-label="加气服务">
      <button type="button" class="consumer-action consumer-action--primary" aria-label="扫码加气" @click="openStationEntry">
        <span class="consumer-icon"><AppIcon name="scan" :size="28" /></span>
        <span class="consumer-action-copy"><strong>扫码加气</strong><small>扫站点码或输入站点码下单</small></span>
        <AppIcon name="chevron" :size="18" />
      </button>
      <button type="button" class="consumer-action" aria-label="会员码" @click="$router.push('/member-token')">
        <span class="consumer-icon"><AppIcon name="user" :size="25" /></span>
        <span class="consumer-action-copy"><strong>会员码</strong><small>向加气员出示，由工作人员下单</small></span>
        <AppIcon name="chevron" :size="18" />
      </button>
      <button type="button" class="consumer-coupons" aria-label="优惠券" @click="$router.push('/coupons')">
        <AppIcon name="ticket" :size="20" /><strong>优惠券</strong><AppIcon name="chevron" :size="16" />
      </button>
    </section>

    <RecentOrders v-if="auth.isMember && auth.phoneBound" />
    <StaffHome v-if="auth.isStaff" />

    <section v-if="auth.isStationAdmin" class="manager-entry" aria-label="站点管理">
      <div class="manager-station"><AppIcon name="station" :size="21" /><strong>{{ auth.me.stationName || '本站管理' }}</strong></div>
      <template v-if="auth.phoneBound">
        <button type="button" class="manager-primary" aria-label="本站采购 / 补货 / 库存" @click="$router.push('/manager')">
          <AppIcon name="stock" :size="25" />
          <span><strong>采购与库存</strong><small>查看采购批次、补货及可用库存</small></span>
          <AppIcon name="chevron" :size="17" />
        </button>
        <div class="manager-shortcuts">
          <button type="button" @click="$router.push('/manager/batches/new')"><AppIcon name="plus" :size="21" /><strong>新建采购</strong><AppIcon name="chevron" :size="15" /></button>
          <button type="button" @click="$router.push('/staff')"><AppIcon name="staff" :size="21" /><strong>班次管理</strong><AppIcon name="chevron" :size="15" /></button>
        </div>
      </template>
      <van-button v-else block type="primary" to="/bind">验证手机号</van-button>
    </section>
    </template>

    <StationEntrySheet v-model:show="showStationEntry" />
  </div>
</template>

<script setup>
import AppIcon from '../components/AppIcon.vue'
import StationEntrySheet from '../components/StationEntrySheet.vue'
import RecentOrders from '../components/RecentOrders.vue'
import StaffHome from '../components/StaffHome.vue'
import { onUnmounted, watch, computed, ref } from 'vue'
import { useAuthStore } from '../stores/auth'
import { useRouter } from 'vue-router'
import { goAuth } from '../api/request'

const auth = useAuthStore()
const router = useRouter()
const isWorkRole = computed(() => auth.isStaff || auth.isStationAdmin)
const showStationEntry = ref(false)
function openStationEntry() {
  if (!auth.phoneBound) return router.push('/bind')
  showStationEntry.value = true
}
const roleText = computed(() => ROLE_TEXT[auth.me?.role] || auth.me?.role || '')
const loginBusy = ref(false)

const ROLE_TEXT = {
  MEMBER: '消费者',
  STAFF: '加气员',
  STATION_ADMIN: '站点管理员'
}

function onAuth() {
  if (loginBusy.value) return
  loginBusy.value = true
  goAuth('/index')
}

const identityError = ref(false)
const identityLoading = ref(false)
let identityGeneration = 0
onUnmounted(() => { identityGeneration++ })
async function loadIdentity() {
  const generation = ++identityGeneration
  identityError.value = false
  if (!auth.loggedIn) { identityLoading.value = false; return }
  identityLoading.value = true
  try { await auth.loadMe() }
  catch { if (generation === identityGeneration) identityError.value = true }
  finally { if (generation === identityGeneration) identityLoading.value = false }
}
watch(() => [auth.token, !!auth.me], ([token, hasMe], [previousToken, hadMe] = []) => {
  // A rapid A → B → A storage change can clear the profile without changing the final token.
  if (token !== previousToken || (!hasMe && hadMe)) {
    showStationEntry.value = false
    loadIdentity()
  }
}, { immediate: true })
</script>

<style scoped>
.staff-home .home-header { padding: 18px 16px; }
.staff-home .brand { gap: 9px; }
.staff-home .brand-mark { width: 34px; height: 34px; border-radius: 11px; background: var(--staff); box-shadow: none; }
.staff-home .header-role { border: 0; }
.consumer-home .home-header { padding: 18px 16px; }
.consumer-home .brand-mark { width: 34px; height: 34px; border-radius: 11px; background: var(--brand); box-shadow: none; }
.consumer-home .brand { gap: 9px; }
.consumer-home .header-role { border: 0; }
.consumer-services { display: grid; gap: 12px; padding: 0 16px; }
.consumer-action, .consumer-coupons {
  display: flex;
  align-items: center;
  gap: 14px;
  width: 100%;
  padding: 20px 16px;
  border: 1px solid var(--line-strong);
  border-radius: 14px;
  background: var(--surface);
  color: var(--ink);
  text-align: left;
  cursor: pointer;
}
.consumer-action--primary { padding-block: 24px; background: var(--brand); border-color: var(--brand); color: #fff; }
.consumer-icon { display: grid; place-items: center; width: 48px; height: 48px; flex-shrink: 0; border-radius: 12px; background: var(--brand-soft); color: var(--brand); }
.consumer-action--primary .consumer-icon { background: rgba(255, 255, 255, 0.16); color: #fff; }
.consumer-action-copy { flex: 1; min-width: 0; }
.consumer-action-copy strong { display: block; font-size: 18px; font-weight: 700; line-height: 1.4; }
.consumer-action-copy small { display: block; margin-top: 5px; font-size: 12px; line-height: 1.5; color: var(--muted); }
.consumer-action--primary small { color: rgba(255, 255, 255, 0.9); }
.consumer-action > svg, .consumer-coupons > svg { flex-shrink: 0; }
.consumer-action > svg:last-child { opacity: 0.65; }
.consumer-coupons { gap: 10px; padding: 16px; }
.consumer-coupons strong { flex: 1; font-size: 14px; font-weight: 600; }
.consumer-coupons > svg:first-child { color: var(--amber); }
.consumer-coupons > svg:last-child { color: var(--muted); }
.consumer-action:active, .consumer-coupons:active { opacity: 0.85; }
.consumer-action:focus-visible, .consumer-coupons:focus-visible { outline: 2px solid var(--brand-deep); outline-offset: 3px; }
.account-prompt { margin: 0 16px 12px; padding: 16px; border: 1px solid var(--line-strong); border-radius: 14px; background: var(--surface); }
.account-prompt strong { font-size: 15px; color: var(--ink); }
.account-prompt p { margin: 4px 0 12px; font-size: 12px; line-height: 1.6; color: var(--muted); }
.account-prompt .van-button { border-radius: 9px; }
@media (max-width: 360px) {
  .consumer-action { gap: 10px; padding-inline: 12px; }
  .consumer-icon { width: 40px; height: 44px; }
  .consumer-action-copy strong { font-size: 17px; }
}
.home-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 18px 18px 14px;
}
.brand {
  display: flex;
  align-items: center;
  gap: 11px;
  min-width: 0;
}
.brand-mark {
  display: grid;
  place-items: center;
  width: 40px;
  height: 40px;
  border-radius: 13px;
  color: #ffffff;
  background: linear-gradient(145deg, #2578fa 0%, #0f4ec4 100%);
  box-shadow: 0 6px 16px rgba(27, 110, 243, 0.28);
  flex-shrink: 0;
}
.brand-mark--staff {
  background: linear-gradient(145deg, #13a281 0%, #095c4a 100%);
  box-shadow: 0 6px 16px rgba(13, 130, 104, 0.28);
}
.brand-mark--manager {
  background: linear-gradient(145deg, #2f4c8d 0%, #15244a 100%);
  box-shadow: 0 6px 16px rgba(21, 36, 74, 0.28);
}
.brand strong {
  display: block;
  font-size: 18px;
  font-weight: 800;
  color: var(--ink);
  letter-spacing: 0.02em;
  line-height: 1.2;
}
.brand p {
  font-size: 9px;
  font-weight: 600;
  letter-spacing: 0.08em;
  color: var(--muted);
  margin-top: 3px;
}
.header-role {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 5px 11px;
  border-radius: 999px;
  background: #edf4ff;
  border: 1px solid #d2e4ff;
  color: var(--brand-deep);
  font-size: 11px;
  font-weight: 700;
  white-space: nowrap;
}
.role-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--brand);
}
.header-role--staff {
  background: var(--staff-soft);
  border-color: var(--staff-border);
  color: var(--staff-deep);
}
.header-role--staff .role-dot { background: var(--staff); }
.header-role--manager {
  background: var(--manager-soft);
  border-color: var(--manager-border);
  color: var(--manager-deep);
}
.header-role--manager .role-dot { background: var(--manager); }
.header-role--guest {
  background: #ffffff;
  border-color: var(--line-strong);
  color: var(--muted);
}
.header-role--guest .role-dot { background: #94a3b8; }

.manager-home .brand-mark { background: var(--manager); box-shadow: none; width: 34px; height: 34px; border-radius: 11px; }
.manager-entry { margin: 0 16px; }
.manager-station { display: flex; align-items: center; gap: 9px; margin: 4px 0 16px; color: var(--manager-deep); }
.manager-station strong { font-size: 16px; line-height: 1.5; overflow-wrap: anywhere; }
.manager-station > svg { flex-shrink: 0; }
.manager-primary { display: flex; align-items: center; gap: 13px; width: 100%; padding: 22px 16px; border: 0; border-radius: 14px; color: white; background: var(--manager); text-align: left; cursor: pointer; }
.manager-primary > svg { flex-shrink: 0; }
.manager-primary > span { flex: 1; }
.manager-primary strong { display: block; font-size: 18px; }
.manager-primary small { display: block; margin-top: 6px; font-size: 12px; line-height: 1.5; color: #e3eafa; }
.manager-shortcuts { margin-top: 12px; padding: 0 14px; border: 1px solid var(--line-strong); border-radius: 14px; background: var(--surface); }
.manager-shortcuts button { display: flex; align-items: center; gap: 10px; width: 100%; min-height: 54px; padding: 12px 0; border: 0; border-bottom: 1px solid var(--line); background: transparent; color: var(--manager-deep); text-align: left; cursor: pointer; }
.manager-shortcuts button:last-child { border-bottom: 0; }
.manager-shortcuts strong { flex: 1; font-size: 14px; font-weight: 600; }
.manager-shortcuts svg:last-child { color: var(--muted); }
.manager-primary:focus-visible, .manager-shortcuts button:focus-visible { outline: 2px solid var(--brand); outline-offset: 3px; }
.identity-error { border-color: var(--amber-border); }

</style>
