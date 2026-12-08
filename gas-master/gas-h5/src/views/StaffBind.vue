<template>
  <div class="app-page">
    <van-nav-bar title="工作身份" left-arrow @click-left="$router.back()" />
    <PageIntro icon="staff" tone="green" eyebrow="WORK IDENTITY" title="查看你的工作身份" description="先验证手机号，再由后台管理员分配岗位和所属站点。" />

    <section v-if="auth.me" class="work-id-banner">
      <div>
        <span>H5用户编号（用于后台分配）</span>
        <strong>#{{ auth.me.memberId || '—' }}</strong>
      </div>
      <span class="work-status-pill" :class="{ 'is-ready': auth.isStaff || auth.isStationAdmin }">
        <AppIcon :name="auth.isStaff || auth.isStationAdmin ? 'badge' : 'clock'" :size="14" />
        {{ roleText }}
      </span>
    </section>

    <van-cell-group v-if="auth.me" inset title="身份详情">
      <van-cell title="H5用户编号" :value="String(auth.me.memberId || '')" />
      <van-cell title="手机号" :value="auth.me.phone || '未验证'" />
      <van-cell title="工作岗位" :value="roleText" />
      <van-cell title="所属站点" :value="auth.me.stationName || '未分配'" />
    </van-cell-group>

    <div class="submit">
      <van-button v-if="!auth.phoneBound" block round type="primary" @click="$router.push('/bind')">验证手机号</van-button>
      <van-button v-else-if="auth.isStaff" block round type="primary" class="staff-btn" @click="$router.push('/staff')">进入员工工作台</van-button>
      <van-button v-else-if="auth.isStationAdmin" block round type="primary" class="manager-btn" @click="$router.push('/manager')">进入站管工作台</van-button>
      <div v-else class="pending-guide" role="status">
        <AppIcon name="shield" :size="18" />
        <p>手机号已验证。请将H5用户编号告知管理员，由管理员在后台分配工作身份。</p>
      </div>
      <van-button block plain round :loading="loading" @click="refresh">刷新身份</van-button>
    </div>
  </div>
</template>
<script setup>
import AppIcon from '../components/AppIcon.vue'
import { computed, onMounted, ref } from 'vue'
import { useAuthStore } from '../stores/auth'
const auth = useAuthStore()
const loading = ref(false)
const roleText = computed(() => ({ STAFF: '加气员', STATION_ADMIN: '站管' }[auth.me?.role] || '未分配工作岗位'))
async function refresh() { loading.value = true; try { await auth.loadMe() } catch {} finally { loading.value = false } }
onMounted(refresh)
</script>
<style scoped>
.work-id-banner {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin: 0 16px 4px;
  padding: 16px 18px;
  border-radius: 18px;
  color: #ffffff;
  background: linear-gradient(135deg, #073930 0%, #0d745f 100%);
  box-shadow: 0 10px 24px rgba(9, 92, 74, 0.22);
}
.work-id-banner span:first-child {
  display: block;
  font-size: 11px;
  color: rgba(255, 255, 255, 0.78);
}
.work-id-banner strong {
  display: block;
  margin-top: 4px;
  font-size: 24px;
  font-weight: 800;
  letter-spacing: -0.02em;
}
.work-status-pill {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 6px 11px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.16);
  color: #ffffff;
  font-size: 11px;
  font-weight: 700;
  white-space: nowrap;
}
.work-status-pill.is-ready {
  background: rgba(94, 242, 190, 0.22);
  color: #c8ffea;
}
.submit { padding-top: 18px; display: grid; gap: 12px; }
.pending-guide {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  padding: 14px 15px;
  border-radius: 14px;
  background: var(--staff-soft);
  border: 1px solid var(--staff-border);
  color: var(--staff-deep);
}
.pending-guide p { font-size: 12px; line-height: 1.7; color: var(--staff-deep); }
.staff-btn {
  background: linear-gradient(135deg, #129c7c 0%, #0a6d57 100%) !important;
  box-shadow: var(--shadow-staff) !important;
}
.manager-btn {
  background: linear-gradient(135deg, #2d4b8c 0%, #172a57 100%) !important;
  box-shadow: var(--shadow-manager) !important;
}
</style>
