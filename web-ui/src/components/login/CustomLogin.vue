<template>
  <iframe class="gsl-custom-login-frame" :src="src" title="自定义登录页"></iframe>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted } from 'vue';
import type { UserInfo } from '../../types';

const props = defineProps<{
  page: string;
}>();

const emit = defineEmits<{
  (e: 'logged-in', user: UserInfo): void;
}>();

const src = computed(() => `/custom-page/${encodeURIComponent(props.page)}/index.html`);

let timer: number | null = null;
let finished = false;

function stopPolling() {
  if (timer !== null) {
    window.clearInterval(timer);
    timer = null;
  }
}

function finish(user: UserInfo) {
  if (finished) return;
  finished = true;
  stopPolling();
  emit('logged-in', user);
}

function onMessage(ev: MessageEvent) {
  if (ev.origin !== window.location.origin) return;
  const data = ev.data as { type?: string; user?: UserInfo } | null;
  if (data && data.type === 'gsl5-login-success') {
    finish(data.user || { username: 'admin', role: 'admin' });
  }
}

async function poll() {
  if (finished) return;
  try {
    const resp = await fetch('/api/auth/me', { credentials: 'include' });
    if (resp.ok) {
      const json = await resp.json();
      if (json && json.ok && json.data) {
        finish(json.data as UserInfo);
      }
    }
  } catch {
    // ignore transient errors
  }
}

onMounted(() => {
  document.title = '系统登录';
  window.addEventListener('message', onMessage);
  timer = window.setInterval(poll, 1500);
});

onUnmounted(() => {
  stopPolling();
  window.removeEventListener('message', onMessage);
  document.title = '综合业务管理系统';
});
</script>

<style scoped>
.gsl-custom-login-frame {
  position: fixed;
  inset: 0;
  width: 100%;
  height: 100%;
  border: 0;
  background: #fff;
}
</style>
