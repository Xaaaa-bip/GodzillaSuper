import { computed, ref, shallowRef } from 'vue';
import type { DrawerMode, DrawerOpenPayload, DrawerPanelDef } from './types';
import { addContextSnippet, composerFocusTick } from './workspaceActionBus';

const STORAGE_KEY = 'gsl5_right_drawer_v1';
const MIN_WIDTH_PX = 280;
const DEFAULT_WIDTH_RATIO = 0.33;
const DEFAULT_MIN_INITIAL_PX = 420;
const DOCK_BREAKPOINT_PX = 1024;
const MIN_LEFT_STAGE_PX = 240;

interface PersistedDrawerState {
  widthPx?: number;
  widthRatio?: number;
  preferredMode?: 'dock' | 'overlay';
  activePanelId?: string;
}

function loadPersisted(): PersistedDrawerState {
  try {
    const raw = localStorage.getItem(STORAGE_KEY);
    if (!raw) return {};
    const parsed = JSON.parse(raw) as PersistedDrawerState;
    return parsed && typeof parsed === 'object' ? parsed : {};
  } catch {
    return {};
  }
}

const persisted = loadPersisted();

const panels = shallowRef<DrawerPanelDef[]>([]);
const isOpen = ref(false);
const activePanelId = ref<string>(persisted.activePanelId || 'ai-harness');
const preferredMode = ref<'dock' | 'overlay'>(persisted.preferredMode === 'overlay' ? 'overlay' : 'dock');
const isExpanded = ref(false);
const viewportWidth = ref<number>(typeof window !== 'undefined' ? window.innerWidth : 1440);
const isResizing = ref(false);
const pinnedShellRequest = ref<string>('');

const initialRatio =
  typeof persisted.widthRatio === 'number' && persisted.widthRatio > 0.12 && persisted.widthRatio < 0.96
    ? persisted.widthRatio
    : typeof persisted.widthPx === 'number' && persisted.widthPx >= MIN_WIDTH_PX
      ? persisted.widthPx / Math.max(800, viewportWidth.value)
      : Math.max(DEFAULT_WIDTH_RATIO, DEFAULT_MIN_INITIAL_PX / Math.max(800, viewportWidth.value));

const widthRatio = ref<number>(initialRatio);
const widthPx = ref<number>(clampWidthForViewport(Math.round(viewportWidth.value * widthRatio.value), viewportWidth.value, preferredMode.value));

let resizeDebounceTimer: number | null = null;
let viewportBound = false;

function maxWidthForViewport(vw: number, mode: DrawerMode): number {
  if (vw <= 640) return vw;
  if (mode === 'dock') {
    const byRatio = Math.floor(vw * 0.82);
    const byStageGuard = Math.max(MIN_WIDTH_PX + 80, vw - MIN_LEFT_STAGE_PX);
    return Math.max(MIN_WIDTH_PX + 40, Math.min(byRatio, byStageGuard));
  }
  return Math.max(MIN_WIDTH_PX + 40, Math.floor(vw * 0.94));
}

function clampWidthForViewport(px: number, vw: number, mode: DrawerMode): number {
  if (vw <= 640) return vw;
  const maxPx = maxWidthForViewport(vw, mode);
  const minPx = Math.min(MIN_WIDTH_PX, maxPx);
  return Math.max(minPx, Math.min(maxPx, Math.round(px)));
}

function persistState() {
  try {
    localStorage.setItem(
      STORAGE_KEY,
      JSON.stringify({
        widthPx: widthPx.value,
        widthRatio: Number(widthRatio.value.toFixed(4)),
        preferredMode: preferredMode.value,
        activePanelId: activePanelId.value
      })
    );
  } catch {
    // ignore storage quota failures
  }
}

export function broadcastDrawerResize(immediate = false) {
  if (typeof window === 'undefined') return;
  if (resizeDebounceTimer !== null) {
    window.clearTimeout(resizeDebounceTimer);
    resizeDebounceTimer = null;
  }
  const emit = () => {
    window.dispatchEvent(
      new CustomEvent('gsl5:drawer-resize', {
        detail: {
          open: isOpen.value,
          width: widthPx.value,
          mode: effectiveMode.value
        }
      })
    );
  };
  if (immediate) {
    window.requestAnimationFrame(emit);
  } else {
    resizeDebounceTimer = window.setTimeout(() => {
      resizeDebounceTimer = null;
      emit();
    }, 120);
  }
}

const effectiveMode = computed<DrawerMode>(() => {
  if (isExpanded.value) return 'expanded';
  if (viewportWidth.value < DOCK_BREAKPOINT_PX) return 'overlay';
  return preferredMode.value;
});

