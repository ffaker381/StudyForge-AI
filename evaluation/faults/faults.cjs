// Run sequentially on the dedicated sfm13 stack. No PID, endpoint or secret arguments.
const {api,wait,until,compose,sql,docker,server,stop,metrics,write}=require('./lab.cjs')
const {createServer,request}=require('node:http')
const {randomUUID,createHash}=require('node:crypto')
const assert=require('node:assert/strict')
const fs=require('node:fs')
const db=query=>sql('USE sfm13fault;'+query)
const modelPort=19118
const sha=data=>createHash('sha256').update(JSON.stringify(data)).digest('hex')
let app,client,id,base,mode,record,calls,blocked,at,wasInjected
const results=[]
const tick=()=>Math.round(performance.now())
const mark=()=>{wasInjected=true;at=tick()}
const model=createServer(async(req,res)=>{
  try{
    let body=''
    for await(const part of req) body+=part
    const input=JSON.parse(body)
    assert.equal(input.model,'fixture-v1')
    const role=input.messages[0].content.match(/m7-v1 (\w+)\]/)[1]
    const data=JSON.parse(input.messages[1].content)
    const event={role,key:sha(data),result:'ok'}
    calls.push(event)
    const send=content=>res.writeHead(200,{'Content-Type':'application/json'}).end(JSON.stringify({
      choices:[{message:{content:JSON.stringify(content)}}],usage:{prompt_tokens:20,completion_tokens:10}}))
    if(role==='PLANNER')return send({chapters:[{title:'Java 并发',focus:'并发边界',conceptIds:Object.keys(data.concepts).map(Number)}]})
    if(role==='QUIZ')return send({questions:data.slots.map(({text,evidenceId},i)=>({
      id:'Q'+(i+1),type:'SHORT',stem:'根据资料，“'+text.split(/是指|指的是/)[0]+'”具体指什么？',
      options:[],answer:-1,explanation:text,evidenceId
    }))})
    assert.equal(role,'CRITIC')
    if(!wasInjected && calls.filter(c=>c.role==='CRITIC').length===7){
      if(mode==='invalid'){
        mark();event.result='invalid'
        return res.writeHead(200,{'Content-Type':'application/json'}).end('{"choices":')
      }
      if(['timeout','stuck','reviewCrash'].includes(mode)){
        mark();event.result=mode
        blocked=res
        return // no reply, let the client time out, lose its lease or be killed
      }
    }
    send({support:'SUPPORTED',answers:[],truth:null})
  }catch{res.writeHead(400).end()}
})
// Relay the signed request unchanged. Withhold the successful PUT response until the JVM exits.
const proxy=createServer((req,res)=>{
  const upstream=request({hostname:'127.0.0.1',port:19190,path:req.url,method:req.method,headers:req.headers},reply=>{
    if(mode==='objectCrash' && !wasInjected && req.method==='PUT' && req.url.includes('/exports/') && reply.statusCode===200){
      reply.resume()
      mark()
      blocked=res
      return
    }
    res.writeHead(reply.statusCode,reply.headers)
    reply.pipe(res)
  })
  upstream.on('error',()=>res.destroy())
  req.pipe(upstream)
})
async function boot(){
  app=await server('fault',{SPRING_DATASOURCE_URL:'jdbc:mysql://127.0.0.1:13318/sfm13fault?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true&allowPublicKeyRetrieval=true',
    MINIO_ENDPOINT:'http://127.0.0.1:19192',TASK_LEASE_SECONDS:'7',MODEL_MODE:'openai',MODEL_NAME:'fixture-v1',
    MODEL_BASE_URL:'http://127.0.0.1:'+modelPort+'/v1',MODEL_TIMEOUT_SECONDS:'6',
    STUDYFORGE_METRICS_SAMPLEMS:'500',STUDYFORGE_OBJECTS_POLLMS:'2500'})
}
async function login(account,register){
  let cookie='',csrf=''
  async function call(path,data,method=data===undefined?'GET':'POST'){
    const headers={cookie,'X-CSRF-TOKEN':csrf}
    if(data?.constructor===Object){headers['Content-Type']='application/json';data=JSON.stringify(data)}
    const r=await fetch(api+'/api/v1'+path,{method,headers,body:data,signal:AbortSignal.timeout(30000)})
    for(const c of r.headers.getSetCookie())if(c.startsWith('SF_SESSION='))cookie=c.split(';')[0]
    if(!r.ok)throw Error('HTTP '+r.status+' '+path)
    if(r.status===204)return
    if(path.includes('/exports/'))return Buffer.from(await r.arrayBuffer())
    return r.json()
  }
  csrf=(await call('/auth/session')).csrf
  if(register)await call('/auth/register',account)
  await call('/auth/login',new URLSearchParams(account))
  csrf=(await call('/auth/session')).csrf
  return call
}
const post=(suffix,body=null)=>client(base+suffix,body)
async function stage(want){
  return until(async()=>{
    const state=await client(base+'/status')
    if(state.status===want)return state
    if(['FAILED','PARTIAL_SUCCESS','CANCELED'].includes(state.status))throw Error(mode+' '+state.status+' '+state.tasks.map(t=>t.errorCode))
  },120000)
}
async function outage(service,action){
  assert(['broker','redis','qdrant'].includes(service))
  compose('stop','-t','2',service)
  mark()
  try{await action()}
  finally{
    record.downMs=tick()-at
    compose('start',service)
  }
}
async function files(){
  const result=docker(['exec','sfm13-minio-1','sh','-c',
    'mc alias set local http://127.0.0.1:9000 "$MINIO_ROOT_USER" "$MINIO_ROOT_PASSWORD" >/dev/null && mc ls --recursive --json local/sfm13-fault/'+id+'/'])
  return result.split('\n').filter(Boolean).map(line=>JSON.parse(line).key)
}
async function counters(){
  return (await metrics()).filter(l=>/task_failures_total|model_call_seconds_count|leases_expired |cleanup_due |cleanup_failed |stage_seconds_count/.test(l))
}
async function run(name){
  mode=name
  calls=[]
  blocked=null
  wasInjected=false
  const account={username:'fault'+randomUUID().replaceAll('-','').slice(0,12),password:randomUUID()}
  console.log('start',name)
  client=await login(account,true)
  id=(await client('/projects',{title:'审核恢复',goal:'Java 并发面试复习',options:{
    targetWords:0,questionCount:8,quiz:true,handbook:false}})).id
  assert(Number.isSafeInteger(id))
  base='/projects/'+id
  const path='evaluation/local-model/java/'
  for(const f of fs.readdirSync(path).sort()){
    const data=new FormData()
    data.append('file',new Blob([fs.readFileSync(path+f)],{type:'text/plain'}),f)
    const config=await post('/documents',data)
    assert(config.remote && config.loopback && config.model==='fixture-v1')
  }
  record={mode,before:await counters()}
  const start=at=tick()
  if(mode==='broker'||mode==='redis'){
    await outage(mode,async()=>{
      await post('/analyze')
      await until(async()=>{
        const {tasks}=await client(base+'/status')
        return tasks.some(t=>t.dispatchStatus==='DISPATCH_ERROR') && tasks.every(t=>t.attempt===0)
      },30000)
      record.dispatch='DISPATCH_ERROR'
    })
  }else if(mode==='vector'){
    const search=()=>client(base+'/search?q='+encodeURIComponent('线程池'))
    await outage('qdrant',async()=>{
      await post('/analyze')
      await stage('WAIT_CONFIRM')
      const r=await search()
      assert(r.degraded && r.hits.length>0)
      record.sqlHits=r.hits.length
      await until(()=>db("SELECT COUNT(*) FROM sub_task WHERE project_id="+id+" AND error_code='INDEX_RETRY'")!=='0')
    })
    await until(async()=>{const r=await search();return !r.degraded && r.hits.length>0})
    record.vectorRestored=true
  }else await post('/analyze')
  const draft=await stage('WAIT_CONFIRM')
  if(mode==='redelivery'){
    const task=draft.tasks.find(t=>t.type==='PARSE')
    mark()
    const result=docker(['exec','sfm13-broker-1','sh','mqadmin','sendMessage','-n','namesrv:9876',
      '-t','StudyForgeM13fault_Tasks','-p',JSON.stringify({id:task.id,version:task.version})])
    if(!result.includes('SEND_OK'))throw Error('mqadmin '+result.slice(-220))
    record.sent='SEND_OK'
    await wait(3500)
    const observed=(await client(base+'/status')).tasks.find(t=>t.id===task.id)
    assert.equal(observed.attempt,1)
    record.attemptsAfter=observed.attempt
  }
  const revision=(await client(base+'/outline')).plan.revision
  if(mode==='race'){
    mark()
    const replies=await Promise.all(Array.from({length:12},()=>post('/confirm',{revision})))
    record.confirmations=replies.length
    assert.equal(new Set(replies.map(r=>r.version)).size,1)
  }else await post('/confirm',{revision})
  if(mode==='reviewCrash'||mode==='objectCrash'){
    await until(()=>blocked)
    await stop(app)
    blocked.destroy()
    if(mode==='objectCrash'){
      const key=db("SELECT object_key FROM object_intent WHERE project_id="+id+" AND status='OPEN'")
      assert(key.includes('/exports/'))
      assert((await files()).some(f=>f.endsWith(key.split('/').pop())))
      assert.equal(db("SELECT COUNT(*) FROM export_file WHERE project_id="+id),'0')
      record.unpublishedObject=true
      assert.equal(db("UPDATE object_intent SET due_at=UTC_TIMESTAMP(3) WHERE project_id="+id+" AND status='OPEN'; SELECT ROW_COUNT()"),'1')
    }else{
      record.saved=Number(db("SELECT COUNT(*) FROM review_checkpoint WHERE project_id="+id+" AND operation='QUESTION'"))
      assert.equal(record.saved,6)
    }
    await boot()
    record.rebootMs=tick()-at
    client=await login(account,false)
  }
  if(mode==='stuck'){
    await until(()=>blocked)
    db('UPDATE project SET deadline_at=UTC_TIMESTAMP(3) WHERE id='+id)
    await stage('FAILED')
    const failure=(await client(base+'/failures'))[0]
    record.failure=failure.code
    assert.equal(failure.code,'DEADLINE_EXCEEDED')
    assert.equal(db('SELECT COUNT(*) FROM export_file WHERE project_id='+id),'0')
    await post('/tasks/'+failure.taskId+'/retry')
  }
  const done=await stage('COMPLETED')
  record.elapsedMs=tick()-start
  record.fromInjectionMs=tick()-at
  if(mode!=='control')assert(wasInjected)
  const {exportId,usage,quality}=await client(base+'/outline')
  const {pack}=await client(base+'/artifacts')
  const zip=await client(base+'/exports/'+exportId)
  assert.equal(zip.toString('ascii',0,2),'PK')
  assert.equal(pack.questions.length,8)
  assert.equal(quality.quiz.covered,8)
  record.questions=pack.questions.length
  record.zipBytes=zip.length
  record.questionHash=sha(pack.questions)
  record.qualityHash=sha(quality)
  record.attempts=done.tasks.map(t=>[t.type,t.attempt])
  record.calls=calls
  record.budget={calls:usage.calls,tokens:usage.tokens,codes:usage.events.map(e=>e.code)}
  const ok=calls.filter(e=>e.result==='ok')
  record.repeatedSuccess=ok.length-new Set(ok.map(e=>e.role+e.key)).size
  assert.equal(record.repeatedSuccess,0)
  assert.equal(usage.calls,calls.length)
  assert.equal(ok.filter(e=>e.role==='CRITIC').length,8)
  if(mode==='invalid'||mode==='timeout')assert(record.budget.codes.includes(mode==='invalid'?'INVALID_JSON':'TIMEOUT'))
  if(mode==='race'||mode==='redelivery')assert(done.tasks.every(t=>t.attempt===1))
  await until(()=>db(`SELECT COUNT(*) FROM sub_task WHERE project_id=${id} AND status<>'SUCCEEDED'`)==='0')
  await until(()=>db('SELECT COUNT(*) FROM object_intent WHERE project_id='+id)==='0')
  const keys=await files()
  const refs=db('SELECT object_key FROM document WHERE project_id='+id+' UNION ALL SELECT object_key FROM export_file WHERE project_id='+id).split('\n')
  assert.equal(keys.length,4)
  assert.equal(refs.length,4)
  assert(refs.every(k=>keys.some(f=>f.endsWith(k.split('/').pop()))))
  record.audit=db(`SELECT (SELECT COUNT(*) FROM document WHERE project_id=${id}),
    (SELECT COUNT(*) FROM export_file WHERE project_id=${id}),
    (SELECT COUNT(*) FROM review_checkpoint WHERE project_id=${id}),
    (SELECT COUNT(*) FROM object_intent WHERE project_id=${id})`).split('\t').map(Number)
  assert.deepEqual(record.audit,[3,1,0,0])
  record.objects=keys.length
  record.auditedMs=tick()-start
  record.after=await counters()
  console.log('verified',mode,record.fromInjectionMs,record.calls.length,record.audit)
  results.push(record)
  write('runs/faults',results)
}
const cases=['control','race','redelivery','invalid','timeout','stuck','vector','redis','broker','reviewCrash','objectCrash']
;(async()=>{
  fs.mkdirSync(__dirname+'/runs',{recursive:true})
  const resume=process.argv.includes('--resume')
  if(resume)results.push(...require('./runs/faults.json'))
  else sql("CREATE DATABASE sfm13fault CHARACTER SET utf8mb4; GRANT ALL ON sfm13fault.* TO 'studyforge'@'%'")
  model.listen(modelPort,'127.0.0.1')
  proxy.listen(19192,'127.0.0.1')
  try{
    await boot()
    for(const name of cases)if(!results.some(r=>r.mode===name))await run(name)
    for(const r of results){
      assert.equal(r.questionHash,results[0].questionHash)
      assert.equal(r.qualityHash,results[0].qualityHash)
    }
  } finally {
    await stop(app)
    for(const listener of [model,proxy]){listener.close();listener.closeAllConnections()}
  }
})().catch(e=>{console.error(e.stack);process.exitCode=1})
