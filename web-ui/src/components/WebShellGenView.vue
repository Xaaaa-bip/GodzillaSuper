<template>
  <div class="gen-wrap">
    <!-- Exact Desktop GenerateShellLoder 4x3 Grid -->
    <div class="gen-grid">
      <div class="field">
        <label>运行时</label>
        <select v-model="form.payload" @change="onRuntimeChanged">
          <option v-for="rt in runtimes" :key="rt.value" :value="rt.value">{{ rt.label }}</option>
        </select>
      </div>

      <div class="field">
        <label>算法</label>
        <select v-model="form.cryption" @change="onAlgorithmChanged">
          <option v-for="alg in algorithms" :key="alg.value" :value="alg.value">{{ alg.label }}</option>
        </select>
      </div>

      <div class="field">
        <label>后缀</label>
        <select v-model="form.suffix" @change="onSuffixChanged">
          <option v-for="s in suffixChoices" :key="s" :value="s">.{{ s }}</option>
        </select>
      </div>

      <div class="field">
        <label>Pass</label>
        <div class="input-rand">
          <input v-model="form.password" type="text" class="mono" style="flex:1;" />
          <button type="button" class="sm" @click="form.password = randAlphaNum(8)">随机</button>
        </div>
      </div>

      <div class="field">
        <label>Key</label>
        <div class="input-rand">
          <input v-model="form.secretKey" type="text" class="mono" style="flex:1;" />
          <button type="button" class="sm" @click="form.secretKey = randHex(16)">随机</button>
        </div>
      </div>

      <div class="field">
        <label>C2模板</label>
        <select v-model="form.c2Template" :disabled="!isC2" @change="onC2TemplateChanged">
          <option v-for="tpl in c2Templates" :key="tpl.value" :value="tpl.value">{{ tpl.label }}</option>
        </select>
      </div>

      <div class="field">
        <label>混淆</label>
        <select v-model="form.obfuscation" @change="syncEscapeControlDefaults">
          <option v-for="obf in obfuscations" :key="obf.value" :value="obf.value">{{ obf.label }}</option>
        </select>
      </div>

      <div class="field">
        <label>混淆方式</label>
        <select v-model="form.escapeMethod" :disabled="!isJspEscape || form.randomConfusion">
          <option v-for="em in escapeMethods" :key="em.value" :value="em.value">{{ em.label }}</option>
        </select>
      </div>

      <div class="field">
        <label>编码</label>
        <select v-model="form.encoding">
          <option v-for="enc in encodings" :key="enc.value" :value="enc.value">{{ enc.label }}</option>
        </select>
      </div>

      <div class="field">
        <label>Profile</label>
        <select v-model="form.c2Profile" :disabled="!isC2">
          <option v-for="cp in c2Profiles" :key="cp" :value="cp">{{ cp }}</option>
        </select>
      </div>

      <div class="field">
        <label>双重混淆</label>
        <select v-model="form.doubleConfusion" :disabled="!isJspEscape">
          <option :value="false">关闭</option>
          <option :value="true">开启</option>
        </select>
      </div>

      <div class="field">
        <label>随机混淆</label>
        <select v-model="form.randomConfusion" :disabled="!isJspEscape">
          <option :value="false">关闭</option>
          <option :value="true">开启</option>
        </select>
      </div>
    </div>

    <!-- Centered Desktop Action Bar -->
    <div class="gen-actions">
      <button type="button" :disabled="!generated" @click="saveToFile">
        <DesktopIcons name="import" :size="13" /> 保存到文件
      </button>
      <button type="button" :disabled="!hasPreviewContent" @click="copyToClipboard">
        <DesktopIcons name="copy" :size="13" /> {{ copied ? '已复制' : '复制到剪切板' }}
      </button>
      <button type="button" class="primary" :disabled="loading" @click="generate">
        <DesktopIcons name="generate" :size="13" /> {{ loading ? '生成中...' : '生成' }}
      </button>
    </div>

    <div v-if="error" class="error-banner">{{ error }}</div>

    <!-- Editable Preview Pane (matches desktop bytesToSave edited override) -->
    <div class="gen-preview">
      <div class="preview-head">
        <span>生成结果预览</span>
        <span v-if="generated" class="badge mono">{{ generated.filename }} · {{ generated.size }} bytes</span>
      </div>
      <MonacoCodeEditor
        v-model="previewText"
        :read-only="false"
        :language="previewLanguage"
        height="340px"
      />
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue';
import { apiRequest } from '../api/client';
import DesktopIcons from './DesktopIcons.vue';
import MonacoCodeEditor from './MonacoCodeEditor.vue';
import type { Capabilities, GeneratorNamedOption } from '../types';

