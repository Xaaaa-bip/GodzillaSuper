<template>
  <div ref="rootRef" class="db-wrap" @click="treeCtx.visible = false; tableCtx.visible = false">
    <div v-if="err" class="error-banner">{{ err }}</div>

    <div class="db-split">
      <!-- Left Pane: ShellDatabasePanel dbList Tree -->
      <aside class="db-left-pane" @contextmenu.prevent="openTreeCtx($event, null)">
        <div class="pane-head">
          <span>数据库树 ({{ configs.length }})</span>
          <div style="display:flex;gap:4px;">
            <button type="button" class="sm" title="新建数据库连接" @click="openDbModal()">+</button>
            <button type="button" class="sm" title="刷新列表" @click="loadConfigs">刷新</button>
          </div>
        </div>

        <div class="tree-scroll">
          <div
            v-if="configs.length === 0"
            class="empty-tree-prompt"
            @click="openDbModal()"
            @contextmenu.prevent.stop="openTreeCtx($event, null)"
          >
            右击此处添加数据库
          </div>

          <template v-for="cfg in configs" :key="cfg.configName">
            <!-- Depth 1: Config node -->
            <div
              class="tree-node mono depth-1"
              :class="{ active: activeConfigName === cfg.configName && !selectedTable }"
              @click="selectConfig(cfg)"
              @dblclick="expandDatabases(cfg)"
              @contextmenu.prevent.stop="openTreeCtx($event, { kind: 'config', cfg })"
            >
              <span class="chev" @click.stop="toggleCfgExpand(cfg)">
                {{ expandedCfgs[cfg.configName] ? '▾' : '▸' }}
              </span>
              <span>🗄</span>
              <span class="truncate">{{ cfg.configName }}</span>
              <span class="type-tag">{{ cfg.databaseType }}</span>
            </div>

            <!-- Depth 2: Databases under config -->
            <template v-if="expandedCfgs[cfg.configName]">
              <div
                v-for="dbName in dbNodesByCfg[cfg.configName] || []"
                :key="`${cfg.configName}::${dbName}`"
                class="tree-sub-group"
              >
                <div
                  class="tree-node mono depth-2"
                  :class="{ active: activeConfigName === cfg.configName && currentDb === dbName && !selectedTable }"
                  @click="selectDatabase(cfg, dbName)"
                  @dblclick="expandTables(cfg, dbName)"
                  @contextmenu.prevent.stop="openTreeCtx($event, { kind: 'db', cfg, dbName })"
                >
                  <span class="chev" @click.stop="toggleDbExpand(cfg, dbName)">
                    {{ expandedDbs[`${cfg.configName}::${dbName}`] ? '▾' : '▸' }}
                  </span>
                  <span>📦</span>
                  <span class="truncate">{{ dbName }}</span>
                </div>

                <!-- Depth 3: Tables under database -->
                <template v-if="expandedDbs[`${cfg.configName}::${dbName}`]">
                  <div
                    v-for="tbl in tableNodesByDb[`${cfg.configName}::${dbName}`] || []"
                    :key="`${cfg.configName}::${dbName}::${tbl}`"
                    class="tree-node mono depth-3"
                    :class="{ active: activeConfigName === cfg.configName && currentDb === dbName && selectedTable === tbl }"
                    @click="selectedTable = tbl; selectDatabase(cfg, dbName)"
                    @dblclick="previewTable(cfg, dbName, tbl)"
                    @contextmenu.prevent.stop="openTreeCtx($event, { kind: 'table', cfg, dbName, tableName: tbl })"
                  >
                    <span class="chev">·</span>
                    <span>📋</span>
                    <span class="truncate">{{ tbl }}</span>
                  </div>
                </template>
              </div>
            </template>
          </template>
        </div>

        <label class="group-db-chk" title="桌面原版 ShellDatabasePanel 同组数据库开关（当前仅占位显示）">
          <input type="checkbox" disabled /> 显示同组数据库
        </label>
      </aside>

      <!-- Right Pane: Desktop ShellDatabasePanel Top Table + Toolbar + Bottom SQL Editor -->
      <section class="db-right-pane">
        <!-- Row 0 (Top): DataView result table -->
        <div class="db-result-pane">
          <div class="result-bar">
            <span class="mono" style="font-size:12px;">
              查询结果: {{ filteredRows.length }} 行 × {{ columns.length }} 列
              <template v-if="elapsedMs !== null"> · {{ elapsedMs }} ms</template>
            </span>
            <div style="display:flex;gap:6px;align-items:center;">
              <input
                ref="filterInputRef"
                v-model="tableFilter"
                type="text"
                class="filter-input"
                placeholder="过滤结果行 (Ctrl+F)..."
              />
              <button type="button" class="sm" :disabled="columns.length === 0" @click="exportCsv">导出 CSV</button>
            </div>
          </div>

          <div class="table-wrapper" style="flex:1;min-height:0;">
            <table v-if="columns.length > 0" class="data-table">
              <thead>
                <tr>
                  <th v-for="(c, idx) in columns" :key="c + idx">{{ c }}</th>
                </tr>
              </thead>
              <tbody>
                <tr
                  v-for="(r, ri) in filteredRows"
                  :key="ri"
                  :class="{ selected: selectedRowIdx === ri }"
                  @click="selectedRowIdx = ri"
                  @contextmenu.prevent.stop="openTableCtx($event, r)"
                >
                  <td v-for="(v, ci) in r" :key="ci" class="mono" @contextmenu="selectedCellVal = v">
                    {{ v }}
                  </td>
                </tr>
                <tr v-if="filteredRows.length === 0">
                  <td :colspan="columns.length" class="empty-td">返回 0 条记录</td>
                </tr>
              </tbody>
            </table>
            <div v-else class="empty-td">
              左侧双击配置/库/表名加载数据，或直接在下方输入 SQL 点击「执行 SQL 语句」（右键左侧树可新建连接）
            </div>
          </div>
        </div>

        <!-- Row 1 (Middle): Exec Toolbar matching ShellDatabasePanel -->
        <div class="db-exec-toolbar">
          <label class="tb-item">
            执行类型
            <select v-model="execType">
              <option value="select">select</option>
              <option value="update">update</option>
            </select>
          </label>

          <label class="tb-item">
            当前数据库
            <input v-model="currentDb" type="text" class="mono" style="width:150px;" placeholder="database" />
          </label>

          <label class="tb-item">
            SQL 语句示例
            <select v-model="selectedExample" @change="applyExampleSql">
              <option value="">-- 选择示例 --</option>
              <option value="SELECT 1">SELECT 1</option>
              <option value="SELECT COUNT(1) FROM tableName">SELECT COUNT(1) FROM tableName</option>
              <option value="SELECT VERSION();">SELECT VERSION();</option>
            </select>
          </label>

          <div style="flex:1;"></div>

          <button type="button" class="sm" @click="openDbModal()">新建连接</button>
          <button v-if="activeConfig" type="button" class="sm" @click="openDbModal(activeConfig)">编辑当前连接</button>
        </div>

        <!-- Row 2-3 (Bottom): SQL Editor + Execute Button -->
        <div class="db-sql-pane">
          <div style="height:155px;" @keydown.ctrl.enter.prevent="runSql()">
            <MonacoCodeEditor v-model="sqlText" language="sql" height="155px" />
          </div>
          <div class="sql-foot">
            <span class="mono muted" style="font-size:11.5px;">
              当前连接: {{ activeConfigName ? `${activeConfigName} (${activeConfig?.databaseType})` : '未选择（可在弹窗内配置或使用临时参数）' }}
            </span>
            <button type="button" class="primary" :disabled="running" @click="runSql()">
              {{ running ? '执行中...' : '执行 SQL 语句' }}
            </button>
          </div>
        </div>
      </section>
    </div>

    <!-- Left Tree Context Menu matching ShellDatabasePanel.dblistPopupMenu -->
    <div
      v-if="treeCtx.visible"
      class="ctx-menu"
      :style="{ left: treeCtx.x + 'px', top: treeCtx.y + 'px' }"
      @click.stop
    >
      <button type="button" class="ctx-item" @click="treeCtx.visible = false; openDbModal()">新建连接</button>
      <button v-if="treeCtx.target?.cfg" type="button" class="ctx-item" @click="treeCtx.visible = false; openDbModal(treeCtx.target.cfg)">编辑选中数据库连接</button>
      <button v-if="treeCtx.target?.cfg" type="button" class="ctx-item danger" @click="deleteCfg(treeCtx.target.cfg.configName)">删除选中数据库连接</button>
      <button
        v-if="treeCtx.target?.kind === 'table'"
        type="button"
        class="ctx-item"
        @click="countTable(treeCtx.target.cfg, treeCtx.target.dbName!, treeCtx.target.tableName!)"
      >Count (统计表行数)</button>
      <div class="menu-sep"></div>
      <button type="button" class="ctx-item" @click="treeCtx.visible = false; loadConfigs()">刷新数据库列表</button>
    </div>

    <!-- Result Table Context Menu matching dataViewPopupMenu -->
    <div
      v-if="tableCtx.visible"
      class="ctx-menu"
      :style="{ left: tableCtx.x + 'px', top: tableCtx.y + 'px' }"
      @click.stop
    >
      <button type="button" class="ctx-item" @click="copyCell()">复制选中</button>
      <button type="button" class="ctx-item" @click="copyRow()">复制选中行</button>
      <button type="button" class="ctx-item" @click="tableCtx.visible = false; exportCsv()">导出 CSV</button>
    </div>

    <!-- Modal: ShellDatabaseSetting -->
    <dialog ref="dbDialogRef" class="dialog-wide" @close="dbTestMsg = ''">
      <div class="dialog-head">
        <h2>ShellDatabaseSetting — {{ editingOldName ? '编辑数据库连接' : '新建数据库连接' }}</h2>
        <button type="button" class="sm" @click="dbDialogRef?.close()">关闭</button>
      </div>

      <form class="dialog-body db-modal-form" @submit.prevent="saveModalConfig">
        <div v-if="dbModalErr" class="error-banner">{{ dbModalErr }}</div>
        <div v-if="dbTestMsg" class="badge" :class="dbTestOk ? 'ok' : 'err'" style="align-self:flex-start;">{{ dbTestMsg }}</div>

        <div class="pair-grid">
          <div class="kv-row">
            <label>连接名 *</label>
            <input v-model="modalForm.configName" type="text" class="mono" required placeholder="如 prod_mysql" />
          </div>
          <div class="kv-row">
            <label>数据库类型</label>
            <select v-model="modalForm.databaseType" @change="onDbTypeChange">
              <option v-for="t in dbTypes" :key="t" :value="t">{{ t }}</option>
            </select>
          </div>
          <div class="kv-row">
            <label>数据库驱动</label>
            <select v-model="modalForm.databaseDrive">
              <option v-for="d in availableDrivers" :key="d" :value="d">{{ d }}</option>
              <option v-if="availableDrivers.length === 0" value="">(默认/内置驱动)</option>
            </select>
          </div>
          <div class="kv-row">
            <label>数据库编码</label>
            <select v-model="modalForm.databaseCharset">
              <option v-for="e in charsetOptions" :key="e" :value="e">{{ e }}</option>
            </select>
          </div>
          <div class="kv-row">
            <label>主机</label>
            <input v-model="modalForm.host" type="text" class="mono" @input="() => refreshConnStr()" />
          </div>
          <div class="kv-row">
            <label>端口</label>
            <input v-model.number="modalForm.port" type="number" class="mono" @input="() => refreshConnStr()" />
          </div>
          <div class="kv-row">
            <label>用户名</label>
            <input v-model="modalForm.username" type="text" class="mono" @input="() => refreshConnStr()" />
          </div>
          <div class="kv-row">
            <label>密码</label>
            <input v-model="modalForm.password" type="text" class="mono" @input="() => refreshConnStr()" />
          </div>
          <div class="kv-row">
            <label>当前数据库名称</label>
            <input v-model="modalForm.currentDatabase" type="text" class="mono" placeholder="可选" @input="() => refreshConnStr()" />
          </div>
          <div class="kv-row">
            <label>自定义数据库列表</label>
            <input v-model="customDbText" type="text" class="mono" placeholder="逗号分隔多个库名，如 sys,appdb" />
          </div>
          <template v-if="modalForm.databaseType.toLowerCase() === 'oracle'">
            <div class="kv-row">
              <label>Oracle 服务名类型</label>
              <select v-model="oracleMode" @change="modalForm.oracleIsSid = oracleMode === 'SID'; refreshConnStr(true)">
                <option value="SID">SID</option>
                <option value="SERVICE">Service Name</option>
              </select>
            </div>
            <div class="kv-row">
              <label>服务名</label>
              <input v-model="modalForm.oracleServiceName" type="text" class="mono" placeholder="ORCL" @input="() => refreshConnStr()" />
            </div>
          </template>
        </div>

        <div class="field">
          <div style="display:flex;justify-content:space-between;align-items:center;">
            <label>连接字符串 (Connection String)</label>
            <button type="button" class="sm" @click="refreshConnStr(true)">从 Payload 生成连接串</button>
          </div>
          <textarea
            v-model="modalForm.connectionString"
            rows="2"
            class="mono"
            placeholder="自动生成或手动覆盖 JDBC 连接串..."
            @input="connStrManualOverride = true"
          />
        </div>

        <div class="dialog-foot" style="margin:6px -14px -14px;">
          <button type="button" :disabled="dbTesting" @click="testModalConnection">
            {{ dbTesting ? '测试中...' : '测试连接 (SELECT 1)' }}
          </button>
          <div style="flex:1;"></div>
          <button type="button" @click="dbDialogRef?.close()">取消</button>
          <button type="submit" class="primary">保存</button>
        </div>
      </form>
    </dialog>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, reactive, ref, watch } from 'vue';
