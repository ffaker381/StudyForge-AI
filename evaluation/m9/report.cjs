const assert = require('node:assert/strict')
const fs = require('node:fs')
const path = require('node:path')
const percentile = (values, n) => values.slice().sort((a,b)=>a-b)[Math.ceil(values.length*n/100)-1]
const sum = (values,key) => values.reduce((n,item)=>n+item[key],0)
const rows = [], resources = []
for (const label of ['before','after','qwen']) {
  const run = JSON.parse(fs.readFileSync(path.join(__dirname,'runs',label+'.json')))
  assert.equal(run.label,label)
  const all=[]
  for (const g of run.groups) {
    const ok = g.records.filter(r=>!r.error)
    const ms = ok.map(r=>r.ms)
    assert.equal(g.n,g.records.length)
    assert.equal(g.n-g.errors,ok.length)
    for(const p of [50,95]) assert.equal(percentile(ms,p),g['p'+p])
    const queue = ok.flatMap(r=>r.queueUpperMs || []).map(e=>e[2])
    assert(queue.every(t=>Number.isFinite(t) && t>=0))
    const pair = queue.length ? [50,95].map(p=>percentile(queue,p)).join(' / ') : '—'
    rows.push([label,g.kind,g.concurrency,g.n,g.okPerSec,g.p50,g.p95,
      (100*g.errors/g.n).toFixed(1)+'%',pair])
    if(g.kind==='package'){
      assert(ok.every(r=>r.questions===8 && r.zipBytes>0))
      all.push(...ok)
    }
  }
  resources.push([label,Math.max(...run.heapMiB),run.dbEnd.slowCount-run.dbStart.slowCount,
    run.dbEnd.over100msDigests-run.dbStart.over100msDigests,
    run.dbApiEnd ? run.dbApiEnd.statements-run.dbApiStart.statements : '—',
    all.length,sum(all,'calls'),sum(all,'tokens')])
}
function table(columns,data){
  for(const row of [columns, columns.map(()=> '---'),...data])console.log('| '+row.join(' | ')+' |')
  console.log()
}
table(['模式','对象','并发','样本','成功数/s','P50 ms','P95 ms','错误率','排队上界 P50 / P95 ms'],rows)
table(['模式','堆峰值 MiB','慢查询增量','≥100ms 摘要增量','接口窗口语句增量','包数','调用','Token'],resources)
