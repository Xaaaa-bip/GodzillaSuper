<template>
  <dialog ref="dialogRef" class="shell-dlg" aria-labelledby="shell-dialog-title" @close="onNativeClose">
    <div class="dialog-head sf-head">
      <h2 id="shell-dialog-title">
        <DesktopIcons :name="isEdit ? 'edit' : 'add'" :size="14" />
        {{ isDbPreset && !isEdit ? 'Shell Setting — 添加数据库' : 'Shell Setting' }}
      </h2>
      <button type="button" class="sm" @click="close">关闭</button>
    </div>

    <div class="dlg-tabs">
      <button type="button" class="dlg-tab" :class="{ active: subTab === 'basic' }" @click="subTab = 'basic'">基础配置</button>
      <button type="button" class="dlg-tab" :class="{ active: subTab === 'headers' }" @click="subTab = 'headers'">请求配置</button>
      <button type="button" class="dlg-tab" :class="{ active: subTab === 'advanced' }" @click="subTab = 'advanced'">其它配置</button>
    </div>

    <form class="dialog-body sf-body" @submit.prevent="save">
      <div v-if="error" class="error-banner">{{ error }}</div>
      <div v-if="testMsg" class="badge ok" style="align-self:flex-start;">{{ testMsg }}</div>

      <!-- Tab 1: BasicShellSetting / Desktop DatabaseShellSetting -->
      <div v-if="subTab === 'basic'" class="sf-basic-panel">
        <template v-if="isDbPreset">
          <label class="sf-lbl" for="sf-db-type">数据库类型</label>
          <select id="sf-db-type" v-model="dbForm.dbType" class="sf-ctrl" @change="onDbTypeChange">
            <option value="Oracle">Oracle (JAVA_ORACLE_XOR_RAW)</option>
            <option value="SqlServer">SqlServer (CSHARP_MSSQL_AES_RAW)</option>
            <option value="PostgreSQL">PostgreSQL (JDBC直连)</option>
            <option value="MySQL">MySQL (JDBC直连)</option>
            <option value="SQLite">SQLite (JDBC直连)</option>
          </select>

          <label class="sf-lbl" for="sf-db-host">数据库Host</label>
          <input id="sf-db-host" v-model="dbForm.host" type="text" class="sf-ctrl mono" @input="syncDbUrlFromFields" />

          <label class="sf-lbl" for="sf-db-port">端口</label>
          <input id="sf-db-port" v-model="dbForm.port" type="text" class="sf-ctrl mono" @input="syncDbUrlFromFields" />

          <template v-if="dbForm.dbType === 'Oracle'">
            <label class="sf-lbl" for="sf-ora-mode">Oracle服务类型</label>
            <select id="sf-ora-mode" v-model="dbForm.oracleServiceType" class="sf-ctrl" @change="syncDbUrlFromFields">
              <option value="SID">SID</option>
              <option value="ServiceName">ServiceName</option>
            </select>

            <label class="sf-lbl" for="sf-ora-svc">服务名 / SID</label>
            <input id="sf-ora-svc" v-model="dbForm.oracleServiceName" type="text" class="sf-ctrl mono" @input="syncDbUrlFromFields" />
          </template>

          <label class="sf-lbl" for="sf-url">JDBC URL</label>
          <input
            id="sf-url"
            v-model="form.url"
            type="text"
            class="sf-ctrl mono"
            required
            placeholder="jdbc:postgresql://127.0.0.1:5432/postgres"
          />

          <label class="sf-lbl" for="sf-pass">用户名</label>
          <input id="sf-pass" v-model="form.password" type="text" class="sf-ctrl mono" />

          <label class="sf-lbl" for="sf-key">密码</label>
          <input id="sf-key" v-model="form.secretKey" type="text" class="sf-ctrl mono" />

          <label class="sf-lbl" for="sf-enc">编码</label>
          <select id="sf-enc" v-model="form.encoding" class="sf-ctrl mono">
            <option v-for="enc in encodingOptions" :key="enc" :value="enc">{{ enc }}</option>
          </select>
        </template>

        <template v-else>
          <label class="sf-lbl" for="sf-url">URL</label>
          <input
            id="sf-url"
            v-model="form.url"
            type="text"
            class="sf-ctrl mono"
            required
            autofocus
            placeholder="http://127.0.0.1/shell.jsp"
          />

          <label class="sf-lbl" for="sf-pass">密码</label>
          <input id="sf-pass" v-model="form.password" type="text" class="sf-ctrl mono" />

          <label class="sf-lbl" for="sf-key">密钥</label>
          <input id="sf-key" v-model="form.secretKey" type="text" class="sf-ctrl mono" />

          <label class="sf-lbl" for="sf-conn-to">连接超时</label>
          <input id="sf-conn-to" v-model.number="form.connTimeout" type="number" class="sf-ctrl mono" />

          <label class="sf-lbl" for="sf-read-to">读取超时</label>
          <input id="sf-read-to" v-model.number="form.readTimeout" type="number" class="sf-ctrl mono" />

          <label class="sf-lbl" for="sf-retry">错误重试</label>
          <input id="sf-retry" v-model.number="form.maxErrRetry" type="number" class="sf-ctrl mono" />
        </template>

        <label class="sf-lbl" for="sf-proxy-host">代理主机</label>
        <input id="sf-proxy-host" v-model="form.proxyHost" type="text" class="sf-ctrl mono" />

        <label class="sf-lbl" for="sf-proxy-port">代理端口</label>
        <input id="sf-proxy-port" v-model.number="form.proxyPort" type="number" class="sf-ctrl mono" />

        <label class="sf-lbl" for="sf-remark">备注</label>
        <input id="sf-remark" v-model="form.remark" type="text" class="sf-ctrl" />

        <label class="sf-lbl" for="sf-group">GROUP</label>
        <select id="sf-group" v-model="form.groupId" class="sf-ctrl mono">
          <option v-for="g in groups" :key="g" :value="g">{{ g }}</option>
        </select>

        <label class="sf-lbl" for="sf-proxy">代理类型</label>
        <div class="sf-combo-wrap">
          <select id="sf-proxy" v-model="form.proxyType" class="sf-combo mono" @change="onProxyTypeChange">
            <option v-for="pr in capabilities.proxies" :key="pr" :value="pr">{{ pr }}</option>
          </select>
        </div>

        <label class="sf-lbl" for="sf-payload">有效载荷</label>
        <div class="sf-combo-wrap">
          <select id="sf-payload" v-model="form.payload" class="sf-combo" @change="onPayloadChange">
            <option v-for="p in payloadOptions" :key="p" :value="p">{{ p }}</option>
          </select>
        </div>

        <label class="sf-lbl" for="sf-cryption">加密器</label>
        <div class="sf-combo-wrap">
          <select id="sf-cryption" v-model="form.cryption" class="sf-combo" @change="onCryptionChange">
            <option v-for="c in availableCryptions" :key="c" :value="c">{{ c }}</option>
          </select>
        </div>

        <label class="sf-lbl" for="sf-c2">C2Profile</label>
        <div class="sf-combo-wrap">
          <select id="sf-c2" v-model="form.c2Profile" class="sf-combo sf-combo-c2" :disabled="!isC2Cryption">
            <option value=""></option>
            <option v-for="cp in availableProfiles" :key="cp" :value="cp">{{ cp }}</option>
          </select>
        </div>

        <div class="sf-btn-pair">
          <button type="submit" class="sf-desk-btn" :disabled="saving">
            {{ saving ? '保存中...' : (isEdit ? '修改' : '添加') }}
          </button>
          <button type="button" class="sf-desk-btn" :disabled="testing" @click="testConnection">
            {{ testing ? '测试中...' : '测试连接' }}
          </button>
        </div>
      </div>

      <!-- Tab 2: Request Config (matches JSplitPane TitledBorder stack verbatim) -->
      <div v-else-if="subTab === 'headers'" class="sf-req-panel">
        <div class="sf-titled sf-titled-top">
          <label for="sf-headers" class="sf-titled-label">协议头</label>
          <textarea
            id="sf-headers"
            v-model="form.headers"
            class="sf-req-area mono"
            spellcheck="false"
            wrap="off"
          />
        </div>
        <div class="sf-split-dots" aria-hidden="true">•••</div>
        <div class="sf-titled sf-titled-mid">
          <label for="sf-left" class="sf-titled-label">左边追加数据</label>
          <textarea id="sf-left" v-model="form.reqLeft" class="sf-req-area mono" spellcheck="false" />
        </div>
        <div class="sf-split-dots" aria-hidden="true">•••</div>
        <div class="sf-titled sf-titled-bot">
          <label for="sf-right" class="sf-titled-label">右边追加数据</label>
          <textarea id="sf-right" v-model="form.reqRight" class="sf-req-area mono" spellcheck="false" />
        </div>
      </div>

      <!-- Tab 3: Other Config (matches BasicShellSetting panel6 verbatim) -->
      <div v-else class="sf-other-panel">
        <label class="sf-lbl">是否合并响应包Cookie</label>
        <label class="inline-chk">
          <input v-model="form.mergeResponseCookie" type="checkbox" /> 合并
        </label>

        <label class="sf-lbl" for="sf-upb">大文件单次上传大小</label>
        <input id="sf-upb" v-model.number="form.onceBigFileUploadByteNum" type="number" class="sf-ctrl mono" />

        <label class="sf-lbl" for="sf-dnb">大文件单次下载大小</label>
        <input id="sf-dnb" v-model.number="form.onceBigFileDownloadByteNum" type="number" class="sf-ctrl mono" />

        <label class="sf-lbl" for="sf-dth">大文件下载线程数量</label>
        <input id="sf-dth" v-model.number="form.bigFileDownloadThreadNum" type="number" class="sf-ctrl mono" />

        <label class="sf-lbl" for="sf-cert">客户端SSL证书路径</label>
        <input id="sf-cert" v-model="form.clientCertPath" type="text" class="sf-ctrl mono" />

        <label class="sf-lbl" for="sf-certpass">客户端证书密码</label>
        <input id="sf-certpass" v-model="form.clientCertPassword" type="text" class="sf-ctrl mono" />
      </div>
    </form>
  </dialog>
