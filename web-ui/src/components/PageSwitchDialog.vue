<template>
  <div class="ps-wrap">
    <div v-if="msg" class="badge ok" style="align-self:flex-start;">{{ msg }}</div>
    <div v-if="err" class="error-banner">{{ err }}</div>

    <section class="ps-section">
      <div class="ps-head">
        <h3>内置登录页风格</h3>
        <span class="ps-hint">切换后将在下次退出登录 / 刷新登录页时生效</span>
      </div>
      <div class="ps-grid">
        <div
          v-for="st in pages.loginStyles"
          :key="st.id"
          class="ps-card"
          :class="{ active: isStyleActive(st.id) }"
        >
          <div class="ps-card-head">
            <strong>{{ st.name }}</strong>
            <span v-if="isStyleActive(st.id)" class="badge accent">当前</span>
          </div>
          <div class="ps-desc">{{ st.desc }}</div>
          <button
            type="button"
            class="sm primary"
            :disabled="busy || !isAdmin || isStyleActive(st.id)"
            @click="switchStyle(st.id)"
          >
            {{ isStyleActive(st.id) ? '使用中' : '切换为此登录页' }}
          </button>
        </div>
      </div>
    </section>

    <section class="ps-section">
      <div class="ps-head">
        <h3>自定义登录页（上传 ZIP）</h3>
        <span class="ps-hint">支持静态登录页源码打包（index.html / css / js / 图片），上传后自动切换</span>
      </div>

      <div class="ps-upload">
        <input ref="fileInput" type="file" accept=".zip" style="display: none" @change="onFileChange" />
        <button type="button" class="sm" @click="fileInput?.click()">选择 ZIP 文件</button>
        <span class="mono ps-file">{{ selectedFile ? selectedFile.name : '未选择文件' }}</span>
        <input
          v-model="uploadName"
          type="text"
          class="ps-name-input"
          placeholder="页面名称（可选，默认取 zip 文件名）"
          maxlength="40"
        />
        <button type="button" class="sm primary" :disabled="!canUpload || busy" @click="uploadZip">
          {{ uploading ? '上传解压中...' : '上传并切换' }}
        </button>
      </div>
      <div v-if="!isAdmin" class="ps-hint">仅管理员可切换 / 上传 / 删除登录页（当前账号只读）</div>

      <div class="ps-tips">
        <div>• ZIP 内 index.html 可位于根目录或唯一子目录；解压到运行目录 <code class="mono">web-pages/&lt;名称&gt;/</code>，通过 <code class="mono">/custom-page/&lt;名称&gt;/</code> 访问</div>
        <div>• 页面表单含用户名/密码输入框并提交时会自动代理到 <code class="mono">/api/auth/login</code> 完成登录（同时拦截 fetch / XHR 的 login 请求）</div>
        <div>• 也可在页面 JS 中调用 <code class="mono">window.GSL5.login(username, password)</code> 自行登录</div>
      </div>

      <div class="ps-custom-list">
        <div
          v-for="pg in pages.customPages"
          :key="pg.name"
          class="ps-custom-item"
          :class="{ active: pages.activeCustomPage === pg.name }"
        >
          <div class="ps-custom-main">
            <div class="ps-custom-title">
              <strong class="mono">{{ pg.name }}</strong>
              <span v-if="pages.activeCustomPage === pg.name" class="badge accent">当前</span>
            </div>
            <div class="ps-desc mono">
              文件 {{ pg.fileCount }} 个 · {{ formatBytes(pg.sizeBytes) }} · 上传于 {{ pg.uploadedAt }}
              <span v-if="pg.root"> · 入口 {{ pg.root }}/index.html</span>
            </div>
          </div>
          <div class="ps-custom-actions">
            <button
              type="button"
              class="sm"
              :disabled="busy || !isAdmin || pages.activeCustomPage === pg.name"
              @click="switchCustom(pg.name)"
            >
              {{ pages.activeCustomPage === pg.name ? '使用中' : '切换' }}
            </button>
            <button type="button" class="sm danger" :disabled="busy || !isAdmin" @click="removeCustom(pg.name)">
              删除
            </button>
          </div>
        </div>
        <div v-if="pages.customPages.length === 0" class="ps-empty">暂无自定义登录页，上传 ZIP 后会显示在这里</div>
      </div>
    </section>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue';
