// Optional loopback adapter for StudyForge. No API key, source text or model output is logged.
import http from 'node:http'
import {createRequire} from 'node:module'
import {fileURLToPath,pathToFileURL} from 'node:url'
const require=createRequire(new URL('../.local/package.json',import.meta.url))
const {getLlama,LlamaChatSession}=await import(pathToFileURL(require.resolve('node-llama-cpp')))
const key=process.env.MODEL_API_KEY
const modelName='Qwen3-4B-Instruct-2507-Q4_K_M'
if(!key) throw Error('Set a dedicated local MODEL_API_KEY')
const llama=await getLlama({build:'never'})
const model=await llama.loadModel({modelPath:fileURLToPath(new URL('../.local/qwen3-4b.gguf',import.meta.url))})
const context=await model.createContext({contextSize:8192,sequences:1})
const sequence=context.getSequence()
const str={type:'string'},num={type:'integer'},arr=items=>({type:'array',items}),obj=properties=>({type:'object',properties})
const question=obj({id:str,type:{enum:['SHORT','BOOLEAN','SINGLE']},stem:str,options:arr(str),answer:num,explanation:str,evidenceId:str})
const schemas={
  MERGE:obj({votes:arr(obj({id:num,relation:{enum:['EQUIVALENT','CONFLICT','SUPPLEMENT','DIFFERENT_SCOPE','UNRELATED','UNCERTAIN']}}))}),
  REPLAN:obj({assignments:arr(obj({slot:str,evidenceId:str}))}),
  PLANNER:obj({chapters:arr(obj({title:str,focus:str,conceptIds:arr(num)}))}),
  CHAPTER:obj({paragraphs:arr(obj({text:str,evidenceId:str}))}),
  QUIZ:obj({questions:arr(question)}),REPAIR:question,
  CRITIC:obj({support:{enum:['SUPPORTED','CONTRADICTED','INSUFFICIENT']},answers:arr(num),truth:{type:['boolean','null']}})
}
const grammars=new Map()
for(const [role,schema] of Object.entries(schemas)) grammars.set(role,await llama.createGrammarForJsonSchema(schema))
let queue=Promise.resolve(),pending=0
async function infer(body,role,signal){
  signal.throwIfAborted()
  await sequence.clearHistory()
  const [system,user]=body.messages
  const limit=body.max_tokens
  if(model.tokenize(system.content+user.content).length+limit+128>context.contextSize)
    throw Object.assign(Error('context'),{status:413})
  const session=new LlamaChatSession({contextSequence:sequence,autoDisposeSequence:false,systemPrompt:system.content})
  const before=sequence.tokenMeter.getState()
  try {
    const content=await session.prompt(user.content,{grammar:grammars.get(role),temperature:0,seed:42,maxTokens:limit,signal})
    const meter=sequence.tokenMeter.diff(before)
    const usage={prompt_tokens:meter.usedInputTokens,completion_tokens:meter.usedOutputTokens}
    console.log(role,usage.prompt_tokens,usage.completion_tokens)
    return {model:modelName,choices:[{message:{role:'assistant',content}}],usage}
  } finally {session.dispose({disposeSequence:false})}
}
http.createServer(async(req,res)=>{
  const send=(status,data)=>res.writeHead(status,{'Content-Type':'application/json'}).end(JSON.stringify(data))
  if(req.url==='/health' && req.method==='GET') return send(200,{model:modelName,pending})
  if(req.method!=='POST'||req.url!=='/v1/chat/completions') return send(404,{})
  if(req.headers.authorization!=='Bearer '+key)return send(401,{})
  if(pending>=6) return send(429,{})
  const controller=new AbortController()
  res.once('close',()=>{if(!res.writableEnded)controller.abort()})
  try{
    const buffers=[]
    let bytes=0
    for await(const buf of req){if((bytes+=buf.length)>262144)return send(413,{});buffers.push(buf)}
    const body=JSON.parse(Buffer.concat(buffers).toString())
    const role=body.messages?.[0]?.content?.match(/^\[StudyForge m7-v1 (\w+)\]/)?.[1]
    if(!grammars.has(role)||body.model!==modelName||body.messages.length!==2||
       typeof body.messages[1]?.content!=='string'||!Number.isInteger(body.max_tokens)||
       body.max_tokens<1||body.max_tokens>3000) return send(400,{})
    pending++
    const job=queue.then(()=>infer(body,role,controller.signal))
    queue=job.catch(()=>{}).finally(()=>{pending--})
    send(200,await job)
  } catch(e){if(!res.destroyed)send(e.status??(e instanceof SyntaxError?400:500),{})}
}).listen(19107,'127.0.0.1',()=>console.log('StudyForge Qwen ready',modelName,llama.gpu))