</template>

<script setup lang="ts">
import { computed, reactive, ref } from 'vue';
import { apiRequest } from '../api/client';
import DesktopIcons from './DesktopIcons.vue';
import type { Capabilities, ShellDetail } from '../types';

const FALLBACK_HEADERS =
  'User-Agent: Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:84.0) Gecko/20100101 Firefox/84.0\n' +
  'Accept: text/html,application/xhtml+xml,application/xml;q=0.9,image/webp,*/*;q=0.8\n' +
  'Accept-Language: zh-CN,zh;q=0.8,zh-TW;q=0.7,zh-HK;q=0.5,en-US;q=0.3,en;q=0.2\n';

const props = defineProps<{
  capabilities: Capabilities;
  groups: string[];
}>();

const emit = defineEmits<{
  (e: 'saved', shell: ShellDetail): void;
}>();

const dialogRef = ref<HTMLDialogElement | null>(null);
const subTab = ref<'basic' | 'headers' | 'advanced'>('basic');
const isEdit = ref(false);
const isDbPreset = ref(false);
const saving = ref(false);
const testing = ref(false);
const error = ref('');
const testMsg = ref('');

const defaultForm = (): ShellDetail => ({
  url: 'http://127.0.0.1/shell.jsp',
  password: 'pass',
  secretKey: 'key',
  payload: props.capabilities.payloads[0] || 'JavaDynamicPayload',
  cryption: 'JAVA_AES_BASE64',
  encoding: 'Auto',
  headers: props.capabilities.defaultHeaders || FALLBACK_HEADERS,
  reqLeft: '',
  reqRight: '',
  connTimeout: 10000,
  readTimeout: 60000,
  proxyType: 'NO_PROXY',
  proxyHost: '127.0.0.1',
  proxyPort: 8080,
  remark: '备注',
  groupId: '/',
  c2Profile: '',
  maxErrRetry: 0,
  onceBigFileUploadByteNum: 1048576,
  onceBigFileDownloadByteNum: 1048576,
  bigFileDownloadThreadNum: 10,
  mergeResponseCookie: true,
  clientCertPath: '',
  clientCertPassword: ''
});

