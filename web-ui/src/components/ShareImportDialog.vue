<template>
  <dialog ref="dialogRef" aria-labelledby="share-dlg-title" @close="onClose">
    <div class="dialog-head">
      <h2 id="share-dlg-title">
        <DesktopIcons :name="mode === 'export' ? 'copy' : 'import'" :size="15" />
        {{ mode === 'export' ? '分享链接 (gsl5://)' : '导入链接 / JSON 资产' }}
      </h2>
      <button type="button" class="sm" @click="close">关闭</button>
    </div>

    <div class="dialog-body" style="display:flex;flex-direction:column;gap:10px;">
      <div v-if="err" class="error-banner">{{ err }}</div>
      <div v-if="infoMsg" class="badge ok" style="align-self:flex-start;">{{ infoMsg }}</div>

      <template v-if="mode === 'export'">
        <div style="font-size:12.5px;color:var(--text-muted);">
          已打包 <strong>{{ exportCount }}</strong> 条 Shell（与 GSL5 桌面版 <code>gsl5://import?data=...</code> 链接完全互通，支持多选）：
        </div>
        <textarea v-model="linkText" rows="6" readonly class="mono" />
        <div style="display:flex;gap:8px;justify-content:flex-end;">
          <button type="button" class="primary" @click="copyLink">复制分享链接</button>
          <button type="button" @click="close">完成</button>
        </div>
      </template>

      <template v-else>
        <div style="font-size:12.5px;color:var(--text-muted);">
          把 <code>gsl5://import?data=...</code> 链接或导出的 JSON 数组粘贴到下面，点击「立即导入」：
        </div>
        <textarea
          v-model="linkText"
          rows="7"
          class="mono"
          placeholder="gsl5://import?data=H4sIAAAAAAAA..."
        />
        <div style="display:flex;gap:8px;align-items:center;justify-content:space-between;flex-wrap:wrap;">
          <div style="display:flex;gap:6px;">
            <button type="button" class="sm" @click="pasteFromClipboard">从剪贴板粘贴</button>
            <label class="sm file-btn">
              选择 JSON 文件<input type="file" accept=".json" hidden @change="onJsonFile" />
            </label>
          </div>
          <div style="display:flex;gap:6px;">
            <button type="button" @click="close">取消</button>
            <button type="button" class="primary" :disabled="busy || !linkText.trim()" @click="doImport">
              {{ busy ? '导入中...' : '立即导入' }}
            </button>
          </div>
        </div>
      </template>
    </div>
  </dialog>
</template>

<script setup lang="ts">
import { ref } from 'vue';
import { apiRequest } from '../api/client';
import DesktopIcons from './DesktopIcons.vue';

const emit = defineEmits<{
  (e: 'imported', count: number): void;
  (e: 'log', source: string, action: string, detail: string, level?: 'info' | 'ok' | 'warn' | 'err'): void;
}>();

const dialogRef = ref<HTMLDialogElement | null>(null);
const mode = ref<'export' | 'import'>('import');
const linkText = ref('');
const exportCount = ref(0);
const busy = ref(false);
const err = ref('');
const infoMsg = ref('');

async function openExport(shellIds: string[]) {
  mode.value = 'export';
  err.value = '';
  infoMsg.value = '';
  linkText.value = '';
  exportCount.value = 0;
  dialogRef.value?.showModal();
  try {
    const res = await apiRequest<{ link: string; count: number }>('/api/shells/share-links', {
      method: 'POST',
      body: JSON.stringify({ shellIds })
    });
    linkText.value = res.link;
    exportCount.value = res.count;
    try {
      await navigator.clipboard.writeText(res.link);
      infoMsg.value = `已导出 ${res.count} 条并自动复制到剪贴板`;
    } catch {
      infoMsg.value = `已生成 ${res.count} 条分享链接，请点击复制`;
    }
    emit('log', '主界面', '生成分享链接', `count=${res.count}`, 'ok');
  } catch (e) {
    err.value = (e as Error).message;
  }
}

async function openImport() {
  mode.value = 'import';
  err.value = '';
  infoMsg.value = '';
  linkText.value = '';
  dialogRef.value?.showModal();
  try {
    const clip = await navigator.clipboard.readText();
    if (clip && clip.trim().startsWith('gsl5://import?data=')) {
      linkText.value = clip.trim();
    }
  } catch {
    // ignore clipboard read permission
  }
}

async function pasteFromClipboard() {
  err.value = '';
  try {
    const clip = await navigator.clipboard.readText();
    if (clip) linkText.value = clip.trim();
  } catch {
    err.value = '浏览器未授予读取剪贴板权限，请手动 Ctrl+V 粘贴';
  }
}

async function onJsonFile(ev: Event) {
  const f = (ev.target as HTMLInputElement).files?.[0];
  if (!f) return;
  linkText.value = await f.text();
}

async function copyLink() {
  try {
    await navigator.clipboard.writeText(linkText.value);
    infoMsg.value = '已复制到剪贴板';
  } catch {
    err.value = '复制失败，请手动 Ctrl+C';
  }
}

async function doImport() {
  const raw = linkText.value.trim();
  if (!raw) return;
  busy.value = true;
  err.value = '';
  infoMsg.value = '';
  try {
    let imported = 0;
    if (raw.startsWith('gsl5://import?data=')) {
      const res = await apiRequest<{ imported: number; skipped: number }>('/api/shells/import-links', {
        method: 'POST',
        body: JSON.stringify({ link: raw })
      });
      imported = res.imported;
      infoMsg.value = `导入完成：成功 ${res.imported} 条，跳过 ${res.skipped} 条`;
    } else {
      const arr = JSON.parse(raw);
      const list = Array.isArray(arr) ? arr : (arr.shells || []);
      const res = await apiRequest<{ imported: number }>('/api/shells/import', {
        method: 'POST',
        body: JSON.stringify({ shells: list })
      });
      imported = res.imported;
      infoMsg.value = `JSON 导入完成：成功 ${imported} 条`;
    }
    emit('log', '主界面', '导入 Shell', `成功 ${imported} 条`, 'ok');
    emit('imported', imported);
  } catch (e) {
    err.value = (e as Error).message;
  } finally {
    busy.value = false;
  }
}

function close() {
  dialogRef.value?.close();
}

function onClose() {
  if (dialogRef.value) dialogRef.value.returnValue = '';
}

defineExpose({ openExport, openImport, close });
</script>

<style scoped>
.file-btn {
  display: inline-flex;
  align-items: center;
  padding: 2px 8px;
  border: 1px solid var(--border-strong);
  border-radius: var(--radius);
  background: var(--bg-panel);
  cursor: pointer;
  font-size: 12px;
}
</style>
