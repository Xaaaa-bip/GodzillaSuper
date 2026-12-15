<template>
  <div ref="rootRef" class="desktop-main" @click="closeContextMenu">
    <!-- Top Section: Left Kind/Group Panel + Right Shell DataView -->
    <div class="top-split" :style="{ height: topSplitPct + '%' }">
      <!-- Left Rail (kindList + Group Tree) -->
      <aside class="left-rail" :style="{ width: leftWidth + 'px' }">
        <div class="rail-section-title">分类</div>
        <div class="kind-list" role="listbox" aria-label="目标类型">
          <button
            type="button"
            class="kind-item"
            :class="{ active: currentKind === 'http' }"
            @click="switchKind('http')"
          >
            <span>HTTP(S)</span>
            <span class="cnt">({{ httpCount }})</span>
          </button>
          <button
            type="button"
            class="kind-item"
            :class="{ active: currentKind === 'db' }"
            @click="switchKind('db')"
          >
            <span>数据库</span>
            <span class="cnt">({{ dbCount }})</span>
          </button>
        </div>

        <div class="rail-section-title group-head">
          <span>分组</span>
          <div class="group-btns">
            <button type="button" class="icon-btn" title="新建分组" @click="createGroup">+</button>
            <button
              v-if="selectedGroup !== '/'"
              type="button"
              class="icon-btn"
              title="重命名分组"
              @click="renameGroup"
            >✎</button>
            <button
              v-if="selectedGroup !== '/'"
              type="button"
              class="icon-btn"
              title="删除分组"
              @click="removeGroup"
            >×</button>
          </div>
        </div>
        <div class="group-list" role="listbox" aria-label="目标分组">
          <button
            v-for="g in groups"
            :key="g"
            type="button"
            class="group-item"
            :class="{ active: selectedGroup === g }"
            @click="selectGroup(g)"
          >
            <DesktopIcons name="file" :size="12" />
            <span class="truncate">{{ g === '/' ? '/ (全部)' : g }}</span>
            <span class="cnt">({{ countByGroup(g) }})</span>
          </button>
        </div>
      </aside>

      <!-- Left/Right Split Handle -->
      <div class="v-splitter" title="拖拽调整宽度" @mousedown.prevent="startDragLeft"></div>

      <!-- Main Shell Table Area -->
      <section class="table-pane">
        <div class="quick-bar">
          <div class="quick-left">
            <DesktopIcons name="scan" :size="13" />
            <input
              ref="filterInputRef"
              v-model="quickFilter"
              type="search"
              class="quick-input"
              placeholder="快速过滤 (Ctrl+F)：ID / URL / Payload / 备注 / 归属地..."
            />
            <button v-if="quickFilter" type="button" class="sm" @click="quickFilter = ''">清除</button>
          </div>
          <div class="quick-right">
            <div class="quick-shortcuts" role="toolbar" aria-label="快捷方式工具栏">
              <button type="button" class="sm" title="新增 WebShell (Alt+N)" @click="emit('quick-action', 'addShell')">+ Shell</button>
              <button type="button" class="sm" title="添加数据库 Shell (Alt+D)" @click="emit('quick-action', 'addDbShell')">+ 数据库</button>
              <button type="button" class="sm" title="导入链接 (Ctrl+V)" @click="emit('quick-action', 'importLink')">导入</button>
              <button type="button" class="sm" title="生成 WebShell (Alt+G)" @click="emit('quick-action', 'generateShell')">生成</button>
              <button type="button" class="sm" title="批量测试当前分组连通性" @click="emit('quick-action', 'batchTest')">批量测活</button>
              <button type="button" class="sm" title="MCP 服务与工具管理 (Alt+M)" @click="emit('quick-action', 'mcpManage')">MCP</button>
              <button type="button" class="sm" title="快捷键速查 (?)" @click="emit('quick-action', 'shortcuts')">? 快捷键</button>
            </div>
            <span class="sel-hint">
              已选 {{ selectedIds.length }} 条
              <template v-if="selectedIds.length > 0">（Enter / 双击打开，Del 删除）</template>
            </span>
            <button type="button" class="sm" @click="emit('refresh')">
              <DesktopIcons name="refresh" :size="12" /> 刷新
            </button>
          </div>
        </div>

        <div class="table-wrapper table-scroll" @contextmenu.prevent="onEmptyContextMenu($event)">
          <table class="data-table">
            <thead>
              <tr>
                <th class="col-chk">
                  <input
                    type="checkbox"
                    aria-label="全选"
                    :checked="allVisibleSelected"
                    @change="toggleSelectAll"
                  />
                </th>
                <th @click="sortBy('id')">id {{ sortGlyph('id') }}</th>
                <th @click="sortBy('url')">url {{ sortGlyph('url') }}</th>
                <th @click="sortBy('payload')">payload {{ sortGlyph('payload') }}</th>
                <th @click="sortBy('cryption')">cryption {{ sortGlyph('cryption') }}</th>
                <th @click="sortBy('proxyType')">proxyType {{ sortGlyph('proxyType') }}</th>
                <th @click="sortBy('remark')">remark {{ sortGlyph('remark') }}</th>
                <th @click="sortBy('createTime')">createTime {{ sortGlyph('createTime') }}</th>
                <th @click="sortBy('location')">归属地 {{ sortGlyph('location') }}</th>
              </tr>
            </thead>
            <tbody>
              <tr
                v-for="(s, idx) in sortedRows"
                :key="s.id"
                :class="{ selected: isSelected(s.id) }"
                @click="onRowClick(s, idx, $event)"
                @dblclick="emit('open-shell', s.id, false)"
                @contextmenu.prevent.stop="onRowContextMenu(s, $event)"
              >
                <td class="col-chk" @click.stop>
                  <input
                    type="checkbox"
                    :checked="isSelected(s.id)"
                    @change="toggleSingle(s.id)"
                  />
                </td>
                <td class="mono id-col" :title="s.id">
                  <div class="id-cell">
                    <span class="dot" :class="{ online: s.online }" :title="s.online ? '在线' : '未连接'"></span>
                    <span class="truncate">{{ shortId(s.id) }}</span>
                  </div>
                </td>
                <td class="mono url-cell" :title="s.url">{{ s.url }}</td>
                <td class="mono">{{ s.payload }}</td>
                <td class="mono">{{ s.cryption }}</td>
                <td class="mono">{{ s.proxyType || 'NO_PROXY' }}</td>
                <td class="remark-cell" :title="s.remark">{{ s.remark }}</td>
                <td class="mono muted-cell">{{ s.createTime }}</td>
                <td class="loc-cell">{{ s.location || '-' }}</td>
              </tr>
              <tr v-if="sortedRows.length === 0">
                <td colspan="9" class="empty-td">
                  当前分类/分组下暂无 Shell 记录。可通过顶部菜单「目标 → 添加」或「目标 → 导入链接」添加目标。
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </section>
    </div>

    <!-- Vertical Drag Splitter -->
    <div class="h-splitter" title="拖拽调整表格与运行日志比例" @mousedown.prevent="startDragVertical"></div>

    <!-- Bottom OperationLogPanel -->
    <section class="log-panel">
      <div class="log-head aurora-header" :class="{ 'aurora-on': auroraEnabled }">
        <div class="log-title">
          <DesktopIcons name="log" :size="13" />
          <strong>运行日志</strong>
          <span class="badge">{{ logs.length }}</span>
        </div>
        <div class="log-actions">
          <button type="button" class="sm" @click="emit('clear-logs')">清空</button>
        </div>
      </div>
      <div ref="logBodyRef" class="log-body mono">
        <div v-if="logs.length === 0" class="log-empty">等待操作事件与服务端任务日志...</div>
        <div v-for="entry in logs" :key="entry.id" class="log-line" :class="entry.level">
          <span class="l-time">[{{ entry.time }}]</span>
          <span class="l-src">[{{ entry.source }}]</span>
          <span class="l-act">{{ entry.action }}</span>
          <span v-if="entry.detail" class="l-det"> — {{ entry.detail }}</span>
        </div>
      </div>
    </section>

    <!-- Desktop Right-Click Context Menu matching MainActivity.shellViewPopupMenu -->
    <div
      v-if="ctxMenu.visible"
      class="ctx-menu"
      :style="{ left: ctxMenu.x + 'px', top: ctxMenu.y + 'px' }"
      role="menu"
      @click.stop
    >
      <button type="button" class="ctx-item" :disabled="selectedIds.length === 0" @click="ctxAction('interact')">
        <DesktopIcons name="interact" :size="13" /> <span>交互</span>
      </button>
      <button type="button" class="ctx-item" :disabled="selectedIds.length === 0" @click="ctxAction('interactCache')">
        <DesktopIcons name="import" :size="13" /> <span>进入缓存</span>
      </button>
      <div class="ctx-sep"></div>
      <button type="button" class="ctx-item" :disabled="selectedIds.length === 0" @click="ctxAction('copySelected')">
        <DesktopIcons name="copy" :size="13" /> <span>复制选中</span>
      </button>
      <button type="button" class="ctx-item" :disabled="selectedIds.length === 0" @click="ctxAction('shareLinks')">
        <DesktopIcons name="copy" :size="13" /> <span>复制分享链接（支持多选）</span>
      </button>
      <div class="ctx-sep"></div>
      <button type="button" class="ctx-item" :disabled="selectedIds.length === 0" @click="ctxAction('edit')">
        <DesktopIcons name="edit" :size="13" /> <span>编辑</span>
      </button>
      <button type="button" class="ctx-item danger-item" :disabled="selectedIds.length === 0" @click="ctxAction('remove')">
        <DesktopIcons name="delete" :size="13" /> <span>移除</span>
      </button>
      <button type="button" class="ctx-item" @click="ctxAction('refresh')">
        <DesktopIcons name="refresh" :size="13" /> <span>刷新</span>
      </button>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, reactive, ref, watch } from 'vue';
