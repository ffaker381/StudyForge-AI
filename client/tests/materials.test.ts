// @vitest-environment jsdom
import { mount, flushPromises } from '@vue/test-utils'
import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest'
import Materials from '../src/Materials.vue'
import { api, RequestError } from '../src/api'

const project = {id:7,title:'复习',goal:'测试',status:'ANALYZING',options:{handbook:false,quiz:true,questionCount:2,targetWords:0},updatedAt:'',requested:2,delivered:null}
const outline = { source:{id:1},documents:[],claims:[],usage:{calls:0},status:'ANALYZING' }
const snapshot = (status:string, errorCode?:string) => ({
  status,stage:'PLAN',version:0,projectId:7,total:3,completed:2,failed:status==='FAILED'?1:0,
  tasks:[{id:42,version:0,type:'PLAN',target:'ROOT',status:status==='FAILED'?'FAILED':'RUNNING',
    attempt:1,retryCount:0,errorCode,errorMessage:'本次规划未通过',createdAt:'2026-01-01',updatedAt:'2026-01-01'}]
})

class Stream extends EventTarget {
  static current:Stream
  onerror?:()=>void
  close=vi.fn()
  constructor(){ super(); Stream.current=this }
}
const render=()=>mount(Materials,{props:{project}})
let view:ReturnType<typeof render>
beforeEach(()=>{
  vi.useFakeTimers({toFake:['setTimeout','clearTimeout']})
  vi.stubGlobal('EventSource',Stream)
  vi.spyOn(api,'outline').mockResolvedValue(outline as any)
  vi.spyOn(api,'status').mockResolvedValue(snapshot('ANALYZING') as any)
  vi.spyOn(api,'failures').mockResolvedValue([])
})
afterEach(()=>{
  view?.unmount()
  vi.unstubAllGlobals()
  vi.useRealTimers()
  vi.restoreAllMocks()
})

describe('任务进度和重试',()=>{
  it('旧项目只在用户点击继续后提交一次',async()=>{
    vi.mocked(api.outline).mockResolvedValue({...outline,status:'WAIT_CONFIRM'} as any)
    vi.mocked(api.status).mockResolvedValue(snapshot('WAIT_CONFIRM') as any)
    const resume=vi.spyOn(api,'resumeLegacy').mockResolvedValue(snapshot('GENERATING') as any)
    view=render()
    await flushPromises()
    expect(resume).not.toHaveBeenCalled()
    const button=view.findAll('button').find(b=>b.text()==='继续生成')!
    await Promise.all([button.trigger('click'),button.trigger('click')])
    await flushPromises()
    expect(resume).toHaveBeenCalledExactlyOnceWith(7)
  })
  it('断线后查询快照并忽略旧连接迟到的事件',async()=>{
    view=render()
    await flushPromises()
    const old=Stream.current
    old.onerror!()
    await view.vm.$nextTick()
    expect(view.text()).toContain('正在恢复进度')
    await vi.advanceTimersByTimeAsync(1500)
    await flushPromises()
    expect(api.status).toHaveBeenCalledTimes(2)
    expect(Stream.current).not.toBe(old)
    old.dispatchEvent(new MessageEvent('progress',{data:JSON.stringify(snapshot('FAILED'))}))
    await view.vm.$nextTick()
    expect(view.text()).not.toContain('任务失败')
    expect(view.text()).toContain('取消任务')
  })
  it('模型大纲失败后只重试当前步骤，阻止重复提交',async()=>{
    vi.mocked(api.status).mockResolvedValue(snapshot('FAILED','MODEL_INVALID_PLAN') as any)
    const retry=vi.spyOn(api,'retry').mockResolvedValue(snapshot('ANALYZING') as any)
    view=render()
    await flushPromises()
    expect(view.text()).toContain('无需重新上传资料')
    const button=view.findAll('button').find(b=>b.text()==='重试此步骤')!
    await Promise.all([button.trigger('click'),button.trigger('click')])
    await flushPromises()
    expect(retry).toHaveBeenCalledExactlyOnceWith(7,42)
    expect(view.text()).toContain('取消任务')
  })
  it('无合格产物时给出补充资料提示并隐藏重试',async()=>{
    vi.mocked(api.status).mockResolvedValue(snapshot('FAILED','NO_DELIVERABLE') as any)
    view=render()
    await flushPromises()
    expect(view.text()).toContain('补充资料')
    expect(view.text()).not.toContain('重试此步骤')
  })
  it('身份失效时停止重连并展示服务端提示',async()=>{
    view=render()
    await flushPromises()
    vi.mocked(api.status).mockRejectedValue(new RequestError('请先登录',401))
    Stream.current.onerror!()
    await vi.advanceTimersByTimeAsync(10000)
    await flushPromises()
    expect(view.get('[role=alert]').text()).toContain('请先登录')
    expect(api.status).toHaveBeenCalledTimes(2)
  })
})
