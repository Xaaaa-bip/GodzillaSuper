<template>
  <div class="ps-view">
    <header class="ps-header">
      <button type="button" class="ps-back-btn" @click="emit('close')">
        <DrawerIcons name="arrow-left" :size="14" />
        <span>返回对话</span>
      </button>
      <span class="ps-header-title">模型提供商配置</span>
      <span v-if="!canManage" class="ps-readonly-tag">只读</span>
    </header>

    <div class="ps-scroll">
      <!-- Saved Providers Strip -->
      <div class="ps-section">
        <div class="ps-sec-head">
          <span class="ps-sec-title">已配置的提供商</span>
          <button
            v-if="canManage"
            type="button"
            class="ps-ghost-btn"
            @click="createBlankProvider"
          >
            <DrawerIcons name="plus" :size="12" />
            <span>新增</span>
          </button>
        </div>
        <div class="ps-provider-chips">
          <button
            v-for="p in providers"
            :key="p.id"
            type="button"
            class="ps-pchip"
            :class="{ active: p.id === form.id }"
            @click="selectProvider(p)"
          >
            <span class="ps-dot" :class="{ ok: p.hasApiKey }" />
            <span class="truncate">{{ p.name || p.id }}</span>
          </button>
        </div>
      </div>

      <!-- Quick Provider Presets -->
      <div class="ps-section">
        <div class="ps-sec-head">
          <span class="ps-sec-title">快速预设（一键填充接口地址）</span>
        </div>
        <div class="ps-presets">
          <button
            v-for="pre in PRESETS"
            :key="pre.key"
            type="button"
            class="ps-preset-btn"
            :class="{ active: isPresetActive(pre) }"
            :disabled="!canManage"
            @click="applyPreset(pre)"
          >
            {{ pre.label }}
          </button>
        </div>
      </div>

      <!-- Connection Credentials -->
      <div class="ps-section ps-card">
        <div class="ps-row-2">
          <label class="ps-field">
            <span>提供商名称</span>
            <input v-model="form.name" type="text" :disabled="!canManage" placeholder="如 DeepSeek / OpenAI" />
          </label>
          <label class="ps-field">
            <span>API 协议</span>
            <select v-model="form.protocol" :disabled="!canManage">
              <option value="openai">OpenAI 兼容 (/v1)</option>
              <option value="anthropic">Anthropic (/v1/messages)</option>
            </select>
          </label>
        </div>

        <label class="ps-field">
          <span>API Base URL</span>
          <input
            v-model="form.baseUrl"
            type="url"
            class="mono"
            :disabled="!canManage"
            placeholder="https://api.openai.com/v1"
          />
        </label>

        <label class="ps-field">
          <span>API Key {{ form.hasApiKey ? '（已保存，留空保持不变）' : '' }}</span>
          <div class="ps-key-wrap">
            <input
              v-model="form.apiKey"
              :type="showKey ? 'text' : 'password'"
              class="mono"
              autocomplete="off"
              :disabled="!canManage"
              :placeholder="form.apiKeyMasked || 'sk-... (Ollama 本地可留空)'"
            />
            <button
              type="button"
              class="ps-eye-btn"
              :aria-label="showKey ? '隐藏密钥' : '显示密钥'"
              @click="showKey = !showKey"
            >
              <DrawerIcons :name="showKey ? 'eye-off' : 'eye'" :size="14" />
            </button>
          </div>
        </label>

        <div class="ps-fetch-bar">
          <button
            type="button"
            class="ps-btn accent"
            :disabled="fetching || !canManage || !form.baseUrl.trim()"
            @click="syncModelsFromApi"
          >
            <DrawerIcons name="refresh" :size="13" :class="{ spin: fetching }" />
            <span>{{ fetching ? '正在拉取模型...' : '从 API 获取模型列表' }}</span>
          </button>
          <button
            type="button"
            class="ps-btn"
            :disabled="testing || !canManage || !form.model.trim()"
            @click="onTest"
          >
            <DrawerIcons name="check" :size="13" />
            <span>{{ testing ? '测试中...' : '连通测试' }}</span>
          </button>
        </div>

        <div v-if="notice" class="ps-notice" :class="noticeType" role="status">
          {{ notice }}
        </div>
      </div>

      <!-- Dynamic API-Fetched Model Selector -->
      <div class="ps-section ps-card">
        <div class="ps-sec-head">
          <span class="ps-sec-title">
            选择模型
            <span v-if="modelList.length > 0" class="ps-count mono">({{ filteredModels.length }}/{{ modelList.length }})</span>
          </span>
          <button
            type="button"
            class="ps-ghost-btn"
            @click="manualInputOpen = !manualInputOpen"
          >
            {{ manualInputOpen ? '收起手动输入' : '手动填写 ID' }}
          </button>
        </div>

        <!-- Active Selected Model Pill -->
        <div class="ps-active-model">
          <DrawerIcons name="cpu" :size="13" />
          <span class="ps-active-label">当前默认模型:</span>
          <span class="mono ps-active-id truncate">{{ form.model || '未选择（请先点击上方获取模型列表）' }}</span>
        </div>

        <div v-if="manualInputOpen" class="ps-manual-row">
          <input
            v-model="form.model"
            type="text"
            class="mono"
            :disabled="!canManage"
            placeholder="仅在接口不支持 /models 时手动输入模型 ID"
          />
        </div>

        <div v-if="modelList.length > 0" class="ps-model-browser">
          <div class="ps-search-box">
            <DrawerIcons name="search" :size="13" />
            <input
              v-model="modelQuery"
              type="text"
              placeholder="搜索已拉取的模型（如 claude / gpt / deepseek / qwen）..."
            />
          </div>

          <div class="ps-model-list" role="listbox" aria-label="API 获取的模型列表">
            <button
              v-for="mid in filteredModels"
              :key="mid"
              type="button"
              role="option"
              class="ps-model-opt"
              :class="{ selected: form.model === mid }"
              :aria-selected="form.model === mid"
              :disabled="!canManage"
              @click="pickModel(mid)"
            >
              <span class="mono truncate">{{ mid }}</span>
              <DrawerIcons v-if="form.model === mid" name="check" :size="13" class="ps-check-ico" />
            </button>
            <div v-if="filteredModels.length === 0" class="ps-empty-models">
              没有匹配 “{{ modelQuery }}” 的模型
            </div>
          </div>
        </div>

        <div v-else class="ps-empty-models">
          填写 API Key 后点击「从 API 获取模型列表」，自动读取该接口下的全部可用模型。
        </div>

        <div class="ps-row-2 ps-advanced">
          <label class="ps-field">
            <span>Max Tokens</span>
            <input v-model.number="form.maxTokens" type="number" min="256" max="128000" :disabled="!canManage" />
          </label>
          <label class="ps-field">
            <span>Temperature</span>
            <input v-model.number="form.temperature" type="number" step="0.1" min="0" max="2" :disabled="!canManage" />
          </label>
        </div>
      </div>
    </div>

    <footer class="ps-footer">
      <button
        v-if="canManage && providers.length > 1 && providers.some((p) => p.id === form.id)"
        type="button"
        class="ps-btn danger"
        :disabled="saving"
        @click="deleteCurrentProvider"
      >
        <DrawerIcons name="trash" :size="13" />
        <span>删除</span>
      </button>
      <span style="flex: 1" />
      <button type="button" class="ps-btn" @click="emit('close')">取消</button>
      <button
        type="button"
        class="ps-btn primary"
        :disabled="saving || !canManage || !form.baseUrl.trim()"
        @click="onSave"
      >
        {{ saving ? '保存中...' : '保存并启用' }}
      </button>
    </footer>
  </div>
