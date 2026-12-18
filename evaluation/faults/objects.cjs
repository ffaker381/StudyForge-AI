// Read-only inventory of test buckets. No object keys, content or credentials in the report.
const {sql,docker,write}=require('./lab.cjs')
const assert=require('node:assert/strict')
const results=[]
const mc=(command,input)=>docker(['exec','-i','sfm13-minio-1','sh','-c',
  'mc alias set local http://127.0.0.1:9000 "$MINIO_ROOT_USER" "$MINIO_ROOT_PASSWORD" >/dev/null && '+command],input)
for(const [bucket,db,where] of [['after','studyforge','project_id<=22'],['qwen','studyforge','project_id>22'],['fault','sfm13fault','1=1']]){
  const rows=sql(`USE ${db};
    SELECT object_key,LOWER(HEX(sha256)),byte_size FROM document WHERE ${where}
    UNION ALL SELECT object_key,LOWER(HEX(sha256)),size_bytes FROM export_file WHERE ${where}`).split('\n').map(r=>r.split('\t'))
  const listed=mc('mc ls --recursive --json local/sfm13-'+bucket+'/').split('\n').map(r=>JSON.parse(r))
  const sizes=new Map(listed.map(f=>[f.key,f.size]))
  assert.equal(sizes.size,rows.length)
  const keys=rows.map(([k,hash,size])=>{
    assert(/^\d+\/(source|exports)\/[a-f0-9-]+(\.zip)?$/.test(k))
    assert.equal(sizes.get(k),Number(size))
    return k
  })
  assert.equal(new Set(keys).size,sizes.size)
  const hashes=mc('while read -r k; do mc cat "local/sfm13-'+bucket+'/$k" | sha256sum; done',keys.join('\n')+'\n').split('\n')
  assert.equal(hashes.length,keys.length)
  rows.forEach((r,i)=>assert.equal(r[1],hashes[i].split(' ')[0]))
  const projects=new Set(keys.map(k=>k.split('/')[0]))
  for(const p of projects){
    assert.equal(keys.filter(k=>k.startsWith(p+'/source/')).length,3)
    assert.equal(keys.filter(k=>k.startsWith(p+'/exports/')).length,1)
  }
  results.push({bucket,projects:projects.size,listed:listed.length,referenced:rows.length,verifiedSha256:hashes.length})
}
write('runs/objects',results)
console.table(results)
