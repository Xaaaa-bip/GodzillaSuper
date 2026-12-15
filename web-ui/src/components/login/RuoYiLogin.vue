<template>
  <div class="ry-page">
    <div class="ry-left">
      <div class="ry-blob ry-blob-1"></div>
      <div class="ry-blob ry-blob-2"></div>
      <div class="ry-left-inner">
        <div class="ry-brand">
          <div class="ry-logo">
            <svg viewBox="0 0 48 48" width="40" height="40" aria-hidden="true">
              <rect x="3" y="3" width="42" height="42" rx="11" fill="rgba(255,255,255,.18)" stroke="rgba(255,255,255,.6)" stroke-width="2" />
              <path d="M14 32V16h10.5c4.4 0 7 2.4 7 6 0 2.6-1.4 4.4-3.8 5.2L32 32h-4.6l-3.6-4.4H18V32h-4zm4-7.6h6c2.3 0 3.5-1 3.5-2.7 0-1.7-1.2-2.6-3.5-2.6h-6v5.3z" fill="#fff" />
            </svg>
            <span>RuoYi</span>
          </div>
          <h1>RuoYi 后台管理系统</h1>
          <p class="ry-tagline">基于 SpringBoot + Vue 的前后端分离权限管理系统</p>
          <ul class="ry-points">
            <li>通用权限管理 · 部门 / 角色 / 菜单 / 数据权限</li>
            <li>代码生成器 · 一键生成前后端 CRUD 代码</li>
            <li>响应式布局 · 多主题 · 完善的系统监控</li>
          </ul>
        </div>
        <div class="ry-left-foot">© {{ year }} RuoYi Management System</div>
      </div>
    </div>

    <div class="ry-right">
      <form class="ry-card" autocomplete="on" @submit.prevent="loginSubmit">
        <h2>登 录</h2>
        <p class="ry-sub">欢迎使用 RuoYi 后台管理系统</p>

        <div class="ry-field" :class="{ focus: focusUser }">
          <span class="ry-icon">
            <svg viewBox="0 0 24 24" width="18" height="18" aria-hidden="true">
              <circle cx="12" cy="8" r="4" fill="none" stroke="currentColor" stroke-width="1.8" />
              <path d="M4 20c0-3.6 3.6-6 8-6s8 2.4 8 6" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" />
            </svg>
          </span>
          <input
            id="ry-username"
            ref="userInput"
            v-model="username"
            type="text"
            placeholder="请输入账号"
            name="username"
            autocomplete="username"
            maxlength="64"
            @focus="focusUser = true"
            @blur="focusUser = false"
          />
        </div>

        <div class="ry-field" :class="{ focus: focusPwd }">
          <span class="ry-icon">
            <svg viewBox="0 0 24 24" width="18" height="18" aria-hidden="true">
              <rect x="4" y="10" width="16" height="10" rx="2" fill="none" stroke="currentColor" stroke-width="1.8" />
              <path d="M8 10V7a4 4 0 0 1 8 0v3" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" />
            </svg>
          </span>
          <input
            id="ry-password"
            ref="pwdInput"
            v-model="password"
            type="password"
            placeholder="请输入密码"
            name="password"
            autocomplete="current-password"
            maxlength="128"
            @focus="focusPwd = true"
            @blur="focusPwd = false"
          />
        </div>

        <div class="ry-row">
          <label class="ry-check">
            <input v-model="rememberMe" type="checkbox" />
            <span>记住账号</span>
          </label>
          <span class="ry-link">忘记密码？</span>
        </div>

        <div v-if="error" class="ry-error">{{ error }}</div>

        <button type="submit" class="ry-btn" :disabled="loading">
          {{ loading ? '登 录 中...' : '登 录' }}
        </button>

        <div class="ry-foot">Copyright © {{ year }} ruoyi.vip All Rights Reserved.</div>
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
    error.value = '请输入账号';
    userInput.value?.focus();
    return;
  }
  if (!password.value) {
    error.value = '请输入密码';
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
  document.title = 'RuoYi 后台管理系统';
  userInput.value?.focus();
});

onUnmounted(() => {
  document.title = '综合业务管理系统';
});
</script>

<style scoped>
.ry-page {
  position: fixed;
  inset: 0;
  display: flex;
  background: #f5f7fa;
  font-family: 'Helvetica Neue', Helvetica, 'PingFang SC', 'Hiragino Sans GB', 'Microsoft YaHei', Arial, sans-serif;
  color: #303133;
  overflow: auto;
}

