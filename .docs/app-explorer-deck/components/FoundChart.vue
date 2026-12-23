<script setup lang="ts">
// Sum over four kept runs. The wizard run ended after 272 actions, with all of its screens found.
const data = [[0, 0], [25, 18], [50, 21], [100, 27], [200, 32], [300, 37], [400, 37], [600, 37], [800, 37], [1000, 37], [1200, 38], [1400, 38]]
const x = (a: number) => 40 + (a / 1400) * 800
const y = (n: number) => 290 - (n / 40) * 262
const path = data.map(([a, n], i) => `${i ? 'L' : 'M'}${x(a)} ${y(n)}`).join(' ')
</script>
<template>
  <svg viewBox="0 0 884 334" width="884" height="334" role="img" aria-label="Key screens found against actions made: 27 of 38 after 100 actions, 37 after 300, 38 after 1,200">
    <rect :x="x(300)" y="28" :width="x(1400) - x(300)" height="262" fill="#fff1ec" />
    <g v-for="n in [0, 10, 20, 30, 40]" :key="n">
      <line :x1="40" :x2="840" :y1="y(n)" :y2="y(n)" stroke="#d9dfe6" />
      <text x="30" :y="y(n) + 4" text-anchor="end">{{ n }}</text>
    </g>
    <text v-for="a in [0, 300, 600, 900, 1200, 1400]" :key="a" :x="x(a)" y="310" text-anchor="middle">{{ a.toLocaleString('en') }}</text>
    <text x="440" y="331" text-anchor="middle">Actions made by the explorer</text>
    <path :d="path" fill="none" stroke="#257de0" stroke-width="3" stroke-linejoin="round" />
    <circle v-for="[a, n] in [[300, 37], [1400, 38]]" :key="a" :cx="x(a)" :cy="y(n)" r="6" fill="#257de0" stroke="#fff" stroke-width="2" />
    <text :x="x(300) + 14" :y="y(37) + 28" class="big">37 of 38 screens</text>
    <text :x="x(300) + 14" :y="y(37) + 48" class="mid">after 300 actions, about 20 minutes</text>
    <text :x="x(1400) - 12" :y="y(38) + 118" class="big" text-anchor="end">1,100 more actions, 1 more screen</text>
    <text :x="x(1400) - 12" :y="y(38) + 138" class="mid" text-anchor="end">mostly spent learning rules for generated code</text>
  </svg>
</template>
<style scoped>
text { font-size: 12.5px; fill: #56616e; }
.big { font-size: 19px; font-weight: 700; fill: #17202a; }
.mid { font-size: 14px; }
</style>
