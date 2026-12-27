// Run from the repository root with node scripts/test-menu-gallery.cjs.
// Execute the actual WebView script against a small gallery DOM without network access.
const assert = require('node:assert/strict')
const fs = require('node:fs')
const vm = require('node:vm')
const source = fs.readFileSync('app/src/main/java/app/vela/web/WebPhotoFetcher.kt','utf8')
const script = source.slice(source.indexOf('(function(){'), source.indexOf('""".trimIndent()',source.indexOf('(function(){')))
  .replace('$idj','"fixture"').replace('$cap','80').replace(/EARLY=.*?, acc=/,'EARLY=false, acc=').replaceAll("\${'$'}",'$')
for (const mode of ['action', 'label', 'website']) {
  const withMenu = mode !== 'website'
  const node = []
  node[10] = '0x1:0x2'
  node[38] = ['https://example.org/dishes']
  node[146] = [9]
  const preview = []
  preview[6] = node
  preview[7] = 'x'.repeat(2100)
  let embedded
  let selected = false, result, link
  const image = i => ({src:'https://lh3.googleusercontent.com/p/'+i+'=w300'})
  const menu = {textContent:'Speisekarte (2)',getAttribute:key=>key==='aria-selected'?String(selected):'Speisekarte, 2 photos',click(){selected=true}}
  const website = {href:'https://example.org/',textContent:'Website',getAttribute:key=>key==='data-item-id'?'authority':'Website'}
  const action = {href:node[38][0],textContent:'',getAttribute:key=>key==='aria-label'?'Open menu link':null}
  const document = {
    querySelector:selector=>mode==='action' && selector.includes('data-item-id="menu"') ? {href:'https://example.org/dishes'} : null,
    querySelectorAll(selector){
      if(selector==='[role="tab"]') return withMenu?[menu]:[]
      if(selector.startsWith('a[href')) return mode==='label'?[website,action]:[website]
      if(selector.startsWith('img,')) return selected ? [image('dish1'),image('dish2')] : Array.from({length:90},(_,i)=>image(i))
      return []
    }
  }
  vm.runInNewContext(script,{document,window:{APP_INITIALIZATION_STATE:[JSON.stringify(preview)]},setTimeout:f=>f(),VelaBridge:{
    onMenuDetails:(_,s)=>embedded=JSON.parse(s),
    onResult:(_,s)=>result=s.split('\n'),onMenuUrl:(_,s)=>link=s
  }},{timeout:2000})
  assert.equal(embedded[10],node[10])
  assert.deepEqual(embedded[38],node[38])
  assert.equal(result.length,80)
  assert.equal(link,withMenu?'https://example.org/dishes':undefined)
  assert.equal(result.filter(s=>s.startsWith('Speisekarte\t')).length,withMenu?2:0)
}
console.log('Full gallery, counted menu tab, menu action, and website-only cases passed')