const form = reactive<ShellDetail>(defaultForm());

const dbForm = reactive({
  dbType: 'Oracle' as 'Oracle' | 'SqlServer' | 'PostgreSQL' | 'MySQL' | 'SQLite',
  host: '127.0.0.1',
  port: '1521',
  oracleServiceType: 'SID' as 'SID' | 'ServiceName',
  oracleServiceName: 'orcl'
});

const encodingOptions = computed(() =>
  props.capabilities.encodings && props.capabilities.encodings.length > 0
    ? props.capabilities.encodings
    : ['Auto', 'UTF-8', 'GBK', 'GB2312', 'BIG5', 'ISO-8859-1']
);

const payloadOptions = computed(() => {
  const list = props.capabilities.payloads || [];
  return isDbPreset.value && !list.includes('DirectJdbcPayload')
    ? [...list, 'DirectJdbcPayload']
    : list;
});

const availableCryptions = computed(() => {
  if (form.payload === 'DirectJdbcPayload') return ['DIRECT_JDBC'];
  const list = props.capabilities.cryptions[form.payload] || [];
  return isDbPreset.value && !list.includes('DIRECT_JDBC') ? [...list, 'DIRECT_JDBC'] : list;
});
const availableProfiles = computed(
  () => props.capabilities.c2ProfilesByPayload[form.payload] || props.capabilities.c2Profiles || []
);
const isC2Cryption = computed(() => (form.cryption || '').toUpperCase().includes('C2'));

