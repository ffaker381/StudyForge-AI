<script setup lang="ts">
import ReadingText from './ReadingText.vue'
import type { Result } from './api'
defineProps<{pack:Result['pack'];title:string;tab:string;report:string;version?:number}>()
</script>

<template>
  <Teleport to="body">
    <article class="sf-print">
      <header>StudyForge AI　/　{{ tab }}　/　版本 {{ version }}</header>
      <h1>{{ title }}</h1>
      <template v-if="tab==='手册'">
        <h2>目录</h2>
        <ol><li v-for="(section,i) in pack.sections" :key="i">{{ section.title }}</li><li>原文索引</li></ol>
        <section v-for="(section,i) in pack.sections" :key="i">
          <h2>第 {{ i+1 }} 章　{{ section.title }}</h2>
          <div v-for="(p,j) in section.paragraphs" :key="j" class="passage"><ReadingText :text="p.text+' 〔'+p.evidenceId+'〕'"/></div>
          <p v-if="!section.paragraphs.length">本章暂无通过审核的内容。</p>
        </section>
        <p v-if="!pack.sections.length" v-for="p in pack.points" :key="p.id">{{p.text}} 〔{{p.id}}〕</p>
      </template>
      <template v-else-if="tab==='题库'">
        <section class="question" v-for="q in pack.questions" :key="q.id">
          <h3><ReadingText :text="q.id+'　'+q.stem+' 〔'+q.evidenceId+'〕'"/></h3>
          <ol type="A"><li v-for="option in q.options" :key="option">{{option}}</li></ol>
        </section>
        <h2 class="key">参考答案与解析</h2>
        <p v-for="q in pack.questions" :key="q.id" class="answer"><b>{{q.id}}　{{ q.options[q.answer] }}</b> {{q.explanation}}</p>
      </template>
      <template v-else>
        <template v-for="(line,i) in report.split('\n')" :key="i">
          <h2 v-if="line.startsWith('#')">{{ line.replace(/^#+\s*/, '') }}</h2>
          <p v-else-if="line">{{ line.replace(/^- /,'• ').replace(/^> /,'') }}</p>
        </template>
      </template>
      <template v-if="tab!=='报告'">
        <h2>原文索引</h2>
        <p v-for="p in pack.points" :key="p.id"><b>{{p.id}}</b>　{{p.location}}<br>{{p.text}}</p>
      </template>
    </article>
  </Teleport>
</template>

<style>
.sf-print {display:none}
@media print {
  @page {size:A4;margin:18mm 17mm}
  body:has(.sf-print) {background:white;overflow:visible;height:auto;display:block}
  body:has(.sf-print)>:not(.sf-print) {display:none!important}
  .sf-print {display:block;color:#172a21;font:11pt/1.75 system-ui,sans-serif;overflow-wrap:anywhere}
  .sf-print header {color:#37584a;border-bottom:1px solid #78998b;padding-bottom:8pt}
  .sf-print h1 {font-size:21pt;margin:12pt 0}
  .sf-print h2 {font-size:15pt;margin:14pt 0 6pt;break-after:avoid}
  .sf-print h3 {font-size:12pt;white-space:pre-wrap}
  .sf-print p {color:#172a21;white-space:pre-wrap;margin:6pt 0;orphans:3;widows:3}
  .sf-print .passage{margin:9pt 0}
  .sf-print .question,.sf-print .answer {break-inside:avoid}
  .sf-print li{white-space:pre-wrap;overflow-wrap:anywhere}
  .sf-print h3{break-after:avoid}
  .sf-print p,.sf-print li,.sf-print .passage{orphans:3;widows:3}
  .sf-print .key {break-before:page}
}
</style>
