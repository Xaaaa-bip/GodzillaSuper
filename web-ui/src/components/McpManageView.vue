<template>
  <div class="mcp-wrap">
    <!-- Top Tabs & Live Status Strip -->
    <div class="mcp-header">
      <div class="mcp-tabs">
        <button type="button" class="mcp-tab" :class="{ active: activeTab === 'server' }" @click="activeTab = 'server'">
          MCP 服务控制与接入
        </button>
        <button type="button" class="mcp-tab" :class="{ active: activeTab === 'tools' }" @click="activeTab = 'tools'">
          MCP 工具管理 ({{ enabledToolsCount }}/{{ tools.length }})
        </button>
        <button type="button" class="mcp-tab" :class="{ active: activeTab === 'console' }" @click="activeTab = 'console'">
          MCP 工具调试台
        </button>
      </div>
      <div class="mcp-status-pills">
        <span class="badge mono" :class="status.running ? 'ok' : ''">
          {{ status.running ? `运行中 ${status.bindHost}:${status.port}` : '已停止' }}
        </span>
        <span class="badge mono">{{ status.mode || 'read-write' }}</span>
        <button type="button" class="sm" :disabled="busy" @click="refreshAll">刷新</button>
      </div>
    </div>

    <div v-if="notice" class="badge ok" style="align-self:flex-start;">{{ notice }}</div>
    <div v-if="error" class="error-banner">{{ error }}</div>

    <!-- Tab 1: Server Start/Stop, Security Policy & Client Config -->
    <div v-if="activeTab === 'server'" class="mcp-pane">
      <div class="mcp-metrics-grid">
        <div class="metric-card">
          <div class="m-lbl">监听端点</div>
          <div class="m-val mono">{{ status.running ? status.preferredMcpUrl : '未启动' }}</div>
        </div>
        <div class="metric-card">
          <div class="m-lbl">可用 MCP 工具</div>
          <div class="m-val mono">{{ status.enabledTools }} / {{ status.totalTools }}</div>
        </div>
        <div class="metric-card">
          <div class="m-lbl">活跃会话 / SSE</div>
          <div class="m-val mono">{{ status.metrics?.activeSessions ?? 0 }} / {{ status.metrics?.activeSseStreams ?? 0 }}</div>
        </div>
        <div class="metric-card">
          <div class="m-lbl">请求统计 (总/错)</div>
          <div class="m-val mono">{{ status.metrics?.totalRequests ?? 0 }} / {{ status.metrics?.totalErrors ?? 0 }}</div>
        </div>
      </div>

      <div class="mcp-card">
        <div class="card-title">服务开关与运行配置</div>
        <div class="form-row">
          <label class="f-item">
            绑定地址
            <input v-model="form.bindHost" type="text" class="mono" style="width:140px;" placeholder="127.0.0.1" />
          </label>
          <div class="quick-btns">
            <button type="button" class="sm" @click="form.bindHost = '127.0.0.1'">127.0.0.1</button>
            <button type="button" class="sm" @click="form.bindHost = '0.0.0.0'">0.0.0.0</button>
          </div>
          <label class="f-item">
            端口
            <input v-model.number="form.port" type="number" min="1" max="65535" class="mono" style="width:92px;" />
          </label>
          <label class="f-item">
            安全模式
            <select v-model="form.mode">
              <option value="read-write">read-write (全功能读写)</option>
              <option value="read-only">read-only (仅只读工具)</option>
            </select>
          </label>
        </div>

        <div class="form-row" style="margin-top:8px;justify-content:space-between;">
          <div class="chk-group">
            <label class="chk-lbl">
              <input v-model="form.localFileAccessEnabled" type="checkbox" />
              允许本地文件传输 (file_upload_local / file_download_local / write-client)
            </label>
            <label class="chk-lbl">
              <input v-model="form.autoStart" type="checkbox" />
              Web 启动时自动开启 MCP
            </label>
          </div>
          <div class="act-group">
            <button type="button" class="sm" :disabled="busy || !isAdmin" @click="saveConfig">保存配置</button>
            <button
              type="button"
              class="primary sm"
              :disabled="busy || !isAdmin || status.running"
              @click="startMcp"
            >
              {{ status.running ? '已开启' : '开启 MCP' }}
            </button>
            <button
              type="button"
              class="sm danger"
              :disabled="busy || !isAdmin || !status.running"
              @click="stopMcp"
            >
              关闭 MCP
            </button>
          </div>
        </div>
      </div>

      <div class="mcp-card">
        <div class="card-title">Bearer 鉴权 Token（请求头: Authorization: Bearer &lt;token&gt;）</div>
        <div class="form-row">
          <input
            v-model="tokenInput"
            :type="showToken ? 'text' : 'password'"
            class="mono"
            style="flex:1;"
            :readonly="!isAdmin"
            placeholder="Bearer Token"
          />
          <button v-if="isAdmin" type="button" class="sm" @click="showToken = !showToken">{{ showToken ? '隐藏' : '显示' }}</button>
          <button v-if="isAdmin" type="button" class="sm" @click="copyText(tokenInput, '已复制 Token')">复制</button>
          <button v-if="isAdmin" type="button" class="sm" :disabled="busy || !tokenInput.trim()" @click="applyToken(tokenInput)">保存 Token</button>
          <button v-if="isAdmin" type="button" class="sm" :disabled="busy" @click="applyToken('')">重新生成</button>
        </div>
      </div>

      <div v-if="isAdmin" class="mcp-card">
        <div class="form-row" style="justify-content:space-between;margin-bottom:6px;">
          <div style="display:flex;gap:6px;align-items:center;">
            <strong style="font-size:12.5px;">客户端接入配置</strong>
            <button type="button" class="sm" :class="{ active: snippetTab === 'claudeJson' }" @click="snippetTab = 'claudeJson'">Claude / Cursor JSON</button>
            <button type="button" class="sm" :class="{ active: snippetTab === 'claudeSseJson' }" @click="snippetTab = 'claudeSseJson'">SSE JSON</button>
            <button type="button" class="sm" :class="{ active: snippetTab === 'codexToml' }" @click="snippetTab = 'codexToml'">Codex TOML</button>
            <button type="button" class="sm" :class="{ active: snippetTab === 'claudeCli' }" @click="snippetTab = 'claudeCli'">Claude CLI</button>
          </div>
          <div style="display:flex;gap:6px;">
            <button type="button" class="sm" @click="copyText(activeSnippet, '已复制客户端配置')">复制配置</button>
            <button type="button" class="sm" :disabled="busy" @click="writeLocalClient('claude')">写入 Claude</button>
            <button type="button" class="sm" :disabled="busy" @click="writeLocalClient('codex')">写入 Codex</button>
            <button type="button" class="primary sm" :disabled="busy" @click="writeLocalClient('all')">一键写入全部</button>
          </div>
        </div>
        <pre class="snippet-box mono">{{ activeSnippet }}</pre>
      </div>

      <div class="mcp-card">
        <div class="form-row" style="justify-content:space-between;margin-bottom:6px;">
          <strong style="font-size:12.5px;">最近 MCP 访问审计日志 ({{ status.recentLogs?.length || 0 }})</strong>
          <span class="hint-text">来源: profile/mcp-access.jsonl（最新在前）</span>
        </div>
        <pre class="snippet-box mono">{{ (status.recentLogs && status.recentLogs.length > 0) ? status.recentLogs.join('\n') : '暂无 MCP HTTP 请求记录' }}</pre>
      </div>
    </div>

    <!-- Tab 2: Manage & Toggle Individual MCP Tools -->
    <div v-else-if="activeTab === 'tools'" class="mcp-pane">
      <div class="tools-toolbar">
        <input v-model="toolSearch" type="text" style="width:220px;" placeholder="搜索工具名称 / 描述..." />
        <select v-model="toolCategoryFilter">
          <option value="">全部分类 ({{ tools.length }})</option>
          <option v-for="cat in toolCategories" :key="cat" :value="cat">{{ cat }}</option>
        </select>
        <select v-model="toolStateFilter">
          <option value="all">全部状态</option>
          <option value="enabled">仅已启用 ({{ enabledToolsCount }})</option>
          <option value="disabled">仅已禁用 ({{ tools.length - enabledToolsCount }})</option>
        </select>
        <div v-if="isAdmin" style="margin-left:auto;display:flex;gap:6px;">
          <button type="button" class="sm" :disabled="busy || filteredTools.length === 0" @click="batchSetFiltered(true)">
            当前全部启用
          </button>
          <button type="button" class="sm danger" :disabled="busy || filteredTools.length === 0" @click="batchSetFiltered(false)">
            当前全部禁用
          </button>
        </div>
      </div>

      <div class="table-wrapper" style="height:370px;">
        <table class="data-table">
          <thead>
            <tr>
              <th style="width:68px;">状态</th>
              <th style="width:190px;">工具名称</th>
              <th style="width:130px;">分类</th>
              <th style="width:155px;">属性</th>
              <th>说明与参数</th>
              <th style="width:76px;">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="tool in filteredTools" :key="tool.name">
              <td>
                <label class="switch-lbl">
                  <input
                    type="checkbox"
                    :checked="tool.enabled"
                    :disabled="busy || !isAdmin"
                    @change="toggleSingleTool(tool.name, ($event.target as HTMLInputElement).checked)"
                  />
                  <span>{{ tool.enabled ? '启用' : '禁用' }}</span>
                </label>
              </td>
              <td class="mono" style="font-weight:600;">{{ tool.name }}</td>
              <td><span class="badge">{{ tool.category }}</span></td>
              <td>
                <div style="display:flex;gap:4px;flex-wrap:wrap;">
                  <span class="badge" :class="tool.readOnlyAllowed ? 'ok' : ''">
                    {{ tool.readOnlyAllowed ? '只读' : '读写' }}
                  </span>
                  <span v-if="tool.isPluginTool" class="badge accent">@McpTool</span>
                </div>
              </td>
              <td>
                <div class="tool-desc">{{ tool.description }}</div>
                <div v-if="tool.params.length > 0" class="tool-params mono">
                  参数:
                  <span v-for="p in tool.params" :key="p.name" class="param-chip">
                    {{ p.name }}<span v-if="p.required" style="color:var(--danger);">*</span>
                  </span>
                </div>
              </td>
              <td>
                <button
                  type="button"
                  class="sm"
                  :disabled="!isAdmin || !tool.enabled"
                  @click="openInConsole(tool.name)"
                >
                  使用
                </button>
              </td>
            </tr>
            <tr v-if="filteredTools.length === 0">
              <td colspan="6" class="empty-td">未匹配到符合条件的 MCP 工具</td>
            </tr>
          </tbody>
        </table>
      </div>
    </div>

    <!-- Tab 3: Interactive MCP Tool Runner (Make all enabled MCP tools usable right inside Web!) -->
    <div v-else class="mcp-pane console-split">
      <div class="console-form">
        <div class="form-row">
          <label class="f-item" style="flex:1;">
            选择 MCP 工具 ({{ enabledToolsList.length }} 可用)
            <select v-model="selectedToolName" class="mono" style="width:100%;" @change="onSelectConsoleTool">
              <option v-for="t in enabledToolsList" :key="t.name" :value="t.name">
                [{{ t.category }}] {{ t.name }}
              </option>
            </select>
          </label>
          <label class="chk-lbl" style="padding-top:16px;">
            <input v-model="consoleAsync" type="checkbox" />
            async 异步任务
          </label>
          <button
            type="button"
            class="primary"
            style="margin-top:16px;"
            :disabled="calling || !isAdmin || !selectedTool || !selectedTool.enabled"
            @click="runConsoleTool"
          >
            {{ calling ? '执行中...' : '调用 MCP 工具' }}
          </button>
        </div>

        <div v-if="selectedTool" class="tool-summary-bar">
          <span>{{ selectedTool.description }}</span>
          <span v-if="selectedTool.supportedPayloads && selectedTool.supportedPayloads.length > 0" class="badge mono">
            支持载荷: {{ selectedTool.supportedPayloads.join(', ') }}
          </span>
        </div>

        <div v-if="selectedTool && selectedTool.params.length > 0" class="param-grid">
          <div v-for="p in selectedTool.params" :key="p.name" class="param-field">
            <label>
              <span class="mono">{{ p.name }}</span>
              <span v-if="p.required" style="color:var(--danger);"> *</span>
              <span class="p-type">({{ p.type }})</span>
            </label>
            <select v-if="p.name === 'shellId'" v-model="consoleArgs[p.name]" class="mono">
              <option value="">-- 请选择目标 Shell --</option>
              <option v-for="s in shells" :key="s.id" :value="s.id">
                {{ s.remark ? `${s.remark} — ` : '' }}{{ s.url }} [{{ s.payload }}] ({{ s.id.slice(0, 8) }})
              </option>
            </select>
            <input
              v-else-if="p.type === 'integer'"
              v-model.number="consoleArgs[p.name]"
              type="number"
              class="mono"
              :placeholder="p.description || p.defaultValue || ''"
            />
            <select v-else-if="p.type === 'boolean'" v-model="consoleArgs[p.name]">
              <option value="">默认</option>
              <option value="true">true</option>
              <option value="false">false</option>
            </select>
            <input
              v-else
              v-model="consoleArgs[p.name]"
              type="text"
              class="mono"
              :placeholder="p.description || p.defaultValue || ''"
            />
          </div>
        </div>
        <div v-else class="hint-text">该 MCP 工具无需传参，可直接点击「调用 MCP 工具」。</div>
      </div>

      <div class="console-output-box">
        <div class="console-head">
          <div style="display:flex;align-items:center;gap:8px;">
            <strong style="font-size:12px;">MCP 工具返回结果</strong>
            <span v-if="callResult" class="badge mono" :class="callResult.ok ? 'ok' : 'err'">
              {{ callResult.ok ? 'OK' : String(callResult.errorCode || 'ERROR') }}
            </span>
            <span v-if="callResult?.elapsedMs !== undefined" class="badge mono">{{ callResult.elapsedMs }} ms</span>
            <span v-if="callResult?.truncated" class="badge accent">已分页 · 可拉取下一页</span>
          </div>
          <div style="display:flex;gap:6px;">
            <button
              v-if="callResult?.nextCursor"
              type="button"
              class="sm"
              :disabled="calling"
              @click="fetchNextPage(String(callResult.nextCursor), Number(callResult.nextOffset || 0))"
            >
              下一页 (mcp_output_page)
            </button>
            <button v-if="consoleOutputText" type="button" class="sm" @click="copyText(consoleOutputText, '已复制输出')">复制输出</button>
            <button type="button" class="sm" @click="callResult = null">清空</button>
          </div>
        </div>
        <pre class="dark-console mono">{{ consoleOutputText || '选择任意启用的 MCP 工具并填入参数后点击「调用 MCP 工具」...' }}</pre>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue';