function buildJdbcUrlFromDbForm(): string {
  const h = dbForm.host.trim() || '127.0.0.1';
  if (h.toLowerCase().startsWith('jdbc:')) return h;
  const p = dbForm.port.trim();
  if (dbForm.dbType === 'Oracle') {
    const svc = dbForm.oracleServiceName.trim() || 'orcl';
    return dbForm.oracleServiceType === 'ServiceName'
      ? `jdbc:oracle:thin:@//${h}:${p || '1521'}/${svc}`
      : `jdbc:oracle:thin:@${h}:${p || '1521'}:${svc}`;
  }
  if (dbForm.dbType === 'SqlServer') {
    return `jdbc:sqlserver://${h}:${p || '1433'};DatabaseName=master`;
  }
  if (dbForm.dbType === 'PostgreSQL') {
    return `jdbc:postgresql://${h}:${p || '5432'}/postgres`;
  }
  if (dbForm.dbType === 'SQLite') {
    return `jdbc:sqlite:${h === '127.0.0.1' ? '/tmp/target.db' : h}`;
  }
  return `jdbc:mysql://${h}:${p || '3306'}/mysql`;
}

function syncDbUrlFromFields() {
  form.url = buildJdbcUrlFromDbForm();
}

function onDbTypeChange() {
  if (dbForm.dbType === 'Oracle') {
    dbForm.port = '1521';
    if (!isEdit.value) {
      form.password = 'system';
      form.secretKey = '123456';
    }
    form.payload = 'JavaDynamicPayload';
    form.cryption = 'JAVA_ORACLE_XOR_RAW';
  } else if (dbForm.dbType === 'SqlServer') {
    dbForm.port = '1433';
    if (!isEdit.value) {
      form.password = 'sa';
      form.secretKey = 'sa';
    }
    form.payload = 'CSharpDynamicPayload';
    form.cryption = 'CSHARP_MSSQL_AES_RAW';
  } else if (dbForm.dbType === 'PostgreSQL') {
    dbForm.port = '5432';
    if (!isEdit.value) {
      form.password = 'postgres';
      form.secretKey = '';
    }
    form.payload = 'DirectJdbcPayload';
    form.cryption = 'DIRECT_JDBC';
  } else if (dbForm.dbType === 'SQLite') {
    dbForm.port = '0';
    if (!isEdit.value) {
      dbForm.host = '/tmp/target.db';
      form.password = '';
      form.secretKey = '';
    }
    form.payload = 'DirectJdbcPayload';
    form.cryption = 'DIRECT_JDBC';
  } else {
    dbForm.port = '3306';
    if (!isEdit.value) {
      form.password = 'root';
      form.secretKey = '';
    }
    form.payload = 'DirectJdbcPayload';
    form.cryption = 'DIRECT_JDBC';
  }
  syncDbUrlFromFields();
  onCryptionChange();
}

