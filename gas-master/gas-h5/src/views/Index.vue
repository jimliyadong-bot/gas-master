<template>
  <div class="app-page home-page">
    <header class="home-header">
      <div class="brand">
        <span class="brand-mark" :class="{ 'brand-mark--staff': auth.isStaff, 'brand-mark--manager': auth.isStationAdmin }">
          <AppIcon name="flame" :size="22" />
        </span>
        <div>
          <strong>加气站</strong>
          <p>CLEAN ENERGY · 智慧移动服务</p>
        </div>
      </div>
      <span class="header-role" :class="{ 'header-role--staff': auth.isStaff, 'header-role--manager': auth.isStationAdmin, 'header-role--guest': !auth.me }">
        <i class="role-dot" aria-hidden="true"></i>
        {{ auth.me ? roleText : '欢迎使用' }}
      </span>
    </header>

    <section class="home-hero" :class="{ 'home-hero--staff': auth.isStaff, 'home-hero--manager': auth.isStationAdmin }">
      <div class="hero-glow" aria-hidden="true"></div>
      <div class="hero-art" aria-hidden="true"><AppIcon name="station" :size="136" /></div>
      <div class="hero-top">
        <p class="hero-eyebrow">{{ auth.isStationAdmin ? 'STATION MANAGEMENT' : auth.isStaff ? 'STAFF WORKSPACE' : 'BETTER JOURNEY' }}</p>
        <span v-if="auth.me && !auth.isMember && auth.me.stationName" class="hero-station-chip">{{ auth.me.stationName }}</span>
      </div>
      <h1>{{ auth.isStationAdmin ? '本站经营，心中有数' : auth.isStaff ? '每次服务，都有条不紊' : '为每一程，补足能量' }}</h1>
      <p class="hero-description">{{ auth.isStationAdmin ? '采购、补货与库存，清晰掌握。' : auth.isStaff ? '管理当班，核对订单，高效服务。' : '便捷加气，轻松查看每一笔订单。' }}</p>
      <van-button v-if="!auth.loggedIn" block class="hero-action" :disabled="!loginOptions || loginBusy" @click="onAuth">
        {{ loginOptions?.mockMode ? '继续上次测试登录' : '微信授权登录' }}
        <AppIcon name="arrow" :size="17" />
      </van-button>
      <template v-else-if="auth.me">
        <van-button v-if="!auth.phoneBound" block class="hero-action" @click="$router.push('/bind')">
          验证手机号
          <AppIcon name="arrow" :size="17" />
        </van-button>
        <van-button v-else-if="auth.isMember" block class="hero-action" @click="$router.push('/orders')">
          我的订单 / 下单
          <AppIcon name="arrow" :size="17" />
        </van-button>
        <van-button v-else-if="auth.isStationAdmin" block class="hero-action" @click="$router.push('/manager')">
          本站采购 / 补货 / 库存
          <AppIcon name="arrow" :size="17" />
        </van-button>
        <van-button v-else block class="hero-action" @click="$router.push('/staff')">
          员工工作台
          <AppIcon name="arrow" :size="17" />
        </van-button>
      </template>
      <p v-else class="hero-description hero-loading" role="status">正在读取身份信息…</p>
    </section>

    <section v-if="auth.me" class="identity-card">
      <span class="identity-avatar" :class="{ 'identity-avatar--staff': auth.isStaff, 'identity-avatar--manager': auth.isStationAdmin }">
        <AppIcon :name="auth.isMember ? 'user' : 'staff'" :size="20" />
      </span>
      <div class="identity-copy">
        <span>当前身份</span>
        <strong>{{ roleText }}</strong>
      </div>
      <div class="identity-extra">
        <span>{{ auth.isMember ? '手机号' : '所属站点' }}</span>
        <strong>{{ auth.isMember ? (auth.me.phone || '未绑定') : (auth.me.stationName || '未分配') }}</strong>
      </div>
    </section>

    <div class="section-heading">
      <h2>{{ auth.isMember || !auth.me ? '常用服务' : '工作助手' }}</h2>
      <span>让操作更简单</span>
    </div>

    <div v-if="auth.me" class="service-grid">
      <button v-if="auth.isMember" class="service-tile" aria-label="扫码加气" @click="showStationEntry = true">
        <div class="tile-top">
          <span class="tile-icon tile-icon--green"><AppIcon name="station" :size="21" /></span>
          <span class="tile-chevron" aria-hidden="true"><AppIcon name="chevron" :size="15" /></span>
        </div>
        <strong>扫码加气</strong>
        <small>扫站点码或输码下单</small>
      </button>
      <button v-if="auth.isMember" class="service-tile" aria-label="会员码" @click="$router.push('/member-token')">
        <div class="tile-top">
          <span class="tile-icon"><AppIcon name="scan" :size="21" /></span>
          <span class="tile-chevron" aria-hidden="true"><AppIcon name="chevron" :size="15" /></span>
        </div>
        <strong>会员码</strong>
        <small>向加气员出示身份</small>
      </button>
      <button v-if="auth.isMember" class="service-tile" aria-label="优惠券" @click="$router.push('/coupons')">
        <div class="tile-top">
          <span class="tile-icon tile-icon--orange"><AppIcon name="ticket" :size="21" /></span>
          <span class="tile-chevron" aria-hidden="true"><AppIcon name="chevron" :size="15" /></span>
        </div>
        <strong>优惠券</strong>
        <small>查看可用加气优惠</small>
      </button>
      <button v-if="auth.isStaff" class="service-tile" aria-label="班次工作台" @click="$router.push('/staff')">
        <div class="tile-top">
          <span class="tile-icon tile-icon--green"><AppIcon name="clock" :size="21" /></span>
          <span class="tile-chevron" aria-hidden="true"><AppIcon name="chevron" :size="15" /></span>
        </div>
        <strong>班次工作台</strong>
        <small>查看当班与服务操作</small>
      </button>
      <button v-if="auth.isStationAdmin" class="service-tile" aria-label="新建采购批次" @click="$router.push('/manager/batches/new')">
        <div class="tile-top">
          <span class="tile-icon"><AppIcon name="plus" :size="21" /></span>
          <span class="tile-chevron" aria-hidden="true"><AppIcon name="chevron" :size="15" /></span>
        </div>
        <strong>新建采购批次</strong>
        <small>录入采购并分次补货</small>
      </button>
      <button class="service-tile" aria-label="我的" @click="$router.push('/mine')">
        <div class="tile-top">
          <span class="tile-icon tile-icon--purple"><AppIcon name="user" :size="21" /></span>
          <span class="tile-chevron" aria-hidden="true"><AppIcon name="chevron" :size="15" /></span>
        </div>
        <strong>我的</strong>
        <small>账号信息与身份管理</small>
      </button>
    </div>

    <div v-else class="welcome-note surface">
      <span class="welcome-icon"><AppIcon name="shield" :size="22" /></span>
      <div>
        <strong>一个入口，连接每次服务</strong>
        <p>授权后查看订单、会员码和账号信息。</p>
      </div>
    </div>

    <section class="journey-note" v-if="auth.isMember || !auth.me">
      <div class="journey-header">
        <span class="journey-badge"><AppIcon name="zap" :size="14" /></span>
        <strong>加气小指南</strong>
      </div>
      <div class="journey-steps">
        <span><b>1</b>绑定手机号</span>
        <i></i>
        <span><b>2</b>扫描站点码</span>
        <i></i>
        <span><b>3</b>确认并付款</span>
      </div>
      <small>预计气量仅供参考，以加气员确认的实际量为准。</small>
    </section>

    <section v-if="loginOptions?.mockMode && !mockPanelHidden" class="mock-login-panel" aria-label="Mock测试登录">
      <div class="mock-login-heading">
        <div>
          <span class="mock-tag">DEV</span>
          <strong>测试用户登录</strong>
        </div>
        <div class="mock-login-controls">
          <span>仅 Mock 环境</span>
          <button type="button" class="mock-toggle-btn" @click="toggleMockPanel">隐藏</button>
        </div>
      </div>
      <p>三个用户相互独立，分别绑定手机号；加气员和站管仍由后台分配。</p>
      <div class="mock-login-users">
        <button v-for="user in loginOptions.users" :key="user.code" type="button"
                :class="{ 'is-selected': user.code === loginOptions.selectedUser }"
                :disabled="loginBusy" @click="onMockLogin(user.code)">
          {{ mockUserLabel(user) }}
        </button>
      </div>
      <p class="mock-login-hint">{{ rememberedLabel ? `本浏览器上次选择：${rememberedLabel}。` : '' }}同时测试多人，请使用不同浏览器或独立浏览器配置文件。同一浏览器的标签页共享登录状态。</p>
    </section>
    <div v-else-if="loginOptionsError" class="mock-login-error" role="status">
      登录方式加载失败，请确认后端已更新并启动。
      <button type="button" :disabled="loginOptionsLoading" @click="loadLoginOptions">重试</button>
    </div>

    <p class="home-footer">CLEAN ENERGY · 便捷服务 · 清晰记录</p>
    <div v-if="loginOptions?.mockMode && mockPanelHidden" class="mock-restore-wrap">
      <button type="button" class="mock-restore-btn" @click="toggleMockPanel">显示测试登录</button>
    </div>
    <StationEntrySheet v-model:show="showStationEntry" />
  </div>
