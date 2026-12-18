const {server,stop,start,ready,metrics,write,sql,until,env}=require('./lab.cjs')
const {spawn}=require('node:child_process')
const {once}=require('node:events')
const assert=require('node:assert/strict')
async function run(label){
  let model,app
  const qwen=label==='qwen'
  try {
    if(qwen){
      model=start('node',['scripts/qwen.mjs'],{},'adapter',process.cwd())
      await ready(model,'http://127.0.0.1:19107/health')
    }
    app=await server(label,qwen?{MODEL_MODE:'openai',MODEL_NAME:'Qwen3-4B-Instruct-2507-Q4_K_M',
      MODEL_TIMEOUT_SECONDS:'120',MODEL_BASE_URL:'http://127.0.0.1:19107/v1'}:{})
    const before=Number(sql('SELECT COUNT(*) FROM project'))
    const load=spawn('node',['evaluation/performance/load.cjs',label,String(app.pid),'sfm13'],
      {windowsHide:true,env,stdio:'inherit'})
    const [rc]=await once(load,'exit')
    await until(()=>sql("SELECT COUNT(*) FROM sub_task WHERE status IN ('PENDING','RETRY_WAIT','RUNNING')")==='0')
    const [projects,completed,documents,exports,distinctProjects,intents]=sql(`SELECT COUNT(*),
      SUM(status='COMPLETED'),(SELECT COUNT(*) FROM document),(SELECT COUNT(*) FROM export_file),
      (SELECT COUNT(DISTINCT project_id) FROM export_file),(SELECT COUNT(*) FROM object_intent) FROM project`).split('\t').map(Number)
    write('runs/'+label+'-audit',{before,projects,completed,documents,exports,distinctProjects,intents,metrics:await metrics()})
    assert.equal(rc,0)
    assert.deepEqual([projects,completed,documents,exports,distinctProjects,intents],
      [before+(qwen?3:22),projects,3*projects,projects,projects,0])
  } finally {await stop(app);await stop(model)}
}
;(async()=>{
  for(const label of ['after','qwen'])if(!process.argv[2]||process.argv[2]===label)await run(label)
})().catch(e=>{console.error(e.message);process.exitCode=1})
