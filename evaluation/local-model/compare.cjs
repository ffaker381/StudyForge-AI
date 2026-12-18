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
// Uses the loopback adapter only. Both arms see the same questions, sampling settings and limits.
const model='Qwen3-4B-Instruct-2507-Q4_K_M'
assert.equal(process.env.MODEL_BASE_URL,'http://127.0.0.1:19107/v1')
assert(process.env.MODEL_API_KEY)
const {id}=await post('/projects',{title:'并发工具留出测试',goal:'并发同步工具，合为一章',options:{targetWords:400,questionCount:4,quiz:true,handbook:true}})
const path='/projects/'+id
assert((await call(path+'/outline')).loopback,'Expected loopback model')
const name='04-synchronizers.md'
const corpus=fs.readFileSync('evaluation/local-model/holdout/'+name,'utf8')
await call(path+'/documents',{method:'POST',multipart:{file:{name,mimeType:'text/plain',buffer:Buffer.from(corpus)}}})
await post(path+'/analyze')
while((await call(path+'/status')).status==='ANALYZING'){
 if(Date.now()-start>120000)throw Error('Timeout')
 await wait(400)
}
const facts=(await call(path+'/outline')).claims
assert.equal(facts.length,4)
let calls=0, tokens=0
async function infer(role,prompt,user) {
 const max=role==='CRITIC'?256:900
 const messages=[{role:'system',content:'[StudyForge m7-v1 '+role+']\n'+prompt},{role:'user',content:JSON.stringify(user)}]
 if(++calls>60 || tokens+Buffer.byteLength(JSON.stringify(messages))+max+64>100000) throw Error('Budget exhausted')
 const start=Date.now()
 const r=await fetch('http://127.0.0.1:19107/v1/chat/completions',{method:'POST',
  headers:{'Authorization':'Bearer '+process.env.MODEL_API_KEY,'Content-Type':'application/json'},
  body:JSON.stringify({model,temperature:0,max_tokens:max,messages,response_format:{type:'json_object'}}),
  signal:AbortSignal.timeout(120000)})
 assert.equal(r.status,200)
 const data=await r.json()
 const cost=data.usage.prompt_tokens+data.usage.completion_tokens
 tokens+=cost
 return {output:JSON.parse(data.choices[0].message.content),tokens:cost,ms:Date.now()-start}
}
const results=[]
for(const c of facts){
 const topic=c.statement.split("是指")[0].trim()
 const params=new URLSearchParams({q:c.concept,conceptId:c.conceptId})
 const search=await call(path+'/search?'+params)
 const hit=search.hits.find(h=>h.bound && h.text.includes(c.statement))
 assert(hit,'Missing bound evidence')
 const source=c.statement
 const generate=(text,reason='')=>infer('REPAIR','根据资料针对 topic 出一道面试单选题。题干是完整疑问句，不得泄露答案。选项四个且不加编号，只有一项符合原文，其他三项必须明确与原文矛盾。返回 {"id":"Q1","type":"SINGLE","stem":"问题","options":["选项1","选项2","选项3","选项4"],"answer":0,"explanation":"依据","evidenceId":"E1"}，答案下标从 0 开始。'+reason,{topic,text})
 const check=async ({output:q})=>{
   if(q.type!=='SINGLE'||q.options.length!==4 || new Set(q.options).size!==4 || q.answer<0 || q.answer>3 || q.stem===source)
     return {pass:false,tokens:0,ms:0,reason:'结构错误'}
   const review=await infer('CRITIC','仅依据 source 独立检查每一个选项，将所有正确选项下标放入 answers，第一项为 0。可作答时 support 为 SUPPORTED。truth 为 null。',{stem:q.stem,options:q.options,source})
   const pass=review.output.support==='SUPPORTED' && review.output.answers.length===1 && review.output.answers[0]===q.answer
   return {...review,pass,reason:pass?null:'独立作答无法确定唯一答案或与原答案不同'}
 }
 const direct=await generate(corpus), rag=await generate(source), review=await check(rag)
 const repair=review.pass?null:await generate(source,'上次'+review.reason+'。请重写选项与题干。')
 const recheck=repair?await check(repair):null
 results.push({topic,source,direct,rag,review,repair,recheck})
 console.log(c.concept,review.pass,recheck?.pass)
}
fs.writeFileSync('.local/compare.json',JSON.stringify({model,promptVersion:'m7-benchmark-1',results,calls,tokens},null,2))
await ctx.dispose()
})().catch(e=>{console.error(e);process.exitCode=1})
