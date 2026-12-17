// Dedicated local Compose project only. No user service PID is accepted.
const fs=require('node:fs'), path=require('node:path'), assert=require('node:assert/strict')
const {spawn,execFileSync}=require('node:child_process')
const {once}=require('node:events')
const {parseEnv}=require('node:util')
const {randomUUID}=require('node:crypto')
const cold=path.resolve('.local/m13cold')
const cfg=parseEnv(fs.readFileSync(cold+'/.env','utf8'))
assert.equal(cfg.MYSQL_PORT,'13318')
assert.equal(cfg.MINIO_PORT,'19190')
const key=randomUUID()
const env={...process.env,...cfg,SERVER_PORT:'19109',SERVER_ADDRESS:'127.0.0.1',
  MYSQL_HOST:'127.0.0.1',REDIS_HOST:'127.0.0.1',QDRANT_URL:'http://127.0.0.1:16433',
  ROCKETMQ_NAMESRV:'127.0.0.1:9876',MINIO_ENDPOINT:'http://127.0.0.1:19190',
  MINIO_ACCESS_KEY:cfg.MINIO_ROOT_USER,MINIO_SECRET_KEY:cfg.MINIO_ROOT_PASSWORD,MODEL_API_KEY:key}
const wait=ms=>new Promise(r=>setTimeout(r,ms))
async function until(check,ms=90000){
  const end=Date.now()+ms
  while(Date.now()<end){
    const result=await check()
    if(result)return result
    await wait(200)
  }
  throw Error('timeout: '+check.toString().slice(0,115))
}
const docker=(args,input)=>execFileSync('docker',args,{input,cwd:cold,env,windowsHide:true,encoding:'utf8',timeout:60000}).trim()
const compose=(...args)=>docker(['compose','-p','sfm13',...args])
const sql=input=>docker(['exec','-i','sfm13-mysql-1','sh','-c',
  'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot -N -B "$MYSQL_DATABASE"'],input)
assert.equal(docker(['inspect','-f','{{index .Config.Labels "com.docker.compose.project.working_dir"}}','sfm13-mysql-1'])
  .replaceAll('\\','/').toLowerCase(),cold.replaceAll('\\','/').toLowerCase())
function start(cmd,args,extra,file,cwd=cold){
  const fd=fs.openSync('.local/m13-'+file+'.log','a')
  try{return spawn(cmd,args,{env:{...env,...extra},cwd,windowsHide:true,stdio:['ignore',fd,fd]})}
  finally{fs.closeSync(fd)}
}
async function stop(child){
  if(!child || child.exitCode!==null || child.signalCode)return
  const exit=once(child,'exit')
  child.kill('SIGKILL')
  await exit
}
const api='http://127.0.0.1:19109'
async function ready(child,url){
  await until(async()=>{
    if(child.exitCode!==null)throw Error('child exited '+child.exitCode)
    return fetch(url,{signal:AbortSignal.timeout(2000)}).then(r=>r.ok,()=>false)
  })
}
async function metrics(){
  const res=await fetch(api+'/ops/prometheus',{headers:{authorization:'Bearer '+cfg.METRICS_TOKEN}})
  assert.equal(res.status,200)
  const lines=(await res.text()).split('\n').filter(l=>l.startsWith('studyforge_'))
  assert(!lines.some(l=>/traceId|projectId|userId|taskId|filename|prompt=/.test(l)))
  return lines
}
async function server(label,extra={}){
  const child=start('java',['-Xms256m','-Xmx768m','-jar','server/target/studyforge-server-0.1.0-SNAPSHOT.jar'],
    {MODEL_MODE:'stub',MINIO_BUCKET:'sfm13-'+label,TASK_NAMESPACE:'StudyForgeM13'+label,
      QDRANT_PREFIX:'sfm13_'+label+'_',...extra},label)
  try{
    await ready(child,api+'/api/v1/auth/session')
    await metrics()
    assert.equal((await fetch(api+'/ops/prometheus')).status,401)
    return child
  }catch(e){await stop(child);throw e}
}
const write=(name,obj)=>fs.writeFileSync(__dirname+'/'+name+'.json',JSON.stringify(obj,null,2)+'\n')
module.exports={cfg,api,env,wait,until,compose,sql,docker,start,stop,server,metrics,write,ready}
