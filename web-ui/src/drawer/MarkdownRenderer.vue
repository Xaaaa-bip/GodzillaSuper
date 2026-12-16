<template>
  <div class="md-root">
    <template v-for="(blk, bi) in blocks" :key="bi">
      <!-- Headings -->
      <component :is="`h${blk.level}`" v-if="blk.type === 'heading'" class="md-h" :class="`md-h${blk.level}`">
        <template v-for="(t, ti) in parseInline(blk.text)" :key="ti">
          <code v-if="t.type === 'code'" class="md-code-inline mono">{{ t.text }}</code>
          <strong v-else-if="t.type === 'bold'">{{ t.text }}</strong>
          <em v-else-if="t.type === 'italic'">{{ t.text }}</em>
          <del v-else-if="t.type === 'strike'">{{ t.text }}</del>
          <a v-else-if="t.type === 'link'" :href="t.href" target="_blank" rel="noopener noreferrer" class="md-link">{{ t.text }}</a>
          <template v-else>{{ t.text }}</template>
        </template>
      </component>

      <!-- Fenced Code Block -->
      <div v-else-if="blk.type === 'code'" class="md-code-card">
        <div class="md-code-bar">
          <span class="md-code-lang mono">{{ blk.lang || 'text' }}</span>
          <div class="md-code-actions">
            <button
              type="button"
              class="md-code-btn"
              @click="copyCode(bi, blk.code)"
            >
              <DrawerIcons :name="copiedIdx === bi ? 'check' : 'copy'" :size="12" />
              <span>{{ copiedIdx === bi ? '已复制' : '复制' }}</span>
            </button>
            <button
              v-if="canFillTerminal(blk.lang, blk.code)"
              type="button"
              class="md-code-btn accent"
              title="填入当前 Shell 终端输入框（不会自动执行）"
              @click="emit('fill-terminal', blk.code)"
            >
              <DrawerIcons name="terminal" :size="12" />
              <span>填入终端</span>
            </button>
          </div>
        </div>
        <pre class="md-code-pre mono"><code>{{ blk.code }}</code></pre>
      </div>

      <!-- GFM Table -->
      <div v-else-if="blk.type === 'table'" class="md-table-wrap">
        <table class="md-table">
          <thead>
            <tr>
              <th v-for="(cell, ci) in blk.headers" :key="ci">
                <template v-for="(t, ti) in parseInline(cell)" :key="ti">
                  <code v-if="t.type === 'code'" class="md-code-inline mono">{{ t.text }}</code>
                  <strong v-else-if="t.type === 'bold'">{{ t.text }}</strong>
                  <template v-else>{{ t.text }}</template>
                </template>
              </th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="(row, ri) in blk.rows" :key="ri">
              <td v-for="(cell, ci) in row" :key="ci">
                <template v-for="(t, ti) in parseInline(cell)" :key="ti">
                  <code v-if="t.type === 'code'" class="md-code-inline mono">{{ t.text }}</code>
                  <strong v-else-if="t.type === 'bold'">{{ t.text }}</strong>
                  <em v-else-if="t.type === 'italic'">{{ t.text }}</em>
                  <a v-else-if="t.type === 'link'" :href="t.href" target="_blank" rel="noopener noreferrer" class="md-link">{{ t.text }}</a>
                  <template v-else>{{ t.text }}</template>
                </template>
              </td>
            </tr>
          </tbody>
        </table>
      </div>

      <!-- Lists -->
      <component :is="blk.ordered ? 'ol' : 'ul'" v-else-if="blk.type === 'list'" class="md-list">
        <li v-for="(li, liIdx) in blk.items" :key="liIdx">
          <template v-for="(t, ti) in parseInline(li)" :key="ti">
            <code v-if="t.type === 'code'" class="md-code-inline mono">{{ t.text }}</code>
            <strong v-else-if="t.type === 'bold'">{{ t.text }}</strong>
            <em v-else-if="t.type === 'italic'">{{ t.text }}</em>
            <del v-else-if="t.type === 'strike'">{{ t.text }}</del>
            <a v-else-if="t.type === 'link'" :href="t.href" target="_blank" rel="noopener noreferrer" class="md-link">{{ t.text }}</a>
            <template v-else>{{ t.text }}</template>
          </template>
        </li>
      </component>

      <!-- Blockquote -->
      <blockquote v-else-if="blk.type === 'quote'" class="md-quote">
        <template v-for="(t, ti) in parseInline(blk.text)" :key="ti">
          <code v-if="t.type === 'code'" class="md-code-inline mono">{{ t.text }}</code>
          <strong v-else-if="t.type === 'bold'">{{ t.text }}</strong>
          <template v-else>{{ t.text }}</template>
        </template>
      </blockquote>

      <!-- Divider -->
      <hr v-else-if="blk.type === 'hr'" class="md-hr" />

      <!-- Paragraph -->
      <p v-else class="md-p">
        <template v-for="(t, ti) in parseInline(blk.text)" :key="ti">
          <code v-if="t.type === 'code'" class="md-code-inline mono">{{ t.text }}</code>
          <strong v-else-if="t.type === 'bold'">{{ t.text }}</strong>
          <em v-else-if="t.type === 'italic'">{{ t.text }}</em>
          <del v-else-if="t.type === 'strike'">{{ t.text }}</del>
          <a v-else-if="t.type === 'link'" :href="t.href" target="_blank" rel="noopener noreferrer" class="md-link">{{ t.text }}</a>
          <template v-else>{{ t.text }}</template>
        </template>
      </p>
    </template>
  </div>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue';
