<template>
  <LoginView v-if="!user" @logged-in="onLoggedIn" />

  <div v-else class="gsl-frame" @click="closeMenus">
    <!-- Top Desktop MenuBar matching MainActivity.java -->
    <header class="menubar" @click.stop>
      <div class="menus">
        <!-- 目标 -->
        <div class="menu-root">
          <button
            type="button"
            class="menu-trigger"
            :class="{ open: openMenu === 'target' }"
            @click="toggleMenu('target')"
            @mouseenter="hoverMenu('target')"
          >
            <DesktopIcons name="target" :size="13" /> 目标
          </button>
          <div v-if="openMenu === 'target'" class="menu-dropdown">
            <button type="button" class="menu-item" @click="menuAction('addShell')">
              <DesktopIcons name="add" :size="13" /> 添加
            </button>
            <button type="button" class="menu-item" @click="menuAction('addDbShell')">
              <DesktopIcons name="database" :size="13" /> 添加数据库Shell
            </button>
            <div class="menu-sep"></div>
            <button type="button" class="menu-item" @click="menuAction('shareLinks')">
              <DesktopIcons name="copy" :size="13" /> 分享链接（支持多选）
            </button>
            <button type="button" class="menu-item" @click="menuAction('importLink')">
              <DesktopIcons name="import" :size="13" /> 导入链接
            </button>
            <div class="menu-sep"></div>
            <button type="button" class="menu-item" @click="menuAction('exportJson')">
              <DesktopIcons name="copy" :size="13" /> 导出 JSON 备份
            </button>
          </div>
        </div>

        <!-- 攻击 -->
        <div class="menu-root">
          <button
            type="button"
            class="menu-trigger"
            :class="{ open: openMenu === 'attack' }"
            @click="toggleMenu('attack')"
            @mouseenter="hoverMenu('attack')"
          >
            <DesktopIcons name="attack" :size="13" /> 攻击
          </button>
          <div v-if="openMenu === 'attack'" class="menu-dropdown">
            <button type="button" class="menu-item" @click="menuAction('generateShell')">
              <DesktopIcons name="generate" :size="13" /> 生成
            </button>
            <button type="button" class="menu-item" @click="menuAction('liveScan')">
              <DesktopIcons name="scan" :size="13" /> 存活扫描
            </button>
          </div>
        </div>

        <!-- 配置 -->
        <div class="menu-root">
          <button
            type="button"
            class="menu-trigger"
            :class="{ open: openMenu === 'config' }"
            @click="toggleMenu('config')"
            @mouseenter="hoverMenu('config')"
          >
            <DesktopIcons name="settings" :size="13" /> 配置
          </button>
          <div v-if="openMenu === 'config'" class="menu-dropdown">
            <button type="button" class="menu-item" @click="menuAction('c2Profile')">
              <DesktopIcons name="settings" :size="13" /> C2Profile 设置
            </button>
            <button type="button" class="menu-item" @click="menuAction('appSettings')">
              <DesktopIcons name="settings" :size="13" /> 应用设置与用户
            </button>
            <button type="button" class="menu-item" @click="menuAction('pluginManage')">
              <DesktopIcons name="plugin" :size="13" /> 插件管理
            </button>
            <div class="menu-sep"></div>
            <button type="button" class="menu-item" @click="menuAction('auditLog')">
              <DesktopIcons name="log" :size="13" /> 操作审计日志
            </button>
            <button type="button" class="menu-item" @click="menuAction('auditLog')">
              <DesktopIcons name="user" :size="13" /> 团队操作日志
            </button>
          </div>
        </div>

        <!-- 界面效果 -->
        <div class="menu-root">
          <button
            type="button"
            class="menu-trigger"
            :class="{ open: openMenu === 'uiEffect' }"
            @click="toggleMenu('uiEffect')"
            @mouseenter="hoverMenu('uiEffect')"
          >
            <DesktopIcons name="effects" :size="13" /> 界面效果
          </button>
          <div v-if="openMenu === 'uiEffect'" class="menu-dropdown">
            <button type="button" class="menu-item" @click="menuAction('uiEffect')">
              <DesktopIcons name="effects" :size="13" /> 界面效果…
            </button>
            <button type="button" class="menu-item" @click="menuAction('shortcuts')">
              <DesktopIcons name="info" :size="13" /> 快捷键与快捷方式 (?)
            </button>
          </div>
        </div>

        <!-- 页面切换 -->
        <button
          type="button"
          class="menu-trigger"
          title="登录页风格 / 自定义页面切换"
          @click="menuAction('pageSwitch')"
        >
          <DesktopIcons name="effects" :size="13" /> 页面切换
        </button>

        <!-- 插件 -->
        <div class="menu-root">
          <button
            type="button"
            class="menu-trigger"
            :class="{ open: openMenu === 'plugin' }"
            @click="toggleMenu('plugin')"
            @mouseenter="hoverMenu('plugin')"
          >
            <DesktopIcons name="plugin" :size="13" /> 插件
          </button>
          <div v-if="openMenu === 'plugin'" class="menu-dropdown">
            <button type="button" class="menu-item" @click="menuAction('tunnels')">
              <DesktopIcons name="netstat" :size="13" /> 代理与端口转发 (SOCKS5 / HTTP)
            </button>
            <button type="button" class="menu-item" @click="menuAction('auditLog')">
              <DesktopIcons name="scan" :size="13" /> 异步任务队列
              <span v-if="runningTaskCount > 0" class="badge accent">{{ runningTaskCount }}</span>
            </button>
            <div class="menu-sep"></div>
            <button type="button" class="menu-item" @click="menuAction('pluginManage')">
              <DesktopIcons name="plugin" :size="13" /> 全局插件管理 (PluginManage)
            </button>
          </div>
        </div>

        <!-- 数据源 -->
        <button type="button" class="menu-trigger" @click="menuAction('dataSource')">
          <DesktopIcons name="database" :size="13" /> 数据源
        </button>

        <!-- MCP 服务 -->
        <button
          type="button"
          class="menu-trigger"
          title="MCP 服务与工具管理 (Alt+M)"
          @click="menuAction('mcpManage')"
        >
          <DesktopIcons name="cmd" :size="13" /> MCP 服务
        </button>

        <!-- 反馈 -->
        <button
          type="button"
          class="menu-trigger"
          title="问题与建议反馈"
          @click="menuAction('feedback')"
        >
          <DesktopIcons name="note" :size="13" /> 反馈
        </button>

        <!-- Right indicator matching targetIndicatorLabel -->
        <button
          type="button"
          class="db-indicator-btn"
          :class="{ remote: dbStatus.type === 'postgresql' }"
          title="点击切换本地/团队数据源 (StartupModeDialog)"
          @click="menuAction('dataSource')"
        >
          {{ dbIndicatorText }}
        </button>
      </div>

      <div class="menubar-right">
        <button
          type="button"
          class="sm drawer-toggle-btn"
          :class="{
            active: rightDrawer.isOpen.value,
            attention: drawerActivity.awaitingConfirm
          }"
          title="打开 / 关闭右侧 AI作战面板 (Alt+I / Ctrl+Shift+A)"
          @click="rightDrawer.toggle()"
        >
          <span
            class="drawer-status-dot"
            :class="{
              running: drawerActivity.running,
              confirm: drawerActivity.awaitingConfirm
            }"
          />
          <span>AI作战</span>
        </button>
        <span class="badge mono">{{ user.username }} ({{ user.role }})</span>
        <button type="button" class="sm" @click="logout">退出登录</button>
      </div>
    </header>

    <!-- Multi-Tab Strip: Main Table + Open ShellManage Tabs -->
    <div class="workspace-tabs" role="tablist" aria-label="打开的窗口选项卡">
      <button
        type="button"
        role="tab"
        :aria-selected="activeTabKey === 'main'"
        class="ws-tab"
        :class="{ active: activeTabKey === 'main' }"
        @click="activeTabKey = 'main'"
      >
        <DesktopIcons name="target" :size="13" />
        <span>主界面</span>
        <span class="tab-cnt">({{ shells.length }})</span>
      </button>

      <div
        v-for="tab in openShellTabs"
        :key="tab.id"
        role="tab"
        :aria-selected="activeTabKey === tab.id"
        class="ws-tab"
        :class="{ active: activeTabKey === tab.id }"
        @click="activeTabKey = tab.id"
      >
        <span class="dot" :class="{ online: tab.online }"></span>
        <span class="truncate tab-title">{{ tab.remark || tab.url }}</span>
        <span class="tab-payload mono">[{{ shortPayload(tab.payload) }}]</span>
        <button
          type="button"
          class="tab-close"
          title="关闭选项卡"
          aria-label="关闭选项卡"
          @click.stop="closeShellTab(tab.id)"
        >×</button>
      </div>
    </div>

    <!-- Main Center Stage + Generic Right Drawer Host -->
    <div class="stage-shell">
      <main class="desktop-stage">
        <MainDesktopTab
          v-show="activeTabKey === 'main'"
          :shells="shells"
          :groups="groups"
          :selected-group="selectedGroup"
          :selected-ids="selectedIds"
          :logs="logs"
          :aurora-enabled="uiEffects.auroraEnabled"
          @update:selected-group="(g) => { selectedGroup = g; loadShells(); }"
          @update:selected-ids="(ids) => { selectedIds = ids; }"
          @open-shell="openShellTab"
          @edit-shell="openEditShell"
          @delete-shells="deleteShells"
          @share-links="openShareLinks"
          @refresh="loadAll"
          @add-group="addGroup"
          @rename-group="renameGroup"
          @delete-group="deleteGroup"
          @clear-logs="logs = []"
          @log="pushLog"
          @filter-info="(i) => { filterStatus = i; }"
          @quick-action="onQuickAction"
        />

        <ShellWorkspace
          v-for="tab in openShellTabs"
          :key="tab.id"
          v-show="activeTabKey === tab.id"
          :shell="tab"
          :encodings="capabilities.encodings"
          @refresh="loadShells"
          @edit="openEditShell"
          @delete="(id) => deleteShells([id])"
          @log="pushLog"
        />
      </main>

      <RightDrawerHost />
    </div>

    <!-- Bottom Status Bar matching MainActivity.statusAuroraPanel -->
    <footer class="statusbar aurora-status" :class="{ 'aurora-on': uiEffects.auroraEnabled }">
      <span class="mono">
        Shell 总数: {{ shells.length }} | 当前过滤: {{ filterStatus.kindLabel }} | 表格行数: {{ filterStatus.visibleCount }} | 数据库: {{ dbStatus.type || 'sqlite' }}
      </span>
      <span class="mono status-right">
        WS: {{ wsConnected ? '实时同步已连接' : '重连中' }}
        <template v-if="runningTaskCount > 0"> | 后台任务: {{ runningTaskCount }}</template>
      </span>
    </footer>

    <!-- Native Desktop-Equivalent Dialogs -->
    <ShellFormDialog ref="shellDialogRef" :capabilities="capabilities" :groups="groups" @saved="onShellSaved" />
    <ShareImportDialog ref="shareImportRef" @imported="onImported" @log="pushLog" />
    <LiveScanDialog
      ref="liveScanRef"
      :shells="shells"
      :selected-group="selectedGroup"
      :selected-ids="selectedIds"
      @done="loadShells"
      @log="pushLog"
    />
    <UiEffectsDialog ref="uiEffectsRef" @apply="applyUiEffects" />

    <!-- Modal Wrapper for WebShell Generator / Tunnels / C2Profile / Settings / Audit / PluginManage / DataSource -->
    <dialog
      ref="featureModalRef"
      :class="{
        'dialog-wide': featureModal === 'gen' || featureModal === 'tunnels' || featureModal === 'pageSwitch',
        'dialog-xl': featureModal === 'audit' || featureModal === 'settings' || featureModal === 'c2Profile' || featureModal === 'plugins' || featureModal === 'mcp'
      }"
      @close="featureModal = null"
    >
      <div class="dialog-head">
        <h2>
          <DesktopIcons :name="featureModalIcon" :size="15" />
          {{ featureModalTitle }}
        </h2>
        <button type="button" class="sm" @click="closeFeatureModal">关闭</button>
      </div>
      <div class="dialog-body">
        <WebShellGenView v-if="featureModal === 'gen'" :capabilities="capabilities" />
        <TunnelsView v-else-if="featureModal === 'tunnels'" :shells="shells" />
        <AuditTasksView v-else-if="featureModal === 'audit'" :live-tasks="liveTasks" />
        <C2ProfileManageView v-else-if="featureModal === 'c2Profile'" />
        <SettingsView v-else-if="featureModal === 'settings'" :current-user="user" />
        <PluginManageView
          v-else-if="featureModal === 'plugins'"
          :web-plugins="pluginCatalog.webPlugins"
          :shells="shells"
          :is-admin="user?.role === 'admin'"
          @shells-changed="loadAll"
        />
        <McpManageView
          v-else-if="featureModal === 'mcp'"
          :shells="shells"
          :is-admin="user?.role === 'admin'"
          @shells-changed="loadAll"
        />
        <PageSwitchDialog v-else-if="featureModal === 'pageSwitch'" :is-admin="user?.role === 'admin'" />

        <div v-else-if="featureModal === 'dataSource'" style="display:flex;flex-direction:column;gap:10px;">
          <div class="ds-grid">
            <div class="ds-kv"><span class="k">当前数据库</span><span class="v mono">{{ dbStatus.type || '-' }}</span></div>
            <div class="ds-kv"><span class="k">连接池名称</span><span class="v mono">{{ dbStatus.poolName || '-' }}</span></div>
            <div class="ds-kv"><span class="k">连接状态</span><span class="v mono">活跃 {{ dbStatus.activeConnections ?? 0 }} / 空闲 {{ dbStatus.idleConnections ?? 0 }} / 总计 {{ dbStatus.totalConnections ?? 0 }}</span></div>
          </div>
          <div class="field">
            <label>当前 JDBC URL</label>
            <input type="text" readonly class="mono" :value="String(dbStatus.url || '')" />
          </div>

          <div v-if="dsMsg" class="badge ok" style="align-self:flex-start;">{{ dsMsg }}</div>
          <div v-if="dsErr" class="error-banner">{{ dsErr }}</div>

          <div class="ds-switch-box">
            <div class="ds-switch-head">在线切换数据源 (StartupModeDialog)</div>
            <div class="ds-mode-tabs">
              <label class="ds-radio">
                <input v-model="dsForm.type" type="radio" value="sqlite" :disabled="!isAdminUser" />
                本地 SQLite (localdb)
              </label>
              <label class="ds-radio">
                <input v-model="dsForm.type" type="radio" value="postgresql" :disabled="!isAdminUser" />
                远程 PostgreSQL 团队库
              </label>
            </div>

            <div v-if="dsForm.type === 'sqlite'" class="ds-form-grid">
              <div class="field" style="grid-column:span 2;">
                <label>SQLite 数据库文件路径（留空使用默认 data.db）</label>
                <input v-model="dsForm.dbPath" type="text" class="mono" :disabled="!isAdminUser" :placeholder="dsDefaultPath || 'data.db'" />
              </div>
            </div>

            <div v-else class="ds-form-grid">
              <div class="field">
                <label>PostgreSQL 主机</label>
                <input v-model="dsForm.host" type="text" class="mono" :disabled="!isAdminUser" placeholder="127.0.0.1" />
              </div>
              <div class="field">
                <label>端口</label>
                <input v-model.number="dsForm.port" type="number" min="1" max="65535" class="mono" :disabled="!isAdminUser" />
              </div>
              <div class="field">
                <label>数据库名</label>
                <input v-model="dsForm.dbName" type="text" class="mono" :disabled="!isAdminUser" placeholder="gsl5" />
              </div>
              <div class="field">
                <label>用户名</label>
                <input v-model="dsForm.username" type="text" class="mono" :disabled="!isAdminUser" placeholder="postgres" />
              </div>
              <div class="field">
                <label>密码</label>
                <input v-model="dsForm.password" type="password" class="mono" :disabled="!isAdminUser" />
              </div>
              <div class="field">
                <label>团队操作员标识 (可选)</label>
                <input v-model="dsForm.operatorName" type="text" :disabled="!isAdminUser" :placeholder="user?.username || 'admin'" />
              </div>
            </div>

            <div class="ds-actions">
              <button type="button" class="sm" :disabled="dsTesting || dsSwitching || !isAdminUser" @click="testDataSource">
                {{ dsTesting ? '测试中...' : '测试连接' }}
              </button>
              <button type="button" class="sm primary" :disabled="dsTesting || dsSwitching || !isAdminUser" @click="switchDataSource">
                {{ dsSwitching ? '切换中...' : '切换数据源并重载' }}
              </button>
              <span v-if="!isAdminUser" style="font-size:12px;color:var(--text-muted);">仅管理员可切换数据源</span>
            </div>
          </div>
        </div>

        <div v-else-if="featureModal === 'shortcuts'" class="sc-grid">
          <section v-for="grp in SHORTCUT_GROUPS" :key="grp.title" class="sc-card">
            <h3>{{ grp.title }}</h3>
            <div class="sc-list">
              <div v-for="it in grp.items" :key="it.keys + it.desc" class="sc-row">
                <kbd class="sc-kbd mono">{{ it.keys }}</kbd>
                <span>{{ it.desc }}</span>
              </div>
            </div>
          </section>
        </div>
      </div>
    </dialog>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, reactive, ref, watch } from 'vue';
