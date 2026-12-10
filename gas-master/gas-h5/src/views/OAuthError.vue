<template>
  <main class="app-page">
    <van-empty description="授权未完成，请确认微信浏览器允许 Cookie 后重试。">
      <van-button type="primary" @click="retry">重新授权</van-button>
    </van-empty>
  </main>
</template>

<script setup>
import { useRoute } from 'vue-router'
import { goAuth } from '../api/request'

const route = useRoute()
function retry() {
  const target = route.query.target
  const local = typeof target === 'string' && target.startsWith('/') && !target.startsWith('//') && !target.includes('\\')
  goAuth(local ? target : '/index')
}
</script>
