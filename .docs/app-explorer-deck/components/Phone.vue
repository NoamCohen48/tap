<script setup lang="ts">
defineProps<{ src: string; w?: number; h?: number }>()
</script>
<template>
  <span class="phone" :style="{ width: (w ?? 90) + 'px', height: (h ?? (w ?? 90) * 2.05) + 'px' }"><img :src="`/screens/${src}.jpg`" alt="" /></span>
</template>