import { apiRequest } from '../api/client';
import MonacoCodeEditor from './MonacoCodeEditor.vue';
import { isElementVisible } from '../utils/shortcuts';
import type { DbConfig } from '../types';

const props = defineProps<{ shellId: string; encodings?: string[] }>();
const rootRef = ref<HTMLElement | null>(null);
const filterInputRef = ref<HTMLInputElement | null>(null);

const DEFAULT_PORTS: Record<string, number> = {
  mysql: 3306,
  sqlserver: 1433,
  oracle: 1521,
  postgresql: 5432,
  sqlite: 0,
  dm: 5236,
  kingbase: 54321
};

const dbTypes = ref<string[]>(['mysql', 'sqlserver', 'oracle', 'postgresql', 'sqlite']);
const driversByType = ref<Record<string, string[]>>({});
const sqlTemplates = ref<Record<string, string>>({});
const configs = ref<DbConfig[]>([]);

const activeConfigName = ref('');
const activeConfig = computed(() => configs.value.find((c) => c.configName === activeConfigName.value) || null);
const currentDb = ref('');
const selectedTable = ref('');

// Tree expansion caches matching ShellDatabasePanel JTree
const expandedCfgs = reactive<Record<string, boolean>>({});
const expandedDbs = reactive<Record<string, boolean>>({});
const dbNodesByCfg = reactive<Record<string, string[]>>({});
const tableNodesByDb = reactive<Record<string, string[]>>({});

