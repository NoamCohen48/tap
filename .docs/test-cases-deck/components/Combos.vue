<script setup lang="ts">
// 1,024 combinations; the 16 that change at most one field are spread out so they can be seen.
const on = (i: number) => i % 64 === 34
</script>
<template>
  <svg width="884" height="222" viewBox="0 0 884 222">
    <rect v-for="i in 1024" :key="i" :x="((i - 1) % 64) * 13.85" :y="Math.floor((i - 1) / 64) * 13.85" width="10.4" height="10.4" rx="2" :fill="on((i - 1 + Math.floor((i - 1) / 64) * 23) % 1024 % 64 + 0) ? '#ff6a3d' : '#dde3e9'" />
  </svg>
</template>
