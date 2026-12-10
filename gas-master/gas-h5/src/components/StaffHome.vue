<template>
  <div class="staff-home-content">
    <section class="station-card" aria-label="本站当班状态">
      <div class="station-heading">
        <span>所属站点</span>
        <van-button size="mini" plain icon="replay" aria-label="刷新当班状态" :loading="loading" :disabled="!auth.phoneBound" @click="load">刷新</van-button>
      </div>
      <h1>{{ auth.me?.stationName || '站点信息待确认' }}</h1>
      <div v-if="!auth.phoneBound" class="shift-state"><span>验证手机号后查看当班信息</span></div>
      <div v-else-if="loading" class="shift-state" role="status"><van-loading size="14">正在读取当班状态…</van-loading></div>
      <div v-else-if="failed" class="shift-state shift-state--error" role="status">当班状态加载失败，请刷新重试</div>
      <div v-else-if="work" class="shift-state">
        <span class="shift-status" :class="{ 'shift-status--active': work.myShift }"><i></i>{{ work.myShift ? '本人当班' : work.activeShift ? '他人当班' : '未开始当班' }}</span>
        <span v-if="work.activeShift" class="shift-person">{{ work.activeShift.staffName }}</span>
      </div>
      <p v-if="work?.activeShift?.startedAt" class="shift-time">开始于 {{ work.activeShift.startedAt }}</p>
      <van-button v-if="!auth.phoneBound" block type="primary" class="workspace-button" to="/bind">验证手机号</van-button>
      <van-button v-else block type="primary" class="workspace-button" aria-label="员工工作台" to="/staff">员工工作台<AppIcon name="arrow" :size="17" /></van-button>
      <p class="workspace-description">当班管理 · 本站待办 · 交班记录</p>
    </section>

    <div class="quick-heading"><h2>常用操作</h2><span>本人当班后可用</span></div>
    <div class="quick-actions">
      <button type="button" :disabled="!canOperate" @click="navigate('/staff/redeem')">
        <span class="quick-icon"><AppIcon name="scan" :size="24" /></span>
        <strong>扫码核销</strong><small>扫描司机核销码</small>
      </button>
      <button type="button" :disabled="!canOperate" @click="navigate('/staff/proxy')">
        <span class="quick-icon"><AppIcon name="order" :size="24" /></span>
        <strong>会员代下单</strong><small>扫描司机会员码</small>
      </button>
    </div>
    <p v-if="auth.phoneBound && !loading && !failed && work && !work.myShift" class="shift-hint">{{ work.activeShift ? '当前由其他员工当班，交班后可进入工作台接班。' : '请先进入工作台开始当班。' }}</p>
  </div>
</template>

<script setup>
import { computed, ref, watch, onUnmounted } from 'vue'
import { useRouter } from 'vue-router'
import { useAuthStore } from '../stores/auth'
import { staffWorkbench } from '../api/h5'
import AppIcon from './AppIcon.vue'

const auth = useAuthStore()
const router = useRouter()
const work = ref(null)
const loading = ref(false)
const failed = ref(false)
const loadedIdentity = ref('')
const identity = computed(() => JSON.stringify([auth.token, auth.me?.memberId, auth.me?.authVersion, auth.me?.bindingId, auth.me?.stationId, auth.isStaff, auth.phoneBound]))
let generation = 0
const canOperate = computed(() => loadedIdentity.value === identity.value && auth.isStaff && auth.phoneBound && !loading.value && !failed.value && work.value?.myShift === true)
function navigate(path) { if (canOperate.value) router.push(path) }
async function load() {
  const sequence = ++generation
  const owner = identity.value
  const current = () => sequence === generation && owner === identity.value
  work.value = null
  loadedIdentity.value = ''
  failed.value = false
  loading.value = false
  if (!auth.loggedIn || !auth.isStaff || !auth.phoneBound) return
  loading.value = true
  try {
    const response = await staffWorkbench()
    if (current()) {
      work.value = response.data
      loadedIdentity.value = owner
      failed.value = !response.data
    }
  } catch {
    if (current()) failed.value = true
  } finally {
    if (current()) loading.value = false
  }
}
watch(identity, load, { immediate: true })
onUnmounted(() => { generation++ })
</script>

<style scoped>
.staff-home-content { padding: 0 16px; }
.station-card { padding: 16px; border: 1px solid var(--staff-border); border-radius: 16px; background: var(--surface); }
.station-heading { display: flex; align-items: center; justify-content: space-between; gap: 12px; font-size: 11px; color: var(--muted); }
.station-heading .van-button { min-height: 28px; padding: 0 8px; border: 0; background: var(--staff-soft); color: var(--staff-deep); border-radius: 7px; box-shadow: none; }
.station-card h1 { margin: 10px 0 12px; font-size: 20px; line-height: 1.45; color: var(--ink); overflow-wrap: anywhere; }
.shift-state { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; min-height: 26px; font-size: 12px; color: var(--muted); }
.shift-status { display: inline-flex; align-items: center; gap: 5px; border-radius: 6px; padding: 4px 8px; background: #f1f4f8; color: var(--ink-2); font-size: 11px; font-weight: 600; }
.shift-status i { width: 5px; height: 5px; border-radius: 50%; background: currentColor; }
.shift-status--active { color: var(--staff-deep); background: var(--staff-soft); }
.shift-person { overflow-wrap: anywhere; }
.shift-state--error { color: #a95f08; }
.shift-time { margin: 8px 0 0; color: var(--muted); font-size: 11px; line-height: 1.5; }
.workspace-button { margin-top: 16px; height: 44px; border-radius: 11px; background: var(--staff); border-color: var(--staff); box-shadow: none; }
.workspace-button svg { margin-left: 10px; }
.workspace-description { margin: 10px 0 0; text-align: center; font-size: 11px; color: var(--muted); }
.quick-heading { display: flex; align-items: baseline; justify-content: space-between; gap: 8px; margin: 22px 0 10px; }
.quick-heading h2 { margin: 0; font-size: 15px; color: var(--ink); }
.quick-heading > span { font-size: 11px; color: var(--muted); }
.quick-actions { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 12px; }
.quick-actions button { padding: 16px; border: 1px solid var(--line-strong); border-radius: 14px; background: var(--surface); text-align: left; color: var(--ink); cursor: pointer; }
.quick-icon { display: grid; place-items: center; width: 40px; height: 40px; margin-bottom: 12px; border-radius: 11px; background: var(--staff-soft); color: var(--staff); }
.quick-actions strong { display: block; font-size: 15px; line-height: 1.5; }
.quick-actions small { display: block; margin-top: 4px; font-size: 11px; color: var(--muted); line-height: 1.5; }
.quick-actions button:disabled { cursor: default; color: var(--muted); background: #f8fafc; }
.quick-actions button:disabled .quick-icon { background: #edf1f6; color: #8393a9; }
.quick-actions button:enabled:active { background: var(--staff-soft); }
.quick-actions button:focus-visible { outline: 2px solid var(--staff); outline-offset: 2px; }
.shift-hint { margin: 12px 2px 0; font-size: 11px; line-height: 1.7; color: var(--muted); }
</style>
