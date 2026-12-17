<script setup lang="ts">
import SourceQuote from './SourceQuote.vue'
import ReadingText from './ReadingText.vue'
import TaskTimeline from './TaskTimeline.vue'
import PrintView from './PrintView.vue'
import PlanEditor from './PlanEditor.vue'
import type {Plan} from './api'
import { nextTick, computed, onMounted, onUnmounted, ref } from 'vue'
import { Check, CloudUpload, Download, FileText, ArrowRight, BookOpen, X } from 'lucide-vue-next'
import { api, RequestError, type Project, type Evidence, type Outline, type Progress, type Result, type Matches } from './api'

const props = defineProps<{ project: Project;owner:string }>()
const emit = defineEmits<{working:[busy:boolean]}>()
const id = props.project.id
const storageKey='sf:plan:'+props.owner+':'+id
const expired=ref(false)
const draftMode=computed(()=>state.value?.status==='DRAFT'&&!active.value)
const uploaded=ref<{name:string;percent:number;info:string;error:boolean}[]>([])
const notices=computed(()=>uploaded.value.filter(item=>item.info!=='完成'))
function clearDraft(){try{sessionStorage.removeItem(storageKey);sessionStorage.removeItem('sf:editing:'+props.owner)}catch{ /* optional */ }}
let closed=false
const state = ref<Outline>()
const result = ref<Result>()
const input = ref<HTMLInputElement>()
const message = ref('')
const pending = ref('')
const target=ref('')
const targets=computed(() => state.value?.plan?.chapters.flatMap((chapter,index)=>{
  const jobs=[]
  if (chapter.words) jobs.push({key:'CHAPTER:'+(index+1),label:chapter.title+' · 手册'})
  for (let i=0;i<chapter.questions;i+=5) jobs.push({
    key:'QUIZ:'+(index+1)+':'+(1+i/5), label:chapter.title+' · 题批 '+(1+i/5)+'（第 '+(i+1)+'–'+Math.min(i+5,chapter.questions)+' 题）'
  })
  return jobs
}) ?? [])
function regenerate(){
  const job=target.value
  const version=progress.value?.version
  if (!job || !version) return
  submit(async()=>{
    chapterIndex.value=0
    const next=await api.regenerate(id,version,job)
    result.value=undefined
    selected.value=''
    target.value=''
    return next
  })
}
const tab = ref(props.project.options.handbook ? '手册' : '题库')
const source = ref<Evidence>()
const preview = ref<HTMLElement>()
const selected = ref('')
const chapterIndex=ref(0)
const sections=computed(()=>result.value?.pack.sections??[])
function jump(index:number){
  chapterIndex.value=index
  const node=preview.value?.querySelector<HTMLElement>('[data-section="'+index+'"]')
  if(node && preview.value){
    preview.value.scrollTop+=node.getBoundingClientRect().top-preview.value.getBoundingClientRect().top-12
    node.focus({preventScroll:true})
  }
}
const types: Record<string,string> = { SHORT:'简答', SINGLE:'单选', BOOLEAN:'判断' }

