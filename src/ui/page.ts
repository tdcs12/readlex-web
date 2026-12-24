/**
 * The text of a book as one long scrolling page. It is built once, outside of Preact: a paragraph per block, with a
 * layer below its text for highlights, the selection, the looked-up word and the sentence being read aloud. Positions
 * are (block, character offset). Selecting is done here too, because the browser's own selection would bring up its
 * menu over ours.
 */
import { before, FMT, rangeIn, ST, type BookText, type Item, type Pos, type Span } from '../lib/booktext'
import type { Highlight } from '../lib/store'
import { allWords, learningKey, wordAt } from '../lib/text'
import { hlColor } from './theme'

export interface Hit extends Pos {
  /** On a letter (not beside the line or between paragraphs). */
  onText: boolean
}
export interface Place {
  block: number
  frac: number
}
export interface PageStyle {
  fontSize: number
  lineHeight: number
  sans: boolean
  justify: boolean
  side: number
  bold: boolean
  invert: boolean
  dark: boolean
}
export interface PageEvents {
  /** n taps on the same place; the hit is null beside the text. */
  onTap(n: number, hit: Hit | null): void
  onSelect(done: boolean): void
  /** Scrolled by the reader, not by the app. */
  onUserScroll(): void
  /** The page has come to rest (or has been moving for a while). */
  onSettle(): void
  onTouch(): void
}

const LONG_PRESS = 450
const TAP_GAP = 380
const EDGE = 72
interface Rect {
  x: number
  y: number
  w: number
  h: number
}

export class Page {
  readonly el = document.createElement('div')
  private content = document.createElement('div')
  private blocks: HTMLElement[] = []
  private handles: [HTMLElement, HTMLElement]
  private place: Place = { block: 0, frac: 0 }
  private urls: string[] = []
  private observer: ResizeObserver
  private width = 0
  private layoutVersion = 0
  private painted: string[] = []
  private frame = 0
  private settle: ReturnType<typeof setTimeout> | undefined
  private ownScroll = 0
  private lastScroll = 0
  private stop = new AbortController()

  selection: Span | null = null
  selecting = false
  private anchor: Span | null = null
  focus: Span | null = null
  spoken: { block: number; start: number; end: number } | null = null
  private highlights: Highlight[] = []
  private learning = new Set<string>()
  private vocab: ([number, number][] | undefined)[] = []

  constructor(
    readonly doc: BookText,
    private images: Record<string, Blob>,
    private lang: string,
    private on: PageEvents,
  ) {
    this.el.className = 'page'
    this.el.tabIndex = -1
    this.content.className = 'page-content'
    this.content.lang = lang
    const all = document.createDocumentFragment()
    doc.items.forEach((item, i) => {
      const b = this.build(item)
      b.dataset.i = String(i)
      this.blocks.push(b)
      all.append(b)
    })
    this.content.append(all)
    this.handles = [0, 1].map((k) => {
      const h = document.createElement('div')
      h.className = 'handle h' + k
      h.hidden = true
      this.content.append(h)
      return h
    }) as unknown as [HTMLElement, HTMLElement]
    this.el.append(this.content)
    this.observer = new ResizeObserver(() => {
      if (this.el.clientWidth === this.width) return
      this.width = this.el.clientWidth
      this.relaid()
    })
    this.listen()
  }

