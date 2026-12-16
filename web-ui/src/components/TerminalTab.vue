<template>
  <div class="term-wrap">
    <div class="term-toolbar">
      <label class="inline-field">
        <span>模式</span>
        <select v-model="mode" :disabled="connected">
          <option value="raw">Raw 终端 (本地行编辑·免上传)</option>
          <option value="pty">自动 PTY (WinShellhost / WinPTY / LinPTY)</option>
          <option value="winshellhost">WinShellhost PTY (Windows)</option>
          <option value="winpty">WinPTY (Windows)</option>
          <option value="linpty">LinPTY (Linux)</option>
        </select>
      </label>
      <label class="inline-field">
        <span>Shell 程序</span>
        <input
          v-model="execCmd"
          type="text"
          class="mono"
          placeholder="留空自动 (cmd.exe / /bin/sh)"
          :disabled="connected"
          style="width: 185px;"
        />
      </label>
      <label class="inline-field">
        <span>编码</span>
        <select v-model="charset" :disabled="connected">
          <option value="Auto">Auto (UTF-8/GBK)</option>
          <option value="GBK">GBK (中文 Windows)</option>
          <option value="UTF-8">UTF-8</option>
        </select>
      </label>
      <label class="inline-field">
        <span>轮询(ms)</span>
        <input v-model.number="sleepMs" type="number" min="20" max="5000" :disabled="connected" style="width: 68px;" />
      </label>
      <label class="inline-field" title="Raw 管道无远程回显时开启本地行编辑，按 Enter 发送整行">
        <input v-model="localLineMode" type="checkbox" />
        <span>本地行编辑</span>
      </label>
      <button v-if="!connected" type="button" class="primary sm" @click="connect">连接终端</button>
      <button v-else type="button" class="danger sm" @click="disconnect">断开连接</button>
      <button type="button" class="sm" @click="clearTerm">清屏</button>
      <button
        type="button"
        class="sm"
        title="将终端选区（或近期缓冲输出）发送到右侧 AI作战作为上下文"
        @click="sendSelectionToAi"
      >
        发送到 AI
      </button>
      <span class="badge" :class="connected ? 'ok' : ''">{{ statusText }}</span>
    </div>
    <div ref="termEl" class="xterm-box" @click="focusTerm" />
  </div>
</template>

<script setup lang="ts">
import { nextTick, onActivated, onBeforeUnmount, onMounted, ref, watch } from 'vue';
import { Terminal } from '@xterm/xterm';
import { FitAddon } from '@xterm/addon-fit';
import '@xterm/xterm/css/xterm.css';
import { buildWsUrl } from '../api/client';
import { useRightDrawer } from '../drawer/useRightDrawer';
import { registerSelectionProvider } from '../drawer/workspaceActionBus';

const props = defineProps<{
  shellId: string;
}>();

const rightDrawer = useRightDrawer();
let stopSelProvider: (() => void) | null = null;

const termEl = ref<HTMLElement | null>(null);
const mode = ref<'raw' | 'pty' | 'winshellhost' | 'winpty' | 'linpty'>('raw');
const execCmd = ref('');
const charset = ref('Auto');
const sleepMs = ref(100);
const localLineMode = ref(true);
const connected = ref(false);
const statusText = ref('未连接');

let term: Terminal | null = null;
let fit: FitAddon | null = null;
let ws: WebSocket | null = null;
let resizeObs: ResizeObserver | null = null;

// Client-side local line buffer matching desktop RawTerminalAdapter
let lineBuf = '';
const lineHistory: string[] = [];
let histCursor = -1;

onMounted(() => {
  term = new Terminal({
    cursorBlink: true,
    fontSize: 13,
    fontFamily: "'JetBrains Mono', 'Cascadia Code', Consolas, monospace",
    scrollback: 5000,
    theme: {
      background: '#090d13',
      foreground: '#e6edf5',
      cursor: '#3b82f6'
    }
  });
  fit = new FitAddon();
  term.loadAddon(fit);
  if (termEl.value) {
    term.open(termEl.value);
    fit.fit();
    resizeObs = new ResizeObserver(() => {
      if (document.documentElement.dataset.drawerResizing === 'true') return;
      try { fit?.fit(); } catch {}
    });
    resizeObs.observe(termEl.value);
  }
  term.onData(handleTermData);
  window.addEventListener('gsl5:drawer-resize', onDrawerResize);
  stopSelProvider = registerSelectionProvider(`terminal:${props.shellId}`, () => {
    const sel = term?.getSelection()?.trim() || '';
    if (!sel) return null;
    return {
      shellId: props.shellId,
      source: 'terminal',
      label: `终端选中 (${sel.split('\n').length} 行)`,
      content: sel
    };
  });
});

