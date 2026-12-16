<template>
  <div ref="rootRef" class="fm-wrap" @click="ctx.visible = false">
    <div v-if="err" class="error-banner">{{ err }}</div>
    <div v-if="notice" class="badge ok" style="align-self:flex-start;">{{ notice }}</div>

    <!-- Split Pane matching ShellFileManager jSplitPane1 -->
    <div class="fm-split">
      <!-- Left: Hierarchical Disk/Directory Tree (fileDataTree) -->
      <aside class="fm-tree-pane">
        <div class="pane-head">
          <span>Disk 目录树</span>
          <button type="button" class="sm" title="刷新根目录" @click="loadRootsAndInitial">刷新</button>
        </div>
        <div class="tree-scroll">
          <div class="tree-root-lbl">
            <DesktopIcons name="file" :size="13" />
            <span>Disk</span>
          </div>
          <div
            v-for="node in visibleTreeNodes"
            :key="normKey(node.path)"
            class="tree-node mono"
            :class="{ active: samePath(currentPath, node.path) }"
            :style="{ paddingLeft: (node.depth * 14 + 8) + 'px' }"
            :title="node.path"
            @click="navigate(node.path)"
          >
            <span class="chevron" @click.stop="toggleExpand(node.path)">
              {{ node.hasChildren ? (expandedDirs[normKey(node.path)] ? '▾' : '▸') : '·' }}
            </span>
            <span class="f-ico">📁</span>
            <span class="truncate">{{ node.label }}</span>
          </div>
          <div v-if="visibleTreeNodes.length === 0" class="tree-empty">暂无目录节点</div>
        </div>
      </aside>

      <!-- Right: jSplitPane3 (dirField top + jSplitPane2 dataView/rsFile + bottom toolsPanel) -->
      <section class="fm-right-pane">
        <!-- dirPanel + filter -->
        <div class="fm-dirbar">
          <button type="button" class="sm" title="上级目录" @click="goUp">↑ 上级</button>
          <input
            v-model="pathInput"
            type="text"
            class="mono path-input"
            placeholder="输入远程目录路径后按 Enter..."
            @keydown.enter="navigate(pathInput)"
          />
          <button type="button" class="sm primary" @click="navigate(pathInput)">跳转</button>
          <button type="button" class="sm" @click="navigate(currentPath)">刷新</button>
          <input
            ref="filterInputRef"
            v-model="rowFilter"
            type="text"
            class="filter-input"
            placeholder="过滤文件 (Ctrl+F)..."
          />
        </div>

        <!-- jSplitPane2 TitledBorder header matching TITLED_FORMAT -->
        <div class="fm-titled-bar">
          <span class="mono">
            当前目录共有: {{ summary.files }} 个文件 {{ summary.dirs }} 个文件夹 总大小: {{ humanSize(summary.totalSize) }}
          </span>
          <div style="display:flex;gap:6px;align-items:center;">
            <span v-if="loading" class="badge accent">加载中...</span>
            <button v-if="notepadTabs.length > 0 && viewMode !== 'notepad'" type="button" class="sm" @click="viewMode = 'notepad'">
              Godzilla-Notepad ({{ notepadTabs.length }})
            </button>
          </div>
        </div>

        <!-- Card 1: DataView table (with drag-and-drop upload TransferHandler) -->
        <div
          v-if="viewMode === 'list'"
          class="fm-table-box"
          :class="{ dragover: isDragOver }"
          @dragover.prevent="isDragOver = true"
          @dragleave.prevent="isDragOver = false"
          @drop.prevent="onDropUpload"
        >
          <table class="data-table">
            <thead>
              <tr>
                <th style="width:32px;text-align:center;">图标</th>
                <th @click="setSort('name')">名称 {{ sortGlyph('name') }}</th>
                <th style="width:68px;" @click="setSort('type')">类型 {{ sortGlyph('type') }}</th>
                <th style="width:152px;" @click="setSort('lastModified')">最后修改时间 {{ sortGlyph('lastModified') }}</th>
                <th style="width:94px;" @click="setSort('size')">大小 {{ sortGlyph('size') }}</th>
                <th style="width:105px;">权限</th>
              </tr>
            </thead>
            <tbody>
              <tr
                v-for="item in sortedFilteredItems"
                :key="item.path"
                :class="{ selected: selected?.path === item.path }"
                @click="selected = item"
                @dblclick="onDoubleClick(item)"
                @contextmenu.prevent.stop="openCtxMenu(item, $event)"
              >
                <td style="text-align:center;">{{ extIcon(item) }}</td>
                <td class="mono name-cell" :title="item.path">{{ item.name }}</td>
                <td class="mono">{{ item.isDirectory ? 'dir' : 'file' }}</td>
                <td class="mono muted-cell">{{ item.lastModified }}</td>
                <td class="mono">{{ item.isDirectory ? '-' : humanSize(item.size) }}</td>
                <td class="mono">{{ item.permission || '-' }}</td>
              </tr>
              <tr v-if="sortedFilteredItems.length === 0">
                <td colspan="6" class="empty-td">
                  {{ loading ? '正在读取远程目录...' : '目录为空或无匹配项（可直接拖拽本地文件到此处上传）' }}
                </td>
              </tr>
            </tbody>
          </table>
          <div v-if="isDragOver" class="drop-hint">松开鼠标上传到: {{ currentPath }}</div>
        </div>

        <!-- Card 2: Inline ShellRSFilePanel -->
        <div v-else-if="viewMode === 'rsFile'" class="fm-editor-card">
          <div class="editor-top">
            <input type="text" readonly class="mono" :value="inlineEditor.path" style="flex:1;" />
            <select v-model="inlineEditor.encoding">
              <option v-for="enc in encodingOptions" :key="enc" :value="enc">{{ enc }}</option>
            </select>
            <button type="button" class="sm primary" @click="saveInlineFile">保存</button>
            <button type="button" class="sm" @click="reloadInlineFile">刷新</button>
            <button type="button" class="sm" title="将当前文件内容发送到右侧 AI作战" @click="sendFileSnippetToAi(inlineEditor.path, inlineEditor.content)">发送到 AI</button>
            <button type="button" class="sm" @click="openInNotepad(inlineEditor.path, inlineEditor.encoding)">多标签打开</button>
            <button type="button" class="sm" @click="viewMode = 'list'">返回</button>
          </div>
          <div style="flex:1;min-height:0;">
            <MonacoCodeEditor v-model="inlineEditor.content" :language="guessLang(inlineEditor.path)" height="100%" />
          </div>
        </div>

        <!-- Card 3: EditFileFrame (Godzilla-Notepad Multi-Tab Editor) -->
        <div v-else class="fm-editor-card">
          <div class="notepad-tabs">
            <div
              v-for="t in notepadTabs"
              :key="t.path"
              class="np-tab"
              :class="{ active: activeNotepadPath === t.path }"
              @click="activeNotepadPath = t.path"
            >
              <span class="mono truncate" style="max-width:160px;">{{ baseName(t.path) }}</span>
              <span v-if="t.dirty" class="dirty-dot">*</span>
              <button type="button" class="np-close" @click.stop="closeNotepadTab(t.path)">×</button>
            </div>
            <div style="flex:1;"></div>
            <button type="button" class="sm" @click="viewMode = 'list'">返回文件列表</button>
          </div>
          <template v-if="activeNotepadTab">
            <div class="editor-top">
              <span class="mono truncate" style="flex:1;font-size:12px;">{{ activeNotepadTab.path }}</span>
              <select v-model="activeNotepadTab.encoding">
                <option v-for="enc in encodingOptions" :key="enc" :value="enc">{{ enc }}</option>
              </select>
              <button type="button" class="sm primary" @click="saveNotepadTab(activeNotepadTab)">保存</button>
              <button type="button" class="sm" @click="reloadNotepadTab(activeNotepadTab)">刷新</button>
              <button type="button" class="sm" title="将当前标签页内容发送到右侧 AI作战" @click="sendFileSnippetToAi(activeNotepadTab.path, activeNotepadTab.content)">发送到 AI</button>
            </div>
            <div style="flex:1;min-height:0;">
              <MonacoCodeEditor v-model="activeNotepadTab.content" :language="guessLang(activeNotepadTab.path)" height="100%" @update:model-value="activeNotepadTab.dirty = true" />
            </div>
          </template>
        </div>

        <!-- HttpProgressBar strip -->
        <div v-if="transfer.active" class="progress-bar-wrap">
          <span class="mono" style="font-size:11.5px;">{{ transfer.label }}</span>
          <div class="progress-track"><div class="progress-fill" :style="{ width: transfer.pct + '%' }"></div></div>
          <span class="mono" style="font-size:11.5px;">{{ transfer.pct }}%</span>
        </div>

        <!-- Bottom Desktop toolsPanel (14 buttons matching ShellFileManager) -->
        <div class="fm-tools-bar">
          <label class="tool-btn">
            上传<input type="file" style="display:none;" @change="onFileUpload($event, false)" />
          </label>
          <button type="button" class="tool-btn" :disabled="!selected" @click="openPathOp('move')">移动</button>
          <button type="button" class="tool-btn" @click="navigate(currentPath)">刷新</button>
          <button type="button" class="tool-btn" :disabled="!selected" @click="openPathOp('copy')">复制</button>
          <button type="button" class="tool-btn" :disabled="!selected" @click="copyPath()">复制绝对路径</button>
          <button type="button" class="tool-btn danger" :disabled="!selected" @click="deleteItem()">删除文件</button>
          <button type="button" class="tool-btn" @click="createNew('file')">新建文件</button>
          <button type="button" class="tool-btn" @click="createNew('dir')">新建文件夹</button>
          <button type="button" class="tool-btn" :disabled="!selected || selected.isDirectory" @click="downloadFile(selected)">下载</button>
          <button type="button" class="tool-btn" :disabled="!selected" @click="openFileAttr(selected)">文件属性</button>
          <button type="button" class="tool-btn" @click="openRemoteDown()">远程下载</button>
          <button type="button" class="tool-btn" :disabled="!selected || selected.isDirectory" @click="executeItem(selected)">执行</button>
          <label class="tool-btn">
            大文件上传<input type="file" style="display:none;" @change="onFileUpload($event, true)" />
          </label>
          <button type="button" class="tool-btn" :disabled="!selected || selected.isDirectory" @click="downloadFile(selected)">大文件下载</button>
        </div>
      </section>
    </div>

    <!-- Right-Click Context Menu matching ShellFileManager dataView.getRightClickMenu() -->
    <div
      v-if="ctx.visible && ctx.item"
      class="ctx-menu"
      :style="{ left: ctx.x + 'px', top: ctx.y + 'px' }"
      @click.stop
    >
      <template v-if="!ctx.item.isDirectory">
        <button type="button" class="ctx-item" @click="ctx.visible = false; openInlineEdit(ctx.item.path)">在当前窗口编辑文件</button>
        <button type="button" class="ctx-item" @click="ctx.visible = false; openInNotepad(ctx.item.path)">在编辑器编辑此文件 (Notepad)</button>
        <button type="button" class="ctx-item" @click="ctx.visible = false; sendPathToAi(ctx.item.path)">发送文件路径到 AI</button>
        <button v-if="isImageFile(ctx.item.name)" type="button" class="ctx-item" @click="ctx.visible = false; openImagePreview(ctx.item)">在新窗口显示图片</button>
        <div class="menu-sep"></div>
      </template>
      <button v-if="ctx.item.isDirectory" type="button" class="ctx-item" @click="ctx.visible = false; navigate(ctx.item.path)">打开目录</button>
      <button v-if="!ctx.item.isDirectory" type="button" class="ctx-item" @click="ctx.visible = false; downloadFile(ctx.item)">下载 / 大文件下载</button>
      <button type="button" class="ctx-item" @click="ctx.visible = false; openPathOp('move', ctx.item)">移动 / 重命名</button>
      <button type="button" class="ctx-item" @click="ctx.visible = false; openPathOp('copy', ctx.item)">复制</button>
      <button type="button" class="ctx-item" @click="ctx.visible = false; copyPath(ctx.item)">复制绝对路径</button>
      <button type="button" class="ctx-item" @click="ctx.visible = false; copyRowText(ctx.item)">复制选中行</button>
      <button type="button" class="ctx-item" @click="ctx.visible = false; exportListingCsv()">导出目录列表 (CSV)</button>
      <div class="menu-sep"></div>
      <button type="button" class="ctx-item" @click="ctx.visible = false; openFileAttr(ctx.item)">文件属性 (FileAtt)</button>
      <button v-if="!ctx.item.isDirectory" type="button" class="ctx-item" @click="ctx.visible = false; executeItem(ctx.item)">执行文件</button>
      <button type="button" class="ctx-item" @click="ctx.visible = false; createNew('file')">新建文件</button>
      <button type="button" class="ctx-item" @click="ctx.visible = false; createNew('dir')">新建文件夹</button>
      <div class="menu-sep"></div>
      <button type="button" class="ctx-item danger" @click="ctx.visible = false; deleteItem(ctx.item)">删除文件</button>
    </div>

    <!-- Modal 1: FileAtt (文件属性: 权限 / 时间戳) -->
    <dialog ref="attrDialogRef">
      <div class="dialog-head">
        <h2>FileAttr — 文件属性</h2>
        <button type="button" class="sm" @click="attrDialogRef?.close()">关闭</button>
      </div>
      <div class="dialog-body" style="display:flex;flex-direction:column;gap:10px;">
        <div class="field">
          <label>文件路径</label>
          <input type="text" readonly class="mono" :value="attrForm.path" />
        </div>
        <div class="field">
          <label>文件权限 (chmod / fileBasicAttr)</label>
          <div style="display:flex;gap:8px;">
            <input v-model="attrForm.perm" type="text" class="mono" style="flex:1;" placeholder="如 0755" />
            <button type="button" class="primary sm" @click="applyFileAttr('fileBasicAttr')">修改权限</button>
          </div>
        </div>
        <div class="field">
          <label>文件修改时间 (yyyy-MM-dd HH:mm:ss)</label>
          <div style="display:flex;gap:8px;">
            <input v-model="attrForm.time" type="text" class="mono" style="flex:1;" placeholder="2026-01-01 12:00:00" />
            <button type="button" class="primary sm" @click="applyFileAttr('fileTimeAttr')">修改时间</button>
          </div>
        </div>
      </div>
    </dialog>

    <!-- Modal 2: Move / Copy / RemoteDownload (FileDialog2) -->
    <dialog ref="opDialogRef">
      <div class="dialog-head">
        <h2>{{ opForm.mode === 'move' ? '移动 / 重命名' : (opForm.mode === 'copy' ? '复制文件' : '远程 URL 下载') }}</h2>
        <button type="button" class="sm" @click="opDialogRef?.close()">取消</button>
      </div>
      <form class="dialog-body" style="display:flex;flex-direction:column;gap:10px;" @submit.prevent="submitPathOp">
        <div class="field">
          <label>{{ opForm.mode === 'remote' ? '远程 URL *' : '源路径 *' }}</label>
          <input v-model="opForm.src" type="text" class="mono" required />
        </div>
        <div class="field">
          <label>{{ opForm.mode === 'remote' ? '保存路径 *' : '目标路径 *' }}</label>
          <input v-model="opForm.dest" type="text" class="mono" required />
        </div>
        <div class="dialog-foot" style="margin:6px -14px -14px;">
          <button type="button" @click="opDialogRef?.close()">取消</button>
          <button type="submit" class="primary">确定</button>
        </div>
      </form>
    </dialog>

    <!-- Modal 3: ImageShowFrame -->
    <dialog ref="imgDialogRef" class="dialog-wide" @close="closeImagePreview">
      <div class="dialog-head">
        <h2>图片预览 — {{ imgPreview.name }}</h2>
        <button type="button" class="sm" @click="imgDialogRef?.close()">关闭</button>
      </div>
      <div class="dialog-body" style="display:flex;justify-content:center;align-items:center;min-height:280px;background:#0f172a;">
        <img v-if="imgPreview.url" :src="imgPreview.url" :alt="imgPreview.name" style="max-width:100%;max-height:70vh;object-fit:contain;" />
        <span v-else style="color:#cbd5e1;">正在加载图片...</span>
      </div>
    </dialog>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, reactive, ref, watch } from 'vue';
