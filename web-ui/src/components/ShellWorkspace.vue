<template>
  <div class="ws-shell">
    <!-- Top Desktop Shell Title Strip -->
    <div class="ws-header">
      <div class="ws-title">
        <span class="dot" :class="{ online: shell.online }"></span>
        <span class="ws-name">
          Shell: {{ shell.remark || shortId(shell.id) }} — {{ shell.url }}
        </span>
        <span class="badge accent mono">[{{ shell.payload }} / {{ shell.cryption }}]</span>
        <span v-if="shell.location" class="badge">{{ shell.location }}</span>
      </div>

      <div class="ws-actions">
        <button type="button" class="sm primary" :disabled="testing" @click="testShell">
          <DesktopIcons name="interact" :size="12" />
          {{ testing ? '握手中...' : (shell.online ? '重新握手' : '连接 / 握手') }}
        </button>
        <button type="button" class="sm" @click="$emit('edit', shell.id)">
          <DesktopIcons name="edit" :size="12" /> 编辑配置
        </button>
        <button v-if="shell.online" type="button" class="sm" @click="closeSession">断开会话</button>
        <button type="button" class="sm danger" @click="$emit('delete', shell.id)">
          <DesktopIcons name="delete" :size="12" /> 移除
        </button>
      </div>
    </div>

    <!-- Original ShellManage.java Tab Order -->
    <nav class="ws-tabs" role="tablist" aria-label="ShellManage 功能选项卡">
      <button
        v-for="t in visibleTabs"
        :key="t.id"
        type="button"
        role="tab"
        :aria-selected="activeTab === t.id"
        class="tab-btn"
        :class="{ active: activeTab === t.id }"
        @click="switchTab(t.id)"
      >
        <DesktopIcons :name="t.icon" :size="13" />
        <span>{{ t.label }}</span>
      </button>
    </nav>

    <div v-if="tabError" class="error-banner" style="margin: 6px 10px 0;">{{ tabError }}</div>

    <!-- Tab Body -->
    <div class="ws-body">
      <!-- 1. BasicsInfo (基础信息) -->
      <div v-if="activeTab === 'info'" class="info-pane">
        <div class="info-toolbar">
          <button type="button" class="sm primary" @click="loadInfo">
            <DesktopIcons name="refresh" :size="12" /> 刷新基础信息
          </button>
          <span class="muted-hint">对应原版 ShellBasicsInfo：展示 OS、JDK/CLR、Web根目录、环境变量等明细</span>
        </div>
        <div class="info-grid">
          <div class="info-kv"><span class="k">OS 系统</span><span class="v mono">{{ basics.osInfo || '-' }}</span></div>
          <div class="info-kv"><span class="k">当前用户</span><span class="v mono">{{ basics.currentUser || '-' }}</span></div>
          <div class="info-kv"><span class="k">当前目录</span><span class="v mono">{{ basics.currentDir || '-' }}</span></div>
          <div class="info-kv"><span class="k">Web 根目录</span><span class="v mono">{{ basics.webDir || '-' }}</span></div>
          <div class="info-kv"><span class="k">临时目录</span><span class="v mono">{{ basics.tempDir || '-' }}</span></div>
          <div class="info-kv">
            <span class="k">架构</span>
            <span class="v mono">{{ basics.isWindows ? 'Windows' : 'Linux/POSIX' }} · {{ basics.isX64 ? 'x64' : 'x86' }}</span>
          </div>
        </div>
        <textarea
          readonly
          class="basics-area mono"
          :value="String(basics.basicsInfo || '点击「连接 / 握手」或「刷新基础信息」获取目标基础信息...')"
        />
      </div>

      <!-- 2. ExecCommand (命令执行 - DragonConsole 内联提示符风格) -->
      <div v-else-if="activeTab === 'cmd'" class="cmd-pane">
        <div class="cmd-config-bar">
          <label class="inline-lbl">
            执行模式:
            <select v-model="execMode" @change="onExecModeChange">
              <option value="EASY">EASY (自动追踪 cd + cmd /c · sh -c)</option>
              <option value="NO_MODE">NO_MODE (直连 / 自定义模板)</option>
            </select>
          </label>
          <label class="inline-lbl" style="flex:1;min-width:220px;">
            命令模板:
            <input
              v-model="commandFormat"
              type="text"
              class="mono"
              style="flex:1;"
              placeholder="留空自动；自定义格式使用 {command}，如 powershell -c &quot;{command}&quot;"
            />
          </label>
          <label class="inline-lbl">
            <input v-model="cmdAsync" type="checkbox" /> 异步后台任务
          </label>
          <button type="button" class="sm" @click="sendCmdToAi" title="将选中输出或最近命令结果发送到右侧 AI作战">
            发送到 AI
          </button>
          <button type="button" class="sm" @click="clearCmdConsole">清屏 (cls)</button>
        </div>

        <div ref="cmdScrollRef" class="cmd-console" @click="focusInlineCmd">
          <div class="cmd-welcome mono">
            GSL5 ShellExecCommand — 当前目录: {{ currentDir || basics.currentDir || '-' }}（直接在下方提示符输入命令回车执行，支持上下键历史、cd 切换目录、cls 清屏）
          </div>

          <div v-for="(item, idx) in cmdLogs" :key="idx" class="cmd-entry">
            <div class="cmd-prompt mono">
              <span class="prompt-pfx">{{ item.prompt }}</span>
              <span class="prompt-cmd">{{ item.command }}</span>
              <span class="elapsed">[{{ item.elapsedMs }} ms]</span>
            </div>
            <pre v-if="item.output" class="cmd-out mono">{{ item.output }}</pre>
          </div>

          <!-- Inline Prompt inside console flow (no separate bottom footer bar) -->
          <form class="cmd-inline-row" @submit.prevent="execCmd">
            <span class="prompt-pfx mono">{{ promptString }}</span>
            <input
              ref="inlineCmdRef"
              v-model="cmdInput"
              type="text"
              class="cmd-inline-input mono"
              :disabled="cmdRunning"
              :placeholder="cmdRunning ? '命令执行中，请稍候...' : '输入命令并回车...'"
              autocomplete="off"
              spellcheck="false"
              @keydown.up.prevent="historyPrev"
              @keydown.down.prevent="historyNext"
              @keydown.ctrl.l.prevent="clearCmdConsole"
            />
            <span v-if="cmdRunning" class="badge accent mono">RUN</span>
          </form>
        </div>
      </div>

      <!-- 3. FileManage (文件管理) -->
      <KeepAlive>
        <FilesTab v-if="activeTab === 'files'" :shell-id="shell.id" :encodings="encodings" />
      </KeepAlive>

      <!-- 4. DatabaseManage (数据库) -->
      <KeepAlive>
        <DbTab v-if="activeTab === 'db'" :shell-id="shell.id" :encodings="encodings" />
      </KeepAlive>

      <!-- 5. Netstat (网络连接) -->
      <KeepAlive>
        <NetstatTab v-if="activeTab === 'netstat'" :shell-id="shell.id" />
      </KeepAlive>

      <!-- 6. Note (笔记) -->
      <div v-if="activeTab === 'note'" class="note-pane">
        <div class="note-bar">
          <span class="note-title">目标渗透笔记 (ShellNote)</span>
          <div style="display:flex;align-items:center;gap:8px;">
            <span v-if="noteStatus" class="badge ok">{{ noteStatus }}</span>
            <button type="button" class="sm primary" @click="saveNote">保存笔记</button>
          </div>
        </div>
        <textarea
          v-model="noteText"
          class="note-textarea mono"
          placeholder="记录目标主机信息、内网网段、弱口令/凭据、已部署后门或内存马信息..."
        />
      </div>

      <!-- 7. SuperTerminal (超级终端 / RealCmd) -->
      <KeepAlive>
        <TerminalTab v-if="activeTab === 'terminal'" ref="terminalTabRef" :shell-id="shell.id" />
      </KeepAlive>

      <!-- 8. PostExPluginHub (后渗透) -->
      <KeepAlive>
        <PluginsTab v-if="activeTab === 'plugins'" :shell-id="shell.id" :payload="shell.payload" />
      </KeepAlive>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue';