import { apiRequest } from '../api/client';
import type { McpStatusSnapshot, McpToolItem, ShellSummary } from '../types';

const props = defineProps<{
  shells: ShellSummary[];
  isAdmin?: boolean;
}>();

const emit = defineEmits<{
  'shells-changed': [];
}>();

const activeTab = ref<'server' | 'tools' | 'console'>('server');
const snippetTab = ref<'claudeJson' | 'claudeSseJson' | 'codexToml' | 'claudeCli'>('claudeJson');
const busy = ref(false);
const calling = ref(false);
const notice = ref('');
const error = ref('');
const showToken = ref(false);
const tokenInput = ref('');

const status = ref<McpStatusSnapshot>({
  running: false,
  bindHost: '127.0.0.1',
  port: 9123,
  mode: 'read-write',
  localFileAccessEnabled: true,
  requireTlsProxyOnExternalBind: false,
  autoStart: false,
  tokenMasked: '',
  preferredHost: '127.0.0.1',
  preferredMcpUrl: 'http://127.0.0.1:9123/mcp',
  preferredSseUrl: 'http://127.0.0.1:9123/sse',
  accessUrls: [],
  totalTools: 0,
  enabledTools: 0,
  disabledTools: 0,
  clientConfigs: {},
  metrics: {},
  recentLogs: []
});

