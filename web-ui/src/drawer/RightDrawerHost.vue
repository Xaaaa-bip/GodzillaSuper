<template>
  <div v-if="drawer.isOpen.value" class="rd-host-wrap" :class="`mode-${drawer.effectiveMode.value}`">
    <div
      v-if="drawer.effectiveMode.value !== 'dock'"
      class="rd-backdrop"
      aria-hidden="true"
      @click="drawer.close()"
    />

    <aside
      ref="asideRef"
      class="rd-shell"
      :class="[`mode-${drawer.effectiveMode.value}`, { resizing: drawer.isResizing.value }]"
      :style="{ width: drawer.computedWidthStyle.value }"
      role="complementary"
      aria-label="右侧 AI 助手与外接工具抽屉"
      @keydown.esc.stop="onEscKey"
    >
      <!-- Pointer-Events Left Resize Rail (active in all desktop modes) -->
      <div
        v-if="drawer.viewportWidth.value > 640"
        class="rd-resizer"
        role="separator"
        aria-orientation="vertical"
        aria-label="拖拽调整抽屉宽度（双击重置）"
        tabindex="0"
        title="拖拽调整宽度（280px ~ 85% 屏宽，双击恢复默认）"
        @pointerdown="onResizePointerDown"
        @pointermove="onResizePointerMove"
        @pointerup="onResizePointerUp"
        @pointercancel="onResizePointerUp"
        @dblclick="drawer.resetWidth()"
        @keydown.left.prevent="drawer.setWidth(drawer.widthPx.value + 32, true)"
        @keydown.right.prevent="drawer.setWidth(drawer.widthPx.value - 32, true)"
      >
        <span class="rd-resizer-grip" aria-hidden="true" />
      </div>

      <!-- Sleek Segmented Top Header -->
      <header class="rd-header">
        <div class="rd-segmented" role="tablist" aria-label="抽屉面板切换">
          <button
            v-for="p in drawer.panels.value"
            :key="p.id"
            type="button"
            role="tab"
            class="rd-seg-btn"
            :class="{ active: drawer.activePanelId.value === p.id }"
            :aria-selected="drawer.activePanelId.value === p.id"
            @click="drawer.selectPanel(p.id)"
          >
            <DrawerIcons :name="p.id === 'external-mcp' ? 'plug' : p.id === 'skills' ? 'book' : 'spark'" :size="13" />
            <span>{{ p.title }}</span>
            <span
              v-if="resolveBadge(p) !== undefined && resolveBadge(p) !== ''"
              class="rd-seg-badge mono"
              :class="{ warn: p.id === 'ai-harness' && drawerActivity.awaitingConfirm }"
            >
              {{ resolveBadge(p) }}
            </span>
          </button>
        </div>

        <div class="rd-header-actions">
          <button
            v-if="drawer.canDock.value"
            type="button"
            class="rd-ghost-ico"
            :class="{ active: drawer.effectiveMode.value === 'dock' }"
            :title="drawer.effectiveMode.value === 'dock' ? '切换为浮层覆盖' : '切换为侧边并排 (Dock)'"
            :aria-label="drawer.effectiveMode.value === 'dock' ? '切换为浮层' : '切换为并排'"
            @click="drawer.toggleDockOverlay()"
          >
            <DrawerIcons name="dock" :size="14" />
          </button>
          <button
            type="button"
            class="rd-ghost-ico"
            :class="{ active: drawer.isExpanded.value }"
            :title="drawer.isExpanded.value ? '还原默认宽度' : '宽屏展开'"
            :aria-label="drawer.isExpanded.value ? '还原宽度' : '宽屏展开'"
            @click="drawer.toggleExpanded()"
          >
            <DrawerIcons :name="drawer.isExpanded.value ? 'shrink' : 'expand'" :size="14" />
          </button>
          <button
            type="button"
            class="rd-ghost-ico rd-close-ico"
            title="关闭抽屉 (Alt+I)"
            aria-label="关闭抽屉"
            @click="drawer.close()"
          >
            <DrawerIcons name="close" :size="14" />
          </button>
        </div>
      </header>

      <!-- Pluggable KeepAlive Panel Body -->
      <div class="rd-body">
        <KeepAlive>
          <component :is="activePanel.component" v-if="activePanel" :key="activePanel.id" />
        </KeepAlive>
      </div>
    </aside>
  </div>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue';
import DrawerIcons from './DrawerIcons.vue';
import type { DrawerPanelDef } from './types';
import { useRightDrawer } from './useRightDrawer';
import { drawerActivity } from './workspaceActionBus';

const drawer = useRightDrawer();
const asideRef = ref<HTMLElement | null>(null);

const activePanel = computed(() =>
  drawer.panels.value.find((p) => p.id === drawer.activePanelId.value) || drawer.panels.value[0] || null
);

function resolveBadge(p: DrawerPanelDef): string | number | undefined {
  return p.badge ? p.badge() : undefined;
}

function onEscKey() {
  if (drawer.effectiveMode.value !== 'dock') {
    drawer.close();
  }
}

let activePointerId: number | null = null;
let dragStartX = 0;
let dragStartWidth = 0;

