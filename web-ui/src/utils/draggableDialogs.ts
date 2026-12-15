/**
 * Enables desktop-like resizing (all 8 edges/corners + bottom-right corner grip)
 * and title-bar dragging for all native <dialog> modals.
 * Resets custom size/position when the dialog closes so it reopens cleanly.
 */
let installed = false;

type ResizeDir = '' | 'n' | 's' | 'e' | 'w' | 'ne' | 'nw' | 'se' | 'sw';

const CURSOR_MAP: Record<ResizeDir, string> = {
  '': '',
  n: 'ns-resize',
  s: 'ns-resize',
  e: 'ew-resize',
  w: 'ew-resize',
  ne: 'nesw-resize',
  sw: 'nesw-resize',
  nw: 'nwse-resize',
  se: 'nwse-resize'
};

export function enableDraggableDialogs(): void {
  if (installed) return;
  installed = true;

  const MIN_WIDTH = 340;
  const MIN_HEIGHT = 220;
  const EDGE_HIT = 6;
  const CORNER_HIT = 14;

  let mode: 'none' | 'drag' | 'resize' = 'none';
  let activeDialog: HTMLDialogElement | null = null;
  let resizeDir: ResizeDir = '';
  let startX = 0;
  let startY = 0;
  let startRect: DOMRect | null = null;
  let offsetX = 0;
  let offsetY = 0;

  function clamp(val: number, min: number, max: number): number {
    return Math.max(min, Math.min(val, max));
  }

  function getTopOpenDialog(): HTMLDialogElement | null {
    const openDialogs = document.querySelectorAll<HTMLDialogElement>('dialog[open]');
    return openDialogs.length > 0 ? openDialogs[openDialogs.length - 1] : null;
  }

  function detectResizeDir(dialog: HTMLDialogElement, x: number, y: number): ResizeDir {
    const r = dialog.getBoundingClientRect();
    if (x < r.left - EDGE_HIT || x > r.right + EDGE_HIT || y < r.top - EDGE_HIT || y > r.bottom + EDGE_HIT) {
      return '';
    }
    // Generous bottom-right corner handle area matching visual grip
    if (x >= r.right - CORNER_HIT && x <= r.right + EDGE_HIT && y >= r.bottom - CORNER_HIT && y <= r.bottom + EDGE_HIT) {
      return 'se';
    }
    const nearLeft = Math.abs(x - r.left) <= EDGE_HIT;
    const nearRight = Math.abs(x - r.right) <= EDGE_HIT;
    const nearTop = Math.abs(y - r.top) <= EDGE_HIT;
    const nearBottom = Math.abs(y - r.bottom) <= EDGE_HIT;

    let dir = '';
    if (nearTop) dir += 'n';
    else if (nearBottom) dir += 's';
    if (nearLeft) dir += 'w';
    else if (nearRight) dir += 'e';
    return dir as ResizeDir;
  }

  function lockToFixedGeometry(dialog: HTMLDialogElement, rect: DOMRect, forResize: boolean) {
    dialog.style.inset = 'auto';
    dialog.style.margin = '0';
    dialog.style.right = 'auto';
    dialog.style.bottom = 'auto';
    dialog.style.transform = 'none';
    dialog.style.left = `${Math.round(rect.left)}px`;
    dialog.style.top = `${Math.round(rect.top)}px`;
    if (forResize) {
      dialog.style.width = `${Math.round(rect.width)}px`;
      dialog.style.height = `${Math.round(rect.height)}px`;
      dialog.style.maxWidth = 'calc(100vw - 16px)';
      dialog.style.maxHeight = 'calc(100vh - 16px)';
      dialog.dataset.resized = '1';
    }
    dialog.dataset.dragged = '1';
  }

  function resetDialogGeometry(dialog: HTMLDialogElement) {
    dialog.style.removeProperty('inset');
    dialog.style.removeProperty('left');
    dialog.style.removeProperty('top');
    dialog.style.removeProperty('right');
    dialog.style.removeProperty('bottom');
    dialog.style.removeProperty('margin');
    dialog.style.removeProperty('transform');
    dialog.style.removeProperty('width');
    dialog.style.removeProperty('height');
    dialog.style.removeProperty('max-width');
    dialog.style.removeProperty('max-height');
    dialog.style.removeProperty('cursor');
    delete dialog.dataset.dragged;
    delete dialog.dataset.resized;
  }

  function stopInteraction() {
    if (!activeDialog) return;
    activeDialog.classList.remove('is-dragging', 'is-resizing');
    document.documentElement.style.removeProperty('cursor');
    activeDialog = null;
    mode = 'none';
    resizeDir = '';
    startRect = null;
    window.removeEventListener('pointermove', onActivePointerMove);
    window.removeEventListener('pointerup', stopInteraction);
    window.removeEventListener('pointercancel', stopInteraction);
    window.removeEventListener('blur', stopInteraction);
  }

  function onActivePointerMove(e: PointerEvent) {
    if (!activeDialog) return;

    if (mode === 'drag' && startRect) {
      const minLeft = Math.min(0, -startRect.width + 80);
      const maxLeft = Math.max(0, window.innerWidth - 80);
      const maxTop = Math.max(0, window.innerHeight - 40);
      const left = clamp(e.clientX - offsetX, minLeft, maxLeft);
      const top = clamp(e.clientY - offsetY, 0, maxTop);
      activeDialog.style.left = `${Math.round(left)}px`;
      activeDialog.style.top = `${Math.round(top)}px`;
      return;
    }

    if (mode === 'resize' && startRect) {
      const dx = e.clientX - startX;
      const dy = e.clientY - startY;
      const maxW = Math.max(MIN_WIDTH, window.innerWidth - 16);
      const maxH = Math.max(MIN_HEIGHT, window.innerHeight - 16);

      let left = startRect.left;
      let top = startRect.top;
      let width = startRect.width;
      let height = startRect.height;

      if (resizeDir.includes('e')) {
        const availW = Math.min(maxW, window.innerWidth - startRect.left - 8);
        width = clamp(startRect.width + dx, MIN_WIDTH, Math.max(MIN_WIDTH, availW));
      }
      if (resizeDir.includes('s')) {
        const availH = Math.min(maxH, window.innerHeight - startRect.top - 8);
        height = clamp(startRect.height + dy, MIN_HEIGHT, Math.max(MIN_HEIGHT, availH));
      }
      if (resizeDir.includes('w')) {
        const rightEdge = startRect.right;
        const minLeft = Math.max(8, rightEdge - maxW);
        const maxLeft = rightEdge - MIN_WIDTH;
        left = clamp(startRect.left + dx, minLeft, maxLeft);
        width = rightEdge - left;
      }
      if (resizeDir.includes('n')) {
        const bottomEdge = startRect.bottom;
        const minTop = Math.max(8, bottomEdge - maxH);
        const maxTop = bottomEdge - MIN_HEIGHT;
        top = clamp(startRect.top + dy, minTop, maxTop);
        height = bottomEdge - top;
      }

      activeDialog.style.left = `${Math.round(left)}px`;
      activeDialog.style.top = `${Math.round(top)}px`;
      activeDialog.style.width = `${Math.round(width)}px`;
      activeDialog.style.height = `${Math.round(height)}px`;
    }
  }

  // Hover cursor feedback along dialog borders/corners
  document.addEventListener('pointermove', (e: PointerEvent) => {
    if (mode !== 'none') return;
    const dlg = getTopOpenDialog();
    if (!dlg) return;
    const dir = detectResizeDir(dlg, e.clientX, e.clientY);
    if (dir) {
      dlg.style.cursor = CURSOR_MAP[dir];
    } else if (dlg.style.cursor) {
      dlg.style.removeProperty('cursor');
    }
  });

  document.addEventListener('pointerdown', (e: PointerEvent) => {
    if (e.button !== 0) return;
    const dlg = getTopOpenDialog();
    if (!dlg) return;

    const target = e.target as HTMLElement | null;
    const dir = detectResizeDir(dlg, e.clientX, e.clientY);

    // 1. Border / corner resize takes priority when pointer is on dialog edge/corner
    if (dir) {
      const isCornerSE = dir === 'se';
      if (!isCornerSE && target && target.closest('button, a, input, select, textarea')) {
        // Don't steal clicks from form controls unless clearly on outer border
        const r = dlg.getBoundingClientRect();
        const onOuterEdge =
          Math.abs(e.clientX - r.left) <= 3 ||
          Math.abs(e.clientX - r.right) <= 3 ||
          Math.abs(e.clientY - r.top) <= 3 ||
          Math.abs(e.clientY - r.bottom) <= 3;
        if (!onOuterEdge) return;
      }
      const rect = dlg.getBoundingClientRect();
      startRect = rect;
      startX = e.clientX;
      startY = e.clientY;
      resizeDir = dir;
      mode = 'resize';
      activeDialog = dlg;
      lockToFixedGeometry(dlg, rect, true);
      dlg.classList.add('is-resizing');
      document.documentElement.style.cursor = CURSOR_MAP[dir];
      e.preventDefault();

      window.addEventListener('pointermove', onActivePointerMove);
      window.addEventListener('pointerup', stopInteraction);
      window.addEventListener('pointercancel', stopInteraction);
      window.addEventListener('blur', stopInteraction);
      return;
    }

    // 2. Title bar drag-move
    if (!target) return;
    if (target.closest('button, a, input, select, textarea, [data-no-drag]')) return;
    const head = target.closest('.dialog-head') as HTMLElement | null;
    if (!head) return;
    const dialog = head.closest('dialog') as HTMLDialogElement | null;
    if (!dialog || !dialog.open) return;

    const rect = dialog.getBoundingClientRect();
    startRect = rect;
    offsetX = e.clientX - rect.left;
    offsetY = e.clientY - rect.top;
    mode = 'drag';
    activeDialog = dialog;
    lockToFixedGeometry(dialog, rect, false);
    dialog.classList.add('is-dragging');
    e.preventDefault();

    window.addEventListener('pointermove', onActivePointerMove);
    window.addEventListener('pointerup', stopInteraction);
    window.addEventListener('pointercancel', stopInteraction);
    window.addEventListener('blur', stopInteraction);
  });

  // Reset geometry when any <dialog> closes (capture phase because 'close' does not bubble)
  document.addEventListener(
    'close',
    (e: Event) => {
      const target = e.target;
      if (target instanceof HTMLDialogElement) {
        if (activeDialog === target) stopInteraction();
        resetDialogGeometry(target);
      }
    },
    true
  );

  // Keep resized/moved dialogs within viewport on browser resize
  window.addEventListener('resize', () => {
    const dialogs = document.querySelectorAll<HTMLDialogElement>('dialog[open][data-dragged="1"]');
    dialogs.forEach((dlg) => {
      const rect = dlg.getBoundingClientRect();
      const left = clamp(rect.left, Math.min(0, -rect.width + 80), Math.max(0, window.innerWidth - 80));
      const top = clamp(rect.top, 0, Math.max(0, window.innerHeight - 40));
      dlg.style.left = `${Math.round(left)}px`;
      dlg.style.top = `${Math.round(top)}px`;
    });
  });
}
