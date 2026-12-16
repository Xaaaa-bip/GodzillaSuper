<template>
  <section class="sk-panel" aria-label="Skill 技能管理">
    <!-- Top Header -->
    <div class="sk-head">
      <div class="sk-head-info">
        <span class="sk-title">Skill 技能库</span>
        <span class="sk-sub mono">已启用 {{ enabledCount }} / {{ skills.length }}</span>
      </div>
      <div class="sk-head-acts">
        <button type="button" class="sk-ico-btn" :disabled="loading" title="刷新技能列表" @click="loadSkills">
          <DrawerIcons name="refresh" :size="13" :class="{ spin: loading }" />
        </button>
        <button
          type="button"
          class="sk-btn"
          :class="{ active: importOpen }"
          title="导入标准 SKILL.md 文件"
          @click="toggleImport"
        >
          <DrawerIcons name="upload" :size="12" />
          <span>导入 MD</span>
        </button>
        <button type="button" class="sk-btn primary" @click="openCreateForm">
          <DrawerIcons name="plus" :size="12" />
          <span>新建 Skill</span>
        </button>
      </div>
    </div>

    <div v-if="bannerErr" class="sk-banner err" role="alert">
      <DrawerIcons name="alert" :size="13" />
      <span>{{ bannerErr }}</span>
    </div>
    <div v-if="bannerOk" class="sk-banner ok" role="status">
      <DrawerIcons name="check" :size="13" />
      <span>{{ bannerOk }}</span>
    </div>

    <!-- Import SKILL.md Form -->
    <form v-if="importOpen" class="sk-form" @submit.prevent="submitImport">
      <div class="sk-form-head">
        <strong>导入 SKILL.md</strong>
        <div class="sk-inline-acts">
          <label class="sk-btn sk-file-lbl">
            <DrawerIcons name="upload" :size="11" />
            <span>选择 .md 文件</span>
            <input type="file" accept=".md,.markdown,.txt,text/markdown" class="visually-hidden" @change="onFilePick" />
          </label>
          <button type="button" class="sk-btn" @click="importOpen = false">取消</button>
        </div>
      </div>

      <label class="sk-field">
        <span>粘贴带有 YAML Frontmatter 的 SKILL.md 内容</span>
        <textarea
          v-model="importMarkdown"
          rows="8"
          class="mono"
          required
          placeholder="---&#10;id: nginx-hardening&#10;name: Nginx 安全基线检查&#10;description: 检查 Nginx 配置权限、头部与暴露路径&#10;mode: manual&#10;tags: [nginx, audit]&#10;---&#10;# 执行步骤&#10;1. 读取 nginx.conf ..."
        />
      </label>

      <div class="sk-form-foot">
        <span class="sk-hint">持久化至 profile/harness-skills/&lt;id&gt;.md</span>
        <button type="submit" class="sk-btn primary" :disabled="saving || !importMarkdown.trim()">
          {{ saving ? '导入中...' : '确认导入' }}
        </button>
      </div>
    </form>

    <!-- Create / Edit Skill Form -->
    <form v-if="formOpen" class="sk-form" @submit.prevent="submitForm">
      <div class="sk-form-head">
        <strong>{{ isEditing ? `编辑 Skill · /${form.id}` : '新建 Skill 技能' }}</strong>
        <button type="button" class="sk-btn" @click="formOpen = false">取消</button>
      </div>

      <div class="sk-grid-2">
        <label class="sk-field">
          <span>技能 ID（斜杠触发名）</span>
          <input
            v-model="form.id"
            type="text"
            class="mono"
            required
            :disabled="isEditing"
            placeholder="如 env-audit"
          />
        </label>
        <label class="sk-field">
          <span>显示名称</span>
          <input v-model="form.name" type="text" required placeholder="如 目标环境基线排查" />
        </label>
      </div>

      <label class="sk-field">
        <span>简短说明</span>
        <input v-model="form.description" type="text" placeholder="描述该技能适用的场景与输出标准" />
      </label>

      <div class="sk-grid-2">
        <label class="sk-field">
          <span>触发模式</span>
          <select v-model="form.mode">
            <option value="manual">按需触发（输入 /id 或勾选激活）</option>
            <option value="always">常驻生效（每次对话自动注入）</option>
          </select>
        </label>
        <label class="sk-field">
          <span>标签（逗号分隔）</span>
          <input v-model="form.tagsText" type="text" placeholder="audit, linux, read-only" />
        </label>
      </div>

      <label class="sk-field">
        <span>技能指令正文（Markdown）</span>
        <textarea
          v-model="form.content"
          rows="8"
          class="mono"
          required
          placeholder="写明分析步骤、优先调用的工具顺序与输出报告格式..."
        />
      </label>

      <div class="sk-form-foot">
        <label class="sk-chk">
          <input v-model="form.enabled" type="checkbox" />
          <span>保存后立即启用</span>
        </label>
        <button type="submit" class="sk-btn primary" :disabled="saving">
          {{ saving ? '保存中...' : '保存 Skill' }}
        </button>
      </div>
    </form>

    <!-- Search & Filter Bar -->
    <div class="sk-filters">
      <div class="sk-search-wrap">
        <DrawerIcons name="search" :size="12" />
        <input v-model="query" type="text" placeholder="搜索技能名称、/id 或标签..." aria-label="搜索技能" />
      </div>

      <div class="sk-pills">
        <button type="button" class="sk-pill" :class="{ active: modeFilter === 'all' }" @click="modeFilter = 'all'">
          全部 ({{ skills.length }})
        </button>
        <button
          type="button"
          class="sk-pill"
          :class="{ active: modeFilter === 'enabled' }"
          @click="modeFilter = 'enabled'"
        >
          已启用 ({{ enabledCount }})
        </button>
        <button
          type="button"
          class="sk-pill"
          :class="{ active: modeFilter === 'always' }"
          @click="modeFilter = 'always'"
        >
          常驻 ({{ alwaysCount }})
        </button>
        <button
          type="button"
          class="sk-pill"
          :class="{ active: modeFilter === 'manual' }"
          @click="modeFilter = 'manual'"
        >
          按需 ({{ manualCount }})
        </button>
      </div>
    </div>

    <!-- Skill Cards -->
    <div class="sk-list">
      <div v-if="filteredSkills.length === 0 && !formOpen && !importOpen" class="sk-empty">
        <div class="sk-empty-ico">
          <DrawerIcons name="book" :size="20" />
        </div>
        <div class="sk-empty-title">暂无匹配的 Skill 技能</div>
        <div class="sk-empty-sub">
          将常用排查流程、输出规范封装为 <code>SKILL.md</code>，支持在对话中通过 <code>/skill-id</code> 一键挂载或设为常驻规范。
        </div>
      </div>

      <article
        v-for="s in filteredSkills"
        :key="s.id"
        class="sk-card"
        :class="{ disabled: !s.enabled, active: isSkillSelectedInChat(s.id) }"
      >
        <div class="sk-card-top">
          <button
            type="button"
            role="switch"
            class="sk-switch"
            :class="{ on: s.enabled }"
            :aria-checked="s.enabled"
            :aria-label="s.enabled ? `禁用 ${s.name}` : `启用 ${s.name}`"
            :disabled="busyIds[s.id]"
            @click="onToggleEnabled(s)"
          >
            <span class="sk-switch-knob" />
          </button>

          <div class="sk-card-id">
            <div class="sk-card-name-row">
              <span class="sk-card-name truncate">{{ s.name }}</span>
              <span class="sk-slash mono">/{{ s.id }}</span>
            </div>
            <div class="sk-card-tags">
              <span class="sk-tag" :class="s.mode === 'always' ? 'always' : 'manual'">
                {{ s.mode === 'always' ? '常驻生效' : '按需触发' }}
              </span>
              <span v-if="s.builtIn" class="sk-tag builtin">内置</span>
              <span v-if="isSkillSelectedInChat(s.id)" class="sk-tag armed">当前对话已挂载</span>
              <span v-for="t in s.tags || []" :key="t" class="sk-tag mono">#{{ t }}</span>
            </div>
          </div>
        </div>

        <p v-if="s.description" class="sk-desc">{{ s.description }}</p>

        <div class="sk-card-acts">
          <button
            type="button"
            class="sk-act use"
            :disabled="busyIds[s.id]"
            @click="useInChat(s)"
          >
            <DrawerIcons name="spark" :size="11" />
            <span>{{ s.mode === 'always' ? '前往对话' : isSkillSelectedInChat(s.id) ? '已挂载 · 去对话' : '在对话中使用' }}</span>
          </button>
          <button type="button" class="sk-act" @click="toggleModeQuick(s)">
            {{ s.mode === 'always' ? '改按需' : '设常驻' }}
          </button>
          <button type="button" class="sk-act" @click="openEditForm(s)">编辑</button>
          <button type="button" class="sk-act danger" :disabled="busyIds[s.id]" @click="onDelete(s)">删除</button>
        </div>

        <details class="sk-preview-acc">
          <summary class="sk-preview-sum">查看指令正文 ({{ (s.content || '').length }} 字)</summary>
          <pre class="sk-preview-pre mono">{{ s.content }}</pre>
        </details>
      </article>
    </div>
  </section>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue';