  private build(item: Item): HTMLElement {
    if (item.type === 'rule') {
      const r = document.createElement('div')
      r.className = 'b rule'
      r.textContent = '⁂'
      return r
    }
    if (item.type === 'image') {
      const f = document.createElement('div')
      const pic = item.image ? this.doc.book.pictures[item.image] : undefined
      if (!pic || !item.image) {
        f.className = 'b alt'
        f.textContent = item.alt ?? ''
        return f
      }
      f.className = 'b pic' + (pic.drawing ? ' drawing' : '')
      const i = document.createElement('img')
      i.alt = item.alt ?? ''
      i.dataset.id = item.image
      // small ornaments stay small, everything else fills the width; the space is kept before it loads
      const w = Math.min(pic.w < 240 ? pic.w : 4000, (520 * pic.w) / pic.h)
      i.style.width = `min(100%, ${Math.round(w)}px)`
      i.style.aspectRatio = `${pic.w} / ${pic.h}`
      i.draggable = false
      f.append(i)
      return f
    }
    const p = document.createElement(item.heading ? 'h' + Math.min(4, item.heading) : 'p')
    p.className =
      'b' + (item.style === ST.QUOTE ? ' quote' : item.style === ST.VERSE ? ' verse' : item.style === ST.PRE ? ' pre' : item.style === ST.LIST ? ' li' : '') +
      (item.align === 1 ? ' center' : item.align === 2 ? ' right' : '')
    if (item.style === ST.LIST) p.style.paddingLeft = 8 + 14 * item.depth + 'px'
    for (const r of item.runs) {
      if (!r.fmt && !r.href) {
        p.append(r.text)
        continue
      }
      const s = document.createElement('span')
      s.textContent = r.text
      const c: string[] = []
      for (const [name, bit] of Object.entries(FMT)) if (r.fmt & bit) c.push('f' + name)
      if (r.href) c.push('link')
      s.className = c.join(' ')
      p.append(s)
    }
    return p
  }

  /** Call once the element is in the document. */
  start(place: Place) {
    this.width = this.el.clientWidth
    this.go(place)
    this.observer.observe(this.el)
  }

  destroy() {
    this.stop.abort()
    this.observer.disconnect()
    clearTimeout(this.settle)
    clearTimeout(this.press)
    clearTimeout(this.pending)
    cancelAnimationFrame(this.frame)
    cancelAnimationFrame(this.auto)
    this.urls.forEach((u) => URL.revokeObjectURL(u))
    this.el.remove()
  }

  // ---------------------------------------------------------------- places

  private get padTop() {
    return this.blocks[0]?.offsetTop ?? 0
  }
  get height() {
    return this.el.clientHeight
  }
  /** The block at a height of the content. */
  private blockAtY(y: number): number {
    let lo = 0
    let hi = this.blocks.length - 1
    while (lo < hi) {
      const mid = (lo + hi + 1) >> 1
      if (this.blocks[mid].offsetTop <= y) lo = mid
      else hi = mid - 1
    }
    return Math.max(0, lo)
  }
  /** What is at the top of the screen. */
  now(): Place {
    if (!this.blocks.length) return { block: 0, frac: 0 }
    const y = this.el.scrollTop + this.padTop
    const block = this.blockAtY(y)
    const b = this.blocks[block]
    return { block, frac: Math.max(0, Math.min(0.999, (y - b.offsetTop) / Math.max(1, b.offsetHeight))) }
  }
  /** The last block on the screen and the share of it that is shown. */
  bottom(): Place {
    const y = this.el.scrollTop + this.height
    const block = this.blockAtY(y)
    const b = this.blocks[block]
    return { block, frac: b ? Math.max(0, Math.min(1, (y - b.offsetTop) / Math.max(1, b.offsetHeight))) : 0 }
  }
  private scrollTo(y: number, smooth = false) {
    this.ownScroll = Date.now() + (smooth ? 900 : 120)
    this.el.scrollTo({ top: y, behavior: smooth ? 'smooth' : 'instant' })
    this.request()
  }
  go(p: Place) {
    const b = this.blocks[Math.max(0, Math.min(this.blocks.length - 1, p.block))]
    if (!b) return
    this.scrollTo(b.offsetTop + p.frac * b.offsetHeight - this.padTop)
    this.place = this.now()
    this.settled()
  }
  /** Scrolls so that the line of a position is a little below the top. */
  reveal(p: Pos, gap = 96, smooth = false) {
    const r = this.lineOf(p)
    if (r) this.scrollTo(this.el.scrollTop + r.y - gap, smooth)
    this.place = this.now()
    this.settled()
  }
  /** The line of a position, relative to the visible page. */
  lineOf(p: Pos, end = false): Rect | null {
    const len = this.doc.text(p.block).length
    const o = Math.max(0, Math.min(len - 1, end ? p.off - 1 : p.off))
    const rects = len ? this.rects(p.block, o, Math.min(len, o + 40)) : []
    const b = this.blocks[p.block]?.getBoundingClientRect()
    if (!b) return null
    const top = this.el.getBoundingClientRect().top
    const r = rects[0] ?? { x: 0, y: 0, w: 0, h: 0 }
    return { ...r, x: r.x + b.left, y: r.y + b.top - top }
  }
  /** A page forward or back. */
  turn(dir: number) {
    const s = getComputedStyle(this.content)
    const line = parseFloat(s.fontSize) * 1.6
    this.scrollTo(this.el.scrollTop + dir * Math.max(line, this.height - this.padTop - parseFloat(s.getPropertyValue('--bottom') || '48') - line), true)
    this.on.onUserScroll()
  }

