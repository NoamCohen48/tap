<script setup lang="ts">
import { ref } from 'vue'
type Lane = 'robot' | 'test' | 'person'
const lanes: { id: Lane; name: string; c: string }[] = [
  { id: 'test', name: 'AddCardTest', c: '#257de0' },
  { id: 'person', name: 'Person, phone in Russian', c: '#6a4ce2' },
  { id: 'robot', name: 'Crawler', c: '#7d8894' },
]
const only = ref<Lane | null>(null)
const W = 92, H = 118, T = 158
const X = [66, 186, 306, 426, 546], Y = [22, 214]
const cards = [
  { s: 'list', t: 'Card list', x: 0, y: 0.5, l: ['test', 'person', 'robot'], fold: 3, h: [[72, 91]] },
  { s: 'groups', t: 'Groups', x: 1, y: 0, l: ['robot'], fold: 1 },
  { s: 'settings-top', t: 'Settings', x: 1, y: 1, l: ['person', 'robot'], fold: 3, h: [[24, 40]], held: 1 },
  { s: 'import', t: 'Import/export', x: 2, y: 1, l: ['robot'], fold: 2, held: 2 },
  { s: 'scan', t: 'Scan barcode', x: 2, y: 0, l: ['test', 'person', 'robot'], fold: 3, h: [[60, 104]] },
  { s: 'form-options', t: 'Add card', x: 3, y: 0, l: ['test', 'robot'], fold: 7, h: [[71, 103], [40, 26]], sel: true },
  { s: 'select', t: 'Select barcode', x: 3, y: 1, l: ['robot'] },
  { s: 'card', t: 'Card view', x: 4, y: 0.5, l: ['test'], },
] as { s: string; t: string; x: number; y: number; l: Lane[]; fold?: number; h?: number[][]; held?: number; sel?: boolean }[]
const px = (c: { x: number }) => X[c.x], py = (c: { y: number }) => Y[0] + (Y[1] - Y[0]) * c.y
const by = (s: string) => cards.find(c => c.s === s)!
const arrows: [string, string, Lane, number][] = [
  ['list', 'groups', 'robot', 0], ['list', 'settings-top', 'robot', 6], ['list', 'settings-top', 'person', 0],
  ['list', 'scan', 'robot', 8], ['list', 'scan', 'test', 0], ['list', 'scan', 'person', -8],
  ['list', 'import', 'robot', 8], ['scan', 'form-options', 'test', 0], ['scan', 'form-options', 'robot', 8],
  ['scan', 'select', 'robot', 0], ['select', 'form-options', 'robot', 0], ['form-options', 'card', 'test', 0],
]
function d([a, b, , o]: [string, string, Lane, number]) {
  const p = by(a), q = by(b), x1 = px(p) + W, y1 = py(p) + 60 + o, x2 = px(q), y2 = py(q) + 60 + o
  if (p.x === q.x) return `M${px(p) + W / 2} ${py(p)} L${px(p) + W / 2} ${py(q) + T + 5}`
  if (q.x - p.x > 1) { // pass between the two rows
    const m = 199 + o, r = 14
    return `M${x1} ${y1} C${x1 + r} ${y1} ${x1 + 6} ${m} ${x1 + 34} ${m} L${x2 - 34} ${m} C${x2 - 8} ${m} ${x2 - r} ${y2} ${x2} ${y2}`
  }
  return `M${x1} ${y1} C${x1 + 20} ${y1} ${x2 - 20} ${y2} ${x2} ${y2}`
}
const colour = (l: Lane) => lanes.find(x => x.id === l)!.c
const dim = (l: Lane[]) => only.value && !l.includes(only.value)
</script>
<template>
  <div class="app">
    <div class="bar">
      <strong>Catima 2.45</strong>
      <button v-for="l in lanes" :key="l.id" :class="{ on: only === l.id }" @click="only = only === l.id ? null : l.id"><i :style="{ background: l.id === 'robot' ? 'none' : l.c, borderColor: l.c, borderStyle: l.id === 'robot' ? 'dashed' : 'solid' }" />{{ l.name }}</button>
      <span class="gap" /><span class="ctl">Taps: on</span><span class="ctl">All devices</span><span class="ctl">Compare with 2.44</span>
    </div>
    <div class="map">
      <svg width="664" height="396">
        <path d="M52 178 L64 178" stroke="#17202a" stroke-width="2" fill="none" />
        <path v-for="(a, i) in arrows" :key="i" :d="d(a)" fill="none" :stroke="colour(a[2])" :stroke-width="a[2] === 'robot' ? 1.6 : 2.6" :stroke-dasharray="a[2] === 'robot' ? '4 4' : ''" :opacity="dim([a[2]]) ? 0.08 : 1" />
      </svg>
      <span class="launch">Launch</span>
      <div v-for="c in cards" :key="c.s" class="card" :class="{ robotonly: c.l.length === 1 && c.l[0] === 'robot', sel: c.sel }" :style="{ left: px(c) + 'px', top: py(c) + 'px', opacity: dim(c.l) ? 0.2 : 1 }">
        <img :src="`/screens/${c.s}.jpg`" alt="" />
        <b v-for="(h, i) in c.h" :key="i" class="heat" :style="{ left: h[0] + 'px', top: h[1] + 'px' }" />
        <div class="t">{{ c.t }}</div>
        <div class="m"><i v-for="l in c.l" :key="l" :style="{ background: l === 'robot' ? '#fff' : colour(l), borderColor: colour(l) }" /><span v-if="c.fold">+{{ c.fold }} inside</span></div>
        <em v-if="c.held">{{ c.held }} held</em>
      </div>
    </div>
    <aside>
      <h3>Add card</h3>
      <p>3 looks, joined by you</p>
      <div class="looks"><img src="/screens/form-empty.jpg" alt="" /><img src="/screens/form-options.jpg" alt="" /><img src="/screens/form-photos.jpg" alt="" /></div>
      <p>Opens inside it</p>
      <div class="looks small"><img src="/screens/form-menu.jpg" alt="" /><img src="/screens/form-date.jpg" alt="" /><img src="/screens/exit.jpg" alt="" /><span>+4</span></div>
      <p>How to get here</p>
      <div class="way">Launch → Add → More options → Add a card with no barcode → OK</div>
      <div class="btns"><span>Merge</span><span>Separate</span><span>Rename</span></div>
    </aside>
  </div>