</template>

<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue';
import DrawerIcons from './DrawerIcons.vue';
import { fetchRemoteModels, saveLlmConfig, testLlmConfig } from './harnessApi';
import type { LlmModelConfig } from './types';

interface ProviderPreset {
  key: string;
  label: string;
  protocol: 'openai' | 'anthropic';
  baseUrl: string;
}

const PRESETS: ProviderPreset[] = [
  { key: 'openai', label: 'OpenAI', protocol: 'openai', baseUrl: 'https://api.openai.com/v1' },
  { key: 'anthropic', label: 'Anthropic', protocol: 'anthropic', baseUrl: 'https://api.anthropic.com' },
  { key: 'deepseek', label: 'DeepSeek', protocol: 'openai', baseUrl: 'https://api.deepseek.com/v1' },
  { key: 'openrouter', label: 'OpenRouter', protocol: 'openai', baseUrl: 'https://openrouter.ai/api/v1' },
  { key: 'siliconflow', label: '硅基流动', protocol: 'openai', baseUrl: 'https://api.siliconflow.cn/v1' },
  { key: 'dashscope', label: '通义千问', protocol: 'openai', baseUrl: 'https://dashscope.aliyuncs.com/compatible-mode/v1' },
  { key: 'zhipu', label: '智谱 GLM', protocol: 'openai', baseUrl: 'https://open.bigmodel.cn/api/paas/v4' },
  { key: 'moonshot', label: 'Kimi', protocol: 'openai', baseUrl: 'https://api.moonshot.cn/v1' },
  { key: 'gemini', label: 'Gemini', protocol: 'openai', baseUrl: 'https://generativelanguage.googleapis.com/v1beta/openai' },
  { key: 'ollama', label: 'Ollama 本地', protocol: 'openai', baseUrl: 'http://127.0.0.1:11434/v1' }
];