import DesktopIcons from './DesktopIcons.vue';
import { hasOpenModal, isEditableTarget, isElementVisible } from '../utils/shortcuts';
import type { OperationLogEntry, ShellSummary } from '../types';

const props = defineProps<{
  shells: ShellSummary[];
  groups: string[];
  selectedGroup: string;
  selectedIds: string[];
  logs: OperationLogEntry[];
  auroraEnabled: boolean;
}>();

const emit = defineEmits<{
  (e: 'update:selectedGroup', group: string): void;
  (e: 'update:selectedIds', ids: string[]): void;
  (e: 'open-shell', id: string, useCache: boolean): void;
  (e: 'edit-shell', id: string): void;
  (e: 'delete-shells', ids: string[]): void;
  (e: 'share-links', ids: string[]): void;
  (e: 'refresh'): void;
  (e: 'add-group', name: string): void;
  (e: 'rename-group', oldName: string, newName: string): void;
  (e: 'delete-group', name: string): void;
  (e: 'clear-logs'): void;
  (e: 'log', source: string, action: string, detail: string, level?: OperationLogEntry['level']): void;
  (e: 'filter-info', info: { kindLabel: string; visibleCount: number }): void;
  (e: 'quick-action', action: string): void;
}>();

const rootRef = ref<HTMLElement | null>(null);
const filterInputRef = ref<HTMLInputElement | null>(null);
const logBodyRef = ref<HTMLElement | null>(null);