import { apiRequest } from '../api/client';
import { useRightDrawer } from '../drawer/useRightDrawer';
import {
  activeWorkspaceShell,
  onWorkspaceAction,
  registerSelectionProvider,
  syncShellSubState
} from '../drawer/workspaceActionBus';
import DesktopIcons from './DesktopIcons.vue';
import DbTab from './DbTab.vue';
import FilesTab from './FilesTab.vue';
import NetstatTab from './NetstatTab.vue';
import PluginsTab from './PluginsTab.vue';
import TerminalTab from './TerminalTab.vue';
import type { ShellSummary } from '../types';

const props = defineProps<{ shell: ShellSummary; encodings?: string[] }>();

const emit = defineEmits<{
  (e: 'refresh'): void;
  (e: 'edit', id: string): void;
  (e: 'delete', id: string): void;
  (e: 'log', source: string, action: string, detail: string, level?: 'info' | 'ok' | 'warn' | 'err'): void;
}>();

// Exact tab order from core/ui/ShellManage.java
const tabs = [
  { id: 'info', label: '基础信息', icon: 'info' },
  { id: 'cmd', label: '命令执行', icon: 'cmd' },
  { id: 'files', label: '文件管理', icon: 'file' },
  { id: 'db', label: '数据库', icon: 'database' },
  { id: 'netstat', label: '网络连接', icon: 'netstat' },
  { id: 'note', label: '笔记', icon: 'note' },
  { id: 'terminal', label: '超级终端', icon: 'terminal' },
  { id: 'plugins', label: '后渗透', icon: 'postex' }
] as const;

