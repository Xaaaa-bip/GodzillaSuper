<template>
  <div v-if="loading" class="login-loading">
    <div class="login-loading-spinner"></div>
    <div>正在加载登录页...</div>
  </div>
  <CustomLogin v-else-if="customPage" :page="customPage" @logged-in="onLoggedIn" />
  <TopSecLogin v-else-if="style === 'topsec'" @logged-in="onLoggedIn" />
  <JeecgLogin v-else-if="style === 'jeecg'" @logged-in="onLoggedIn" />
  <RuoYiLogin v-else @logged-in="onLoggedIn" />
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue';
import { apiRequest } from '../api/client';
import type { UserInfo } from '../types';
import CustomLogin from './login/CustomLogin.vue';
import JeecgLogin from './login/JeecgLogin.vue';
import RuoYiLogin from './login/RuoYiLogin.vue';
import TopSecLogin from './login/TopSecLogin.vue';

interface PolicyInfo {
  loginStyle?: string;
  customPage?: string;
}

const emit = defineEmits<{
  (e: 'logged-in', user: UserInfo): void;
}>();

const style = ref<'ruoyi' | 'jeecg' | 'topsec'>('ruoyi');
const customPage = ref('');
const loading = ref(true);

function onLoggedIn(user: UserInfo) {
  emit('logged-in', user);
}

onMounted(async () => {
  try {
    const policy = await apiRequest<PolicyInfo>('/api/auth/policy');
    const cp = String(policy.customPage || '').trim();
    if (cp) {
      customPage.value = cp;
    } else if (policy.loginStyle === 'jeecg' || policy.loginStyle === 'topsec') {
      style.value = policy.loginStyle;
    }
  } catch {
    // fall back to default RuoYi style
  }
  loading.value = false;
  document.title = customPage.value
    ? '系统登录'
    : style.value === 'jeecg'
      ? 'JeecgBoot 管理系统'
      : style.value === 'topsec'
        ? '天融信'
        : 'RuoYi 后台管理系统';
});
</script>

<style scoped>
.login-loading {
  position: fixed;
  inset: 0;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 14px;
  background: #f5f7fa;
  color: #606266;
  font: 13px/1.5 'Microsoft YaHei', Arial, sans-serif;
}
.login-loading-spinner {
  width: 28px;
  height: 28px;
  border-radius: 50%;
  border: 3px solid #dcdfe6;
  border-top-color: #409eff;
  animation: gsl-login-spin 0.8s linear infinite;
}
@keyframes gsl-login-spin {
  to {
    transform: rotate(360deg);
  }
}
</style>