const currentKind = ref<'http' | 'db'>('http');
const quickFilter = ref('');
const sortKey = ref<keyof ShellSummary | ''>('');
const sortAsc = ref(true);
const lastClickedIndex = ref(-1);

const leftWidth = ref(168);
const topSplitPct = ref(72);

const ctxMenu = reactive({ visible: false, x: 0, y: 0 });

const httpCount = computed(() => props.shells.filter((s) => !isDbShell(s)).length);
const dbCount = computed(() => props.shells.filter((s) => isDbShell(s)).length);

function isDbShell(s: ShellSummary): boolean {
  return s.kind === 'db' || (s.url || '').trim().toLowerCase().startsWith('jdbc:');
}

const kindFiltered = computed(() =>
  props.shells.filter((s) => (currentKind.value === 'db' ? isDbShell(s) : !isDbShell(s)))
);

function countByGroup(group: string): number {
  if (group === '/') return kindFiltered.value.length;
  return kindFiltered.value.filter((s) => (s.groupId || '/').startsWith(group)).length;
}

const visibleRows = computed(() => {
  const g = props.selectedGroup || '/';
  const q = quickFilter.value.trim().toLowerCase();
  return kindFiltered.value.filter((s) => {
    if (g !== '/' && !(s.groupId || '/').startsWith(g)) return false;
    if (!q) return true;
    return [s.id, s.url, s.payload, s.cryption, s.proxyType, s.remark, s.createTime, s.location]
      .some((v) => String(v || '').toLowerCase().includes(q));
  });
});