import DrawerIcons from './DrawerIcons.vue';
import {
  createHarnessSkill,
  deleteHarnessSkill,
  listHarnessSkills,
  updateHarnessSkill
} from './harnessApi';
import type { HarnessSkill } from './types';
import { useRightDrawer } from './useRightDrawer';
import { composerFocusTick, drawerActivity, setSkillSnapshots } from './workspaceActionBus';

const drawer = useRightDrawer();

const skills = ref<HarnessSkill[]>([]);
const loading = ref(false);
const saving = ref(false);
const bannerErr = ref('');
const bannerOk = ref('');
const busyIds = reactive<Record<string, boolean>>({});

const query = ref('');
const modeFilter = ref<'all' | 'enabled' | 'always' | 'manual'>('all');

const formOpen = ref(false);
const isEditing = ref(false);
const importOpen = ref(false);
const importMarkdown = ref('');

const form = reactive({
  id: '',
  name: '',
  description: '',
  mode: 'manual' as 'always' | 'manual',
  tagsText: '',
  enabled: true,
  content: ''
});

const enabledCount = computed(() => skills.value.filter((s) => s.enabled).length);
const alwaysCount = computed(() => skills.value.filter((s) => s.mode === 'always').length);
const manualCount = computed(() => skills.value.filter((s) => s.mode !== 'always').length);