import { ApiError, apiRequest, uploadMultipart } from '../api/client';

interface LoginStyle {
  id: string;
  name: string;
  desc: string;
}

interface CustomPage {
  name: string;
  title: string;
  root: string;
  fileCount: number;
  sizeBytes: number;
  uploadedAt: string;
  active: boolean;
}

interface PagesSnapshot {
  activeLoginStyle: string;
  activeCustomPage: string;
  loginStyles: LoginStyle[];
  customPages: CustomPage[];
  uploaded?: string;
}

const props = defineProps<{
  isAdmin?: boolean;
}>();

const pages = reactive<PagesSnapshot>({
  activeLoginStyle: 'ruoyi',
  activeCustomPage: '',
  loginStyles: [],
  customPages: []
});

const msg = ref('');
const err = ref('');
const busy = ref(false);
const uploading = ref(false);
const fileInput = ref<HTMLInputElement | null>(null);
const selectedFile = ref<File | null>(null);
const uploadName = ref('');

const canUpload = computed(() => Boolean(selectedFile.value) && props.isAdmin);

function applySnapshot(snap: PagesSnapshot) {
  if (!snap) return;
  pages.activeLoginStyle = snap.activeLoginStyle || 'ruoyi';
  pages.activeCustomPage = snap.activeCustomPage || '';
  pages.loginStyles = snap.loginStyles || [];
  pages.customPages = snap.customPages || [];
}

function isStyleActive(id: string) {
  return !pages.activeCustomPage && pages.activeLoginStyle === id;
}

function formatBytes(n: number): string {
  if (!n || n < 0) return '0 B';
  if (n < 1024) return `${n} B`;
  if (n < 1024 * 1024) return `${(n / 1024).toFixed(1)} KB`;
  return `${(n / 1024 / 1024).toFixed(2)} MB`;
}

async function load() {
  err.value = '';
  try {
    const snap = await apiRequest<PagesSnapshot>('/api/pages');
    applySnapshot(snap);
  } catch (e) {
    err.value = (e as ApiError).message || '加载页面配置失败';
  }
}

async function switchStyle(style: string) {
  if (busy.value) return;
  if (!props.isAdmin) {
    err.value = '仅管理员可切换登录页';
    return;
  }
  busy.value = true;
  err.value = '';
  msg.value = '';
  try {
    const snap = await apiRequest<PagesSnapshot>('/api/pages/login-style', {
      method: 'POST',
      body: JSON.stringify({ style })
    });
    applySnapshot(snap);
    const name = pages.loginStyles.find((s) => s.id === style)?.name || style;
    msg.value = `已切换登录页为「${name}」，退出登录后生效`;
  } catch (e) {
    err.value = (e as ApiError).message || '切换失败';
  } finally {
    busy.value = false;
  }
}

async function switchCustom(name: string) {
  if (busy.value) return;
  if (!props.isAdmin) {
    err.value = '仅管理员可切换登录页';
    return;
  }
  busy.value = true;
  err.value = '';
  msg.value = '';
  try {
    const snap = await apiRequest<PagesSnapshot>('/api/pages/custom/switch', {
      method: 'POST',
      body: JSON.stringify({ name })
    });
    applySnapshot(snap);
    msg.value = `已切换自定义登录页「${name}」，退出登录后生效`;
  } catch (e) {
    err.value = (e as ApiError).message || '切换失败';
  } finally {
    busy.value = false;
  }
}