import { apiRequest, buildWsUrl, setUnauthorizedHandler } from './api/client';
import RightDrawerHost from './drawer/RightDrawerHost.vue';
import { registerDefaultDrawerPanels } from './drawer/registerDefaultPanels';
import { useRightDrawer } from './drawer/useRightDrawer';
import { drawerActivity, syncAppWorkspaceState } from './drawer/workspaceActionBus';
import AuditTasksView from './components/AuditTasksView.vue';
import C2ProfileManageView from './components/C2ProfileManageView.vue';
import DesktopIcons from './components/DesktopIcons.vue';
import LiveScanDialog from './components/LiveScanDialog.vue';
import LoginView from './components/LoginView.vue';
import MainDesktopTab from './components/MainDesktopTab.vue';
import McpManageView from './components/McpManageView.vue';
import PageSwitchDialog from './components/PageSwitchDialog.vue';
import PluginManageView from './components/PluginManageView.vue';
import SettingsView from './components/SettingsView.vue';
import ShareImportDialog from './components/ShareImportDialog.vue';
import ShellFormDialog from './components/ShellFormDialog.vue';
import ShellWorkspace from './components/ShellWorkspace.vue';
import TunnelsView from './components/TunnelsView.vue';
import UiEffectsDialog from './components/UiEffectsDialog.vue';
import WebShellGenView from './components/WebShellGenView.vue';
import { hasOpenModal, isEditableTarget, SHORTCUT_GROUPS } from './utils/shortcuts';
import {
  DEFAULT_UI_EFFECTS,
  type AsyncTask,
  type Capabilities,
  type OperationLogEntry,
  type ShellDetail,
  type ShellSummary,
  type UiEffectsConfig,
  type UserInfo,
  type WebPluginMeta
} from './types';

