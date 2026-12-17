<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ArrowDown, ArrowUp, Plus, X, ArrowRight } from 'lucide-vue-next'
import type { Claim, Plan, Options, Outline } from './api'

const props=defineProps<{initial:Plan; storageKey:string; resumeKey:string; projectId:number; usage:Outline['usage']; remote:boolean; claims:Claim[]; options:Options; pending:boolean}>()
const emit=defineEmits<{save:[plan:Plan,confirm:boolean]}>()
const draft=ref<Plan>(JSON.parse(JSON.stringify(props.initial)))
const note=ref('')
const stale=ref(false)
const dirty=ref(false)
const storageFailed=ref(false)
try{
  const raw=sessionStorage.getItem(props.storageKey)
  if(raw){
    const saved=JSON.parse(raw)
    if(saved.revision===props.initial.revision && Array.isArray(saved.chapters)){
      draft.value=saved
      sessionStorage.setItem(props.resumeKey,String(props.projectId))
      dirty.value=true
      note.value='已恢复本标签页未保存的草稿'
    }else{
      stale.value=true
      note.value='本地草稿已过期，正在显示服务器新版。确认后丢弃旧草稿。'
    }
  }
}catch{ storageFailed.value=true }
watch(draft,plan=>{
  dirty.value=true
  note.value=''
  try{
    sessionStorage.setItem(props.storageKey,JSON.stringify(plan))
    sessionStorage.setItem(props.resumeKey,String(props.projectId))
  }
  catch{storageFailed.value=true}
},{deep:true,flush:'sync'})
function discard(){
  draft.value=JSON.parse(JSON.stringify(props.initial))
  dirty.value=stale.value=false
  note.value=''
  try{sessionStorage.removeItem(props.storageKey);sessionStorage.removeItem(props.resumeKey)}catch{storageFailed.value=true}
}
const chapters=computed(()=>draft.value.chapters)
const available=computed(()=>props.claims.filter(c=>c.review==='ACCEPTED'))
const topics=computed(()=>Array.from(new Map(available.value.map(c=>[c.conceptId,c.concept]))))
const assigned=computed(()=>new Set(chapters.value.flatMap(c=>c.conceptIds)))
const skipped=computed(()=>topics.value.filter(([id])=>!assigned.value.has(id)))
const words=computed(()=>chapters.value.reduce((n,c)=>n+Number(c.words),0))
const count=computed(()=>chapters.value.reduce((n,c)=>n+Number(c.questions),0))
const cost=computed(()=>chapters.value.reduce((n,c)=>n+Number(c.words>0)+Math.ceil(Math.max(0,Number(c.questions))/5),0))
const remaining=computed(()=>Math.max(0,props.usage.maxCalls-props.usage.calls))
const capacity=computed(()=>props.usage.maxTokens-props.usage.tokens)
const issues=computed(()=>{
  const problems:string[]=[]
  chapters.value.forEach((c,i)=>{
    const prefix='第 '+(i+1)+' 章'
    if(!c.title.trim()) problems.push(prefix+'缺少名称')
    if(!c.conceptIds.length) problems.push(prefix+'需要至少一个知识点')
    if(!Number.isInteger(c.words)||c.words<(props.options.handbook?1:0)) problems.push(prefix+'字数必须是正整数')
    if(!Number.isInteger(c.questions)||c.questions<(props.options.handbook?0:1)) problems.push(prefix+'题量无效')
  })
  if(words.value>100000) problems.push('总字数不能超过 10 万')
  if(count.value>100 || (props.options.quiz && !count.value)) problems.push('总题量应为 1 到 100 题')
  return problems
})
const exhausted=computed(()=>!remaining.value || capacity.value<=0)
const shortfalls=computed(()=>chapters.value.some(c=>c.questions>c.conceptIds.length))
function distribute(){
  const total=count.value
  const reserve=props.options.handbook?0:1
  const weights=chapters.value.map(c=>Math.max(0,c.conceptIds.length-reserve))
  const sum=weights.reduce((n,x)=>n+x,0)
  const extra=total-reserve*weights.length
  let used=0
  chapters.value.forEach((chapter,i)=>{
    const end=used+(sum?weights[i]:1)
    const capacity=sum||weights.length
    chapter.questions=reserve+Math.round(end*extra/capacity)-Math.round(used*extra/capacity)
    used=end
  })
}
function assign(id:number,e:Event){
  const index=Number((e.target as HTMLSelectElement).value)
  if(index>=0 && !assigned.value.has(id))chapters.value[index].conceptIds.push(id)
}
function add(){
  chapters.value.push({title:'新增章节',focus:'',conceptIds:[],words:props.options.handbook?1000:0,questions:props.options.quiz?5:0})
}
const ids=new WeakMap<object,symbol>()
function identity(chapter:object){
  if(!ids.has(chapter)) ids.set(chapter,Symbol())
  return ids.get(chapter)!
}
function move(i:number,step:number){
  const [chapter]=chapters.value.splice(i,1)
  chapters.value.splice(i+step,0,chapter!)
}
function sources(ids:number[]){
  return [...new Set(available.value.filter(c=>ids.includes(c.conceptId)).flatMap(c=>c.sources.map(s=>s.filename)))].join('、')
}
</script>

