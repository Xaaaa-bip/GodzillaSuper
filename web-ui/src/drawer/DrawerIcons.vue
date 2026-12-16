<template>
  <svg
    class="rd-svg"
    :width="size"
    :height="size"
    viewBox="0 0 16 16"
    fill="none"
    stroke="currentColor"
    stroke-width="1.5"
    stroke-linecap="round"
    stroke-linejoin="round"
    aria-hidden="true"
  >
    <template v-if="name === 'spark'">
      <path d="M8 1.5l1.6 4.4L14 7.5l-4.4 1.6L8 13.5l-1.6-4.4L2 7.5l4.4-1.6L8 1.5z" />
    </template>
    <template v-else-if="name === 'plug'">
      <path d="M6 2v3M10 2v3M4 5h8v2.8a4 4 0 0 1-8 0V5zM8 11.8V14" />
    </template>
    <template v-else-if="name === 'sliders'">
      <path d="M2.5 4h11M2.5 8h11M2.5 12h11" />
      <circle cx="5.5" cy="4" r="1.4" fill="var(--bg-panel)" />
      <circle cx="10.5" cy="8" r="1.4" fill="var(--bg-panel)" />
      <circle cx="6.5" cy="12" r="1.4" fill="var(--bg-panel)" />
    </template>
    <template v-else-if="name === 'pin'">
      <path d="M9.8 2.2l4 4-1.4 1.4-1-.4-2.5 2.5.4 2.1-1.2 1.2-2.2-2.2-3 3-.9-.9 3-3-2.2-2.2 1.2-1.2 2.1.4 2.5-2.5-.4-1 1.4-1.2z" />
    </template>
    <template v-else-if="name === 'dock'">
      <rect x="2" y="2.5" width="12" height="11" rx="1.6" />
      <path d="M9.8 2.5v11" />
    </template>
    <template v-else-if="name === 'expand'">
      <path d="M6 3H3v3M10 13h3v-3M3 3l4 4M13 13l-4-4" />
    </template>
    <template v-else-if="name === 'shrink'">
      <path d="M3 6h3V3M13 10h-3v3M6 6L2.5 2.5M10 10l3.5 3.5" />
    </template>
    <template v-else-if="name === 'close'">
      <path d="M4 4l8 8M12 4l-8 8" />
    </template>
    <template v-else-if="name === 'send'">
      <path d="M8 12.5V3.5M4.2 7.2L8 3.5l3.8 3.7" />
    </template>
    <template v-else-if="name === 'stop'">
      <rect x="4" y="4" width="8" height="8" rx="1.4" fill="currentColor" stroke="none" />
    </template>
    <template v-else-if="name === 'clip'">
      <path d="M11.5 6.8L6.8 11.5a2.3 2.3 0 0 1-3.3-3.3l5.3-5.3a1.5 1.5 0 0 1 2.1 2.1L5.8 10a.7.7 0 0 1-1-1l4.4-4.4" />
    </template>
    <template v-else-if="name === 'terminal'">
      <rect x="1.8" y="2.5" width="12.4" height="11" rx="1.6" />
      <path d="M4.5 6.2L7 8.2l-2.5 2M8.2 10.2h3.2" />
    </template>
    <template v-else-if="name === 'copy'">
      <rect x="5.5" y="5.5" width="8" height="8" rx="1.3" />
      <path d="M3.5 10.5H3a1.2 1.2 0 0 1-1.2-1.2V3A1.2 1.2 0 0 1 3 1.8h6.3A1.2 1.2 0 0 1 10.5 3v.5" />
    </template>
    <template v-else-if="name === 'check'">
      <path d="M3.2 8.4l3 3.1 6.6-6.8" />
    </template>
    <template v-else-if="name === 'refresh'">
      <path d="M13 7a5 5 0 1 0-1.3 3.4M13 3.5V7H9.5" />
    </template>
    <template v-else-if="name === 'plus'">
      <path d="M8 3.2v9.6M3.2 8h9.6" />
    </template>
    <template v-else-if="name === 'trash'">
      <path d="M3 4.5h10M6 4.5V3h4v1.5M4.8 4.5l.6 8.5h5.2l.6-8.5" />
    </template>
    <template v-else-if="name === 'search'">
      <circle cx="7.2" cy="7.2" r="4.5" />
      <path d="M10.7 10.7L13.8 13.8" />
    </template>
    <template v-else-if="name === 'chevron-down'">
      <path d="M4.2 6.2L8 10l3.8-3.8" />
    </template>
    <template v-else-if="name === 'arrow-left'">
      <path d="M12.5 8H3.5M7.2 4.2L3.5 8l3.7 3.8" />
    </template>
    <template v-else-if="name === 'shield'">
      <path d="M8 1.8l5 2.2v3.8c0 3.1-2.1 5.3-5 6.4-2.9-1.1-5-3.3-5-6.4V4l5-2.2z" />
    </template>
    <template v-else-if="name === 'cpu'">
      <rect x="4.5" y="4.5" width="7" height="7" rx="1.2" />
      <path d="M6.5 2v2.5M9.5 2v2.5M6.5 11.5V14M9.5 11.5V14M2 6.5h2.5M2 9.5h2.5M11.5 6.5H14M11.5 9.5H14" />
    </template>
    <template v-else-if="name === 'eye'">
      <path d="M1.8 8s2.3-4 6.2-4 6.2 4 6.2 4-2.3 4-6.2 4-6.2-4-6.2-4z" />
      <circle cx="8" cy="8" r="1.7" />
    </template>
    <template v-else-if="name === 'eye-off'">
      <path d="M2.5 2.5l11 11M6.4 4.2A6.5 6.5 0 0 1 8 4c3.9 0 6.2 4 6.2 4a11 11 0 0 1-2 2.4M4.3 5.5A10.6 10.6 0 0 0 1.8 8s2.3 4 6.2 4c.9 0 1.7-.2 2.4-.5" />
    </template>
    <template v-else-if="name === 'alert'">
      <path d="M8 2.2L14 13H2L8 2.2zM8 6.2v3.2M8 11.2h.01" />
    </template>
    <template v-else-if="name === 'history'">
      <circle cx="8" cy="8" r="5.6" />
      <path d="M8 4.8v3.4l2.4 1.4" />
    </template>
    <template v-else-if="name === 'book'">
      <path d="M2.8 3.2A1.7 1.7 0 0 1 4.5 1.8h8.7v11.4H4.5a1.7 1.7 0 0 0-1.7 1.4V3.2z" />
      <path d="M2.8 13.2a1.7 1.7 0 0 1 1.7-1.4h8.7" />
      <path d="M5.6 5.2h4.8M5.6 7.8h3.4" />
    </template>
    <template v-else-if="name === 'wrench'">
      <path d="M10.8 2.4a3.3 3.3 0 0 0-4 4.4L3 10.6a1.4 1.4 0 0 0 2 2l3.8-3.8a3.3 3.3 0 0 0 4.4-4l-1.8 1.8-1.8-1.8 1.2-2.4z" />
    </template>
    <template v-else-if="name === 'upload'">
      <path d="M8 10.5V3M5 5.8L8 2.8l3 3M2.8 12.8h10.4" />
    </template>
    <template v-else-if="name === 'play'">
      <path d="M4.5 3.2l8 4.8-8 4.8V3.2z" />
    </template>
  </svg>
</template>

<script setup lang="ts">
withDefaults(
  defineProps<{
    name: string;
    size?: number;
  }>(),
  { size: 14 }
);
</script>

<style scoped>
.rd-svg {
  display: inline-block;
  flex-shrink: 0;
  vertical-align: middle;
}
</style>