const filteredSkills = computed(() => {
  const q = query.value.trim().toLowerCase();
  return skills.value.filter((s) => {
    if (modeFilter.value === 'enabled' && !s.enabled) return false;
    if (modeFilter.value === 'always' && s.mode !== 'always') return false;
    if (modeFilter.value === 'manual' && s.mode === 'always') return false;
    if (!q) return true;
    return (
      s.id.toLowerCase().includes(q) ||
      s.name.toLowerCase().includes(q) ||
      (s.description || '').toLowerCase().includes(q) ||
      (s.tags || []).some((t) => t.toLowerCase().includes(q))
    );
  });
});

onMounted(() => {
  loadSkills();
});

function setBanner(ok: string, err = '') {
  bannerOk.value = ok;
  bannerErr.value = err;
}

function isSkillSelectedInChat(id: string): boolean {
  return drawerActivity.selectedRunSkillIds.includes(id);
}

async function loadSkills() {
  loading.value = true;
  bannerErr.value = '';
  try {
    const list = await listHarnessSkills();
    skills.value = list || [];
    setSkillSnapshots(skills.value);
    pruneSelectedSkills();
  } catch (e) {
    bannerErr.value = (e as Error).message || '加载 Skill 列表失败';
  } finally {
    loading.value = false;
  }
}

function pruneSelectedSkills() {
  const valid = new Set(skills.value.filter((s) => s.enabled).map((s) => s.id));
  for (let i = drawerActivity.selectedRunSkillIds.length - 1; i >= 0; i--) {
    if (!valid.has(drawerActivity.selectedRunSkillIds[i])) {
      drawerActivity.selectedRunSkillIds.splice(i, 1);
    }
  }
}

function toggleImport() {
  importOpen.value = !importOpen.value;
  if (importOpen.value) {
    formOpen.value = false;
    setBanner('');
  }
}

function onFilePick(ev: Event) {
  const input = ev.target as HTMLInputElement;
  const file = input.files?.[0];
  if (!file) return;
  const reader = new FileReader();
  reader.onload = () => {
    if (typeof reader.result === 'string') {
      importMarkdown.value = reader.result;
    }
  };
  reader.readAsText(file);
  input.value = '';
}

async function submitImport() {
  if (!importMarkdown.value.trim()) return;
  saving.value = true;
  setBanner('');
  try {
    const created = await createHarnessSkill({ markdown: importMarkdown.value });
    importOpen.value = false;
    importMarkdown.value = '';
    await loadSkills();
    setBanner(`已导入 Skill「${created.name}」(/${created.id})`);
  } catch (e) {
    setBanner('', (e as Error).message || '导入 SKILL.md 失败');
  } finally {
    saving.value = false;
  }
}