function bindViewportListener() {
  if (viewportBound || typeof window === 'undefined') return;
  viewportBound = true;
  window.addEventListener('resize', () => {
    viewportWidth.value = window.innerWidth;
    // Adaptively scale drawer width proportionally to the new viewport width
    widthPx.value = clampWidthForViewport(
      Math.round(viewportWidth.value * widthRatio.value),
      viewportWidth.value,
      effectiveMode.value
    );
    if (isOpen.value) {
      broadcastDrawerResize(false);
    }
  });
}

const computedWidthStyle = computed<string>(() => {
  const vw = viewportWidth.value;
  if (vw <= 640) return '100%';
  if (effectiveMode.value === 'expanded') {
    const wide = clampWidthForViewport(Math.floor(vw * 0.78), vw, 'expanded');
    return `${wide}px`;
  }
  return `${clampWidthForViewport(widthPx.value, vw, effectiveMode.value)}px`;
});

export function registerPanel(def: DrawerPanelDef) {
  const next = panels.value.filter((p) => p.id !== def.id);
  next.push(def);
  next.sort((a, b) => (a.order ?? 100) - (b.order ?? 100));
  panels.value = next;
  if (!panels.value.some((p) => p.id === activePanelId.value) && panels.value.length > 0) {
    activePanelId.value = panels.value[0].id;
  }
}

export function useRightDrawer() {
  bindViewportListener();

  function open(panelId?: string, payload?: DrawerOpenPayload) {
    if (panelId && panels.value.some((p) => p.id === panelId)) {
      activePanelId.value = panelId;
    }
    if (payload?.snippet) {
      addContextSnippet(payload.snippet);
    }
    if (payload?.shellId) {
      pinnedShellRequest.value = payload.shellId;
    }
    if (payload?.prompt) {
      composerFocusTick.presetPrompt = payload.prompt;
    }
    isOpen.value = true;
    widthPx.value = clampWidthForViewport(
      Math.round(viewportWidth.value * widthRatio.value),
      viewportWidth.value,
      effectiveMode.value
    );
    persistState();
    broadcastDrawerResize(false);
    if (payload?.focusInput !== false) {
      composerFocusTick.count += 1;
    }
  }

  function close() {
    if (!isOpen.value) return;
    isOpen.value = false;
    isExpanded.value = false;
    broadcastDrawerResize(false);
  }

  function toggle(panelId?: string) {
    if (isOpen.value && (!panelId || activePanelId.value === panelId)) {
      close();
    } else {
      open(panelId);
    }
  }

  function selectPanel(panelId: string) {
    if (!panels.value.some((p) => p.id === panelId)) return;
    activePanelId.value = panelId;
    persistState();
  }

  function toggleDockOverlay() {
    if (isExpanded.value) {
      isExpanded.value = false;
    }
    preferredMode.value = preferredMode.value === 'dock' ? 'overlay' : 'dock';
    widthPx.value = clampWidthForViewport(widthPx.value, viewportWidth.value, effectiveMode.value);
    persistState();
    broadcastDrawerResize(false);
  }

  function toggleExpanded() {
    isExpanded.value = !isExpanded.value;
    broadcastDrawerResize(false);
  }

  function setWidth(px: number, commit = false) {
    if (isExpanded.value) {
      isExpanded.value = false;
    }
    const clamped = clampWidthForViewport(px, viewportWidth.value, effectiveMode.value);
    widthPx.value = clamped;
    if (viewportWidth.value > 0) {
      widthRatio.value = Math.max(0.15, Math.min(0.94, clamped / viewportWidth.value));
    }
    if (commit) {
      persistState();
      broadcastDrawerResize(true);
    }
  }

  function resetWidth() {
    isExpanded.value = false;
    widthRatio.value = Math.max(DEFAULT_WIDTH_RATIO, DEFAULT_MIN_INITIAL_PX / Math.max(800, viewportWidth.value));
    widthPx.value = clampWidthForViewport(
      Math.round(viewportWidth.value * widthRatio.value),
      viewportWidth.value,
      effectiveMode.value
    );
    persistState();
    broadcastDrawerResize(true);
  }

  function setResizing(active: boolean) {
    isResizing.value = active;
    if (typeof document !== 'undefined') {
      if (active) {
        document.documentElement.dataset.drawerResizing = 'true';
      } else {
        delete document.documentElement.dataset.drawerResizing;
        persistState();
        broadcastDrawerResize(true);
      }
    }
  }

  return {
    panels,
    isOpen,
    activePanelId,
    preferredMode,
    isExpanded,
    effectiveMode,
    widthPx,
    widthRatio,
    computedWidthStyle,
    isResizing,
    viewportWidth,
    pinnedShellRequest,
    canDock: computed(() => viewportWidth.value >= DOCK_BREAKPOINT_PX),
    open,
    close,
    toggle,
    selectPanel,
    toggleDockOverlay,
    toggleExpanded,
    setWidth,
    resetWidth,
    setResizing
  };
}