</template>

<script setup>
import AppIcon from '../components/AppIcon.vue'
import StationEntrySheet from '../components/StationEntrySheet.vue'
import { onMounted, computed, ref } from 'vue'
import { useAuthStore } from '../stores/auth'
import { goAuth, fetchLoginOptions } from '../api/request'

const auth = useAuthStore()
const showStationEntry = ref(false)
const roleText = computed(() => ROLE_TEXT[auth.me?.role] || auth.me?.role || '')
const loginOptions = ref(null)
const loginOptionsError = ref(false)
const loginOptionsLoading = ref(false)
const loginBusy = ref(false)
const mockPanelHidden = ref((() => { try { return localStorage.getItem('gas_mock_panel_hidden') === '1' } catch { return false } })())
const MOCK_USER_LABELS = {
  'test-user-1': '加气员',
  'test-user-2': '站点管理员',
  'test-user-3': '待定',
  MOCK: '消费者'
}
function mockUserLabel(user) {
  return MOCK_USER_LABELS[user?.code] || user?.label || ''
}
const rememberedLabel = computed(() => {
  const user = loginOptions.value?.users.find(u => u.code === loginOptions.value.selectedUser)
  return user ? mockUserLabel(user) : ''
})

function toggleMockPanel() {
  mockPanelHidden.value = !mockPanelHidden.value
  try { localStorage.setItem('gas_mock_panel_hidden', mockPanelHidden.value ? '1' : '0') } catch {}
}