import { apiRequest } from '../api/client';
import DesktopIcons from './DesktopIcons.vue';
import MonacoCodeEditor from './MonacoCodeEditor.vue';
import { useRightDrawer } from '../drawer/useRightDrawer';
import { hasOpenModal, isEditableTarget, isElementVisible } from '../utils/shortcuts';
import type { FileEntry } from '../types';

const props = defineProps<{ shellId: string; encodings?: string[] }>();

const rightDrawer = useRightDrawer();

function sendFileSnippetToAi(filePath: string, content: string) {
  const sel = window.getSelection?.()?.toString().trim() || '';
  const body = sel || content || '';
  const name = filePath.split(/[/\\]/).pop() || filePath;
  rightDrawer.open('ai-harness', {
    shellId: props.shellId,
    snippet: {
      shellId: props.shellId,
      source: 'file',
      label: sel ? `${name} 选中片段` : `文件: ${name}`,
      path: filePath,
      content: body
    }
  });
}

function sendPathToAi(filePath: string) {
  const name = filePath.split(/[/\\]/).pop() || filePath;
  rightDrawer.open('ai-harness', {
    shellId: props.shellId,
    snippet: {
      shellId: props.shellId,
      source: 'file',
      label: `路径: ${name}`,
      path: filePath,
      content: `请检查目标路径: ${filePath}`
    }
  });
}

