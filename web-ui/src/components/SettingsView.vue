<template>
  <div class="set-wrap">
    <!-- Desktop AppSetingDialog.coreTabbedPane parity tabs -->
    <div class="set-tabs">
      <button type="button" class="set-tab" :class="{ active: tab === 'headers' }" @click="tab = 'headers'">全局协议头</button>
      <button type="button" class="set-tab" :class="{ active: tab === 'proxy' }" @click="tab = 'proxy'">全局代理</button>
      <button type="button" class="set-tab" :class="{ active: tab === 'core' }" @click="tab = 'core'">核心配置</button>
      <button type="button" class="set-tab" :class="{ active: tab === 'bigfile' }" @click="tab = 'bigfile'">大文件配置</button>
      <button type="button" class="set-tab" :class="{ active: tab === 'super' }" @click="tab = 'super'">随机请求</button>
      <button type="button" class="set-tab" :class="{ active: tab === 'theme' }" @click="tab = 'theme'">主题与连接池</button>
      <button type="button" class="set-tab" :class="{ active: tab === 'users' }" @click="tab = 'users'">账号与操作员</button>
    </div>

    <div v-if="msg" class="badge ok" style="align-self:flex-start;">{{ msg }}</div>
    <div v-if="err" class="error-banner">{{ err }}</div>

    <!-- 1. 全局协议头 -->
    <section v-if="tab === 'headers'" class="panel-card form-rows">
      <div class="card-head">
        <h2>全局 HTTP 协议头 (globallHttpHeader)</h2>
        <button type="button" class="primary sm" @click="saveSettingKeys(['globallHttpHeader'])">保存</button>
      </div>
      <textarea
        v-model="settings.globallHttpHeader"
        rows="12"
        class="mono full-area"
        placeholder="User-Agent: Mozilla/5.0 ..."
      />
    </section>

    <!-- 2. 全局代理 -->
    <section v-else-if="tab === 'proxy'" class="panel-card form-rows">
      <div class="card-head">
        <h2>全局代理设置 (Global Proxy)</h2>
        <button type="button" class="primary sm" @click="saveSettingKeys(['globalProxyType', 'globalProxyHost', 'globalProxyPort'])">保存</button>
      </div>
      <div class="kv-row">
        <label>代理类型</label>
        <select v-model="settings.globalProxyType">
          <option value="NO_PROXY">NO_PROXY</option>
          <option value="HTTP">HTTP</option>
          <option value="SOCKS">SOCKS</option>
        </select>
      </div>
      <div class="kv-row">
        <label>代理主机</label>
        <input v-model="settings.globalProxyHost" type="text" class="mono" />
      </div>
      <div class="kv-row">
        <label>代理端口</label>
        <input v-model="settings.globalProxyPort" type="text" class="mono" />
      </div>
    </section>

    <!-- 3. 核心配置 -->
    <section v-else-if="tab === 'core'" class="panel-card form-rows">
      <div class="card-head">
        <h2>核心配置 (Core Settings)</h2>
        <button
          type="button"
          class="primary sm"
          @click="saveSettingKeys(['AppIsTip', 'godMode', 'EXEC_COMMAND_MODE', 'language', 'isSuperLog', 'shellOpenCache', 'isAutoCloseShell'])"
        >保存</button>
      </div>
      <div class="kv-row">
        <label>提示语 (AppIsTip)</label>
        <label class="chk"><input v-model="bools.AppIsTip" type="checkbox" @change="syncBool('AppIsTip')" /> 开启</label>
      </div>
      <div class="kv-row">
        <label>运行模式</label>
        <label class="chk"><input v-model="bools.godMode" type="checkbox" @change="syncBool('godMode')" /> 上帝模式 (godMode)</label>
      </div>
      <div class="kv-row">
        <label>命令执行默认模式</label>
        <select v-model="settings.EXEC_COMMAND_MODE">
          <option value="EASY">EASY (自动追踪 cd + cmd /c)</option>
          <option value="NO_MODE">NO_MODE (直连)</option>
        </select>
      </div>
      <div class="kv-row">
        <label>界面语言 (language)</label>
        <select v-model="settings.language">
          <option value="zh">zh (中文)</option>
          <option value="en">en (English)</option>
        </select>
      </div>
      <div class="kv-row">
        <label>详细日志 (isSuperLog)</label>
        <label class="chk"><input v-model="bools.isSuperLog" type="checkbox" @change="syncBool('isSuperLog')" /> 开启</label>
      </div>
      <div class="kv-row">
        <label>开启缓存 (shellOpenCache)</label>
        <label class="chk"><input v-model="bools.shellOpenCache" type="checkbox" @change="syncBool('shellOpenCache')" /> 开启</label>
      </div>
      <div class="kv-row">
        <label>自动关闭 Shell</label>
        <label class="chk"><input v-model="bools.isAutoCloseShell" type="checkbox" @change="syncBool('isAutoCloseShell')" /> 开启</label>
      </div>
    </section>

    <!-- 4. 大文件配置 -->
    <section v-else-if="tab === 'bigfile'" class="panel-card form-rows">
      <div class="card-head">
        <h2>大文件传输分片默认配置</h2>
        <button
          type="button"
          class="primary sm"
          @click="saveSettingKeys(['bigFileErrorRetryNum', 'onceBigFileUploadByteNumTextField', 'onceBigFileDownloadByteNumTextField'])"
        >保存</button>
      </div>
      <div class="kv-row">
        <label>错误重试最大次数</label>
        <input v-model="settings.bigFileErrorRetryNum" type="number" class="mono" />
      </div>
      <div class="kv-row">
        <label>上传单次读取字节数 (Bytes)</label>
        <input v-model="settings.onceBigFileUploadByteNumTextField" type="number" class="mono" />
      </div>
      <div class="kv-row">
        <label>下载单次读取字节数 (Bytes)</label>
        <input v-model="settings.onceBigFileDownloadByteNumTextField" type="number" class="mono" />
      </div>
    </section>

    <!-- 5. 随机请求 (ShellSuperRequest) -->
    <section v-else-if="tab === 'super'" class="panel-card form-rows">
      <div class="card-head">
        <h2>随机请求与随机 UA (ShellSuperRequest)</h2>
        <button
          type="button"
          class="primary sm"
          @click="saveSettingKeys(['openRandomRequestParameter', 'openRandomUa', 'openRandomReqParameter', 'RandomRequestParameterNum', 'RandomRequestParameterNameSize', 'RandomRequestParameterSize', 'RandomReqParameterSize', 'RandomUa'])"
        >保存</button>
      </div>
      <div style="display:flex;gap:16px;flex-wrap:wrap;">
        <label class="chk"><input v-model="bools.openRandomRequestParameter" type="checkbox" @change="syncBool('openRandomRequestParameter')" /> 随机请求参数</label>
        <label class="chk"><input v-model="bools.openRandomUa" type="checkbox" @change="syncBool('openRandomUa')" /> 随机 UA</label>
        <label class="chk"><input v-model="bools.openRandomReqParameter" type="checkbox" @change="syncBool('openRandomReqParameter')" /> 随机 ReqParameter</label>
      </div>
      <div class="grid-2">
        <div class="kv-row"><label>随机参数数量</label><input v-model="settings.RandomRequestParameterNum" type="text" class="mono" /></div>
        <div class="kv-row"><label>参数名长度</label><input v-model="settings.RandomRequestParameterNameSize" type="text" class="mono" /></div>
        <div class="kv-row"><label>参数值长度</label><input v-model="settings.RandomRequestParameterSize" type="text" class="mono" /></div>
        <div class="kv-row"><label>ReqParameter 大小</label><input v-model="settings.RandomReqParameterSize" type="text" class="mono" /></div>
      </div>
      <div class="field">
        <label>随机 UA 列表 (每行一条)</label>
        <textarea v-model="settings.RandomUa" rows="6" class="mono full-area" />
      </div>
    </section>

    <!-- 6. 主题与连接池 -->
    <section v-else-if="tab === 'theme'" class="panel-card form-rows">
      <h2 style="margin:0;font-size:14px;">界面主题 (Color Scheme)</h2>
      <div class="theme-group" role="radiogroup" aria-label="主题偏好">
        <button type="button" :class="{ primary: themeChoice === 'system' }" @click="setTheme('system')">
          跟随系统 (当前: {{ systemIsDark ? '深色' : '浅色' }})
        </button>
        <button type="button" :class="{ primary: themeChoice === 'light' }" @click="setTheme('light')">浅色模式 (Light)</button>
        <button type="button" :class="{ primary: themeChoice === 'dark' }" @click="setTheme('dark')">深色模式 (Dark)</button>
      </div>
      <h2 style="margin:8px 0 0;font-size:14px;">数据库连接池状态</h2>
      <div class="grid-3">
        <div class="kv"><span class="k">引擎</span><span class="v mono">{{ dbPool.type }}</span></div>
        <div class="kv"><span class="k">连接池</span><span class="v mono">{{ dbPool.poolName }}</span></div>
        <div class="kv"><span class="k">活跃 / 空闲 / 总连接</span><span class="v mono">{{ dbPool.activeConnections }} / {{ dbPool.idleConnections }} / {{ dbPool.totalConnections }}</span></div>
      </div>
      <div class="mono" style="font-size:11.5px;color:var(--text-muted);">{{ dbPool.url }}</div>
    </section>

    <!-- 7. 账号安全与操作员管理 -->
    <section v-else class="panel-card form-rows">
      <div class="grid-2">
        <div class="field">
          <label>修改当前登录密码 ({{ currentUser.username }})</label>
          <div style="display:flex;gap:6px;">
            <input v-model="oldPass" type="password" placeholder="原密码" />
            <input v-model="newPass" type="password" placeholder="新密码 (>=6位)" />
            <button type="button" class="primary sm" @click="changeOwnPassword">修改</button>
          </div>
        </div>

        <div v-if="currentUser.role === 'admin'" class="field">
          <label>新增 / 重置操作员账号</label>
          <div style="display:flex;gap:6px;">
            <input v-model="newUser.username" type="text" placeholder="用户名" />
            <input v-model="newUser.password" type="password" placeholder="密码 (>=6位)" />
            <select v-model="newUser.role">
              <option value="operator">operator</option>
              <option value="admin">admin</option>
            </select>
            <button type="button" class="primary sm" @click="saveUser">保存</button>
          </div>
        </div>
      </div>

      <div v-if="currentUser.role === 'admin'" class="policy-box">
        <div class="card-head">
          <h2>登录失败重试与锁定策略</h2>
          <div style="display:flex;gap:6px;">
            <button type="button" class="sm" @click="unlockLoginAttempts">清空当前锁定</button>
            <button
              type="button"
              class="primary sm"
              @click="saveSettingKeys(['web_login_max_failures', 'web_login_window_seconds', 'web_login_lock_seconds'])"
            >保存策略</button>
          </div>
        </div>
        <div class="grid-3">
          <div class="field">
            <label>最大连续失败次数 (3~100)</label>
            <input v-model="settings.web_login_max_failures" type="number" min="3" max="100" class="mono" />
          </div>
          <div class="field">
            <label>统计窗口秒数 (10~3600)</label>
            <input v-model="settings.web_login_window_seconds" type="number" min="10" max="3600" class="mono" />
          </div>
          <div class="field">
            <label>触发锁定时长秒数 (2~3600)</label>
            <input v-model="settings.web_login_lock_seconds" type="number" min="2" max="3600" class="mono" />
          </div>
        </div>
      </div>

      <div v-if="currentUser.role === 'admin' && users.length" class="table-wrapper" style="margin-top:4px;">
        <table class="data-table">
          <thead><tr><th>用户名</th><th>角色</th><th>状态</th><th>更新时间</th><th>操作</th></tr></thead>
          <tbody>
            <tr v-for="u in users" :key="u.username">
              <td class="mono">{{ u.username }}</td>
              <td><span class="badge">{{ u.role }}</span></td>
              <td>{{ u.enabled ? '启用' : '禁用' }}</td>
              <td class="mono">{{ u.updateTime }}</td>
              <td>
                <button v-if="u.username !== currentUser.username" type="button" class="sm danger" @click="removeUser(u.username)">删除</button>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </section>
  </div>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue';
