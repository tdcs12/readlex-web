/** Words, sentences and dictionary keys – ports of the Java classes Words and Lemma. */

const WORD = /[\p{L}\p{Nd}\p{Mn}\p{Mc}]/u
const isWordChar = (c: string | undefined) => !!c && (WORD.test(c) || (c >= '\ud800' && c <= '\udfff'))
const isJoiner = (c: string) => c === "'" || c === '’' || c === '-' || c === '‐' || c === '‑'

/** [start, end] of the word at offset, or null when there is no word there. */
export function wordAt(s: string, offset: number): [number, number] | null {
  if (!s) return null
  let o = Math.max(0, Math.min(offset, s.length - 1))
  if (!isWordChar(s[o])) {
    if (o > 0 && isWordChar(s[o - 1])) o--
    else return null
  }
  let a = o
  let b = o + 1
  while (a > 0 && (isWordChar(s[a - 1]) || (isJoiner(s[a - 1]) && a > 1 && isWordChar(s[a - 2])))) a--
  while (b < s.length && (isWordChar(s[b]) || (isJoiner(s[b]) && b + 1 < s.length && isWordChar(s[b + 1])))) b++
  return [a, b]
}

const ALL = /[\p{L}\p{Nd}\p{Mn}\p{Mc}]+(?:['’\-‐‑][\p{L}\p{Nd}\p{Mn}\p{Mc}]+)*/gu
/** [start, end] pairs of all words of a text. */
export function allWords(s: string): [number, number][] {
  const out: [number, number][] = []
  for (const m of s.matchAll(ALL)) out.push([m.index, m.index + m[0].length])
  return out
}

const segmenters = new Map<string, Intl.Segmenter>()
/** Starts of the sentences of a text (the first is 0), without empty ones. */
export function sentenceStarts(s: string, lang: string): number[] {
  const key = lang || 'en'
  let seg = segmenters.get(key)
  if (!seg) {
    try {
      seg = new Intl.Segmenter(key, { granularity: 'sentence' })
    } catch {
      seg = new Intl.Segmenter('en', { granularity: 'sentence' })
    }
    segmenters.set(key, seg)
  }
  return Array.from(seg.segment(s), (x) => x.index)
}

const wordCount = (s: string) => s.trim().split(/\s+/).length

/** [start, end] of the sentence that contains offset. */
export function sentenceAt(s: string, offset: number, lang: string): [number, number] {
  if (!s) return [0, 0]
  const starts = sentenceStarts(s, lang)
  const o = Math.max(0, Math.min(offset, s.length - 1))
  let i = starts.length - 1
  while (i > 0 && starts[i] > o) i--
  let end = i + 1 < starts.length ? starts[i + 1] : s.length
  // "Mr. Smith" style breaks: never a fragment shorter than 3 words if the paragraph is longer
  while (i > 0 && wordCount(s.slice(starts[i], end)) < 3) i--
  let start = starts[i] ?? 0
  while (end > start && /\s/.test(s[end - 1])) end--
  while (start < end && /\s/.test(s[start])) start++
  return [start, end]
}

/** Dictionary key of a word: lower case, plain apostrophe and hyphen; Latin without macrons, Russian without stress marks. */
export function lemmaKey(word: string, lang = 'en'): string {
  let s = word.trim().toLowerCase().replace(/[’‘ʼ]/g, "'").replace(/[‐‑]/g, '-')
  if (lang === 'la') s = s.normalize('NFD').replace(/[\u0304\u0306]/g, '').normalize('NFC')
  else if (lang === 'ru') s = s.normalize('NFD').replace(/[\u0301\u0300\u0308]/g, '').normalize('NFC')
  return s
}

/** Possible English base forms of a lower-case word, most likely first; never the word itself. */
export function candidates(w: string): string[] {
  const out: string[] = []
  const n = w.length
  const add = (c: string) => {
    if (c.length >= 2 && c !== w && !out.includes(c)) out.push(c)
  }
  const cut = (k: number) => w.slice(0, n - k)
  const ends = (x: string) => w.endsWith(x)
  if (ends("'s")) add(cut(2))
  if (ends("s'")) add(cut(1))
  if (ends('ies') && n > 4) add(cut(3) + 'y')
  if (ends('ves') && n > 4) {
    add(cut(3) + 'f')
    add(cut(3) + 'fe')
  }
  if (ends('es') && n > 3) add(cut(2))
  if (ends('s') && !ends('ss') && n > 3) add(cut(1))
  if (ends('ied') && n > 4) add(cut(3) + 'y')
  if (ends('ed') && n > 3) {
    add(cut(2))
    add(cut(1))
    if (n > 4 && w[n - 3] === w[n - 4]) add(cut(3))
  }
  if (ends('ing') && n > 4) {
    const s = cut(3)
    add(s)
    add(s + 'e')
    const m = s.length
    if (m > 2 && s[m - 1] === s[m - 2]) add(s.slice(0, m - 1))
    if (s.endsWith('y')) add(s.slice(0, m - 1) + 'ie')
  }
  if (ends('ier') && n > 4) add(cut(3) + 'y')
  if (ends('iest') && n > 5) add(cut(4) + 'y')
  if (ends('er') && n > 3) {
    add(cut(2))
    add(cut(1))
    if (n > 4 && w[n - 3] === w[n - 4]) add(cut(3))
  }
  if (ends('est') && n > 4) {
    add(cut(3))
    add(cut(2))
    if (n > 5 && w[n - 4] === w[n - 5]) add(cut(4))
  }
  if (ends('ily') && n > 4) add(cut(3) + 'y')
  if (ends('ly') && n > 4) add(cut(2))
  return out
}

/** The word-list key a token is learned under, or null. */
export function learningKey(token: string, keys: Set<string>, lang: string): string | null {
  if (!keys.size) return null
  const k = lemmaKey(token)
  if (keys.has(k)) return k
  return lang === 'en' ? (candidates(k).find((c) => keys.has(c)) ?? null) : null
}