<template>
  <section class="planner">
    <div class="plan-info">
      <div class="bar"><b>大纲草稿 · 修订 {{initial.revision}}</b>
        <button v-if="dirty && !stale" class="link" :disabled="pending" @click="discard">撤销本地更改</button>
      </div>
      <small v-if="storageFailed">本地存储不可用，请在离开前保存大纲。</small>
      <small v-else-if="note || dirty" role="status">{{note || '更改已暂存在本标签页，尚未保存到服务器'}}</small>
      <button v-if="stale" class="link" @click="discard">使用新版并清除旧草稿</button>
      <small>计划 {{cost}} 个生成任务 · 剩余 {{remaining}} 次调用 · {{Math.max(0,capacity).toLocaleString()}} Token</small>
      <small v-if="remote">真实模型还需逐项审核，修复会额外消耗预算。</small>
      <small v-if="!exhausted && cost>remaining" class="warn">生成任务数超过剩余调用次数，建议合并章节或减少题量。无证据的题批会跳过。</small>
    </div>
    <header><strong>编辑学习大纲</strong><small>已分配 {{assigned.size}} / {{topics.length}} 个知识点</small></header>
    <fieldset :disabled="pending || stale">
      <article v-for="(chapter,i) in chapters" :key="identity(chapter)">
        <header>
          <b>第 {{ i+1 }} 章</b>
          <div>
            <button :disabled="!i" aria-label="上移章节" @click="move(i,-1)"><ArrowUp/></button>
            <button :disabled="i===chapters.length-1" aria-label="下移章节" @click="move(i,1)"><ArrowDown/></button>
            <button :disabled="chapters.length===1" aria-label="删除章节" @click="chapters.splice(i,1)"><X/></button>
          </div>
        </header>
        <input v-model.trim="chapter.title" maxlength="100" aria-label="章节名称" :aria-invalid="!chapter.title.trim()" placeholder="章节名称"/>
        <textarea v-model="chapter.focus" rows="2" maxlength="300" aria-label="本章重点" placeholder="本章重点，例如首次投递和重试的区别"></textarea>
        <div class="amounts">
          <label v-if="options.handbook">字数 <input v-model.number="chapter.words" type="number" min="1" max="100000"/></label>
          <label v-if="options.quiz">题量 <input v-model.number="chapter.questions" type="number" min="0" max="100"/></label>
        </div>
        <details :open="topics.length<=6">
          <summary>已选 {{chapter.conceptIds.length}} 个知识点</summary>
          <div class="topics">
            <label v-for="[id,name] in topics" :key="id">
              <input type="checkbox" v-model="chapter.conceptIds" :value="id"
                :disabled="assigned.has(id) && !chapter.conceptIds.includes(id)"/>
              <span>{{name}}<small>{{sources([id])}}<template v-if="assigned.has(id) && !chapter.conceptIds.includes(id)"> · 已在第 {{chapters.findIndex(c=>c.conceptIds.includes(id))+1}} 章</template></small></span>
            </label>
          </div>
        </details>
        <small v-if="chapter.conceptIds.length">来源 · {{sources(chapter.conceptIds)}}</small>
        <small v-else class="warn">请先从其他章节取消勾选，再将知识点分配到本章。</small>
      </article>
      <button class="link" :disabled="chapters.length>=20" @click="add"><Plus/>添加章节</button>
      <div class="unused" v-if="skipped.length">
        <b>未分配 · {{skipped.length}} 个</b>
        <small>未分配的知识点不会进入学习包。</small>
        <label v-for="[id,name] in skipped" :key="id">{{name}}
          <select :aria-label="'分配 '+name" @change="assign(id,$event)">
            <option value="-1">分配至…</option>
            <option v-for="(item,i) in chapters" :value="i" :key="i">第 {{ i+1 }} 章 · {{item.title}}</option>
          </select>
        </label>
      </div>
      <div v-if="options.quiz && chapters.length>1 && !issues.length" class="allocation">
        <small v-if="shortfalls" class="warn">部分章节题量多于知识点，可能缺题。可按知识点数量重新分配，保留总题量。</small>
        <button class="link" @click="distribute">按知识点分配题量</button>
      </div>
      <p v-for="issue in issues" :key="issue" class="warn">{{issue}}</p>
      <p v-if="exhausted" class="warn">预算已耗尽。仍可保存大纲，请提高服务端预算后刷新。</p>
      <small v-if="!issues.length && !exhausted">确认后大纲将锁定。缺少依据的内容会在报告中标记。</small>
      <footer><b aria-live="polite">{{chapters.length}} 章 · {{words}} 字 · {{count}} 题</b>
        <button :disabled="issues.length>0" @click="emit('save',draft,false)">保存大纲</button>
        <button class="primary" :disabled="issues.length>0 || exhausted" @click="emit('save',draft,true)">确认并生成学习包 <ArrowRight/></button>
      </footer>
    </fieldset>
  </section>
