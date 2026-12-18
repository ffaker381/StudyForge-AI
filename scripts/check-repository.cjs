// Repository root, with Git and unzip (Windows uses tar) on PATH. Does not examine ignored local data.
const fs = require('node:fs')
const {execFileSync} = require('node:child_process')
const assert = require('node:assert/strict')
const path = require('node:path')
const run = (binary,args) => execFileSync(binary,args,{encoding:'utf8',windowsHide:true})
const files = [...new Set(run('git',['ls-files','-co','--exclude-standard','-z']).split('\0').filter(f=>f && fs.existsSync(f)))]
assert(files.includes('server/pom.xml') && files.includes('.env.example'))
const counts={files:files.length,mainJava:0,server:0,tests:0,client:0,tools:0,tables:0,sampleZips:0}
function checkText(name,body){
  assert(!/-----BEGIN (?:\w+ )?PRIVATE KEY-----|\bsk-[A-Za-z0-9_-]{25,}|^(?:METRICS_TOKEN|MODEL_API_KEY|MYSQL_(?:ROOT_)?PASSWORD|MINIO_ROOT_PASSWORD)=(?!请替换为本机随机字符串$)[^\s$]+/m.test(body),name)
}
for (const file of files){
  assert(!/(^|\/)(?:\.local|node_modules|target|dist|\.idea|\.vscode|__pycache__|\.env(?!\.example$)[^/]*)(\/|$)|\.(?:gguf|onnx|safetensors|bin|jar|class|log|pem|key|pfx|tsbuildinfo)$/i.test(file),file)
  if(file.endsWith('.zip')){
    assert(file.startsWith('evaluation/sample/'))
    const archive = list => process.platform === 'win32'
      ? run('tar',[list ? '-tf' : '-xOf',file])
      : run('unzip',[list ? '-Z1' : '-p',file])
    const entries = archive(true).trim().split(/\r?\n/)
    assert(entries.length && entries.every(f=>['quiz.html','handbook.md','report.md'].includes(f)),file)
    checkText(file,archive(false))
    counts.sampleZips++
    continue
  }
  if(/\.(png|pdf)$/.test(file)){
    assert(/^evaluation\/(sample\/StudyForge-[^/]+\.pdf|ui\/images\/[^/]+\.png)$/.test(file),file)
    continue
  }
  const body=fs.readFileSync(file,'utf8')
  assert(!body.includes('\0'),file)
  checkText(file,body)
  const n=body.split(/\r?\n/).filter(line=>line.trim()).length
  if(file.startsWith('server/src/main/') && file.endsWith('.java'))counts.mainJava++
  if(file.startsWith('server/src/main/') && file.endsWith('.sql'))counts.tables+=(body.match(/^CREATE TABLE /gm)||[]).length
  if(file.startsWith('server/src/main/'))counts.server+=n
  if(file.startsWith('server/src/test/'))counts.tests+=n
  if(file.startsWith('client/src/'))counts.client+=n
  if(/^(evaluation|scripts)\/.*\.[mc]js$/.test(file))counts.tools+=n
  if(file.endsWith('.md')){
    for(const [,href] of body.matchAll(/\]\(([^)]+)\)/g)){
      if(/^(https?:|#)/.test(href)) continue
      const target=path.posix.normalize(path.posix.join(path.posix.dirname(file),href.split('#')[0]))
      assert(files.some(f=>f===target || f.startsWith(target.replace(/\/?$/,'/'))),file+' -> '+href)
    }
  }
}
counts.sourceLines=counts.server+counts.tests+counts.client
assert.equal(counts.tables,15)
console.log(JSON.stringify(counts,null,2))
