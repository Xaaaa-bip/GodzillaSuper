<template>
  <div class="c2-wrap" @click="ctxMenu.visible = false">
    <div class="c2-status-line">
      <span>当前C2profile: <span class="mono">{{ activeName || 'undefined' }}</span></span>
      <span v-if="msg" class="badge" :class="msgOk ? 'ok' : 'err'">{{ msg }}</span>
    </div>

    <div class="c2-split">
      <!-- Left list matching desktop C2ProfileManage TitledBorder("c2ProfileManage") + JList -->
      <fieldset class="c2-list-pane" @contextmenu.prevent="openListCtx($event, activeName)">
        <legend>c2ProfileManage</legend>
        <div class="c2-list">
          <div
            v-for="name in profiles"
            :key="name"
            class="c2-item"
            :class="{ active: activeName === name }"
            @click="selectProfile(name)"
            @dblclick="selectProfile(name)"
            @contextmenu.prevent.stop="openListCtx($event, name)"
          >
            {{ name }}
          </div>
          <div v-if="profiles.length === 0" class="empty-tip">暂无 C2Profile</div>
        </div>
      </fieldset>

      <div class="c2-splitter" aria-hidden="true">⋮</div>

      <!-- Right YAML editor matching desktop RSyntaxTextArea -->
      <section class="c2-editor-pane">
        <MonacoCodeEditor
          v-model="content"
          language="yaml"
          height="100%"
          render-line-highlight="none"
        />
      </section>
    </div>

    <!-- Bottom 5 uniform desktop buttons matching C2ProfileManage verbatim -->
    <div class="c2-footer">
      <label class="c2-desk-btn">
        <input ref="importInputRef" type="file" accept=".profile,.c2profile,.yaml,.yml,.txt" style="display:none;" @change="onImportFile" />
        从文件中导入
      </label>
      <button type="button" class="c2-desk-btn" @click="saveAsNew">添加到新的C2profile</button>
      <button type="button" class="c2-desk-btn" :disabled="!activeName" @click="saveCurrent">保存当前C2profile</button>
      <button type="button" class="c2-desk-btn" :disabled="testing" @click="testCurrent">{{ testing ? '校验中...' : '测试当前C2Profile' }}</button>
      <button type="button" class="c2-desk-btn" :disabled="!activeName" @click="exportCurrent">导出C2Profile</button>
    </div>

    <div
      v-if="ctxMenu.visible"
      class="ctx-menu"
      :style="{ left: ctxMenu.x + 'px', top: ctxMenu.y + 'px' }"
      @click.stop
    >
      <button type="button" class="ctx-item" @click="ctxMenu.visible = false; promptCreateNew()">新建 C2Profile</button>
      <button v-if="ctxMenu.target" type="button" class="ctx-item danger" @click="deleteTarget(ctxMenu.target)">删除 C2Profile</button>
      <button type="button" class="ctx-item" @click="ctxMenu.visible = false; loadList()">刷新</button>
      <button v-if="ctxMenu.target" type="button" class="ctx-item" @click="ctxMenu.visible = false; exportByName(ctxMenu.target)">导出这个 C2Profile</button>
    </div>
  </div>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue';
import { apiRequest } from '../api/client';
import MonacoCodeEditor from './MonacoCodeEditor.vue';

const profiles = ref<string[]>([]);
const activeName = ref('');
const content = ref('');
const msg = ref('');
const msgOk = ref(true);
const testing = ref(false);
const importInputRef = ref<HTMLInputElement | null>(null);
const ctxMenu = reactive({ visible: false, x: 0, y: 0, target: '' });

onMounted(loadList);

async function loadList() {
  msg.value = '';
  try {
    profiles.value = await apiRequest<string[]>('/api/profiles');
    if (profiles.value.length > 0 && (!activeName.value || !profiles.value.includes(activeName.value))) {
      const preferred = profiles.value.includes('newC2Profile') ? 'newC2Profile' : profiles.value[0];
      await selectProfile(preferred);
    }
  } catch (e) {
    msgOk.value = false;
    msg.value = (e as Error).message;
  }
}

async function selectProfile(name: string) {
  activeName.value = name;
  msg.value = '';
  try {
    const res = await apiRequest<{ name: string; content: string }>(`/api/profiles/${encodeURIComponent(name)}`);
    content.value = res.content || '';
  } catch (e) {
    msgOk.value = false;
    msg.value = (e as Error).message;
  }
}

function openListCtx(ev: MouseEvent, name: string) {
  if (name) selectProfile(name);
  ctxMenu.target = name;
  ctxMenu.x = ev.clientX;
  ctxMenu.y = ev.clientY;
  ctxMenu.visible = true;
}

async function saveCurrent() {
  if (!activeName.value) return;
  await doSave(activeName.value, content.value);
}

async function saveAsNew() {
  const name = window.prompt('请输入新的 C2Profile 名称（不含扩展名）:', activeName.value ? `${activeName.value}_copy` : 'customC2');
  if (!name || !name.trim()) return;
  const clean = name.trim().replace(/\.profile$/i, '');
  await doSave(clean, content.value);
  await selectProfile(clean);
}

function promptCreateNew() {
  const name = window.prompt('新建 C2Profile 名称（不含扩展名）:', 'customC2');
  if (!name || !name.trim()) return;
  const clean = name.trim().replace(/\.profile$/i, '');
  activeName.value = clean;
  if (!content.value.trim()) {
    content.value = '# GSL5 C2Profile\nbasicConfig:\n  uri: "/api/data"\n';
  }
  doSave(clean, content.value);
}

