<script setup lang="ts">
const kinds = [
  { n: 15, c: '#b9c4cf', t: 'One card, one screen' },
  { n: 7, c: '#f2a600', t: 'Only 3 screens, split over 7 cards' },
  { n: 2, c: '#b3261e', t: 'Different dialogs mixed on one card' },
  { n: 4, c: '#fff', t: 'Not the app: launcher, file pickers, app chooser', o: true },
]
const cells = kinds.flatMap(k => Array.from({ length: k.n }, () => k))
</script>
<template>
  <div class="w">
    <div class="grid"><i v-for="(k, i) in cells" :key="i" :style="{ background: k.c, border: k.o ? '2px dashed #7d8894' : '0' }" /></div>
    <ul><li v-for="k in kinds" :key="k.t"><em :style="{ background: k.c, border: k.o ? '2px dashed #7d8894' : '0' }" /><b>{{ k.n }}</b><span>{{ k.t }}</span></li></ul>
  </div>
</template>
<style scoped>
.w { display: flex; gap: 56px; align-items: center; margin-top: 34px; }
.grid { display: grid; grid-template-columns: repeat(7, 42px); gap: 7px; }
.grid i { height: 66px; border-radius: 6px; }
ul { list-style: none; margin: 0; padding: 0; font-size: 18px; }
li { display: flex; align-items: center; gap: 12px; margin: 0 0 18px; padding: 0; }
li em { width: 20px; height: 30px; border-radius: 4px; flex: none; }
li b { font-size: 26px; width: 34px; text-align: right; }
</style>