import DrawerIcons from './DrawerIcons.vue';

const props = defineProps<{ content: string }>();
const emit = defineEmits<{ (e: 'fill-terminal', command: string): void }>();

type MdBlock =
  | { type: 'heading'; level: number; text: string }
  | { type: 'code'; lang: string; code: string }
  | { type: 'table'; headers: string[]; rows: string[][] }
  | { type: 'list'; ordered: boolean; items: string[] }
  | { type: 'quote'; text: string }
  | { type: 'hr' }
  | { type: 'paragraph'; text: string };

type InlineToken =
  | { type: 'text'; text: string }
  | { type: 'code'; text: string }
  | { type: 'bold'; text: string }
  | { type: 'italic'; text: string }
  | { type: 'strike'; text: string }
  | { type: 'link'; text: string; href: string };

const copiedIdx = ref<number | null>(null);
let copyTimer: number | null = null;

function copyCode(idx: number, code: string) {
  navigator.clipboard?.writeText(code).catch(() => {});
  copiedIdx.value = idx;
  if (copyTimer !== null) window.clearTimeout(copyTimer);
  copyTimer = window.setTimeout(() => {
    copiedIdx.value = null;
  }, 1500);
}

function canFillTerminal(lang: string, code: string): boolean {
  const l = (lang || '').toLowerCase();
  if (['sh', 'bash', 'zsh', 'shell', 'cmd', 'bat', 'powershell', 'ps1'].includes(l)) return true;
  return !l && !code.includes('\n') && code.trim().length > 0 && code.trim().length < 180;
}

const blocks = computed<MdBlock[]>(() => parseMarkdown(props.content || ''));

function splitTableRow(line: string): string[] {
  let s = line.trim();
  if (s.startsWith('|')) s = s.slice(1);
  if (s.endsWith('|')) s = s.slice(0, -1);
  return s.split('|').map((c) => c.trim());
}

function isTableSeparator(line: string): boolean {
  const t = line.trim();
  if (!t.includes('-')) return false;
  return /^\|?(\s*:?-{2,}:?\s*\|)+\s*:?-{2,}:?\s*\|?$/.test(t);
}