const form = reactive({
  bindHost: '127.0.0.1',
  port: 9123,
  mode: 'read-write',
  localFileAccessEnabled: true,
  autoStart: false
});

const tools = ref<McpToolItem[]>([]);
const toolSearch = ref('');
const toolCategoryFilter = ref('');
const toolStateFilter = ref<'all' | 'enabled' | 'disabled'>('all');

const selectedToolName = ref('shell_list');
const consoleAsync = ref(false);
// eslint-disable-next-line @typescript-eslint/no-explicit-any
const consoleArgs = reactive<Record<string, any>>({});
const callResult = ref<Record<string, unknown> | null>(null);

const isAdmin = computed(() => props.isAdmin !== false && status.value.canManage !== false);
const enabledToolsCount = computed(() => tools.value.filter((t) => t.enabled).length);
const enabledToolsList = computed(() => tools.value.filter((t) => t.enabled));

const toolCategories = computed(() => {
  const seen = new Set<string>();
  for (const t of tools.value) {
    if (t.category) seen.add(t.category);
  }
  return Array.from(seen);
});

const filteredTools = computed(() => {
  const q = toolSearch.value.trim().toLowerCase();
  return tools.value.filter((t) => {
    if (toolCategoryFilter.value && t.category !== toolCategoryFilter.value) return false;
    if (toolStateFilter.value === 'enabled' && !t.enabled) return false;
    if (toolStateFilter.value === 'disabled' && t.enabled) return false;
    if (q && !t.name.toLowerCase().includes(q) && !t.description.toLowerCase().includes(q)) return false;
    return true;
  });
});

