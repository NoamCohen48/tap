<script setup lang="ts">
const cards = [
  ['home', 20, 150], ['groups', 160, 20], ['scan', 160, 280], ['settings-top', 300, 92],
  ['form-empty', 300, 330], ['card', 440, 210],
] as const
const lines = ['M70 245 C120 245 110 115 160 115', 'M70 245 C120 245 110 375 160 375', 'M70 245 C200 245 220 187 300 187', 'M260 375 C280 375 280 425 300 425', 'M400 425 C425 425 415 305 440 305']
</script>
<template>
  <div class="cover-map">
    <svg viewBox="0 0 560 540" width="560" height="540">
      <path :d="lines[0]" class="robot" /><path :d="lines[2]" class="robot" />
      <path :d="lines[1]" class="test" /><path :d="lines[3]" class="test" /><path :d="lines[4]" class="test" />
    </svg>
    <Phone v-for="[s, x, y] in cards" :key="s" :src="s" :w="100" :h="190" :style="{ position: 'absolute', left: x + 'px', top: y + 'px' }" />
    <i style="left: 96px; top: 314px" /><i style="left: 236px; top: 444px" /><i style="left: 376px; top: 492px" />
  </div>
</template>
<style scoped>
.cover-map { position: absolute; right: 4px; top: 6px; width: 560px; height: 540px; }
svg { position: absolute; inset: 0; }
path { fill: none; stroke-width: 3; }
.robot { stroke: #7d8894; stroke-dasharray: 5 6; }
.test { stroke: #4b9bf5; }
i { position: absolute; width: 18px; height: 18px; border-radius: 50%; background: #ff6a3d; box-shadow: 0 0 0 5px #ff6a3d55; }
</style>
