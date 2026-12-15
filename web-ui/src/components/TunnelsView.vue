<template>
  <div class="tunnels-wrap">
    <section class="panel-card">
      <div class="head-row">
        <h2 style="margin:0;font-size:15px;">代理隧道与端口转发</h2>
        <button type="button" class="sm" @click="loadTunnels">刷新状态</button>
      </div>

      <div class="grid-3" style="margin-top:10px;">
        <div class="field">
          <label>选择目标 Shell</label>
          <select v-model="shellId">
            <option v-for="s in shells" :key="s.id" :value="s.id">{{ s.remark || s.url }} ({{ s.payload }})</option>
          </select>
        </div>
        <div class="field">
          <label>隧道模式</label>
          <select v-model="tunnelType">
            <option value="socks5">SOCKS5 代理 (宿主机监听)</option>
            <option value="http">HTTP/HTTPS 代理</option>
            <option value="forward">正向端口转发</option>
            <option value="reverse">反向端口映射</option>
          </select>
        </div>
        <div class="field">
          <label>监听主机</label>
          <input v-model="listenHost" type="text" class="mono" />
        </div>
        <div class="field">
          <label>监听端口</label>
          <input v-model.number="listenPort" type="number" class="mono" />
        </div>
        <div v-if="tunnelType === 'forward' || tunnelType === 'reverse'" class="field">
          <label>目标主机</label>
          <input v-model="targetHost" type="text" class="mono" />
        </div>
        <div v-if="tunnelType === 'forward' || tunnelType === 'reverse'" class="field">
          <label>目标端口</label>
          <input v-model.number="targetPort" type="number" class="mono" />
        </div>
      </div>

      <div style="margin-top:10px;display:flex;gap:8px;align-items:center;">
        <button type="button" class="primary" :disabled="starting || !shellId" @click="startTunnel">
          {{ starting ? '启动中...' : '启动隧道' }}
        </button>
      </div>
      <div v-if="error" class="error-banner" style="margin-top:10px;">{{ error }}</div>
    </section>

    <section class="panel-card" style="flex:1;min-height:240px;display:flex;flex-direction:column;gap:8px;">
      <h3 style="margin:0;font-size:14px;">运行中隧道列表 ({{ tunnels.length }})</h3>
      <div tabindex="0" role="region" aria-label="隧道列表" class="table-wrapper" style="flex:1;">
        <table class="data-table">
          <thead>
            <tr>
              <th>ID</th>
              <th>类型</th>
              <th>监听地址</th>
              <th>目标地址</th>
              <th>操作人</th>
              <th>状态</th>
              <th>操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="t in tunnels" :key="t.id">
              <td class="mono">{{ t.id }}</td>
              <td><span class="badge accent mono">{{ t.type }}</span></td>
              <td class="mono">{{ t.listenHost }}:{{ t.listenPort }}</td>
              <td class="mono">{{ t.targetPort ? `${t.targetHost}:${t.targetPort}` : '-' }}</td>
              <td>{{ t.owner }}</td>
              <td><span class="badge" :class="t.running ? 'ok' : 'err'">{{ t.running ? 'RUNNING' : 'STOPPED' }}</span></td>
              <td style="display:flex;gap:6px;">
                <button type="button" class="sm" @click="viewLogs(t.id)">日志</button>
                <button type="button" class="sm danger" @click="stopTunnel(t.id)">停止</button>
              </td>
            </tr>
            <tr v-if="tunnels.length === 0">
              <td colspan="7" style="text-align:center;color:var(--text-muted);padding:20px;">暂无运行中的隧道</td>
            </tr>
          </tbody>
        </table>
      </div>
      <pre v-if="tunnelLogs !== null" class="output-pre" style="max-height:160px;">{{ tunnelLogs || '(暂无日志)' }}</pre>
    </section>
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue';
import { apiRequest } from '../api/client';
import type { ShellSummary, TunnelEntry } from '../types';

const props = defineProps<{ shells: ShellSummary[] }>();

const shellId = ref(props.shells[0]?.id || '');
const tunnelType = ref<'socks5' | 'http' | 'forward' | 'reverse'>('socks5');
const listenHost = ref('127.0.0.1');
const listenPort = ref(1080);
const targetHost = ref('127.0.0.1');
const targetPort = ref(3389);
const starting = ref(false);
const error = ref('');
const tunnels = ref<TunnelEntry[]>([]);
const tunnelLogs = ref<string | null>(null);

onMounted(loadTunnels);

async function loadTunnels() {
  try {
    tunnels.value = await apiRequest<TunnelEntry[]>('/api/tunnels');
    if (!shellId.value && props.shells.length > 0) shellId.value = props.shells[0].id;
  } catch (e) {
    error.value = (e as Error).message;
  }
}

async function startTunnel() {
  starting.value = true;
  error.value = '';
  try {
    let endpoint = '/api/tunnels/socks/start';
    let payload: Record<string, unknown> = {
      shellId: shellId.value,
      listenHost: listenHost.value,
      listenPort: listenPort.value
    };
    if (tunnelType.value === 'http') {
      endpoint = '/api/tunnels/http/start';
    } else if (tunnelType.value === 'forward') {
      endpoint = '/api/tunnels/forward/start';
      payload = { ...payload, targetHost: targetHost.value, targetPort: targetPort.value };
    } else if (tunnelType.value === 'reverse') {
      endpoint = '/api/tunnels/reverse/start';
      payload = {
        shellId: shellId.value,
        remoteHost: listenHost.value,
        remotePort: listenPort.value,
        targetHost: targetHost.value,
        targetPort: targetPort.value
      };
    }
    await apiRequest(endpoint, { method: 'POST', body: JSON.stringify(payload) });
    await loadTunnels();
  } catch (e) {
    error.value = (e as Error).message;
  } finally {
    starting.value = false;
  }
}

async function stopTunnel(id: string) {
  await apiRequest(`/api/tunnels/${encodeURIComponent(id)}/stop`, { method: 'POST' });
  await loadTunnels();
}

async function viewLogs(id: string) {
  const res = await apiRequest<{ logs: string }>(`/api/tunnels/${encodeURIComponent(id)}/logs`);
  tunnelLogs.value = res.logs || '';
}
</script>

<style scoped>
.tunnels-wrap {
  padding: 16px;
  display: flex;
  flex-direction: column;
  gap: 12px;
  height: 100%;
  overflow: auto;
}
.panel-card {
  border: 1px solid var(--border);
  background: var(--bg-panel);
  border-radius: var(--radius);
  padding: 14px;
}
.head-row {
  display: flex;
  justify-content: space-between;
  align-items: center;
}
.grid-3 {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 10px;
}
@media (max-width: 900px) {
  .grid-3 {
    grid-template-columns: 1fr;
  }
}
</style>