const rootRef = ref<HTMLElement | null>(null);

const roots = ref<string[]>([]);
const isWindows = ref(false);
const currentPath = ref('');
const pathInput = ref('');
const items = ref<FileEntry[]>([]);
const selected = ref<FileEntry | null>(null);
const loading = ref(false);
const err = ref('');
const notice = ref('');
const rowFilter = ref('');
const filterInputRef = ref<HTMLInputElement | null>(null);
const isDragOver = ref(false);

const sortKey = ref<'name' | 'type' | 'lastModified' | 'size'>('name');
const sortAsc = ref(true);

const viewMode = ref<'list' | 'rsFile' | 'notepad'>('list');
const inlineEditor = reactive({ path: '', encoding: 'Auto', content: '' });

interface NotepadTab {
  path: string;
  encoding: string;
  content: string;
  dirty: boolean;
}
const notepadTabs = ref<NotepadTab[]>([]);
const activeNotepadPath = ref('');
const activeNotepadTab = computed(() => notepadTabs.value.find((t) => t.path === activeNotepadPath.value) || null);

// Left Directory Tree state (root -> subdirs discovered on navigation)
const treeChildren = reactive<Record<string, string[]>>({});
const expandedDirs = reactive<Record<string, boolean>>({});

const ctx = reactive<{ visible: boolean; x: number; y: number; item: FileEntry | null }>({
  visible: false, x: 0, y: 0, item: null
});
const transfer = reactive({ active: false, label: '', pct: 0 });