.ry-left {
  position: relative;
  flex: 1 1 52%;
  min-width: 360px;
  background: linear-gradient(135deg, #2b7bfb 0%, #1d5fe0 45%, #0b3fb8 100%);
  color: #fff;
  overflow: hidden;
  display: flex;
  align-items: center;
  justify-content: center;
}

.ry-blob {
  position: absolute;
  border-radius: 50%;
  background: rgba(255, 255, 255, 0.08);
  pointer-events: none;
}
.ry-blob-1 {
  width: 520px;
  height: 520px;
  left: -160px;
  top: -140px;
}
.ry-blob-2 {
  width: 640px;
  height: 640px;
  right: -220px;
  bottom: -260px;
  background: rgba(255, 255, 255, 0.06);
}

.ry-left-inner {
  position: relative;
  z-index: 1;
  width: 76%;
  max-width: 520px;
  padding: 32px 0;
  display: flex;
  flex-direction: column;
  justify-content: space-between;
  min-height: 70%;
}

.ry-logo {
  display: flex;
  align-items: center;
  gap: 12px;
  font-size: 30px;
  font-weight: 700;
  letter-spacing: 1px;
  margin-bottom: 22px;
}

.ry-brand h1 {
  font-size: 34px;
  line-height: 1.35;
  font-weight: 700;
  margin: 0 0 12px;
}

.ry-tagline {
  font-size: 15px;
  line-height: 1.7;
  opacity: 0.9;
  margin: 0 0 26px;
}

.ry-points {
  margin: 0;
  padding: 0;
  list-style: none;
  font-size: 14px;
  line-height: 2.1;
  opacity: 0.88;
}
.ry-points li::before {
  content: '•';
  margin-right: 8px;
  opacity: 0.8;
}

.ry-left-foot {
  margin-top: 36px;
  font-size: 12px;
  opacity: 0.65;
}

.ry-right {
  flex: 1 1 48%;
  min-width: 340px;
  background: #fff;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 24px;
}

.ry-card {
  width: 100%;
  max-width: 380px;
  display: flex;
  flex-direction: column;
}

.ry-card h2 {
  font-size: 26px;
  font-weight: 600;
  color: #1f2d3d;
  margin: 0 0 8px;
  letter-spacing: 2px;
}

.ry-sub {
  font-size: 13px;
  color: #909399;
  margin: 0 0 30px;
}

.ry-field {
  display: flex;
  align-items: center;
  height: 44px;
  border: 1px solid #dcdfe6;
  border-radius: 6px;
  padding: 0 12px;
  margin-bottom: 18px;
  background: #fff;
  transition: border-color 0.2s, box-shadow 0.2s;
}
.ry-field.focus {
  border-color: #409eff;
  box-shadow: 0 0 0 2px rgba(64, 158, 255, 0.16);
}

.ry-icon {
  display: inline-flex;
  align-items: center;
  color: #a8abb2;
  margin-right: 10px;
  flex: 0 0 auto;
}
.ry-field.focus .ry-icon {
  color: #409eff;
}

.ry-field input {
  flex: 1;
  border: 0;
  outline: 0;
  background: transparent;
  font-size: 14px;
  color: #303133;
  height: 100%;
  padding: 0;
  border-radius: 0;
  box-shadow: none;
}
.ry-field input::placeholder {
  color: #c0c4cc;
}

.ry-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 13px;
  color: #606266;
  margin-bottom: 18px;
}
.ry-check {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  cursor: pointer;
  user-select: none;
}
.ry-link {
  color: #409eff;
  cursor: pointer;
}

.ry-error {
  background: #fef0f0;
  border: 1px solid #fbc4c4;
  color: #f56c6c;
  font-size: 12.5px;
  border-radius: 4px;
  padding: 8px 10px;
  margin-bottom: 16px;
}

.ry-btn {
  width: 100%;
  height: 44px;
  border: 0;
  border-radius: 6px;
  background: #409eff;
  color: #fff;
  font-size: 15px;
  font-weight: 500;
  letter-spacing: 2px;
  cursor: pointer;
  transition: background 0.2s;
}
.ry-btn:hover:not(:disabled) {
  background: #66b1ff;
}
.ry-btn:disabled {
  opacity: 0.7;
  cursor: default;
}

.ry-foot {
  margin-top: 28px;
  text-align: center;
  font-size: 12px;
  color: #a8abb2;
}

@media (max-width: 860px) {
  .ry-left {
    display: none;
  }
  .ry-right {
    flex: 1 1 100%;
  }
}
</style>
