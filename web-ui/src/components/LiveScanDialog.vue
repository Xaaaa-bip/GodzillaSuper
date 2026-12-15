<template>
  <dialog ref="dialogRef" class="dialog-wide" aria-labelledby="scan-dlg-title" @close="onClose">
    <div class="dialog-head">
      <h2 id="scan-dlg-title">
        <DesktopIcons name="scan" :size="15" /> 存活扫描 (LiveScan)
      </h2>
      <button type="button" class="sm" @click="close">关闭</button>
    </div>

    <div class="dialog-body" style="display:flex;flex-direction:column;gap:10px;">
      <div class="scan-bar">
        <label class="inline-lbl">
          扫描范围:
          <select v-model="scope" :disabled="scanning">
            <option value="all">全部目标 ({{ shells.length }})</option>
            <option value="group">当前分组 {{ selectedGroup }} ({{ groupTargets.length }})</option>
            <option v-if="selectedIds.length > 0" value="selected">表格选中项 ({{ selectedIds.length }})</option>
          </select>
        </label>

        <button type="button" class="primary" :disabled="scanning || targetList.length === 0" @click="startScan">
          {{ scanning ? `扫描中 (${progress}%)...` : '开始扫描' }}
        </button>

        <span v-if="taskMsg" class="badge accent">{{ taskMsg }}</span>
      </div>

      <div v-if="err" class="error-banner">{{ err }}</div>

      <div class="table-wrapper" style="max-height:380px;">
        <table class="data-table">
          <thead>
            <tr>
              <th>URL</th>
              <th style="width:110px;">状态</th>
              <th>说明 / 错误</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="r in results" :key="r.shellId">
              <td class="mono">{{ r.url }}</td>
              <td>
                <span class="badge" :class="r.online ? 'ok' : 'err'">
                  {{ r.online ? '存活 ONLINE' : '离线 OFFLINE' }}
                </span>
              </td>
              <td class="mono" style="font-size:11.5px;">{{ r.error || (r.online ? 'Handshake OK' : '-') }}</td>
            </tr>
            <tr v-if="results.length === 0">
              <td colspan="3" style="text-align:center;color:var(--text-muted);padding:24px;">
                选择范围后点击「开始扫描」，后台并发探活并实时更新主表格在线状态。
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </div>

    <div class="dialog-foot">
      <button type="button" @click="close">关闭</button>
    </div>
  </dialog>
</template>

<script setup lang="ts">
import { computed, onUnmounted, ref } from 'vue';
import { apiRequest } from '../api/client';
import DesktopIcons from './DesktopIcons.vue';
import type { AsyncTask, ShellSummary } from '../types';

const props = defineProps<{
  shells: ShellSummary[];
  selectedGroup: string;
  selectedIds: string[];
}>();

const emit = defineEmits<{
  (e: 'done'): void;
  (e: 'log', source: string, action: string, detail: string, level?: 'info' | 'ok' | 'warn' | 'err'): void;
}>();

const dialogRef = ref<HTMLDialogElement | null>(null);
const scope = ref<'all' | 'group' | 'selected'>('all');
const scanning = ref(false);
const progress = ref(0);
const taskMsg = ref('');
const err = ref('');
const results = ref<Array<{ shellId: string; url: string; online: boolean; error?: string }>>([]);
let pollTimer: number | null = null;

const groupTargets = computed(() => {
  if (props.selectedGroup === '/') return props.shells;
  return props.shells.filter((s) => (s.groupId || '/').startsWith(props.selectedGroup));
});

const targetList = computed(() => {
  if (scope.value === 'selected' && props.selectedIds.length > 0) {
    return props.shells.filter((s) => props.selectedIds.includes(s.id));
  }
  if (scope.value === 'group') return groupTargets.value;
  return props.shells;
});

function open() {
  err.value = '';
  scope.value = props.selectedIds.length > 1 ? 'selected' : 'all';
  dialogRef.value?.showModal();
}

function close() {
  stopPoll();
  dialogRef.value?.close();
}

function onClose() {
  stopPoll();
  if (dialogRef.value) dialogRef.value.returnValue = '';
}

function stopPoll() {
  if (pollTimer !== null) {
    window.clearInterval(pollTimer);
    pollTimer = null;
  }
}

async function startScan() {
  const ids = targetList.value.map((s) => s.id);
  if (ids.length === 0) return;
  scanning.value = true;
  err.value = '';
  progress.value = 0;
  results.value = [];
  taskMsg.value = `已提交 ${ids.length} 个目标...`;
  try {
    const task = await apiRequest<AsyncTask>('/api/shells/batch-test', {
      method: 'POST',
      body: JSON.stringify({ shellIds: ids })
    });
    pollTimer = window.setInterval(async () => {
      try {
        const cur = await apiRequest<AsyncTask>(`/api/tasks/${encodeURIComponent(task.id)}`);
        progress.value = cur.progress;
        taskMsg.value = cur.message || cur.status;
        if (cur.status === 'COMPLETED' || cur.status === 'FAILED' || cur.status === 'CANCELLED') {
          stopPoll();
          scanning.value = false;
          const rObj = cur.result as { total?: number; online?: number; results?: typeof results.value } | undefined;
          if (rObj?.results) results.value = rObj.results;
          emit('log', '存活扫描', '扫描完成', `在线 ${rObj?.online ?? 0} / 总计 ${rObj?.total ?? ids.length}`, 'ok');
          emit('done');
        }
      } catch (e) {
        stopPoll();
        scanning.value = false;
        err.value = (e as Error).message;
      }
    }, 500);
  } catch (e) {
    scanning.value = false;
    err.value = (e as Error).message;
  }
}

onUnmounted(stopPoll);
defineExpose({ open, close });
</script>

<style scoped>
.scan-bar {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.inline-lbl {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12.5px;
}
</style>
