const {request}=require('../../.local/node_modules/playwright-core')
const fs=require('fs')
const assert=require('assert/strict')
const wait=ms=>new Promise(r=>setTimeout(r,ms))
;(async()=>{
const start=Date.now()
const ctx=await request.newContext({baseURL:process.env.SF_UI || 'http://127.0.0.1:15173'})
let csrf
async function call(path,opts={}){
 const r=await ctx.fetch('/api/v1'+path,{headers:csrf?{'X-CSRF-TOKEN':csrf}:{},...opts})
 if(!r.ok())throw Error(path+' '+r.status()+' '+await r.text())
 return r.status()===204?null:r.json()
}
const post=(path,data)=>call(path,{method:'POST',data})
const credentials={username:'java'+Date.now(),password:require('crypto').randomUUID()}
async function login(register=false){
 csrf=(await call('/auth/session')).csrf
 if(register)await post('/auth/register',credentials)
 await call('/auth/login',{method:'POST',form:credentials})
 csrf=(await call('/auth/session')).csrf
}
await login(true)
const pilot=process.argv.includes('--pilot')
const base=pilot?'evaluation/retrieval/a/':'evaluation/local-model/java/'
const output=pilot?'.local/pilot':'.local/java7'
const count=pilot?3:8
const {id}=await post('/projects',{title:pilot?'缓存机制':'Java 并发面试复习',goal:pilot?'用一章整理缓存知识':'面向 Java 后端面试，按线程池与异步协作分成两章，每章四个考点。',options:{targetWords:pilot?300:1200,questionCount:count,quiz:true,handbook:true}})
console.log('project',id)
const path='/projects/'+id
for(const f of fs.readdirSync(base).sort().slice(0,pilot?1:3)){
 await call(path+'/documents',{method:'POST',multipart:{file:{name:f,mimeType:'text/plain',buffer:fs.readFileSync(base+f)}}})
}
const outline=()=>call(path+'/outline')
const config=await outline()
assert(config.remote && config.loopback,'Start StudyForge with the local Qwen adapter')
assert.equal(config.model,'Qwen3-4B-Instruct-2507-Q4_K_M')
async function stage(){
 let last=''
 while(Date.now()-start<900000){
  const state=await call(path+'/status')
  if(state.status!==last)console.log(Date.now()-start,state.status)
  last=state.status
  if(['FAILED','CANCELED'].includes(last)){
    console.log(state.tasks.filter(t=>t.status==='FAILED'),(await outline()).usage)
    throw Error('Task failed')
  }
  if(['WAIT_CONFIRM','COMPLETED','PARTIAL_SUCCESS'].includes(last))return state
  await wait(600)
 }
 throw Error('Timed out')
}
await post(path+'/analyze')
assert.equal((await stage()).status,'WAIT_CONFIRM')
const first=await outline()
console.log('plan',JSON.stringify(first.plan))
assert(first.usage.events.length>0)
assert(first.usage.events.every(e=>e.role==='PLANNER'))
assert.equal(first.exportId,null)
const plan=first.plan
const hits=[]
if(!pilot){
 for(const c of first.claims.filter(c=>c.review==='ACCEPTED')){
   const params=new URLSearchParams({q:c.concept,conceptId:c.conceptId})
   const search=await call(path+'/search?'+params)
   const source=search.hits.find(h=>h.bound && h.text.includes(c.statement))
   assert(source,'No bound source for '+c.concept)
   hits.push({topic:c.concept,text:c.statement,context:source.text,location:source.location})
 }
 fs.writeFileSync(output+'-evidence.json',JSON.stringify(hits,null,2))
}
plan.chapters[0].focus=pilot?'缓存命中':'讲清适用条件与面试中容易混淆的边界'
const edited=await call(path+'/outline',{method:'PUT',data:plan})
await post(path+'/confirm',{revision:edited.revision})
const status=await stage()
const {usage,quality,exportId}=await outline()
const {pack,report}=await call(path+'/artifacts')
const elapsedMs=Date.now()-start
console.log(report)
for(const role of ['PLANNER','CHAPTER','QUIZ','CRITIC'])assert(usage.events.some(e=>e.role===role && e.code==='OK'),role)
assert(usage.calls<=usage.maxCalls && usage.tokens<=usage.maxTokens)
assert.equal(quality.missingQuestions+pack.questions.length,count)
assert(pack.questions.length>0 && pack.sections.some(s=>s.paragraphs.length))
for(const point of pack.points)assert.equal((await call(path+'/evidence/'+point.id)).excerpt,point.text)
for(const q of pack.questions)assert(pack.points.some(p=>p.id===q.evidenceId))
const zip=await ctx.get('/api/v1'+path+'/exports/'+exportId)
assert.equal(zip.status(),200)
fs.writeFileSync(output+'.zip',await zip.body())
fs.writeFileSync(output+'.json',JSON.stringify({elapsedMs,status:status.status,plan,quality,usage,pack,promptVersion:first.promptVersion},null,2))
if(!pilot){
 assert.equal(status.status,'COMPLETED')
 assert.equal(hits.length,count)
 for(const q of pack.questions.filter(q=>q.type==='SHORT')){
   assert(/[?？]$/.test(q.stem.trim()))
   assert.notEqual(q.stem,q.explanation)
 }
 assert.equal(quality.handbook.covered,count)
 assert.equal(quality.quiz.covered,count)
 assert.equal(pack.questions.length,count)
 assert.equal(new Set(pack.questions.map(q=>q.evidenceId)).size,count)
 assert(usage.events.every(e=>e.model===config.model && e.code==='OK'))
}
console.log('PASS',elapsedMs,'ms',usage.calls,'calls',usage.tokens,'tokens')
await ctx.dispose()
})().catch(e=>{console.error(e);process.exitCode=1})