type TabId = (typeof tabs)[number]['id'];

const isDirectDbShell = computed(() =>
  Boolean(
    props.shell.directJdbc ||
      props.shell.cryption === 'DIRECT_JDBC' ||
      props.shell.payload === 'DirectJdbcPayload' ||
      (props.shell.url || '').trim().toLowerCase().startsWith('jdbc:')
  )
);

const visibleTabs = computed(() =>
  isDirectDbShell.value ? tabs.filter((t) => t.id === 'info' || t.id === 'db' || t.id === 'note') : tabs
);

const activeTab = ref<TabId>('info');
const testing = ref(false);
const tabError = ref('');
const basics = ref<Record<string, unknown>>({});
const currentDir = ref('');
const noteText = ref('');
const noteStatus = ref('');

const execMode = ref<'EASY' | 'NO_MODE'>('EASY');
const commandFormat = ref('');
const cmdInput = ref('');
const cmdAsync = ref(false);
const cmdRunning = ref(false);
const cmdHistory = ref<string[]>([]);
let histIdx = -1;
const cmdLogs = ref<Array<{ prompt: string; command: string; output: string; elapsedMs: number }>>([]);
const cmdScrollRef = ref<HTMLElement | null>(null);
const inlineCmdRef = ref<HTMLInputElement | null>(null);
const terminalTabRef = ref<InstanceType<typeof TerminalTab> | null>(null);
const rightDrawer = useRightDrawer();

let stopActionSub: (() => void) | null = null;
let stopCmdSelProvider: (() => void) | null = null;

const currentUserPrefix = computed(() => {
  const u = String(basics.value.currentUser || '').trim();
  return u || 'shell';
});

const promptString = computed(() => {
  const dir = currentDir.value || String(basics.value.currentDir || '~');
  return `${currentUserPrefix.value} @ ${dir}>`;
});

function shortId(id: string): string {
  return id.length > 10 ? id.slice(0, 8) : id;
}

