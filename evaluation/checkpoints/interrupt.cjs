// Deterministic test double. All endpoints are loopback. Run one experiment at a time.
const {request}=require('../../.local/node_modules/playwright-core')
const {createServer}=require('node:http')
const {randomUUID,createHash}=require('node:crypto')
const fs=require('node:fs')
const assert=require('node:assert/strict')
const label=process.argv[2]
assert(['baseline','control','resumed','repair','handbook','rewrite'].includes(label))
const repair=label==='repair'
const handbook=label==='handbook'
const rewrite=label==='rewrite'
const inject=!handbook && !rewrite && label!=='control'
let excerpts
const records=[]
let interrupted=false
const endpoint=createServer(async(req,res)=>{
  try {
    let raw=''
    for await (const chunk of req) raw+=chunk
    const body=JSON.parse(raw)
    assert.equal(body.model,'fixture-v1')
    const role=body.messages[0].content.match(/m7-v1 (\w+)\]/)[1]
    const data=JSON.parse(body.messages[1].content)
    const send=(content,status=200)=>{
      records.push({role,status,key:role==='CRITIC'?digest(data):undefined})
      res.writeHead(status,{'Content-Type':'application/json'})
      res.end(JSON.stringify({choices:[{message:{content:JSON.stringify(content)}}],
        usage:{prompt_tokens:20,completion_tokens:10}}))
    }
    if(role==='PLANNER')return send({chapters:[{title:'Java 并发',focus:'并发边界',conceptIds:Object.keys(data.concepts).map(Number)}]})
    if(role==='CHAPTER' && handbook){
      excerpts=data.evidence.map(({text,evidenceId})=>({text,evidenceId}))
      assert(excerpts.length>=4)
      // Omit one passage, forge a citation, and submit one unsupported paraphrase.
      const paragraphs=excerpts.slice(1)
      paragraphs[0]={text:'不应交付的伪造内容。',evidenceId:'E999'}
      paragraphs[1]={...paragraphs[1],text:'补充说明，'+paragraphs[1].text}
      return send({paragraphs})
    }
    // Leave one gap in each batch. Both need fresh evidence in the same chapter.
    if(role==='REPAIR')return send({id:'Q1',type:'SHORT',stem:data.stem || '根据资料，“'+data.source.split(/是指|指的是/)[0]+'”具体指什么？',
      options:[],answer:-1,explanation:data.source,evidenceId:data.evidenceId})
    if(role==='QUIZ')return send({questions:(repair?data.slots.slice(0,-1):data.slots).map(({text,evidenceId},i)=>({
      id:'Q'+(i+1),type:'SHORT',stem:rewrite && evidenceId==='E1'?'资料中的结论是否适用于所有情形？':'根据资料，“'+text.split(/是指|指的是/)[0]+'”具体指什么？',
      options:[],answer:-1,explanation:text,evidenceId
    }))})
    if(role==='CRITIC'){
      if(handbook || (rewrite && data.stem==='资料中的结论是否适用于所有情形？'))return send({support:'INSUFFICIENT',answers:[],truth:null})
      if(!interrupted && inject && records.filter(r=>r.role==='CRITIC').length===6){
        interrupted=true
        return send({},503)
      }
      return send({support:'SUPPORTED',answers:[],truth:null})
    }
    throw Error('Unexpected '+role)
  } catch(e) {console.error(e.message);res.writeHead(400);res.end()}
})
function digest(v){return createHash('sha256').update(JSON.stringify(v)).digest('hex')}
async function test(ctx){
  let csrf
  async function call(path,options={}){
    const r=await ctx.fetch('/api/v1'+path,{headers:csrf?{'X-CSRF-TOKEN':csrf}:{},...options})
    assert(r.ok(),path+' '+r.status())
    return r.status()===204?null:r.json()
  }
  const post=(path,data)=>call(path,{method:'POST',data})
  const user={username:'review'+Date.now(),password:randomUUID()}
  csrf=(await call('/auth/session')).csrf
  await post('/auth/register',user)
  await call('/auth/login',{method:'POST',form:user})
  csrf=(await call('/auth/session')).csrf
  const {id}=await post('/projects',{title:'审核恢复',goal:'Java 并发面试复习',options:{
    targetWords:handbook?6000:0,questionCount:handbook?0:8,quiz:!handbook,handbook}})
  const path='/projects/'+id
  const config=await call(path+'/outline')
  assert(config.remote && config.loopback && config.model==='fixture-v1')
  for(const name of fs.readdirSync('evaluation/local-model/java').sort()){
    await call(path+'/documents',{method:'POST',multipart:{file:{name,mimeType:'text/plain',buffer:fs.readFileSync('evaluation/local-model/java/'+name)}}})
  }
  async function until(want){
    for(let i=0;i<400;i++){
      const v=await call(path+'/status')
      if(v.status===want)return v
      if(['FAILED','CANCELED','PARTIAL_SUCCESS'].includes(v.status))throw Error(v.status+' '+JSON.stringify(v.tasks.map(t=>t.errorCode)))
      await new Promise(resolve=>setTimeout(resolve,250))
    }
    throw Error('timeout')
  }
  await post(path+'/analyze')
  const status=await until('COMPLETED')
  const {usage,quality,exportId}=await call(path+'/outline')
  const {pack}=await call(path+'/artifacts')
  if(handbook){
    assert.deepEqual(pack.sections[0].paragraphs,excerpts)
    assert.equal(quality.repaired,3)
    assert.deepEqual(records.map(r=>r.role),['PLANNER','CHAPTER','CRITIC'])
  }else{
    assert.equal(pack.questions.length,8)
    assert.equal(quality.quiz.covered,8)
  }
  assert.equal(usage.calls,records.length)
  if(rewrite){
    assert.equal(quality.repaired,1)
    assert.equal(records.filter(r=>r.role==='REPAIR').length,1)
    assert.equal(records.filter(r=>r.role==='CRITIC').length,9)
    assert.equal(new Set(pack.questions.map(q=>q.evidenceId)).size,8)
    assert(!pack.questions.some(q=>q.stem==='资料中的结论是否适用于所有情形？'))
  }
  if(repair){
    assert.equal(quality.repaired,2)
    assert.equal(usage.events.filter(e=>e.role==='REPLAN').length,0)
    assert.equal(records.filter(r=>r.role==='REPAIR').length,2)
    assert.equal(new Set(pack.questions.map(q=>q.evidenceId)).size,8)
    assert.equal(records.filter(r=>r.role==='CRITIC'&&r.status===200).length,8)
  }
  assert.equal(interrupted,inject)
  const zip=await ctx.get('/api/v1'+path+'/exports/'+exportId)
  assert.equal(zip.status(),200)
  const keys=records.filter(r=>r.role==='CRITIC'&&r.status===200).map(r=>r.key)
  const result={label,calls:usage.calls,tokens:usage.tokens,successCritics:keys.length,
    repeats:keys.length-new Set(keys).size,attempts:status.tasks.find(t=>t.type==='VALIDATE').attempt,
    questionHash:digest(pack.questions),qualityHash:digest(quality),questions:pack.questions.length,
    events:usage.events.map(({role,code,input,output})=>({role,code,input,output})),records}
  assert.equal(result.repeats,label==='baseline'?6:0)
  assert.equal(result.attempts,inject?2:1)
  fs.mkdirSync('.local/onepass',{recursive:true})
  fs.writeFileSync('.local/onepass/'+label+'.json',JSON.stringify(result,null,2)+'\n')
  console.log(label,result.calls,result.tokens,result.repeats,result.questionHash)
}
;(async()=>{
  await new Promise(resolve=>endpoint.listen(19118,'127.0.0.1',resolve))
  const ctx=await request.newContext({baseURL:'http://127.0.0.1:19119'})
  try{await test(ctx)}finally{await ctx.dispose();endpoint.close()}
})().catch(e=>{console.error(e);process.exitCode=1})
