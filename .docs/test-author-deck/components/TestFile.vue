<script setup lang="ts">
const lines = [
  "def test_leaving_a_half_filled_card_asks_first(no_cards):",
  "    \"\"\"Leaving a half-filled card asks first.",
  "",
  "    Start: No cards yet",
  "    1. Tap \"Add\"",
  "    2. Tap \"More options\", then \"Add a card with no barcode\"",
  "    3. Type \"Grace\" in \"Name\"",
  "    4. Press Back",
  "    Check: it says \"Leave without saving?\"",
  "    \"\"\"",
  "    app = no_cards",
  "    app.wait(desc(\"Add\")).one().tap()",
  "    ...",
  "    app.wait(text(\"Leave without saving?\")).visible()"
]
const words = (i: number) => i > 0 && i < 10
</script>
<template>
  <pre><span v-for="(line, i) in lines" :key="i" :class="{ words: words(i), first: i === 0 }">{{ line || ' ' }}</span></pre>
</template>
<style scoped>
pre { background: var(--ink); color: #e8edf2; border-radius: 10px; padding: 20px 22px; font: 13.5px/1.6 ui-monospace, 'DejaVu Sans Mono', monospace; margin: 0; }
span { display: block; white-space: pre; }
.words { color: #a8d8b9; }
.first { color: #fff; }
</style>