const execType = ref<'select' | 'update'>('select');
const selectedExample = ref('');
const sqlText = ref('SELECT 1;');
const columns = ref<string[]>([]);
const rows = ref<string[][]>([]);
const tableFilter = ref('');
const selectedRowIdx = ref<number | null>(null);
const selectedCellVal = ref('');
const elapsedMs = ref<number | null>(null);
const running = ref(false);
const err = ref('');

interface TreeTarget {
  kind: 'config' | 'db' | 'table';
  cfg: DbConfig;
  dbName?: string;
  tableName?: string;
}
const treeCtx = reactive<{ visible: boolean; x: number; y: number; target: TreeTarget | null }>({
  visible: false, x: 0, y: 0, target: null
});
const tableCtx = reactive<{ visible: boolean; x: number; y: number; row: string[] | null }>({
  visible: false, x: 0, y: 0, row: null
});

// ShellDatabaseSetting Modal
const dbDialogRef = ref<HTMLDialogElement | null>(null);
const editingOldName = ref('');
const customDbText = ref('');
const oracleMode = ref<'SID' | 'SERVICE'>('SID');
const dbModalErr = ref('');
const dbTestMsg = ref('');
const dbTestOk = ref(true);
const dbTesting = ref(false);
const connStrManualOverride = ref(false);

