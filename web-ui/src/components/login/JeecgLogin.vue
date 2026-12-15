<template>
  <div class="jc-page">
    <div class="jc-grid"></div>
    <div class="jc-glow jc-glow-1"></div>
    <div class="jc-glow jc-glow-2"></div>

    <div class="jc-panel">
      <div class="jc-head">
        <div class="jc-logo">
          <svg viewBox="0 0 48 48" width="34" height="34" aria-hidden="true">
            <rect x="3" y="3" width="42" height="42" rx="10" fill="#fff" opacity="0.16" />
            <path d="M16 15h6.4c5 0 8.1 3 8.1 8.2 0 5-3.1 8.3-8.1 8.3H20V35h-4V15zm4 4v8.5h2.3c2.6 0 4.1-1.5 4.1-4.3 0-2.7-1.5-4.2-4.1-4.2H20z" fill="#fff" />
            <circle cx="35" cy="14" r="4" fill="#5ad8a6" />
          </svg>
          <span>JeecgBoot</span>
        </div>
        <h1>JeecgBoot 企业级低代码平台</h1>
        <p>积木式低代码 · 零代码 · AI 赋能 · 快速交付</p>
      </div>

      <form class="jc-card" autocomplete="on" @submit.prevent="loginSubmit">
        <div class="jc-tabs">
          <span class="jc-tab active">账号登录</span>
        </div>

        <div class="jc-field" :class="{ focus: focusUser }">
          <span class="jc-icon">
            <svg viewBox="0 0 24 24" width="17" height="17" aria-hidden="true">
              <circle cx="12" cy="8" r="4" fill="none" stroke="currentColor" stroke-width="1.8" />
              <path d="M4 20c0-3.6 3.6-6 8-6s8 2.4 8 6" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" />
            </svg>
          </span>
          <input
            id="jc-username"
            ref="userInput"
            v-model="username"
            type="text"
            name="username"
            placeholder="请输入登录账号"
            autocomplete="username"
            maxlength="64"
            @focus="focusUser = true"
            @blur="focusUser = false"
          />
        </div>

        <div class="jc-field" :class="{ focus: focusPwd }">
          <span class="jc-icon">
            <svg viewBox="0 0 24 24" width="17" height="17" aria-hidden="true">
              <rect x="4" y="10" width="16" height="10" rx="2" fill="none" stroke="currentColor" stroke-width="1.8" />
              <path d="M8 10V7a4 4 0 0 1 8 0v3" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" />
            </svg>
          </span>
          <input
            id="jc-password"
            ref="pwdInput"
            v-model="password"
            type="password"
            name="password"
            placeholder="请输入登录密码"
            autocomplete="current-password"
            maxlength="128"
            @focus="focusPwd = true"
            @blur="focusPwd = false"
          />
        </div>

        <div class="jc-row">
          <label class="jc-check">
            <input v-model="rememberMe" type="checkbox" />
            <span>记住账号</span>
          </label>
          <span class="jc-link">忘记密码</span>
        </div>

        <div v-if="error" class="jc-error">{{ error }}</div>

        <button type="submit" class="jc-btn" :disabled="loading">
          {{ loading ? '登 录 中...' : '登 录' }}
        </button>

        <div class="jc-foot">Copyright © {{ year }} jeecg.com All Rights Reserved.</div>
      </form>
    </div>
  </div>
</template>

<script setup lang="ts">
import { onMounted, onUnmounted, ref } from 'vue';
import { ApiError, apiRequest } from '../../api/client';
import type { UserInfo } from '../../types';

const SAVED_USER_KEY = 'portal_saved_username';
const year = new Date().getFullYear();

const emit = defineEmits<{
  (e: 'logged-in', user: UserInfo): void;
}>();

function loadRememberedUser(): string {
  try {
    return localStorage.getItem(SAVED_USER_KEY) || '';
  } catch {
    return '';
  }
}

const username = ref(loadRememberedUser());
const password = ref('');
const rememberMe = ref(Boolean(username.value));
const error = ref('');
const loading = ref(false);
const focusUser = ref(false);
const focusPwd = ref(false);
const userInput = ref<HTMLInputElement | null>(null);
const pwdInput = ref<HTMLInputElement | null>(null);

async function loginSubmit() {
  if (loading.value) return;
  const name = username.value.trim();
  if (!name) {
    error.value = '请输入登录账号';
    userInput.value?.focus();
    return;
  }
  if (!password.value) {
    error.value = '请输入登录密码';
    pwdInput.value?.focus();
    return;
  }
  error.value = '';
  loading.value = true;
  try {
    const res = await apiRequest<UserInfo>('/api/auth/login', {
      method: 'POST',
      body: JSON.stringify({ username: name, password: password.value })
    });
    try {
      if (rememberMe.value) localStorage.setItem(SAVED_USER_KEY, name);
      else localStorage.removeItem(SAVED_USER_KEY);
    } catch {
      // ignore storage errors
    }
    emit('logged-in', res);
  } catch (e) {
    const err = e as ApiError;
    error.value = err.message || '用户名或密码错误';
  } finally {
    loading.value = false;
  }
}

onMounted(() => {
  document.title = 'JeecgBoot 管理系统';
  userInput.value?.focus();
});

onUnmounted(() => {
  document.title = '综合业务管理系统';
});
</script>