async function run(label: string, work: () => Promise<void>) {
  if (pending.value) return
  pending.value = label
  message.value = ''
  emit('working',true)
  try {
    await work()
  } catch (error) {
    if(error instanceof RequestError && error.status===409) expired.value=true
    message.value = error instanceof RequestError ? error.message : '服务连接中断，请刷新重试'
    await nextTick()
    document.querySelector('dialog[open] [role=alert]')?.scrollIntoView({block:'nearest'})
  } finally {
    emit('working',false)
    pending.value = ''
  }
}
const progress = ref<Progress>()
const stages:Record<string,string> = { ANALYZING:'解析原文', GENERATING:'生成学习包', VALIDATING:'审核证据与答案', EXPORTING:'打包导出' }
const active = computed(() => !!stages[progress.value?.status ?? ''])
const lastTask = computed(() => {
  const p=progress.value
  const units=p?.tasks.filter(t=>t.version===p.version && t.type===p.stage)
  return units?.find(t=>t.status===p?.status)??units?.find(t=>t.status==='RETRY_WAIT')??units?.at(-1)
})
const guidance=computed(()=>{
  const code=lastTask.value?.errorCode??''
  if(code==='DEADLINE_EXCEEDED')return '排队和自动重试计入总时限。手动重试会重新计时，已消耗的调用预算不会重置。'
  if(code==='BUDGET_EXCEEDED')return '调用或 Token 预算已用完。已完成的步骤会保留，提高服务端预算后可继续。'
  if(code==='NO_DELIVERABLE')return '没有足够的可用内容。请查看审核报告并补充资料后新建项目。'
  if(code==='MODEL_INVALID_PLAN')return '模型未能正确分配知识点，已尝试修正一次。可重试规划，无需重新上传资料。'
  if(code==='DATA_CONFLICT')return '项目数据发生冲突，请刷新后确认当前进度。'
  if(code==='MODEL_CIRCUIT_OPEN')return '模型连续不可用，已暂停发送请求。服务恢复后可继续重试，已保存的审核进度会复用。'
  if(['MODEL_INVALID_JSON','MODEL_INVALID_SCHEMA','MODEL_TRUNCATED'].includes(code))return '本次模型输出无法解析，未作为已通过内容交付。请确认模型支持结构化输出。'
  if(code==='MODEL_HTTP_413')return '单批内容超过模型上下文。请检查模型配置或减少资料量。'
  if(/^(HTTP_|CALL_FAILED|TIMEOUT|MODEL_)/.test(code))return '请检查模型服务、鉴权与网络，恢复后重试。'
  return ''
})
function printPreview(){ window.print() }
const conceptNames=computed(()=>new Map(state.value?.claims.map(c=>[c.conceptId,c.concept])))
const query = ref('')
const matches = ref<Matches>()
const relations: Record<string,string> = {EQUIVALENT:'同义归并', SUPPLEMENT:'补充', DIFFERENT_SCOPE:'其他版本',CONFLICT:'冲突', UNRELATED:'独立陈述'}
const reasons: Record<string,string> = {OUT_OF_SCOPE:'超出目标版本', DISPUTED:'待核实', DEPENDENT:'依赖争议结论'}
const excluded = computed(()=>state.value?.claims.filter(c=>c.review!=='ACCEPTED').length ?? 0)
function search(concept?:number) {
  if (!query.value.trim()) return
  run('正在检索…',async()=>{ matches.value=await api.search(id,query.value,concept) })
}
const stopped = computed(() => ['FAILED','CANCELED'].includes(progress.value?.status ?? ''))
const reconnecting = ref(false)
let stream:EventSource | undefined
let reconnect:number | undefined

function disconnect() {
  stream?.close()
  stream = undefined
  window.clearTimeout(reconnect)
  reconnecting.value = false
}

async function load() {
  disconnect()
  const outline = await api.outline(id)
  expired.value=false
  if(outline.status!=='WAIT_CONFIRM') clearDraft()
  if(!outline.exportId)result.value=undefined
  if (!outline.source) {
    progress.value = undefined
    state.value = outline
    return
  }
  const snapshot = await api.status(id)
  state.value = outline
  await track(snapshot)
}

async function track(snapshot:Progress) {
  if(closed)return
  disconnect()
  progress.value = snapshot
  if (!active.value) {
    if (state.value?.status !== snapshot.status || (state.value?.quality && state.value.quality.version!==snapshot.version)) state.value = await api.outline(id)
    if (state.value?.exportId) result.value = await api.result(id)
    if(snapshot.version && state.value?.status!=='DRAFT') document.querySelector('dialog[open]')?.scrollTo(0,0)
    return
  }
  const events = new EventSource('/api/v1/projects/'+id+'/events')
  stream = events
  events.addEventListener('progress', event => {
    if (events !== stream) return
    progress.value = JSON.parse(event.data)
    if (!active.value) {
      disconnect()
      refreshAfterEvent()
    }
  })
  events.onerror = () => {
    if (events !== stream) return
    events.close()
    reconnecting.value = true
    reconnect = window.setTimeout(() => resume(events), 1500)
  }
}

function refreshAfterEvent(){
  if(closed || stream)return
  if(pending.value)reconnect=window.setTimeout(refreshAfterEvent,150)
  else run('正在更新…',load)
}
async function resume(previous:EventSource) {
  if (stream !== previous) return
  try {
    const snapshot = await api.status(id)
    if(stream!==previous)return
    if(pending.value) reconnect=window.setTimeout(()=>resume(previous),600)
    else run('正在更新…',()=>track(snapshot))
  } catch (error) {
    if (stream !== previous) return
    if (error instanceof RequestError && error.status < 500) {
      disconnect()
      message.value = error.message
      return
    }
    reconnect = window.setTimeout(() => resume(previous), 3000)
  }
}
onUnmounted(()=>{closed=true;disconnect()})

