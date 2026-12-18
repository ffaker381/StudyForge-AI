<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { CloudUpload, X, ArrowRight } from 'lucide-vue-next'
import { api, RequestError, type Project } from './api'

const emit = defineEmits<{ working:[boolean]; created:[]; started:[Project]; cancel:[] }>()
const settings = ref<Awaited<ReturnType<typeof api.settings>>>()
const picker = ref<HTMLInputElement>()
const files = ref<File[]>([])
const goal = ref('')
const options = ref({handbook:true,quiz:true,targetWords:6000,questionCount:10})
const error = ref('')
const busy = ref(false)
const status = ref('')
const project = ref<Project>()
const uploaded = ref(0)

async function configure() {
  error.value = ''
  try { settings.value = await api.settings() }
  catch { error.value = '无法读取文件限制和模型设置，请重试。' }
}
onMounted(configure)

function choose(list?: FileList|null) {
  if (!settings.value || busy.value || project.value || !list?.length) return
  const selected = Array.from(list)
  if (picker.value) picker.value.value = ''
  const invalid = selected.find(f => !f.size || f.size > 30*1024*1024 || !/\.(pdf|txt|md)$/i.test(f.name))
  if (invalid) {
    error.value = invalid.name+' 无法添加，请选择非空、30 MB 以内的 PDF、MD 或 TXT 文件。'
    return
  }
  if (files.value.length + selected.length > settings.value.limit) {
    error.value = '每次最多选择 '+settings.value.limit+' 份资料。'
    return
  }
  error.value = ''
  files.value.push(...selected)
}

async function generate() {
  if (busy.value || !files.value.length || !settings.value || !(options.value.handbook || options.value.quiz)) return
  busy.value = true
  emit('working',true)
  error.value = ''
  try {
    if (!project.value) {
      status.value = '正在准备学习包…'
      const name = files.value[0].name.replace(/\.[^.]+$/, '').trim()
      project.value = await api.create({title:name.slice(0,110) || '复习资料',
        goal:goal.value.trim() || '梳理资料中的重点知识，合并重复内容，保留原文出处。',options:options.value})
      emit('created')
    }
    const current = project.value
    for (; uploaded.value < files.value.length; uploaded.value++) {
      const index = uploaded.value
      const show = (percent:number) => {status.value = '上传 '+(index+1)+' / '+files.value.length+' · '+percent+'%'}
      show(0)
      await api.upload(current.id,files.value[index],show)
    }
    status.value = '正在启动生成…'
    await api.analyze(current.id)
    emit('started',current)
  } catch (e) {
    const file = project.value && files.value[uploaded.value]
    error.value = (file ? file.name+' 上传失败。' : '') + (e instanceof RequestError ? e.message : '连接中断，请重试。')
  } finally {
    busy.value = false
    emit('working',false)
  }
}
</script>

<template>
  <form @submit.prevent="generate">
    <template v-if="settings">
      <fieldset :disabled="busy || !!project">
        <input hidden type="file" multiple accept=".pdf,.md,.txt" ref="picker" aria-label="选择资料" @change="choose(picker?.files)" />
        <button type="button" class="drop" @click="picker?.click()" @dragover.prevent @drop.prevent="choose($event.dataTransfer?.files)">
          <CloudUpload/>选择文件或拖到这里
          <small>文本型 PDF、MD、TXT · 每份最多 30 MB · 最多 {{settings.limit}} 份</small>
        </button>
        <div v-for="(file,i) in files" :key="i" class="bar picked">
          <span>{{file.name}}</span>
          <button v-if="!project" type="button" class="icon" :aria-label="'移除 '+file.name" @click="files.splice(i,1); error=''"><X/></button>
          <small v-else>{{i < uploaded ? '已上传' : '待上传'}}</small>
        </div>
        <label>学习目标（选填）<textarea v-model="goal" rows="2" maxlength="2000" placeholder="例如，重点复习线程池参数与拒绝策略"></textarea></label>
        <div class="choice"><label><input type="checkbox" v-model="options.handbook" />复习手册</label></div>
        <div class="choice">
          <label><input type="checkbox" v-model="options.quiz" />练习题库</label>
          <span v-if="options.quiz"><input type="number" aria-label="题目数量" v-model.number="options.questionCount" min="1" max="100" required /> 题</span>
        </div>
      </fieldset>
      <small v-if="settings.remote">{{settings.loopback?'本机':'外部'}}模型 {{settings.model}} 将收到学习目标、概念和相关原文摘录。启用语义归并时还会发送待比较的原句。</small>
      <small v-else>使用本地规则处理资料，无需外部模型。相同内容的文件会自动去重。</small>
      <p v-if="!options.handbook && !options.quiz">请至少选择一种内容。</p>
    </template>
    <p v-if="error" role="alert">{{error}} <button v-if="!settings" class="link" type="button" @click="configure">重试</button></p>
    <small v-if="error && project">重试会沿用同一任务，也可以关闭后从工作台查看已上传的资料。</small>
    <p v-if="busy || (!settings && !error)" role="status">{{status || '读取设置…'}}</p>
    <div class="actions">
      <button type="button" :disabled="busy" @click="emit('cancel')">{{project?'关闭':'取消'}}</button>
      <button class="primary" :disabled="busy || !files.length || !(options.handbook || options.quiz)">{{project && error?'重试':'开始生成'}}<ArrowRight/></button>
    </div>
  </form>
</template>

<style scoped>
fieldset{min-width:0;margin:16px 0 8px}
input[hidden]{display:none}
.drop{width:100%;padding:24px 10px;flex-direction:column;gap:8px;border:1px dashed #82af94;background:#f4f9f3;color:var(--forest)}
.picked{font-size:14px;border-bottom:1px solid var(--line);padding:5px 0;gap:8px}
.picked span{overflow-wrap:anywhere}
.picked small,.icon{flex:none}
small{font-size:13px;color:var(--secondary);line-height:1.6}
</style>
