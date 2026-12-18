// @vitest-environment jsdom
import { mount, flushPromises } from '@vue/test-utils'
import { it, expect, afterEach, vi } from 'vitest'
import NewPack from '../src/NewPack.vue'
import { api, RequestError, type Outline, type Project, type Progress } from '../src/api'

afterEach(()=>vi.restoreAllMocks())
async function form(){
  vi.spyOn(api,'settings').mockResolvedValue({limit:3,remote:true,loopback:false,model:'test-model'})
  vi.spyOn(api,'create').mockResolvedValue({id:9} as Project)
  vi.spyOn(api,'analyze').mockResolvedValue({projectId:9} as Progress)
  vi.spyOn(api,'upload').mockResolvedValue({} as Outline)
  const view=mount(NewPack)
  await flushPromises()
  const input=view.get('input[type=file]')
  const choose=async (...names:string[])=>{
    Object.defineProperty(input.element,'files',{configurable:true,value:names.map(n=>new File(['text'],n))})
    await input.trigger('change')
  }
  return {view,choose,send:()=>view.get('form').trigger('submit')}
}

it('先选择、移除文件，提交后自动命名并且只启动一次',async()=>{
  const {view,choose,send}=await form()
  expect(view.text()).toContain('test-model')
  await choose('无关.md','并发笔记.pdf','习题.txt')
  await view.get('[aria-label="移除 无关.md"]').trigger('click')
  expect(api.create).not.toHaveBeenCalled()
  await Promise.all([send(),send()])
  await flushPromises()
  expect(api.create).toHaveBeenCalledTimes(1)
  expect(api.create).toHaveBeenCalledWith(expect.objectContaining({title:'并发笔记',goal:expect.stringMatching(/\S/)}))
  expect(api.upload).toHaveBeenCalledTimes(2)
  expect(api.analyze).toHaveBeenCalledExactlyOnceWith(9)
  expect(view.emitted('started')).toHaveLength(1)
})

it('上传失败时不使用残缺资料启动，重试复用已上传文件',async()=>{
  const {view,choose,send}=await form()
  await choose('手册.md','补充.txt')
  vi.mocked(api.upload).mockResolvedValueOnce({} as Outline).mockRejectedValueOnce(new RequestError('中断',503))
  await send()
  await flushPromises()
  expect(api.analyze).not.toHaveBeenCalled()
  expect(view.text()).toContain('补充.txt 上传失败')
  await send()
  await flushPromises()
  expect(api.create).toHaveBeenCalledTimes(1)
  expect(vi.mocked(api.upload).mock.calls.map(call=>call[1].name)).toEqual(['手册.md','补充.txt','补充.txt'])
  expect(api.analyze).toHaveBeenCalledExactlyOnceWith(9)
})

it('无效文件、超限或未选产物时禁止提交',async()=>{
  const {view,choose,send}=await form()
  await choose('x.exe')
  await send()
  await choose('1.md','2.md','3.md','4.md')
  await send()
  await choose('1.md')
  for(const option of view.findAll('input[type=checkbox]')) await option.setValue(false)
  await send()
  expect(api.create).not.toHaveBeenCalled()
})
