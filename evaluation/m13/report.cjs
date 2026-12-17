// Offline verification. Input is the checked-in sanitized evidence only.
const assert=require('node:assert/strict')
const read=name=>require('./runs/'+name+'.json')
const sum=(arr,fn)=>arr.reduce((a,r)=>a+fn(r),0)
const q=(arr,p)=>[...arr].sort((a,b)=>a-b)[Math.ceil(arr.length*p/100)-1]
const checks=read('checks')
assert.deepEqual(Object.keys(checks).sort(),['h2','mysql'])
for(const [label,rows] of Object.entries(checks)){
  const tests=sum(rows,r=>r.tests),skip=sum(rows,r=>r.skipped)
  assert.equal(sum(rows,r=>r.errors+r.failures),0)
  assert.equal(tests,91)
  assert.equal(skip,label==='h2'?3:0)
  console.log(label,tests-skip,'passed,',skip,'skipped')
}
const totals=read('consistency')
for(const label of ['after','qwen']){
  const run=read(label),audit=read(label+'-audit')
  const baseline=require('../m9/runs/'+label+'.json')
  assert.deepEqual(run.groups.map(g=>[g.kind,g.concurrency,g.n]),baseline.groups.map(g=>[g.kind,g.concurrency,g.n]))
  const packs=[]
  for(const [i,g] of run.groups.entries()){
    const ms=g.records.map(r=>r.ms)
    assert.equal(g.n,ms.length)
    assert.equal(g.errors,0)
    assert(g.records.every(r=>!r.error))
    assert(ms.every(x=>x>0))
    assert.equal(g.p50,q(ms,50))
    assert.equal(g.p95,q(ms,95))
    assert(Math.abs(g.okPerSec-g.n*1000/g.elapsedMs)<0.02)
    if(g.kind==='package')packs.push(...g.records)
    const queue=g.records.flatMap(r=>(r.queueUpperMs||[]).map(x=>x[2]))
    console.log(label,g.kind,g.concurrency,g.n,g.p50,g.p95,g.okPerSec,'M9 P95',baseline.groups[i].p95,'queue P95',q(queue,95)??'-')
  }
  assert(packs.every(x=>x.questions===8 && x.zipBytes>0))
  const calls=sum(packs,r=>r.calls)
  assert.equal(sum(audit.metrics.filter(m=>m.startsWith('studyforge_model_call_seconds_count')),m=>Number(m.split(' ').at(-1))),calls+(run.warmup?.calls??0))
  const n=label==='after'?22:25
  assert.deepEqual([audit.projects,audit.completed,audit.documents,audit.exports,audit.distinctProjects,audit.intents],[n,n,3*n,n,n,0])
  console.log(label,'calls',calls,'tokens',sum(packs,r=>r.tokens),'heap MiB',Math.max(...run.heapMiB))
}
const faults=read('faults')
assert.deepEqual(faults.map(x=>x.mode),['control','race','redelivery','invalid','timeout','stuck','vector','redis','broker','reviewCrash','objectCrash'])
for(const r of faults){
  const ok=r.calls.filter(c=>c.result==='ok')
  assert.equal(ok.length,11)
  assert.equal(new Set(ok.map(c=>c.role+c.key)).size,ok.length)
  assert.equal(ok.filter(c=>c.role==='CRITIC').length,8)
  assert.equal(r.calls.length,r.budget.calls)
  assert.equal(r.calls.length,['invalid','timeout','stuck','reviewCrash'].includes(r.mode)?12:11)
  assert.equal(r.questionHash,faults[0].questionHash)
  assert.equal(r.qualityHash,faults[0].qualityHash)
  assert.deepEqual(r.audit,[3,1,0,0])
  assert(r.objects===4 && r.questions===8 && r.zipBytes>0 && r.repeatedSuccess===0)
  const [name,code,reason]=[r.mode,({invalid:'INVALID_JSON',timeout:'TIMEOUT',stuck:'INTERRUPTED'})[r.mode],
    ({invalid:'MODEL',timeout:'MODEL',stuck:'DEADLINE_EXCEEDED',reviewCrash:'LEASE_EXPIRED',objectCrash:'LEASE_EXPIRED'})[r.mode]]
  if(code)assert(r.budget.codes.includes(code))
  if(reason){
    assert(r.after.some(m=>m.includes('task_failures_total')&&m.includes('reason="'+reason+'"')&&!r.before.includes(m)))
    assert(r.attempts.some(([type,n])=>type===(name==='objectCrash'?'EXPORT':'VALIDATE')&&n===2))
  }else assert(r.attempts.every(([,n])=>n===1))
  if(name==='race')assert.equal(r.confirmations,12)
  if(name==='redelivery')assert(r.sent==='SEND_OK'&&r.attemptsAfter===1)
  if(name==='vector')assert(r.sqlHits>0&&r.vectorRestored)
  if(['broker','redis'].includes(name))assert.equal(r.dispatch,'DISPATCH_ERROR')
  if(name==='reviewCrash')assert.equal(r.saved,6)
  if(name==='objectCrash')assert(r.unpublishedObject)
  console.log(name,r.fromInjectionMs,r.calls.length,r.repeatedSuccess)
}
const objects=read('objects')
assert.deepEqual(objects.map(r=>r.projects),[22,3,11])
for(const r of objects){
  assert(r.listed===r.projects*4 && r.listed===r.referenced && r.listed===r.verifiedSha256)
  const t=totals[r.bucket]
  assert(t.unfinished===0 && t.quiz_questions===r.projects*8 && t.document_chunks>0 && t.knowledge_claims>0)
}
assert.equal(totals.consumer.length,4)
assert.equal(totals.beforeDrain.length,4)
assert.deepEqual(totals.attemptsExportsCalls.slice(1),[faults.length,sum(faults,r=>r.calls.length)])
assert.equal(totals.events['code=LEASE_EXPIRED'],2)
assert.equal(totals.events['code=DEADLINE_EXCEEDED'],1)
assert(totals.events['Vector service unavailable']>0)
assert(totals.consumer.every(x=>x.diff===0&&x.broker===x.consumed))
assert.deepEqual(totals.attemptsExportsCalls,totals.afterDrain)
console.log('Verified',sum(objects,r=>r.verifiedSha256),'objects. Remaining broker lag',sum(totals.consumer,r=>r.diff))
