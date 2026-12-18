// Run after accept.cjs with desktop Chrome installed.
const {chromium}=require('../../.local/node_modules/playwright-core')
const assert=require('node:assert/strict')
const {execFileSync}=require('node:child_process')
const fs=require('node:fs')
const path=require('node:path')
const {pathToFileURL}=require('node:url')
;(async()=>{
  const {pack}=require('../../.local/java7.json')
  const dir=fs.mkdtempSync('.local/offline7-')
  try {
    execFileSync('tar',['-xf','.local/java7.zip','-C',dir,'quiz.html','handbook.md','report.md'])
    const text=fs.readFileSync(path.join(dir,'handbook.md'),'utf8')
    for(const section of pack.sections)for(const paragraph of section.paragraphs)
      assert(text.includes(paragraph.text))
    const browser=await chromium.launch({channel:'chrome',headless:true})
    try {
      const page=await browser.newPage({offline:true})
      page.setDefaultTimeout(5000)
      const errors=[]
      page.on('pageerror',e=>errors.push(e.message))
      await page.goto(pathToFileURL(path.resolve(dir,'quiz.html')).href)
      for(const [i,q] of pack.questions.entries()) {
        if(i)await page.getByRole('button',{name:'下一题'}).click()
        assert((await page.locator('body').innerText()).includes(q.stem))
        if(q.type==='SHORT'){
          await page.getByText('查看参考答案',{exact:true}).click()
          await page.getByText('已掌握',{exact:true}).click()
        }else await page.locator('#answers button').nth(q.answer).click()
      }
      const result=await page.locator('#score').innerText()
      assert(result.includes('答对 '+pack.questions.length))
      assert.deepEqual(errors,[])
      console.log('PASS offline',result)
    } finally {await browser.close()}
  } finally {fs.rmSync(dir,{recursive:true,force:true})}
})().catch(e=>{console.error(e);process.exitCode=1})