function openCreateForm() {
  isEditing.value = false;
  importOpen.value = false;
  form.id = '';
  form.name = '';
  form.description = '';
  form.mode = 'manual';
  form.tagsText = '';
  form.enabled = true;
  form.content = '';
  formOpen.value = true;
  setBanner('');
}

function openEditForm(s: HarnessSkill) {
  isEditing.value = true;
  importOpen.value = false;
  form.id = s.id;
  form.name = s.name;
  form.description = s.description || '';
  form.mode = s.mode === 'always' ? 'always' : 'manual';
  form.tagsText = (s.tags || []).join(', ');
  form.enabled = s.enabled;
  form.content = s.content || '';
  formOpen.value = true;
  setBanner('');
}

async function submitForm() {
  saving.value = true;
  setBanner('');
  const tags = form.tagsText
    .split(/[,，\s]+/)
    .map((t) => t.trim())
    .filter(Boolean);
  const payload: Partial<HarnessSkill> = {
    id: form.id.trim(),
    name: form.name.trim() || form.id.trim(),
    description: form.description.trim(),
    mode: form.mode,
    tags,
    enabled: form.enabled,
    content: form.content
  };
  try {
    if (isEditing.value) {
      await updateHarnessSkill(form.id, payload);
      setBanner(`已更新 Skill「${payload.name}」`);
    } else {
      await createHarnessSkill(payload);
      setBanner(`已创建 Skill「${payload.name}」`);
    }
    formOpen.value = false;
    await loadSkills();
  } catch (e) {
    setBanner('', (e as Error).message || '保存 Skill 失败');
  } finally {
    saving.value = false;
  }
}

async function onToggleEnabled(s: HarnessSkill) {
  busyIds[s.id] = true;
  setBanner('');
  try {
    const updated = await updateHarnessSkill(s.id, { enabled: !s.enabled });
    replaceSkill(updated);
    pruneSelectedSkills();
  } catch (e) {
    setBanner('', (e as Error).message || '切换 Skill 开关失败');
  } finally {
    busyIds[s.id] = false;
  }
}

async function toggleModeQuick(s: HarnessSkill) {
  busyIds[s.id] = true;
  setBanner('');
  const nextMode = s.mode === 'always' ? 'manual' : 'always';
  try {
    const updated = await updateHarnessSkill(s.id, { mode: nextMode });
    replaceSkill(updated);
    setBanner(`已将「${s.name}」设为${nextMode === 'always' ? '常驻生效' : '按需触发'}`);
  } catch (e) {
    setBanner('', (e as Error).message || '更新触发模式失败');
  } finally {
    busyIds[s.id] = false;
  }
}

async function useInChat(s: HarnessSkill) {
  if (!s.enabled) {
    await onToggleEnabled(s);
  }
  if (s.mode !== 'always' && !drawerActivity.selectedRunSkillIds.includes(s.id)) {
    drawerActivity.selectedRunSkillIds.push(s.id);
  }
  drawer.selectPanel('ai-harness');
  composerFocusTick.count += 1;
}

async function onDelete(s: HarnessSkill) {
  if (!window.confirm(`确定删除 Skill「${s.name}」(/${s.id}) 吗？`)) return;
  busyIds[s.id] = true;
  setBanner('');
  try {
    await deleteHarnessSkill(s.id);
    skills.value = skills.value.filter((x) => x.id !== s.id);
    setSkillSnapshots(skills.value);
    pruneSelectedSkills();
    setBanner(`已删除 Skill「${s.name}」`);
  } catch (e) {
    setBanner('', (e as Error).message || '删除 Skill 失败');
  } finally {
    busyIds[s.id] = false;
  }
}

function replaceSkill(updated: HarnessSkill) {
  const idx = skills.value.findIndex((x) => x.id === updated.id);
  if (idx >= 0) skills.value.splice(idx, 1, updated);
  else skills.value.push(updated);
  setSkillSnapshots(skills.value);
}
</script>

<style scoped>
.sk-panel {
  height: 100%;
  display: flex;
  flex-direction: column;
  background: var(--bg-panel);
  color: var(--text-primary);
  overflow-y: auto;
  padding: 10px 12px 16px;
  gap: 10px;
}

.sk-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
}

.sk-head-info {
  display: flex;
  align-items: baseline;
  gap: 7px;
}

.sk-title {
  font-size: 13px;
  font-weight: 600;
}