function hydrateDbFormFromShell(detail?: ShellDetail) {
  const env = detail?.jdbcEnv || {};
  const u = (detail?.url || '').toLowerCase();
  const savedType = env.DATABASE_DATABASE_TYPE;
  if (savedType === 'Oracle' || u.startsWith('jdbc:oracle:')) dbForm.dbType = 'Oracle';
  else if (savedType === 'SqlServer' || u.startsWith('jdbc:sqlserver:')) dbForm.dbType = 'SqlServer';
  else if (savedType === 'PostgreSQL' || u.startsWith('jdbc:postgresql:')) dbForm.dbType = 'PostgreSQL';
  else if (savedType === 'SQLite' || u.startsWith('jdbc:sqlite:')) dbForm.dbType = 'SQLite';
  else if (savedType === 'MySQL' || u.startsWith('jdbc:mysql:')) dbForm.dbType = 'MySQL';
  dbForm.host = env.DATABASE_JDBC_HOST || (u.startsWith('jdbc:sqlite:') ? (detail?.url || '').slice('jdbc:sqlite:'.length) : '127.0.0.1');
  dbForm.port = env.DATABASE_JDBC_PORT || (dbForm.dbType === 'Oracle' ? '1521' : dbForm.dbType === 'SqlServer' ? '1433' : dbForm.dbType === 'PostgreSQL' ? '5432' : '3306');
  dbForm.oracleServiceType = env.DATABASE_JDBC_ORACLE_SERVICE_TYPE === 'ServiceName' ? 'ServiceName' : 'SID';
  dbForm.oracleServiceName = env.DATABASE_JDBC_ORACLE_SERVICE_SERVICE_NAME || 'orcl';
}

function onPayloadChange() {
  const list = availableCryptions.value;
  if (list.length > 0 && !list.includes(form.cryption)) {
    const preferred = list.find((x) => x.toUpperCase().includes('AES_BASE64')) || list[0];
    form.cryption = preferred;
  }
  onCryptionChange();
}

function onCryptionChange() {
  if (!isC2Cryption.value) {
    form.c2Profile = '';
  } else if (!form.c2Profile && availableProfiles.value.length > 0) {
    form.c2Profile = availableProfiles.value[0];
  }
}

function onProxyTypeChange() {
  if (form.proxyType !== 'NO_PROXY') {
    if (!form.proxyHost) form.proxyHost = '127.0.0.1';
    if (!form.proxyPort) form.proxyPort = 8080;
  }
}

