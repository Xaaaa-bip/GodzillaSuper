<template>
  <div class="pm-wrap">
    <div class="pm-tabs">
      <button type="button" class="pm-tab" :class="{ active: tab === 'jars' }" @click="tab = 'jars'">
        外部 JAR 插件管理 ({{ jars.length }})
      </button>
      <button type="button" class="pm-tab" :class="{ active: tab === 'web' }" @click="tab = 'web'">
        内置高阶 Web 插件目录 ({{ webPlugins.length }})
      </button>
      <button type="button" class="pm-tab" :class="{ active: tab === 'mcp' }" @click="tab = 'mcp'">
        MCP 服务与工具管理
      </button>
    </div>

    <div v-if="msg" class="badge ok" style="align-self:flex-start;">{{ msg }}</div>
    <div v-if="err" class="error-banner">{{ err }}</div>

    <!-- Tab 1: Desktop PluginManage parity + Browser .jar upload & @McpTool scan -->
    <template v-if="tab === 'jars'">
      <div class="table-wrapper" style="height:280px;">
        <table class="data-table">
          <thead>
            <tr>
              <th>pluginJarFile</th>
              <th style="width:120px;">状态 / 大小</th>
              <th>识别插件类 / MCP 工具</th>
            </tr>
          </thead>
          <tbody>
            <tr
              v-for="j in jars"
              :key="j.path"
              :class="{ selected: selectedJar === j.path }"
              @click="selectedJar = j.path"
            >
              <td class="mono">{{ j.path }}</td>
              <td class="mono" style="font-size:11.5px;">
                <span class="badge" :class="j.exists ? 'ok' : ''">
                  {{ j.exists ? formatBytes(j.size) : '文件缺失' }}
                </span>
              </td>
              <td style="font-size:11.5px;">
                <span v-if="j.mcpTools && j.mcpTools.length > 0" class="badge accent mono">
                  MCP: {{ j.mcpTools.join(', ') }}
                </span>
                <span v-else-if="j.pluginClasses && j.pluginClasses.length > 0" class="badge mono">
                  {{ j.pluginClasses.length }} 个插件类
                </span>
                <span v-else style="color:var(--text-muted);">-</span>
              </td>
            </tr>
            <tr v-if="jars.length === 0">
              <td colspan="3" class="empty-td">暂无外部插件 JAR（可上传本地 .jar 或输入服务端 JAR 路径添加）</td>
            </tr>
          </tbody>
        </table>
      </div>

      <div class="pm-jar-actions">
        <input ref="jarFileInput" type="file" accept=".jar" style="display:none;" @change="onJarFileSelected" />
        <button type="button" class="sm primary" :disabled="uploading || isAdmin === false" @click="jarFileInput?.click()">
          {{ uploading ? '上传中...' : '上传本地 JAR' }}
        </button>
        <input
          v-model="newJarPath"
          type="text"
          class="mono"
          style="flex:1;"
          placeholder="服务端插件 JAR 绝对路径，如 /opt/gsl5/plugins/custom.jar"
        />
        <button type="button" class="primary sm" :disabled="!newJarPath.trim() || isAdmin === false" @click="addJar">添加</button>
        <button type="button" class="sm danger" :disabled="!selectedJar || isAdmin === false" @click="removeJar">移除</button>
        <button type="button" class="sm" @click="loadJars">刷新</button>
      </div>
    </template>

    <!-- Tab 2: Built-in WebPlugin Catalog -->
    <template v-else-if="tab === 'web'">
      <div class="table-wrapper" style="height:320px;">
        <table class="data-table">
          <thead>
            <tr><th>插件 ID</th><th>名称</th><th>分类</th><th>支持载荷</th><th>说明</th></tr>
          </thead>
          <tbody>
            <tr v-for="wp in webPlugins" :key="wp.id">
              <td class="mono">{{ wp.id }}</td>
              <td><strong>{{ wp.name }}</strong></td>
              <td><span class="badge">{{ wp.category }}</span></td>
              <td class="mono" style="font-size:11.5px;">{{ (wp.supportedPayloads || []).join(', ') || '通用' }}</td>
              <td>{{ wp.description }}</td>
            </tr>
          </tbody>
        </table>
      </div>
    </template>

    <!-- Tab 3: Embedded MCP Service & Tools Manager -->
    <McpManageView
      v-else
      :shells="shells || []"
      :is-admin="isAdmin"
      @shells-changed="$emit('shells-changed')"
    />
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue';
import { apiRequest, uploadMultipart } from '../api/client';
import type { ShellSummary, WebPluginMeta } from '../types';
import McpManageView from './McpManageView.vue';

