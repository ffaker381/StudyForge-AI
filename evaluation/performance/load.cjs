// Run from repository root. Dedicated local benchmark stack only.
const fs = require('node:fs')
const {spawn,execFileSync} = require('node:child_process')
const assert = require('node:assert/strict')
const {randomUUID} = require('node:crypto')
const [label,pid,stack] = process.argv.slice(2)
assert(['before','after','qwen'].includes(label) && /^\d+$/.test(pid) && /^(?:sfm9[a-z]*|sfm13)$/.test(stack))
const real = label === 'qwen'
const now = () => performance.now()
const round = n => Math.round(n * 100) / 100
const wait = ms => new Promise(r=>setTimeout(r,ms))
const raw = {label, date:new Date().toISOString(), heapMiB:[], groups:[]}
const dir = stack==='sfm13'?'evaluation/faults/runs/':'evaluation/performance/runs/'
fs.mkdirSync(dir,{recursive:true})
function sql() {
  // Only aggregates leave the test container. Use a dedicated Compose MySQL.
  const input = `SELECT @@long_query_time;
    SHOW GLOBAL STATUS LIKE 'Slow_queries';
    SELECT COUNT(*),COALESCE(SUM(COUNT_STAR),0),ROUND(MAX(MAX_TIMER_WAIT)/1e9,3),
      COALESCE(SUM(IF(MAX_TIMER_WAIT>=1e11,1,0)),0)
      FROM performance_schema.events_statements_summary_by_digest WHERE schema_name=DATABASE();`
  const [slowSeconds,,slowCount,digests,statements,maxMs,over100msDigests] =
    execFileSync('docker',['compose','-p',stack,'exec','-T','mysql','sh','-c',
      'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot -N -B "$MYSQL_DATABASE"'],
      {input,windowsHide:true,encoding:'utf8'}).trim().split(/\s+/).map(Number)
  assert(digests>0)
  return {slowSeconds,slowCount,digests,statements,maxMs,over100msDigests}
}
async function session(){
  let cookie='', csrf=''
  async function call(path,data,method=data?'POST':'GET'){
    const headers = {cookie,'X-CSRF-TOKEN':csrf}
    if(data && data.constructor===Object){
      headers['Content-Type']='application/json'
      data=JSON.stringify(data)
    }
    const r=await fetch('http://127.0.0.1:19109/api/v1'+path,{method,headers,body:data,signal:AbortSignal.timeout(30000)})
    for(const c of r.headers.getSetCookie()) if(c.startsWith('SF_SESSION=')) cookie=c.split(';')[0]
    if(!r.ok) throw Error('HTTP '+r.status)
    if(r.status===204)return
    if(path.includes('/exports/'))return Buffer.from(await r.arrayBuffer())
    return r.json()
  }
  const account={username:'bench'+randomUUID().replaceAll('-','').slice(0,15),password:randomUUID()}
  csrf=(await call('/auth/session')).csrf
  await call('/auth/register',account)
  await call('/auth/login',new URLSearchParams(account))
  csrf=(await call('/auth/session')).csrf
  return call
}
async function generate(call){
  const t=now()
  const {id}=await call('/projects',{title:'Java 并发面试复习',goal:'面向 Java 后端面试，按线程池与异步协作分成两章，每章四个考点。',
    options:{targetWords:1200,questionCount:8,quiz:true,handbook:true}})
  const path='/projects/'+id
  const docs='evaluation/local-model/java/'
  for(const f of fs.readdirSync(docs).sort().slice(0,3)){
    const form=new FormData()
    form.append('file',new Blob([fs.readFileSync(docs+f)],{type:'text/plain'}),f)
    const config=await call(path+'/documents',form)
    assert.equal(Boolean(config.remote),real)
    if(real)assert(config.loopback && config.model==='Qwen3-4B-Instruct-2507-Q4_K_M')
  }
  const queue=new Map()
  async function until(expected){
    while(now()-t<600000){
      const state=await call(path+'/status')
      for(const u of state.tasks){
        if(['RUNNING','SUCCEEDED'].includes(u.status) && !queue.has(u.id)){
          const ts=x=>Date.parse(x+'Z')
          queue.set(u.id,[u.type,u.status,ts(u.updatedAt)-ts(u.createdAt)])
        }
      }
      if(state.status===expected)return
      if(['FAILED','CANCELED','PARTIAL_SUCCESS'].includes(state.status))throw Error(state.status)
      await wait(150)
    }
    throw Error('Timeout')
  }
  await call(path+'/analyze',null,'POST')
  await until('WAIT_CONFIRM')
  const analyzeMs=round(now()-t)
  const first=await call(path+'/outline')
  await call(path+'/confirm',{revision:first.revision})
  await until('COMPLETED')
  const {usage,exportId,model}=await call(path+'/outline')
  const {pack}=await call(path+'/artifacts')
  assert.equal(pack.questions.length,8)
  const zip=await call(path+'/exports/'+exportId)
  assert.equal(zip.toString('ascii',0,2),'PK')
  return {path,record:{ms:round(now()-t),analyzeMs,model,calls:usage.calls,tokens:usage.tokens,
    questions:pack.questions.length,zipBytes:zip.length,queueUpperMs:[...queue.values()]}}
}
function summarize(kind,concurrency,elapsed,records){
  const sorted=records.filter(x=>!x.error).map(x=>x.ms).sort((a,b)=>a-b)
  const p=n=>sorted[Math.ceil(sorted.length*n/100)-1]
  const summary={kind,concurrency,n:records.length,errors:records.length-sorted.length,
    elapsedMs:round(elapsed),okPerSec:Math.round(sorted.length*1e6/elapsed)/1000,p50:p(50),p95:p(95)}
  console.log(summary)
  raw.groups.push({...summary,records})
}
async function run(){
  const user=await session()
  raw.dbStart=sql()
  if(!real){
    const {path,record}=await generate(user)
    raw.warmup=record
    const read=async()=>assert.equal((await user(path+'/status')).status,'COMPLETED')
    for(let i=0;i<80;i++)await read()
    raw.dbApiStart=sql()
    for(const c of [1,4,8]){
      const records=[], start=now()
      await Promise.all(Array.from({length:c},async()=>{
        for(let i=0;i<400/c;i++){
          const t=now()
          try{await read();records.push({ms:round(now()-t)})}
          catch(e){records.push({error:e.message})}
        }
      }))
      summarize('status',c,now()-start,records)
    }
    raw.dbApiEnd=sql()
  }
  for(const c of real?[1,2]:[1,2,4]){
    const records=[]
    let elapsed=0
    for(let i=0;i<(real?1:3);i++){
      const sessions=await Promise.all(Array.from({length:c},session))
      const t=now()
      await Promise.all(sessions.map(async call=>{
        try{records.push((await generate(call)).record)}
        catch(e){console.error(e.message);records.push({error:e.message})}
      }))
      elapsed+=now()-t
    }
    summarize('package',c,elapsed,records)
  }
  raw.dbEnd=sql()
  assert(raw.heapMiB.length && !raw.groups.some(g=>g.errors))
}
const monitor=spawn('jstat',['-gc',pid,'1000'],{windowsHide:true})
require('node:readline').createInterface({input:monitor.stdout}).on('line',line=>{
  const v=line.trim().split(/\s+/).map(Number)
  if(Number.isFinite(v[7]))raw.heapMiB.push(round((v[2]+v[3]+v[5]+v[7])/1024))
})
run().catch(err=>{console.error(err);process.exitCode=1}).finally(()=>{
  monitor.kill()
  fs.writeFileSync(dir+label+'.json',JSON.stringify(raw,null,2)+'\n')
})