async function open(existing?: ShellDetail, opts?: { dbPreset?: boolean; defaultGroup?: string }) {
  error.value = '';
  testMsg.value = '';
  subTab.value = 'basic';
  isDbPreset.value = Boolean(opts?.dbPreset || existing?.url?.toLowerCase().startsWith('jdbc:'));
  if (existing && existing.id) {
    isEdit.value = true;
    Object.assign(form, defaultForm(), existing);
    if (isDbPreset.value) hydrateDbFormFromShell(existing);
  } else {
    isEdit.value = false;
    const initialHeaders = props.capabilities.defaultHeaders || FALLBACK_HEADERS;
    Object.assign(form, defaultForm());
    if (opts?.defaultGroup) form.groupId = opts.defaultGroup;
    if (isDbPreset.value) {
      dbForm.dbType = 'Oracle';
      dbForm.host = '127.0.0.1';
      dbForm.oracleServiceType = 'SID';
      dbForm.oracleServiceName = 'orcl';
      onDbTypeChange();
    } else {
      onPayloadChange();
    }
    apiRequest<{ settings: Record<string, string> }>('/api/settings')
      .then((res) => {
        const s = res.settings || {};
        if (s.onceBigFileUploadByteNumTextField) form.onceBigFileUploadByteNum = Number(s.onceBigFileUploadByteNumTextField) || 1048576;
        if (s.onceBigFileDownloadByteNumTextField) form.onceBigFileDownloadByteNum = Number(s.onceBigFileDownloadByteNumTextField) || 1048576;
        if (s.globallHttpHeader && form.headers === initialHeaders) form.headers = s.globallHttpHeader;
      })
      .catch(() => {});
  }
  dialogRef.value?.showModal();
}

function close() {
  dialogRef.value?.close();
}

function onNativeClose() {
  if (dialogRef.value) dialogRef.value.returnValue = '';
}

async function testConnection() {
  if (!form.url.trim()) {
    error.value = '请先填写目标 URL 后再测试连接';
    return;
  }
  testing.value = true;
  error.value = '';
  testMsg.value = '';
  try {
    const res = await apiRequest<{ osInfo?: string; currentUser?: string }>(
      '/api/shells/test-raw',
      { method: 'POST', body: JSON.stringify(form) }
    );
    const extra = [res.currentUser, res.osInfo].filter(Boolean).join(' · ');
    testMsg.value = extra ? `连接成功 (${extra})` : '连接成功 (Handshake OK)';
  } catch (e) {
    error.value = (e as Error).message;
  } finally {
    testing.value = false;
  }
}

async function save() {
  error.value = '';
  saving.value = true;
  try {
    const payloadBody: ShellDetail = {
      ...form,
      jdbcEnv: isDbPreset.value
        ? {
            DATABASE_DATABASE_TYPE: dbForm.dbType,
            DATABASE_JDBC_HOST: dbForm.host,
            DATABASE_JDBC_PORT: dbForm.port,
            DATABASE_JDBC_ORACLE_SERVICE_TYPE: dbForm.oracleServiceType,
            DATABASE_JDBC_ORACLE_SERVICE_SERVICE_NAME: dbForm.oracleServiceName
          }
        : undefined
    };
    const saved =
      isEdit.value && form.id
        ? await apiRequest<ShellDetail>(`/api/shells/${encodeURIComponent(form.id)}`, {
            method: 'PUT',
            body: JSON.stringify(payloadBody)
          })
        : await apiRequest<ShellDetail>('/api/shells', {
            method: 'POST',
            body: JSON.stringify(payloadBody)
          });
    emit('saved', saved);
    close();
  } catch (e) {
    error.value = (e as Error).message || '保存失败';
  } finally {
    saving.value = false;
  }
}

defineExpose({ open, close });
</script>

<style scoped>
.shell-dlg {
  max-width: min(490px, 95vw);
  border-radius: 4px;
}

.sf-head {
  padding: 6px 10px;
}

.dlg-tabs {
  display: flex;
  gap: 0;
  padding: 2px 6px 0;
  background: var(--bg-elevated);
  border-bottom: 1px solid var(--border);
}