type FeatureModalKind = 'gen' | 'tunnels' | 'audit' | 'c2Profile' | 'settings' | 'plugins' | 'mcp' | 'pageSwitch' | 'dataSource' | 'shortcuts' | null;

const user = ref<UserInfo | null>(null);
registerDefaultDrawerPanels();
const rightDrawer = useRightDrawer();
const shells = ref<ShellSummary[]>([]);
const groups = ref<string[]>(['/']);
const selectedGroup = ref('/');
const selectedIds = ref<string[]>([]);
const openShellIds = ref<string[]>([]);
const activeTabKey = ref<'main' | string>('main');
const liveTasks = ref<AsyncTask[]>([]);
const logs = ref<OperationLogEntry[]>([]);
const wsConnected = ref(false);
const dbStatus = ref<Record<string, unknown>>({});
const dsDefaultPath = ref('');
const dsOperatorName = ref('');
const dsTesting = ref(false);
const dsSwitching = ref(false);
const dsMsg = ref('');
const dsErr = ref('');
const dsForm = reactive({
  type: 'sqlite' as 'sqlite' | 'postgresql',
  dbPath: '',
  host: '127.0.0.1',
  port: 5432,
  dbName: 'gsl5',
  username: 'postgres',
  password: '',
  operatorName: ''
});
const isAdminUser = computed(() => user.value?.role === 'admin');
const filterStatus = ref({ kindLabel: 'HTTP(S)', visibleCount: 0 });
const openMenu = ref<string | null>(null);
const featureModal = ref<FeatureModalKind>(null);
const featureModalRef = ref<HTMLDialogElement | null>(null);
const pluginCatalog = reactive<{ webPlugins: WebPluginMeta[] }>({ webPlugins: [] });

