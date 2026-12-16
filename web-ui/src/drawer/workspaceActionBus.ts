import { computed, reactive } from 'vue';
import type { ShellSummary } from '../types';
import type { ContextSnippet, ExternalMcpClientSnapshot, HarnessSkill, WorkspaceAction } from './types';

type ActionListener = (action: WorkspaceAction) => void;
type SelectionProvider = () => Omit<ContextSnippet, 'id'> | null;

const actionListeners = new Set<ActionListener>();
const selectionProviders = new Map<string, SelectionProvider>();

export const workspaceContext = reactive<{
  activeTabKey: string;
  allShells: ShellSummary[];
  activeSubTabByShell: Record<string, string>;
  currentDirByShell: Record<string, string>;
  basicsByShell: Record<string, Record<string, unknown>>;
}>({
  activeTabKey: 'main',
  allShells: [],
  activeSubTabByShell: {},
  currentDirByShell: {},
  basicsByShell: {}
});

export const drawerActivity = reactive<{
  running: boolean;
  awaitingConfirm: boolean;
  mcpClients: ExternalMcpClientSnapshot[];
  skills: HarnessSkill[];
  activeToolCount: number;
  selectedRunSkillIds: string[];
  mcpPanelSubView: 'mcp' | 'tools';
}>({
  running: false,
  awaitingConfirm: false,
  mcpClients: [],
  skills: [],
  activeToolCount: 0,
  selectedRunSkillIds: [],
  mcpPanelSubView: 'mcp'
});

export const pendingSnippets = reactive<ContextSnippet[]>([]);
export const composerFocusTick = reactive({ count: 0, presetPrompt: '' });

export const activeWorkspaceShell = computed<ShellSummary | null>(() => {
  if (!workspaceContext.activeTabKey || workspaceContext.activeTabKey === 'main') {
    return null;
  }
  return workspaceContext.allShells.find((s) => s.id === workspaceContext.activeTabKey) || null;
});

export function syncAppWorkspaceState(activeTabKey: string, allShells: ShellSummary[]) {
  workspaceContext.activeTabKey = activeTabKey;
  workspaceContext.allShells = allShells;
}

export function syncShellSubState(
  shellId: string,
  subTab: string,
  currentDir?: string,
  basics?: Record<string, unknown>
) {
  if (!shellId) return;
  workspaceContext.activeSubTabByShell[shellId] = subTab;
  if (typeof currentDir === 'string' && currentDir) {
    workspaceContext.currentDirByShell[shellId] = currentDir;
  }
  if (basics && Object.keys(basics).length > 0) {
    workspaceContext.basicsByShell[shellId] = basics;
  }
}

export function setMcpClientSnapshots(list: ExternalMcpClientSnapshot[]) {
  drawerActivity.mcpClients = Array.isArray(list) ? list : [];
}

export function setSkillSnapshots(list: HarnessSkill[]) {
  drawerActivity.skills = Array.isArray(list) ? list : [];
}

export function setActiveToolCount(count: number) {
  drawerActivity.activeToolCount = Math.max(0, Number(count) || 0);
}

export function enabledMcpCount(): number {
  return drawerActivity.mcpClients.filter((s) => s.enabled).length;
}

export function enabledSkillCount(): number {
  return drawerActivity.skills.filter((s) => s.enabled).length;
}

export function toggleRunSkill(skillId: string) {
  const idx = drawerActivity.selectedRunSkillIds.indexOf(skillId);
  if (idx >= 0) drawerActivity.selectedRunSkillIds.splice(idx, 1);
  else drawerActivity.selectedRunSkillIds.push(skillId);
}

export function addContextSnippet(input: Omit<ContextSnippet, 'id'>) {
  const clean = (input.content || '').trim();
  if (!clean) return;
  const id = `sn_${Date.now().toString(36)}_${Math.random().toString(36).slice(2, 6)}`;
  pendingSnippets.push({
    ...input,
    content: clean,
    id
  });
  if (pendingSnippets.length > 6) {
    pendingSnippets.splice(0, pendingSnippets.length - 6);
  }
}

export function removeContextSnippet(id: string) {
  const idx = pendingSnippets.findIndex((s) => s.id === id);
  if (idx >= 0) pendingSnippets.splice(idx, 1);
}

export function clearContextSnippets() {
  pendingSnippets.splice(0, pendingSnippets.length);
}

export function registerSelectionProvider(key: string, fn: SelectionProvider): () => void {
  selectionProviders.set(key, fn);
  return () => {
    if (selectionProviders.get(key) === fn) {
      selectionProviders.delete(key);
    }
  };
}

/**
 * Pulls live terminal / console / browser selection for the given shell (or active workspace).
 */
export function pullWorkspaceSelection(preferredShellId?: string): Omit<ContextSnippet, 'id'> | null {
  const sid = preferredShellId || activeWorkspaceShell.value?.id || '';
  if (sid) {
    const activeSub = workspaceContext.activeSubTabByShell[sid] || '';
    const keysToTry = activeSub === 'terminal'
      ? [`terminal:${sid}`, `cmd:${sid}`]
      : [`cmd:${sid}`, `terminal:${sid}`];
    for (const k of keysToTry) {
      const fn = selectionProviders.get(k);
      if (fn) {
        const res = fn();
        if (res && res.content.trim()) return res;
      }
    }
  }
  const domSel = window.getSelection?.()?.toString().trim() || '';
  if (domSel) {
    return {
      shellId: sid || undefined,
      source: 'workspace',
      label: `页面选中 (${domSel.length} 字符)`,
      content: domSel
    };
  }
  return null;
}

export function onWorkspaceAction(listener: ActionListener): () => void {
  actionListeners.add(listener);
  return () => {
    actionListeners.delete(listener);
  };
}

export function dispatchWorkspaceAction(action: WorkspaceAction) {
  for (const fn of actionListeners) {
    try {
      fn(action);
    } catch {
      // isolate listener failures
    }
  }
}