const sortedRows = computed(() => {
  const list = [...visibleRows.value];
  if (!sortKey.value) return list;
  const k = sortKey.value;
  return list.sort((a, b) => {
    const va = String(a[k] || '');
    const vb = String(b[k] || '');
    return sortAsc.value ? va.localeCompare(vb) : vb.localeCompare(va);
  });
});

watch(
  [sortedRows, currentKind],
  () => {
    emit('filter-info', {
      kindLabel: currentKind.value === 'db' ? '数据库' : 'HTTP(S)',
      visibleCount: sortedRows.value.length
    });
  },
  { immediate: true }
);

watch(
  () => props.logs.length,
  async () => {
    await nextTick();
    if (logBodyRef.value) {
      logBodyRef.value.scrollTop = logBodyRef.value.scrollHeight;
    }
  }
);

function shortId(id: string): string {
  return id.length > 10 ? id.slice(0, 8) : id;
}

function switchKind(kind: 'http' | 'db') {
  if (currentKind.value === kind) return;
  currentKind.value = kind;
  emit('update:selectedIds', []);
  emit('log', '主界面', '切换分类', kind === 'db' ? '数据库' : 'HTTP(S)');
}

function selectGroup(g: string) {
  emit('update:selectedGroup', g);
  emit('update:selectedIds', []);
  emit('log', '主界面', '切换分组', g);
}

function sortBy(key: keyof ShellSummary) {
  if (sortKey.value === key) {
    sortAsc.value = !sortAsc.value;
  } else {
    sortKey.value = key;
    sortAsc.value = true;
  }
}

function sortGlyph(key: keyof ShellSummary): string {
  if (sortKey.value !== key) return '';
  return sortAsc.value ? '▲' : '▼';
}

function isSelected(id: string): boolean {
  return props.selectedIds.includes(id);
}

const allVisibleSelected = computed(
  () => sortedRows.value.length > 0 && sortedRows.value.every((r) => isSelected(r.id))
);

function toggleSelectAll() {
  if (allVisibleSelected.value) {
    emit('update:selectedIds', []);
  } else {
    emit('update:selectedIds', sortedRows.value.map((r) => r.id));
  }
}

function toggleSingle(id: string) {
  const next = new Set(props.selectedIds);
  if (next.has(id)) next.delete(id);
  else next.add(id);
  emit('update:selectedIds', Array.from(next));
}

function onRowClick(s: ShellSummary, idx: number, ev: MouseEvent) {
  if (ev.shiftKey && lastClickedIndex.value >= 0) {
    const start = Math.min(lastClickedIndex.value, idx);
    const end = Math.max(lastClickedIndex.value, idx);
    const rangeIds = sortedRows.value.slice(start, end + 1).map((r) => r.id);
    emit('update:selectedIds', rangeIds);
  } else if (ev.ctrlKey || ev.metaKey) {
    toggleSingle(s.id);
    lastClickedIndex.value = idx;
  } else {
    emit('update:selectedIds', [s.id]);
    lastClickedIndex.value = idx;
  }
}

