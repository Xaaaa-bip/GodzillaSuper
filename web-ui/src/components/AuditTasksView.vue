<template>
  <div class="audit-wrap">
    <section class="panel-card">
      <div class="head-row">
        <h2 style="margin:0;font-size:15px;">异步任务队列 ({{ mergedTasks.length }})</h2>
        <button type="button" class="sm" @click="refreshAll">刷新</button>
      </div>
      <div tabindex="0" role="region" aria-label="后台任务列表" class="table-wrapper" style="max-height:220px;margin-top:8px;">
        <table class="data-table">
          <thead>
            <tr>
              <th>任务 ID</th>
              <th>标题</th>
              <th>发起人</th>
              <th>状态</th>
              <th>进度</th>
              <th>详情</th>
              <th>操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="t in mergedTasks" :key="t.id">
              <td class="mono">{{ t.id }}</td>
              <td>{{ t.title }}</td>
              <td>{{ t.owner }}</td>
              <td>
                <span class="badge" :class="t.status === 'COMPLETED' ? 'ok' : t.status === 'FAILED' ? 'err' : 'accent'">
                  {{ t.status }}
                </span>
              </td>
              <td class="mono">{{ t.progress }}%</td>
              <td class="truncate" style="max-width:260px;">{{ t.error || t.message || '-' }}</td>
              <td style="display:flex;gap:6px;">
                <button type="button" class="sm" @click="inspectTask(t.id)">详情</button>
                <button v-if="t.status === 'RUNNING' || t.status === 'PENDING'" type="button" class="sm danger" @click="cancelTask(t.id)">取消</button>
              </td>
            </tr>
            <tr v-if="mergedTasks.length === 0">
              <td colspan="7" style="text-align:center;color:var(--text-muted);padding:16px;">暂无后台任务</td>
            </tr>
          </tbody>
        </table>
      </div>
      <pre v-if="taskDetail" class="output-pre" style="max-height:180px;margin-top:8px;">{{ taskDetail }}</pre>
    </section>

    <section class="panel-card" style="flex:1;display:flex;flex-direction:column;gap:8px;min-height:280px;">
      <div class="head-row">
        <div style="display:flex;align-items:center;gap:10px;flex-wrap:wrap;">
          <h2 style="margin:0;font-size:15px;">操作审计日志</h2>
          <span v-if="summary" class="badge">总计 {{ summary.total }}</span>
          <span v-if="summary" class="badge accent">命令 {{ summary.execCount }}</span>
        </div>
        <div style="display:flex;gap:8px;">
          <input v-model="filterText" type="search" placeholder="过滤操作人/动作/详情..." />
          <button type="button" class="sm danger" @click="clearLogs">清空内存/会话日志</button>
        </div>
      </div>

      <div tabindex="0" role="region" aria-label="审计日志表" class="table-wrapper" style="flex:1;">
        <table class="data-table">
          <thead>
            <tr>
              <th>时间</th>
              <th>操作人</th>
              <th>动作</th>
              <th>Shell</th>
              <th>详情</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="(r, idx) in filteredRecords" :key="idx">
              <td class="mono">{{ r.time }}</td>
              <td><span class="badge">{{ r.username }}</span></td>
              <td>{{ r.action }}</td>
              <td class="mono">{{ r.shellId || '-' }}</td>
              <td class="mono">{{ r.detail }}</td>
            </tr>
          </tbody>
        </table>
      </div>

      <details>
        <summary style="cursor:pointer;color:var(--text-muted);font-size:12px;">实时明细流 (OperationAuditLog)</summary>
        <pre class="output-pre" style="max-height:200px;margin-top:6px;">{{ liveText || '(暂无)' }}</pre>
      </details>
    </section>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { apiRequest } from '../api/client';
import type { AsyncTask } from '../types';

const props = defineProps<{ liveTasks?: AsyncTask[] }>();

interface AuditRecord {
  time: string;
  username: string;
  action: string;
  shellId: string;
  detail: string;
}

const tasks = ref<AsyncTask[]>([]);
const taskDetail = ref('');
const records = ref<AuditRecord[]>([]);
const liveText = ref('');
const summary = ref<{ addCount: number; delCount: number; execCount: number; total: number } | null>(null);
const filterText = ref('');

const mergedTasks = computed(() => {
  if (!props.liveTasks?.length) return tasks.value;
  const byId = new Map(tasks.value.map((t) => [t.id, t]));
  for (const lt of props.liveTasks) byId.set(lt.id, lt);
  return Array.from(byId.values()).sort((a, b) => b.createdAt - a.createdAt);
});

const filteredRecords = computed(() => {
  const q = filterText.value.trim().toLowerCase();
  if (!q) return records.value;
  return records.value.filter(
    (r) =>
      r.username.toLowerCase().includes(q) ||
      r.action.toLowerCase().includes(q) ||
      r.detail.toLowerCase().includes(q) ||
      r.shellId.toLowerCase().includes(q)
  );
});

onMounted(refreshAll);

async function refreshAll() {
  const [tList, audit] = await Promise.all([
    apiRequest<AsyncTask[]>('/api/tasks'),
    apiRequest<{ records: AuditRecord[]; liveText: string; summary: typeof summary.value }>('/api/audit/logs')
  ]);
  tasks.value = tList;
  records.value = audit.records || [];
  liveText.value = audit.liveText || '';
  summary.value = audit.summary;
}

async function inspectTask(id: string) {
  const t = await apiRequest<AsyncTask>(`/api/tasks/${encodeURIComponent(id)}`);
  taskDetail.value = JSON.stringify(t, null, 2);
}

async function cancelTask(id: string) {
  await apiRequest(`/api/tasks/${encodeURIComponent(id)}/cancel`, { method: 'POST' });
  await refreshAll();
}

async function clearLogs() {
  if (!window.confirm('确认清空当前会话审计文本日志?')) return;
  await apiRequest('/api/audit/logs', { method: 'DELETE' });
  await refreshAll();
}
</script>

<style scoped>
.audit-wrap {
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
  gap: 8px;
}
</style>