const props = defineProps<{
  providers: LlmModelConfig[];
  activeProviderId: string;
  canManage: boolean;
}>();

const emit = defineEmits<{
  (e: 'close'): void;
  (e: 'saved', payload: { defaultModelId: string; models: LlmModelConfig[] }): void;
}>();

const showKey = ref(false);
const fetching = ref(false);
const testing = ref(false);
const saving = ref(false);
const manualInputOpen = ref(false);
const modelQuery = ref('');
const notice = ref('');
const noticeType = ref<'ok' | 'err' | 'info'>('info');

const form = reactive<LlmModelConfig>({
  id: 'openai-default',
  name: 'OpenAI',
  protocol: 'openai',
  baseUrl: 'https://api.openai.com/v1',
  apiKey: '',
  apiKeyMasked: '',
  hasApiKey: false,
  model: '',
  maxTokens: 4096,
  temperature: 0.2,
  availableModels: [],
  enabled: true
});

const modelList = computed<string[]>(() => {
  const list = form.availableModels || [];
  if (form.model && !list.includes(form.model) && list.length > 0) {
    return [form.model, ...list];
  }
  return list;
});

const filteredModels = computed<string[]>(() => {
  const q = modelQuery.value.trim().toLowerCase();
  if (!q) return modelList.value.slice(0, 120);
  return modelList.value.filter((id) => id.toLowerCase().includes(q)).slice(0, 120);
});

watch(
  () => [props.providers, props.activeProviderId] as const,
  ([list, activeId]) => {
    const target = list.find((p) => p.id === activeId) || list[0];
    if (target) selectProvider(target);
  },
  { immediate: true }
);

function selectProvider(p: LlmModelConfig) {
  form.id = p.id;
  form.name = p.name || p.id;
  form.protocol = p.protocol === 'anthropic' ? 'anthropic' : 'openai';
  form.baseUrl = p.baseUrl || '';
  form.apiKey = '';
  form.apiKeyMasked = p.apiKeyMasked || '';
  form.hasApiKey = Boolean(p.hasApiKey);
  form.model = p.model || '';
  form.maxTokens = p.maxTokens || 4096;
  form.temperature = p.temperature ?? 0.2;
  form.availableModels = [...(p.availableModels || [])];
  form.enabled = p.enabled !== false;
  notice.value = '';
  modelQuery.value = '';
}

function createBlankProvider() {
  const idx = props.providers.length + 1;
  form.id = `provider-${idx}`;
  form.name = `提供商 ${idx}`;
  form.protocol = 'openai';
  form.baseUrl = 'https://api.openai.com/v1';
  form.apiKey = '';
  form.apiKeyMasked = '';
  form.hasApiKey = false;
  form.model = '';
  form.maxTokens = 4096;
  form.temperature = 0.2;
  form.availableModels = [];
  form.enabled = true;
  notice.value = '选择上方预设或填入接口地址与 API Key 后点击「从 API 获取模型列表」';
  noticeType.value = 'info';
}

