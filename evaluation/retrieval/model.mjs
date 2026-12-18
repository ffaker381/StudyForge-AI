// From repository root after the MySQL + Qdrant tests. Only the synthetic fixtures are read.
import fs from 'node:fs'
import path from 'node:path'
import {createRequire} from 'node:module'
import {pathToFileURL} from 'node:url'
const require=createRequire(path.resolve('.local/package.json'))
const {getLlama,LlamaChatSession}=await import(pathToFileURL(require.resolve('node-llama-cpp')))
const routes=JSON.parse(fs.readFileSync('server/target/m6-routes.json','utf8'))
const llama=await getLlama({build:'never'})
const model=await llama.loadModel({modelPath:path.resolve('.local/model.gguf')})
const context=await model.createContext({contextSize:2048,sequences:1})
const sequence=context.getSequence()
const grammar=await llama.createGrammarForJsonSchema({type:'object',properties:{
  stem:{type:'string'},options:{type:'array',items:{type:'string'},minItems:4,maxItems:4},
  answer:{enum:['A','B','C','D']},quote:{type:'string'}
}})
const judgeGrammar=await llama.createGrammarForJsonSchema({type:'object',properties:{answer:{enum:['A','B','C','D','无法确定','多解']}}})
const labels=['缓存命中','过期时间','缓存穿透','缓存击穿','缓存雪崩','主动失效','生产者','消费者','消息积压','幂等消费']
const development=process.argv.includes('--dev')
const results=[]
const tokens=text=>model.tokenize(text).length
for(const q of routes.queries) for(const m of Object.values(q.methods)) m.tokens=tokens(m.context.join('\n'))
async function call(prompt,schema=grammar) {
  await sequence.clearHistory()
  const session=new LlamaChatSession({contextSequence:sequence,autoDisposeSequence:false,
    systemPrompt:'你是严谨的出题老师。只依据资料回答，输出 JSON。'})
  const before=sequence.tokenMeter.getState()
  const start=performance.now()
  const output=await session.prompt(prompt,{grammar:schema,temperature:0,seed:42,maxTokens:220})
  const meter=sequence.tokenMeter.diff(before)
  session.dispose({disposeSequence:false})
  let value=null
  try {value=JSON.parse(output)} catch {}
  return {value,ms:Math.round(performance.now()-start),tokens:meter.usedInputTokens+meter.usedOutputTokens}
}
for(const i of (development?[1,2,4,6,8,9]:[0,3,5,7])) {
  const query=routes.queries[i], topic=labels[i]
  const generate=(docs,why='')=>call((development?'':'题干必须是完整的疑问句，例如“根据资料，下列哪项最准确地描述了日志归档？”选项为四个不同的解释，不带编号，只有一个与资料一致。')+'请围绕“'+topic+'”出一道中文单选题。stem 为题干，options 为四个不同选项，只有一项正确，answer 是正确选项字母，quote 必须逐字摘录依据。'+why+'\n资料\n'+docs.join('\n'))
  const direct=await generate(routes.corpus)
  const rag=await generate(query.methods.bound.context.slice(0,3))
  async function check(item) {
    const q=item.value
    if(!development && q && (/^[\p{Script=Han}a-z0-9]{1,5}$/iu.test(q.stem.trim()) ||
      new Set(q.options.map(o=>o.normalize('NFKC').toLowerCase().replace(/\s/g,'').replace(/^[a-d][.、:)]/,''))).size!==4))
      return {pass:false,reason:'题干或选项不合格',tokens:0,ms:0}
    if(!q?.quote || !query.gold.includes(q.quote) || new Set(q.options).size!==4)
      return {pass:false,reason:'引用或选项无效',tokens:0,ms:0}
    const judge=await call('请独立作答，多个选项成立选多解，证据不足选无法确定。\n原文：'+query.gold+'\n'+q.stem+'\n'+q.options.map((o,i)=>'ABCD'[i]+'. '+o).join('\n'),judgeGrammar)
    const pass=judge.value?.answer===q.answer
    return {...judge,pass,reason:pass?null:'盲答不一致'}
  }
  const review=await check(rag)
  const repair=review.pass?null:await generate([query.gold],'上次'+review.reason+'。请重写，quote 必须是完整原句。')
  const recheck=repair?await check(repair):null
  results.push({topic,gold:query.gold,direct,rag,review,repair,recheck})
  console.log(topic,review.pass,recheck?.pass)
}
const data={model:'Qwen2.5-1.5B-Instruct Q4_K_M',gpu:llama.gpu,prompt:development?'m6-v1':'m6-v2',results,...routes}
fs.writeFileSync('server/target/m6-results.json',JSON.stringify(data,null,2))
await context.dispose()
await model.dispose()
await llama.dispose()