const capabilities = ref<Capabilities>({
  payloads: ['JavaDynamicPayload', 'CSharpDynamicPayload', 'PhpDynamicPayload'],
  cryptions: {
    JavaDynamicPayload: ['JAVA_AES_BASE64'],
    CSharpDynamicPayload: ['CSHARP_AES_BASE64'],
    PhpDynamicPayload: ['PHP_XOR_BASE64']
  },
  c2ProfilesByPayload: {},
  c2Profiles: [],
  proxies: ['NO_PROXY', 'HTTP', 'SOCKS', 'GLOBAL_PROXY'],
  encodings: ['Auto', 'UTF-8', 'GBK', 'GB2312', 'BIG5', 'GB18030', 'ISO-8859-1'],
  processors: ['none'],
  jspEscapeMethods: [],
  defaultHeaders: ''
});

const shellDialogRef = ref<InstanceType<typeof ShellFormDialog> | null>(null);
const shareImportRef = ref<InstanceType<typeof ShareImportDialog> | null>(null);
const liveScanRef = ref<InstanceType<typeof LiveScanDialog> | null>(null);
const uiEffectsRef = ref<InstanceType<typeof UiEffectsDialog> | null>(null);

const uiEffects = reactive<UiEffectsConfig>(loadSavedUiEffects());

let logSeq = 1;
let ws: WebSocket | null = null;
let wsTimer: number | null = null;

function loadSavedUiEffects(): UiEffectsConfig {
  try {
    const raw = localStorage.getItem('gsl5_ui_effects');
    if (raw) {
      return { ...DEFAULT_UI_EFFECTS, ...JSON.parse(raw) };
    }
  } catch {
    // fallback
  }
  const savedScheme = localStorage.getItem('gsl5_color_scheme');
  if (savedScheme === 'dark' || savedScheme === 'light') {
    return { ...DEFAULT_UI_EFFECTS, colorScheme: savedScheme };
  }
  return { ...DEFAULT_UI_EFFECTS };
}

function applyUiEffects(cfg: UiEffectsConfig) {
  Object.assign(uiEffects, cfg);
  try {
    localStorage.setItem('gsl5_ui_effects', JSON.stringify(cfg));
    if (cfg.colorScheme === 'auto') {
      localStorage.removeItem('gsl5_color_scheme');
    } else {
      localStorage.setItem('gsl5_color_scheme', cfg.colorScheme);
    }
  } catch {
    // ignore storage errors
  }

  const root = document.documentElement;
  const meta = document.querySelector('meta[name="color-scheme"]');
  if (cfg.colorScheme === 'auto') {
    delete root.dataset.theme;
    if (meta) meta.setAttribute('content', 'light dark');
  } else {
    root.dataset.theme = cfg.colorScheme;
    if (meta) meta.setAttribute('content', cfg.colorScheme);
  }

  root.style.setProperty('--ui-font-size', `${cfg.fontSize}px`);
  root.style.setProperty('--table-row-h', `${cfg.rowHeight}px`);
  root.style.setProperty('--gsl-accent', cfg.accent);
  root.style.setProperty('--gsl-sel-bg', cfg.selectionBg);
  root.style.setProperty('--gsl-status-bg', cfg.statusBg);
  root.style.setProperty('--gsl-status-fg', cfg.statusFg);
  root.style.setProperty('--gsl-log-bg', cfg.logBg);
  root.style.setProperty('--gsl-log-fg', cfg.logFg);
  if (cfg.colorScheme === 'light') {
    root.style.setProperty('--gsl-table-bg', cfg.tableBg);
    root.style.setProperty('--gsl-table-alt', cfg.tableAlt);
    root.style.setProperty('--gsl-table-grid', cfg.tableGrid);
  } else {
    root.style.removeProperty('--gsl-table-bg');
    root.style.removeProperty('--gsl-table-alt');
    root.style.removeProperty('--gsl-table-grid');
  }
}