const activeSnippet = computed(() => status.value.clientConfigs?.[snippetTab.value] || '');
const selectedTool = computed(() => tools.value.find((t) => t.name === selectedToolName.value) || null);

const consoleOutputText = computed(() => {
  if (!callResult.value) return '';
  return JSON.stringify(callResult.value, null, 2);
});

onMounted(refreshAll);

async function refreshAll() {
  error.value = '';
  try {
    const [st, catalog] = await Promise.all([
      apiRequest<McpStatusSnapshot>('/api/mcp/status'),
      apiRequest<{ tools: McpToolItem[] }>('/api/mcp/tools')
    ]);
    applyStatus(st);
    tools.value = catalog.tools || [];
    if (!selectedTool.value && enabledToolsList.value.length > 0) {
      selectedToolName.value = enabledToolsList.value[0].name;
      onSelectConsoleTool();
    }
  } catch (e) {
    error.value = (e as Error).message;
  }
}

function applyStatus(st: McpStatusSnapshot) {
  status.value = st;
  form.bindHost = st.bindHost || '127.0.0.1';
  form.port = Number(st.port || 9123);
  form.mode = st.mode || 'read-write';
  form.localFileAccessEnabled = Boolean(st.localFileAccessEnabled);
  form.autoStart = Boolean(st.autoStart);
  tokenInput.value = st.token ?? st.tokenMasked ?? '';
}