onMounted(() => {
  initWorkspace();
  syncShellSubState(props.shell.id, activeTab.value, currentDir.value, basics.value);
  stopCmdSelProvider = registerSelectionProvider(`cmd:${props.shell.id}`, () => {
    const sel = window.getSelection?.()?.toString().trim() || '';
    if (sel) {
      return {
        shellId: props.shell.id,
        source: 'cmd',
        label: `命令输出选中 (${sel.length} 字符)`,
        content: sel
      };
    }
    const last = cmdLogs.value[cmdLogs.value.length - 1];
    if (last && (last.command || last.output)) {
      return {
        shellId: props.shell.id,
        source: 'cmd',
        label: `最近命令: ${last.command.slice(0, 28)}`,
        content: `$ ${last.command}\n${last.output || ''}`.trim()
      };
    }
    return null;
  });
  stopActionSub = onWorkspaceAction(async (action) => {
    if (action.type !== 'fill-terminal') return;
    const isTarget = action.shellId
      ? action.shellId === props.shell.id
      : activeWorkspaceShell.value?.id === props.shell.id;
    if (!isTarget) return;
    if (activeTab.value === 'terminal' && terminalTabRef.value?.fillCommand(action.command)) {
      return;
    }
    activeTab.value = 'cmd';
    cmdInput.value = action.command;
    await nextTick();
    inlineCmdRef.value?.focus();
    inlineCmdRef.value?.select();
  });
});

onBeforeUnmount(() => {
  stopActionSub?.();
  stopCmdSelProvider?.();
});

watch([activeTab, currentDir, basics], () => {
  syncShellSubState(props.shell.id, activeTab.value, currentDir.value, basics.value);
});

function sendCmdToAi() {
  const sel = window.getSelection?.()?.toString().trim() || '';
  let content = sel;
  let label = sel ? `命令输出选中 (${sel.length} 字符)` : '';
  if (!content) {
    const recent = cmdLogs.value.slice(-3);
    content = recent.map((item) => `${item.prompt} ${item.command}\n${item.output || ''}`).join('\n\n').trim();
    label = recent.length > 0 ? `最近 ${recent.length} 条命令输出` : '当前命令窗口';
  }
  rightDrawer.open('ai-harness', {
    shellId: props.shell.id,
    snippet: content
      ? {
          shellId: props.shell.id,
          source: 'cmd',
          label,
          content
        }
      : undefined
  });
}

watch(() => props.shell.id, () => {
  cmdLogs.value = [];
  tabError.value = '';
  noteStatus.value = '';
  initWorkspace();
});

async function switchTab(id: TabId) {
  activeTab.value = id;
  if (id === 'cmd') {
    await nextTick();
    inlineCmdRef.value?.focus();
  }
}

function focusInlineCmd() {
  const sel = window.getSelection()?.toString();
  if (sel && sel.length > 0) return;
  inlineCmdRef.value?.focus();
}

function clearCmdConsole() {
  cmdLogs.value = [];
  inlineCmdRef.value?.focus();
}

async function initWorkspace() {
  activeTab.value = isDirectDbShell.value ? 'db' : 'info';
  basics.value = props.shell.session?.basics || {};
  currentDir.value = String(basics.value.currentDir || '');
  try {
    const sRes = await apiRequest<{ settings?: Record<string, string> }>('/api/settings');
    const mode = sRes.settings?.EXEC_COMMAND_MODE;
    if (mode === 'EASY' || mode === 'NO_MODE') {
      execMode.value = mode;
    }
  } catch {
    // ignore
  }
  try {
    const n = await apiRequest<{ note: string }>(`/api/shells/${encodeURIComponent(props.shell.id)}/note`);
    noteText.value = n.note || '';
  } catch {
    noteText.value = '';
  }
  if (!basics.value.basicsInfo) {
    await loadInfo();
  }
}

function onExecModeChange() {
  if (execMode.value === 'NO_MODE' && !commandFormat.value) {
    commandFormat.value = basics.value.isWindows ? 'cmd /c "{command}"' : "sh -c '{command}'";
  }
}

async function testShell() {
  testing.value = true;
  tabError.value = '';
  try {
    const info = await apiRequest<Record<string, unknown>>(
      `/api/shells/${encodeURIComponent(props.shell.id)}/test`,
      { method: 'POST' }
    );
    basics.value = info;
    currentDir.value = String(info.currentDir || '');
    emit('log', 'Shell管理', '握手成功', props.shell.url, 'ok');
    emit('refresh');
  } catch (e) {
    tabError.value = (e as Error).message;
    emit('log', 'Shell管理', '握手失败', `${props.shell.url}: ${tabError.value}`, 'err');
  } finally {
    testing.value = false;
  }
}

