/**
 * All dictionaries together – a port of the Java class Dict. Pack types: def (definitions), tr (translations), text
 * (free text of an imported dictionary), forms (word form → base forms). The answers of all packs of a language pair
 * are merged: a translation an earlier dictionary gave is not repeated, nor is a definition that says the same.
 */
import { candidates, lemmaKey } from './text'

const RS = '\u001e'
const US = '\u001f'
const GS = '\u001d'
const FS = '\u001c'
/** Gloss marker of equivalents collected in the reverse direction. */
const REVERSE = '~'

export interface Source {
  get(key: string): Promise<string | null>
}
export interface Pack {
  id: string
  name: string
  type: string
  from: string
  to: string
  rank: number
  rld: Source
}
export interface Def {
  word: string
  pos: string
  ipa: string
  lang: string
  senses: string[]
  sources: Set<string>
}
export interface Group {
  gloss: string
  words: string[]
}
export interface Tr {
  pos: string
  groups: Group[]
}
export interface Pivot {
  english: string
  words: string[]
}

export class Head {
  defs: Def[] = []
  trs: Tr[] = []
  /** Further equivalents (collected in the reverse direction), not repeating the ones above. */
  more: string[] = []
  texts: { source: string; text: string }[] = []
  sources = new Set<string>()
  seen = new Set<string>()
  constructor(
    readonly key: string,
    /** True for a base form of the looked-up word ("ran" → "run"). */
    readonly base: boolean,
  ) {}

  get empty() {
    return !this.defs.length && !this.trs.length && !this.more.length && !this.texts.length
  }
  get hasTranslation() {
    return this.trs.length > 0 || this.more.length > 0
  }
  /** The headword with its capitals ("English"). */
  get word() {
    return this.defs.find((d) => d.word)?.word ?? this.key
  }
  get ipa() {
    return this.defs.find((d) => d.ipa)?.ipa ?? ''
  }
  equivalents() {
    return [...new Set([...this.trs.flatMap((t) => t.groups.flatMap((g) => g.words)), ...this.more])]
  }
  shortTranslation(max: number) {
    return this.equivalents().slice(0, max).join(', ')
  }
  shortDefinition() {
    const d = this.defs.find((x) => x.senses.length)
    if (d) return d.senses[0]
    return this.texts[0]?.text.split('\n')[0] ?? ''
  }
}

export class Result {
  heads: Head[] = []
  /** Translations through English, when there is no direct dictionary between the two languages. */
  pivot: Pivot[] = []
  constructor(
    readonly query: string,
    /** Language the word was found in. */
    readonly lang: string,
  ) {}
  get empty() {
    return !this.heads.length
  }
  get hasTranslation() {
    return this.heads.some((h) => h.hasTranslation) || this.pivot.length > 0
  }
  /** The word to save in the word list: the first (most useful) headword. */
  get lemma() {
    return this.heads.length ? this.heads[0].word : this.query.trim()
  }
  get ipa() {
    return this.heads.find((h) => h.ipa)?.ipa ?? ''
  }
  shortTranslation(max: number) {
    for (const h of this.heads) {
      const s = h.shortTranslation(max)
      if (s) return s
    }
    return [...new Set(this.pivot.flatMap((p) => p.words))].slice(0, max).join(', ')
  }
  shortDefinition() {
    for (const h of this.heads) {
      const s = h.shortDefinition()
      if (s) return s
    }
    return ''
  }
}

export class Dict {
  readonly packs: Pack[]
  constructor(packs: Pack[]) {
    this.packs = [...packs].sort((a, b) => a.rank - b.rank || (a.id < b.id ? -1 : a.id > b.id ? 1 : 0))
  }

  /** True when there is at least one dictionary for words of this language. */
  covers(from: string) {
    return this.packs.some((p) => p.type !== 'forms' && p.from === from)
  }

  languages(): string[] {
    return [...new Set(this.packs.filter((p) => p.type !== 'forms').map((p) => p.from))]
  }