</template>
<style scoped>
.app { position: relative; width: 916px; height: 440px; border: 1px solid #c3ccd5; border-radius: 10px; overflow: hidden; background: #f2f5f8; font-size: 11px; line-height: 1.3; }
.bar { height: 36px; background: #fff; border-bottom: 1px solid #d9dfe6; display: flex; align-items: center; gap: 8px; padding: 0 12px; }
.bar strong { font-size: 13px; margin-right: 6px; }
.bar button { display: flex; align-items: center; gap: 6px; border: 1px solid #d9dfe6; background: #fff; border-radius: 12px; padding: 3px 10px; cursor: pointer; }
.bar button.on { border-color: #17202a; background: #eef2f6; }
.bar button i { width: 14px; height: 0; border-top: 2.5px; background: none !important; }
.gap { flex: 1; } .ctl { color: #56616e; border: 1px solid #d9dfe6; border-radius: 5px; padding: 3px 8px; }
.map { position: absolute; left: 0; top: 40px; width: 664px; height: 396px; }
svg { position: absolute; inset: 0; }
.launch { position: absolute; left: 6px; top: 167px; background: #17202a; color: #fff; border-radius: 11px; padding: 4px 7px; font-size: 10.5px; }
.card { position: absolute; width: 92px; height: 158px; background: #fff; border: 1px solid #aab4be; border-radius: 7px; overflow: hidden; }
.card.robotonly { border-style: dashed; border-color: #7d8894; } .card.robotonly img { opacity: .55; }
.card.sel { border: 2px solid #17202a; }
.card img { display: block; width: 100%; height: 118px; object-fit: cover; object-position: top; border-bottom: 1px solid #e4e9ee; }
.t { font-weight: 650; font-size: 11px; padding: 3px 6px 0; white-space: nowrap; }
.m { display: flex; align-items: center; gap: 3px; padding: 1px 6px; font-size: 9.5px; color: #56616e; white-space: nowrap; }
.m i { width: 7px; height: 7px; border-radius: 50%; border: 1.5px solid; flex: none; }
.card em { position: absolute; right: 5px; top: 97px; font-style: normal; font-size: 9.5px; color: #fff; background: #b83c14; border-radius: 8px; padding: 1px 6px; font-weight: 650; }
.heat { position: absolute; width: 22px; height: 22px; margin: -11px 0 0 -11px; border-radius: 50%; background: radial-gradient(#ff6a3d 0 25%, #ff6a3d66 45%, #ff6a3d00 70%); }
aside { position: absolute; right: 0; top: 36px; bottom: 0; width: 250px; background: #fff; border-left: 1px solid #d9dfe6; padding: 10px 14px; }
aside h3 { font-size: 16px; font-weight: 700; margin: 0; }
aside p { color: #56616e; margin: 7px 0 3px; line-height: 1.3; opacity: 1; }
.looks { display: flex; gap: 6px; align-items: center; } .looks img { width: 68px; height: 98px; object-fit: cover; object-position: top; border: 1px solid #c3ccd5; border-radius: 5px; }
.looks.small img { width: 48px; height: 68px; }
.way { line-height: 1.45; }
.btns { display: flex; gap: 6px; margin-top: 10px; } .btns span { border: 1px solid #aab4be; border-radius: 5px; padding: 4px 10px; font-weight: 600; }
</style>