<style scoped>
.jc-page {
  position: fixed;
  inset: 0;
  overflow: auto;
  display: flex;
  align-items: center;
  justify-content: center;
  background: linear-gradient(135deg, #1d4ed8 0%, #2563eb 45%, #0ea5e9 100%);
  font-family: 'Helvetica Neue', Helvetica, 'PingFang SC', 'Hiragino Sans GB', 'Microsoft YaHei', Arial, sans-serif;
  color: #1f2937;
  padding: 24px;
  box-sizing: border-box;
}

.jc-grid {
  position: fixed;
  inset: 0;
  background-image: linear-gradient(rgba(255, 255, 255, 0.06) 1px, transparent 1px),
    linear-gradient(90deg, rgba(255, 255, 255, 0.06) 1px, transparent 1px);
  background-size: 44px 44px;
  pointer-events: none;
}

.jc-glow {
  position: fixed;
  border-radius: 50%;
  filter: blur(2px);
  pointer-events: none;
}
.jc-glow-1 {
  width: 520px;
  height: 520px;
  background: radial-gradient(circle, rgba(90, 216, 166, 0.28) 0%, rgba(90, 216, 166, 0) 70%);
  left: -120px;
  bottom: -180px;
}
.jc-glow-2 {
  width: 560px;
  height: 560px;
  background: radial-gradient(circle, rgba(255, 255, 255, 0.18) 0%, rgba(255, 255, 255, 0) 70%);
  right: -160px;
  top: -200px;
}

.jc-panel {
  position: relative;
  z-index: 1;
  width: 100%;
  max-width: 420px;
  display: flex;
  flex-direction: column;
  align-items: center;
}

.jc-head {
  text-align: center;
  color: #fff;
  margin-bottom: 22px;
}

.jc-logo {
  display: inline-flex;
  align-items: center;
  gap: 10px;
  font-size: 26px;
  font-weight: 700;
  letter-spacing: 0.5px;
  margin-bottom: 10px;
}

.jc-head h1 {
  font-size: 19px;
  font-weight: 600;
  margin: 0 0 6px;
  letter-spacing: 0.5px;
}

.jc-head p {
  margin: 0;
  font-size: 12.5px;
  opacity: 0.82;
}

.jc-card {
  width: 100%;
  background: #fff;
  border-radius: 12px;
  padding: 26px 30px 22px;
  box-sizing: border-box;
  box-shadow: 0 18px 50px rgba(8, 30, 80, 0.28);
}

.jc-tabs {
  display: flex;
  align-items: center;
  margin-bottom: 20px;
  border-bottom: 1px solid #eef1f6;
}
.jc-tab {
  position: relative;
  padding: 0 2px 10px;
  font-size: 15px;
  font-weight: 600;
  color: #1d4ed8;
}
.jc-tab.active::after {
  content: '';
  position: absolute;
  left: 0;
  right: 0;
  bottom: -1px;
  height: 2px;
  background: #1d4ed8;
  border-radius: 2px;
}

.jc-field {
  display: flex;
  align-items: center;
  height: 44px;
  border: 1px solid #dbe2ea;
  border-radius: 8px;
  padding: 0 12px;
  margin-bottom: 16px;
  background: #f8fafc;
  transition: border-color 0.2s, box-shadow 0.2s, background 0.2s;
}
.jc-field.focus {
  background: #fff;
  border-color: #2563eb;
  box-shadow: 0 0 0 3px rgba(37, 99, 235, 0.14);
}
.jc-icon {
  display: inline-flex;
  align-items: center;
  color: #94a3b8;
  margin-right: 10px;
}
.jc-field.focus .jc-icon {
  color: #2563eb;
}
.jc-field input {
  flex: 1;
  border: 0;
  outline: 0;
  background: transparent;
  font-size: 14px;
  color: #1f2937;
  height: 100%;
  padding: 0;
}
.jc-field input::placeholder {
  color: #a3adba;
}

.jc-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 12.5px;
  color: #64748b;
  margin-bottom: 16px;
}
.jc-check {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  cursor: pointer;
  user-select: none;
}
.jc-link {
  color: #2563eb;
  cursor: pointer;
}

.jc-error {
  background: #fef2f2;
  border: 1px solid #fecaca;
  color: #dc2626;
  font-size: 12.5px;
  border-radius: 6px;
  padding: 8px 10px;
  margin-bottom: 14px;
}

.jc-btn {
  width: 100%;
  height: 44px;
  border: 0;
  border-radius: 8px;
  background: linear-gradient(90deg, #2563eb 0%, #3b82f6 55%, #0ea5e9 100%);
  color: #fff;
  font-size: 15px;
  font-weight: 600;
  letter-spacing: 3px;
  cursor: pointer;
  box-shadow: 0 8px 18px rgba(37, 99, 235, 0.28);
  transition: filter 0.2s, transform 0.1s;
}
.jc-btn:hover:not(:disabled) {
  filter: brightness(1.06);
}
.jc-btn:active:not(:disabled) {
  transform: translateY(1px);
}
.jc-btn:disabled {
  opacity: 0.72;
  cursor: default;
}

.jc-foot {
  margin-top: 20px;
  text-align: center;
  font-size: 11.5px;
  color: #9aa4b2;
}
</style>
