<template>
  <div class="app-shell">
    <router-view v-slot="{ Component, route }">
      <component :is="Component" :key="route.fullPath" />
    </router-view>
    <AppTabs />
  </div>
</template>

<script setup>
import AppTabs from './components/AppTabs.vue'
import { onMounted, onUnmounted } from 'vue'
import { useRouter } from 'vue-router'
import { useAuthStore } from './stores/auth'
const auth = useAuthStore(), router = useRouter()
function storageChanged(event) {
  if (event.key === 'h5_token' || event.key === null) {
    auth.token = localStorage.getItem('h5_token') || ''; auth.me = null
    router.replace('/index')
  }
}
function refreshIdentity() { if (!document.hidden && auth.token) auth.loadMe().catch(() => {}) }
onMounted(() => { window.addEventListener('storage', storageChanged); document.addEventListener('visibilitychange', refreshIdentity) })
onUnmounted(() => { window.removeEventListener('storage', storageChanged); document.removeEventListener('visibilitychange', refreshIdentity) })
</script>