.sk-sub {
  font-size: 11px;
  color: var(--text-muted);
}

.sk-head-acts,
.sk-inline-acts {
  display: flex;
  align-items: center;
  gap: 5px;
}

.sk-ico-btn {
  width: 28px;
  height: 28px;
  border-radius: 7px;
  border: 1px solid var(--border);
  background: var(--bg-panel);
  color: var(--text-secondary);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
}

.sk-ico-btn:hover:not(:disabled) {
  color: var(--text-primary);
  background: var(--bg-hover);
}

.sk-btn {
  min-block-size: 27px;
  padding: 0 9px;
  border-radius: 7px;
  border: 1px solid var(--border);
  background: var(--bg-panel);
  color: var(--text-secondary);
  font-size: 11.5px;
  font-weight: 500;
  display: inline-flex;
  align-items: center;
  gap: 4px;
  cursor: pointer;
}

.sk-btn:hover:not(:disabled) {
  color: var(--text-primary);
  background: var(--bg-hover);
}

.sk-btn.active {
  border-color: var(--accent);
  color: var(--accent);
  background: var(--accent-soft);
}

.sk-btn.primary {
  background: var(--accent);
  border-color: var(--accent);
  color: #fff;
}

.sk-btn:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}

.sk-file-lbl {
  cursor: pointer;
}

.sk-banner {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 7px 10px;
  border-radius: 8px;
  font-size: 12px;
}

.sk-banner.err {
  background: rgba(239, 68, 68, 0.08);
  border: 1px solid rgba(239, 68, 68, 0.25);
  color: var(--danger);
}

.sk-banner.ok {
  background: rgba(22, 163, 74, 0.08);
  border: 1px solid rgba(22, 163, 74, 0.25);
  color: var(--success);
}

.sk-form {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 11px 12px;
  border-radius: 10px;
  border: 1px solid var(--border);
  background: var(--bg-subtle);
}

.sk-form-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 12.5px;
}

.sk-grid-2 {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 8px;
}

.sk-field {
  display: flex;
  flex-direction: column;
  gap: 3px;
  font-size: 11.5px;
  color: var(--text-secondary);
}

.sk-field input,
.sk-field select,
.sk-field textarea {
  padding: 6px 8px;
  border-radius: 6px;
  border: 1px solid var(--border);
  background: var(--bg-panel);
  color: var(--text-primary);
  font-size: 12px;
}

.sk-form-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
}

.sk-chk {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 11.5px;
  color: var(--text-secondary);
  cursor: pointer;
}

.sk-hint {
  font-size: 11px;
  color: var(--text-muted);
}