  /** Looks a word or phrase up together with its base forms; `to` selects the translation dictionaries. */
  async lookup(raw: string, from: string, to: string): Promise<Result> {
    const res = new Result(raw, from)
    const w = lemmaKey(raw, from)
    if (!w) return res
    const own = await this.head(w, false, from, to)
    if (own) res.heads.push(own)
    const lemmas: string[] = []
    for (const p of this.packs) {
      if (p.type !== 'forms' || p.from !== from) continue
      for (const l of (await p.rld.get(w))?.split('|') ?? []) if (l && !lemmas.includes(l)) lemmas.push(l)
    }
    if (!own && !lemmas.length && from === 'en') {
      for (const c of candidates(w))
        if (await this.exists(c, from, to)) {
          lemmas.push(c)
          break
        }
    }
    for (const l of lemmas) {
      if (l === w || res.heads.some((h) => h.key === l)) continue
      const h = await this.head(l, true, from, to)
      if (h) res.heads.push(h)
    }
    // "ran": the rare noun "ran" has no translation, its base form "run" has – show "run" first
    if (res.heads.length > 1 && !res.heads[0].base && !res.heads[0].hasTranslation) {
      const i = res.heads.findIndex((h, k) => k > 0 && h.hasTranslation)
      if (i > 0) res.heads.unshift(...res.heads.splice(i, 1))
    }
    if (from !== to && from !== 'en' && to !== 'en' && !res.hasTranslation) await this.pivot(res, to)
    return res
  }

  /** Looks up in `from` first; when nothing is found, in the other languages that have a dictionary. */
  async lookupAny(raw: string, from: string, to: string): Promise<Result> {
    const r = await this.lookup(raw, from, to)
    if (!r.empty) return r
    for (const l of this.languages()) {
      if (l === from) continue
      const o = await this.lookup(raw, l, to)
      if (!o.empty) return o
    }
    return r
  }

  /** X → English → target: the short English equivalents of the explanations, looked up in English → target. */
  private async pivot(res: Result, to: string) {
    // only the first two meanings of each entry: later ones are rarer and lead astray ("est" → eat)
    const english: string[] = []
    for (const h of res.heads.slice(0, 2))
      for (const d of h.defs)
        if (d.lang === 'en')
          for (const s of d.senses.slice(0, 2)) for (const g of glossWords(s, d.pos)) if (!english.includes(g) && english.length < 6) english.push(g)
    const seen = new Set<string>()
    for (const e of english) {
      const words: string[] = []
      const add = (w: string) => {
        const k = w.toLowerCase()
        if (!seen.has(k)) {
          seen.add(k)
          words.push(w)
        }
      }
      const k = lemmaKey(e)
      for (const p of this.packs) {
        if (p.type !== 'tr' || p.from !== 'en' || p.to !== to) continue
        const v = await p.rld.get(k)
        if (v == null) continue
        const tmp = new Head(k, false)
        addTrs(tmp, v)
        for (const x of tmp.trs) for (const g of x.groups) g.words.forEach(add)
        tmp.more.forEach(add)
      }
      if (words.length) res.pivot.push({ english: e, words: words.slice(0, 4) })
      if (res.pivot.length >= 4) break
    }
  }

  private uses(p: Pack, from: string, to: string) {
    if (p.from !== from) return false
    return p.type === 'def' || ((p.type === 'tr' || p.type === 'text') && (p.to === to || p.to === from))
  }

  private async exists(k: string, from: string, to: string) {
    for (const p of this.packs) if (this.uses(p, from, to) && (await p.rld.get(k)) != null) return true
    return false
  }

  private async head(k: string, base: boolean, from: string, to: string): Promise<Head | null> {
    const h = new Head(k, base)
    const packs = this.packs.filter((p) => this.uses(p, from, to))
    const values = await Promise.all(packs.map((p) => p.rld.get(k)))
    packs.forEach((p, i) => {
      const v = values[i]
      if (!v) return
      const before = size(h)
      if (p.type === 'def') addDefs(h, v, p.name, p.to)
      else if (p.type === 'tr') addTrs(h, v)
      else addText(h, v, p.name)
      if (size(h) > before) h.sources.add(p.name)
    })
    return h.empty ? null : h
  }
}