async function startMcp() {
  busy.value = true;
  error.value = '';
  notice.value = '';
  try {
    const st = await apiRequest<McpStatusSnapshot>('/api/mcp/start', {
      method: 'POST',
      body: JSON.stringify({
        bindHost: form.bindHost,
        port: form.port,
        mode: form.mode,
        localFileAccessEnabled: form.localFileAccessEnabled,
        autoStart: form.autoStart
      })
    });
    applyStatus(st);
    notice.value = `MCP 服务已开启: ${st.bindHost}:${st.port}`;
  } catch (e) {
    error.value = (e as Error).message;
  } finally {
    busy.value = false;
  }
}

async function stopMcp() {
  busy.value = true;
  error.value = '';
  notice.value = '';
  try {
    const st = await apiRequest<McpStatusSnapshot>('/api/mcp/stop', { method: 'POST', body: '{}' });
    applyStatus(st);
    notice.value = 'MCP 服务已关闭';
  } catch (e) {
    error.value = (e as Error).message;
  } finally {
    busy.value = false;
  }
}

async function saveConfig() {
  busy.value = true;
  error.value = '';
  notice.value = '';
  try {
    const st = await apiRequest<McpStatusSnapshot>('/api/mcp/config', {
      method: 'PUT',
      body: JSON.stringify({ ...form })
    });
    applyStatus(st);
    notice.value = 'MCP 配置已保存';
  } catch (e) {
    error.value = (e as Error).message;
  } finally {
    busy.value = false;
  }
}

async function applyToken(customToken: string) {
  busy.value = true;
  error.value = '';
  notice.value = '';
  try {
    const st = await apiRequest<McpStatusSnapshot>('/api/mcp/token', {
      method: 'POST',
      body: JSON.stringify({ token: customToken.trim() })
    });
    applyStatus(st);
    notice.value = customToken.trim() ? 'Bearer Token 已更新' : '已重新生成 Bearer Token';
  } catch (e) {
    error.value = (e as Error).message;
  } finally {
    busy.value = false;
  }
}