async function loadInfo() {
  tabError.value = '';
  try {
    const info = await apiRequest<Record<string, unknown>>(
      `/api/shells/${encodeURIComponent(props.shell.id)}/info`
    );
    basics.value = info;
    currentDir.value = String(info.currentDir || '');
    emit('refresh');
  } catch (e) {
    tabError.value = (e as Error).message;
  }
}

async function closeSession() {
  tabError.value = '';
  try {
    await apiRequest(`/api/shells/${encodeURIComponent(props.shell.id)}/close`, { method: 'POST' });
    emit('log', 'Shell管理', '断开会话', props.shell.url, 'warn');
    emit('refresh');
  } catch (e) {
    tabError.value = (e as Error).message;
  }
}

async function saveNote() {
  tabError.value = '';
  try {
    await apiRequest(`/api/shells/${encodeURIComponent(props.shell.id)}/note`, {
      method: 'PUT',
      body: JSON.stringify({ note: noteText.value })
    });
    noteStatus.value = '已保存';
    setTimeout(() => {
      noteStatus.value = '';
    }, 2000);
    emit('log', 'Shell管理', '保存笔记', props.shell.url, 'ok');
  } catch (e) {
    tabError.value = (e as Error).message;
  }
}

async function execCmd() {
  const raw = cmdInput.value.trim();
  if (!raw) return;
  if (raw.toLowerCase() === 'cls' || raw.toLowerCase() === 'clear') {
    cmdInput.value = '';
    clearCmdConsole();
    return;
  }

  const snapPrompt = promptString.value;
  cmdRunning.value = true;
  tabError.value = '';
  if (cmdHistory.value[0] !== raw) {
    cmdHistory.value.unshift(raw);
  }
  histIdx = -1;
  cmdInput.value = '';
  try {
    const res = await apiRequest<{
      command?: string;
      output?: string;
      elapsedMs?: number;
      currentDir?: string;
      id?: string;
      status?: string;
    }>(`/api/shells/${encodeURIComponent(props.shell.id)}/cmd`, {
      method: 'POST',
      body: JSON.stringify({
        command: raw,
        execMode: execMode.value,
        commandFormat: commandFormat.value.trim(),
        currentDir: currentDir.value,
        async: cmdAsync.value
      })
    });
    if (res.currentDir) currentDir.value = res.currentDir;
    if (res.id) {
      cmdLogs.value.push({
        prompt: snapPrompt,
        command: raw,
        output: `[异步任务已提交] TaskID=${res.id} (${res.status})，请在顶部「插件 → 异步任务队列」或主日志查看结果。`,
        elapsedMs: 0
      });
    } else {
      cmdLogs.value.push({
        prompt: snapPrompt,
        command: res.command || raw,
        output: res.output || '',
        elapsedMs: res.elapsedMs || 0
      });
    }
  } catch (e) {
    cmdLogs.value.push({
      prompt: snapPrompt,
      command: raw,
      output: `[ERROR] ${(e as Error).message}`,
      elapsedMs: 0
    });
  } finally {
    cmdRunning.value = false;
    await nextTick();
    if (cmdScrollRef.value) {
      cmdScrollRef.value.scrollTop = cmdScrollRef.value.scrollHeight;
    }
    inlineCmdRef.value?.focus();
  }
}

function historyPrev() {
  if (cmdHistory.value.length === 0) return;
  histIdx = Math.min(histIdx + 1, cmdHistory.value.length - 1);
  cmdInput.value = cmdHistory.value[histIdx];
}

function historyNext() {
  if (histIdx <= 0) {
    histIdx = -1;
    cmdInput.value = '';
    return;
  }
  histIdx--;
  cmdInput.value = cmdHistory.value[histIdx];
}
</script>

<style scoped>
.ws-shell {
  height: 100%;
  display: flex;
  flex-direction: column;
  overflow: hidden;
  background: var(--bg-canvas);
}

.ws-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 5px 10px;
  background: var(--bg-elevated);
  border-bottom: 1px solid var(--border);
  flex-wrap: wrap;
}

.ws-title {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
  flex: 1;
}