const emptyDbForm = (): DbConfig => ({
  configName: '',
  databaseType: dbTypes.value[0] || 'mysql',
  databaseDrive: '',
  host: '127.0.0.1',
  port: 3306,
  username: 'root',
  password: '',
  databaseCharset: 'UTF-8',
  currentDatabase: '',
  customDatabaseList: [],
  connectionString: '',
  oracleIsSid: true,
  oracleServiceName: 'ORCL'
});
const modalForm = reactive<DbConfig>(emptyDbForm());

const availableDrivers = computed(() => driversByType.value[modalForm.databaseType] || []);
const charsetOptions = computed(() =>
  props.encodings && props.encodings.length > 0
    ? props.encodings.filter((x) => x.toLowerCase() !== 'auto')
    : ['UTF-8', 'GBK', 'GB2312', 'BIG5', 'GB18030', 'ISO-8859-1', 'latin1']
);

const filteredRows = computed(() => {
  const q = tableFilter.value.trim().toLowerCase();
  if (!q) return rows.value;
  return rows.value.filter((r) => r.some((c) => String(c).toLowerCase().includes(q)));
});

function onKeyDown(e: KeyboardEvent) {
  if (!isElementVisible(rootRef.value)) return;
  if (e.key === 'Escape') {
    treeCtx.visible = false;
    tableCtx.visible = false;
    return;
  }
  if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'f') {
    const tgt = e.target as HTMLElement | null;
    if (tgt && (tgt.tagName === 'TEXTAREA' || tgt.closest('.monaco-editor'))) {
      return;
    }
    e.preventDefault();
    filterInputRef.value?.focus();
  }
}

