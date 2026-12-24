/** Language of a text, recognised on the device; null when unclear. */
export interface Detected {
  lang: string
  confidence: number
}
let lib: Promise<typeof import('tinyld')> | null = null

export async function detect(text: string): Promise<Detected | null> {
  lib ??= import('tinyld')
  const { detectAll } = await lib
  const all = detectAll(text.slice(0, 1500))
  if (!all.length) return null
  // tinyld's numbers are relative: how clearly the best language stands out
  const [a, b] = all
  return { lang: a.lang, confidence: b ? a.accuracy / (a.accuracy + b.accuracy) : 1 }
}

/** Language of a book: three samples (at 20, 50 and 80 percent); at least two must agree. */
export async function detectBook(paragraphs: string[]): Promise<string | null> {
  const texts = paragraphs.filter((t) => t.length > 40)
  if (!texts.length) return null
  const votes = new Map<string, number>()
  for (const at of [0.2, 0.5, 0.8]) {
    let s = ''
    for (let i = Math.floor(texts.length * at); i < texts.length && s.length < 1200; i++) s += texts[i] + ' '
    const r = await detect(s)
    if (r && r.confidence >= 0.55) votes.set(r.lang, (votes.get(r.lang) ?? 0) + 1)
  }
  const best = [...votes].sort((a, b) => b[1] - a[1])[0]
  return best && best[1] >= 2 ? best[0] : null
}
