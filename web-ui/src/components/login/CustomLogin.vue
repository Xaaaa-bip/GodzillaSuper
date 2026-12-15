<template>
  <iframe
    ref="iframeRef"
    class="gsl-custom-login-frame"
    :src="src"
    sandbox="allow-scripts allow-forms"
    title="自定义登录页"
  ></iframe>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue';
import type { UserInfo } from '../../types';

const props = defineProps<{
  page?: string;
  builtin?: string;
}>();

const emit = defineEmits<{
  (e: 'logged-in', user: UserInfo): void;
}>();

const iframeRef = ref<HTMLIFrameElement | null>(null);
const src = computed(() =>
  props.builtin
    ? `/builtin-login/${encodeURIComponent(props.builtin)}/index.html`
    : `/custom-page/${encodeURIComponent(props.page || '')}/index.html`
);

let timer: number | null = null;
let finished = false;
let checking = false;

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

async function verifyAndFinish() {
  if (finished || checking) return;
  checking = true;
  try {
    const resp = await fetch('/api/auth/me', { credentials: 'include' });
    if (resp.ok) {
      const json = await resp.json();
      if (json && json.ok && json.data && json.data.username) {
        finish(json.data as UserInfo);
      }
    }
  } catch {
    // ignore transient errors; polling will retry
  } finally {
    checking = false;
  }
}

function replyToFrame(requestId: string, ok: boolean, message: string) {
  try {
    iframeRef.value?.contentWindow?.postMessage(
      { type: 'gsl5-login-result', requestId, ok, message },
      '*'
    );
  } catch {
    // ignore postMessage errors
  }
}

async function handleLoginRequest(data: { requestId?: string; username?: string; password?: string }) {
  const requestId = String(data.requestId || '');
  const username = String(data.username || '').trim();
  const password = String(data.password || '');
  if (finished) {
    replyToFrame(requestId, false, '已登录');
    return;
  }
  if (!username || !password) {
    replyToFrame(requestId, false, '请输入用户名和密码');
    return;
  }
  try {
    const resp = await fetch('/api/auth/login', {
      method: 'POST',
      credentials: 'include',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ username, password })
    });
    let json: { ok?: boolean; error?: string; message?: string } = {};
    try {
      json = await resp.json();
    } catch {
      // ignore parse errors
    }
    if (resp.ok && json && json.ok !== false) {
      replyToFrame(requestId, true, '');
      await verifyAndFinish();
      return;
    }
    replyToFrame(requestId, false, (json && (json.error || json.message)) || '用户名或密码错误');
  } catch (e) {
    replyToFrame(requestId, false, (e as Error).message || '登录请求失败');
  }
}

function onMessage(ev: MessageEvent) {
  const frame = iframeRef.value;
  if (!frame || ev.source !== frame.contentWindow) return;
  const data = ev.data as
    | { type?: string; requestId?: string; username?: string; password?: string }
    | null;
  if (!data) return;
  if (data.type === 'gsl5-login-submit') {
    void handleLoginRequest(data);
  } else if (data.type === 'gsl5-login-success') {
    // Never trust payload; always re-verify with the server
    void verifyAndFinish();
  }
}

async function poll() {
  if (finished) return;
  await verifyAndFinish();
}

onMounted(() => {
  window.addEventListener('message', onMessage);
  timer = window.setInterval(poll, 1500);
});

onUnmounted(() => {
  stopPolling();
  window.removeEventListener('message', onMessage);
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