async function writeLocalClient(client: 'claude' | 'codex' | 'all') {
  busy.value = true;
  error.value = '';
  notice.value = '';
  try {
    const res = await apiRequest<{ report: string }>('/api/mcp/write-client', {
      method: 'POST',
      body: JSON.stringify({ client })
    });
    notice.value = `已写入本机配置 (${client}): ${(res.report || '').split('\n')[0]}`;
  } catch (e) {
    error.value = (e as Error).message;
  } finally {
    busy.value = false;
  }
}

async function toggleSingleTool(toolName: string, enabled: boolean) {
  await updateToolStates({ [toolName]: enabled }, `${toolName} 已${enabled ? '启用' : '禁用'}`);
}

async function batchSetFiltered(enabled: boolean) {
  const map: Record<string, boolean> = {};
  for (const t of filteredTools.value) {
    map[t.name] = enabled;
  }
  await updateToolStates(map, `已批量${enabled ? '启用' : '禁用'} ${filteredTools.value.length} 个 MCP 工具`);
}

async function updateToolStates(map: Record<string, boolean>, okMsg: string) {
  busy.value = true;
  error.value = '';
  notice.value = '';
  try {
    const res = await apiRequest<{ tools: McpToolItem[]; enabledCount: number; disabledCount: number; total: number }>('/api/mcp/tools/state', {
      method: 'PUT',
      body: JSON.stringify({ tools: map })
    });
    tools.value = res.tools || [];
    status.value.enabledTools = res.enabledCount;
    status.value.disabledTools = res.disabledCount ?? Math.max(0, res.total - res.enabledCount);
    status.value.totalTools = res.total;
    if ((!selectedTool.value || !selectedTool.value.enabled) && enabledToolsList.value.length > 0) {
      selectedToolName.value = enabledToolsList.value[0].name;
      onSelectConsoleTool();
    }
    notice.value = okMsg;
  } catch (e) {
    error.value = (e as Error).message;
  } finally {
    busy.value = false;
  }
}

function openInConsole(toolName: string) {
  selectedToolName.value = toolName;
  onSelectConsoleTool();
  activeTab.value = 'console';
}

function onSelectConsoleTool() {
  Object.keys(consoleArgs).forEach((k) => delete consoleArgs[k]);
  callResult.value = null;
  const tool = selectedTool.value;
  if (!tool) return;
  for (const p of tool.params) {
    if (p.name === 'shellId') {
      consoleArgs[p.name] = props.shells[0]?.id || '';
    } else if (p.defaultValue !== undefined) {
      if (p.type === 'boolean') {
        const b = String(p.defaultValue).trim().toLowerCase();
        consoleArgs[p.name] = b === 'true' ? 'true' : (b === 'false' ? 'false' : '');
      } else {
        consoleArgs[p.name] = p.defaultValue;
      }
    } else {
      consoleArgs[p.name] = '';
    }
  }
}

async function runConsoleTool() {
  if (!selectedTool.value) return;
  calling.value = true;
  error.value = '';
  try {
    const args: Record<string, unknown> = {};
    for (const p of selectedTool.value.params) {
      const val = consoleArgs[p.name];
      if (val === '' || val === undefined || val === null) continue;
      if (p.type === 'boolean') {
        args[p.name] = val === true || val === 'true';
        continue;
      }
      if (typeof val === 'string' && (val.trim().startsWith('{') || val.trim().startsWith('['))) {
        try {
          args[p.name] = JSON.parse(val);
          continue;
        } catch {
          // treat as plain string
        }
      }
      args[p.name] = val;
    }
    if (consoleAsync.value) {
      args.async = true;
    }
    const res = await apiRequest<Record<string, unknown>>(
      `/api/mcp/tools/${encodeURIComponent(selectedTool.value.name)}/call`,
      { method: 'POST', body: JSON.stringify(args) }
    );
    callResult.value = res;
    if (['shell_add', 'shell_edit', 'shell_delete', 'shell_clone', 'shell_import'].includes(selectedTool.value.name) && res.ok) {
      emit('shells-changed');
    }
  } catch (e) {
    error.value = (e as Error).message;
  } finally {
    calling.value = false;
  }
}

