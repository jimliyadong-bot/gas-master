<template>
  <div class="app-page">
    <van-nav-bar title="工作身份" left-arrow @click-left="$router.back()" />
    <PageIntro icon="staff" tone="green" eyebrow="WORK IDENTITY" title="查看你的工作身份" description="先验证手机号，再由后台管理员分配岗位和所属站点。" />
    <van-cell-group v-if="auth.me" inset>
      <van-cell title="H5用户编号" :value="String(auth.me.memberId || '')" />
      <van-cell title="手机号" :value="auth.me.phone || '未验证'" />
      <van-cell title="工作岗位" :value="roleText" />
      <van-cell title="所属站点" :value="auth.me.stationName || '未分配'" />
    </van-cell-group>
    <div class="submit">
      <van-button v-if="!auth.phoneBound" block round type="primary" @click="$router.push('/bind')">验证手机号</van-button>
      <van-button v-else-if="auth.isStaff" block round type="primary" @click="$router.push('/staff')">进入员工工作台</van-button>
      <van-button v-else-if="auth.isStationAdmin" block round type="primary" @click="$router.push('/manager')">进入站管工作台</van-button>
      <p v-else role="status">手机号已验证。请将H5用户编号告知管理员，由管理员在后台分配工作身份。</p>
      <van-button block plain round :loading="loading" @click="refresh">刷新身份</van-button>
    </div>
  </div>
</template>
<script setup>
import { computed, onMounted, ref } from 'vue'
import { useAuthStore } from '../stores/auth'
const auth = useAuthStore()
const loading = ref(false)
const roleText = computed(() => ({ STAFF: '加气员', STATION_ADMIN: '站管' }[auth.me?.role] || '未分配工作岗位'))
async function refresh() { loading.value = true; try { await auth.loadMe() } catch {} finally { loading.value = false } }
onMounted(refresh)
</script>
<style scoped>
.submit { padding-top: 24px; display: grid; gap: 14px; }
.submit p { line-height: 1.8; color: var(--muted); }
</style>