const PLACEHOLDER = '生成结果将显示在这里';
const props = defineProps<{ capabilities: Capabilities }>();

const form = reactive({
  payload: 'JavaDynamicPayload',
  cryption: 'JAVA_XOR_IMAGE',
  suffix: 'jsp',
  password: 'pass',
  secretKey: 'key',
  c2Template: '',
  obfuscation: 'none',
  escapeMethod: 'random',
  encoding: 'none',
  c2Profile: '',
  doubleConfusion: false,
  randomConfusion: false
});

const loading = ref(false);
const copied = ref(false);
const error = ref('');
const previewText = ref(PLACEHOLDER);
const generated = ref<{
  filename: string;
  suffix: string;
  size: number;
  binary: boolean;
  base64: string;
  preview: string;
} | null>(null);

const genMeta = computed(() => props.capabilities.generator);

const runtimes = computed<GeneratorNamedOption[]>(() => {
  if (genMeta.value?.runtimes?.length) return genMeta.value.runtimes;
  return (props.capabilities.payloads || []).map((p) => ({ value: p, label: p }));
});

const algorithms = computed<GeneratorNamedOption[]>(() => {
  const byP = genMeta.value?.algorithmsByPayload?.[form.payload];
  if (byP?.length) return byP;
  return (props.capabilities.cryptions?.[form.payload] || []).map((c) => ({
    value: c,
    label: c,
    isC2: c.toUpperCase().includes('C2'),
    suffixes: []
  }));
});

const selectedAlgoObj = computed(() => algorithms.value.find((a) => a.value === form.cryption) || null);
const isC2 = computed(() => Boolean(selectedAlgoObj.value?.isC2));

const c2Profiles = computed<string[]>(() => {
  if (!isC2.value) return [];
  return props.capabilities.c2ProfilesByPayload?.[form.payload] || props.capabilities.c2Profiles || [];
});

const c2Templates = computed<GeneratorNamedOption[]>(() => {
  if (!isC2.value) return [];
  return genMeta.value?.c2TemplatesByPayload?.[form.payload] || [];
});

const suffixChoices = computed<string[]>(() => {
  if (isC2.value) {
    const tpl = c2Templates.value.find((t) => t.value === form.c2Template);
    if (tpl?.suffixes?.length) return tpl.suffixes;
  } else if (selectedAlgoObj.value?.suffixes?.length) {
    return selectedAlgoObj.value.suffixes;
  }
  const p = form.payload.toLowerCase();
  if (p.includes('php')) return ['php'];
  if (p.includes('csharp')) return ['aspx'];
  if (p.includes('netcore')) return ['cshtml'];
  if (p.includes('asp')) return ['asp'];
  return ['jsp', 'jspx'];
});

const processorBundle = computed(() => {
  const map = genMeta.value?.processorsBySuffix || {};
  return map[form.suffix] || map[form.suffix.toLowerCase()] || null;
});

const obfuscations = computed<GeneratorNamedOption[]>(() => {
  if (processorBundle.value?.obfuscations?.length) return processorBundle.value.obfuscations;
  return (props.capabilities.processors || ['none']).map((p) => ({ value: p, label: p === 'none' ? '关闭' : p }));
});

const encodings = computed<GeneratorNamedOption[]>(() => {
  if (processorBundle.value?.encodings?.length) return processorBundle.value.encodings;
  return [{ value: 'none', label: '关闭' }];
});

const escapeMethods = computed<GeneratorNamedOption[]>(() => {
  if (genMeta.value?.escapeMethods?.length) return genMeta.value.escapeMethods;
  return [{ value: 'random', label: '随机' }, ...(props.capabilities.jspEscapeMethods || []).map((m) => ({ value: m, label: m }))];
});

const isJspEscape = computed(() => form.obfuscation.toLowerCase().includes('jspescapes'));
const hasPreviewContent = computed(() => Boolean(previewText.value && previewText.value !== PLACEHOLDER));

const previewLanguage = computed(() => {
  const s = (generated.value?.suffix || form.suffix || '').toLowerCase();
  if (s === 'php') return 'php';
  if (s === 'aspx' || s === 'ashx' || s === 'asmx' || s === 'cshtml') return 'csharp';
  if (s === 'js') return 'javascript';
  return 'xml';
});

onMounted(initDefaults);
watch(() => props.capabilities, initDefaults);

function initDefaults() {
  if (!runtimes.value.some((r) => r.value === form.payload)) {
    const javaRt = runtimes.value.find((r) => r.value === 'JavaDynamicPayload');
    form.payload = javaRt?.value || runtimes.value[0]?.value || 'JavaDynamicPayload';
  }
  onRuntimeChanged();
}