interface JarItem {
  path: string;
  exists: boolean;
  size: number;
  pluginClasses: string[];
  mcpTools: string[];
}

defineProps<{
  webPlugins: WebPluginMeta[];
  shells?: ShellSummary[];
  isAdmin?: boolean;
}>();

defineEmits<{
  'shells-changed': [];
}>();

const tab = ref<'jars' | 'web' | 'mcp'>('jars');
const jars = ref<JarItem[]>([]);
const selectedJar = ref('');
const newJarPath = ref('');
const uploading = ref(false);
const jarFileInput = ref<HTMLInputElement | null>(null);
const msg = ref('');
const err = ref('');

onMounted(loadJars);

function formatBytes(n: number): string {
  if (!n || n <= 0) return '0 B';
  if (n < 1024) return `${n} B`;
  if (n < 1024 * 1024) return `${(n / 1024).toFixed(1)} KB`;
  return `${(n / (1024 * 1024)).toFixed(2)} MB`;
}

async function loadJars() {
  err.value = '';
  try {
    jars.value = await apiRequest<JarItem[]>('/api/plugins/jars?detail=1');
    if (!jars.value.some((j) => j.path === selectedJar.value)) {
      selectedJar.value = jars.value[0]?.path || '';
    }
  } catch (e) {
    err.value = (e as Error).message;
  }
}

async function onJarFileSelected(ev: Event) {
  const input = ev.target as HTMLInputElement;
  const file = input.files?.[0];
  input.value = '';
  if (!file) return;
  err.value = '';
  msg.value = '';
  uploading.value = true;
  try {
    const fd = new FormData();
    fd.append('file', file);
    const res = await uploadMultipart<{ path: string; mcpTools?: string[]; pluginClasses?: string[] }>(
      '/api/plugins/jars/upload',
      fd
    );
    await loadJars();
    selectedJar.value = res.path || selectedJar.value;
    const mcpCount = res.mcpTools?.length || 0;
    msg.value = mcpCount > 0
      ? `已上传加载 JAR 并发现 ${mcpCount} 个 MCP 工具 (${res.mcpTools?.join(', ')})`
      : '已上传并加载外部插件 JAR';
  } catch (e) {
    err.value = (e as Error).message;
  } finally {
    uploading.value = false;
  }
}

async function addJar() {
  if (!newJarPath.value.trim()) return;
  err.value = '';
  msg.value = '';
  try {
    const res = await apiRequest<{ path?: string; mcpTools?: string[] }>('/api/plugins/jars', {
      method: 'POST',
      body: JSON.stringify({ path: newJarPath.value.trim() })
    });
    newJarPath.value = '';
    await loadJars();
    const mcpCount = res.mcpTools?.length || 0;
    msg.value = mcpCount > 0
      ? `已添加外部插件 JAR 并同步 ${mcpCount} 个 MCP 工具`
      : '已添加外部插件 JAR';
  } catch (e) {
    err.value = (e as Error).message;
  }
}

async function removeJar() {
  if (!selectedJar.value) return;
  err.value = '';
  msg.value = '';
  try {
    await apiRequest(`/api/plugins/jars?path=${encodeURIComponent(selectedJar.value)}`, { method: 'DELETE' });
    await loadJars();
    msg.value = '已移除选中 JAR';
  } catch (e) {
    err.value = (e as Error).message;
  }
}
</script>

<style scoped>
.pm-wrap {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.pm-tabs {
  display: flex;
  gap: 4px;
  border-bottom: 1px solid var(--border);
}

.pm-tab {
  border: 1px solid transparent;
  border-bottom: none;
  border-radius: 5px 5px 0 0;
  padding: 5px 12px;
  font-size: 12.5px;
  background: transparent;
  color: var(--text-muted);
}

.pm-tab.active {
  background: var(--bg-panel);
  color: var(--accent);
  border-color: var(--border);
  border-bottom-color: var(--bg-panel);
  margin-bottom: -1px;
  font-weight: 600;
}

.pm-jar-actions {
  display: flex;
  gap: 8px;
  align-items: center;
}
</style>