onMounted(() => {
  window.addEventListener('keydown', onKeyDown);
  initAll();
});
onUnmounted(() => {
  window.removeEventListener('keydown', onKeyDown);
});
watch(() => props.shellId, initAll);

async function initAll() {
  err.value = '';
  try {
    const [tRes, tplRes] = await Promise.all([
      apiRequest<{ types: string[]; drivers: Record<string, string[]> }>(
        `/api/shells/${encodeURIComponent(props.shellId)}/db/types`
      ),
      apiRequest<Record<string, string>>(
        `/api/shells/${encodeURIComponent(props.shellId)}/db/sql-templates`
      )
    ]);
    if (tRes.types?.length) dbTypes.value = tRes.types;
    driversByType.value = tRes.drivers || {};
    sqlTemplates.value = tplRes || {};
  } catch {
    // ignore until connected
  }
  await loadConfigs();
}

async function loadConfigs() {
  try {
    configs.value = await apiRequest<DbConfig[]>(
      `/api/shells/${encodeURIComponent(props.shellId)}/db/configs`
    );
    if (configs.value.length > 0 && !activeConfigName.value) {
      selectConfig(configs.value[0]);
    }
  } catch (e) {
    err.value = (e as Error).message;
  }
}

function selectConfig(cfg: DbConfig) {
  activeConfigName.value = cfg.configName;
  if (cfg.currentDatabase) currentDb.value = cfg.currentDatabase;
}

function selectDatabase(cfg: DbConfig, dbName: string) {
  activeConfigName.value = cfg.configName;
  currentDb.value = dbName;
}

async function toggleCfgExpand(cfg: DbConfig) {
  if (expandedCfgs[cfg.configName]) {
    expandedCfgs[cfg.configName] = false;
    return;
  }
  await expandDatabases(cfg);
}

async function toggleDbExpand(cfg: DbConfig, dbName: string) {
  const k = `${cfg.configName}::${dbName}`;
  if (expandedDbs[k]) {
    expandedDbs[k] = false;
    return;
  }
  await expandTables(cfg, dbName);
}

async function expandDatabases(cfg: DbConfig) {
  selectConfig(cfg);
  const t = (cfg.databaseType || '').toLowerCase();
  const tpl = sqlTemplates.value[`${t}-getAllDatabase`] || 'SHOW DATABASES';
  err.value = '';
  try {
    const res = await execRawSql(cfg.configName, cfg.currentDatabase || '', 'select', tpl);
    const list: string[] = [];
    for (const r of res.rows || []) {
      const name = String(r[0] || '').trim();
      if (name && !list.includes(name)) list.push(name);
    }
    for (const custom of cfg.customDatabaseList || []) {
      if (custom && !list.includes(custom)) list.push(custom);
    }
    if (cfg.currentDatabase && !list.includes(cfg.currentDatabase)) {
      list.push(cfg.currentDatabase);
    }
    dbNodesByCfg[cfg.configName] = list;
    expandedCfgs[cfg.configName] = true;
  } catch (e) {
    err.value = (e as Error).message;
  }
}