function onRowContextMenu(s: ShellSummary, ev: MouseEvent) {
  if (!isSelected(s.id)) {
    emit('update:selectedIds', [s.id]);
  }
  showContextMenu(ev.clientX, ev.clientY);
}

function onEmptyContextMenu(ev: MouseEvent) {
  emit('update:selectedIds', []);
  showContextMenu(ev.clientX, ev.clientY);
}

function showContextMenu(x: number, y: number) {
  const maxX = window.innerWidth - 220;
  const maxY = window.innerHeight - 250;
  ctxMenu.x = Math.max(4, Math.min(x, maxX));
  ctxMenu.y = Math.max(4, Math.min(y, maxY));
  ctxMenu.visible = true;
}

function closeContextMenu() {
  ctxMenu.visible = false;
}

async function ctxAction(action: string) {
  closeContextMenu();
  const ids = props.selectedIds;
  if (action === 'interact' && ids[0]) {
    emit('open-shell', ids[0], false);
  } else if (action === 'interactCache' && ids[0]) {
    emit('open-shell', ids[0], true);
  } else if (action === 'edit' && ids[0]) {
    emit('edit-shell', ids[0]);
  } else if (action === 'remove' && ids.length > 0) {
    emit('delete-shells', [...ids]);
  } else if (action === 'shareLinks' && ids.length > 0) {
    emit('share-links', [...ids]);
  } else if (action === 'copySelected' && ids.length > 0) {
    const rows = sortedRows.value
      .filter((r) => ids.includes(r.id))
      .map((r) => [r.id, r.url, r.payload, r.cryption, r.proxyType, r.remark, r.createTime, r.location || ''].join('\t'))
      .join('\n');
    try {
      await navigator.clipboard.writeText(rows);
      emit('log', '主界面', '复制选中', `已复制 ${ids.length} 条记录到剪贴板`, 'ok');
    } catch {
      emit('log', '主界面', '复制选中', rows);
    }
  } else if (action === 'refresh') {
    emit('refresh');
  }
}

function createGroup() {
  const name = window.prompt('输入新建分组名（如 /prod/web）:', '/');
  if (!name || !name.trim() || name.trim() === '/') return;
  emit('add-group', name.trim());
}

function renameGroup() {
  const g = props.selectedGroup;
  if (!g || g === '/') return;
  const next = window.prompt(`重命名分组 ${g}:`, g);
  if (!next || !next.trim() || next.trim() === g) return;
  emit('rename-group', g, next.trim());
}

function removeGroup() {
  const g = props.selectedGroup;
  if (!g || g === '/') return;
  if (!window.confirm(`确认删除分组 ${g}？（该组下 Shell 将移回根分组 /）`)) return;
  emit('delete-group', g);
}

// Splitters
function startDragLeft(ev: MouseEvent) {
  const startX = ev.clientX;
  const orig = leftWidth.value;
  const onMove = (m: MouseEvent) => {
    leftWidth.value = Math.max(120, Math.min(360, orig + (m.clientX - startX)));
  };
  const onUp = () => {
    window.removeEventListener('mousemove', onMove);
    window.removeEventListener('mouseup', onUp);
  };
  window.addEventListener('mousemove', onMove);
  window.addEventListener('mouseup', onUp);
}

function startDragVertical(ev: MouseEvent) {
  const box = rootRef.value;
  if (!box) return;
  const rect = box.getBoundingClientRect();
  const onMove = (m: MouseEvent) => {
    const pct = ((m.clientY - rect.top) / rect.height) * 100;
    topSplitPct.value = Math.max(30, Math.min(88, Math.round(pct)));
  };
  const onUp = () => {
    window.removeEventListener('mousemove', onMove);
    window.removeEventListener('mouseup', onUp);
  };
  window.addEventListener('mousemove', onMove);
  window.addEventListener('mouseup', onUp);
}