function onFileChange(ev: Event) {
  const input = ev.target as HTMLInputElement;
  const f = input.files && input.files[0] ? input.files[0] : null;
  selectedFile.value = f;
  msg.value = '';
  err.value = '';
}

async function uploadZip() {
  if (!selectedFile.value || uploading.value) return;
  if (!props.isAdmin) {
    err.value = '仅管理员可上传自定义登录页';
    return;
  }
  uploading.value = true;
  busy.value = true;
  err.value = '';
  msg.value = '';
  try {
    const fd = new FormData();
    fd.append('file', selectedFile.value);
    if (uploadName.value.trim()) fd.append('name', uploadName.value.trim());
    const snap = await uploadMultipart<PagesSnapshot>('/api/pages/custom/upload', fd);
    applySnapshot(snap);
    msg.value = `已上传并切换自定义登录页「${snap.uploaded || ''}」，退出登录后生效`;
    selectedFile.value = null;
    uploadName.value = '';
    if (fileInput.value) fileInput.value.value = '';
  } catch (e) {
    err.value = (e as ApiError).message || '上传失败';
  } finally {
    uploading.value = false;
    busy.value = false;
  }
}

async function removeCustom(name: string) {
  if (busy.value || !props.isAdmin) return;
  if (!window.confirm(`确认删除自定义登录页「${name}」？`)) return;
  busy.value = true;
  err.value = '';
  msg.value = '';
  try {
    const snap = await apiRequest<PagesSnapshot>('/api/pages/custom/delete', {
      method: 'POST',
      body: JSON.stringify({ name })
    });
    applySnapshot(snap);
    msg.value = `已删除自定义登录页「${name}」`;
  } catch (e) {
    err.value = (e as ApiError).message || '删除失败';
  } finally {
    busy.value = false;
  }
}

onMounted(load);
</script>

<style scoped>
.ps-wrap {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.ps-section {
  border: 1px solid var(--border, #dcdfe6);
  border-radius: 8px;
  padding: 14px 16px;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.ps-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}
.ps-head h3 {
  margin: 0;
  font-size: 14px;
  font-weight: 600;
}
.ps-hint {
  font-size: 12px;
  color: var(--text-muted, #909399);
}

.ps-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(230px, 1fr));
  gap: 12px;
}
@media (max-width: 900px) {
  .ps-grid {
    grid-template-columns: 1fr;
  }
}

.ps-card {
  border: 1px solid var(--border, #dcdfe6);
  border-radius: 8px;
  padding: 12px;
  display: flex;
  flex-direction: column;
  gap: 8px;
  background: var(--panel-bg, #fff);
}
.ps-card.active {
  border-color: #409eff;
  box-shadow: 0 0 0 2px rgba(64, 158, 255, 0.14);
}
.ps-card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
.ps-desc {
  font-size: 12px;
  color: var(--text-muted, #909399);
  line-height: 1.5;
  flex: 1;
}

.ps-upload {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.ps-file {
  font-size: 12px;
  max-width: 220px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  color: var(--text-muted, #606266);
}
.ps-name-input {
  width: 240px;
  height: 28px;
  font-size: 12.5px;
}

.ps-tips {
  font-size: 12px;
  line-height: 1.7;
  color: var(--text-muted, #909399);
  background: rgba(64, 158, 255, 0.06);
  border-radius: 6px;
  padding: 8px 10px;
}
.ps-tips code {
  font-size: 11.5px;
}

.ps-custom-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.ps-custom-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  border: 1px solid var(--border, #dcdfe6);
  border-radius: 8px;
  padding: 10px 12px;
}
.ps-custom-item.active {
  border-color: #409eff;
  background: rgba(64, 158, 255, 0.06);
}
.ps-custom-title {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 4px;
}
.ps-custom-actions {
  display: flex;
  gap: 6px;
  flex-shrink: 0;
}
.ps-empty {
  text-align: center;
  color: var(--text-muted, #909399);
  font-size: 12.5px;
  padding: 14px 0;
}
</style>
