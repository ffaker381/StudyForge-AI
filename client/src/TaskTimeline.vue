<script setup lang="ts">
import {computed,ref,watch} from 'vue'
import {api,type Outline,type Progress,type TaskFailure} from './api'
import {CheckCircle2,Timer,RotateCw,CircleAlert} from 'lucide-vue-next'
const props=defineProps<{snapshot:Progress;outline:Outline;targets:{key:string;label:string}[];active:boolean}>()
type Unit=Progress['tasks'][number]
const phases:Record<string,string>={PARSE:'解析资料',MERGE:'归并知识点',PLAN:'规划大纲',GENERATE:'生成内容',VALIDATE:'质量审核',EXPORT:'打包导出'}
const states:Record<string,string>={PENDING:'排队中',RUNNING:'执行中',SUCCEEDED:'已完成',FAILED:'失败',CANCELED:'已取消',RETRY_WAIT:'等待重试'}
const rows=computed(()=>props.snapshot.tasks.filter(t=>t.version===props.snapshot.version))
const reused=computed(()=>props.snapshot.version>1?props.targets.filter(job=>!rows.value.some(t=>t.target===job.key)):[])
const retries=computed(()=>rows.value.reduce((n,t)=>n+t.retryCount,0))
function label(t:Unit){
 if(t.type==='PARSE')return props.outline.documents.find(d=>String(d.id)===t.target)?.name||phases.PARSE
 return props.targets.find(j=>j.key===t.target)?.label || (t.type==='GENERATE'?t.target:phases[t.type]) || t.target
}
const utc=(value:string)=>Date.parse(value.endsWith('Z')?value:value+'Z')
const duration=(tasks:Unit[])=>{
 const start=Math.min(...tasks.map(t=>utc(t.createdAt)))
 const end=Math.max(...tasks.map(t=>props.active && ['RUNNING','RETRY_WAIT','PENDING'].includes(t.status)? Date.parse(props.snapshot.time):utc(t.updatedAt)))
 return (Math.max(0,end-start)/1000).toFixed(1)+' 秒'
}
const historyOpen=ref(false)
const history=ref<TaskFailure[]>([])
const loading=ref(false)
const unavailable=ref(false)
const causes:Record<string,string>={
 MODEL_BUSY:'模型并发已满，请稍后重试', DATABASE_UNAVAILABLE:'数据服务暂不可用', EXECUTION_ERROR:'执行异常，请提供追踪编号联系维护人员',
 MODEL_INVALID_PLAN:'模型大纲校验失败', DATA_CONFLICT:'数据冲突', DATABASE_ERROR:'数据库操作失败', DEPENDENCY_UNAVAILABLE:'依赖服务不可用',
 DEADLINE_EXCEEDED:'超过总时限', INVALID_INPUT:'资料校验失败', LEASE_EXPIRED:'工作线程失联',
 BUDGET_EXCEEDED:'调用预算不足', NO_DELIVERABLE:'没有合格内容'
}
watch([historyOpen,()=>props.snapshot.projectId,()=>props.snapshot.status],async ([open,id],_,onCleanup)=>{
 if(!open)return
 let current=true
 onCleanup(()=>{current=false})
 loading.value=true
 unavailable.value=false
 try{
   const entries=await api.failures(id)
   if(current)history.value=entries
 }catch{
   if(current)unavailable.value=true
 }finally{
   if(current)loading.value=false
 }
})
</script>
<template>
  <details v-if="rows.length" :open="active" class="timeline">
    <summary>{{snapshot.version?'生成详情':'解析详情'}} · {{duration(rows)}} · 重试 {{retries}} 次<span v-if="reused.length"> · 复用 {{reused.length}} 项</span></summary>
    <div class="unit" v-for="t in rows" :key="t.id" :data-status="t.status">
      <CheckCircle2 v-if="t.status==='SUCCEEDED'"/><CircleAlert v-else-if="t.status==='FAILED'"/>
      <RotateCw v-else-if="t.status==='RETRY_WAIT'"/><Timer v-else/>
      <div>{{label(t)}}<small v-if="t.errorMessage">{{t.errorMessage}}</small>
        <small v-if="t.attempt>1 || t.retryCount">第 {{t.attempt}} 次执行 · 自动重试 {{t.retryCount}} 次</small>
      </div>
      <b>{{states[t.status]||t.status}}</b><time>{{duration([t])}}</time>
    </div>
    <div v-for="job in reused" :key="job.key" class="unit"><CheckCircle2/><div>{{job.label}}</div><b>已复用</b><time>上版</time></div>
    <small>耗时包含排队和重试，多个任务可以同时执行。</small>
    <details class="history" @toggle="historyOpen=($event.target as HTMLDetailsElement).open">
      <summary>失败记录</summary>
      <small v-if="loading" role="status">正在读取…</small>
      <small v-else-if="unavailable" role="alert">暂时无法读取，重新展开可重试。</small>
      <small v-else-if="!history.length">此项目暂无失败记录。</small>
      <ol v-else>
        <li v-for="(entry,i) in history" :key="i">
          <strong>{{phases[entry.phase]||entry.phase}} · {{causes[entry.code]||entry.code}}</strong>
          <small>{{entry.version?'版本 '+entry.version:'分析阶段'}} · {{new Date(utc(entry.failedAt)).toLocaleString()}} · {{entry.replayedAt?'已发起重试':'未重试'}}</small>
          <small v-if="entry.traceId" style="overflow-wrap:anywhere;user-select:all">请求标识 {{entry.traceId}}</small>
        </li>
      </ol>
    </details>
  </details>
</template>
<style scoped>
.history{margin-top:12px;overflow-wrap:anywhere}
.history ol{list-style:none;padding:0;max-height:240px;overflow:auto;margin:0}
.history li{padding:10px 0;border-bottom:1px solid var(--line)}
.history strong{font-weight:500}
.timeline{font-size:13px;margin:14px 0;padding:14px 16px;border:1px solid var(--line);border-radius:12px}
summary{font-weight:600;color:var(--forest)}
.unit{display:grid;grid-template-columns:auto minmax(0,1fr) auto 62px;align-items:center;gap:10px;padding:12px 0;border-bottom:1px solid var(--line)}
.unit:first-of-type{margin-top:6px}.unit b,.unit svg{color:var(--forest)}.unit b{font-size:12px}
.unit[data-status=FAILED] b,.unit[data-status=FAILED] svg{color:#9f341c}
.unit[data-status=RUNNING] b,.unit[data-status=RUNNING] svg{color:#285e9f}
time{text-align:right;font-variant-numeric:tabular-nums;color:var(--secondary)}
small{display:block;font-size:12px;margin-top:6px}
@media(max-width:540px){.timeline{padding:12px}.unit{grid-template-columns:auto minmax(0,1fr) auto 53px;gap:6px;font-size:12px}}
</style>
