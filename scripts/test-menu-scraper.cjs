// Unit test for WebMenuFetcher's JS scraper against synthetic Desktop Google Search DOMs.
const assert = require('node:assert/strict')
const fs = require('node:fs')
const vm = require('node:vm')

const source = fs.readFileSync('app/src/main/java/app/vela/web/WebMenuFetcher.kt', 'utf8')
const scriptTpl = source.slice(source.indexOf('(function(){'), source.indexOf('""".trimIndent()', source.indexOf('(function(){')))
  .replace('$idj', '"req1"')
  .replace('$fidj', '"0x4797065aa1ad17c9:0x5d8bd46334fe4269"')
  .replace('$cidj', '"6740714789846008425"')

function makeEl({ tag = 'DIV', text = '', attrs = {}, children = [], href = null, src = null, onClick = null } = {}) {
  const el = {
    tagName: tag,
    children,
    parentElement: null,
    href,
    src,
    currentSrc: src || '',
    get textContent() {
      return children.length ? children.map(c => c.textContent).join(' ') : text
    },
    get innerHTML() {
      return Object.values(attrs).join(' ') + ' ' + this.textContent + ' ' + children.map(c => c.innerHTML).join(' ')
    },
    getAttribute(k) { return attrs[k] ?? null },
    closest(sel) {
      if (sel === '#center_col') return attrs.id === 'center_col' ? el : (el.parentElement ? el.parentElement.closest(sel) : null)
      return null
    },
    contains(other) {
      let cur = other
      while (cur) { if (cur === el) return true; cur = cur.parentElement }
      return false
    },
    click() { if (onClick) onClick() },
    querySelector(sel) { return el.querySelectorAll(sel)[0] || null },
    querySelectorAll(sel) {
      const out = []
      const walk = n => {
        for (const c of n.children) {
          if (matches(c, sel)) out.push(c)
          walk(c)
        }
      }
      walk(el)
      return out
    },
  }
  for (const c of children) c.parentElement = el
  return el
}

function matches(el, sel) {
  return sel.split(',').some(part => {
    const s = part.trim()
    if (s === '*') return true
    if (s === 'div') return el.tagName === 'DIV'
    if (s === 'span') return el.tagName === 'SPAN'
    if (s === 'li') return el.tagName === 'LI'
    if (s === 'img') return el.tagName === 'IMG'
    if (s === 'button') return el.tagName === 'BUTTON'
    if (s === 'a[href]') return el.tagName === 'A' && !!el.href
    if (s === '[role="button"]') return el.getAttribute('role') === 'button'
    if (s === '[role="group"]') return el.getAttribute('role') === 'group'
    if (s === '[role="heading"]') return el.getAttribute('role') === 'heading'
    if (s === '[data-fid]') return !!el.getAttribute('data-fid')
    if (/^h[1-4]$/.test(s)) return el.tagName === s.toUpperCase()
    return false
  })
}

