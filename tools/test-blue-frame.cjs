// From the project root, run node tools/test-blue-frame.cjs with Playwright and Chrome.
const fs = require('node:fs')
const assert = require('node:assert/strict')
const {chromium} = require('playwright')
const bridge = fs.readFileSync('app/src/main/java/com/inkhtml/app/web/WebAnchorBridge.kt','utf8')
  .split('val BRIDGE_JS = """')[1].split('""".trimIndent()')[0].replaceAll("${'$'}", '$')

async function check(browser) {
  const page = await browser.newPage({viewport:{width:808,height:1000},isMobile:true})
  await page.setContent(`<meta name="viewport" content="width=808,initial-scale=1">
    <style>body{margin:0;height:2300px}section{background:#eee;padding:35px;margin:14px}
    p,li,td,div{min-height:42px}td{height:42px} table{width:100%}</style>
    <section id="card"><div><p id="first"><strong>One</strong></p><p id="second">Two</p></div>
    <h3>Title</h3><div>Following block</div>
    <details open><summary>Summary</summary><p id="inside">Details</p></details>
    <ul><li id="item">List</li></ul><table><tr id="row"><td><p>Cell</p></td></tr></table></section>`)
  await page.evaluate(() => {
    window.InkHtmlAndroid = {
      onAnchorResolved: (_,__,sel) => window.result=sel,
      onAnchorsMeasured: data => window.rects=JSON.parse(data)
    }
    window.pick = (sel,x=120) => {
      const r=document.querySelector(sel).getBoundingClientRect()
      window.result=null
      window.__InkHtmlBridge.resolveAnchorMulti('s','l',JSON.stringify([[x,r.top+scrollY+r.height/2]]))
      return window.result
    }
  })
  await page.addScriptTag({content:bridge})
  const data=await page.evaluate(() => {
    const api=window.__InkHtmlBridge
    const hits=['#first','#second','#inside','#item','td'].map(sel=>pick(sel))
    hits.push(pick('#first',770))
    const title=pick('h3'), after=pick('#card > div:nth-of-type(2)')
    window.cleanCard=document.querySelector("#card").innerHTML
    const old=api.blocksBelow('#first',['#card'])
    api.queryAnchors(JSON.stringify(['#first','#second',after]))
    const y=()=>rects[1].top
    api.renderDomInk(JSON.stringify({g:{'#second':{s:[{id:'ink',d:'M2 2L22 12',c:'black',w:2,a:1}]}}}))
    const inkY=()=>document.querySelector('[data-stroke-id="ink"]').getBoundingClientRect().top
    const before=y(), beforeInk=inkY()
    api.setSpacer('#first',130)
    const moved=y()-before, movedInk=inkY()-beforeInk
    api.setSpacer('#first',0)
    const restored=y()-before, restoredInk=inkY()-beforeInk
    api.setSpacer(title,60)
    const stable=document.querySelector(after)?.textContent
    api.setSpacer(title,0)
    return {hits,old:old.some(b=>b.selector==='#second'),moved,movedInk,restored,restoredInk,stable}
  })
  assert.deepEqual(data.hits,['#first','#second','#inside','#item','#row','#first'])
  assert(data.old && data.moved>=130 && data.restored===0)
  assert.equal(data.movedInk,data.moved)
  assert.equal(data.restoredInk,0)
  assert.equal(data.stable,'Following block')
  const switched=await page.evaluate(async () => {
    const api=window.__InkHtmlBridge
    const card=document.querySelector('#card')
    const keys=JSON.stringify(['#second','#first'])
    const probe=()=>{
      api.queryAnchors(keys)
      return [rects[0].top,document.querySelector('[data-stroke-id="ink"]').getBoundingClientRect().top,
        card.querySelectorAll('.inkhtml-dom-spacer').length]
    }
    const original=probe()
    api.setSpacer('#first',106.8)
    const expanded=probe()
    card.hidden=true
    api.queryAnchors(keys)
    card.hidden=false
    const afterShow=probe()
    card.innerHTML=window.cleanCard
    await new Promise(resolve=>setTimeout(resolve,100))
    const afterReplace=probe()
    api.setSpacer('#first',0)
    card.innerHTML=window.cleanCard
    await new Promise(resolve=>setTimeout(resolve,100))
    return {original,expanded,afterShow,afterReplace,reset:probe()}
  })
  console.log(switched)
  assert.equal(switched.expanded[2],1)
  assert.deepEqual(switched.afterShow,switched.expanded)
  assert.deepEqual(switched.afterReplace,switched.expanded)
  assert.deepEqual(switched.reset,switched.original)
  const cdp=await page.context().newCDPSession(page)
  await cdp.send('Emulation.setPageScaleFactor',{pageScaleFactor:2})
  await cdp.send('Input.synthesizeScrollGesture',{x:360,y:350,xDistance:-320,yDistance:0,gestureSourceType:'touch',speed:1600})
  await cdp.send('Input.synthesizeScrollGesture',{x:180,y:280,xDistance:0,yDistance:-80,gestureSourceType:'touch',speed:800})
  const zoom=await page.evaluate(()=>[visualViewport.pageLeft,visualViewport.width,pick('#second',640),visualViewport.pageTop,scrollY])
  console.log(data,zoom)
  assert(zoom[0]>240 && zoom[1]<500 && zoom[3]>55)
  assert.equal(zoom[2],'#second')
}
chromium.launch({channel:'chrome'}).then(async browser=>{
  try {await check(browser)} finally {await browser.close()}
}).catch(err=>{console.error(err);process.exitCode=1})