import { apiRequest } from '../api/client';
import type { UserInfo } from '../types';

const props = defineProps<{ currentUser: UserInfo }>();

const tab = ref<'headers' | 'proxy' | 'core' | 'bigfile' | 'super' | 'theme' | 'users'>('headers');
const themeChoice = ref<'system' | 'light' | 'dark'>(
  (localStorage.getItem('gsl5_color_scheme') as 'light' | 'dark' | null) || 'system'
);
const systemIsDark = ref(window.matchMedia?.('(prefers-color-scheme: dark)').matches ?? false);

const settings = reactive<Record<string, string>>({
  globallHttpHeader: '',
  globalProxyType: 'NO_PROXY',
  globalProxyHost: '127.0.0.1',
  globalProxyPort: '8888',
  AppIsTip: 'true',
  godMode: 'false',
  EXEC_COMMAND_MODE: 'EASY',
  language: 'zh',
  isSuperLog: 'false',
  shellOpenCache: 'true',
  isAutoCloseShell: 'false',
  bigFileErrorRetryNum: '5',
  onceBigFileUploadByteNumTextField: '1048576',
  onceBigFileDownloadByteNumTextField: '1048576',
  openRandomRequestParameter: 'false',
  openRandomUa: 'false',
  openRandomReqParameter: 'false',
  RandomRequestParameterNum: '1-5',
  RandomRequestParameterNameSize: '3-7',
  RandomRequestParameterSize: '10-30',
  RandomReqParameterSize: '10-20',
  RandomUa: '',
  web_login_max_failures: '20',
  web_login_window_seconds: '300',
  web_login_lock_seconds: '60'
});