const openShellTabs = computed(() =>
  openShellIds.value
    .map((id) => shells.value.find((s) => s.id === id))
    .filter((s): s is ShellSummary => Boolean(s))
);

const runningTaskCount = computed(
  () => liveTasks.value.filter((t) => t.status === 'RUNNING' || t.status === 'PENDING').length
);

const dbIndicatorText = computed(() => {
  const t = String(dbStatus.value.type || 'sqlite');
  if (t === 'postgresql') {
    const op = dsOperatorName.value || user.value?.username || '';
    const hostPort = String(dbStatus.value.url || 'postgresql').replace(/^jdbc:postgresql:\/\//, '');
    return op ? `${hostPort} 团队模式 | 操作员: ${op}` : `${hostPort} 团队模式`;
  }
  return 'localdb';
});

const featureModalTitle = computed(() => {
  switch (featureModal.value) {
    case 'gen': return '生成 WebShell (GenerateShellLoder)';
    case 'tunnels': return '代理隧道与端口转发';
    case 'audit': return '操作审计日志与异步任务';
    case 'c2Profile': return 'C2Profile Manage';
    case 'settings': return '应用设置 (AppSetting) 与用户管理';
    case 'plugins': return '插件管理 (PluginManage)';
    case 'mcp': return 'MCP 服务与工具管理 (McpService)';
    case 'pageSwitch': return '页面切换（登录页风格 / 自定义登录页）';
    case 'dataSource': return '数据源与连接池状态';
    case 'shortcuts': return '快捷键与快捷方式速查';
    default: return '';
  }
});

const featureModalIcon = computed(() => {
  switch (featureModal.value) {
    case 'gen': return 'generate';
    case 'tunnels': return 'netstat';
    case 'audit': return 'log';
    case 'c2Profile': return 'settings';
    case 'settings': return 'settings';
    case 'plugins': return 'plugin';
    case 'mcp': return 'cmd';
    case 'pageSwitch': return 'effects';
    case 'dataSource': return 'database';
    default: return 'info';
  }
});

function shortPayload(p: string): string {
  return (p || '').replace('DynamicPayload', '');
}

function nowTimeStr(): string {
  const d = new Date();
  return [d.getHours(), d.getMinutes(), d.getSeconds()]
    .map((v) => String(v).padStart(2, '0'))
    .join(':');
}

function pushLog(
  source: string,
  action: string,
  detail: string,
  level: OperationLogEntry['level'] = 'info'
) {
  logs.value.push({
    id: logSeq++,
    time: nowTimeStr(),
    source,
    action,
    detail,
    level
  });
  if (logs.value.length > 500) {
    logs.value.splice(0, logs.value.length - 500);
  }
}

setUnauthorizedHandler(() => {
  user.value = null;
  disconnectWs();
});

function onExternalThemeChange(ev: Event) {
  const choice = (ev as CustomEvent<'system' | 'light' | 'dark'>).detail;
  if (!choice) return;
  applyUiEffects({ ...uiEffects, colorScheme: choice === 'system' ? 'auto' : choice });
}

onMounted(async () => {
  applyUiEffects(uiEffects);
  window.addEventListener('gsl5:theme-change', onExternalThemeChange);
  window.addEventListener('keydown', onGlobalShortcut);
  try {
    const me = await apiRequest<UserInfo>('/api/auth/me');
    await onLoggedIn(me);
  } catch {
    user.value = null;
  }
});

onUnmounted(() => {
  window.removeEventListener('gsl5:theme-change', onExternalThemeChange);
  window.removeEventListener('keydown', onGlobalShortcut);
  disconnectWs();
});

watch(
  [activeTabKey, shells],
  () => {
    syncAppWorkspaceState(activeTabKey.value, shells.value);
  },
  { immediate: true, deep: false }
);

function onGlobalShortcut(e: KeyboardEvent) {
  if (!user.value) return;
  const keyLow = e.key.toLowerCase();
  // Drawer toggle shortcut (Alt+I or Ctrl+Shift+A) works globally without stealing plain keys in Terminal/Monaco
  if (
    !hasOpenModal() &&
    ((e.altKey && !e.ctrlKey && !e.metaKey && !e.shiftKey && keyLow === 'i') ||
      (e.ctrlKey && e.shiftKey && !e.altKey && !e.metaKey && keyLow === 'a'))
  ) {
    e.preventDefault();
    rightDrawer.toggle();
    return;
  }
  if (e.key === 'Escape' && openMenu.value) {
    closeMenus();
    return;
  }
  if (isEditableTarget(e.target)) return;

  if (e.key === '?' && !e.ctrlKey && !e.altKey && !e.metaKey) {
    if (featureModal.value === 'shortcuts') {
      closeFeatureModal();
    } else if (!hasOpenModal()) {
      openFeatureModal('shortcuts');
    }
    return;
  }

  if (hasOpenModal() || !e.altKey || e.ctrlKey || e.metaKey) return;
  const k = e.key.toLowerCase();
  if (k === 'n') {
    e.preventDefault();
    menuAction('addShell');
  } else if (k === 'd') {
    e.preventDefault();
    menuAction('addDbShell');
  } else if (k === 'g') {
    e.preventDefault();
    menuAction('generateShell');
  } else if (k === 'm') {
    e.preventDefault();
    menuAction('mcpManage');
  } else if (k === 'w' && activeTabKey.value !== 'main') {
    e.preventDefault();
    closeShellTab(activeTabKey.value);
  } else if (k >= '1' && k <= '9') {
    e.preventDefault();
    const idx = Number(k);
    if (idx === 1) {
      activeTabKey.value = 'main';
    } else {
      const targetTab = openShellTabs.value[idx - 2];
      if (targetTab) activeTabKey.value = targetTab.id;
    }
  }
}

function onQuickAction(act: string) {
  if (act === 'batchTest') {
    menuAction('liveScan');
    return;
  }
  menuAction(act);
}

async function onLoggedIn(u: UserInfo) {
  document.title = '综合业务管理系统';
  user.value = u;
  pushLog('系统', '登录成功', `当前操作员: ${u.username} (${u.role})`, 'ok');
  await loadAll();
  connectEventsWs();
}

async function logout() {
  try {
    await apiRequest('/api/auth/logout', { method: 'POST' });
  } finally {
    disconnectWs();
    user.value = null;
  }
}

async function loadAll() {
  const [caps, grps, shs, settings, ds] = await Promise.all([
    apiRequest<Capabilities>('/api/meta/capabilities'),
    apiRequest<string[]>('/api/groups'),
    apiRequest<ShellSummary[]>(`/api/shells?groupId=${encodeURIComponent(selectedGroup.value)}`),
    apiRequest<{ database: Record<string, unknown> }>('/api/settings').catch(() => ({ database: {} })),
    apiRequest<{ operatorName?: string; pool?: Record<string, unknown> }>('/api/datasource').catch(() => null)
  ]);
  capabilities.value = caps;
  groups.value = grps;
  shells.value = shs;
  dbStatus.value = ds?.pool || settings.database || {};
  if (ds?.operatorName) dsOperatorName.value = ds.operatorName;
}

async function loadShells() {
  shells.value = await apiRequest<ShellSummary[]>(
    `/api/shells?groupId=${encodeURIComponent(selectedGroup.value)}`
  );
}

function openShellTab(id: string, useCache: boolean) {
  if (!openShellIds.value.includes(id)) {
    openShellIds.value.push(id);
  }
  activeTabKey.value = id;
  const s = shells.value.find((item) => item.id === id);
  pushLog('主界面', useCache ? '进入缓存交互' : '打开交互窗口', s ? s.url : id, 'info');
}

function closeShellTab(id: string) {
  openShellIds.value = openShellIds.value.filter((x) => x !== id);
  if (activeTabKey.value === id) {
    activeTabKey.value = openShellIds.value[openShellIds.value.length - 1] || 'main';
  }
}

function toggleMenu(name: string) {
  openMenu.value = openMenu.value === name ? null : name;
}

function hoverMenu(name: string) {
  if (openMenu.value && openMenu.value !== name) {
    openMenu.value = name;
  }
}

function closeMenus() {
  openMenu.value = null;
}

async function menuAction(act: string) {
  openMenu.value = null;
  if (act === 'addShell') {
    shellDialogRef.value?.open(undefined, { defaultGroup: selectedGroup.value });
  } else if (act === 'addDbShell') {
    shellDialogRef.value?.open(undefined, { dbPreset: true, defaultGroup: selectedGroup.value });
  } else if (act === 'shareLinks') {
    const ids = selectedIds.value.length > 0 ? selectedIds.value : shells.value.map((s) => s.id);
    if (ids.length === 0) {
      pushLog('主界面', '分享链接', '暂无可导出的 Shell', 'warn');
      return;
    }
    shareImportRef.value?.openExport(ids);
  } else if (act === 'importLink') {
    shareImportRef.value?.openImport();
  } else if (act === 'exportJson') {
    await exportJsonBackup();
  } else if (act === 'generateShell') {
    openFeatureModal('gen');
  } else if (act === 'liveScan') {
    liveScanRef.value?.open();
  } else if (act === 'c2Profile') {
    openFeatureModal('c2Profile');
  } else if (act === 'appSettings') {
    openFeatureModal('settings');
  } else if (act === 'pluginManage') {
    try {
      const cat = await apiRequest<{ webPlugins: WebPluginMeta[] }>('/api/plugins/catalog');
      pluginCatalog.webPlugins = cat.webPlugins || [];
    } catch {
      pluginCatalog.webPlugins = [];
    }
    openFeatureModal('plugins');
  } else if (act === 'mcpManage') {
    openFeatureModal('mcp');
  } else if (act === 'pageSwitch') {
    openFeatureModal('pageSwitch');
  } else if (act === 'auditLog') {
    openFeatureModal('audit');
  } else if (act === 'tunnels') {
    openFeatureModal('tunnels');
  } else if (act === 'dataSource') {
    dsMsg.value = '';
    dsErr.value = '';
    try {
      const ds = await apiRequest<{
        type: string;
        defaultSqlitePath?: string;
        operatorName?: string;
        pool?: Record<string, unknown>;
      }>('/api/datasource');
      dbStatus.value = ds.pool || {};
      dsDefaultPath.value = ds.defaultSqlitePath || '';
      dsOperatorName.value = ds.operatorName || '';
      dsForm.type = ds.type === 'postgresql' ? 'postgresql' : 'sqlite';
      dsForm.dbPath = dsDefaultPath.value;
      dsForm.operatorName = dsOperatorName.value || user.value?.username || '';
    } catch {
      try {
        const settings = await apiRequest<{ database: Record<string, unknown> }>('/api/settings');
        dbStatus.value = settings.database || {};
      } catch {
        // ignore
      }
    }
    openFeatureModal('dataSource');
  } else if (act === 'uiEffect') {
    uiEffectsRef.value?.open(uiEffects);
  } else if (act === 'shortcuts') {
    openFeatureModal('shortcuts');
  } else if (act === 'feedback') {
    window.open('https://wj.qq.com/s2/29012000/zhl1/', '_blank', 'noopener,noreferrer');
  }
}

function openFeatureModal(kind: FeatureModalKind) {
  featureModal.value = kind;
  featureModalRef.value?.showModal();
}

function closeFeatureModal() {
  featureModalRef.value?.close();
  featureModal.value = null;
}

async function testDataSource() {
  dsErr.value = '';
  dsMsg.value = '';
  dsTesting.value = true;
  try {
    const res = await apiRequest<{ message?: string; elapsedMs?: number }>('/api/datasource/test', {
      method: 'POST',
      body: JSON.stringify(dsForm)
    });
    dsMsg.value = `${res.message || '连接成功'} (${res.elapsedMs ?? 0} ms)`;
  } catch (e) {
    dsErr.value = (e as Error).message;
  } finally {
    dsTesting.value = false;
  }
}

async function switchDataSource() {
  dsErr.value = '';
  dsMsg.value = '';
  dsSwitching.value = true;
  try {
    const ds = await apiRequest<{
      type: string;
      operatorName?: string;
      pool?: Record<string, unknown>;
    }>('/api/datasource/switch', {
      method: 'POST',
      body: JSON.stringify(dsForm)
    });
    dbStatus.value = ds.pool || {};
    dsOperatorName.value = ds.operatorName || '';
    openShellIds.value = [];
    activeTabKey.value = 'main';
    await loadAll();
    pushLog('系统', '切换数据源', `${ds.type}: ${String(dbStatus.value.url || '')}`, 'ok');
    dsMsg.value = `已切换为 ${ds.type === 'postgresql' ? 'PostgreSQL 团队库' : '本地 SQLite'} 并刷新列表`;
  } catch (e) {
    dsErr.value = (e as Error).message;
  } finally {
    dsSwitching.value = false;
  }
}

async function openEditShell(id: string) {
  const detail = await apiRequest<ShellDetail>(`/api/shells/${encodeURIComponent(id)}`);
  shellDialogRef.value?.open(detail);
}

async function deleteShells(ids: string[]) {
  if (ids.length === 0) return;
  if (!window.confirm(`确认移除选中的 ${ids.length} 条 Shell 记录吗？`)) return;
  for (const id of ids) {
    await apiRequest(`/api/shells/${encodeURIComponent(id)}`, { method: 'DELETE' });
    openShellIds.value = openShellIds.value.filter((x) => x !== id);
    if (activeTabKey.value === id) activeTabKey.value = 'main';
  }
  selectedIds.value = [];
  pushLog('主界面', '移除 Shell', `共移除 ${ids.length} 条`, 'warn');
  await loadShells();
}

function openShareLinks(ids: string[]) {
  shareImportRef.value?.openExport(ids);
}

async function onShellSaved(saved: ShellDetail) {
  pushLog('主界面', '保存 Shell', saved.url || saved.id || '', 'ok');
  await loadAll();
}

async function onImported() {
  await loadAll();
}

async function exportJsonBackup() {
  try {
    const list = await apiRequest<unknown[]>('/api/shells/export');
    const blob = new Blob([JSON.stringify(list, null, 2)], { type: 'application/json' });
    const a = document.createElement('a');
    a.href = URL.createObjectURL(blob);
    a.download = `gsl5-shells-${new Date().toISOString().slice(0, 10)}.json`;
    a.click();
    URL.revokeObjectURL(a.href);
    pushLog('主界面', '导出 JSON 备份', `导出 ${list.length} 条记录`, 'ok');
  } catch (e) {
    pushLog('主界面', '导出 JSON 备份', (e as Error).message, 'err');
  }
}

async function addGroup(name: string) {
  await apiRequest('/api/groups', { method: 'POST', body: JSON.stringify({ groupId: name }) });
  pushLog('主界面', '新增分组', name, 'ok');
  await loadAll();
}

async function renameGroup(oldName: string, newName: string) {
  await apiRequest('/api/groups/rename', {
    method: 'PUT',
    body: JSON.stringify({ groupId: oldName, newGroupId: newName })
  });
  selectedGroup.value = newName.startsWith('/') ? newName : `/${newName}`;
  pushLog('主界面', '重命名分组', `${oldName} -> ${newName}`, 'ok');
  await loadAll();
}

async function deleteGroup(name: string) {
  await apiRequest(`/api/groups?groupId=${encodeURIComponent(name)}`, { method: 'DELETE' });
  selectedGroup.value = '/';
  pushLog('主界面', '删除分组', name, 'warn');
  await loadAll();
}

function connectEventsWs() {
  disconnectWs();
  ws = new WebSocket(buildWsUrl('/ws/events'));
  ws.onopen = () => { wsConnected.value = true; };
  ws.onclose = () => {
    wsConnected.value = false;
    if (user.value) {
      wsTimer = window.setTimeout(connectEventsWs, 4000);
    }
  };
  ws.onmessage = (ev) => {
    try {
      const msg = JSON.parse(String(ev.data)) as { type?: string; task?: AsyncTask };
      window.dispatchEvent(new CustomEvent('gsl5:ws-event', { detail: msg }));
      if (msg.task) {
        const idx = liveTasks.value.findIndex((t) => t.id === msg.task!.id);
        if (idx >= 0) liveTasks.value[idx] = msg.task;
        else liveTasks.value.unshift(msg.task);

        if (msg.type === 'task_done' || msg.task.status === 'COMPLETED' || msg.task.status === 'FAILED') {
          pushLog(
            '后台任务',
            msg.task.title,
            msg.task.error || msg.task.message || msg.task.status,
            msg.task.status === 'COMPLETED' ? 'ok' : 'err'
          );
          if (msg.task.type === 'batch_test') {
            loadShells();
          }
        }
      }
    } catch {
      // ignore non-task event
    }
  };
}

function disconnectWs() {
  if (wsTimer !== null) {
    clearTimeout(wsTimer);
    wsTimer = null;
  }
  if (ws) {
    ws.onclose = null;
    ws.close();
    ws = null;
  }
  wsConnected.value = false;
}
</script>

<style scoped>
.gsl-frame {
  height: 100%;
  display: flex;
  flex-direction: column;
  overflow: hidden;
  background: var(--bg-canvas);
}

/* Desktop MenuBar matching MainActivity.menuBar */
.menubar {
  height: 30px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 0 8px;
  background: var(--bg-elevated);
  border-bottom: 1px solid var(--border);
  flex-shrink: 0;
  user-select: none;
  z-index: 30;
}

.menus {
  display: flex;
  align-items: center;
  gap: 2px;
}

.menu-root {
  position: relative;
}

.menu-trigger {
  border: 1px solid transparent;
  background: transparent;
  padding: 3px 9px;
  font-size: 12.5px;
  border-radius: 4px;
  font-weight: 500;
}

.menu-trigger:hover,
.menu-trigger.open {
  background: var(--bg-hover);
  border-color: var(--border);
}

.menu-dropdown {
  position: absolute;
  top: 100%;
  left: 0;
  margin-top: 2px;
  width: max-content;
  min-width: 215px;
  background: var(--bg-panel);
  border: 1px solid var(--border-strong);
  border-radius: 6px;
  box-shadow: 0 10px 28px rgba(15, 23, 42, 0.18);
  padding: 4px;
  z-index: 100;
  display: flex;
  flex-direction: column;
}

.menu-item {
  width: 100%;
  justify-content: flex-start;
  text-align: left;
  white-space: nowrap;
  border: none;
  background: transparent;
  padding: 5px 10px;
  border-radius: 4px;
  font-size: 12.5px;
  font-weight: 400;
  gap: 8px;
}

.menu-item:hover {
  background: var(--gsl-sel-bg);
  color: var(--gsl-sel-fg);
}

.menu-sep {
  height: 1px;
  background: var(--border);
  margin: 3px 6px;
}

.db-indicator-btn {
  margin-left: 10px;
  font-size: 12px;
  font-weight: 700;
  color: var(--text-muted);
  padding: 2px 8px;
  border: 1px solid transparent;
  border-radius: 3px;
  background: transparent;
  cursor: pointer;
}

.db-indicator-btn:hover {
  background: var(--bg-hover);
  border-color: var(--border);
}

.db-indicator-btn.remote {
  color: var(--danger);
}

.ds-switch-box {
  border: 1px solid var(--border);
  border-radius: 5px;
  padding: 10px 12px;
  background: var(--bg-surface);
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.ds-switch-head {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--text);
}

.ds-mode-tabs {
  display: flex;
  gap: 16px;
  flex-wrap: wrap;
}

.ds-radio {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12.5px;
  cursor: pointer;
}

.ds-form-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px 12px;
}

