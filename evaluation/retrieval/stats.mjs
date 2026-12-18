import fs from 'node:fs'
const read=name=>JSON.parse(fs.readFileSync(new URL(name,import.meta.url),'utf8'))
const {queries,results}=read('results.json')
const pairs=read('merge.json')
const sum=a=>a.reduce((n,x)=>n+x,0)
const mean=a=>sum(a)/a.length
for (const method of ['exact','vector','rules','semantic']) {
  const gold=pairs.filter(p=>p.label==='EQUIVALENT')
  const tp=gold.filter(p=>p[method]).length
  const predictions=pairs.filter(p=>p[method]).length
  console.log(method,{precision:tp/predictions,recall:tp/gold.length,f1:2*tp/(predictions+gold.length),
    falsePositives:pairs.flatMap((p,i)=>p[method]&&p.label!=='EQUIVALENT'?[i+1]:[])})
}
console.log('merge tokens / 100 pairs',100*mean(pairs.map(p=>p.decision?.tokens||0)))
for(const method of ['keywords','vector','rrf','bound']){
  const rows=queries.map(q=>q.methods[method])
  console.log(method,{recall:mean(rows.map(r=>Number(!!r.rank))),mrr:mean(rows.map(r=>r.rank?1/r.rank:0)),
    p95:rows.map(r=>r.ms).sort((a,b)=>a-b)[Math.ceil(rows.length*.95)-1],tokens:mean(rows.map(r=>r.tokens))})
}
for (const methods of [['direct'],['rag'],['rag','review'],['rag','review','repair','recheck']]) {
  const calls=results.flatMap(r=>methods.map(k=>r[k]).filter(a=>a?.tokens))
  const out=results.map(r=>methods.length===1?r[methods[0]]:r.review.pass?r.rag:methods.length>2&&r.recheck?.pass?r.repair:null)
    .filter(x=>x?.value).map(x=>x.value)
  console.log(methods.at(-1),{calls:calls.length,tokens:sum(calls.map(c=>c.tokens)),ms:sum(calls.map(c=>c.ms)),items:out.length,
    repeatedStems:out.length-new Set(out.map(q=>q.stem)).size,duplicateOptions:out.filter(q=>new Set(q.options).size<4).length})
}
