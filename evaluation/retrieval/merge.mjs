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
  relation:{enum:['等价','互补','版本不同','冲突','无关']}
}})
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

const rows=fs.readFileSync('evaluation/retrieval/pairs.tsv','utf8').trim().split(/\r?\n/)
const results=[]
for(const [i,row] of rows.entries()){
  const [,a,b]=row.split('\t')
  const pair=routes.pairs[i]
  const candidate=pair.rules || pair.cosine>=0.80
  const decision=candidate?await call('比较两条资料的关系。若版本号不同选版本不同，同条件下数值不同或含义相反选冲突。仅当同条件下含义完全一致才选等价。相同主题不同信息选互补。其余选无关。\n甲：'+a+'\n乙：'+b):null
  results.push({...pair,candidate,decision,semantic:decision?.value?.relation==='等价'})
}
fs.writeFileSync('server/target/m6-merge.json',JSON.stringify(results,null,2))
await context.dispose()
await model.dispose()
await llama.dispose()