.ds-actions {
  display: flex;
  gap: 8px;
  align-items: center;
  margin-top: 2px;
}

.sc-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}

.sc-card {
  border: 1px solid var(--border);
  border-radius: 6px;
  padding: 10px 12px;
  background: var(--bg-surface);
}

.sc-card h3 {
  margin: 0 0 8px;
  font-size: 13px;
  font-weight: 700;
  color: var(--accent);
}

.sc-list {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.sc-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  font-size: 12px;
}

.sc-kbd {
  padding: 2px 6px;
  border: 1px solid var(--border-strong);
  border-radius: 4px;
  background: var(--bg-panel);
  font-size: 11px;
  white-space: nowrap;
}

.menubar-right {
  display: flex;
  align-items: center;
  gap: 6px;
}

/* Open Workspace Tabs Strip */
.workspace-tabs {
  display: flex;
  align-items: flex-end;
  gap: 2px;
  padding: 4px 8px 0;
  background: var(--bg-elevated);
  border-bottom: 1px solid var(--border);
  overflow-x: auto;
  flex-shrink: 0;
}

.ws-tab {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 10px;
  border: 1px solid var(--border);
  border-bottom: none;
  border-radius: 5px 5px 0 0;
  background: var(--bg-canvas);
  color: var(--text-muted);
  font-size: 12px;
  cursor: pointer;
  max-width: 240px;
  user-select: none;
}

