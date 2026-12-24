/**
 * The text of a book as the reader shows it: one item per block. Highlights and the reading position refer to (block
 * index, character offset in the item's text), so the text must be built the same way every time.
 */
export interface Block {
  kind: 'HEADING' | 'PARA' | 'IMAGE' | 'TABLE' | 'SCENE' | 'PAGE'
  toc?: string
  level?: number
  align?: number
  style?: number
  depth?: number
  image?: string
  alt?: string
  anchors?: string[]
  /** [text, format bits, link] */
  runs?: [string, number?, string?][]
  /** cells: [text, is header] */
  rows?: [string, number][][]
}
export interface Picture {
  mime: string
  w: number
  h: number
  /** A drawing or chart rather than a photo: shown light-on-dark on a dark page. */
  drawing: boolean
}
export interface BookData {
  title?: string
  author?: string
  language?: string
  format?: string
  cover?: string
  blocks: Block[]
  pictures: Record<string, Picture>
}

export const FMT = { B: 1, I: 2, U: 4, SUP: 8, SUB: 16, MONO: 32, S: 64, MARK: 256 }
export const ST = { NORMAL: 0, QUOTE: 1, VERSE: 2, PRE: 3, LIST: 4 }

export interface Run {
  text: string
  fmt: number
  href?: string
}
export interface Item {
  type: 'para' | 'image' | 'rule'
  /** 0 paragraph, 1..6 heading level */
  heading: number
  style: number
  align: number
  depth: number
  runs: Run[]
  text: string
  image?: string
  alt?: string
}
export interface Heading {
  block: number
  level: number
  title: string
}
export interface Pos {
  block: number
  off: number
}
export interface Span {
  start: Pos
  end: Pos
}
export const before = (a: Pos, b: Pos) => a.block < b.block || (a.block === b.block && a.off < b.off)
/** The part of a span inside a block, or null. */
export function rangeIn(s: Span, block: number, len: number): [number, number] | null {
  if (block < s.start.block || block > s.end.block) return null
  const a = Math.min(len, block === s.start.block ? s.start.off : 0)
  const b = Math.min(len, block === s.end.block ? s.end.off : len)
  return b > a ? [a, b] : null
}

const clamp = (x: number, a: number, b: number) => Math.max(a, Math.min(b, x))
/** Widest table (characters) still shown as aligned columns; wider ones row by row. */
const GRID_WIDTH = 44

export class BookText {
  readonly items: Item[]
  readonly headings: Heading[] = []
  /** Link target → block index. */
  readonly anchors = new Map<string, number>()
  /** Characters before each block. */
  private starts: number[] = [0]
  readonly total: number

  constructor(readonly book: BookData) {
    this.items = book.blocks.map((b, i) => {
      for (const a of b.anchors ?? []) if (!this.anchors.has(a)) this.anchors.set(a, i)
      const base = { heading: 0, style: b.style ?? 0, align: b.align ?? 0, depth: b.depth ?? 0, runs: [] as Run[], text: '' }
      let item: Item
      if (b.kind === 'IMAGE') item = { ...base, type: 'image', image: b.image, alt: b.alt }
      else if (b.kind === 'SCENE' || b.kind === 'PAGE') item = { ...base, type: 'rule' }
      else {
        const x = b.kind === 'TABLE' ? table(b) : { runs: runs(b), style: base.style }
        item = { ...base, ...x, type: 'para', text: x.runs.map((r) => r.text).join('') }
        if (b.kind === 'TABLE') item.align = 0
        if (b.kind === 'HEADING') {
          item.heading = clamp(b.level ?? 0, 1, 6)
          if (item.text.trim()) this.headings.push({ block: i, level: b.level ?? 1, title: b.toc ?? item.text })
        }
      }
      this.starts.push(this.starts[i] + (item.type === 'para' ? item.text.length : item.type === 'image' ? 200 : 10))
      return item
    })
    this.total = Math.max(1, this.starts[this.items.length])
  }