function onKeyDown(e: KeyboardEvent) {
  if (!isElementVisible(rootRef.value)) return;
  if (e.key === 'Escape' && ctxMenu.visible) {
    closeContextMenu();
    return;
  }
  if (hasOpenModal()) return;

  const ctrl = e.ctrlKey || e.metaKey;
  if (ctrl && e.key.toLowerCase() === 'f') {
    e.preventDefault();
    filterInputRef.value?.focus();
    return;
  }
  if (isEditableTarget(e.target)) return;

  if (ctrl && e.key.toLowerCase() === 'a') {
    if (sortedRows.value.length > 0) {
      e.preventDefault();
      emit('update:selectedIds', sortedRows.value.map((r) => r.id));
      emit('log', '快捷键', 'Ctrl+A', `全选当前可见 ${sortedRows.value.length} 条记录`, 'info');
    }
    return;
  }
  if (ctrl && e.key.toLowerCase() === 'c') {
    const selText = window.getSelection()?.toString() || '';
    if (!selText && props.selectedIds.length > 0) {
      e.preventDefault();
      ctxAction('copySelected');
      emit('log', '快捷键', 'Ctrl+C', `复制选中 ${props.selectedIds.length} 条 Shell`, 'ok');
    }
    return;
  }
  if (ctrl && e.key.toLowerCase() === 'v') {
    e.preventDefault();
    emit('quick-action', 'importLink');
    emit('log', '快捷键', 'Ctrl+V', '打开分享链接导入窗口', 'info');
    return;
  }
  if (!ctrl && e.key === 'Enter') {
    if (props.selectedIds.length === 1) {
      e.preventDefault();
      emit('open-shell', props.selectedIds[0], false);
    } else if (props.selectedIds.length > 1) {
      e.preventDefault();
      emit('log', '快捷键', 'Enter', `当前选中 ${props.selectedIds.length} 条，Enter 只能打开一条（删除请按 Delete / Backspace）`, 'warn');
    }
    return;
  }
  if (!ctrl && (e.key === 'Delete' || e.key === 'Backspace')) {
    if (props.selectedIds.length > 0) {
      e.preventDefault();
      emit('log', '快捷键', 'Delete', `删除选中的 ${props.selectedIds.length} 条 Shell`, 'warn');
      emit('delete-shells', [...props.selectedIds]);
    }
  }
}

onMounted(() => window.addEventListener('keydown', onKeyDown));
onUnmounted(() => window.removeEventListener('keydown', onKeyDown));
</script>

<style scoped>
.desktop-main {
  height: 100%;
  display: flex;
  flex-direction: column;
  overflow: hidden;
  position: relative;
}

.top-split {
  display: flex;
  min-height: 0;
  overflow: hidden;
}

.left-rail {
  flex-shrink: 0;
  display: flex;
  flex-direction: column;
  background: var(--bg-panel);
  border-right: 1px solid var(--border);
  overflow: hidden;
}

.rail-section-title {
  padding: 5px 8px;
  font-size: 11.5px;
  font-weight: 600;
  color: var(--text-muted);
  background: var(--bg-elevated);
  border-bottom: 1px solid var(--border);
}

.group-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  border-top: 1px solid var(--border);
}

.group-btns {
  display: flex;
  gap: 2px;
}

.icon-btn {
  padding: 0 5px;
  font-size: 12px;
  line-height: 16px;
  border-radius: 3px;
}

.kind-list,
.group-list {
  display: flex;
  flex-direction: column;
  padding: 3px;
  gap: 1px;
  overflow: auto;
}

.kind-list {
  flex-shrink: 0;
}

.group-list {
  flex: 1;
}

.kind-item,
.group-item {
  width: 100%;
  justify-content: flex-start;
  border: none;
  background: transparent;
  padding: 4px 7px;
  border-radius: 4px;
  font-size: 12.5px;
  font-weight: 400;
  text-align: left;
}

