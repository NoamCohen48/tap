<script setup>
// A drawn phone screen of an invented app. Drawn at 180 x 340 and scaled to `w`.
import { computed } from 'vue'
const p = defineProps({ s: String, w: { type: Number, default: 90 }, touch: String, mark: String, edge: String, empty: Boolean })
const k = computed(() => p.w / 180)
// Where a finger lands or an outline is drawn, per control.
const at = { item: [48, 98], add: [90, 288], cart: [158, 27], code: [58, 176], apply: [147, 176], pay: [90, 300], signin: [90, 224] }
const box = { apply: [122, 160, 50, 32], pay: [12, 281, 156, 38], total: [8, 236, 164, 30], note: [8, 196, 164, 24], password: [10, 144, 160, 44] }
const pos = (b) => ({ left: b[0] + 'px', top: b[1] + 'px', width: b[2] + 'px', height: b[3] + 'px' })
</script>
<template>
  <div class="wrap" :style="{ width: w + 'px', height: 340 * k + 'px', outline: edge ? `${Math.max(2, 3 * k)}px solid ${edge}` : 'none' }">
    <div v-if="empty" class="none" :style="{ fontSize: Math.max(9, w / 9) + 'px' }"><slot>not kept</slot></div>
    <div v-else class="ph" :style="{ transform: `scale(${k})` }">
      <template v-if="['home', 'item', 'cart', 'good', 'bad', 'typed', 'paid'].includes(s)">
        <div class="bar"><b>{{ { home: 'Shop', item: 'Kettle', paid: 'Thank you' }[s] || 'Cart' }}</b><em>◫</em></div>
      </template>
      <template v-if="s === 'home'">
        <div class="grid"><div v-for="c in ['#c9d3ee', '#efd9c4', '#cfe3d3', '#e6cfe0']" :key="c"><i :style="{ background: c }" /><u /><u style="width:40%" /></div></div>
      </template>
      <template v-if="s === 'item'">
        <i class="pic" /><u class="l" style="top:206px;width:120px" /><u class="l" style="top:220px;width:80px" /><b class="price" style="top:236px">€42</b><div class="btn">Add to cart</div>
      </template>
      <template v-if="['cart', 'typed', 'good', 'bad'].includes(s)">
        <div class="line"><i /><span>Kettle</span><b>€42</b></div>
        <div class="field" :class="{ ghost: s === 'cart' }">{{ s === 'cart' ? 'Voucher' : 'WINTER' }}</div><div class="apply">Apply</div>
        <div v-if="s === 'good'" class="note" style="color:#0a746c"><span>WINTER</span><b>−€5</b></div>
        <div v-if="s === 'bad'" class="note" style="color:#a3261a"><span>Voucher expired</span></div>
        <div class="total"><span>Total</span><b>{{ s === 'good' ? '€37' : s === 'bad' ? '—' : '€42' }}</b></div>
        <div class="btn" :class="{ off: s === 'bad' }">Pay</div>
      </template>
      <template v-if="s === 'paid'"><div class="tick">✓</div><b class="big">Paid</b></template>
      <template v-if="s === 'login' || s === 'painted'">
        <div class="bar"><b>Sign in</b></div>
        <small style="top:72px">Email</small><div class="in" style="top:88px">sam@example.com</div>
        <small style="top:132px">Password</small>
        <div class="in" style="top:148px">blue-kettle-7</div>
        <div v-if="s === 'painted'" class="paint" />
        <div class="btn" style="top:206px">Sign in</div>
      </template>
      <span v-if="touch" class="touch" :style="{ left: at[touch][0] + 'px', top: at[touch][1] + 'px' }" />
      <span v-if="mark" class="mark" :style="pos(box[mark])" />
    </div>
  </div>
</template>
<style scoped>
.wrap { position: relative; overflow: hidden; border-radius: 5px; background: #fff; flex: none; box-shadow: 0 1px 3px #2b183840 }
.none { position: absolute; inset: 0; display: grid; place-items: center; text-align: center; background: #dcd9e6; color: #645670; line-height: 1.2; padding: 4px }
.ph { position: absolute; left: 0; top: 0; width: 180px; height: 340px; transform-origin: 0 0; background: #fbfbfd; color: #23233a; font: 13px/1.3 'Atkinson Hyperlegible Next Variable', sans-serif }
.ph > * { position: absolute; box-sizing: border-box }
.bar { left: 0; right: 0; top: 0; height: 48px; background: var(--app); color: #fff; padding: 15px 12px; font-size: 16px; display: flex; justify-content: space-between; line-height: 1.2 } .bar em { font-style: normal }
.grid { left: 10px; right: 10px; top: 60px; display: grid; grid-template-columns: 1fr 1fr; gap: 12px 10px } .grid i { display: block; height: 84px; border-radius: 5px }
u { display: block; height: 7px; background: #d3d3df; border-radius: 3px; margin-top: 7px; text-decoration: none } .l { left: 12px; margin: 0 }
.pic { left: 12px; right: 12px; top: 60px; height: 134px; background: #c9d3ee; border-radius: 6px } .price { left: 12px; font-size: 18px }
.btn { left: 12px; right: 12px; top: 281px; height: 38px; background: var(--app); color: #fff; border-radius: 6px; text-align: center; line-height: 38px; font-weight: 700; font-size: 15px } .btn.off { background: #dedee6; color: #9797a8 }
.line { left: 12px; right: 12px; top: 64px; display: flex; align-items: center; gap: 10px; font-size: 15px } .line i { width: 48px; height: 48px; background: #c9d3ee; border-radius: 5px } .line span { flex: 1 }
.field { left: 12px; top: 160px; width: 104px; height: 32px; border: 1.5px solid #9a9ab0; border-radius: 5px; line-height: 29px; padding: 0 8px; font-size: 14px } .ghost { color: #9797a8 }
.apply { left: 122px; top: 160px; width: 50px; height: 32px; line-height: 32px; text-align: center; color: var(--app); font-weight: 700; font-size: 14px }
.note, .total { left: 12px; right: 12px; display: flex; justify-content: space-between; font-size: 14px; font-weight: 700 } .note { top: 199px } .total { top: 240px; font-size: 16px }
.tick { left: 60px; top: 110px; width: 60px; height: 60px; border-radius: 50%; background: #0a746c; color: #fff; font-size: 34px; text-align: center; line-height: 60px } .big { left: 0; right: 0; top: 184px; text-align: center; font-size: 24px }
small { left: 12px; font-size: 12px; color: #6d6d80 } .in { left: 12px; right: 12px; height: 34px; border: 1.5px solid #9a9ab0; border-radius: 5px; line-height: 31px; padding: 0 9px; font-size: 14px }
.paint { left: 10px; top: 146px; width: 160px; height: 38px; background: #2b1838; border-radius: 3px }
.touch { width: 58px; height: 58px; margin: -29px 0 0 -29px; border-radius: 50%; border: 5px solid #ffc83d; box-shadow: 0 0 0 1.5px #2b1838, inset 0 0 0 1.5px #2b1838 }
.mark { border: 4px solid #ffc83d; border-radius: 5px; box-shadow: 0 0 0 1.5px #2b1838 }
</style>
