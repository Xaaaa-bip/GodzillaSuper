<template>
  <div v-if="loading" class="login-loading">
    <div class="login-loading-spinner"></div>
    <div>正在加载登录页...</div>
  </div>
  <CustomLogin v-else-if="customPage" :page="customPage" @logged-in="onLoggedIn" />
  <TopSecLogin v-else-if="style === 'topsec'" @logged-in="onLoggedIn" />
  <JeecgLogin v-else-if="style === 'jeecg'" @logged-in="onLoggedIn" />
  <RuoYiLogin v-else-if="style === 'ruoyi'" @logged-in="onLoggedIn" />
  <CustomLogin v-else :builtin="style" @logged-in="onLoggedIn" />
</template>

<script setup lang="ts">
import { onMounted, onUnmounted, ref } from 'vue';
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

const BUILTIN_TITLES: Record<string, string> = {
  qax: '奇安信',
  dbapp: '明御APT攻击预警平台',
  nsfocus: '绿盟NF防火墙',
  finereport: '数据决策系统',
  hoyoverse: '账号登录'
};

const style = ref<string>('ruoyi');
const customPage = ref('');
const loading = ref(true);
let disposed = false;

function onLoggedIn(user: UserInfo) {
  disposed = true;
  emit('logged-in', user);
}

onMounted(async () => {
  try {
    const policy = await apiRequest<PolicyInfo>('/api/auth/policy');
    if (disposed) return;
    const cp = String(policy.customPage || '').trim();
    if (cp) {
      customPage.value = cp;
    } else if (policy.loginStyle && String(policy.loginStyle).trim()) {
      style.value = String(policy.loginStyle).trim();
    }
  } catch {
    // fall back to default RuoYi style
  }
  if (disposed) return;
  loading.value = false;
  document.title = customPage.value
    ? '系统登录'
    : style.value === 'topsec'
      ? '天融信'
      : style.value === 'ruoyi'
        ? 'RuoYi 后台管理系统'
        : style.value === 'jeecg'
          ? 'JeecgBoot 管理系统'
          : (BUILTIN_TITLES[style.value] || '系统登录');
});

onUnmounted(() => {
  disposed = true;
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