function isPresetActive(pre: ProviderPreset): boolean {
  const norm = (s: string) => s.trim().replace(/\/+$/, '').toLowerCase();
  return form.protocol === pre.protocol && norm(form.baseUrl) === norm(pre.baseUrl);
}

function applyPreset(pre: ProviderPreset) {
  form.protocol = pre.protocol;
  form.baseUrl = pre.baseUrl;
  if (!form.name || form.name.startsWith('提供商') || form.name.startsWith('OpenAI 兼容')) {
    form.name = pre.label;
  }
  notice.value = `已应用 ${pre.label} 预设，填写 API Key 后点击「从 API 获取模型列表」`;
  noticeType.value = 'info';
}

function pickModel(id: string) {
  form.model = id;
}

async function syncModelsFromApi() {
  fetching.value = true;
  notice.value = '';
  try {
    const res = await fetchRemoteModels({
      id: form.id,
      protocol: form.protocol,
      baseUrl: form.baseUrl.trim(),
      apiKey: form.apiKey
    });
    const ids = (res.models || []).map((m) => m.id).filter(Boolean);
    form.availableModels = ids;
    if (ids.length === 0) {
      noticeType.value = 'err';
      notice.value = '接口返回 0 个模型，可点击「手动填写 ID」指定模型名';
      manualInputOpen.value = true;
    } else {
      if (!form.model || !ids.includes(form.model)) {
        form.model = pickBestDefaultModel(ids);
      }
      noticeType.value = 'ok';
      notice.value = `已从 API 获取 ${ids.length} 个可用模型`;
    }
  } catch (e) {
    noticeType.value = 'err';
    notice.value = `获取模型失败: ${(e as Error).message}`;
  } finally {
    fetching.value = false;
  }
}

function pickBestDefaultModel(ids: string[]): string {
  const prefer = ['claude-sonnet-4', 'claude-3-7', 'claude-3-5-sonnet', 'gpt-4o', 'deepseek-chat', 'deepseek-reasoner', 'qwen', 'gemini-2.5'];
  for (const p of prefer) {
    const hit = ids.find((x) => x.toLowerCase().includes(p));
    if (hit) return hit;
  }
  return ids[0] || '';
}

async function onTest() {
  testing.value = true;
  notice.value = '';
  try {
    const res = await testLlmConfig({ ...form });
    noticeType.value = 'ok';
    notice.value = `连通成功 (${res.latencyMs}ms · ${res.model}): ${res.reply || 'OK'}`;
  } catch (e) {
    noticeType.value = 'err';
    notice.value = `连通失败: ${(e as Error).message}`;
  } finally {
    testing.value = false;
  }
}

async function onSave() {
  saving.value = true;
  notice.value = '';
  try {
    // Auto-fetch models once if user hasn't fetched and didn't specify a model
    if (!form.model.trim() && (form.apiKey?.trim() || form.hasApiKey || form.baseUrl.includes('127.0.0.1') || form.baseUrl.includes('localhost'))) {
      try {
        const res = await fetchRemoteModels({
          id: form.id,
          protocol: form.protocol,
          baseUrl: form.baseUrl.trim(),
          apiKey: form.apiKey
        });
        const ids = (res.models || []).map((m) => m.id).filter(Boolean);
        if (ids.length > 0) {
          form.availableModels = ids;
          form.model = pickBestDefaultModel(ids);
        }
      } catch {
        // continue with validation below
      }
    }
    if (!form.model.trim()) {
      noticeType.value = 'err';
      notice.value = '请先点击「从 API 获取模型列表」选择模型，或手动填写模型 ID';
      saving.value = false;
      return;
    }

    const nextList: LlmModelConfig[] = props.providers.map((p) => ({
      ...p,
      apiKey: p.id === form.id ? form.apiKey : ''
    }));
    const idx = nextList.findIndex((p) => p.id === form.id);
    const updated: LlmModelConfig = {
      ...form,
      availableModels: [...(form.availableModels || [])]
    };
    if (idx >= 0) nextList[idx] = updated;
    else nextList.push(updated);

    const saved = await saveLlmConfig({
      defaultModelId: form.id,
      models: nextList
    });
    noticeType.value = 'ok';
    notice.value = '配置已保存';
    emit('saved', saved);
    emit('close');
  } catch (e) {
    noticeType.value = 'err';
    notice.value = (e as Error).message;
  } finally {
    saving.value = false;
  }
}