function onDrawerResize() {
  try { fit?.fit(); } catch {}
  if (connected.value && ws && ws.readyState === WebSocket.OPEN && term) {
    ws.send(JSON.stringify({ type: 'resize', cols: term.cols, rows: term.rows }));
  }
}

function readRecentTerminalLines(limit = 30): string {
  if (!term) return '';
  const buf = term.buffer.active;
  const lines: string[] = [];
  const start = Math.max(0, buf.length - limit);
  for (let i = start; i < buf.length; i++) {
    const line = buf.getLine(i)?.translateToString(true);
    if (line !== undefined) lines.push(line);
  }
  return lines.join('\n').trim();
}

function sendSelectionToAi() {
  const sel = term?.getSelection()?.trim() || '';
  const content = sel || readRecentTerminalLines(30);
  const label = sel ? `终端选中 (${sel.split('\n').length} 行)` : '终端最近输出 (30行)';
  rightDrawer.open('ai-harness', {
    shellId: props.shellId,
    snippet: content
      ? {
          shellId: props.shellId,
          source: 'terminal',
          label,
          content
        }
      : undefined
  });
}

function fillCommand(command: string): boolean {
  const clean = (command || '').replace(/[\r\n]+/g, ' ').trim();
  if (!clean || !connected.value || !term) return false;
  if (localLineMode.value) {
    eraseCharsFromTerm(visualWidth(lineBuf));
    lineBuf = clean;
    term.write(clean);
  } else {
    // Write command characters without trailing Enter so it is NEVER auto-executed
    sendRawToWs(clean);
  }
  term.focus();
  return true;
}

defineExpose({ fillCommand });

watch(mode, (m) => {
  localLineMode.value = m === 'raw';
});

watch(
  () => props.shellId,
  () => {
    disconnect();
    lineBuf = '';
    term?.clear();
  }
);

onActivated(async () => {
  await nextTick();
  try { fit?.fit(); } catch {}
  term?.focus();
});

function focusTerm() {
  term?.focus();
}

function visualWidth(str: string): number {
  let w = 0;
  for (const ch of str) {
    const cp = ch.codePointAt(0) || 0;
    w += cp > 0x2e7f ? 2 : 1;
  }
  return w;
}

function eraseCharsFromTerm(countCols: number) {
  if (!term || countCols <= 0) return;
  term.write('\b'.repeat(countCols) + ' '.repeat(countCols) + '\b'.repeat(countCols));
}

function sendRawToWs(payload: string) {
  if (ws && ws.readyState === WebSocket.OPEN) {
    ws.send(JSON.stringify({ type: 'input', data: payload }));
  }
}

function handleTermData(data: string) {
  if (!ws || ws.readyState !== WebSocket.OPEN) return;

  if (!localLineMode.value) {
    sendRawToWs(data);
    return;
  }

  // Handle Ctrl+C
  if (data === '\x03') {
    lineBuf = '';
    histCursor = -1;
    term?.write('^C\r\n');
    sendRawToWs('\x03');
    return;
  }
  // Handle Ctrl+L (clear screen)
  if (data === '\x0c') {
    term?.clear();
    return;
  }
  // Handle Ctrl+U (clear line)
  if (data === '\x15') {
    eraseCharsFromTerm(visualWidth(lineBuf));
    lineBuf = '';
    return;
  }
  // Up / Down history in local line mode
  if (data === '\x1b[A') {
    if (lineHistory.length === 0) return;
    histCursor = Math.min(histCursor + 1, lineHistory.length - 1);
    eraseCharsFromTerm(visualWidth(lineBuf));
    lineBuf = lineHistory[histCursor];
    term?.write(lineBuf);
    return;
  }
  if (data === '\x1b[B') {
    if (histCursor < 0) return;
    eraseCharsFromTerm(visualWidth(lineBuf));
    if (histCursor === 0) {
      histCursor = -1;
      lineBuf = '';
    } else {
      histCursor--;
      lineBuf = lineHistory[histCursor];
      term?.write(lineBuf);
    }
    return;
  }
  // Ignore unsupported ANSI escape sequences in raw pipe mode (left/right/etc.)
  if (data.startsWith('\x1b')) {
    return;
  }

  // Process character-by-character / pasted strings / IME text cleanly
  for (const ch of data) {
    if (ch === '\r' || ch === '\n') {
      const cmd = lineBuf;
      if (cmd.trim().length > 0 && lineHistory[0] !== cmd) {
        lineHistory.unshift(cmd);
        if (lineHistory.length > 200) lineHistory.pop();
      }
      histCursor = -1;
      lineBuf = '';
      term?.write('\r\n');
      sendRawToWs(cmd + '\r');
    } else if (ch === '\x7f' || ch === '\b') {
      if (lineBuf.length > 0) {
        const chars = Array.from(lineBuf);
        const removed = chars.pop() || '';
        lineBuf = chars.join('');
        eraseCharsFromTerm(visualWidth(removed));
      }
    } else if ((ch.codePointAt(0) || 0) >= 32) {
      lineBuf += ch;
      term?.write(ch);
    }
  }
}