/** Short English equivalents in an explanation ("to love, to be fond of (someone)" → love, be fond of). */
function glossWords(gloss: string, pos: string): string[] {
  const out: string[] = []
  for (const part of gloss.replace(/\([^)]*\)/g, '').split(/[;,]/)) {
    let p = part.trim()
    while (p.endsWith('.')) p = p.slice(0, -1).trim()
    if (pos === 'verb' && p.startsWith('to ')) p = p.slice(3)
    if (!p || p.split(' ').length > 3 || !/^[A-Za-z][A-Za-z' -]*$/.test(p)) continue
    if (!out.includes(p)) out.push(p)
  }
  return out
}

function size(h: Head) {
  let n = h.more.length + h.texts.length
  for (const d of h.defs) n += d.senses.length
  for (const t of h.trs) for (const g of t.groups) n += g.words.length
  return n
}

function normPos(pos: string): string {
  const p = pos.toLowerCase().trim()
  switch (p) {
    case 'n':
      return 'noun'
    case 'v':
      return 'verb'
    case 'a':
    case 's':
    case 'adjective':
      return 'adj'
    case 'r':
    case 'adverb':
      return 'adv'
    default:
      return p
  }
}

function addDefs(h: Head, payload: string, source: string, lang: string) {
  for (const e of payload.split(RS)) {
    const f = e.split(US)
    if (f.length < 3) continue
    const [word, , ipa] = f
    const pos = normPos(f[1])
    let target = h.defs.find((d) => d.pos === pos && d.word.toLowerCase() === word.toLowerCase() && d.lang === lang)
    if (!target) {
      target = { word, pos, ipa, lang, senses: [], sources: new Set() }
      h.defs.push(target)
    } else if (!target.ipa && ipa) target.ipa = ipa
    let added = false
    for (const s of f.length > 3 ? f[3].split(GS) : []) {
      if (!s || sameMeaning(target.senses, s)) continue
      target.senses.push(s)
      added = true
    }
    if (added) target.sources.add(source)
    if (!target.senses.length) h.defs.splice(h.defs.indexOf(target), 1)
  }
}

function addTrs(h: Head, payload: string) {
  for (const e of payload.split(RS)) {
    const f = e.split(US)
    if (f.length < 2) continue
    const pos = normPos(f[0])
    for (const g of f[1].split(GS)) {
      const p = g.split(FS)
      const gloss = p.length > 1 ? p[0].trim() : ''
      const words: string[] = []
      for (const x of p[p.length - 1].split(', ')) {
        const w = x.trim()
        const k = w.toLowerCase()
        if (w && !h.seen.has(k)) {
          h.seen.add(k)
          words.push(w)
        }
      }
      if (!words.length) continue
      if (gloss === REVERSE) {
        h.more.push(...words)
        continue
      }
      let tr = h.trs.find((t) => t.pos === pos)
      if (!tr) h.trs.push((tr = { pos, groups: [] }))
      const ng = norm(gloss)
      let grp = tr.groups.find((x) => norm(x.gloss) === ng)
      if (!grp) tr.groups.push((grp = { gloss, words: [] }))
      grp.words.push(...words)
    }
  }
}

function addText(h: Head, payload: string, source: string) {
  const text = payload.replaceAll(GS, '\n').trim()
  if (!h.texts.some((x) => norm(x.text) === norm(text))) h.texts.push({ source, text })
}

/** Lower case letters and digits only, single spaces. */
const norm = (s: string) =>
  s
    .replace(/[^\p{L}\p{Nd}]+/gu, ' ')
    .trim()
    .toLowerCase()

const STOP = new Set(
  'a an the of to or and in on for with by as at that which is be something someone one its it'.split(' '),
)
/** Words of a definition, without labels in parentheses and very common words. */
const words = (s: string) => new Set(norm(s.replace(/^\([^)]*\)\s*/, '')).split(' ').filter((w) => w && !STOP.has(w)))

/** True when a list already has a definition that says (nearly) the same. */
function sameMeaning(have: string[], s: string): boolean {
  const n = norm(s)
  const ws = words(s)
  for (const h of have) {
    if (norm(h) === n) return true
    const hs = words(h)
    if (!ws.size || !hs.size) continue
    let common = 0
    for (const w of ws) if (hs.has(w)) common++
    const union = ws.size + hs.size - common
    if (common * 4 >= union * 3) return true
    if (common === Math.min(ws.size, hs.size) && common >= 3) return true
  }
  return false
}