.sk-filters {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.sk-search-wrap {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 0 8px;
  min-block-size: 28px;
  border-radius: 7px;
  border: 1px solid var(--border);
  background: var(--bg-panel);
  color: var(--text-muted);
}

.sk-search-wrap input {
  flex: 1;
  min-width: 0;
  border: none;
  background: transparent;
  color: var(--text-primary);
  font-size: 12px;
  outline: none;
}

.sk-pills {
  display: flex;
  flex-wrap: wrap;
  gap: 5px;
}

.sk-pill {
  min-block-size: 24px;
  padding: 0 8px;
  border-radius: 999px;
  border: 1px solid var(--border);
  background: var(--bg-panel);
  color: var(--text-secondary);
  font-size: 11px;
  cursor: pointer;
}

.sk-pill.active {
  background: var(--accent-soft);
  border-color: var(--accent);
  color: var(--accent);
  font-weight: 500;
}

.sk-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.sk-empty {
  display: flex;
  flex-direction: column;
  align-items: center;
  text-align: center;
  gap: 7px;
  padding: 26px 14px;
  border-radius: 10px;
  border: 1px dashed var(--border);
  background: var(--bg-subtle);
}

.sk-empty-ico {
  width: 38px;
  height: 38px;
  border-radius: 10px;
  background: var(--accent-soft);
  color: var(--accent);
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.sk-empty-title {
  font-size: 13px;
  font-weight: 600;
}

.sk-empty-sub {
  font-size: 12px;
  color: var(--text-secondary);
  line-height: 1.5;
  max-width: 300px;
}

.sk-card {
  display: flex;
  flex-direction: column;
  gap: 7px;
  padding: 10px 11px;
  border-radius: 10px;
  border: 1px solid var(--border);
  background: var(--bg-panel);
}

.sk-card.active {
  border-color: rgba(37, 99, 235, 0.45);
  box-shadow: 0 0 0 1px rgba(37, 99, 235, 0.12);
}

.sk-card.disabled {
  opacity: 0.72;
}

.sk-card-top {
  display: flex;
  align-items: flex-start;
  gap: 8px;
}

.sk-switch {
  position: relative;
  width: 32px;
  height: 18px;
  border-radius: 999px;
  border: 1px solid var(--border);
  background: var(--bg-subtle);
  padding: 0;
  cursor: pointer;
  flex-shrink: 0;
  margin-top: 2px;
  transition: background 140ms ease, border-color 140ms ease;
}

.sk-switch.on {
  background: var(--accent);
  border-color: var(--accent);
}

.sk-switch-knob {
  position: absolute;
  top: 2px;
  left: 2px;
  width: 12px;
  height: 12px;
  border-radius: 50%;
  background: #fff;
  box-shadow: 0 1px 2px rgba(0, 0, 0, 0.25);
  transition: transform 140ms ease;
}

.sk-switch.on .sk-switch-knob {
  transform: translateX(14px);
}

.sk-card-id {
  flex: 1;
  min-width: 0;
}

.sk-card-name-row {
  display: flex;
  align-items: center;
  gap: 6px;
}

.sk-card-name {
  font-size: 13px;
  font-weight: 600;
}

.sk-slash {
  font-size: 11px;
  padding: 1px 6px;
  border-radius: 5px;
  background: var(--bg-subtle);
  border: 1px solid var(--border-subtle);
  color: var(--text-secondary);
  flex-shrink: 0;
}

.sk-card-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
  margin-top: 4px;
}

.sk-tag {
  padding: 1px 6px;
  border-radius: 4px;
  background: var(--bg-subtle);
  border: 1px solid var(--border-subtle);
  font-size: 10px;
  color: var(--text-secondary);
}

.sk-tag.always {
  background: rgba(22, 163, 74, 0.1);
  border-color: rgba(22, 163, 74, 0.25);
  color: var(--success);
}

.sk-tag.manual {
  background: var(--accent-soft);
  border-color: rgba(37, 99, 235, 0.22);
  color: var(--accent);
}

.sk-tag.armed {
  background: rgba(124, 58, 237, 0.1);
  border-color: rgba(124, 58, 237, 0.28);
  color: #6d28d9;
  font-weight: 500;
}

.sk-desc {
  margin: 0;
  font-size: 11.5px;
  color: var(--text-secondary);
  line-height: 1.45;
}

.sk-card-acts {
  display: flex;
  flex-wrap: wrap;
  gap: 5px;
}

.sk-act {
  min-block-size: 24px;
  padding: 0 8px;
  border-radius: 6px;
  border: 1px solid var(--border);
  background: var(--bg-panel);
  color: var(--text-secondary);
  font-size: 11px;
  display: inline-flex;
  align-items: center;
  gap: 4px;
  cursor: pointer;
}

.sk-act:hover:not(:disabled) {
  color: var(--text-primary);
  background: var(--bg-hover);
}

.sk-act.use {
  background: var(--accent-soft);
  border-color: rgba(37, 99, 235, 0.28);
  color: var(--accent);
  font-weight: 500;
}

.sk-act.danger:hover:not(:disabled) {
  color: var(--danger);
  border-color: rgba(239, 68, 68, 0.35);
}

.sk-preview-acc {
  border-top: 1px solid var(--border-subtle);
  padding-top: 6px;
}

.sk-preview-sum {
  cursor: pointer;
  font-size: 11px;
  color: var(--text-muted);
  user-select: none;
}

.sk-preview-pre {
  margin: 6px 0 0;
  padding: 8px;
  border-radius: 6px;
  background: var(--bg-subtle);
  font-size: 11px;
  line-height: 1.5;
  white-space: pre-wrap;
  word-break: break-word;
  max-height: 200px;
  overflow-y: auto;
  color: var(--text-secondary);
}

.visually-hidden {
  position: absolute;
  width: 1px;
  height: 1px;
  overflow: hidden;
  clip: rect(0 0 0 0);
  white-space: nowrap;
}

.spin {
  animation: skSpin 0.8s linear infinite;
}

@keyframes skSpin {
  to {
    transform: rotate(360deg);
  }
}

@container drawer (max-width: 380px) {
  .sk-grid-2 {
    grid-template-columns: 1fr;
  }
}
</style>