function connect() {
  disconnect();
  lineBuf = '';
  const params = new URLSearchParams({
    mode: mode.value,
    charset: charset.value,
    sleep: String(sleepMs.value || 100)
  });
  if (execCmd.value.trim()) {
    params.set('exec', execCmd.value.trim());
  }
  const url = buildWsUrl(`/ws/terminal/${encodeURIComponent(props.shellId)}?${params.toString()}`);
  statusText.value = '连接中...';
  term?.writeln(`\x1b[90m[*] Connecting ${url}...\x1b[0m`);

  ws = new WebSocket(url);
  ws.onopen = () => {
    try { fit?.fit(); } catch {}
    if (term) {
      ws?.send(JSON.stringify({ type: 'resize', cols: term.cols, rows: term.rows }));
    }
  };
  ws.onmessage = (ev) => {
    try {
      const msg = JSON.parse(String(ev.data));
      if (msg.type === 'output') {
        term?.write(msg.data || '');
      } else if (msg.type === 'status') {
        statusText.value = msg.message || msg.state;
        if (msg.state === 'ready') {
          connected.value = true;
          if (typeof msg.ptyActive === 'boolean') {
            localLineMode.value = !msg.ptyActive;
          }
          term?.writeln(`\r\n\x1b[32m[+] ${msg.message}\x1b[0m`);
          term?.focus();
        } else if (msg.state === 'error') {
          connected.value = false;
          term?.writeln(`\r\n\x1b[31m[-] ${msg.message}\x1b[0m`);
        } else if (msg.state === 'closed') {
          connected.value = false;
          term?.writeln(`\r\n\x1b[33m[!] ${msg.message}\x1b[0m`);
        } else {
          term?.writeln(`\x1b[90m[*] ${msg.message}\x1b[0m`);
        }
      }
    } catch {
      term?.write(String(ev.data));
    }
  };
  ws.onclose = () => {
    connected.value = false;
    if (statusText.value === '连接中...') statusText.value = '连接已关闭';
  };
  ws.onerror = () => {
    connected.value = false;
    statusText.value = 'WebSocket 异常';
  };
}

function disconnect() {
  if (ws) {
    try { ws.close(); } catch {}
    ws = null;
  }
  connected.value = false;
  statusText.value = '未连接';
}

function clearTerm() {
  lineBuf = '';
  term?.clear();
  term?.focus();
}

onBeforeUnmount(() => {
  window.removeEventListener('gsl5:drawer-resize', onDrawerResize);
  stopSelProvider?.();
  disconnect();
  resizeObs?.disconnect();
  term?.dispose();
});
</script>

<style scoped>
.term-wrap {
  display: flex;
  flex-direction: column;
  height: 100%;
  gap: 6px;
}
.term-toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  padding: 5px 8px;
  background: var(--bg-elevated);
  border: 1px solid var(--border);
  border-radius: 4px;
}
.inline-field {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 12px;
  color: var(--text-muted);
}
.xterm-box {
  flex: 1;
  min-height: 360px;
  border-radius: 4px;
  overflow: hidden;
  border: 1px solid var(--border-strong);
  background: #090d13;
  padding: 6px;
}
</style>