async function fetchNextPage(cursor: string, offset: number) {
  calling.value = true;
  error.value = '';
  try {
    callResult.value = await apiRequest<Record<string, unknown>>(
      '/api/mcp/tools/mcp_output_page/call',
      { method: 'POST', body: JSON.stringify({ cursor, offset }) }
    );
  } catch (e) {
    error.value = (e as Error).message;
  } finally {
    calling.value = false;
  }
}

async function copyText(text: string, msgText: string) {
  try {
    await navigator.clipboard.writeText(text);
    notice.value = msgText;
  } catch {
    error.value = '浏览器剪贴板写入失败';
  }
}
</script>

<style scoped>
.mcp-wrap {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.mcp-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  border-bottom: 1px solid var(--border);
  gap: 8px;
}

.mcp-tabs {
  display: flex;
  gap: 4px;
}

.mcp-tab {
  border: 1px solid transparent;
  border-bottom: none;
  border-radius: 5px 5px 0 0;
  padding: 6px 13px;
  font-size: 12.5px;
  background: transparent;
  color: var(--text-muted);
}

.mcp-tab.active {
  background: var(--bg-panel);
  color: var(--accent);
  border-color: var(--border);
  border-bottom-color: var(--bg-panel);
  margin-bottom: -1px;
  font-weight: 600;
}

.mcp-status-pills {
  display: flex;
  align-items: center;
  gap: 6px;
  padding-bottom: 4px;
}

.mcp-pane {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.mcp-metrics-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 8px;
}

.metric-card,
.mcp-card {
  border: 1px solid var(--border);
  border-radius: 6px;
  padding: 10px;
  background: var(--bg-elevated);
}

.m-lbl {
  font-size: 11px;
  color: var(--text-muted);
  margin-bottom: 3px;
}

.m-val {
  font-size: 12.5px;
  font-weight: 600;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.card-title {
  font-size: 12.5px;
  font-weight: 600;
  margin-bottom: 8px;
}

.form-row {
  display: flex;
  gap: 8px;
  align-items: center;
  flex-wrap: wrap;
}

.f-item {
  display: flex;
  flex-direction: column;
  gap: 3px;
  font-size: 11.5px;
  color: var(--text-muted);
}

.quick-btns,
.chk-group,
.act-group {
  display: flex;
  gap: 6px;
  align-items: center;
  flex-wrap: wrap;
}

.chk-lbl {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 12px;
  cursor: pointer;
}

.snippet-box {
  margin: 0;
  padding: 8px 10px;
  border-radius: 5px;
  background: var(--bg-panel);
  border: 1px solid var(--border);
  font-size: 11.5px;
  max-height: 155px;
  overflow: auto;
  white-space: pre-wrap;
  word-break: break-all;
}

.tools-toolbar {
  display: flex;
  gap: 8px;
  align-items: center;
  flex-wrap: wrap;
}

.switch-lbl {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 12px;
  cursor: pointer;
}

.tool-desc {
  font-size: 12px;
  line-height: 1.35;
}

.tool-params {
  margin-top: 3px;
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
  font-size: 11px;
  color: var(--text-muted);
}

.param-chip {
  background: var(--bg-panel);
  border: 1px solid var(--border);
  border-radius: 3px;
  padding: 0 4px;
}

.console-form {
  border: 1px solid var(--border);
  border-radius: 6px;
  padding: 10px;
  background: var(--bg-elevated);
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.tool-summary-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  font-size: 12px;
  color: var(--text-muted);
}

.param-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px;
}

.param-field {
  display: flex;
  flex-direction: column;
  gap: 3px;
}

.param-field label {
  font-size: 11.5px;
}

.p-type {
  font-size: 11px;
  color: var(--text-muted);
}

.console-output-box {
  display: flex;
  flex-direction: column;
  border: 1px solid var(--border);
  border-radius: 6px;
  overflow: hidden;
}

.console-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 6px 10px;
  background: var(--bg-elevated);
  border-bottom: 1px solid var(--border);
}

.dark-console {
  margin: 0;
  padding: 10px;
  background: #111317;
  color: #e4e4e7;
  font-size: 12px;
  line-height: 1.45;
  height: 210px;
  overflow: auto;
  white-space: pre-wrap;
  word-break: break-all;
}

.badge.err {
  background: rgba(239, 68, 68, 0.14);
  color: #dc2626;
}

.hint-text {
  font-size: 12px;
  color: var(--text-muted);
}
</style>
