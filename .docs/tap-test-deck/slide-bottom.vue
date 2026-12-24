<script setup>
import { computed } from 'vue'
import { useNav } from '@slidev/client'
const { currentPage, total } = useNav()
const n = computed(() => total.value)
</script>
<template>
  <div v-if="currentPage > 1" class="run">
    <i v-for="k in n" :key="k" :class="{ on: k <= currentPage, now: k === currentPage }" />
    <span>{{ currentPage }}</span>
  </div>
</template>
<style scoped>
.run { position: absolute; left: 44px; right: 44px; bottom: 12px; display: flex; gap: 4px; align-items: center }
.run i { flex: 1; height: 3px; background: #8f84a044 }
.run i.on { background: #8f84a0 }
.run i.now { background: #ffc83d; height: 7px }
.run span { font: 700 12px 'Atkinson Hyperlegible Next Variable', sans-serif; color: #8f84a0; margin-left: 8px; width: 16px; text-align: right }
</style>