function onResizePointerDown(e: PointerEvent) {
  if (e.button !== 0) return;
  const el = e.currentTarget as HTMLElement | null;
  if (!el) return;
  activePointerId = e.pointerId;
  dragStartX = e.clientX;
  dragStartWidth = asideRef.value?.getBoundingClientRect().width || drawer.widthPx.value;
  el.setPointerCapture(e.pointerId);
  drawer.setResizing(true);
}

function onResizePointerMove(e: PointerEvent) {
  if (activePointerId !== e.pointerId) return;
  const delta = dragStartX - e.clientX;
  drawer.setWidth(dragStartWidth + delta, false);
}

function onResizePointerUp(e: PointerEvent) {
  if (activePointerId !== e.pointerId) return;
  const el = e.currentTarget as HTMLElement | null;
  if (el && el.hasPointerCapture(e.pointerId)) {
    el.releasePointerCapture(e.pointerId);
  }
  activePointerId = null;
  drawer.setResizing(false);
}
</script>

<style scoped>
.rd-host-wrap.mode-dock {
  flex-shrink: 0;
  height: 100%;
  display: flex;
  position: relative;
  z-index: 20;
}

.rd-host-wrap.mode-overlay,
.rd-host-wrap.mode-expanded {
  position: absolute;
  inset: 0;
  z-index: 45;
  pointer-events: none;
  display: flex;
  justify-content: flex-end;
}

.rd-backdrop {
  position: absolute;
  inset: 0;
  background: rgba(9, 13, 19, 0.32);
  backdrop-filter: blur(2px);
  pointer-events: auto;
}

.rd-shell {
  position: relative;
  height: 100%;
  max-width: 100%;
  display: flex;
  flex-direction: column;
  background: var(--bg-panel);
  border-left: 1px solid var(--border);
  color: var(--text);
  pointer-events: auto;
  min-width: 280px;
  container-type: inline-size;
  container-name: drawer;
}

.rd-shell.mode-overlay,
.rd-shell.mode-expanded {
  box-shadow: -16px 0 42px rgba(2, 6, 23, 0.28);
}

@media (prefers-reduced-motion: no-preference) {
  .rd-shell:not(.resizing) {
    transition: width 0.16s cubic-bezier(0.2, 0.8, 0.2, 1);
  }
}

.rd-resizer {
  position: absolute;
  top: 0;
  bottom: 0;
  left: -6px;
  width: 12px;
  cursor: col-resize;
  z-index: 10;
  display: flex;
  align-items: center;
  justify-content: center;
  touch-action: pan-y;
}

.rd-resizer:focus-visible {
  outline: 2px solid var(--accent);
  outline-offset: -1px;
}

.rd-resizer-grip {
  width: 3px;
  height: 48px;
  border-radius: 99px;
  background: color-mix(in srgb, var(--border-strong) 45%, transparent);
  transition: background 0.14s ease, height 0.14s ease;
}

.rd-resizer:hover .rd-resizer-grip,
.rd-shell.resizing .rd-resizer-grip {
  background: var(--accent);
  height: 76px;
}

.rd-header {
  height: 42px;
  flex-shrink: 0;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 0 10px;
  background: var(--bg-panel);
  border-bottom: 1px solid var(--border);
  user-select: none;
}

.rd-segmented {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  padding: 2px;
  border-radius: 8px;
  background: var(--bg-elevated);
  border: 1px solid var(--border);
}

.rd-seg-btn {
  min-block-size: 26px;
  padding: 2px 10px;
  font-size: 12px;
  font-weight: 500;
  border: none;
  border-radius: 6px;
  background: transparent;
  color: var(--text-muted);
  gap: 5px;
  white-space: nowrap;
}

.rd-seg-btn:hover {
  color: var(--text);
  background: transparent;
}

.rd-seg-btn.active {
  background: var(--bg-panel);
  color: var(--text);
  font-weight: 600;
  box-shadow: 0 1px 3px rgba(15, 23, 42, 0.1);
}

.rd-seg-badge {
  font-size: 10.5px;
  font-variant-numeric: tabular-nums;
  padding: 0 5px;
  border-radius: 99px;
  background: var(--accent-soft);
  color: var(--accent);
  line-height: 16px;
}

.rd-seg-badge.warn {
  background: color-mix(in srgb, var(--warn) 18%, transparent);
  color: var(--warn);
}

.rd-header-actions {
  display: flex;
  align-items: center;
  gap: 2px;
  flex-shrink: 0;
}

.rd-ghost-ico {
  min-block-size: 28px;
  min-inline-size: 28px;
  padding: 4px;
  border: none;
  border-radius: 6px;
  background: transparent;
  color: var(--text-muted);
}

.rd-ghost-ico:hover {
  background: var(--bg-hover);
  color: var(--text);
}

.rd-ghost-ico.active {
  color: var(--accent);
  background: var(--accent-soft);
}

.rd-close-ico:hover {
  color: var(--danger);
  background: var(--danger-soft);
}

.rd-seg-btn:focus-visible,
.rd-ghost-ico:focus-visible {
  outline: 2px solid var(--accent);
  outline-offset: 1px;
}

.rd-body {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}
</style>