async function expandTables(cfg: DbConfig, dbName: string) {
  selectDatabase(cfg, dbName);
  const t = (cfg.databaseType || '').toLowerCase();
  const tpl = (sqlTemplates.value[`${t}-getTableByDatabase`] || 'SHOW TABLES FROM `{databaseName}`')
    .replace(/\{databaseName\}/g, dbName);
  err.value = '';
  try {
    const res = await execRawSql(cfg.configName, dbName, 'select', tpl);
    const tbls = (res.rows || []).map((r) => String(r[0] || '').trim()).filter(Boolean);
    tableNodesByDb[`${cfg.configName}::${dbName}`] = tbls;
    expandedDbs[`${cfg.configName}::${dbName}`] = true;
  } catch (e) {
    err.value = (e as Error).message;
  }
}

async function previewTable(cfg: DbConfig, dbName: string, tblName: string) {
  selectDatabase(cfg, dbName);
  selectedTable.value = tblName;
  const t = (cfg.databaseType || '').toLowerCase();
  const sql = (sqlTemplates.value[`${t}-getTableDataByDT`] || 'SELECT * FROM `{databaseName}`.`{tableName}` LIMIT 0,10')
    .replace(/\{databaseName\}/g, dbName)
    .replace(/\{tableName\}/g, tblName);
  sqlText.value = sql;
  execType.value = 'select';
  await runSql(cfg.configName, dbName, sql);
}

async function countTable(cfg: DbConfig, dbName: string, tblName: string) {
  treeCtx.visible = false;
  selectDatabase(cfg, dbName);
  selectedTable.value = tblName;
  const t = (cfg.databaseType || '').toLowerCase();
  const sql = (sqlTemplates.value[`${t}-getCountByDT`] || 'SELECT COUNT(1) FROM `{databaseName}`.`{tableName}`')
    .replace(/\{databaseName\}/g, dbName)
    .replace(/\{tableName\}/g, tblName);
  sqlText.value = sql;
  execType.value = 'select';
  await runSql(cfg.configName, dbName, sql);
}

async function execRawSql(configName: string, dbName: string, mode: 'select' | 'update', sql: string) {
  return apiRequest<{ columns: string[]; rows: string[][]; elapsedMs: number }>(
    `/api/shells/${encodeURIComponent(props.shellId)}/db/exec`,
    {
      method: 'POST',
      body: JSON.stringify({ configName, currentDatabase: dbName, execType: mode, sql })
    }
  );
}

async function runSql(cfgNameOverride?: string, dbOverride?: string, sqlOverride?: string) {
  const sql = (sqlOverride ?? sqlText.value).trim();
  const targetCfg = cfgNameOverride ?? activeConfigName.value;
  if (!targetCfg) {
    err.value = '请先在左侧新建或选择一个数据库连接配置';
    return;
  }
  if (!sql) return;
  err.value = '';
  running.value = true;
  try {
    const res = await execRawSql(targetCfg, dbOverride ?? currentDb.value, execType.value, sql);
    columns.value = res.columns || [];
    rows.value = res.rows || [];
    elapsedMs.value = res.elapsedMs;
    selectedRowIdx.value = null;
  } catch (e) {
    err.value = (e as Error).message;
  } finally {
    running.value = false;
  }
}

function applyExampleSql() {
  if (!selectedExample.value) return;
  sqlText.value = selectedTable.value
    ? selectedExample.value.replace(/tableName/g, selectedTable.value)
    : selectedExample.value;
}

function openTreeCtx(ev: MouseEvent, target: TreeTarget | null) {
  treeCtx.target = target;
  treeCtx.x = Math.min(ev.clientX, window.innerWidth - 210);
  treeCtx.y = Math.min(ev.clientY, window.innerHeight - 200);
  treeCtx.visible = true;
}

