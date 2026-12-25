<script setup lang="ts">
type S = 'tested' | 'seen' | 'never' | 'ask'
const name: Record<S, string> = { tested: 'Tested', seen: 'Seen, not tested', never: 'Never seen', ask: 'You decide' }
const groups: { t: string; c: [string, string, S][] }[] = [
  { t: 'Open the form', c: [['Camera allowed', 'Map', 'tested'], ['Camera denied', 'Map', 'seen']] },
  { t: 'Fill it in', c: [['Name is empty', 'Map', 'seen'], ['Very long name', 'Checklist', 'never'], ['Expiry before start date', 'Checklist', 'ask']] },
  { t: 'Leave or save', c: [['Save a valid card', 'Map', 'tested'], ['Back when half filled', 'Map', 'seen'], ['Rotate when half filled', 'Checklist', 'ask']] },
]
const R = 41
let n = 0
const rows = groups.map((g) => { const from = n; n += g.c.length; return { ...g, from, mid: (from + (g.c.length - 1) / 2) * R + 20 } })
const H = n * R
</script>
<template>
  <div class="tree" :style="{ height: H + 'px' }">
    <svg :width="884" :height="H">
      <template v-for="g in rows" :key="g.t">
        <path :d="`M118 ${H / 2} C146 ${H / 2} 140 ${g.mid} 168 ${g.mid}`" />
        <path v-for="(c, i) in g.c" :key="c[0]" :d="`M312 ${g.mid} C342 ${g.mid} 336 ${(g.from + i) * R + 20} 366 ${(g.from + i) * R + 20}`" />
      </template>
    </svg>
    <b class="root" :style="{ top: H / 2 - 20 + 'px' }">Add card</b>
    <template v-for="g in rows" :key="g.t">
      <b class="group" :style="{ top: g.mid - 19 + 'px' }">{{ g.t }}</b>
      <div v-for="(c, i) in g.c" :key="c[0]" class="case" :style="{ top: (g.from + i) * R + 'px' }">
        <strong>{{ c[0] }}</strong><span>{{ c[1] }}</span><em :class="c[2]">{{ name[c[2]] }}</em>
      </div>
    </template>
  </div>
</template>
<style scoped>
.tree { position: relative; width: 884px; }
svg { position: absolute; inset: 0; } path { fill: none; stroke: #aab4be; stroke-width: 2; }
.root, .group { position: absolute; height: 38px; line-height: 38px; border-radius: 8px; text-align: center; font-size: 16px; }
.root { left: 0; width: 118px; background: var(--ink); color: #fff; } .group { left: 168px; width: 144px; background: var(--wash); border: 1px solid #c3ccd5; line-height: 36px; }
.case { position: absolute; left: 372px; width: 512px; height: 40px; display: grid; grid-template-columns: 1fr 96px 150px; align-items: center; border-bottom: 1px solid var(--line); font-size: 16.5px; }
.case span { color: var(--soft); font-size: 14.5px; }
em { font-style: normal; font-weight: 650; font-size: 14px; justify-self: start; padding: 3px 11px; border-radius: 12px; }
.tested { background: #e3f3ea; color: var(--good); } .seen { background: #e6f0fc; color: #1a5ca8; } .never { background: #e9edf1; color: #46525e; } .ask { background: #ffe6dc; color: var(--touch-ink); }
</style>
