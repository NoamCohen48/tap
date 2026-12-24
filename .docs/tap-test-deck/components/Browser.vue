<script setup>defineProps({ url: String, lock: String })</script>
<template>
  <div class="b"><header><i /><i /><i /><span>{{ url }}</span><em v-if="lock">{{ lock }}</em></header><div class="in"><slot /></div></div>
</template>
<style scoped>
.b { position: absolute; background: #fff; border-radius: 8px; overflow: hidden; box-shadow: 0 2px 4px #2b183822, 0 12px 34px #2b183826; display: flex; flex-direction: column }
header { height: 28px; background: #d6d2e2; display: flex; align-items: center; gap: 6px; padding: 0 11px; flex: none } header i { width: 9px; height: 9px; border-radius: 50%; background: #a79db8 }
header span { font: 12px var(--mono); background: #fff; border-radius: 4px; padding: 1px 12px; margin-left: 10px; flex: 1; line-height: 17px } header em { font-style: normal; font-size: 12px; font-weight: 700 }
.in { position: relative; flex: 1; font-size: 13px; line-height: 1.35 }
</style>
