const {sql,docker,write,server,stop,wait,metrics}=require('./lab.cjs')
const assert=require('node:assert/strict')
const fs=require('node:fs')
async function read(label,collection){
  const rows=[]
  let offset
  do {
    const response=await fetch('http://127.0.0.1:16433/collections/sfm13_'+label+'_'+collection+'/points/scroll',{
      method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({limit:100,offset,
        with_payload:['sourceId','userId','projectId','indexVersion'],with_vector:false})})
    assert(response.ok)
    const {result}=await response.json()
    for(const {payload:p} of result.points)rows.push([p.sourceId,p.userId,p.projectId,p.indexVersion].join('\t'))
    offset=result.next_page_offset
  }while(offset!=null)
  return rows.sort()
}
;(async()=>{
  const stats={}
  for(const [label,db,where] of [['after','studyforge','p.id<=22'],['qwen','studyforge','p.id>22'],['fault','sfm13fault','TRUE']]){
    const query=q=>sql('USE '+db+';'+q)
    const row=stats[label]={}
    for(const [collection,table] of [['document_chunks','document_chunk'],['knowledge_claims','knowledge_claim'],['quiz_questions','artifact']]){
      const expected=query(`SELECT x.id,p.user_id,p.id,x.index_version FROM ${table} x JOIN project p ON x.project_id=p.id
        WHERE ${where} AND x.index_status='INDEXED'`).split('\n').sort()
      const actual=await read(label,collection)
      assert.deepEqual(actual,expected)
      row[collection]=actual.length
    }
    row.tasks=Number(query('SELECT COUNT(*) FROM sub_task t JOIN project p ON p.id=t.project_id WHERE '+where))
    row.unfinished=Number(query("SELECT COUNT(*) FROM sub_task t JOIN project p ON p.id=t.project_id WHERE t.status<>'SUCCEEDED' AND "+where))
    assert.equal(row.unfinished,0)
  }
  function offsets(){
    const progress=docker(['exec','sfm13-broker-1','sh','mqadmin','consumerProgress','-n','namesrv:9876','-g','StudyForgeM13fault_Worker'])
    return progress.split('\n').filter(l=>l.startsWith('StudyForgeM13fault_Tasks')).map(l=>{
      const [queue,broker,consumed,diff]=l.split(/\s+/).slice(2,6).map(Number)
      return {queue,broker,consumed,diff}
    })
  }
  const snapshot=()=>sql(`USE sfm13fault; SELECT SUM(attempt), (SELECT COUNT(*) FROM export_file),
    (SELECT SUM(JSON_EXTRACT(usage_json,'$.calls')) FROM project) FROM sub_task`).split('\t').map(Number)
  stats.beforeDrain=offsets()
  stats.attemptsExportsCalls=snapshot()
  const child=await server('fault',{SPRING_DATASOURCE_URL:'jdbc:mysql://127.0.0.1:13318/sfm13fault?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true&allowPublicKeyRetrieval=true'})
  try{
    for(let i=0;i<4;i++){
      await wait(7500)
      stats.consumer=offsets()
      if(stats.consumer.length===4 && stats.consumer.every(r=>r.diff===0))break
    }
    stats.afterDrain=snapshot()
    assert.deepEqual(stats.attemptsExportsCalls,stats.afterDrain)
    assert(!(await metrics()).some(l=>/^studyforge_(model_call|task_stage)_seconds_count/.test(l)))
  }finally{await stop(child)}
  assert.equal(stats.consumer.length,4)
  assert(stats.consumer.every(r=>r.broker===r.consumed&&r.diff===0))
  const log=fs.readFileSync('.local/m13-fault.log','utf8')
  stats.events={}
  for(const marker of ['Vector service unavailable','dispatch failed type=MQClientException','dispatch failed type=QueryTimeoutException','code=LEASE_EXPIRED','code=DEADLINE_EXCEEDED']){
    stats.events[marker]=log.split(marker).length-1
  }
  write('runs/consistency',stats)
  console.log(stats)
})().catch(e=>{console.error(e.message.slice(0,250));process.exitCode=1})
