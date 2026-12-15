<template>
  <dialog ref="dialogRef" aria-labelledby="eff-dlg-title" @close="onClose">
    <div class="dialog-head">
      <h2 id="eff-dlg-title">
        <DesktopIcons name="effects" :size="15" /> 界面效果 (UiEffectsSettingsPanel)
      </h2>
      <button type="button" class="sm" @click="close">关闭</button>
    </div>

    <div class="dialog-body eff-stack">
      <div class="field">
        <label>主题模式 (Color Scheme)</label>
        <div style="display:flex;gap:8px;flex-wrap:wrap;">
          <button type="button" :class="{ primary: draft.colorScheme === 'light' }" @click="draft.colorScheme = 'light'">
            GSL5 原版浅色 (FlatLaf Light)
          </button>
          <button type="button" :class="{ primary: draft.colorScheme === 'dark' }" @click="draft.colorScheme = 'dark'">
            暗夜模式 (Dark)
          </button>
          <button type="button" :class="{ primary: draft.colorScheme === 'auto' }" @click="draft.colorScheme = 'auto'">
            跟随系统
          </button>
        </div>
      </div>

      <label class="chk-row">
        <input v-model="draft.auroraEnabled" type="checkbox" />
        启用极光炫彩渐变（状态栏与运行日志标题栏，对应 AuroraBarPanel）
      </label>

      <div class="grid-2">
        <div class="field">
          <label>界面字号 ({{ draft.fontSize }}px)</label>
          <input v-model.number="draft.fontSize" type="range" min="12" max="15" step="1" />
        </div>
        <div class="field">
          <label>表格行高 ({{ draft.rowHeight }}px)</label>
          <input v-model.number="draft.rowHeight" type="range" min="24" max="36" step="2" />
        </div>
      </div>

      <div class="sec-title">自定义配色 (ModernUi.UiColors)</div>
      <div class="color-grid">
        <label class="clr-item"><span>主题强调色</span><input v-model="draft.accent" type="color" /></label>
        <label class="clr-item"><span>选中行背景</span><input v-model="draft.selectionBg" type="color" /></label>
        <label class="clr-item"><span>表格背景</span><input v-model="draft.tableBg" type="color" /></label>
        <label class="clr-item"><span>斑马交替行</span><input v-model="draft.tableAlt" type="color" /></label>
        <label class="clr-item"><span>状态栏背景</span><input v-model="draft.statusBg" type="color" /></label>
        <label class="clr-item"><span>日志区背景</span><input v-model="draft.logBg" type="color" /></label>
      </div>
    </div>

    <div class="dialog-foot">
      <button type="button" @click="resetDefault">恢复原版默认</button>
      <div style="flex:1;"></div>
      <button type="button" @click="close">取消</button>
      <button type="button" class="primary" @click="applyAndClose">应用设置</button>
    </div>
  </dialog>
</template>

<script setup lang="ts">
import { reactive, ref } from 'vue';
import DesktopIcons from './DesktopIcons.vue';
import { DEFAULT_UI_EFFECTS, type UiEffectsConfig } from '../types';

const emit = defineEmits<{
  (e: 'apply', cfg: UiEffectsConfig): void;
}>();

const dialogRef = ref<HTMLDialogElement | null>(null);
const draft = reactive<UiEffectsConfig>({ ...DEFAULT_UI_EFFECTS });

function open(current: UiEffectsConfig) {
  Object.assign(draft, DEFAULT_UI_EFFECTS, current);
  dialogRef.value?.showModal();
}

function resetDefault() {
  Object.assign(draft, DEFAULT_UI_EFFECTS);
  emit('apply', { ...draft });
}

function applyAndClose() {
  emit('apply', { ...draft });
  close();
}

function close() {
  dialogRef.value?.close();
}

function onClose() {
  if (dialogRef.value) dialogRef.value.returnValue = '';
}

defineExpose({ open, close });
</script>

<style scoped>
.eff-stack {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.chk-row {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  font-size: 12.5px;
}

.sec-title {
  font-size: 12px;
  font-weight: 700;
  color: var(--text-muted);
  border-top: 1px solid var(--border);
  padding-top: 8px;
}

.color-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 8px;
}

.clr-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 5px 8px;
  border: 1px solid var(--border);
  border-radius: 4px;
  font-size: 12px;
}

.clr-item input[type='color'] {
  width: 34px;
  height: 22px;
  padding: 1px;
  cursor: pointer;
}
</style>
