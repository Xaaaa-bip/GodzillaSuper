<template>
  <div ref="containerRef" class="monaco-host" :style="{ height: height || '260px' }" />
</template>

<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch } from 'vue';
import * as monaco from 'monaco-editor';
import editorWorker from 'monaco-editor/esm/vs/editor/editor.worker?worker';
import jsonWorker from 'monaco-editor/esm/vs/language/json/json.worker?worker';

if (!(self as unknown as { MonacoEnvironment?: unknown }).MonacoEnvironment) {
  (self as unknown as { MonacoEnvironment: unknown }).MonacoEnvironment = {
    getWorker(_moduleId: string, label: string) {
      if (label === 'json') return new jsonWorker();
      return new editorWorker();
    }
  };
}

const props = withDefaults(
  defineProps<{
    modelValue: string;
    language?: string;
    readOnly?: boolean;
    height?: string;
    renderLineHighlight?: 'none' | 'gutter' | 'line' | 'all';
  }>(),
  {
    language: 'plaintext',
    readOnly: false,
    height: '260px',
    renderLineHighlight: 'line'
  }
);

const emit = defineEmits<{
  (e: 'update:modelValue', v: string): void;
}>();

const containerRef = ref<HTMLElement | null>(null);
let editor: monaco.editor.IStandaloneCodeEditor | null = null;
let muteEmit = false;
let observer: MutationObserver | null = null;
let resizeObs: ResizeObserver | null = null;

function resolveMonacoTheme(): string {
  const meta = document.querySelector('meta[name="color-scheme"]')?.getAttribute('content') || 'light dark';
  if (meta === 'dark') return 'vs-dark';
  if (meta === 'light') return 'vs';
  return window.matchMedia?.('(prefers-color-scheme: dark)').matches ? 'vs-dark' : 'vs';
}

onMounted(() => {
  if (!containerRef.value) return;
  editor = monaco.editor.create(containerRef.value, {
    value: props.modelValue || '',
    language: props.language,
    readOnly: props.readOnly,
    theme: resolveMonacoTheme(),
    automaticLayout: false,
    minimap: { enabled: false },
    fontSize: 12.5,
    fontFamily: "'JetBrains Mono', 'Cascadia Code', Consolas, monospace",
    scrollBeyondLastLine: false,
    renderLineHighlight: props.renderLineHighlight,
    tabSize: 2
  });

  editor.onDidChangeModelContent(() => {
    if (muteEmit || !editor) return;
    emit('update:modelValue', editor.getValue());
  });

  const metaEl = document.querySelector('meta[name="color-scheme"]');
  if (metaEl) {
    observer = new MutationObserver(() => {
      monaco.editor.setTheme(resolveMonacoTheme());
    });
    observer.observe(metaEl, { attributes: true, attributeFilter: ['content'] });
  }
  window.addEventListener('gsl5:drawer-resize', onDrawerResize);
  resizeObs = new ResizeObserver(() => {
    if (document.documentElement.dataset.drawerResizing === 'true') return;
    editor?.layout();
  });
  resizeObs.observe(containerRef.value);
});

function onDrawerResize() {
  editor?.layout();
}

watch(
  () => props.modelValue,
  (val) => {
    if (!editor) return;
    if (editor.getValue() !== (val ?? '')) {
      muteEmit = true;
      editor.setValue(val ?? '');
      muteEmit = false;
    }
  }
);

watch(
  () => props.language,
  (lang) => {
    const model = editor?.getModel();
    if (model && lang) {
      monaco.editor.setModelLanguage(model, lang);
    }
  }
);

onBeforeUnmount(() => {
  window.removeEventListener('gsl5:drawer-resize', onDrawerResize);
  resizeObs?.disconnect();
  observer?.disconnect();
  editor?.dispose();
  editor = null;
});
</script>

<style scoped>
.monaco-host {
  width: 100%;
  height: 100%;
  border: 1px solid var(--border);
  border-radius: var(--radius);
  overflow: hidden;
}
</style>