</template>

<style scoped>
.planner{margin-top:12px}
article>textarea{font-size:14px;line-height:1.6;resize:vertical;field-sizing:content;min-height:4.5em;max-height:10em}
header,footer,.amounts{display:flex;align-items:center;gap:10px;flex-wrap:wrap}
header{justify-content:space-between}
fieldset{border:0;margin:0;padding:0;min-width:0}
article{border:1px solid var(--line);border-radius:14px;background:#f7faf6;padding:14px;margin:12px 0;font-size:14px}
header button{padding:6px;background:transparent}
article>input,article>textarea{width:100%;background:white;margin-top:8px;padding:10px}
label{margin:0;display:flex;align-items:center;gap:6px;font-weight:400}
.amounts{margin:12px 0}
.amounts input[type=number]{width:85px;background:white}
summary{padding-block:4px;cursor:pointer;color:var(--forest);font-weight:600}
.topics{display:grid;gap:8px;max-height:156px;overflow:auto;padding-top:10px}
.topics input{flex:none}
small,p{display:block;color:var(--secondary);font-size:13px;margin-top:8px}
.warn{color:#98401a}
footer{margin-top:14px}
.plan-info{background:var(--tint);padding:14px 16px;border-radius:var(--radius);margin-bottom:18px;color:var(--ink);font-size:14px}
.plan-info button{font-size:12px;padding:2px}
.planner>header{padding-inline:2px}
article{background:white;padding:18px;box-shadow:0 2px 4px #10382a04}
article header button{padding:8px}
article header b{font-size:13px;color:var(--forest)}
.topics{grid-template-columns:repeat(2,minmax(0,1fr));gap:8px;max-height:242px}
.topics label{border:1px solid var(--line);border-radius:9px;padding:9px}
.topics label:has(input:checked){background:var(--tint);border-color:#b4d3bf}
.topics small{font-size:11px;margin-top:1px}
.topics label:has(input:disabled){color:var(--secondary);background:#f6f6f4}
.unused{margin:10px 0;background:#fff7e9;padding:14px;border-radius:12px;font-size:14px}
.unused label{justify-content:space-between;margin-top:8px}
.unused select{border:1px solid #dec9b7;background:white;width:48%;padding:7px;border-radius:8px}
footer{padding-top:14px;border-top:1px solid var(--line);justify-content:flex-end}
footer b{margin-right:auto;font-size:13px}
footer button:not(.primary){border:1px solid var(--line)}
@media(min-width:760px){fieldset{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));column-gap:14px;align-items:start}fieldset>:not(article){grid-column:1/-1}fieldset>.link{justify-self:start}.allocation{display:flex;align-items:center;justify-content:flex-end;gap:12px}}
@media(max-width:600px){article{padding:12px}.topics{grid-template-columns:1fr}.amounts input[type=number]{width:76px}footer b{width:100%}footer button,footer button.primary{padding:12px 8px;font-size:13px}footer{gap:6px;justify-content:space-between}}
</style>