async function deleteCurrentProvider() {
  const remaining: LlmModelConfig[] = props.providers
    .filter((p) => p.id !== form.id)
    .map((p) => ({ ...p, apiKey: '' }));
  if (remaining.length === 0) return;
  saving.value = true;
  try {
    const saved = await saveLlmConfig({
      defaultModelId: remaining[0].id,
      models: remaining
    });
    emit('saved', saved);
    selectProvider(saved.models[0]);
  } catch (e) {
    noticeType.value = 'err';
    notice.value = (e as Error).message;
  } finally {
    saving.value = false;
  }
}
</script>

<style scoped>
.ps-view {
  height: 100%;
  display: flex;
  flex-direction: column;
  min-height: 0;
  background: var(--bg-panel);
}

.ps-header {
  height: 40px;
  flex-shrink: 0;
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 0 12px;
  border-bottom: 1px solid var(--border);
  background: var(--bg-elevated);
}

.ps-back-btn {
  min-block-size: 26px;
  padding: 3px 8px;
  font-size: 12px;
  border: 1px solid var(--border);
  border-radius: 6px;
  background: var(--bg-panel);
  color: var(--text);
  gap: 5px;
}

.ps-back-btn:hover {
  background: var(--bg-hover);
}

.ps-header-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--text);
}

.ps-readonly-tag {
  margin-left: auto;
  font-size: 11px;
  color: var(--text-muted);
}

.ps-scroll {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding: 12px;
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.ps-section {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.ps-card {
  padding: 11px 12px;
  border: 1px solid var(--border);
  border-radius: 10px;
  background: var(--bg-elevated);
}

.ps-sec-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.ps-sec-title {
  font-size: 12px;
  font-weight: 600;
  color: var(--text);
}

.ps-count {
  font-weight: 400;
  color: var(--text-muted);
  margin-left: 4px;
}

.ps-ghost-btn {
  min-block-size: 24px;
  padding: 2px 8px;
  font-size: 11.5px;
  border: 1px solid transparent;
  border-radius: 6px;
  background: transparent;
  color: var(--accent);
  gap: 4px;
}

.ps-ghost-btn:hover {
  background: var(--accent-soft);
}

.ps-provider-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.ps-pchip {
  min-block-size: 28px;
  padding: 3px 10px;
  border-radius: 99px;
  border: 1px solid var(--border);
  background: var(--bg-elevated);
  font-size: 12px;
  color: var(--text-muted);
  gap: 6px;
  max-width: 180px;
}

.ps-pchip.active {
  border-color: var(--accent);
  background: var(--accent-soft);
  color: var(--accent);
  font-weight: 600;
}

.ps-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--text-muted);
  flex-shrink: 0;
}

.ps-dot.ok {
  background: var(--ok);
}

.ps-presets {
  display: flex;
  flex-wrap: wrap;
  gap: 5px;
}

.ps-preset-btn {
  min-block-size: 25px;
  padding: 2px 9px;
  font-size: 11.5px;
  font-weight: 500;
  border-radius: 6px;
  border: 1px solid var(--border);
  background: var(--bg-panel);
  color: var(--text-muted);
}

.ps-preset-btn:hover:not(:disabled) {
  border-color: var(--border-strong);
  color: var(--text);
}

.ps-preset-btn.active {
  border-color: var(--accent);
  background: var(--accent-soft);
  color: var(--accent);
}

.ps-row-2 {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 8px;
}

.ps-field {
  display: flex;
  flex-direction: column;
  gap: 4px;
  font-size: 11.5px;
  color: var(--text-muted);
}

.ps-field input,
.ps-field select {
  padding: 6px 9px;
  font-size: 12.5px;
  border: 1px solid var(--border-strong);
  border-radius: 7px;
  background: var(--bg-panel);
  color: var(--text);
}

.ps-field input:focus-visible,
.ps-field select:focus-visible {
  outline: 2px solid var(--accent);
  outline-offset: 1px;
}

.ps-key-wrap {
  position: relative;
  display: flex;
  align-items: center;
}

.ps-key-wrap input {
  width: 100%;
  padding-right: 34px;
}

