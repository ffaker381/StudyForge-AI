// Chrome + the dedicated local test application. No external model or repository is needed.
const {chromium} = require('../../.local/node_modules/playwright-core')
const assert = require('node:assert/strict')
const {randomUUID} = require('node:crypto')

;(async()=>{
  const base = new URL(process.env.SF_UI || 'http://127.0.0.1:15179')
  assert.equal(base.hostname,'127.0.0.1')
  const browser = await chromium.launch({channel:'chrome',headless:true})
  try {
    const page = await browser.newPage({viewport:{width:1280,height:860}})
    page.setDefaultTimeout(45000)
    const errors=[]
    page.on('pageerror',err=>errors.push(err.name))
    const click = name=>page.getByRole('button',{name,exact:true}).click()
    const label = name=>page.getByLabel(name)
    await page.goto(base.href)
    await click('创建账号')
    await label('用户名').fill('test'+Date.now())
    await label('密码').fill(randomUUID())
    await click('注册并登录')
    await click('新建项目')
    await label('项目名称').fill('失败记录验收')
    await label('学习目标').fill('检验空白资料解析失败后的手动重试')
    await click('保存草稿')
    await page.locator('.tile').filter({hasText:'失败记录验收'}).click()
    await page.locator('input[type=file]').setInputFiles({
      name:'empty.md',mimeType:'text/markdown',buffer:Buffer.from('   ')
    })
    await page.locator('.file').first().waitFor()
    await click('解析资料')
    const retry=page.getByRole('button',{name:'重试此步骤'})
    const history = page.locator('.timeline .history')
    async function openHistory(){
      await retry.waitFor()
      await page.locator('.timeline:not([open]) > summary').click()
      await history.locator('summary').click()
      await history.locator('li').first().waitFor()
    }
    await openHistory()
    assert.equal(await history.locator('li').count(),1)
    assert.match(await history.innerText(),/资料校验失败.*|INVALID_INPUT/)
    await Promise.all([
      page.waitForResponse(r=>r.url().endsWith('/retry') && r.status()===202),
      retry.click()
    ])
    await retry.waitFor()
    await page.reload()
    const tile=page.locator('.tile').filter({hasText:'失败记录验收'})
    await tile.or(retry).first().waitFor()
    if(await tile.isVisible())await tile.click()
    await openHistory()
    assert.equal(await history.locator('li').count(),2)
    assert.match(await history.locator('li').first().innerText(),/未重试/)
    assert.match(await history.locator('li').last().innerText(),/已发起重试/)
    assert.deepEqual(errors,[])
    console.log('PASS Chrome: invalid upload, manual replay, two persisted failure records after reload')
  } finally {
    await browser.close()
  }
})().catch(e=>{console.error(e);process.exitCode=1})
