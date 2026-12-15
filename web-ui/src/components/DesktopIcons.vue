<template>
  <svg
    class="gsl-ico"
    :width="size"
    :height="size"
    viewBox="0 0 16 16"
    fill="none"
    stroke="currentColor"
    stroke-width="1.45"
    stroke-linecap="round"
    stroke-linejoin="round"
    aria-hidden="true"
  >
    <template v-if="name === 'target'">
      <circle cx="8" cy="8" r="5.5" />
      <circle cx="8" cy="8" r="2" />
      <path d="M8 1.5v2M8 12.5v2M1.5 8h2M12.5 8h2" />
    </template>
    <template v-else-if="name === 'attack'">
      <path d="M9.5 1.8L4 9h4l-1.5 5.2L12.2 7H8.2l1.3-5.2z" />
    </template>
    <template v-else-if="name === 'settings'">
      <circle cx="8" cy="8" r="2.2" />
      <path d="M8 1.6v1.6M8 12.8v1.6M3.5 3.5l1.1 1.1M11.4 11.4l1.1 1.1M1.6 8h1.6M12.8 8h1.6M3.5 12.5l1.1-1.1M11.4 4.6l1.1-1.1" />
    </template>
    <template v-else-if="name === 'plugin'">
      <path d="M6 2.5v2.3M10 2.5v2.3M4 5h8v3.2a4 4 0 0 1-8 0V5zM8 12.2v2.3" />
    </template>
    <template v-else-if="name === 'database'">
      <ellipse cx="8" cy="3.8" rx="5" ry="1.8" />
      <path d="M3 3.8v8.4c0 1 2.2 1.8 5 1.8s5-.8 5-1.8V3.8" />
      <path d="M3 8c0 1 2.2 1.8 5 1.8s5-.8 5-1.8" />
    </template>
    <template v-else-if="name === 'effects'">
      <rect x="2" y="2.5" width="12" height="9" rx="1.4" />
      <path d="M5.5 13.5h5M8 11.5v2M4.5 8.5l2.2-2.2 1.8 1.6 2.8-2.8" />
    </template>
    <template v-else-if="name === 'info'">
      <rect x="2.5" y="2" width="11" height="12" rx="1.5" />
      <path d="M8 7v4M8 4.8h.01" />
    </template>
    <template v-else-if="name === 'cmd'">
      <rect x="2" y="2.5" width="12" height="11" rx="1.5" />
      <path d="M4.5 6.2L6.8 8 4.5 9.8M8.2 9.8h3" />
    </template>
    <template v-else-if="name === 'file'">
      <path d="M2.2 4.2a1.2 1.2 0 0 1 1.2-1.2h3l1.3 1.5h4.9a1.2 1.2 0 0 1 1.2 1.2v6.1a1.2 1.2 0 0 1-1.2 1.2H3.4a1.2 1.2 0 0 1-1.2-1.2V4.2z" />
    </template>
    <template v-else-if="name === 'netstat'">
      <circle cx="3.5" cy="8" r="1.6" />
      <circle cx="12.5" cy="4" r="1.6" />
      <circle cx="12.5" cy="12" r="1.6" />
      <path d="M5 7.4l6-2.8M5 8.6l6 2.8" />
    </template>
    <template v-else-if="name === 'note'">
      <path d="M3.5 2h7l2.5 2.5V14h-9.5V2z" />
      <path d="M5.5 7h5M5.5 10h3.5" />
    </template>
    <template v-else-if="name === 'terminal'">
      <rect x="1.8" y="2.5" width="12.4" height="11" rx="1.4" />
      <path d="M4.2 5.8L6.8 8l-2.6 2.2M7.8 10.2h3.8" />
    </template>
    <template v-else-if="name === 'postex'">
      <path d="M8 1.8l5.2 2.4v3.8c0 3.2-2.2 5.5-5.2 6.4C5 13.5 2.8 11.2 2.8 8V4.2L8 1.8z" />
      <path d="M6.2 8l1.4 1.4 2.6-2.8" />
    </template>
    <template v-else-if="name === 'interact'">
      <path d="M4 3l8 5-8 5V3z" />
    </template>
    <template v-else-if="name === 'add'">
      <path d="M8 3v10M3 8h10" />
    </template>
    <template v-else-if="name === 'edit'">
      <path d="M11.2 2.3l2.5 2.5L6 12.5H3.5V10l7.7-7.7z" />
    </template>
    <template v-else-if="name === 'delete'">
      <path d="M3 4.5h10M6 4.5V3h4v1.5M5 4.5l.6 8.5h4.8l.6-8.5" />
    </template>
    <template v-else-if="name === 'refresh'">
      <path d="M13 7a5 5 0 1 0-1.4 3.5M13 3.5V7H9.5" />
    </template>
    <template v-else-if="name === 'copy'">
      <rect x="5" y="5" width="8.5" height="8.5" rx="1.2" />
      <path d="M3 11V3.5A1.5 1.5 0 0 1 4.5 2H11" />
    </template>
    <template v-else-if="name === 'import'">
      <path d="M8 2.5v7.5M5.2 7.2L8 10l2.8-2.8M3 12.5h10" />
    </template>
    <template v-else-if="name === 'scan'">
      <circle cx="7" cy="7" r="4.5" />
      <path d="M10.4 10.4L14 14M7 4.5v2.5h2.5" />
    </template>
    <template v-else-if="name === 'generate'">
      <path d="M4 2.2h5.5L13 5.7V13.8H4V2.2zM6.5 8.5l1.5 1.5 2.5-2.5" />
    </template>
    <template v-else-if="name === 'log'">
      <rect x="2.5" y="2.5" width="11" height="11" rx="1.4" />
      <path d="M5 6h6M5 8.5h6M5 11h4" />
    </template>
    <template v-else-if="name === 'user'">
      <circle cx="8" cy="5.5" r="2.5" />
      <path d="M3 13.5a5 5 0 0 1 10 0" />
    </template>
    <template v-else>
      <circle cx="8" cy="8" r="4" />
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
.gsl-ico {
  flex-shrink: 0;
  vertical-align: -2px;
}
</style>