const attrDialogRef = ref<HTMLDialogElement | null>(null);
const attrForm = reactive({ path: '', perm: '', time: '' });

const opDialogRef = ref<HTMLDialogElement | null>(null);
const opForm = reactive<{ mode: 'move' | 'copy' | 'remote'; src: string; dest: string }>({ mode: 'move', src: '', dest: '' });

const imgDialogRef = ref<HTMLDialogElement | null>(null);
const imgPreview = reactive({ name: '', url: '' });

const encodingOptions = computed(() =>
  props.encodings && props.encodings.length > 0
    ? props.encodings
    : ['Auto', 'UTF-8', 'GBK', 'GB2312', 'BIG5', 'GB18030', 'ISO-8859-1']
);

const summary = computed(() => {
  let files = 0;
  let dirs = 0;
  let totalSize = 0;
  for (const it of items.value) {
    if (it.isDirectory) dirs++;
    else {
      files++;
      totalSize += Number(it.size) || 0;
    }
  }
  return { files, dirs, totalSize };
});

function normalizePath(raw: string): string {
  const s = (raw || '').trim();
  if (!s) return s;
  const winStyle = isWindows.value || /^[A-Za-z]:(?:[/\\]|$)/.test(s) || s.startsWith('\\\\');
  if (winStyle) {
    let out = s.replace(/\//g, '\\').replace(/\\{2,}/g, '\\');
    if (s.startsWith('\\\\')) out = '\\' + out;
    if (/^[A-Za-z]:$/.test(out)) return `${out}\\`;
    if (/^[A-Za-z]:\\$/.test(out)) return out;
    return out.replace(/\\+$/, '');
  }
  const posix = s.replace(/\/{2,}/g, '/');
  return posix.length > 1 ? posix.replace(/\/+$/, '') : posix;
}

function normKey(p: string): string {
  const n = normalizePath(p);
  return isWindows.value || /^[A-Za-z]:/.test(n) || n.startsWith('\\\\') ? n.toLowerCase() : n;
}

function samePath(a: string, b: string): boolean {
  return Boolean(a && b) && normKey(a) === normKey(b);
}

function baseName(p: string): string {
  const s = p.replace(/[\\/]+$/, '');
  const idx = Math.max(s.lastIndexOf('/'), s.lastIndexOf('\\'));
  return idx >= 0 ? s.slice(idx + 1) || s : s;
}

function joinPath(dir: string, name: string): string {
  const d = normalizePath(dir);
  const sep = isWindows.value || /^[A-Za-z]:/.test(d) ? '\\' : '/';
  if (!d) return name;
  return d.endsWith('/') || d.endsWith('\\') ? `${d}${name}` : `${d}${sep}${name}`;
}

function pushUniqueChild(parentPath: string, childPath: string) {
  const pk = normKey(parentPath);
  const cp = normalizePath(childPath);
  const ck = normKey(cp);
  if (!pk || !ck || pk === ck) return;
  const list = treeChildren[pk] || [];
  if (!list.some((x) => normKey(x) === ck)) {
    list.push(cp);
    list.sort((a, b) => a.localeCompare(b, undefined, { sensitivity: 'base' }));
    treeChildren[pk] = list;
  }
}

function ensureAncestorsInTree(dirPath: string) {
  const p = normalizePath(dirPath);
  if (!p) return;
  const driveMatch = p.match(/^([A-Za-z]:\\)(.*)$/);
  if (driveMatch) {
    const driveRoot = driveMatch[1];
    if (!roots.value.some((r) => samePath(r, driveRoot))) {
      roots.value = [...roots.value, driveRoot];
    }
    const segs = driveMatch[2].split('\\').filter(Boolean);
    let cur = driveRoot;
    expandedDirs[normKey(cur)] = true;
    for (const seg of segs) {
      const next = joinPath(cur, seg);
      pushUniqueChild(cur, next);
      expandedDirs[normKey(cur)] = true;
      cur = next;
    }
    return;
  }
  if (p.startsWith('/')) {
    if (!roots.value.some((r) => samePath(r, '/'))) {
      roots.value = ['/', ...roots.value];
    }
    const segs = p.split('/').filter(Boolean);
    let cur = '/';
    expandedDirs['/'] = true;
    for (const seg of segs) {
      const next = cur === '/' ? `/${seg}` : `${cur}/${seg}`;
      pushUniqueChild(cur, next);
      expandedDirs[normKey(cur)] = true;
      cur = next;
    }
  }
}

function addTreeNotes(parentPath: string, childDirs: string[]) {
  const p = normalizePath(parentPath);
  if (!p) return;
  ensureAncestorsInTree(p);
  const k = normKey(p);
  const existing = new Set((treeChildren[k] || []).map(normKey));
  const next = [...(treeChildren[k] || [])];
  for (const cd of childDirs) {
    const nc = normalizePath(cd);
    if (nc && !samePath(nc, p) && !existing.has(normKey(nc))) {
      next.push(nc);
      existing.add(normKey(nc));
    }
  }
  next.sort((a, b) => a.localeCompare(b, undefined, { sensitivity: 'base' }));
  treeChildren[k] = next;
  expandedDirs[k] = true;
}

const visibleTreeNodes = computed(() => {
  const out: Array<{ path: string; label: string; depth: number; hasChildren: boolean }> = [];
  const visited = new Set<string>();
  function walk(path: string, depth: number, labelOverride?: string) {
    const k = normKey(path);
    if (!k || visited.has(k)) return;
    visited.add(k);
    const kids = treeChildren[k] || [];
    out.push({
      path,
      label: labelOverride || baseName(path) || path,
      depth,
      hasChildren: kids.length > 0
    });
    if (expandedDirs[k]) {
      for (const c of kids) walk(c, depth + 1);
    }
  }
  for (const r of roots.value) {
    const nr = normalizePath(r);
    walk(nr, 0, nr);
  }
  return out;
});

function toggleExpand(path: string) {
  const k = normKey(path);
  const nextState = !expandedDirs[k];
  expandedDirs[k] = nextState;
  if (nextState && !(treeChildren[k] && treeChildren[k].length > 0)) {
    navigate(path);
  }
}

const sortedFilteredItems = computed(() => {
  const q = rowFilter.value.trim().toLowerCase();
  let list = q ? items.value.filter((it) => it.name.toLowerCase().includes(q)) : [...items.value];
  const dirMul = sortAsc.value ? 1 : -1;
  list.sort((a, b) => {
    if (a.isDirectory !== b.isDirectory && sortKey.value !== 'type') {
      return a.isDirectory ? -1 : 1;
    }
    if (sortKey.value === 'size') {
      return ((a.size || 0) - (b.size || 0)) * dirMul;
    }
    if (sortKey.value === 'lastModified') {
      return (a.lastModified || '').localeCompare(b.lastModified || '') * dirMul;
    }
    if (sortKey.value === 'type') {
      const ta = a.isDirectory ? 'dir' : 'file';
      const tb = b.isDirectory ? 'dir' : 'file';
      const c = ta.localeCompare(tb) * dirMul;
      return c !== 0 ? c : a.name.localeCompare(b.name, undefined, { sensitivity: 'base' });
    }
    return a.name.localeCompare(b.name, undefined, { sensitivity: 'base' }) * dirMul;
  });
  return list;
});

function setSort(k: 'name' | 'type' | 'lastModified' | 'size') {
  if (sortKey.value === k) sortAsc.value = !sortAsc.value;
  else {
    sortKey.value = k;
    sortAsc.value = true;
  }
}

function sortGlyph(k: 'name' | 'type' | 'lastModified' | 'size'): string {
  return sortKey.value === k ? (sortAsc.value ? '▲' : '▼') : '';
}

function onKeyDown(e: KeyboardEvent) {
  if (!isElementVisible(rootRef.value)) return;
  if (e.key === 'Escape') {
    ctx.visible = false;
    closeImagePreview();
    return;
  }
  const ctrl = e.ctrlKey || e.metaKey;
  if (ctrl && e.key.toLowerCase() === 'f') {
    const tgt = e.target as HTMLElement | null;
    if (tgt && (tgt.tagName === 'TEXTAREA' || tgt.closest('.monaco-editor'))) {
      return;
    }
    e.preventDefault();
    filterInputRef.value?.focus();
    return;
  }
  if (ctrl && e.key.toLowerCase() === 's') {
    if (viewMode.value === 'rsFile' && inlineEditor.path) {
      e.preventDefault();
      saveInlineFile();
      return;
    }
    if (viewMode.value === 'notepad' && activeNotepadTab.value) {
      e.preventDefault();
      saveNotepadTab(activeNotepadTab.value);
      return;
    }
  }
  if (hasOpenModal() || isEditableTarget(e.target) || viewMode.value !== 'list') return;

  if (e.key === 'Backspace') {
    e.preventDefault();
    goUp();
  } else if (e.key === 'Delete' && selected.value) {
    e.preventDefault();
    deleteItem(selected.value);
  } else if (e.key === 'Enter' && selected.value) {
    e.preventDefault();
    onDoubleClick(selected.value);
  }
}

function onWsEvent(ev: Event) {
  const detail = (ev as CustomEvent<{ type?: string; data?: Record<string, unknown> }>).detail;
  if (!detail?.type || !detail.data) return;
  if (detail.data.shellId !== props.shellId) return;
  if (detail.type === 'upload.progress' || detail.type === 'download.progress') {
    const pct = Number(detail.data.progress ?? 0);
    const verb = detail.type === 'upload.progress' ? '正在上传' : '正在下载';
    transfer.active = pct < 100;
    transfer.pct = pct;
    transfer.label = `${verb}: ${baseName(String(detail.data.remotePath || ''))}`;
  }
}

onMounted(() => {
  window.addEventListener('keydown', onKeyDown);
  window.addEventListener('gsl5:ws-event', onWsEvent);
  loadRootsAndInitial();
});

onUnmounted(() => {
  window.removeEventListener('keydown', onKeyDown);
  window.removeEventListener('gsl5:ws-event', onWsEvent);
  closeImagePreview();
});

watch(() => props.shellId, loadRootsAndInitial);

async function loadRootsAndInitial() {
  err.value = '';
  for (const k of Object.keys(treeChildren)) delete treeChildren[k];
  for (const k of Object.keys(expandedDirs)) delete expandedDirs[k];
  try {
    const r = await apiRequest<{ roots: string[]; currentDir?: string; isWindows?: boolean }>(
      `/api/shells/${encodeURIComponent(props.shellId)}/files/roots`
    );
    isWindows.value = Boolean(r.isWindows);
    roots.value = (r.roots || []).map((x) => normalizePath(x)).filter(Boolean);
    const startDir = normalizePath(r.currentDir || roots.value[0] || '/');
    await navigate(startDir);
  } catch (e) {
    err.value = (e as Error).message;
  }
}

async function navigate(path: string) {
  const target = normalizePath(path);
  if (!target) return;
  loading.value = true;
  err.value = '';
  viewMode.value = 'list';
  try {
    const res = await apiRequest<{ path: string; items: FileEntry[] }>(
      `/api/shells/${encodeURIComponent(props.shellId)}/files?path=${encodeURIComponent(target)}`
    );
    currentPath.value = normalizePath(res.path || target);
    pathInput.value = currentPath.value;
    items.value = res.items || [];
    selected.value = null;
    addTreeNotes(
      currentPath.value,
      items.value.filter((it) => it.isDirectory).map((it) => it.path)
    );
  } catch (e) {
    err.value = (e as Error).message;
  } finally {
    loading.value = false;
  }
}

function goUp() {
  const p = normalizePath(currentPath.value);
  if (!p) return;
  const trimmed = p.replace(/[\\/]+$/, '');
  const idx = Math.max(trimmed.lastIndexOf('/'), trimmed.lastIndexOf('\\'));
  if (idx < 0) return;
  if (isWindows.value) {
    const up = idx === 2 && trimmed[1] === ':' ? `${trimmed.slice(0, 3)}` : trimmed.slice(0, idx);
    navigate(up);
  } else {
    navigate(idx === 0 ? '/' : trimmed.slice(0, idx));
  }
}

function onDoubleClick(item: FileEntry) {
  if (item.isDirectory) {
    navigate(item.path);
  } else if (isImageFile(item.name) && item.size < 3 * 1024 * 1024) {
    openImagePreview(item);
  } else {
    openInlineEdit(item.path);
  }
}

function openCtxMenu(item: FileEntry, ev: MouseEvent) {
  selected.value = item;
  ctx.item = item;
  ctx.x = Math.min(ev.clientX, window.innerWidth - 230);
  ctx.y = Math.min(ev.clientY, window.innerHeight - 360);
  ctx.visible = true;
}

async function openInlineEdit(path: string, enc = 'Auto') {
  err.value = '';
  const target = normalizePath(path);
  try {
    const res = await apiRequest<{ path: string; content: string; truncated?: boolean }>(
      `/api/shells/${encodeURIComponent(props.shellId)}/files/read?path=${encodeURIComponent(target)}&encoding=${encodeURIComponent(enc)}`
    );
    inlineEditor.path = res.path;
    inlineEditor.encoding = enc;
    inlineEditor.content = res.content;
    viewMode.value = 'rsFile';
  } catch (e) {
    err.value = (e as Error).message;
  }
}

async function reloadInlineFile() {
  if (inlineEditor.path) await openInlineEdit(inlineEditor.path, inlineEditor.encoding);
}

async function saveInlineFile() {
  err.value = '';
  try {
    await apiRequest(`/api/shells/${encodeURIComponent(props.shellId)}/files/write`, {
      method: 'POST',
      body: JSON.stringify({ path: inlineEditor.path, content: inlineEditor.content, encoding: inlineEditor.encoding })
    });
    notice.value = `已保存: ${baseName(inlineEditor.path)}`;
    setTimeout(() => { notice.value = ''; }, 2500);
  } catch (e) {
    err.value = (e as Error).message;
  }
}

async function openInNotepad(path: string, enc = 'Auto') {
  err.value = '';
  const target = normalizePath(path);
  const existing = notepadTabs.value.find((t) => samePath(t.path, target));
  if (existing) {
    activeNotepadPath.value = existing.path;
    viewMode.value = 'notepad';
    return;
  }
  try {
    const res = await apiRequest<{ path: string; content: string }>(
      `/api/shells/${encodeURIComponent(props.shellId)}/files/read?path=${encodeURIComponent(target)}&encoding=${encodeURIComponent(enc)}`
    );
    notepadTabs.value.push({ path: res.path, encoding: enc, content: res.content, dirty: false });
    activeNotepadPath.value = res.path;
    viewMode.value = 'notepad';
  } catch (e) {
    err.value = (e as Error).message;
  }
}

async function reloadNotepadTab(t: NotepadTab) {
  err.value = '';
  try {
    const res = await apiRequest<{ content: string }>(
      `/api/shells/${encodeURIComponent(props.shellId)}/files/read?path=${encodeURIComponent(t.path)}&encoding=${encodeURIComponent(t.encoding)}`
    );
    t.content = res.content;
    t.dirty = false;
  } catch (e) {
    err.value = (e as Error).message;
  }
}

async function saveNotepadTab(t: NotepadTab) {
  err.value = '';
  try {
    await apiRequest(`/api/shells/${encodeURIComponent(props.shellId)}/files/write`, {
      method: 'POST',
      body: JSON.stringify({ path: t.path, content: t.content, encoding: t.encoding })
    });
    t.dirty = false;
    notice.value = `已保存: ${baseName(t.path)}`;
    setTimeout(() => { notice.value = ''; }, 2500);
  } catch (e) {
    err.value = (e as Error).message;
  }
}

function closeNotepadTab(path: string) {
  notepadTabs.value = notepadTabs.value.filter((t) => t.path !== path);
  if (activeNotepadPath.value === path) {
    activeNotepadPath.value = notepadTabs.value[0]?.path || '';
  }
  if (notepadTabs.value.length === 0) viewMode.value = 'list';
}

function downloadFile(item: FileEntry | null) {
  if (!item || item.isDirectory) return;
  const url = `/api/shells/${encodeURIComponent(props.shellId)}/files/download?path=${encodeURIComponent(normalizePath(item.path))}`;
  window.open(url, '_blank');
}

async function uploadBrowserFile(file: File, big: boolean) {
  err.value = '';
  transfer.active = true;
  transfer.label = `${big ? '大文件' : '上传'}: ${file.name}`;
  transfer.pct = 10;
  try {
    const fd = new FormData();
    fd.append('dir', currentPath.value);
    fd.append('file', file);
    await apiRequest(`/api/shells/${encodeURIComponent(props.shellId)}/files/upload`, {
      method: 'POST',
      body: fd
    });
    transfer.pct = 100;
    await navigate(currentPath.value);
  } catch (e) {
    err.value = (e as Error).message;
  } finally {
    setTimeout(() => { transfer.active = false; }, 600);
  }
}

async function onFileUpload(ev: Event, big: boolean) {
  const input = ev.target as HTMLInputElement;
  const file = input.files?.[0];
  if (!file) return;
  await uploadBrowserFile(file, big);
  input.value = '';
}

async function onDropUpload(ev: DragEvent) {
  isDragOver.value = false;
  const file = ev.dataTransfer?.files?.[0];
  if (file) await uploadBrowserFile(file, false);
}

async function createNew(type: 'dir' | 'file') {
  const name = window.prompt(type === 'dir' ? '新建文件夹名称:' : '新建文件名称:');
  if (!name || !name.trim()) return;
  err.value = '';
  try {
    const target = joinPath(currentPath.value, name.trim());
    const ep = type === 'dir' ? 'mkdir' : 'new-file';
    await apiRequest(`/api/shells/${encodeURIComponent(props.shellId)}/files/${ep}`, {
      method: 'POST',
      body: JSON.stringify({ path: target })
    });
    await navigate(currentPath.value);
  } catch (e) {
    err.value = (e as Error).message;
  }
}

function openPathOp(mode: 'move' | 'copy', item?: FileEntry | null) {
  const target = item || selected.value;
  if (!target) return;
  opForm.mode = mode;
  opForm.src = normalizePath(target.path);
  opForm.dest = normalizePath(target.path);
  opDialogRef.value?.showModal();
}

function openRemoteDown() {
  opForm.mode = 'remote';
  opForm.src = 'http://';
  opForm.dest = joinPath(currentPath.value, 'payload.bin');
  opDialogRef.value?.showModal();
}

async function submitPathOp() {
  err.value = '';
  try {
    if (opForm.mode === 'remote') {
      await apiRequest(`/api/shells/${encodeURIComponent(props.shellId)}/files/remote-down`, {
        method: 'POST',
        body: JSON.stringify({ url: opForm.src, savePath: opForm.dest })
      });
    } else {
      const ep = opForm.mode === 'move' ? 'move' : 'copy';
      await apiRequest(`/api/shells/${encodeURIComponent(props.shellId)}/files/${ep}`, {
        method: 'POST',
        body: JSON.stringify({ src: opForm.src, dest: opForm.dest })
      });
    }
    opDialogRef.value?.close();
    await navigate(currentPath.value);
  } catch (e) {
    err.value = (e as Error).message;
  }
}

function copyPath(item?: FileEntry | null) {
  const t = item || selected.value;
  if (!t) return;
  navigator.clipboard?.writeText(normalizePath(t.path)).catch(() => {});
  notice.value = '已复制路径到剪贴板';
  setTimeout(() => { notice.value = ''; }, 1800);
}

function copyRowText(item: FileEntry) {
  const line = [item.name, item.isDirectory ? 'dir' : 'file', item.lastModified, humanSize(item.size), item.permission].join('\t');
  navigator.clipboard?.writeText(line).catch(() => {});
}

function exportListingCsv() {
  const rows = [['name', 'type', 'lastModified', 'size', 'permission']];
  for (const it of sortedFilteredItems.value) {
    rows.push([it.name, it.isDirectory ? 'dir' : 'file', it.lastModified || '', String(it.size || 0), it.permission || '']);
  }
  const csv = rows.map((r) => r.map((c) => `"${String(c).replace(/"/g, '""')}"`).join(',')).join('\n');
  const blob = new Blob([csv], { type: 'text/csv;charset=utf-8' });
  const a = document.createElement('a');
  a.href = URL.createObjectURL(blob);
  a.download = `files_${baseName(currentPath.value) || 'root'}.csv`;
  a.click();
  URL.revokeObjectURL(a.href);
}

function openFileAttr(item?: FileEntry | null) {
  const t = item || selected.value;
  if (!t) return;
  attrForm.path = normalizePath(t.path);
  attrForm.perm = t.permission || '';
  attrForm.time = t.lastModified || '';
  attrDialogRef.value?.showModal();
}

async function applyFileAttr(type: 'fileBasicAttr' | 'fileTimeAttr') {
  err.value = '';
  let val = type === 'fileBasicAttr' ? attrForm.perm.trim() : attrForm.time.trim();
  if (!val) return;
  if (type === 'fileTimeAttr' && !/^\d+$/.test(val)) {
    const ms = Date.parse(val.replace(' ', 'T'));
    if (!Number.isNaN(ms)) val = String(Math.floor(ms / 1000));
  }
  try {
    await apiRequest(`/api/shells/${encodeURIComponent(props.shellId)}/files/chmod`, {
      method: 'POST',
      body: JSON.stringify({ path: attrForm.path, type, value: val })
    });
    notice.value = type === 'fileBasicAttr' ? '权限已修改' : '修改时间已更新';
    await navigate(currentPath.value);
  } catch (e) {
    err.value = (e as Error).message;
  }
}

async function executeItem(item?: FileEntry | null) {
  const t = item || selected.value;
  if (!t || t.isDirectory) return;
  if (!window.confirm(`确认在目标主机后台执行文件？\n${t.path}`)) return;
  try {
    const res = await apiRequest<{ command: string; output: string }>(
      `/api/shells/${encodeURIComponent(props.shellId)}/files/execute`,
      { method: 'POST', body: JSON.stringify({ path: t.path }) }
    );
    notice.value = `已下发执行: ${res.command}`;
    setTimeout(() => { notice.value = ''; }, 3000);
  } catch (e) {
    err.value = (e as Error).message;
  }
}

async function deleteItem(item?: FileEntry | null) {
  const t = item || selected.value;
  if (!t) return;
  if (!window.confirm(`确认删除远程路径 "${t.path}" 吗？`)) return;
  err.value = '';
  try {
    await apiRequest(`/api/shells/${encodeURIComponent(props.shellId)}/files/delete`, {
      method: 'POST',
      body: JSON.stringify({ path: normalizePath(t.path) })
    });
    await navigate(currentPath.value);
  } catch (e) {
    err.value = (e as Error).message;
  }
}

async function openImagePreview(item: FileEntry) {
  closeImagePreview();
  imgPreview.name = item.name;
  imgDialogRef.value?.showModal();
  const resp = await fetch(`/api/shells/${encodeURIComponent(props.shellId)}/files/download?path=${encodeURIComponent(normalizePath(item.path))}`);
  if (resp.ok) {
    const blob = await resp.blob();
    imgPreview.url = URL.createObjectURL(blob);
  }
}

function closeImagePreview() {
  if (imgPreview.url) {
    URL.revokeObjectURL(imgPreview.url);
    imgPreview.url = '';
  }
}

function isImageFile(name: string): boolean {
  return /\.(png|jpe?g|gif|bmp|webp|ico|svg)$/i.test(name);
}

function extIcon(item: FileEntry): string {
  if (item.isDirectory) return '📁';
  const n = item.name.toLowerCase();
  if (isImageFile(n)) return '🖼';
  if (/\.(zip|tar|gz|7z|rar|jar|war)$/.test(n)) return '📦';
  if (/\.(exe|dll|so|bin|elf)$/.test(n)) return '⚙';
  if (/\.(java|cs|php|jsp|aspx|py|js|ts|sh|bat|ps1)$/.test(n)) return '📜';
  if (/\.(xml|json|yml|yaml|conf|ini|config|properties)$/.test(n)) return '🔧';
  return '📄';
}

function guessLang(p: string): string {
  const n = p.toLowerCase();
  if (n.endsWith('.json')) return 'json';
  if (n.endsWith('.yml') || n.endsWith('.yaml') || n.endsWith('.profile')) return 'yaml';
  if (n.endsWith('.xml') || n.endsWith('.config') || n.endsWith('.html') || n.endsWith('.jsp') || n.endsWith('.aspx')) return 'xml';
  if (n.endsWith('.java')) return 'java';
  if (n.endsWith('.cs')) return 'csharp';
  if (n.endsWith('.php')) return 'php';
  if (n.endsWith('.js') || n.endsWith('.ts')) return 'javascript';
  if (n.endsWith('.sh') || n.endsWith('.bat') || n.endsWith('.ps1')) return 'shell';
  return 'plaintext';
}

function humanSize(bytes: number): string {
  if (!bytes || bytes < 1024) return `${bytes || 0} B`;
  const units = ['KB', 'MB', 'GB', 'TB'];
  let v = bytes / 1024;
  let i = 0;
  while (v >= 1024 && i < units.length - 1) {
    v /= 1024;
    i++;
  }
  return `${v.toFixed(1)} ${units[i]}`;
}
</script>

<style scoped>
.fm-wrap {
  display: flex;
  flex-direction: column;
  gap: 6px;
  height: 100%;
  padding: 8px;
}

.fm-split {
  display: flex;
  gap: 8px;
  flex: 1;
  min-height: 0;
}

.fm-tree-pane {
  width: 215px;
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
  padding: 4px 0;
}

.tree-root-lbl {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 4px 8px;
  font-size: 12px;
  font-weight: 600;
  color: var(--text-muted);
}

.tree-node {
  display: flex;
  align-items: center;
  gap: 5px;
  height: 23px;
  padding-right: 8px;
  font-size: 12px;
  cursor: pointer;
}

.tree-node:hover {
  background: var(--bg-hover);
}

.tree-node.active {
  background: var(--gsl-sel-bg);
  color: var(--gsl-sel-fg);
}

.chevron {
  width: 12px;
  text-align: center;
  flex-shrink: 0;
}

.tree-empty {
  padding: 12px;
  font-size: 12px;
  color: var(--text-muted);
}

.fm-right-pane {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.fm-dirbar {
  display: flex;
  gap: 6px;
  align-items: center;
}

.path-input {
  flex: 1;
  min-width: 160px;
}

.filter-input {
  width: 170px;
}

.fm-titled-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 4px 10px;
  border: 1px solid var(--border);
  border-radius: 5px;
  background: var(--bg-elevated);
  font-size: 12px;
  color: var(--text-muted);
}

.fm-table-box {
  position: relative;
  flex: 1;
  min-height: 0;
  overflow: auto;
  border: 1px solid var(--border);
  border-radius: 5px;
  background: var(--gsl-table-bg, var(--bg-panel));
}

.fm-table-box.dragover {
  outline: 2px dashed var(--accent);
}

.drop-hint {
  position: absolute;
  inset: 0;
  background: rgba(37, 99, 235, 0.14);
  display: flex;
  align-items: center;
  justify-content: center;
  font-weight: 600;
  font-size: 14px;
  color: var(--accent);
  pointer-events: none;
}

.fm-editor-card {
  flex: 1;
  min-height: 0;
  border: 1px solid var(--border);
  border-radius: 5px;
  display: flex;
  flex-direction: column;
  overflow: hidden;
  background: var(--bg-panel);
}

.editor-top {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 6px 8px;
  border-bottom: 1px solid var(--border);
  background: var(--bg-elevated);
}

.notepad-tabs {
  display: flex;
  align-items: center;
  gap: 2px;
  padding: 4px 8px 0;
  background: var(--bg-elevated);
  border-bottom: 1px solid var(--border);
}

.np-tab {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 8px;
  border: 1px solid transparent;
  border-bottom: none;
  border-radius: 4px 4px 0 0;
  font-size: 12px;
  cursor: pointer;
}

.np-tab.active {
  background: var(--bg-panel);
  border-color: var(--border);
  font-weight: 600;
}

.dirty-dot { color: var(--warning); font-weight: 700; }

.np-close {
  border: none;
  background: transparent;
  padding: 0 3px;
  font-size: 13px;
}

.progress-bar-wrap {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 4px 8px;
  border: 1px solid var(--border);
  border-radius: 4px;
  background: var(--bg-elevated);
}

.progress-track {
  flex: 1;
  height: 7px;
  border-radius: 999px;
  background: var(--border);
  overflow: hidden;
}

.progress-fill {
  height: 100%;
  background: var(--accent);
  transition: width 0.15s;
}

.fm-tools-bar {
  display: flex;
  flex-wrap: wrap;
  gap: 5px;
  padding: 6px 8px;
  border: 1px solid var(--border);
  border-radius: 5px;
  background: var(--bg-elevated);
}

.tool-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  padding: 3px 9px;
  border: 1px solid var(--border-strong);
  border-radius: 4px;
  background: var(--bg-panel);
  font-size: 12px;
  cursor: pointer;
}

.tool-btn:hover:not(:disabled) {
  background: var(--bg-hover);
}

.tool-btn.danger {
  color: var(--danger);
}

.name-cell {
  max-width: 360px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.muted-cell {
  white-space: nowrap;
  font-size: 11.5px;
}

.ctx-menu {
  position: fixed;
  z-index: 1200;
  min-width: 210px;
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