async function doSave(name: string, yamlText: string) {
  msg.value = '';
  try {
    await apiRequest('/api/profiles', {
      method: 'POST',
      body: JSON.stringify({ name, content: yamlText })
    });
    profiles.value = await apiRequest<string[]>('/api/profiles');
    activeName.value = name;
    msgOk.value = true;
    msg.value = `已保存 ${name}`;
  } catch (e) {
    msgOk.value = false;
    msg.value = (e as Error).message;
  }
}

async function testCurrent() {
  if (!content.value.trim()) return;
  testing.value = true;
  msg.value = '';
  try {
    const res = await apiRequest<{ valid: boolean; message: string }>('/api/profiles/test', {
      method: 'POST',
      body: JSON.stringify({ content: content.value })
    });
    msgOk.value = Boolean(res.valid);
    msg.value = res.message || (res.valid ? '测试通过' : '测试失败');
  } catch (e) {
    msgOk.value = false;
    msg.value = (e as Error).message;
  } finally {
    testing.value = false;
  }
}

async function deleteTarget(name: string) {
  ctxMenu.visible = false;
  if (!window.confirm(`确认删除 C2Profile "${name}" 吗？`)) return;
  try {
    await apiRequest(`/api/profiles/${encodeURIComponent(name)}`, { method: 'DELETE' });
    if (activeName.value === name) {
      activeName.value = '';
      content.value = '';
    }
    await loadList();
    msgOk.value = true;
    msg.value = `已删除 ${name}`;
  } catch (e) {
    msgOk.value = false;
    msg.value = (e as Error).message;
  }
}

function onImportFile(ev: Event) {
  const input = ev.target as HTMLInputElement;
  const file = input.files?.[0];
  if (!file) return;
  const reader = new FileReader();
  reader.onload = () => {
    content.value = String(reader.result || '');
    const stem = file.name.replace(/\.(c2profile|profile|ya?ml|txt)$/i, '');
    activeName.value = stem || 'importedC2';
    msgOk.value = true;
    msg.value = `已从文件载入 ${file.name}（点击保存或添加到新 C2profile 持久化）`;
    input.value = '';
  };
  reader.readAsText(file, 'utf-8');
}

function exportCurrent() {
  if (activeName.value) exportByName(activeName.value, content.value);
}

async function exportByName(name: string, loaded?: string) {
  let yamlText = loaded;
  if (yamlText === undefined) {
    const res = await apiRequest<{ content: string }>(`/api/profiles/${encodeURIComponent(name)}`);
    yamlText = res.content || '';
  }
  const blob = new Blob([yamlText], { type: 'text/plain;charset=utf-8' });
  const a = document.createElement('a');
  a.href = URL.createObjectURL(blob);
  a.download = `${name}.profile`;
  a.click();
  URL.revokeObjectURL(a.href);
}
</script>

<style scoped>
.c2-wrap {
  display: flex;
  flex-direction: column;
  gap: 4px;
  height: 100%;
  min-height: 515px;
}

.c2-status-line {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 12.5px;
  color: var(--text);
  padding: 0 2px;
  min-height: 20px;
}

.c2-split {
  display: flex;
  align-items: stretch;
  gap: 0;
  flex: 1;
  min-height: 455px;
}

.c2-list-pane {
  width: 145px;
  flex-shrink: 0;
  margin: 0;
  padding: 2px;
  border: 1px solid var(--border);
  border-radius: 0;
  background: var(--bg-panel);
  display: flex;
  flex-direction: column;
  min-height: 0;
}

.c2-list-pane legend {
  padding: 0 3px;
  font-size: 12px;
  color: var(--text);
}

.c2-list {
  flex: 1;
  overflow: auto;
  display: flex;
  flex-direction: column;
  gap: 0;
  background: var(--gsl-table-bg);
  border: 1px solid var(--border);
}

.c2-item {
  padding: 2px 6px;
  font-size: 12.5px;
  line-height: 1.45;
  cursor: pointer;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.c2-item:hover {
  background: var(--bg-hover);
}

.c2-item.active {
  background: #0078d7;
  color: #ffffff;
}

.c2-splitter {
  width: 9px;
  flex-shrink: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 11px;
  color: var(--text-muted);
  user-select: none;
}

.c2-editor-pane {
  flex: 1;
  min-width: 0;
  border-radius: 0;
  display: flex;
}

.c2-editor-pane :deep(.monaco-host) {
  border-radius: 0;
}

.c2-footer {
  display: grid;
  grid-template-columns: repeat(5, minmax(0, 1fr));
  gap: 6px;
  padding-top: 4px;
}

.c2-desk-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  height: 26px;
  padding: 0 8px;
  border: 1px solid var(--border-strong);
  border-radius: 2px;
  background: var(--bg-elevated);
  color: var(--text);
  font-size: 12.5px;
  font-weight: 400;
  cursor: pointer;
  white-space: nowrap;
}

.c2-desk-btn:hover:not(:disabled) {
  background: var(--bg-hover);
  border-color: var(--accent);
}

.c2-desk-btn:disabled {
  opacity: 0.55;
  cursor: not-allowed;
}

.empty-tip {
  padding: 16px;
  text-align: center;
  color: var(--text-muted);
  font-size: 12px;
}

.ctx-menu {
  position: fixed;
  z-index: 1200;
  min-width: 170px;
  background: var(--bg-panel);
  border: 1px solid var(--border-strong);
  border-radius: 4px;
  box-shadow: 0 10px 26px rgba(15, 23, 42, 0.22);
  padding: 4px;
  display: flex;
  flex-direction: column;
}

.ctx-item {
  width: 100%;
  justify-content: flex-start;
  border: none;
  background: transparent;
  padding: 5px 10px;
  border-radius: 2px;
  font-size: 12.5px;
  text-align: left;
  white-space: nowrap;
}

.ctx-item:hover {
  background: #0078d7;
  color: #ffffff;
}

.ctx-item.danger {
  color: var(--danger);
}
</style>
