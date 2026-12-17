<script setup lang="ts">
import {computed} from 'vue'
import type {Evidence} from './api'
const props=defineProps<{source:Evidence}>()
const start=computed(()=>props.source.content.indexOf(props.source.excerpt))
</script>
<template>
  <p class="original"><template v-if="start>=0">{{source.content.slice(0,start)}}<mark>{{source.excerpt}}</mark>{{source.content.slice(start+source.excerpt.length)}}</template><template v-else>{{source.content}}</template></p>
</template>
<style scoped>
.original{white-space:pre-wrap;color:var(--ink);margin:8px 0 0;font-size:14px}
mark{background:#ffe6a7;color:#483609;border-radius:3px}
</style>