function onRuntimeChanged() {
  const preferredXor = algorithms.value.find((a) => a.value.toUpperCase().includes('XOR_IMAGE'));
  if (!algorithms.value.some((a) => a.value === form.cryption)) {
    form.cryption = preferredXor?.value || algorithms.value[0]?.value || '';
  }
  onAlgorithmChanged();
}

function onAlgorithmChanged() {
  if (isC2.value) {
    form.c2Profile = c2Profiles.value.includes(form.c2Profile) ? form.c2Profile : (c2Profiles.value[0] || '');
    const nonMem = c2Templates.value.find((t) => !t.value.toLowerCase().includes('memoryshell'));
    if (!c2Templates.value.some((t) => t.value === form.c2Template)) {
      form.c2Template = nonMem?.value || c2Templates.value[0]?.value || '';
    }
  } else {
    form.c2Profile = '';
    form.c2Template = '';
  }
  onC2TemplateChanged();
}

function onC2TemplateChanged() {
  if (suffixChoices.value.length > 0 && !suffixChoices.value.includes(form.suffix)) {
    form.suffix = suffixChoices.value[0];
  }
  onSuffixChanged();
}

function onSuffixChanged() {
  if (!obfuscations.value.some((o) => o.value === form.obfuscation)) {
    form.obfuscation = 'none';
  }
  if (!encodings.value.some((e) => e.value === form.encoding)) {
    form.encoding = 'none';
  }
  syncEscapeControlDefaults();
}

function syncEscapeControlDefaults() {
  if (!isJspEscape.value) {
    form.doubleConfusion = false;
    form.randomConfusion = false;
  }
}

function randFromCharset(charset: string, len: number): string {
  const bytes = new Uint32Array(len);
  window.crypto.getRandomValues(bytes);
  let out = '';
  for (let i = 0; i < len; i++) {
    out += charset.charAt(bytes[i] % charset.length);
  }
  return out;
}

function randAlphaNum(len: number): string {
  return randFromCharset('abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789', len);
}

function randHex(len: number): string {
  return randFromCharset('0123456789abcdef', len);
}

async function generate() {
  loading.value = true;
  error.value = '';
  copied.value = false;
  try {
    const res = await apiRequest<typeof generated.value>('/api/webshell/generate', {
      method: 'POST',
      body: JSON.stringify({
        payload: form.payload,
        cryption: form.cryption,
        suffix: form.suffix,
        password: form.password,
        secretKey: form.secretKey,
        c2Template: form.c2Template,
        c2Profile: form.c2Profile,
        obfuscation: form.obfuscation,
        escapeMethod: form.escapeMethod,
        encoding: form.encoding,
        doubleConfusion: form.doubleConfusion,
        randomConfusion: form.randomConfusion
      })
    });
    generated.value = res;
    previewText.value = res?.preview || PLACEHOLDER;
  } catch (e) {
    error.value = (e as Error).message;
  } finally {
    loading.value = false;
  }
}

async function copyToClipboard() {
  if (!hasPreviewContent.value) return;
  try {
    await navigator.clipboard.writeText(previewText.value);
    copied.value = true;
    setTimeout(() => { copied.value = false; }, 1800);
  } catch {
    error.value = '浏览器剪贴板访问受限，请直接全选复制或点击“保存到文件”';
  }
}

function saveToFile() {
  if (!generated.value) return;
  let blob: Blob;
  if (previewText.value !== generated.value.preview && !generated.value.binary) {
    blob = new Blob([previewText.value], { type: 'text/plain;charset=utf-8' });
  } else {
    const raw = atob(generated.value.base64);
    const bytes = new Uint8Array(raw.length);
    for (let i = 0; i < raw.length; i++) bytes[i] = raw.charCodeAt(i);
    blob = new Blob([bytes], { type: 'application/octet-stream' });
  }
  const a = document.createElement('a');
  a.href = URL.createObjectURL(blob);
  a.download = generated.value.filename;
  a.click();
  URL.revokeObjectURL(a.href);
}
</script>

<style scoped>
.gen-wrap {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.gen-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 10px 12px;
}

.input-rand {
  display: flex;
  gap: 4px;
}

.gen-actions {
  display: flex;
  justify-content: center;
  align-items: center;
  gap: 10px;
  padding: 2px 0;
}

.gen-preview {
  display: flex;
  flex-direction: column;
  border: 1px solid var(--border);
  border-radius: 4px;
  overflow: hidden;
}

.preview-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 5px 10px;
  background: var(--bg-elevated);
  border-bottom: 1px solid var(--border);
  font-size: 12px;
  font-weight: 600;
}

@media (max-width: 780px) {
  .gen-grid {
    grid-template-columns: 1fr;
  }
}
</style>
