// Deterministic presentation tests only. Routes are intercepted in this disposable page.
const {chromium}=require('../../.local/node_modules/playwright-core')
const assert=require('node:assert/strict')
const {execFileSync}=require('node:child_process')
const fixture=require('../local-model/accepted.json')
;(async()=>{
 const browser=await chromium.launch({channel:'chrome',headless:true})
 try{
   const page=await browser.newPage({viewport:{width:360,height:780}})
   page.setDefaultTimeout(7500)
   let scenario='budget'
   const source={id:1,name:'模拟材料.md',state:'READY',size:120}
   const btn=name=>page.getByRole('button',{name,exact:true})
   const sample='代码示例\n'+'`'.repeat(3)+'java\nString s = "<b>literal</b>";\n'+'x'.repeat(470)+'\n'+'`'.repeat(3)+'\n'+'长段落。'.repeat(800)+'最后一行'
   await page.route('**/api/v1/**',route=>{
     const path=new URL(route.request().url()).pathname.split('/').at(-1)
     const status={budget:'WAIT_CONFIRM',service:'FAILED',print:'COMPLETED'}[scenario]
     const item={id:13,status,title:'界面测试',goal:'模拟边界条件',options:{quiz:true,handbook:true,questionCount:8,targetWords:1200},requested:8,updatedAt:'2026-12-17T00:00:00Z'}
     const snapshot={status,projectId:13,stage:'GENERATE',version:scenario==='budget'?0:1,completed:0,total:1,failed:1,time:new Date().toISOString(),tasks:scenario!=='service'?[]:[
       {id:31,type:'GENERATE',status:'FAILED',target:'CHAPTER:1',errorCode:'MODEL_TIMEOUT',errorMessage:'模型响应超时',version:1,attempt:3,retryCount:2,createdAt:'2026-12-17T01:00:00',updatedAt:'2026-12-17T01:00:08'}]}
     const plan=structuredClone(fixture.plan)
     const outline={status,source,documents:[source],limit:10,remote:true,loopback:true,model:'测试模型',
       claims:plan.chapters.flatMap(ch=>ch.conceptIds.map(id=>({id,conceptId:id,concept:'概念'+id,review:'ACCEPTED',sources:[]}))),
       chunks:8,plan,usage:{calls:60,maxCalls:60,tokens:55000,maxTokens:100000,events:[]},quality:scenario==='print'?fixture.quality:null,exportId:scenario==='print'?1:null}
     const pack=structuredClone(fixture.pack)
     pack.sections[0].paragraphs[0].text=sample
     const data={session:{username:'demo',csrf:''},projects:{items:[item],total:1,page:1,size:9},13:item,outline,status:snapshot,artifacts:{pack,report:'测试报告'}}
     if(!data[path])return route.abort()
     return route.fulfill({json:data[path]})
   })
   await page.goto(process.env.SF_UI||'http://127.0.0.1:15173')
   const card=page.locator('.tile').first()
   await card.click()
   await page.getByText('预算已耗尽',{exact:false}).waitFor()
   assert(await btn('确认并生成学习包').isDisabled())
   assert(await btn('保存大纲').isEnabled())
   await btn('关闭').click()
   scenario='service'
   await card.click()
   await page.getByText('请检查模型服务',{exact:false}).waitFor()
   assert(await btn('重试此步骤').isEnabled())
   await page.locator('.timeline summary').click()
   assert((await page.locator('.timeline').innerText()).includes('自动重试 2 次'))
   await btn('关闭').click()
   scenario='print'
   await card.click()
   const pre=page.locator('.preview pre').first()
   await pre.waitFor()
   assert((await pre.innerText()).includes('<b>literal</b>'))
   assert(await page.locator('.preview').evaluate(e=>e.scrollWidth<=e.clientWidth))
   await page.pdf({path:'.local/m8-long.pdf',preferCSSPageSize:true})
   const printed=execFileSync('pdftotext',['-layout','-enc','UTF-8','.local/m8-long.pdf','-'],{encoding:'utf8'})
   assert(printed.replace(/\s/g,'').includes('最后一行'))
   assert(printed.includes('<b>literal</b>'))
   console.log('PASS simulated budget exhaustion, model timeout, retry details, long text and code print')
 }finally{await browser.close()}
})().catch(e=>{console.error(e);process.exitCode=1})