function upload(files?: FileList | null) {
  if (!files?.length) return
  const items = Array.from(files)
  if (input.value) input.value.value = ''
  if(pending.value || !draftMode.value)return
  uploaded.value=items.map(file=>({name:file.name,percent:0,info:'等待上传',error:false}))
  run('正在上传…', async () => {
    for(const [i,file] of items.entries()){
      const row=uploaded.value[i]
      if(!file.size || file.size>30*1024*1024 || !/\.(txt|pdf|md)$/i.test(file.name)){
        row.info=!file.size?'文件为空':file.size>30*1024*1024?'超过 30 MB':'格式不支持'
        row.error=true
        continue
      }
      const before=state.value!.documents.length
      row.info='正在上传'
      try{
        state.value=await api.upload(id,file,n=>{row.percent=n})
        row.percent=100
        row.info=before===state.value.documents.length?'相同内容已自动去重':'完成'
      }catch(e){
        row.error=true
        row.info=e instanceof RequestError?e.message:'上传中断，请重试'
      }
    }
  })
}

function detach(doc:number) {
  run('正在移除…', async () => {
    await api.detach(id,doc)
    await load()
  })
}

function submit(action: () => Promise<Progress>) {
  run('正在提交…', async () => {
    disconnect()
    try {
      await track(await action())
    } catch (error) {
      await load()
      throw error
    }
  })
}

const saved=ref(false)
function savePlan(draft:Plan, confirm:boolean) {
  run('正在保存大纲…', async()=>{
    const updated=await api.edit(id,draft)
    clearDraft()
    state.value!.plan=updated
    saved.value=true
    if(confirm) await track(await api.confirm(id,updated.revision))
    document.querySelector('dialog[open]')?.scrollTo(0,0)
  })
}

function retry() {
  const task = lastTask.value
  if (task) submit(() => api.retry(id,task.id))
}

function cite(key:string, row:string) {
  if (selected.value === row) { selected.value = ''; return }
  run('正在核对原文…', async () => {
    source.value = await api.evidence(id,key)
    selected.value = row
    await nextTick()
    const panel=preview.value?.querySelector('aside')
    ;(panel?.querySelector('mark')??panel)?.scrollIntoView({block:'nearest'})
  })
}

function changeTab(name:string) {
  chapterIndex.value=0
  tab.value = name
  selected.value = ''
  preview.value?.scrollTo(0,0)
}

onMounted(() => run('正在打开…', load))
</script>

