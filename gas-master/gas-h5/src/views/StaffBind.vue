<template>
  <div class="app-page">
    <van-nav-bar title="工作身份" left-arrow @click-left="$router.back()" />
    <van-notice-bar v-if="error" :text="error" wrapable :scrollable="false" />
    <section v-if="auth.me" class="work-card">
      <div class="work-heading">
        <span class="work-icon" :class="{ 'is-ready': auth.isStaff || auth.isStationAdmin }"><AppIcon name="staff" :size="22" /></span>
        <h1>{{ roleText }}</h1>
        <van-button size="small" plain icon="replay" :loading="loading" aria-label="刷新身份" @click="refresh">刷新</van-button>
      </div>
      <dl class="work-details">
        <div><dt>手机号</dt><dd>{{ auth.me.phone || '未验证' }}</dd></div>
        <div><dt>所属站点</dt><dd>{{ auth.me.stationName || '未分配' }}</dd></div>
        <div><dt>用户编号</dt><dd>{{ auth.me.memberId || '—' }}</dd></div>
      </dl>
      <p v-if="!auth.phoneBound" class="work-guide">先验证手机号，再联系管理员分配岗位和站点。</p>
      <p v-else-if="!auth.isStaff && !auth.isStationAdmin" class="work-guide">将用户编号告知管理员，分配完成后点击刷新。</p>
    </section>

    <div v-if="auth.me && (!auth.phoneBound || auth.isStaff || auth.isStationAdmin)" class="submit">
      <van-button v-if="!auth.phoneBound" block round type="primary" @click="$router.push('/bind')">验证手机号</van-button>
      <van-button v-else-if="auth.isStaff" block round type="primary" class="staff-btn" @click="$router.push('/staff')">进入员工工作台</van-button>
      <van-button v-else-if="auth.isStationAdmin" block round type="primary" class="manager-btn" @click="$router.push('/manager')">进入站管工作台</van-button>
    </div>
    <div v-if="!auth.me" class="work-loading"><van-button plain :loading="loading" @click="refresh">刷新身份</van-button></div>
  </div>
</template>
<script setup>
import AppIcon from '../components/AppIcon.vue'
import { computed, onMounted, ref } from 'vue'
import { useAuthStore } from '../stores/auth'
const auth = useAuthStore()
const loading = ref(false), error = ref('')
const roleText = computed(() => ({ STAFF: '加气员', STATION_ADMIN: '站点管理员' }[auth.me?.role] || '未分配岗位'))
async function refresh() {
  if (loading.value) return
  loading.value = true; error.value = ''
  try { await auth.loadMe() }
  catch { error.value = '工作身份刷新失败，请重试；当前显示为上次获取的信息。' }
  finally { loading.value = false }
}
onMounted(refresh)
</script>
<style scoped>
.work-card { margin: 14px 16px 0; padding: 16px; border: 1px solid var(--line-strong); border-radius: 14px; background: var(--surface); }
.work-heading { display: flex; align-items: center; gap: 10px; padding-bottom: 14px; border-bottom: 1px solid var(--line); }
.work-icon { display: grid; place-items: center; width: 38px; height: 38px; flex-shrink: 0; border-radius: 11px; background: var(--brand-soft); color: var(--brand); }
.work-icon.is-ready { color: var(--staff); background: var(--staff-soft); }
.work-heading h1 { flex: 1; min-width: 0; margin: 0; color: var(--ink); font-size: 16px; font-weight: 700; line-height: 1.5; }
.work-heading .van-button { flex-shrink: 0; border-color: var(--line-strong); color: var(--ink-2); box-shadow: none; min-height: 32px; padding: 0 10px; }
.work-details { margin: 10px 0 0; }
.work-details > div { display: flex; align-items: baseline; gap: 12px; padding: 6px 0; font-size: 13px; line-height: 1.6; }
.work-details dt { color: var(--muted); flex-shrink: 0; }
.work-details dd { flex: 1; min-width: 0; margin: 0; text-align: right; color: var(--ink-2); overflow-wrap: anywhere; }
.work-guide { margin: 12px 0 0; padding-top: 12px; border-top: 1px solid var(--line); font-size: 12px; line-height: 1.7; color: var(--muted); }
.submit { padding-top: 14px; }
.submit .van-button { height: 42px; border-radius: 12px; font-size: 14px; box-shadow: none; }
.staff-btn { background: var(--staff); border-color: var(--staff); }
.manager-btn { background: var(--manager); border-color: var(--manager); }
.work-loading { padding: 24px 16px; text-align: center; }
</style>