const bools = reactive<Record<string, boolean>>({
  AppIsTip: true,
  godMode: false,
  isSuperLog: false,
  shellOpenCache: true,
  isAutoCloseShell: false,
  openRandomRequestParameter: false,
  openRandomUa: false,
  openRandomReqParameter: false
});

const dbPool = ref<Record<string, unknown>>({});
const users = ref<Array<{ username: string; role: string; enabled: boolean; updateTime: string }>>([]);
const oldPass = ref('');
const newPass = ref('');
const newUser = reactive({ username: '', password: '', role: 'operator' });
const msg = ref('');
const err = ref('');

onMounted(loadAll);

function syncBool(k: string) {
  settings[k] = String(bools[k]);
}

function setTheme(choice: 'system' | 'light' | 'dark') {
  themeChoice.value = choice;
  const root = document.documentElement;
  const meta = document.querySelector('meta[name="color-scheme"]');
  if (choice === 'system') {
    localStorage.removeItem('gsl5_color_scheme');
    delete root.dataset.theme;
    if (meta) meta.setAttribute('content', 'light dark');
  } else {
    localStorage.setItem('gsl5_color_scheme', choice);
    root.dataset.theme = choice;
    if (meta) meta.setAttribute('content', choice);
  }
  if (choice !== 'light') {
    root.style.removeProperty('--gsl-table-bg');
    root.style.removeProperty('--gsl-table-alt');
    root.style.removeProperty('--gsl-table-grid');
  }
  try {
    const rawFx = localStorage.getItem('gsl5_ui_effects');
    const fx = rawFx ? (JSON.parse(rawFx) as Record<string, unknown>) : {};
    fx.colorScheme = choice === 'system' ? 'auto' : choice;
    localStorage.setItem('gsl5_ui_effects', JSON.stringify(fx));
  } catch {
    // ignore
  }
  window.dispatchEvent(new CustomEvent('gsl5:theme-change', { detail: choice }));
}