.dlg-tab {
  border: 1px solid transparent;
  border-bottom: none;
  border-radius: 2px 2px 0 0;
  padding: 4px 12px;
  font-size: 12.5px;
  background: transparent;
  color: var(--text);
}

.dlg-tab.active {
  background: var(--bg-panel);
  border-color: var(--border);
  border-top: 2px solid #0078d7;
  border-bottom-color: var(--bg-panel);
  margin-bottom: -1px;
  font-weight: 500;
}

.sf-body {
  padding: 10px 10px 12px;
  min-height: 460px;
  max-height: 82vh;
  display: flex;
  flex-direction: column;
  gap: 8px;
  overflow: auto;
}

.sf-basic-panel {
  display: grid;
  grid-template-columns: 112px minmax(0, 1fr);
  column-gap: 10px;
  row-gap: 5px;
  align-items: center;
  padding: 4px 56px;
}

.sf-other-panel {
  display: grid;
  grid-template-columns: 140px minmax(0, 1fr);
  column-gap: 12px;
  row-gap: 8px;
  align-items: center;
  align-content: start;
  padding: 6px 56px;
}

.sf-lbl {
  font-size: 12.5px;
  color: var(--text);
  white-space: nowrap;
}

.sf-ctrl {
  width: 100%;
  height: 25px;
  padding: 2px 6px;
  border: 1px solid var(--border-strong);
  border-radius: 2px;
  font-size: 12.5px;
}

.sf-combo-wrap {
  display: flex;
  justify-content: center;
  width: 100%;
}

.sf-combo {
  min-width: 112px;
  max-width: 100%;
  width: auto;
  height: 25px;
  padding: 1px 6px;
  border: 1px solid var(--border-strong);
  border-radius: 2px;
  font-size: 12.5px;
}

.sf-combo-c2:disabled {
  min-width: 72px;
  opacity: 0.72;
  background: var(--bg-elevated);
}

.sf-btn-pair {
  grid-column: 1 / -1;
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
  margin-top: 4px;
}

.sf-desk-btn {
  height: 26px;
  padding: 0 10px;
  border: 1px solid var(--border-strong);
  border-radius: 2px;
  background: var(--bg-elevated);
  color: var(--text);
  font-size: 12.5px;
  font-weight: 400;
  justify-content: center;
}

.sf-desk-btn:hover:not(:disabled) {
  background: var(--bg-hover);
  border-color: var(--accent);
}

.sf-req-panel {
  display: flex;
  flex-direction: column;
  flex: 1;
  min-height: 0;
  gap: 0;
}

.sf-titled {
  margin: 6px 0 0;
  padding: 8px 3px 3px;
  border: 1px solid var(--border);
  border-radius: 0;
  display: flex;
  flex-direction: column;
  position: relative;
}

.sf-titled-label {
  position: absolute;
  top: -8px;
  left: 8px;
  padding: 0 4px;
  font-size: 12px;
  line-height: 1.2;
  color: var(--text);
  background: var(--bg-panel);
}

.sf-titled-top {
  flex: 1.15;
}

.sf-titled-mid,
.sf-titled-bot {
  flex: 1;
}

.sf-split-dots {
  height: 9px;
  line-height: 7px;
  text-align: center;
  font-size: 9px;
  letter-spacing: 1px;
  color: var(--text-muted);
  user-select: none;
}

.sf-req-area {
  width: 100%;
  flex: 1;
  min-height: 110px;
  resize: vertical;
  border: none;
  border-radius: 0;
  padding: 4px 6px;
  font-size: 12.5px;
  background: var(--bg-panel);
}

.sf-req-area:focus {
  outline: none;
}

.inline-chk {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12.5px;
}

@media (max-width: 520px) {
  .sf-basic-panel,
  .sf-other-panel {
    padding: 4px 8px;
  }
}
</style>
