<script setup lang="ts">
import {computed} from 'vue'
const props=defineProps<{text:string}>()
// Treat all model output as plain text, even inside fenced code.
const parts=computed(()=>props.text.split(/\x60{3}/).map((text,i)=>({
  code:i%2===1, text:i%2?text.replace(/^[\w.+#-]*\r?\n/,''):text
})))
</script>
<template>
  <div class="reading"><template v-for="(part,i) in parts" :key="i"><pre v-if="part.code"><code>{{part.text}}</code></pre><template v-else>{{part.text}}</template></template></div>
</template>
<style scoped>
.reading,pre{white-space:pre-wrap;overflow-wrap:anywhere;orphans:3;widows:3}
pre{background:#eff4f0;padding:14px;border-radius:9px;font: .9em/1.6 Consolas,monospace;tab-size:4}
@media print{pre{border:1px solid #c2cdc3;break-inside:auto}}
</style>