function openTableCtx(ev: MouseEvent, row: string[]) {
  tableCtx.row = row;
  tableCtx.x = Math.min(ev.clientX, window.innerWidth - 180);
  tableCtx.y = Math.min(ev.clientY, window.innerHeight - 150);
  tableCtx.visible = true;
}

function copyCell() {
  tableCtx.visible = false;
  if (selectedCellVal.value !== undefined) {
    navigator.clipboard?.writeText(String(selectedCellVal.value)).catch(() => {});
  }
}

function copyRow() {
  tableCtx.visible = false;
  if (tableCtx.row) {
    navigator.clipboard?.writeText(tableCtx.row.join('\t')).catch(() => {});
  }
}

function exportCsv() {
  if (columns.value.length === 0) return;
  const csvRows = [columns.value, ...filteredRows.value];
  const csv = csvRows.map((r) => r.map((c) => `"${String(c ?? '').replace(/"/g, '""')}"`).join(',')).join('\n');
  const blob = new Blob([csv], { type: 'text/csv;charset=utf-8' });
  const a = document.createElement('a');
  a.href = URL.createObjectURL(blob);
  a.download = `${selectedTable.value || 'query_result'}.csv`;
  a.click();
  URL.revokeObjectURL(a.href);
}

function openDbModal(existing?: DbConfig) {
  dbModalErr.value = '';
  dbTestMsg.value = '';
  if (existing) {
    editingOldName.value = existing.configName;
    Object.assign(modalForm, emptyDbForm(), existing);
    connStrManualOverride.value = Boolean(existing.connectionString);
    customDbText.value = (existing.customDatabaseList || []).join(', ');
    oracleMode.value = existing.oracleIsSid === false ? 'SERVICE' : 'SID';
  } else {
    editingOldName.value = '';
    connStrManualOverride.value = false;
    Object.assign(modalForm, emptyDbForm());
    customDbText.value = '';
    oracleMode.value = 'SID';
    onDbTypeChange();
  }
  dbDialogRef.value?.showModal();
}

function onDbTypeChange() {
  const t = (modalForm.databaseType || '').toLowerCase();
  const drvs = availableDrivers.value;
  modalForm.databaseDrive = drvs[0] || '';
  if (DEFAULT_PORTS[t] !== undefined) modalForm.port = DEFAULT_PORTS[t];
  if (t === 'oracle') modalForm.username = 'system';
  else if (t === 'sqlserver') modalForm.username = 'sa';
  else if (t === 'postgresql') modalForm.username = 'postgres';
  refreshConnStr(true);
}

async function refreshConnStr(force = false) {
  if (!force && connStrManualOverride.value) {
    return;
  }
  if (force) {
    connStrManualOverride.value = false;
  }
  try {
    const res = await apiRequest<{ connectionString: string }>(
      `/api/shells/${encodeURIComponent(props.shellId)}/db/connect-string`,
      { method: 'POST', body: JSON.stringify(buildModalPayload()) }
    );
    if (res.connectionString) modalForm.connectionString = res.connectionString;
  } catch {
    // ignore preview errors when shell offline
  }
}

function buildModalPayload() {
  return {
    ...modalForm,
    oldConfigName: editingOldName.value || undefined,
    customDatabaseList: customDbText.value
      .split(/[\n,;]+/)
      .map((s) => s.trim())
      .filter(Boolean)
  };
}

async function testModalConnection() {
  dbModalErr.value = '';
  dbTestMsg.value = '';
  dbTesting.value = true;
  try {
    const res = await apiRequest<{ connected: boolean; message: string }>(
      `/api/shells/${encodeURIComponent(props.shellId)}/db/test`,
      { method: 'POST', body: JSON.stringify(buildModalPayload()) }
    );
    dbTestOk.value = Boolean(res.connected);
    dbTestMsg.value = res.message;
  } catch (e) {
    dbModalErr.value = (e as Error).message;
  } finally {
    dbTesting.value = false;
  }
}

async function saveModalConfig() {
  dbModalErr.value = '';
  try {
    const payload = buildModalPayload();
    await apiRequest(`/api/shells/${encodeURIComponent(props.shellId)}/db/configs`, {
      method: 'POST',
      body: JSON.stringify(payload)
    });
    activeConfigName.value = modalForm.configName;
    dbDialogRef.value?.close();
    await loadConfigs();
  } catch (e) {
    dbModalErr.value = (e as Error).message;
  }
}