  setStyle(s: PageStyle) {
    const c = this.content.style
    c.setProperty('--fs', s.fontSize + 'px')
    c.setProperty('--lh', String(s.lineHeight))
    c.setProperty('--side', s.side + 'px')
    c.fontWeight = s.bold ? '500' : ''
    this.content.classList.toggle('sans', s.sans)
    this.content.classList.toggle('justify', s.justify)
    this.el.classList.toggle('invert', s.invert)
    this.el.classList.toggle('dark-page', s.dark)
    if (this.width) this.relaid()
  }

  /** The text flows anew (font, width): stay at the same words. */
  private relaid() {
    this.layoutVersion++
    this.go(this.place)
  }

  // ---------------------------------------------------------------- marks

  setHighlights(h: Highlight[]) {
    this.highlights = h
    this.request()
  }
  setLearning(keys: Set<string>) {
    this.learning = keys
    this.vocab = []
    this.request()
  }
  setLang(lang: string) {
    this.lang = lang
    this.content.lang = lang
    this.vocab = []
    this.request()
  }
  setFocus(s: Span | null) {
    this.focus = s
    this.request()
  }
  setSpoken(s: Page['spoken']) {
    this.spoken = s
    this.request()
  }
  select(s: Span | null) {
    this.selection = s
    if (!s) this.anchor = null
    this.request()
  }

  private request() {
    if (!this.frame) this.frame = requestAnimationFrame(() => ((this.frame = 0), this.paint()))
  }

  private textNodes(block: number): [Text, number][] {
    const out: [Text, number][] = []
    const w = document.createTreeWalker(this.blocks[block], NodeFilter.SHOW_TEXT)
    let at = 0
    for (let n = w.nextNode() as Text | null; n; n = w.nextNode() as Text | null) {
      out.push([n, at])
      at += n.length
    }
    return out
  }

  /** The lines a passage covers, relative to its paragraph. */
  private rects(block: number, start: number, end: number, nodes = this.textNodes(block)): Rect[] {
    const box = this.blocks[block].getBoundingClientRect()
    const out: Rect[] = []
    const range = document.createRange()
    for (const [n, at] of nodes) {
      const a = Math.max(0, start - at)
      const b = Math.min(n.length, end - at)
      if (a >= b) continue
      range.setStart(n, a)
      range.setEnd(n, b)
      for (const r of range.getClientRects()) {
        if (r.width < 0.5) continue
        const x = r.left - box.left
        const y = r.top - box.top
        const last = out[out.length - 1]
        // parts of a line in different formats become one
        if (last && Math.abs(last.y + last.h / 2 - y - r.height / 2) < last.h * 0.45 && x >= last.x - 1 && x - last.x - last.w < 3) {
          const bottom = Math.max(last.y + last.h, y + r.height)
          last.w = Math.max(last.w, x + r.width - last.x)
          last.y = Math.min(last.y, y)
          last.h = bottom - last.y
        } else out.push({ x, y, w: r.width, h: r.height })
      }
    }
    return out
  }

  private paint() {
    if (!this.blocks.length) return
    const y = this.el.scrollTop
    const h = this.height
    const first = this.blockAtY(y - h)
    const last = this.blockAtY(y + 2 * h)
    for (let i = first; i <= last; i++) this.paintBlock(i)
    this.placeHandles()
  }