.ps-eye-btn {
  position: absolute;
  right: 4px;
  min-block-size: 24px;
  min-inline-size: 26px;
  padding: 2px;
  border: none;
  background: transparent;
  color: var(--text-muted);
}

.ps-eye-btn:hover {
  color: var(--text);
  background: transparent;
}

.ps-fetch-bar {
  display: flex;
  gap: 7px;
  flex-wrap: wrap;
}

.ps-btn {
  min-block-size: 30px;
  padding: 4px 11px;
  font-size: 12px;
  font-weight: 500;
  border-radius: 7px;
  border: 1px solid var(--border-strong);
  background: var(--bg-panel);
  color: var(--text);
  gap: 5px;
}

.ps-btn.accent {
  border-color: color-mix(in srgb, var(--accent) 55%, var(--border));
  background: var(--accent-soft);
  color: var(--accent);
  font-weight: 600;
}

.ps-btn.primary {
  background: var(--accent);
  border-color: var(--accent);
  color: #ffffff;
  font-weight: 600;
}

.ps-btn.danger {
  border-color: color-mix(in srgb, var(--danger) 45%, var(--border));
  color: var(--danger);
}

.ps-notice {
  font-size: 12px;
  padding: 6px 9px;
  border-radius: 6px;
  border: 1px solid var(--border);
  background: var(--bg-panel);
  color: var(--text-muted);
}

.ps-notice.ok {
  border-color: color-mix(in srgb, var(--ok) 40%, var(--border));
  color: var(--ok);
  background: color-mix(in srgb, var(--ok) 8%, var(--bg-panel));
}

.ps-notice.err {
  border-color: color-mix(in srgb, var(--danger) 45%, var(--border));
  color: var(--danger);
  background: var(--danger-soft);
}

.ps-active-model {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 6px 9px;
  border-radius: 7px;
  background: var(--bg-panel);
  border: 1px solid var(--border);
  font-size: 12px;
}

.ps-active-label {
  color: var(--text-muted);
  flex-shrink: 0;
}

.ps-active-id {
  font-weight: 600;
  color: var(--accent);
}

.ps-manual-row input {
  width: 100%;
  padding: 6px 9px;
  font-size: 12px;
  border: 1px solid var(--border-strong);
  border-radius: 7px;
  background: var(--bg-panel);
  color: var(--text);
}

.ps-model-browser {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.ps-search-box {
  display: flex;
  align-items: center;
  gap: 7px;
  padding: 0 9px;
  border: 1px solid var(--border-strong);
  border-radius: 7px;
  background: var(--bg-panel);
  color: var(--text-muted);
}

.ps-search-box input {
  flex: 1;
  border: none;
  background: transparent;
  padding: 6px 0;
  font-size: 12px;
  color: var(--text);
  outline: none;
}

.ps-model-list {
  max-height: 190px;
  overflow-y: auto;
  border: 1px solid var(--border);
  border-radius: 7px;
  background: var(--bg-panel);
  padding: 4px;
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.ps-model-opt {
  width: 100%;
  justify-content: space-between;
  border: none;
  border-radius: 5px;
  padding: 5px 8px;
  font-size: 12px;
  font-weight: 400;
  background: transparent;
  color: var(--text);
}

.ps-model-opt:hover:not(:disabled) {
  background: var(--bg-hover);
}

.ps-model-opt.selected {
  background: var(--accent-soft);
  color: var(--accent);
  font-weight: 600;
}

.ps-check-ico {
  flex-shrink: 0;
}

.ps-empty-models {
  font-size: 12px;
  color: var(--text-muted);
  padding: 10px 8px;
  text-align: center;
}

.ps-advanced {
  padding-top: 4px;
}

.ps-footer {
  flex-shrink: 0;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 10px 12px;
  border-top: 1px solid var(--border);
  background: var(--bg-elevated);
}

.spin {
  animation: psSpin 0.8s linear infinite;
}

@keyframes psSpin {
  to { transform: rotate(360deg); }
}

@container drawer (max-width: 380px) {
  .ps-row-2 {
    grid-template-columns: 1fr;
  }
}

@container drawer (min-width: 720px) {
  .ps-scroll > * {
    width: 100%;
    max-width: 780px;
    margin-inline: auto;
  }
}
</style>