  /** Character position: before block i plus a share of it. */
  charAt(i: number, frac = 0): number {
    if (!this.items.length) return 0
    const b = clamp(i, 0, this.items.length - 1)
    return Math.floor(this.starts[b] + (this.starts[b + 1] - this.starts[b]) * clamp(frac, 0, 1))
  }
  /** Share of the book before that place (0..1). */
  progress = (i: number, frac = 0) => clamp(this.charAt(i, frac) / this.total, 0, 1)

  /** The heading of the chapter that contains block i. */
  chapterOf(i: number): Heading | undefined {
    let lo = -1
    let hi = this.headings.length - 1
    while (lo < hi) {
      const mid = (lo + hi + 1) >> 1
      if (this.headings[mid].block <= i) lo = mid
      else hi = mid - 1
    }
    return this.headings[lo]
  }
  /** Character position where the chapter of block i ends (the next heading of the same or a higher level). */
  chapterEnd(i: number): number {
    const cur = this.chapterOf(i)
    const next = this.headings.find((h) => h.block > i && (!cur || h.level <= cur.level))
    return next ? this.starts[next.block] : this.total
  }
  /** Block at a share of the book. */
  blockAt(p: number): number {
    const target = Math.floor(clamp(p, 0, 1) * this.total)
    let lo = 0
    let hi = this.items.length - 1
    while (lo < hi) {
      const mid = (lo + hi + 1) >> 1
      if (this.starts[mid] <= target) lo = mid
      else hi = mid - 1
    }
    return lo
  }

  text = (i: number) => this.items[i]?.text ?? ''

  /** Text between two positions (paragraphs separated by line breaks). */
  textOf(s: Span): string {
    const out: string[] = []
    for (let b = s.start.block; b <= s.end.block; b++) {
      const t = this.text(b)
      const r = rangeIn(s, b, t.length)
      if (r) out.push(t.slice(...r))
    }
    return out.join('\n').trim()
  }
}

function runs(b: Block): Run[] {
  return (b.runs ?? []).filter((r) => r[0]).map(([text, fmt = 0, href]) => ({ text, fmt, href }))
}

/** A narrow table as aligned columns (monospace, header bold with a line under it); a wide one as "Header: value" lines. */
function table(b: Block): { runs: Run[]; style: number } {
  const rows = (b.rows ?? []).filter((r) => r.some((c) => c[0].trim()))
  const out: Run[] = []
  const add = (text: string, bold = false) => text && out.push({ text, fmt: bold ? FMT.B : 0 })
  if (!rows.length) return { runs: out, style: ST.NORMAL }
  const text = rows.map((r) => r.map((c) => c[0].replace(/\n/g, ' ').trim()))
  const cols = Math.max(...text.map((r) => r.length))
  const widths = Array.from({ length: cols }, (_, c) => Math.max(...text.map((r) => r[c]?.length ?? 0)))
  const firstBody = rows.findIndex((r) => !r.every((c) => c[1]))
  const headerRows = firstBody < 0 ? rows.length : firstBody
  const width = widths.reduce((a, x) => a + x, 0) + 3 * (cols - 1)
  if (width <= GRID_WIDTH) {
    text.forEach((r, k) => {
      if (k > 0) add('\n')
      const head = k < headerRows
      for (let c = 0; c < cols; c++) {
        const cell = r[c] ?? ''
        add(cell, head || !!rows[k][c]?.[1])
        if (c < cols - 1) add(' '.repeat(widths[c] - cell.length + 3))
      }
      if (head && k === headerRows - 1 && k < text.length - 1) add('\n' + '─'.repeat(width))
    })
    return { runs: out, style: ST.PRE }
  }
  const header = headerRows > 0 ? text[0] : null
  ;(header ? text.slice(headerRows) : text).forEach((r, k) => {
    if (k > 0) add('\n\n')
    r.forEach((cell, c) => {
      if (!cell) return
      if (c > 0) add('\n')
      if (header?.[c]) {
        add(header[c] + ': ', true)
        add(cell)
      } else add(cell, c === 0)
    })
  })
  return { runs: out, style: ST.QUOTE }
}