  private paintBlock(i: number) {
    const b = this.blocks[i]
    const item = this.doc.items[i]
    if (item.type === 'image') {
      const img = b.firstElementChild as HTMLImageElement | null
      const blob = img && !img.src && img.dataset.id ? this.images[img.dataset.id] : undefined
      if (img && blob) {
        img.src = URL.createObjectURL(blob)
        this.urls.push(img.src)
      }
      return
    }
    const text = item.text
    if (!text) return
    const len = text.length
    const marks: [string, string, number, number][] = []
    for (const x of this.highlights) {
      if (x.b1 > i || x.b2 < i) continue
      const r = rangeIn({ start: { block: x.b1, off: x.o1 }, end: { block: x.b2, off: x.o2 } }, i, len)
      if (r) marks.push(['hl', hlColor(x.color), ...r])
    }
    const span = (s: Span | null, c: string) => {
      const r = s && rangeIn(s, i, len)
      if (r) marks.push([c, '', ...r])
    }
    span(this.focus, 'focus')
    if (this.spoken?.block === i && this.spoken.start < len) marks.push(['spoken', '', this.spoken.start, Math.min(len, this.spoken.end)])
    span(this.selection, 'sel')
    if (this.learning.size) {
      const v = (this.vocab[i] ??= allWords(text).filter(([a, e]) => learningKey(text.slice(a, e), this.learning, this.lang)))
      for (const [a, e] of v) marks.push(['vocab', '', a, e])
    }
    const key = marks.length ? this.layoutVersion + JSON.stringify(marks) : ''
    if ((this.painted[i] ?? '') === key) return
    this.painted[i] = key
    let layer = b.querySelector<HTMLElement>(':scope > .marks')
    if (!marks.length) {
      layer?.remove()
      return
    }
    const nodes = this.textNodes(i)
    const width = b.clientWidth
    const out = document.createDocumentFragment()
    for (const [c, color, s, e] of marks) {
      for (const r of this.rects(i, s, e, nodes)) {
        const d = document.createElement('i')
        d.className = c
        d.style.cssText = `left:${r.x}px;top:${r.y}px;width:${Math.min(r.w, width - r.x)}px;height:${r.h}px;${color ? 'background:' + color : ''}`
        out.append(d)
      }
    }
    if (!layer) {
      layer = document.createElement('div')
      layer.className = 'marks'
      b.prepend(layer)
    }
    layer.replaceChildren(out)
  }

  private placeHandles() {
    const s = this.selection
    const [a, b] = this.handles
    a.hidden = b.hidden = !s
    if (!s) return
    const put = (h: HTMLElement, p: Pos, end: boolean) => {
      const o = end ? Math.max(0, p.off - 1) : p.off
      const r = this.rects(p.block, o, o + 1)[0]
      if (!r) return void (h.hidden = true)
      const bl = this.blocks[p.block]
      h.style.left = bl.offsetLeft + r.x + (end ? r.w : 0) + 'px'
      h.style.top = bl.offsetTop + r.y + 'px'
      h.style.height = r.h + 'px'
    }
    put(a, s.start, false)
    put(b, s.end, true)
  }

  // ---------------------------------------------------------------- hit test

  /** Screen point → text position; strict: only on a paragraph, else the nearest place. */
  hit(x: number, y: number, strict: boolean): Hit | null {
    if (!this.blocks.length) return null
    const top = this.el.getBoundingClientRect().top
    let block = this.blockAtY(this.el.scrollTop + y - top)
    if (!this.doc.text(block)) {
      if (strict) return null
      while (block > 0 && !this.doc.text(block)) block--
    }
    const len = this.doc.text(block).length
    if (!len) return null
    const nodes = this.textNodes(block)
    const range = document.createRange()
    const line = parseFloat(getComputedStyle(this.blocks[block]).lineHeight) || 24
    /** The box of a character; spaces at the end of a line and line breaks have none. */
    const box = (o: number): DOMRect | null => {
      let k = nodes.length - 1
      while (k > 0 && nodes[k][1] > o) k--
      const [n, at] = nodes[k]
      range.setStart(n, o - at)
      range.setEnd(n, Math.min(n.length, o - at + 1))
      const l = range.getClientRects()
      const r = l[l.length - 1]
      return r && r.width > 0 ? r : null
    }
    const grow = (r: DOMRect) => Math.max(0, (line - r.height) / 2)
    // the last character that starts before the point, in reading order
    let lo = 0
    let hi = len - 1
    while (lo < hi) {
      const mid = (lo + hi + 1) >> 1
      let m = mid
      let r = box(m)
      while (!r && m > lo) r = box(--m)
      if (!r) {
        lo = mid
        continue
      }
      const g = grow(r)
      const isBefore = r.bottom + g < y || (r.top - g <= y && r.left <= x)
      if (isBefore) lo = mid
      else hi = Math.max(lo, m - 1)
    }
    let r = box(lo)
    while (!r && lo > 0) r = box(--lo)
    if (!r) return null
    const g = grow(r) + 2
    const inLine = y >= r.top - g && y <= r.bottom + g
    if (strict && !inLine && (y > r.bottom + line || y < r.top - line)) return null
    return { block, off: lo, onText: inLine && x >= r.left - 8 && x <= r.right + 8 }
  }