.kind-item:hover,
.group-item:hover {
  background: var(--bg-hover);
}

.kind-item.active,
.group-item.active {
  background: var(--gsl-sel-bg);
  color: var(--gsl-sel-fg);
}

.kind-item .cnt,
.group-item .cnt {
  margin-left: auto;
  font-size: 11px;
  opacity: 0.8;
}

.v-splitter {
  width: 4px;
  cursor: col-resize;
  background: var(--bg-elevated);
  border-right: 1px solid var(--border);
  flex-shrink: 0;
}

.v-splitter:hover {
  background: var(--accent);
}

.h-splitter {
  height: 4px;
  cursor: row-resize;
  background: var(--bg-elevated);
  border-top: 1px solid var(--border);
  border-bottom: 1px solid var(--border);
  flex-shrink: 0;
}

.h-splitter:hover {
  background: var(--accent);
}

.table-pane {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}

.quick-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 4px 8px;
  background: var(--bg-elevated);
  border-bottom: 1px solid var(--border);
}

.quick-left {
  display: flex;
  align-items: center;
  gap: 6px;
  flex: 1;
  max-width: 480px;
}

.quick-input {
  flex: 1;
  padding: 2px 7px !important;
  font-size: 12px;
}

.quick-right {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.quick-shortcuts {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding-right: 6px;
  border-right: 1px solid var(--border);
}

.sel-hint {
  font-size: 11.5px;
  color: var(--text-muted);
}

.table-scroll {
  flex: 1;
  border: none;
}

.col-chk {
  width: 28px;
  text-align: center;
}

.id-col {
  width: 118px;
  min-width: 110px;
  max-width: 132px;
}

.id-cell {
  display: flex;
  align-items: center;
  gap: 6px;
  width: 100%;
  overflow: hidden;
}

.url-cell {
  max-width: 320px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.remark-cell {
  max-width: 180px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.muted-cell {
  white-space: nowrap;
  font-size: 11.5px;
}

.loc-cell {
  white-space: nowrap;
}

.empty-td {
  text-align: center;
  padding: 28px 12px !important;
  color: var(--text-muted);
}

.log-panel {
  flex: 1;
  min-height: 90px;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}

.log-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 3px 10px;
  border-bottom: 1px solid var(--border);
  flex-shrink: 0;
}

.log-title {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
}

.log-body {
  flex: 1;
  overflow: auto;
  background: var(--gsl-log-bg);
  color: var(--gsl-log-fg);
  padding: 6px 10px;
  font-size: 12px;
  line-height: 1.5;
}

.log-empty {
  color: #64748b;
}

.log-line {
  white-space: pre-wrap;
  word-break: break-all;
}

.log-line .l-time {
  color: #64748b;
  margin-right: 6px;
}

.log-line .l-src {
  color: #60a5fa;
  margin-right: 6px;
}

.log-line.ok .l-act {
  color: #4ade80;
}

.log-line.warn .l-act {
  color: #fbbf24;
}

.log-line.err .l-act {
  color: #f87171;
}

.ctx-menu {
  position: fixed;
  z-index: 9999;
  min-width: 210px;
  background: var(--bg-panel);
  border: 1px solid var(--border-strong);
  border-radius: 6px;
  box-shadow: 0 10px 30px rgba(15, 23, 42, 0.22);
  padding: 4px;
  display: flex;
  flex-direction: column;
}

.ctx-item {
  border: none;
  background: transparent;
  justify-content: flex-start;
  padding: 5px 10px;
  border-radius: 4px;
  font-size: 12.5px;
  font-weight: 400;
  gap: 8px;
}

.ctx-item:hover:not(:disabled) {
  background: var(--gsl-sel-bg);
  color: var(--gsl-sel-fg);
}

.ctx-item.danger-item:hover:not(:disabled) {
  background: var(--danger);
  color: #fff;
}

.ctx-sep {
  height: 1px;
  background: var(--border);
  margin: 3px 6px;
}
</style>