async function deleteCfg(name: string) {
  treeCtx.visible = false;
  if (!window.confirm(`确认删除数据库连接 "${name}" 吗？`)) return;
  await apiRequest(`/api/shells/${encodeURIComponent(props.shellId)}/db/configs/${encodeURIComponent(name)}`, {
    method: 'DELETE'
  });
  if (activeConfigName.value === name) activeConfigName.value = '';
  await loadConfigs();
}
</script>

<style scoped>
.db-wrap {
  display: flex;
  flex-direction: column;
  gap: 6px;
  height: 100%;
  padding: 8px;
}

.db-split {
  display: flex;
  gap: 8px;
  flex: 1;
  min-height: 0;
}

.db-left-pane {
  width: 225px;
  flex-shrink: 0;
  border: 1px solid var(--border);
  border-radius: 5px;
  background: var(--bg-panel);
  display: flex;
  flex-direction: column;
  overflow: hidden;
}

.pane-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 5px 8px;
  font-size: 12px;
  font-weight: 600;
  background: var(--bg-elevated);
  border-bottom: 1px solid var(--border);
}

.tree-scroll {
  flex: 1;
  overflow: auto;
  padding: 4px;
}

.empty-tree-prompt {
  padding: 18px 8px;
  text-align: center;
  color: var(--danger);
  font-size: 12.5px;
  cursor: pointer;
}

.tree-node {
  display: flex;
  align-items: center;
  gap: 5px;
  height: 23px;
  padding: 0 6px;
  border-radius: 4px;
  font-size: 12px;
  cursor: pointer;
}

.tree-node.depth-2 { padding-left: 20px; }
.tree-node.depth-3 { padding-left: 34px; }

.tree-node:hover { background: var(--bg-hover); }
.tree-node.active { background: var(--gsl-sel-bg); color: var(--gsl-sel-fg); }

.chev { width: 12px; text-align: center; flex-shrink: 0; }

.type-tag {
  margin-left: auto;
  font-size: 10.5px;
  opacity: 0.75;
}

.group-db-chk {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 5px 8px;
  border-top: 1px solid var(--border);
  font-size: 11.5px;
  color: var(--text-muted);
  background: var(--bg-elevated);
}

.db-right-pane {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.db-result-pane {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  border: 1px solid var(--border);
  border-radius: 5px;
  background: var(--bg-panel);
  overflow: hidden;
}

.result-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 4px 8px;
  border-bottom: 1px solid var(--border);
  background: var(--bg-elevated);
}

.filter-input {
  width: 170px;
}

.db-exec-toolbar {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  align-items: center;
  padding: 5px 8px;
  border: 1px solid var(--border);
  border-radius: 5px;
  background: var(--bg-elevated);
}

.tb-item {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  color: var(--text-muted);
}

.db-sql-pane {
  border: 1px solid var(--border);
  border-radius: 5px;
  overflow: hidden;
  display: flex;
  flex-direction: column;
}

.sql-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 5px 8px;
  background: var(--bg-elevated);
  border-top: 1px solid var(--border);
}

.muted { color: var(--text-muted); }

.db-modal-form {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.pair-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px 12px;
}

.kv-row {
  display: flex;
  flex-direction: column;
  gap: 3px;
}

.kv-row > label {
  font-size: 12px;
  font-weight: 600;
  color: var(--text-muted);
}

.ctx-menu {
  position: fixed;
  z-index: 1200;
  min-width: 190px;
  background: var(--bg-panel);
  border: 1px solid var(--border-strong);
  border-radius: 6px;
  box-shadow: 0 10px 26px rgba(15, 23, 42, 0.22);
  padding: 4px;
  display: flex;
  flex-direction: column;
}

.ctx-item {
  width: 100%;
  justify-content: flex-start;
  text-align: left;
  white-space: nowrap;
  border: none;
  background: transparent;
  padding: 5px 10px;
  border-radius: 4px;
  font-size: 12px;
}

.ctx-item:hover {
  background: var(--gsl-sel-bg);
  color: var(--gsl-sel-fg);
}

.ctx-item.danger { color: var(--danger); }

.menu-sep {
  height: 1px;
  background: var(--border);
  margin: 3px 6px;
}
</style>