<template>
  <section class="materials">
    <div class="steps" aria-label="项目阶段">
      <span v-for="(step,i) in ['上传资料','确认大纲','生成详情','成品预览']" :key="step"
        :class="{active: i <= (!active && state?.exportId ? 3 : progress?.version ? 2 : state?.chunks ? 1 : 0)}">
        <b>{{ i+1 }}</b>{{ step }}
      </span>
    </div>
    <p v-if="message" role="alert">{{expired?'当前版本已过期。刷新后可查看最新内容。':''}}{{ message }} <button class="link" @click="run('刷新中…',load)">刷新</button></p>
    <p v-if="pending" role="status">{{ pending }}</p>
    <template v-if="state">
      <template v-if="state.status==='DRAFT' && !active && state.documents.length<state.limit">
        <input v-if="!pending" ref="input" type="file" multiple hidden accept=".pdf,.txt,.md" aria-label="上传资料"
          @change="upload(input?.files)" />
        <button class="dropzone" :disabled="!!pending" @click="input?.click()"
          @dragover.prevent @drop.prevent="upload($event.dataTransfer?.files)">
          <CloudUpload :size="32" />选择文件或拖到这里
          <small>文本型 PDF、MD、TXT · 单份不超过 30 MB · 可多选 {{ state.documents.length }}/{{ state.limit }}</small>
        </button>
      </template>
      <div v-if="notices.length && draftMode" class="queue" aria-live="polite">
        <div v-for="(item,i) in notices" :key="i" :class="{failed:item.error}">
          <span>{{item.name}}</span><b>{{item.info}} {{item.info==='正在上传'?item.percent+'%':''}}</b>
          <progress v-if="!item.error && item.percent<100" :aria-label="item.name" :value="item.percent" max="100"/>
        </div>
        <button class="link" v-if="!pending" @click="uploaded=[]">清除提示</button>
      </div>
      <template v-if="state.source">
        <div class="tools" :class="{compact:state.status==='WAIT_CONFIRM'&&!active}">
        <section v-if="state.quality && !active" class="review">
          <div class="bar"><strong>质量审核</strong><small>版本 {{ state.quality.version }}</small></div>
          <div class="metrics">
            <span v-if="state.quality.handbook.total">手册覆盖 <b>{{state.quality.handbook.covered}} / {{state.quality.handbook.total}}</b></span>
            <span v-if="state.quality.quiz.total">题库覆盖 <b>{{state.quality.quiz.covered}} / {{state.quality.quiz.total}}</b></span>
            <span>修复通过 <b>{{state.quality.repaired}} 项</b></span>
            <span>排除 <b>{{state.quality.excluded}} 项</b></span>
          </div>
          <small v-if="state.quality.missingQuestions||state.quality.missingChapters" class="warning">缺少 {{[state.quality.missingQuestions?state.quality.missingQuestions+' 道题':'',state.quality.missingChapters?state.quality.missingChapters+' 章':''].filter(Boolean).join('、')}}。未通过的内容已排除。</small>
          <small v-if="state.quality.conflicts" class="warning">有 {{ state.quality.conflicts }} 组未决冲突，详情见知识归并。</small>
          <details v-if="!state.exportId"><summary>查看审核报告</summary><p class="quote">{{state.quality.markdown}}</p></details>
        </section>
        <details class="documents" :open="draftMode||stopped||progress?.stage==='PARSE'">
          <summary>项目资料 · {{state.documents.length}} 份</summary>
        <div v-for="doc in state.documents" :key="doc.id" class="file">
          <FileText/><div>{{ doc.name }}
            <small>{{ Math.ceil(doc.size/1024) }} KB
              {{ doc.state==='READY' ? '· 已解析' : '· 已上传' }}
              {{ progress?.tasks.some(t=>t.type==='PARSE' && t.target===String(doc.id) && t.status==='FAILED') ? '· 解析失败' : '' }}</small>
          </div>
          <button v-if="!active && (state.status === 'DRAFT' || (stopped && ['PARSE','MERGE'].includes(progress?.stage ?? '')))" aria-label="移除资料" class="icon" :disabled="!!pending" @click="detach(doc.id)"><X/></button>
          <Check v-else-if="doc.state==='READY'"/>
        </div>
        </details>
        <small class="disclosure" v-if="state.remote && !state.exportId">{{state.loopback ? "本机模型" : "外部模型"}} · {{state.model}} · {{state.promptVersion}}。分析、生成和审核会向该模型发送目标、概念和选中摘录。启用语义归并后，分析时还会发送待判定的原句对。</small>
        <details v-if="state.plan && progress && progress.version>=1" class="usage">
          <summary>已确认大纲 · 版本 {{progress.version}} · {{state.plan.chapters.length}} 章</summary>
          <small>合计 {{state.plan.chapters.reduce((n,c)=>n+c.words,0)}} 字 · {{state.plan.chapters.reduce((n,c)=>n+c.questions,0)}} 题</small>
          <small v-for="(chapter,i) in state.plan.chapters" :key="i">{{i+1}}. {{chapter.title}} · {{chapter.words}} 字 · {{chapter.questions}} 题　{{chapter.focus}}</small>
        </details>
        <details v-if="state.usage.calls" class="usage">

          <summary>{{state.remote?'模型用量':'本地模拟用量'}} · {{state.usage.calls}} / {{state.usage.maxCalls}} 次</summary>
          <small>{{state.usage.tokens.toLocaleString()}} / {{state.usage.maxTokens.toLocaleString()}} Token · {{active?'启动时用量，完成后更新':'累计用量'}}</small>
          <small v-for="(event,i) in state.usage.events" :key="i">{{event.model}} · {{event.role}} · {{event.target}} · {{event.millis}} ms · {{event.code}}</small>
        </details>
        <TaskTimeline v-if="progress && !active" :snapshot="progress" :outline="state" :targets="targets" :active="false"/>
          <details v-if="targets.length && result && state.exportId && !active" class="regenerate">
            <summary>局部重生成</summary>
            <p>仅重新生成选中的部分，再检查全包并创建新版本。操作会使用项目预算，当前下载链接将失效。</p>
            <select aria-label="重生成范围" v-model="target">
              <option disabled value="">选择章节或题目批次</option>
              <option v-for="job in targets" :key="job.key" :value="job.key">{{job.label}}</option>
            </select>
            <small v-if="target">将更新「{{targets.find(j=>j.key===target)?.label}}」，复用其余 {{targets.length-1}} 项。建议先下载版本 {{progress?.version}}。</small>
            <button class="primary" :disabled="!target || !!pending" @click="regenerate">确认重生成</button>
          </details>
        </div>
        <div v-if="active && progress" class="outline" role="status">
          <div class="bar">
            <strong>{{ progress.stage==='MERGE' ? '归并知识点' : progress.stage==='PLAN' ? '规划大纲' : stages[progress.status] }}</strong>
            <span>已完成 {{ progress.completed }} / {{ progress.total }} 步</span>
          </div>
          <progress :value="progress.completed" :max="progress.total" aria-label="任务进度"/>
          <small v-if="reconnecting">连接中断，正在恢复进度…</small>
          <small v-else-if="lastTask?.status==='RETRY_WAIT'">{{ lastTask.errorMessage }} · 第 {{ lastTask.retryCount }} 次自动重试待执行</small>
          <small v-else-if="lastTask?.dispatchStatus==='DISPATCH_ERROR'">调度服务暂时不可用，将自动重试。</small>
          <small v-else-if="['BACKPRESSURE','RATE_LIMITED'].includes(lastTask?.dispatchStatus ?? '')">任务正在排队，稍后自动执行。</small>
          <small v-else>可以关闭此窗口，任务会在后台继续。</small>
          <TaskTimeline :snapshot="progress" :outline="state" :targets="targets" active/>
          <button :disabled="!!pending" @click="submit(() => api.cancel(id))">取消任务</button>
        </div>
        <div v-else-if="stopped && lastTask" class="outline">
          <strong>{{ progress?.status==='FAILED' ? '任务失败' : '任务已取消' }}</strong>
          <p v-if="lastTask.status==='FAILED'" role="alert">{{ lastTask.errorMessage }}</p>
          <small v-if="guidance">{{guidance}}</small>
          <small v-if="progress?.stage==='PARSE'">也可以移除文件，换一份资料重新解析。</small>
          <button v-if="lastTask.errorCode!=='NO_DELIVERABLE'" class="primary" :disabled="!!pending" @click="retry">{{ lastTask.status==='FAILED' ? '重试此步骤' : '继续任务' }}</button>
        </div>
        <div v-else-if="state.status === 'DRAFT'" class="bar summary">
          <p>共 {{ state.documents.length }} 份资料，解析成功后锁定。</p>
          <button class="primary" :disabled="!!pending" @click="submit(() => api.analyze(id))">解析资料 <ArrowRight/></button>
        </div>
        <template v-else-if="state.status==='WAIT_CONFIRM' && state.plan">
          <small v-if="saved" role="status">大纲已保存 · 修订 {{state.plan.revision}}</small>
          <PlanEditor :resume-key="'sf:editing:'+owner" :project-id="id" :storage-key="storageKey" :usage="state.usage" :remote="state.remote" @input="saved=false" :key="state.plan.revision" :initial="state.plan" :options="project.options"
            :pending="!!pending || expired" :claims="state.claims" @save="savePlan"/>
        </template>
        <div v-else-if="state.status === 'WAIT_CONFIRM'" class="outline">
          <strong>01　{{ state.chapter }}</strong>
          <p>本次生成一章。仅使用范围内的陈述，冲突及排除原因列入报告。</p>
          <button class="primary" :disabled="!!pending" @click="submit(() => api.confirm(id))">确认并生成学习包 <ArrowRight/></button>
        </div>
        <template v-if="result && state.exportId && !active">
          <div class="bar summary delivery">
            <strong v-if="result.pack.requested">已生成 {{ result.pack.questions.length }} / {{ result.pack.requested }} 题</strong>
            <strong v-else>手册已生成</strong>
            <button class="link" @click="printPreview">打印{{tab}}</button>
            <a :href="'/api/v1/projects/'+id+'/exports/'+state.exportId" download><Download/>下载 ZIP</a>
          </div>
          <p v-if="state.status==='PARTIAL_SUCCESS'" class="partial-note">部分内容未通过审核或缺少证据，已保留通过项。详见报告。</p>
          <nav>
            <button v-for="name in [result.pack.handbook && '手册',result.pack.requested > 0 && '题库','报告'].filter(Boolean)"
              :key="String(name)" :aria-pressed="tab===name" @click="changeTab(String(name))">{{ name }}</button>
          </nav>
          <PrintView :pack="result.pack" :title="project.title" :tab="tab" :report="result.report" :version="progress?.version"/>
          <div v-if="tab==='手册' && sections.length>1" class="chapter-links" aria-label="章节导航">
            <button v-for="(section,i) in sections" :key="i" :aria-current="chapterIndex===i" @click="jump(i)">{{i+1}}. {{section.title}}</button>
          </div>
          <section ref="preview" class="preview" tabindex="0" :aria-label="tab+'预览'">
            <p v-if="tab==='报告'" class="quote">{{ result.report }}</p>
            <template v-else-if="tab==='手册'">
              <template v-if="result.pack.sections.length">
                <section v-for="(section,i) in result.pack.sections" :key="i">
                  <h4 :data-section="i" tabindex="-1">第 {{i+1}} 章　{{section.title}}</h4>
                  <small v-if="!section.paragraphs.length" class="warning">本章没有通过审核的内容。</small>
                  <div class="entry" v-for="(p,j) in section.paragraphs" :key="j">
                    <ReadingText :text="p.text"/>
                    <button class="cite" @click="cite(p.evidenceId,p.evidenceId)"><BookOpen/>{{p.evidenceId}} · 查看原文</button>
                    <aside v-if="source && selected===p.evidenceId">
                      <b>{{source.filename}} · {{source.location}}</b>
                      <SourceQuote :source="source"/>
                    </aside>
                  </div>
                </section>
              </template>
              <template v-else>
              <h4>第一章　{{ result.pack.chapter }}</h4>
              <div v-for="point in result.pack.points" :key="point.id" class="entry">
                {{ point.text }}
                <button class="cite" @click="cite(point.id,point.id)"><BookOpen/>{{ point.id }} · {{ point.location }}</button>
                <aside v-if="source && selected===point.id">
                  <b>{{ source.filename }} · {{ source.location }}</b>
                  <SourceQuote :source="source"/>
                </aside>
              </div>
              </template>
            </template>
            <template v-else>
              <p v-if="!result.pack.questions.length">没有可练习的题目。请查看报告。</p>
              <div class="entry" v-for="q in result.pack.questions" :key="q.id">
                <small>{{ q.id }} · {{ types[q.type] }} · {{ conceptNames.get(result.pack.points.find(p=>p.id===q.evidenceId)?.conceptId ?? -1) }}</small>
                <ReadingText :text="q.stem"/>
                <ol v-if="q.options.length" type="A"><li v-for="option in q.options" :key="option">{{option}}</li></ol>
                <details><summary>查看答案</summary>
                  {{ q.options[q.answer] || '' }} {{ q.explanation }}
                </details>
                <button class="cite" @click="cite(q.evidenceId,q.id)"><BookOpen/>查看原文 {{ q.evidenceId }}</button>
                <aside v-if="source && selected===q.id">
                  <b>{{ source.filename }} · {{ source.location }}</b>
                  <SourceQuote :source="source"/>
                </aside>
              </div>
            </template>
          </section>
          <small>解压后可直接打开 {{ result.pack.requested ? 'quiz.html 离线练习' : 'handbook.md 阅读' }}。</small>
        </template>
        <details v-if="state.claims.length && !active" class="knowledge" :open="state.status==='WAIT_CONFIRM'">
          <summary>知识归并 · {{ state.chunks }} 个片段 · {{ state.claims.length }} 条陈述 · {{ excluded }} 条排除</summary>
          <form class="finder" @submit.prevent="search()">
            <input v-model="query" aria-label="检索原文" placeholder="输入问题或关键术语" maxlength="300"/>
            <button :disabled="!!pending || !query.trim()">检索原文</button>
          </form>
          <div v-if="matches" class="hits">
            <small>{{ matches.degraded ? '向量索引暂不可用或正在同步，使用原文与关键词检索' : '关键词 + 向量混合检索' }} · {{ matches.hits.length }} 条</small>
            <div v-for="hit in matches.hits" :key="hit.chunkId">
              <b>{{ hit.bound ? '绑定证据 · ' : '' }}{{hit.filename}} · {{hit.location}}</b>
              <p>{{ hit.text }}</p>
            </div>
            <button @click="matches=undefined">返回陈述</button>
          </div>
          <div v-else class="claims">
            <article v-for="c in state.claims" :key="c.id" :class="{excluded:c.review!=='ACCEPTED'}">
              <button class="cite" @click="query=c.concept; search(c.conceptId)">{{c.concept}}</button>
              <b> {{c.scope}} {{relations[c.relation]}} {{reasons[c.review]}}</b>
              <p>{{c.statement}}</p>
              <small v-for="(e,i) in c.sources" :key="i">{{e.filename}} · {{e.location}}　{{e.excerpt}}</small>
            </article>
          </div>
        </details>
      </template>
    </template>
  </section>