function parseMarkdown(raw: string): MdBlock[] {
  const lines = raw.replace(/\r\n/g, '\n').split('\n');
  const out: MdBlock[] = [];
  let i = 0;

  while (i < lines.length) {
    const line = lines[i];
    const trimmed = line.trim();

    if (!trimmed) {
      i++;
      continue;
    }

    // Fenced code block
    const fence = trimmed.match(/^```([a-zA-Z0-9_+-]*)/);
    if (fence) {
      const lang = fence[1] || '';
      const codeLines: string[] = [];
      i++;
      while (i < lines.length && !lines[i].trim().startsWith('```')) {
        codeLines.push(lines[i]);
        i++;
      }
      if (i < lines.length) i++;
      out.push({ type: 'code', lang, code: codeLines.join('\n') });
      continue;
    }

    // Horizontal rule
    if (/^(-{3,}|\*{3,}|_{3,})$/.test(trimmed)) {
      out.push({ type: 'hr' });
      i++;
      continue;
    }

    // Heading
    const heading = trimmed.match(/^(#{1,4})\s+(.+)$/);
    if (heading) {
      out.push({ type: 'heading', level: heading[1].length, text: heading[2].trim() });
      i++;
      continue;
    }

    // GFM Table
    if (trimmed.includes('|') && i + 1 < lines.length && isTableSeparator(lines[i + 1])) {
      const headers = splitTableRow(trimmed);
      i += 2;
      const rows: string[][] = [];
      while (i < lines.length && lines[i].trim().includes('|') && !lines[i].trim().startsWith('```')) {
        const cols = splitTableRow(lines[i]);
        while (cols.length < headers.length) cols.push('');
        rows.push(cols.slice(0, headers.length));
        i++;
      }
      out.push({ type: 'table', headers, rows });
      continue;
    }

    // Blockquote
    if (trimmed.startsWith('>')) {
      const qLines: string[] = [];
      while (i < lines.length && lines[i].trim().startsWith('>')) {
        qLines.push(lines[i].trim().replace(/^>\s?/, ''));
        i++;
      }
      out.push({ type: 'quote', text: qLines.join('\n') });
      continue;
    }

    // Unordered list
    if (/^[-*+]\s+/.test(trimmed)) {
      const items: string[] = [];
      while (i < lines.length && /^[-*+]\s+/.test(lines[i].trim())) {
        items.push(lines[i].trim().replace(/^[-*+]\s+/, ''));
        i++;
      }
      out.push({ type: 'list', ordered: false, items });
      continue;
    }

    // Ordered list
    if (/^\d+\.\s+/.test(trimmed)) {
      const items: string[] = [];
      while (i < lines.length && /^\d+\.\s+/.test(lines[i].trim())) {
        items.push(lines[i].trim().replace(/^\d+\.\s+/, ''));
        i++;
      }
      out.push({ type: 'list', ordered: true, items });
      continue;
    }

    // Paragraph
    const pLines: string[] = [line];
    i++;
    while (i < lines.length) {
      const nxt = lines[i].trim();
      if (
        !nxt ||
        nxt.startsWith('```') ||
        /^#{1,4}\s+/.test(nxt) ||
        /^[-*+]\s+/.test(nxt) ||
        /^\d+\.\s+/.test(nxt) ||
        nxt.startsWith('>') ||
        /^(-{3,}|\*{3,}|_{3,})$/.test(nxt) ||
        (nxt.includes('|') && i + 1 < lines.length && isTableSeparator(lines[i + 1]))
      ) {
        break;
      }
      pLines.push(lines[i]);
      i++;
    }
    out.push({ type: 'paragraph', text: pLines.join('\n') });
  }
  return out;
}

function parseInline(text: string): InlineToken[] {
  const tokens: InlineToken[] = [];
  const re = /(`[^`]+`|\*\*[^*]+\*\*|~~[^~]+~~|\[[^\]]+\]\(https?:\/\/[^)\s]+\)|\*[^*\n]+\*)/g;
  let last = 0;
  let m: RegExpExecArray | null;
  while ((m = re.exec(text)) !== null) {
    if (m.index > last) tokens.push({ type: 'text', text: text.slice(last, m.index) });
    const raw = m[0];
    if (raw.startsWith('`')) {
      tokens.push({ type: 'code', text: raw.slice(1, -1) });
    } else if (raw.startsWith('**')) {
      tokens.push({ type: 'bold', text: raw.slice(2, -2) });
    } else if (raw.startsWith('~~')) {
      tokens.push({ type: 'strike', text: raw.slice(2, -2) });
    } else if (raw.startsWith('[')) {
      const lm = raw.match(/^\[([^\]]+)\]\((https?:\/\/[^)\s]+)\)$/);
      if (lm) tokens.push({ type: 'link', text: lm[1], href: lm[2] });
      else tokens.push({ type: 'text', text: raw });
    } else if (raw.startsWith('*')) {
      tokens.push({ type: 'italic', text: raw.slice(1, -1) });
    }
    last = re.lastIndex;
  }
  if (last < text.length) tokens.push({ type: 'text', text: text.slice(last) });
  return tokens;
}
</script>