async function loadAll() {
  err.value = '';
  try {
    const s = await apiRequest<{ settings: Record<string, string>; database: Record<string, unknown> }>('/api/settings');
    dbPool.value = s.database || {};
    Object.entries(s.settings || {}).forEach(([k, v]) => {
      if (v !== null && v !== undefined) settings[k] = String(v);
    });
    Object.keys(bools).forEach((k) => {
      bools[k] = settings[k] === 'true';
    });
    if (props.currentUser.role === 'admin') {
      users.value = await apiRequest('/api/users');
    }
  } catch (e) {
    err.value = (e as Error).message;
  }
}

async function saveSettingKeys(keys: string[]) {
  msg.value = '';
  err.value = '';
  try {
    const payload: Record<string, string> = {};
    for (const k of keys) payload[k] = String(settings[k] ?? '');
    await apiRequest('/api/settings', {
      method: 'PUT',
      body: JSON.stringify(payload)
    });
    msg.value = '系统设置已保存';
  } catch (e) {
    err.value = (e as Error).message;
  }
}

async function changeOwnPassword() {
  msg.value = '';
  err.value = '';
  try {
    await apiRequest('/api/auth/password', {
      method: 'PUT',
      body: JSON.stringify({ oldPassword: oldPass.value, newPassword: newPass.value })
    });
    oldPass.value = '';
    newPass.value = '';
    msg.value = '密码已更新';
  } catch (e) {
    err.value = (e as Error).message;
  }
}

