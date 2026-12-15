<template>
  <div class="netstat-pane">
    <div class="netstat-bar">
      <button type="button" class="primary sm" :disabled="scanning" @click="scan">
        <DesktopIcons name="scan" :size="13" />
        {{ scanning ? '扫描中...' : '扫描 (Netstat)' }}
      </button>
      <input
        v-model="filter"
        type="search"
        class="filter-input"
        placeholder="过滤 Proto / Local / Remote / Status..."
      />
      <span v-if="osName" class="badge mono">{{ osName }}</span>
      <span class="badge">连接数: {{ filteredRows.length }} / {{ rows.length }}</span>
      <button type="button" class="sm" :disabled="filteredRows.length === 0" @click="copyAll">
        <DesktopIcons name="copy" :size="12" /> 复制结果
      </button>
    </div>

    <div v-if="error" class="error-banner">{{ error }}</div>

    <div class="table-wrapper netstat-table">
      <table class="data-table">
        <thead>
          <tr>
            <th style="width:90px;">Proto</th>
            <th>Local Address</th>
            <th>Remote Address</th>
            <th style="width:140px;">Status</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="(r, idx) in filteredRows" :key="idx">
            <td class="mono">{{ r[0] }}</td>
            <td class="mono">{{ r[1] }}</td>
            <td class="mono">{{ r[2] }}</td>
            <td>
              <span class="badge mono" :class="statusClass(r[3])">{{ r[3] }}</span>
            </td>
          </tr>
          <tr v-if="filteredRows.length === 0">
            <td colspan="4" class="empty-td">
              {{ scanning ? '正在采集目标网络连接...' : '点击上方「扫描 (Netstat)」读取目标主机 TCP/UDP 连接与监听端口' }}
            </td>
          </tr>
        </tbody>
      </table>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue';
import { apiRequest } from '../api/client';
import DesktopIcons from './DesktopIcons.vue';
import type { NetstatResult } from '../types';

const props = defineProps<{ shellId: string }>();

const scanning = ref(false);
const error = ref('');
const osName = ref('');
const rows = ref<string[][]>([]);
const filter = ref('');

const filteredRows = computed(() => {
  const q = filter.value.trim().toLowerCase();
  if (!q) return rows.value;
  return rows.value.filter((r) => r.some((cell) => String(cell || '').toLowerCase().includes(q)));
});

function statusClass(status: string): string {
  const s = (status || '').toUpperCase();
  if (s === 'LISTEN' || s === 'LISTENING') return 'accent';
  if (s === 'ESTABLISHED') return 'ok';
  return '';
}

async function scan() {
  scanning.value = true;
  error.value = '';
  try {
    const res = await apiRequest<NetstatResult>(
      `/api/shells/${encodeURIComponent(props.shellId)}/netstat`
    );
    rows.value = res.rows || [];
    osName.value = res.os || '';
  } catch (e) {
    error.value = (e as Error).message;
  } finally {
    scanning.value = false;
  }
}

async function copyAll() {
  const text = ['Proto\tLocal Address\tRemote Address\tStatus', ...filteredRows.value.map((r) => r.join('\t'))].join('\n');
  try {
    await navigator.clipboard.writeText(text);
  } catch {
    error.value = '浏览器剪贴板写入被拒绝';
  }
}
</script>

<style scoped>
.netstat-pane {
  height: 100%;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.netstat-bar {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  padding: 6px 8px;
  background: var(--bg-elevated);
  border: 1px solid var(--border);
  border-radius: 4px;
}

.filter-input {
  flex: 1;
  min-width: 180px;
  max-width: 340px;
  padding: 3px 8px !important;
  font-size: 12px;
}

.netstat-table {
  flex: 1;
  border-radius: 4px;
}

.empty-td {
  text-align: center;
  padding: 28px 12px !important;
  color: var(--text-muted);
}
</style>