const ROLE_TEXT = {
  MEMBER: '消费者',
  STAFF: '加气员',
  STATION_ADMIN: '站点管理员'
}

function onAuth() {
  if (!loginOptions.value || loginBusy.value) return
  loginBusy.value = true
  goAuth('/index')
}

function onMockLogin(code) {
  if (!loginOptions.value?.mockMode || loginBusy.value || !loginOptions.value.users.some(user => user.code === code)) return
  // Keep all business drafts and idempotency records; only invalidate the old login.
  auth.logout()
  loginBusy.value = true
  goAuth('/index', code)
}

async function loadLoginOptions() {
  if (loginOptionsLoading.value) return
  loginOptionsLoading.value = true
  loginOptionsError.value = false
  try { loginOptions.value = await fetchLoginOptions() }
  catch { loginOptions.value = null; loginOptionsError.value = true }
  finally { loginOptionsLoading.value = false }
}

onMounted(async () => {
  loadLoginOptions()
  if (!auth.loggedIn) return
  try {
    await auth.loadMe()
  } catch (e) {
    /* 401 已由拦截器跳授权 */
  }
})
</script>

<style scoped>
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

.home-hero {
  position: relative;
  overflow: hidden;
  margin: 0 16px;
  padding: 22px 20px 20px;
  border-radius: 22px;
  color: #ffffff;
  background: linear-gradient(135deg, #0b2d69 0%, #1656c7 58%, #2279f5 100%);
  box-shadow: 0 14px 32px rgba(17, 74, 184, 0.28);
}
.home-hero--staff {
  background: linear-gradient(135deg, #06332a 0%, #0b6453 58%, #138e74 100%);
  box-shadow: 0 14px 32px rgba(9, 92, 74, 0.28);
}
.home-hero--manager {
  background: linear-gradient(135deg, #101b36 0%, #1d3363 58%, #2b4b8e 100%);
  box-shadow: 0 14px 32px rgba(16, 27, 54, 0.3);
}
.hero-glow {
  position: absolute;
  top: -40px;
  right: -20px;
  width: 170px;
  height: 170px;
  border-radius: 50%;
  background: radial-gradient(circle, rgba(255, 255, 255, 0.2) 0%, transparent 70%);
  pointer-events: none;
}
.hero-art {
  position: absolute;
  top: 14px;
  right: -26px;
  color: #ffffff;
  opacity: 0.11;
  transform: rotate(-10deg);
  pointer-events: none;
}
.hero-top {
  position: relative;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
}
.hero-eyebrow {
  font-size: 10px;
  font-weight: 700;
  letter-spacing: 0.14em;
  color: rgba(255, 255, 255, 0.78);
}
.hero-station-chip {
  padding: 3px 9px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.16);
  color: #ffffff;
  font-size: 10px;
  font-weight: 600;
  max-width: 100%;
  overflow-wrap: anywhere;
}
.home-hero h1 {
  position: relative;
  font-size: 23px;
  font-weight: 800;
  line-height: 1.38;
  margin: 12px 0 6px;
  letter-spacing: -0.02em;
}
.hero-description {
  position: relative;
  color: rgba(255, 255, 255, 0.84);
  font-size: 12px;
  line-height: 1.65;
}
.hero-loading { margin-top: 14px; }
.hero-action {
  position: relative;
  margin-top: 20px;
  height: 46px;
  border: 0;
  border-radius: 13px;
  background: #ffffff;
  color: var(--brand-deep);
  font-weight: 700;
  box-shadow: 0 8px 20px rgba(7, 25, 62, 0.18);
}
.home-hero--staff .hero-action { color: var(--staff-deep); }
.home-hero--manager .hero-action { color: var(--manager-deep); }
.hero-action svg { margin-left: 6px; }

.identity-card {
  display: flex;
  align-items: center;
  gap: 12px;
  margin: 12px 16px 0;
  padding: 13px 15px;
  background: var(--surface);
  border: 1px solid rgba(15, 31, 56, 0.06);
  border-radius: 16px;
  box-shadow: var(--shadow-sm);
}
.identity-avatar {
  width: 38px;
  height: 38px;
  display: grid;
  place-items: center;
  border-radius: 12px;
  color: var(--brand);
  background: var(--brand-soft);
  flex-shrink: 0;
}
.identity-avatar--staff { color: var(--staff); background: var(--staff-soft); }
.identity-avatar--manager { color: var(--manager); background: var(--manager-soft); }
.identity-copy, .identity-extra {
  display: flex;
  flex-direction: column;
  gap: 3px;
  min-width: 0;
}
.identity-card span:not(.identity-avatar) {
  font-size: 10px;
  color: var(--muted);
  font-weight: 500;
}
.identity-card strong {
  font-size: 13px;
  font-weight: 700;
  color: var(--ink);
  overflow-wrap: anywhere;
}
.identity-extra {
  margin-left: auto;
  text-align: right;
}

.service-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 11px;
  padding: 0 16px;
}
.service-tile {
  border: 1px solid rgba(15, 31, 56, 0.06);
  background: var(--surface);
  border-radius: 16px;
  padding: 15px 14px;
  text-align: left;
  color: var(--ink);
  box-shadow: var(--shadow-sm);
  transition: border-color 0.16s ease, transform 0.14s ease, box-shadow 0.16s ease;
}
.service-tile:hover {
  border-color: #c2d7f8;
  box-shadow: var(--shadow-md);
}
.service-tile:active { transform: scale(0.98); }
.tile-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 12px;
}
.tile-icon {
  display: grid;
  place-items: center;
  width: 40px;
  height: 40px;
  border-radius: 12px;
  color: var(--brand);
  background: var(--brand-soft);
}
.tile-icon--orange { color: var(--amber); background: var(--amber-bg); }
.tile-icon--green { color: var(--staff); background: var(--staff-soft); }
.tile-icon--purple { color: var(--gas-lng); background: var(--gas-lng-bg); }
.tile-chevron { color: #b2c0d3; }
.service-tile strong, .service-tile small { display: block; }
.service-tile strong { font-size: 14px; font-weight: 700; color: var(--ink); }
.service-tile small { margin-top: 4px; font-size: 11px; color: var(--muted); line-height: 1.45; }

.welcome-note {
  display: flex;
  align-items: center;
  gap: 13px;
}
.welcome-icon {
  display: grid;
  place-items: center;
  width: 42px;
  height: 42px;
  border-radius: 13px;
  background: var(--brand-soft);
  color: var(--brand);
  flex-shrink: 0;
}
.welcome-note strong { color: var(--ink); font-size: 14px; font-weight: 700; }
.welcome-note p { color: var(--muted); font-size: 12px; margin-top: 4px; line-height: 1.65; }

.journey-note {
  padding: 15px 16px;
  margin: 14px 16px 0;
  border: 1px solid rgba(27, 110, 243, 0.12);
  border-radius: 16px;
  background: linear-gradient(135deg, #ffffff 0%, #f3f7ff 100%);
  box-shadow: var(--shadow-xs);
}
.journey-header {
  display: flex;
  align-items: center;
  gap: 8px;
  color: var(--ink);
  font-size: 13px;
}
.journey-badge {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 24px;
  height: 24px;
  border-radius: 8px;
  background: var(--brand-soft);
  color: var(--brand);
}
.journey-steps {
  display: flex;
  align-items: center;
  gap: 5px;
  margin: 12px 0 9px;
}
.journey-steps span {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 11px;
  font-weight: 600;
  color: var(--ink-2);
  white-space: nowrap;
}
.journey-steps b {
  display: inline-grid;
  place-items: center;
  width: 17px;
  height: 17px;
  border-radius: 50%;
  background: var(--brand);
  color: #ffffff;
  font-size: 10px;
  font-weight: 700;
}
.journey-steps i {
  flex: 1;
  min-width: 6px;
  height: 1.5px;
  background: #cddcf3;
}
.journey-note small {
  display: block;
  font-size: 11px;
  color: var(--muted);
  line-height: 1.6;
}

.mock-login-panel {
  margin: 16px 16px 0;
  padding: 14px 15px;
  border: 1px dashed #bfd1ea;
  border-radius: 16px;
  background: rgba(255, 255, 255, 0.78);
}
.mock-login-heading {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 8px;
  color: var(--ink);
}
.mock-login-heading > div {
  display: flex;
  align-items: center;
  gap: 7px;
}
.mock-tag {
  padding: 2px 6px;
  border-radius: 5px;
  background: #182a4c;
  color: #ffffff;
  font-size: 9px;
  font-weight: 800;
  letter-spacing: 0.08em;
}
.mock-login-heading strong { font-size: 13px; font-weight: 700; }
.mock-login-controls {
  display: flex;
  align-items: center;
  gap: 6px;
}
.mock-login-controls > span {
  font-size: 10px;
  font-weight: 600;
  color: var(--muted);
  background: #eaf0f8;
  padding: 2px 7px;
  border-radius: 999px;
}
.mock-toggle-btn {
  border: 1px solid #d2dfef;
  border-radius: 999px;
  background: #ffffff;
  color: var(--muted);
  padding: 2px 9px;
  font-size: 10px;
  font-weight: 600;
  line-height: 1.6;
  cursor: pointer;
}
.mock-toggle-btn:hover {
  color: var(--brand-deep);
  border-color: #9ec2fa;
  background: #edf4ff;
}
.mock-login-panel p {
  font-size: 11px;
  line-height: 1.65;
  color: var(--muted);
  margin: 8px 0 10px;
}
.mock-login-users {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px;
}
.mock-login-users button, .mock-login-error button {
  border: 1px solid #d2dfef;
  border-radius: 10px;
  background: #ffffff;
  color: var(--ink-2);
  min-height: 42px;
  padding: 8px 10px;
  font: inherit;
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
  transition: all 0.15s ease;
}
.mock-login-users button:hover, .mock-login-error button:hover {
  background: #edf4ff;
  border-color: #9ec2fa;
  color: var(--brand-deep);
}
.mock-login-users button.is-selected {
  background: #edf4ff;
  border-color: var(--brand);
  color: var(--brand-deep);
  box-shadow: 0 2px 8px rgba(27, 110, 243, 0.14);
}
.mock-login-users button:disabled { opacity: 0.5; cursor: wait; }
.mock-login-panel .mock-login-hint { font-size: 10.5px; margin: 10px 0 0; color: var(--muted-2); }
.mock-login-error {
  margin: 14px 16px 0;
  padding: 12px 14px;
  border-radius: 12px;
  background: var(--amber-bg);
  border: 1px solid var(--amber-border);
  color: #8f4e11;
  font-size: 12px;
  line-height: 1.7;
}
.mock-login-error button { margin-left: 8px; min-height: 34px; padding: 4px 12px; }

.home-footer {
  margin: 22px 0 0;
  text-align: center;
  color: var(--muted-2);
  font-size: 10px;
  font-weight: 600;
  letter-spacing: 0.12em;
}
.mock-restore-wrap {
  margin-top: 10px;
  text-align: center;
}
.mock-restore-btn {
  border: 1px dashed #cbd8e8;
  border-radius: 999px;
  background: transparent;
  color: var(--muted-2);
  padding: 4px 12px;
  font-size: 10.5px;
  font-weight: 600;
  cursor: pointer;
}
.mock-restore-btn:hover {
  color: var(--brand-deep);
  border-color: #9ec2fa;
  background: #f4f8ff;
}
</style>