<style scoped>
.md-root {
  display: flex;
  flex-direction: column;
  gap: 8px;
  font-size: 13px;
  line-height: 1.62;
  color: var(--text);
  word-break: break-word;
}

.md-h {
  margin: 4px 0 0;
  font-weight: 700;
  line-height: 1.35;
  letter-spacing: -0.01em;
}

.md-h1 { font-size: 15.5px; }
.md-h2 { font-size: 14.5px; }
.md-h3 { font-size: 13.5px; }
.md-h4 { font-size: 13px; color: var(--text-muted); }

.md-p {
  margin: 0;
  white-space: pre-wrap;
}

.md-code-inline {
  padding: 1px 5px;
  border-radius: 4px;
  font-size: 11.8px;
  background: color-mix(in srgb, var(--text) 7%, transparent);
  border: 1px solid color-mix(in srgb, var(--border) 75%, transparent);
}

.md-link {
  color: var(--accent);
  text-decoration: underline;
  text-underline-offset: 2px;
}

.md-list {
  margin: 0;
  padding-left: 20px;
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.md-list li::marker {
  color: var(--text-muted);
}

.md-quote {
  margin: 0;
  padding: 6px 10px;
  border-left: 3px solid var(--accent);
  border-radius: 0 6px 6px 0;
  background: var(--bg-elevated);
  color: var(--text-muted);
  white-space: pre-wrap;
}

.md-hr {
  border: none;
  border-top: 1px solid var(--border);
  margin: 4px 0;
}

/* GFM Table */
.md-table-wrap {
  width: 100%;
  overflow-x: auto;
  border: 1px solid var(--border);
  border-radius: 8px;
  background: var(--bg-panel);
}

.md-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 12px;
  line-height: 1.45;
}

.md-table th {
  text-align: left;
  font-weight: 600;
  padding: 7px 10px;
  background: var(--bg-elevated);
  border-bottom: 1px solid var(--border-strong);
  color: var(--text);
  white-space: nowrap;
}

.md-table td {
  padding: 6px 10px;
  border-bottom: 1px solid var(--border);
  vertical-align: top;
}

.md-table tbody tr:last-child td {
  border-bottom: none;
}

.md-table tbody tr:hover td {
  background: color-mix(in srgb, var(--accent) 4%, transparent);
}

/* Code Block Card */
.md-code-card {
  border: 1px solid color-mix(in srgb, var(--border-strong) 80%, transparent);
  border-radius: 8px;
  overflow: hidden;
  background: #0d1117;
  color: #e6edf3;
}

.md-code-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 5px 10px;
  background: rgba(255, 255, 255, 0.04);
  border-bottom: 1px solid rgba(255, 255, 255, 0.08);
}

.md-code-lang {
  font-size: 11px;
  color: #8b949e;
  text-transform: lowercase;
}

.md-code-actions {
  display: flex;
  gap: 5px;
}

.md-code-btn {
  min-block-size: 22px;
  padding: 1px 7px;
  font-size: 11px;
  border-radius: 5px;
  border: 1px solid rgba(255, 255, 255, 0.14);
  background: rgba(255, 255, 255, 0.05);
  color: #c9d1d9;
  gap: 4px;
}

.md-code-btn:hover {
  background: rgba(255, 255, 255, 0.12);
  color: #ffffff;
}

.md-code-btn.accent {
  border-color: rgba(96, 165, 250, 0.45);
  color: #93c5fd;
  background: rgba(59, 130, 246, 0.14);
}

.md-code-btn.accent:hover {
  background: rgba(59, 130, 246, 0.25);
  color: #ffffff;
}

.md-code-pre {
  margin: 0;
  padding: 10px 12px;
  overflow-x: auto;
  font-size: 12px;
  line-height: 1.5;
}
</style>