  wordAt(h: Pos): Span | null {
    const w = wordAt(this.doc.text(h.block), h.off)
    return w && { start: { block: h.block, off: w[0] }, end: { block: h.block, off: w[1] } }
  }
  selectedText = () => (this.selection ? this.doc.textOf(this.selection) : '')

  // ---------------------------------------------------------------- touches

  private mode: 'none' | 'wait' | 'scroll' | 'select' | 'handle' = 'none'
  private which = 0
  private from = { x: 0, y: 0 }
  private at = { x: 0, y: 0 }
  private press: ReturnType<typeof setTimeout> | undefined
  private pending: ReturnType<typeof setTimeout> | undefined
  private auto = 0
  private taps = 0
  private lastTap = { x: 0, y: 0, t: 0 }

  private listen() {
    const signal = this.stop.signal
    const el = this.el
    const point = (e: TouchEvent) => ({ x: e.changedTouches[0].clientX, y: e.changedTouches[0].clientY })
    el.addEventListener('touchstart', (e) => {
      if (e.touches.length > 1) return this.cancel()
      this.down(point(e), 34)
    }, { signal, passive: true })
    el.addEventListener('touchmove', (e) => {
      if (this.mode === 'select' || this.mode === 'handle') e.preventDefault()
      this.move(point(e))
    }, { signal, passive: false })
    el.addEventListener('touchend', (e) => {
      // no mouse events after it
      if (e.cancelable && this.mode !== 'scroll') e.preventDefault()
      this.up()
    }, { signal, passive: false })
    el.addEventListener('touchcancel', () => this.cancel(), { signal })
    el.addEventListener('contextmenu', (e) => e.preventDefault(), { signal })
    // a computer's mouse: dragging over the text selects it
    el.addEventListener('mousedown', (e) => {
      if (e.button !== 0 || e.offsetX > el.clientWidth) return
      e.preventDefault()
      this.down({ x: e.clientX, y: e.clientY }, 14)
      const stop = new AbortController()
      addEventListener('mousemove', (m) => {
        const p = { x: m.clientX, y: m.clientY }
        if (this.mode === 'wait' && Math.hypot(p.x - this.from.x, p.y - this.from.y) > 5) this.beginSelect()
        this.move(p)
      }, { signal: stop.signal })
      addEventListener('mouseup', () => (stop.abort(), this.up()), { signal: stop.signal })
    }, { signal })
    el.addEventListener('scroll', () => this.scrolled(), { signal, passive: true })
    el.addEventListener('wheel', () => (this.on.onTouch(), this.on.onUserScroll()), { signal, passive: true })
  }

  private down(p: { x: number; y: number }, reach: number) {
    this.on.onTouch()
    clearTimeout(this.press)
    this.from = this.at = p
    const h = this.handleAt(p, reach)
    if (h !== null) {
      this.which = h
      this.mode = 'handle'
      this.selecting = true
      this.on.onSelect(false)
      this.autoScroll()
      return
    }
    // a tap that stops a fling is not a tap
    if (Date.now() - this.lastScroll < 60 && Date.now() > this.ownScroll) {
      this.mode = 'scroll'
      return
    }
    this.mode = 'wait'
    this.press = setTimeout(() => this.mode === 'wait' && this.beginSelect(), LONG_PRESS)
  }