.ws-name {
  font-weight: 600;
  font-size: 12.5px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.ws-actions {
  display: flex;
  align-items: center;
  gap: 5px;
  flex-shrink: 0;
}

.ws-tabs {
  display: flex;
  gap: 2px;
  padding: 4px 8px 0;
  background: var(--bg-elevated);
  border-bottom: 1px solid var(--border);
  overflow-x: auto;
}

.tab-btn {
  border: 1px solid transparent;
  border-bottom: none;
  border-radius: 5px 5px 0 0;
  padding: 5px 11px;
  font-size: 12.5px;
  background: transparent;
  color: var(--text-muted);
  white-space: nowrap;
}

.tab-btn:hover {
  color: var(--text);
  background: var(--bg-hover);
}

.tab-btn.active {
  background: var(--bg-panel);
  color: var(--accent);
  border-color: var(--border);
  border-bottom-color: var(--bg-panel);
  font-weight: 600;
  margin-bottom: -1px;
}

.ws-body {
  flex: 1;
  min-height: 0;
  overflow: hidden;
  padding: 8px;
  background: var(--bg-panel);
}

.info-pane {
  height: 100%;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.info-toolbar {
  display: flex;
  align-items: center;
  gap: 10px;
}

.muted-hint {
  font-size: 12px;
  color: var(--text-muted);
}

.info-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 6px;
}

.info-kv {
  padding: 6px 8px;
  border: 1px solid var(--border);
  border-radius: 4px;
  background: var(--bg-elevated);
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.info-kv .k {
  font-size: 11px;
  color: var(--text-muted);
}

.info-kv .v {
  font-size: 12px;
  word-break: break-all;
}

.basics-area {
  flex: 1;
  width: 100%;
  resize: none;
  background: var(--bg-panel);
  border: 1px solid var(--border);
  border-radius: 4px;
  padding: 8px 10px;
  font-size: 12px;
  line-height: 1.5;
}

.cmd-pane {
  height: 100%;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.cmd-config-bar {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  padding: 5px 8px;
  background: var(--bg-elevated);
  border: 1px solid var(--border);
  border-radius: 4px;
}

.inline-lbl {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
}

/* Inline DragonConsole surface: flows naturally from top to bottom */
.cmd-console {
  flex: 1;
  min-height: 0;
  overflow: auto;
  background: var(--gsl-log-bg);
  color: var(--gsl-log-fg);
  border: 1px solid var(--border-strong);
  border-radius: 4px;
  padding: 10px 12px;
  display: flex;
  flex-direction: column;
  gap: 6px;
  cursor: text;
}

.cmd-welcome {
  color: #64748b;
  font-size: 11.5px;
  border-bottom: 1px dashed #242d3d;
  padding-bottom: 6px;
  margin-bottom: 2px;
}

.cmd-entry {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.cmd-prompt {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 12.5px;
}

.prompt-pfx {
  color: #4ade80;
  font-weight: 600;
  white-space: nowrap;
}

.prompt-cmd {
  color: #f8fafc;
}

.elapsed {
  color: #64748b;
  font-size: 11px;
  margin-left: auto;
}

.cmd-out {
  margin: 0;
  white-space: pre-wrap;
  word-break: break-all;
  color: #e2e8f0;
  font-size: 12px;
  line-height: 1.45;
  padding-left: 8px;
}

.cmd-inline-row {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 2px 0 8px;
}

.cmd-inline-input {
  flex: 1;
  background: transparent !important;
  border: none !important;
  color: #f8fafc !important;
  padding: 2px 0 !important;
  outline: none !important;
  font-size: 12.5px;
}

.cmd-inline-input::placeholder {
  color: #475569;
}

.note-pane {
  height: 100%;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.note-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 5px 8px;
  background: var(--bg-elevated);
  border: 1px solid var(--border);
  border-radius: 4px;
}

.note-title {
  font-weight: 600;
  font-size: 12.5px;
}

.note-textarea {
  flex: 1;
  width: 100%;
  resize: none;
  padding: 10px;
  font-size: 12.5px;
  line-height: 1.55;
}

@media (max-width: 900px) {
  .info-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>