async function saveUser() {
  msg.value = '';
  err.value = '';
  try {
    await apiRequest('/api/users', {
      method: 'POST',
      body: JSON.stringify(newUser)
    });
    newUser.username = '';
    newUser.password = '';
    users.value = await apiRequest('/api/users');
    msg.value = '用户已保存';
  } catch (e) {
    err.value = (e as Error).message;
  }
}

async function removeUser(username: string) {
  if (!window.confirm(`确认删除用户 ${username}?`)) return;
  await apiRequest(`/api/users/${encodeURIComponent(username)}`, { method: 'DELETE' });
  users.value = await apiRequest('/api/users');
}

async function unlockLoginAttempts() {
  msg.value = '';
  err.value = '';
  try {
    await apiRequest('/api/auth/unlock', { method: 'POST', body: '{}' });
    msg.value = '已清空所有 IP 的登录失败计数与锁定状态';
  } catch (e) {
    err.value = (e as Error).message;
  }
}
</script>

<style scoped>
.set-wrap {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.set-tabs {
  display: flex;
  flex-wrap: wrap;
  gap: 2px;
  border-bottom: 1px solid var(--border);
}

.set-tab {
  border: 1px solid transparent;
  border-bottom: none;
  border-radius: 5px 5px 0 0;
  padding: 5px 12px;
  font-size: 12.5px;
  background: transparent;
  color: var(--text-muted);
}

.set-tab.active {
  background: var(--bg-panel);
  color: var(--accent);
  border-color: var(--border);
  border-bottom-color: var(--bg-panel);
  margin-bottom: -1px;
  font-weight: 600;
}

.panel-card {
  display: flex;
  flex-direction: column;
  gap: 10px;
  border: 1px solid var(--border);
  background: var(--bg-panel);
  border-radius: var(--radius);
  padding: 14px;
}

.full-area {
  width: 100%;
  min-height: 220px;
  resize: vertical;
  box-sizing: border-box;
}

.panel-card input[type='text'],
.panel-card input[type='number'],
.panel-card input[type='password'],
.panel-card select {
  width: 100%;
  box-sizing: border-box;
}

.form-rows {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.card-head h2 {
  margin: 0;
  font-size: 14px;
}

.kv-row {
  display: grid;
  grid-template-columns: 200px minmax(0, 1fr);
  gap: 10px;
  align-items: center;
}

.kv-row > label:first-child {
  font-size: 12.5px;
  color: var(--text-muted);
  text-align: right;
}

.chk {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12.5px;
}

.theme-group {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
}

.grid-2 {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
}

.grid-3 {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 8px;
}

.kv {
  border: 1px solid var(--border);
  background: var(--bg-elevated);
  border-radius: var(--radius);
  padding: 8px;
  display: flex;
  flex-direction: column;
}

.kv .k { font-size: 11px; color: var(--text-muted); }
.kv .v { font-size: 12.5px; font-weight: 600; }
</style>