.ws-tab:hover {
  background: var(--bg-hover);
  color: var(--text);
}

.ws-tab.active {
  background: var(--bg-panel);
  color: var(--text);
  font-weight: 600;
  border-color: var(--border-strong);
  position: relative;
}

.ws-tab.active::after {
  content: '';
  position: absolute;
  left: 0;
  right: 0;
  bottom: -1px;
  height: 2px;
  background: var(--bg-panel);
}

.tab-cnt {
  font-size: 11px;
  color: var(--text-muted);
}

.tab-title {
  max-width: 135px;
}

.tab-payload {
  font-size: 10.5px;
  color: var(--text-muted);
}

.tab-close {
  border: none;
  background: transparent;
  padding: 0 3px;
  margin-left: 2px;
  border-radius: 3px;
  font-size: 13px;
  line-height: 14px;
  color: var(--text-muted);
}

.tab-close:hover {
  background: var(--danger-soft);
  color: var(--danger);
}

.stage-shell {
  flex: 1;
  min-height: 0;
  display: flex;
  position: relative;
  overflow: hidden;
}

.desktop-stage {
  flex: 1;
  min-width: 0;
  min-height: 0;
  overflow: hidden;
  position: relative;
}

.drawer-toggle-btn {
  gap: 5px;
  font-weight: 600;
}

.drawer-toggle-btn.active {
  border-color: var(--accent);
  color: var(--accent);
  background: var(--accent-soft);
}

.drawer-toggle-btn.attention {
  border-color: var(--warn);
  color: var(--warn);
  background: color-mix(in srgb, var(--warn) 14%, transparent);
}

.drawer-status-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--text-muted);
}

.drawer-status-dot.running {
  background: var(--accent);
}

.drawer-status-dot.confirm {
  background: var(--warn);
}

/* Bottom Aurora Status Bar matching statusAuroraPanel */
.statusbar {
  height: 24px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 0 10px;
  font-size: 11.5px;
  flex-shrink: 0;
  border-top: 1px solid var(--border-strong);
}

.ds-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 8px;
}

.ds-kv {
  padding: 8px;
  border: 1px solid var(--border);
  border-radius: 4px;
  background: var(--bg-elevated);
  display: flex;
  flex-direction: column;
  gap: 3px;
}

.ds-kv .k {
  font-size: 11px;
  color: var(--text-muted);
}

.ds-kv .v {
  font-size: 12px;
}
</style>
