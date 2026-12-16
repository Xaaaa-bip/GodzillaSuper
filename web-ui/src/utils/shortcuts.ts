export interface ShortcutItem {
  keys: string;
  desc: string;
}

export interface ShortcutGroup {
  title: string;
  items: ShortcutItem[];
}

export function isEditableTarget(target: EventTarget | null): boolean {
  if (!(target instanceof HTMLElement)) return false;
  const tag = target.tagName;
  if (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT' || target.isContentEditable) {
    return true;
  }
  return Boolean(target.closest('.monaco-editor, .xterm, [contenteditable="true"]'));
}

export function hasOpenModal(): boolean {
  return Boolean(document.querySelector('dialog[open]'));
}

export function isElementVisible(el: HTMLElement | null | undefined): boolean {
  return Boolean(el && el.offsetParent !== null);
}

export const SHORTCUT_GROUPS: ShortcutGroup[] = [
  {
    title: '主界面表格 (1:1 对齐原版 MainActivity)',
    items: [
      { keys: 'Enter / 双击', desc: '仅选中 1 条记录时打开 Shell 交互窗口' },
      { keys: 'Delete / Backspace', desc: '删除当前选中的 1 条或多条 Shell 记录' },
      { keys: 'Ctrl + A', desc: '全选当前表格内所有可见记录' },
      { keys: 'Ctrl + C', desc: '复制当前选中记录摘要到剪贴板' },
      { keys: 'Ctrl + V', desc: '从剪贴板或分享链接导入 Shell' },
      { keys: 'Ctrl + F', desc: '聚焦主表格快速过滤框' },
      { keys: 'Esc', desc: '关闭右键上下文菜单' }
    ]
  },
  {
    title: '全局菜单与标签页快捷方式',
    items: [
      { keys: 'Alt + N', desc: '新建 HTTP(S) WebShell' },
      { keys: 'Alt + D', desc: '新建数据库 Shell (Oracle / SqlServer / JDBC)' },
      { keys: 'Alt + G', desc: '打开 WebShell 生成器 (GenerateShellLoder)' },
      { keys: 'Alt + M', desc: '打开 MCP 服务与工具管理' },
      { keys: 'Alt + I / Ctrl + Shift + A', desc: '打开 / 关闭右侧 AI Harness 与外接 MCP 抽屉' },
      { keys: 'Alt + W', desc: '关闭当前 Shell 工作区标签页' },
      { keys: 'Alt + 1 ~ 9', desc: '在主界面与已打开的 Shell 标签页间快速切换' },
      { keys: '?', desc: '打开 / 关闭本快捷键速查弹窗' }
    ]
  },
  {
    title: '文件管理与编辑器 (FilesTab)',
    items: [
      { keys: 'Enter / 双击', desc: '进入选中目录或预览/编辑选中文件' },
      { keys: 'Backspace', desc: '返回上级目录' },
      { keys: 'Delete', desc: '删除当前选中的文件或目录' },
      { keys: 'Ctrl + S', desc: '保存内联编辑器或 Notepad 当前标签页' },
      { keys: 'Ctrl + F', desc: '聚焦当前目录文件过滤框' }
    ]
  },
  {
    title: '命令执行、超级终端与数据库',
    items: [
      { keys: '↑ / ↓ · Ctrl + L', desc: '命令执行历史切换与清屏' },
      { keys: 'Ctrl + Enter', desc: '在数据库 SQL 编辑器中立即执行查询' },
      { keys: 'Ctrl + F', desc: '在数据库结果网格中聚焦过滤框' }
    ]
  }
];