// Case 1: Full restaurant (Menu link + Menu button -> Highlights + Menu photos + Provider + Sections)
{
  let opened = false
  const overlay = makeEl({ tag: 'DIV', children: [] })
  const menuLinkA = makeEl({ tag: 'A', text: 'aposto.eu', href: 'https://www.google.com/goto?url=abc' })
  const menuRow = makeEl({ tag: 'DIV', children: [makeEl({ tag: 'SPAN', text: 'Menu:' }), menuLinkA] })
  const menuBtn = makeEl({
    tag: 'DIV',
    attrs: { role: 'button' },
    text: 'Menu',
    onClick() {
      opened = true
      const hiImg = makeEl({ tag: 'IMG', attrs: { 'data-src': 'https://lh3.googleusercontent.com/grass-cs/DISH1=w160' }, src: 'data:image/gif;base64,R0lGOD' })
      const hiCard = makeEl({ tag: 'DIV', attrs: { role: 'button' }, children: [hiImg, makeEl({ tag: 'SPAN', text: 'Pizza Aposto' }), makeEl({ tag: 'SPAN', text: 'Popular' })] })
      const hiSec = makeEl({ tag: 'DIV', children: [makeEl({ tag: 'DIV', text: 'Menu highlights' }), hiCard] })

      const vmImg = makeEl({ tag: 'IMG', attrs: { 'data-src': 'https://lh3.googleusercontent.com/grass-cs/PAGE1=w200' } })
      const vmSec = makeEl({ tag: 'DIV', children: [makeEl({ tag: 'DIV', text: 'View the menu' }), vmImg] })

      const prov = makeEl({ tag: 'DIV', children: [makeEl({ tag: 'SPAN', text: 'Provided by' }), makeEl({ tag: 'SPAN', text: 'Uber Eats' })] })

      const itemImg = makeEl({ tag: 'IMG', attrs: { 'data-src': 'https://lh3.googleusercontent.com/food/PIZZA1=w120' } })
      const itemBtn = makeEl({
        tag: 'DIV',
        attrs: { role: 'button' },
        children: [
          makeEl({ tag: 'SPAN', text: 'DOLCE PICCANTE' }),
          makeEl({ tag: 'SPAN', text: '€13.90' }),
          makeEl({ tag: 'SPAN', text: 'Scharfe Salami | Fior de Latte' }),
          itemImg,
        ],
      })
      const secGroup = makeEl({
        tag: 'DIV',
        attrs: { role: 'group' },
        children: [makeEl({ tag: 'DIV', attrs: { role: 'heading' }, text: 'PIZZA NORMAL | 32CM' }), itemBtn],
      })

      for (const c of [hiSec, vmSec, prov, secGroup]) { c.parentElement = overlay; overlay.children.push(c) }
    },
  })
  const rhs = makeEl({
    tag: 'DIV',
    attrs: { id: 'rhs', 'data-fid': '0x4797065aa1ad17c9:0x5d8bd46334fe4269' },
    children: [makeEl({ tag: 'SPAN', text: 'Aposto Karlsruhe Italian restaurant' }), menuRow, menuBtn],
  })
  const docBody = makeEl({ tag: 'BODY', children: [rhs, overlay] })
  const document = {
    body: docBody,
    querySelector(sel) { return sel === '#rhs' ? rhs : docBody.querySelector(sel) },
    querySelectorAll(sel) { return docBody.querySelectorAll(sel) },
  }
  let partial = null, result = null
  vm.runInNewContext(scriptTpl, {
    document,
    setTimeout: fn => fn(),
    VelaBridge: {
      onPartial: (_, s) => { partial = JSON.parse(s) },
      onResult: (_, s) => { result = JSON.parse(s) },
      onInfo: () => {},
    },
  }, { timeout: 2000 })

  assert.equal(opened, true)
  assert.equal(partial.menuUrl, 'https://www.google.com/goto?url=abc')
  assert.equal(result.menuUrl, 'https://www.google.com/goto?url=abc')
  assert.equal(result.provider, 'Provided by Uber Eats')
  assert.equal(result.highlights.length, 1)
  assert.equal(result.highlights[0].name, 'Pizza Aposto')
  assert.equal(result.highlights[0].popular, true)
  assert.equal(result.menuPages.length, 1)
  assert.equal(result.sections.length, 1)
  assert.equal(result.sections[0].title, 'PIZZA NORMAL | 32CM')
  assert.deepEqual(result.sections[0].items[0].leaves, ['DOLCE PICCANTE', '€13.90', 'Scharfe Salami | Fior de Latte'])
}

// Case 2: Wrong restaurant featureId in #rhs is rejected completely
{
  const menuLinkA = makeEl({ tag: 'A', text: 'other.eu', href: 'https://other.eu/menu' })
  const menuRow = makeEl({ tag: 'DIV', children: [makeEl({ tag: 'SPAN', text: 'Menu:' }), menuLinkA] })
  const rhs = makeEl({
    tag: 'DIV',
    attrs: { id: 'rhs', 'data-fid': '0x1111:0x2222' },
    children: [makeEl({ tag: 'SPAN', text: 'Different Restaurant Name Here' }), menuRow],
  })
  const docBody = makeEl({ tag: 'BODY', children: [rhs] })
  const document = {
    body: docBody,
    querySelector(sel) { return sel === '#rhs' ? rhs : docBody.querySelector(sel) },
    querySelectorAll(sel) { return docBody.querySelectorAll(sel) },
  }
  let result = null
  vm.runInNewContext(scriptTpl, {
    document,
    setTimeout: fn => fn(),
    VelaBridge: { onPartial: () => {}, onResult: (_, s) => { result = JSON.parse(s) }, onInfo: () => {} },
  }, { timeout: 2000 })

  assert.equal(result.menuUrl, '')
  assert.equal(result.sections.length, 0)
  assert.equal(result.highlights.length, 0)
}

console.log('test-menu-scraper: passed')
