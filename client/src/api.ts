export interface Options {
  handbook: boolean
  quiz: boolean
  targetWords: number
  questionCount: number
}
export interface Draft { title: string; goal: string; options: Options }
export interface Project extends Draft { id: number; status: string; updatedAt: string; requested:number; delivered:number|null }
export interface TaskFailure {
  taskId:number; version:number; phase:string; attempt:number; code:string
  failedAt:string; replayedAt:string|null; traceId:string|null
}
export interface Progress {
  projectId:number; version:number; status:string; stage:string | null
  completed:number; total:number; failed:number; time:string
  tasks:{id:number; version:number; createdAt:string; updatedAt:string; type:string; target:string; errorCode:string|null; status:string; attempt:number; retryCount:number; dispatchStatus:string; errorMessage:string | null}[]
}
export interface Claim {
  id:number; conceptId:number; concept:string; scope:string; statement:string; relation:string; review:string
  sources:{chunkId:number; filename:string; location:string; excerpt:string}[]
}
export interface Matches {
  degraded:boolean
  hits:{chunkId:number; filename:string; location:string; text:string; bound:boolean; score:number}[]
}
export interface Chapter { title:string; focus:string; conceptIds:number[]; words:number; questions:number }
export interface Plan { revision:number; chapters:Chapter[] }
interface Coverage { total:number; covered:number; missing:string[] }
export interface Quality {
  version:number; repaired:number; excluded:number; missingQuestions:number; missingChapters:number
  conflicts:number; handbook:Coverage; quiz:Coverage; issues:Record<string,number>; markdown:string
}
export interface Outline {
  quality:Quality|null
  plan:Plan|null; remote:boolean; loopback:boolean; model:string; promptVersion:string
  usage:{calls:number; tokens:number; maxCalls:number; maxTokens:number; events:{role:string;target:string;model:string;millis:number;code:string}[]}
  documents:{id:number; name:string; size:number; state:string}[]
  limit:number; claims:Claim[]
  source: {id:number; name:string; size:number; state:string} | null
  status: string; chapter: string; chunks: number; exportId: number | null
}
export interface Evidence { id:string; filename:string; location:string; content:string; excerpt:string }
export interface Result {
  pack: {
    sections:{title:string; paragraphs:{text:string;evidenceId:string}[]; requested:number; delivered:number}[]
    chapter:string; handbook:boolean; requested:number; filename:string
    points:{id:string; text:string; location:string; conceptId:number}[]
    questions:{id:string; type:string; stem:string; options:string[]; answer:number; explanation:string; evidenceId:string}[]
  }
  report: string
}
export interface Page { items: Project[]; total: number; page: number; size: number }

let csrf = ''
export class RequestError extends Error {
  constructor(message: string, public status: number, public code?: string, public traceId?: string) { super(message) }
}

function request<T = void>(path: string, method?: string, data?: object): Promise<T>
async function request(path: string, method = 'GET', data?: object): Promise<unknown> {
  const headers = new Headers()
  if (method !== 'GET') headers.set('X-CSRF-TOKEN', csrf)
  const form = data instanceof URLSearchParams || data instanceof FormData
  if (data && !form) headers.set('Content-Type', 'application/json')
  const response = await fetch('/api/v1' + path, {
    headers, method, body: form ? data : JSON.stringify(data)
  })
  if (!response.ok) {
    const error = await response.json().catch(() => null)
    throw new RequestError(error?.message || '服务暂时不可用，请稍后重试', response.status, error?.code, response.headers.get('X-Trace-Id') ?? undefined)
  }
  return response.status === 204 ? undefined : await response.json()
}

export const api = {
  async session() {
    const session = await request<{username: string | null; csrf: string}>('/auth/session')
    csrf = session.csrf
    return session.username
  },
  async signIn(username: string, password: string, register: boolean) {
    if (register) await request('/auth/register', 'POST', { username, password })
    await request('/auth/login', 'POST', new URLSearchParams({ username, password }))
    return this.session()
  },
  async logout() {
    await request('/auth/logout', 'POST')
    await this.session()
  },
  projects: (page: number) => request<Page>('/projects?size=9&page=' + page),
  project: (id: number) => request<Project>('/projects/' + id),
  create: (draft: Draft) => request<Project>('/projects', 'POST', draft),
  remove: (id: number) => request<void>('/projects/' + id, 'DELETE'),
  search: (id:number, q:string, concept?:number) => request<Matches>('/projects/'+id+'/search?q='+encodeURIComponent(q)+(concept?'&conceptId='+concept:'')),
  outline: (id:number) => request<Outline>('/projects/' + id + '/outline'),
  upload: (id:number, file:File, progress:(percent:number)=>void) => {
    const form = new FormData()
    form.append('file', file)
    return new Promise<Outline>((resolve,reject)=>{
      const xhr=new XMLHttpRequest()
      xhr.open('POST','/api/v1/projects/'+id+'/documents')
      xhr.responseType='json'
      xhr.timeout=120000
      xhr.setRequestHeader('X-CSRF-TOKEN',csrf)
      xhr.upload.onprogress=e=>{ if(e.lengthComputable) progress(Math.round(e.loaded/e.total*100)) }
      xhr.onerror=xhr.ontimeout=()=>reject(new RequestError('上传中断，请检查网络后重试',0))
      xhr.onload=()=>{
        if (xhr.status===200 && xhr.response?.documents) resolve(xhr.response)
        else reject(new RequestError(xhr.response?.message || '上传失败，请重新选择文件',xhr.status,xhr.response?.code,xhr.getResponseHeader('X-Trace-Id') ?? undefined))
      }
      xhr.send(form)
    })
  },
  detach: (id:number, docId:number) => request<void>('/projects/'+id+'/documents/'+docId,'DELETE'),
  failures: (id:number) => request<TaskFailure[]>('/projects/'+id+'/failures'),
  status: (id:number) => request<Progress>('/projects/'+id+'/status'),
  cancel: (id:number) => request<Progress>('/projects/'+id+'/cancel','POST'),
  retry: (id:number, task:number) => request<Progress>('/projects/'+id+'/tasks/'+task+'/retry','POST'),
  analyze: (id:number) => request<Progress>('/projects/'+id+'/analyze','POST'),
  edit: (id:number, plan:Plan) => request<Plan>('/projects/'+id+'/outline','PUT',plan),
  confirm: (id:number, revision=0) => request<Progress>('/projects/'+id+'/confirm','POST',{revision}),
  regenerate: (id:number, version:number, target:string) => request<Progress>('/projects/'+id+'/regenerate','POST',{version,target}),
  result: (id:number) => request<Result>('/projects/'+id+'/artifacts'),
  evidence: (id:number, key:string) => request<Evidence>('/projects/'+id+'/evidence/'+key)
}