</template>

<style scoped>
.tools{display:contents}
.materials{margin-top:12px;padding:0;overflow-wrap:anywhere}
.materials small{font-size:12px;display:block;color:var(--secondary);font-weight:400}
.steps,.steps span,.file,.summary,a,nav{display:flex;align-items:center;gap:10px}
.steps{margin-bottom:18px;gap:6px}
.steps span{color:#707b76;font-size:13px;gap:5px;white-space:nowrap}
.steps span:not(:last-child){flex:1}
.steps span:not(:last-child):after{content:"";height:1px;flex:1;background:var(--line)}
.steps b{border-radius:50%;width:22px;line-height:22px;text-align:center;background:#edf1ed}
.steps .active{color:var(--forest);font-weight:bold}
.active b,a{color:white;background:var(--forest)}
input[hidden]{display:none}
.dropzone{display:flex;flex-direction:column;width:100%;padding:30px 10px;color:#1a5740;border:1px dashed #86aa8d;background:#f1f7ed}
.dropzone:hover{background:#e5f3dc}
.dropzone svg{width:32px;height:32px}
.review{margin-top:14px;padding:14px;border-radius:12px;background:#eff6ec;font-size:14px}
.metrics{display:grid;grid-template-columns:repeat(auto-fit,minmax(110px,1fr));gap:10px;margin:12px 0;font-size:12px;color:var(--secondary)}
.metrics b{display:block;font-size:16px;color:var(--forest);margin-top:3px}
.regenerate{padding:14px 0;border-bottom:1px solid var(--line);font-size:14px}
.regenerate select{font:inherit;padding:10px;max-width:100%;border:1px solid var(--line);border-radius:9px;margin:6px 10px 6px 0;background:white}
.regenerate p{margin:10px 0;line-height:1.6}
.usage{margin:14px 0;font-size:13px}
.preview section+section{margin-top:20px;border-top:1px solid var(--line);padding-top:12px}
.knowledge{margin-top:16px;border:1px solid var(--line);border-radius:12px;padding:13px;font-size:14px}
.knowledge summary{font-weight:bold}
.claims,.hits{max-height:31vh;overflow:auto}
.knowledge article,.hits div{padding-block:10px;border-bottom:1px solid var(--line)}
.knowledge p{margin:6px 0;line-height:1.6}
.excluded b{color:#a44b21}
.finder{display:flex;gap:6px;margin:12px 0}
.finder input{min-width:0;flex:1}
.file{margin-top:6px;padding:12px 16px;background:#f4f6f3;border-radius:12px;font-size:14px}
.file div{flex:1}
.outline{display:grid;gap:12px;padding-top:18px}
progress{width:100%;height:9px;accent-color:var(--forest)}
.outline button{justify-self:start}
.summary{margin-top:15px;flex-wrap:wrap}
.summary p{font-size:13px}
a{border-radius:10px;padding:11px 15px;text-decoration:none;font-size:14px;font-weight:bold}
nav{margin-top:16px}
nav button[aria-pressed=true],.cite{background:#e6f2df;color:var(--forest)}
.preview{margin:10px 0;max-height:52vh;overflow:auto;border:1px solid var(--line);border-radius:12px;padding:16px;line-height:1.75;font-size:14px}
h4{margin:0 0 10px;font-size:17px}
.entry+.entry{margin-top:12px;border-top:1px solid var(--line);padding-top:12px}
aside{background:#f4f6f3;margin-top:12px;padding:12px;border-radius:10px}
.cite{font-size:12px;white-space:normal;text-align:left;max-width:100%;padding:5px 8px;font-weight:500}
.cite svg{width:14px;height:14px}
.quote{white-space:pre-wrap}
summary{cursor:pointer;color:#156849}
[role=status],[role=alert]{margin:8px 0}
@media(max-width:480px){.steps span{font-size:11px;gap:3px}.steps b{width:17px;line-height:17px}.steps{gap:3px}.summary{font-size:14px}}

.steps{background:var(--muted);padding:14px 20px;border-radius:12px}
.steps span{gap:10px}
.steps span:not(:last-child):after{margin-right:8px}
.steps b{width:26px;line-height:26px;background:#e6ebe6}
.steps .active b{background:var(--forest)}
.queue{font-size:13px;background:#f6f8f4;padding:10px;border-radius:10px;margin:10px 0}
.queue>div{display:grid;grid-template-columns:minmax(0,1fr) auto;align-items:center;gap:6px;padding:6px}
.queue b{font-weight:500;max-width:200px}
.queue progress{grid-column:1/-1}
.queue .failed,.materials .warning{color:var(--warn)}
.documents,.usage,.knowledge,.regenerate{font-size:13px;margin:8px 0;padding:6px 2px;border:none}
.documents[open],.knowledge[open],.regenerate[open],.usage[open]{padding:12px 14px;border:1px solid var(--line);border-radius:12px}
summary{font-weight:500;line-height:1.6;color:var(--forest)}
.disclosure{margin-top:10px}
.compact{display:flex;align-items:center;gap:6px 22px;flex-wrap:wrap}
.compact details{margin:0;padding:4px 0}
.compact details:not([open]){border:0}
.compact details[open]{flex-basis:100%;padding:12px}
.compact .disclosure{flex-basis:100%;order:1;margin:6px 0}
@media(max-width:600px){.compact{gap:6px 14px}.compact .timeline{flex-basis:100%}}
.outline{padding:20px;border-radius:var(--radius);background:var(--muted);margin-top:14px}
.outline .bar{gap:5px;flex-wrap:wrap}
.outline .timeline{margin:0;background:white}
.outline button{border:1px solid var(--line)}
.dropzone{padding-block:52px;border-radius:var(--radius);gap:14px;background:var(--muted);font-size:17px}
.dropzone svg{width:40px;height:40px}
.review{padding:18px;background:var(--tint)}
.metrics{grid-template-columns:repeat(4,1fr);margin:14px 0 0;font-size:13px}
.metrics b{font-size:19px}
.review .warning{margin-top:10px;font-size:13px}
.delivery strong{font-size:18px;flex:1}
.delivery a{flex:none}
nav{gap:4px;border-bottom:1px solid var(--line)}
nav button{font-size:15px;color:var(--secondary);border-radius:0;padding:12px 20px}
nav button[aria-pressed=true]{background:white;border-bottom:3px solid var(--forest)}
.chapter-links{display:flex;flex-wrap:wrap;gap:8px;margin:14px 0}
.chapter-links button{font-size:13px;text-align:left;max-width:100%;border:1px solid var(--line);font-weight:500}
.chapter-links button[aria-current=true]{background:var(--tint);border-color:#75a58a}
.preview{padding:22px;font-size:15px;line-height:1.85;scroll-padding:12px}
.preview ol{margin:12px 0;padding-left:26px}
.preview li{white-space:pre-wrap}
.preview details,.preview .cite{margin-top:8px}
.preview aside{font-size:13px;padding:16px}
.preview h4{font-size:19px}
.preview .entry+.entry{margin-top:18px;padding-top:18px}
.preview .entry small{margin-bottom:8px}
.usage small{margin-top:6px}
.regenerate button{margin-top:8px}
@media(min-width:760px){
 .materials:has(.delivery){display:grid;grid-template-columns:minmax(0,1fr) 262px;column-gap:22px;align-items:start}
 .materials:has(.delivery)>*{grid-column:1;min-width:0}
 .materials:has(.delivery)>.steps,.materials:has(.delivery)>[role=alert]{grid-column:1/-1}
 .materials:has(.delivery)>.steps{grid-row:1}
 .materials:has(.delivery)>.delivery{grid-row:2;margin:0 0 6px}
 .materials:has(.delivery) .review{margin:0 0 14px}
 .materials:has(.delivery) .metrics{grid-template-columns:1fr 1fr}
 .materials:has(.delivery)>.tools{display:block;grid-column:2;grid-row:2/9}
 .materials:has(.delivery)>.partial-note{grid-row:7}
 .materials:has(.delivery)>.knowledge{grid-column:1/-1;grid-row:9}

 .materials:has(.delivery)>[role=alert]{grid-column:1/-1;grid-row:2}
 .materials:has(.delivery):has(>[role=alert]){display:block}
 .materials:has(.delivery):has(>[role=alert])>.tools{display:contents}
 .materials:has(.delivery)>nav{grid-row:3;margin:0}
 .materials:has(.delivery)>.chapter-links{grid-row:4;margin-bottom:0}
 .materials:has(.delivery)>.preview{grid-row:5;min-height:260px}
}
@media(max-width:759px){
 .steps{padding:12px 6px;gap:0;justify-content:space-around}
 .steps span{flex-direction:column;gap:6px;flex:1;font-size:12px}
 .steps span:not(:last-child):after{display:none}
 .outline{padding:14px;font-size:14px}
 .metrics{grid-template-columns:1fr 1fr}
 .preview{padding:14px;max-height:62vh}
 .preview h4{font-size:16px}
 .materials:has(.delivery){display:flex;flex-direction:column}
 .materials:has(.delivery)>.tools{display:contents}
 .materials:has(.delivery)>.tools>:not(.review),.materials:has(.delivery)>.knowledge{order:2}
 .materials:has(.delivery)>.tools>.review{margin-top:0}
 .delivery strong{flex-basis:100%}
 .delivery a{padding:10px 13px}
 .dropzone{font-size:15px;padding:30px 12px}
 .file{padding:10px}
 .file div{min-width:0}
 .finder button{padding-inline:6px}
 .regenerate select{width:100%}
}
</style>