  private beginSelect() {
    clearTimeout(this.press)
    clearTimeout(this.pending)
    this.taps = 0
    const h = this.hit(this.from.x, this.from.y, true)
    const w = h?.onText ? this.wordAt(h) : null
    if (!w) {
      this.mode = 'scroll'
      return
    }
    navigator.vibrate?.(12)
    this.mode = 'select'
    this.selecting = true
    this.anchor = w
    this.select(w)
    this.anchor = w
    this.on.onSelect(false)
    this.autoScroll()
  }

  private move(p: { x: number; y: number }) {
    this.at = p
    if (this.mode === 'wait' && Math.hypot(p.x - this.from.x, p.y - this.from.y) > 10) {
      clearTimeout(this.press)
      this.mode = 'scroll'
      this.on.onUserScroll()
    }
    if (this.mode === 'select' || this.mode === 'handle') this.extend()
  }

  private extend() {
    // a finger covers its place: the handle is held a little below the line
    const h = this.hit(this.at.x, this.at.y - (this.mode === 'handle' ? 18 : 0), false)
    if (!h) return
    const w = this.wordAt(h)
    const start = w?.start ?? h
    const end = w?.end ?? h
    const s = this.selection
    if (this.mode === 'select' && this.anchor) {
      this.selection = before(h, this.anchor.start) ? { start: { block: h.block, off: start.off }, end: this.anchor.end } : { start: this.anchor.start, end: { block: h.block, off: Math.max(end.off, h.block === this.anchor.end.block ? this.anchor.end.off : 0) } }
    } else if (s && this.which === 0) {
      if (before(start, s.end)) this.selection = { start: { block: h.block, off: start.off }, end: s.end }
    } else if (s && before(s.start, end)) this.selection = { start: s.start, end: { block: h.block, off: end.off } }
    this.request()
  }

  /** Near the top or bottom edge the page moves on while selecting. */
  private autoScroll() {
    const step = () => {
      if (this.mode !== 'select' && this.mode !== 'handle') return
      const r = this.el.getBoundingClientRect()
      const y = this.at.y - r.top
      const dy = y < EDGE ? -(EDGE - y) / 6 : y > r.height - EDGE ? (y - r.height + EDGE) / 6 : 0
      if (dy && Math.hypot(this.at.x - this.from.x, this.at.y - this.from.y) > 12) {
        this.ownScroll = Date.now() + 200
        this.el.scrollTop += dy
        this.extend()
      }
      this.auto = requestAnimationFrame(step)
    }
    cancelAnimationFrame(this.auto)
    this.auto = requestAnimationFrame(step)
  }

  private up() {
    clearTimeout(this.press)
    const m = this.mode
    this.mode = 'none'
    if (m === 'select' || m === 'handle') {
      this.selecting = false
      this.on.onSelect(true)
    } else if (m === 'wait') this.tap(this.from)
  }

  private cancel() {
    clearTimeout(this.press)
    if (this.mode === 'select' || this.mode === 'handle') this.up()
    this.mode = 'none'
  }

  private tap(p: { x: number; y: number }) {
    const now = Date.now()
    this.taps = this.taps && now - this.lastTap.t <= TAP_GAP + 60 && Math.hypot(p.x - this.lastTap.x, p.y - this.lastTap.y) < 40 ? this.taps + 1 : 1
    this.lastTap = { ...p, t: now }
    clearTimeout(this.pending)
    const fire = () => {
      const n = Math.min(3, this.taps)
      this.taps = 0
      this.on.onTap(n, this.hit(p.x, p.y, true))
    }
    if (this.taps >= 3) fire()
    else this.pending = setTimeout(fire, TAP_GAP)
  }

  private handleAt(p: { x: number; y: number }, reach: number): number | null {
    if (!this.selection || this.selecting) return null
    const d = this.handles.map((h) => {
      if (h.hidden) return Infinity
      const r = h.getBoundingClientRect()
      return Math.hypot(r.left - p.x, r.bottom + 8 - p.y)
    })
    const best = d[0] < d[1] ? 0 : 1
    return d[best] <= reach ? best : null
  }

  private scrolled() {
    this.lastScroll = Date.now()
    this.request()
    if (this.el.clientWidth === this.width) this.place = this.now()
    this.on.onTouch()
    this.settled()
  }
  private settled() {
    clearTimeout(this.settle)
    this.settle = setTimeout(() => this.on.onSettle(), 350)
  }
}
