/**
 * Reading aloud with the voices of the phone (speechSynthesis), sentence by sentence; `current` is the sentence being
 * heard, the reader marks it.
 */
import { signal } from '@preact/signals'
import type { BookText } from './booktext'
import { detect } from './detect'
import { history } from './history'
import { library, type BookInfo } from './library'
import { prefs, voiceFor } from './prefs'
import { readingTime } from './reading'
import { sentenceAt } from './text'

export interface Spoken {
  block: number
  start: number
  end: number
}

const synth: SpeechSynthesis | undefined = globalThis.speechSynthesis

// ------------------------------------------------------------------ voices

export const voices = signal<SpeechSynthesisVoice[]>([])
const refresh = () => (voices.value = synth?.getVoices() ?? [])
refresh()
synth?.addEventListener?.('voiceschanged', refresh)
/** Safari does not always tell when its voices are ready. */
for (const ms of [300, 1500, 4000]) setTimeout(() => voices.value.length || refresh(), ms)

const base = (v: SpeechSynthesisVoice) => v.lang.replace('_', '-').split('-')[0].toLowerCase()

/** Joke voices of Apple's systems. */
const NOVELTY = /^(Albert|Bad News|Bahh|Bells|Boing|Bubbles|Cellos|Good News|Jester|Organ|Superstar|Trinoids|Whisper|Wobble|Zarvox|Fred|Junior|Ralph|Kathy|Eddy|Flo|Grandma|Grandpa|Reed|Rocko|Sandy|Shelley)\b/

function rank(v: SpeechSynthesisVoice, lang: string): number {
  let n = 0
  if (/premium|prémium/i.test(v.name + v.voiceURI)) n += 40
  else if (/enhanced|továbbfejlesztett|natural|neural|siri/i.test(v.name + v.voiceURI)) n += 30
  else if (/google/i.test(v.name)) n += 15
  if (NOVELTY.test(v.name)) n -= 50
  if (/compact|espeak/i.test(v.voiceURI + v.name)) n -= 2
  if (lang === 'en' && v.lang.replace('_', '-').toLowerCase() === (prefs.accent === 'uk' ? 'en-gb' : 'en-us')) n += 10
  if (v.localService) n += 3
  if (v.default) n += 1
  return n
}

/** Voices of a language, the best first. */
export function voicesOf(lang: string): SpeechSynthesisVoice[] {
  return voices.value.filter((v) => base(v) === lang).sort((a, b) => rank(b, lang) - rank(a, lang) || a.name.localeCompare(b.name))
}
/** The chosen voice of a language, else the best one. */
export function bestVoice(lang: string): SpeechSynthesisVoice | undefined {
  const l = voicesOf(lang)
  const id = voiceFor(lang)
  return l.find((v) => v.voiceURI === id) ?? l[0]
}

function utterance(text: string, lang: string, voice = bestVoice(lang)): SpeechSynthesisUtterance {
  const u = new SpeechSynthesisUtterance(text)
  if (voice) u.voice = voice
  u.lang = voice?.lang ?? (lang === 'en' ? (prefs.accent === 'uk' ? 'en-GB' : 'en-US') : lang)
  return u
}

/** False when the phone has no voice for the language. */
export const missingVoice = signal(false)

/** Says a word of the dictionary. */
export function say(text: string, lang: string, voice?: SpeechSynthesisVoice) {
  if (!synth) return
  missingVoice.value = voices.value.length > 0 && !voicesOf(lang).length
  if (missingVoice.value) return
  if (readAloud.playing.value) readAloud.pause()
  synth.cancel()
  const u = utterance(speakable(text), lang, voice)
  u.rate = voice ? prefs.ttsSpeed : 0.9
  keep(u)
  synth.speak(u)
}

/** Safari lets a page speak only from a tap: called in the tap when the speech itself starts later. */
export function allowSpeech() {
  if (!synth || synth.speaking) return
  const u = new SpeechSynthesisUtterance(' ')
  u.volume = 0
  synth.speak(u)
}

/** Browsers drop the events of an utterance nobody refers to. */
const kept = new Set<SpeechSynthesisUtterance>()
function keep(u: SpeechSynthesisUtterance) {
  kept.add(u)
  setTimeout(() => kept.delete(u), 120_000)
}

/** The text as it should be heard: signs voices stumble on replaced, footnote marks dropped. */
export function speakable(t: string): string {
  return t
    .replace(/\[\d{1,3}]|[¹²³⁴⁵⁶⁷⁸⁹⁰]+/g, '')
    .replace(/[“”„«»]/g, '"')
    .replace(/[‘’‚]/g, "'")
    .replace(/…/g, '...')
    .replace(/ — |—| – /g, ', ')
    .replace(/\u00AD/g, '')
    .replace(/\s+/g, ' ')
    .trim()
}

// ------------------------------------------------------------------ reading a book

const LETTER = /[\p{L}\p{Nd}]/u

function cut(t: string, s: number, e: number): number {
  // long sentences are read in parts (the voice starts sooner, and Chrome stops after 15 seconds)
  if (e - s <= 320) return e
  const limit = s + 280
  const comma = t.lastIndexOf(', ', limit)
  if (comma > s + 60) return comma + 1
  const space = t.lastIndexOf(' ', limit)
  return space > s + 60 ? space : e
}

class ReadAloud {
  readonly active = signal(false)
  readonly playing = signal(false)
  readonly current = signal<Spoken | null>(null)
  readonly bookId = signal<string | null>(null)
  readonly voiceName = signal('')
  readonly noVoice = signal(false)
  private doc: BookText | null = null
  private lang = 'en'
  private generation = 0
  private savedAt = ''
  private lock: ReturnType<typeof setTimeout> | undefined

  /** The first sentence that starts at or after (block, offset). */
  sentenceFrom(block: number, offset: number): Spoken | null {
    const d = this.doc!
    let o = Math.max(0, offset)
    for (let b = Math.max(0, block); b < d.items.length; b++, o = 0) {
      const t = d.text(b)
      while (o < t.length) {
        while (o < t.length && !LETTER.test(t[o])) o++
        if (o >= t.length) break
        const [s0, e0] = sentenceAt(t, o, this.lang)
        // from the quotation mark that opens the sentence, when it was not read yet
        const s = Math.max(s0, o)
        let e = Math.max(e0, s)
        if (e <= s) e = t.length
        e = cut(t, s, e)
        if (LETTER.test(t.slice(s, e))) return { block: b, start: s, end: e }
        o = e + 1
      }
    }
    return null
  }
  private after = (s: Spoken) => this.sentenceFrom(s.block, s.end)
  private before(s: Spoken): Spoken | null {
    for (let b = s.block; b >= 0; b--) {
      let last: Spoken | null = null
      for (let p = this.sentenceFrom(b, 0); p && p.block === b && (b < s.block || p.start < s.start); p = this.after(p)) last = p
      if (last) return last
    }
    return null
  }

  private at(s: Spoken) {
    const d = this.doc!
    return { book: this.bookId.value!, block: s.block, off: s.start, progress: d.progress(s.block), source: 'listen' as const, snippet: d.text(s.block).slice(s.start, s.end) }
  }

  private setCurrent(s: Spoken | null) {
    this.current.value = s
    const id = this.bookId.value
    if (!s || !this.doc || !id || this.savedAt === `${s.block}:${s.start}`) return
    this.savedAt = `${s.block}:${s.start}`
    // the place is kept to the sentence, so reading goes on exactly there
    library.update(id, { block: s.block, frac: 0, progress: this.doc.progress(s.block), at: s.start })
    history.moved(this.at(s))
  }

  start(doc: BookText, book: BookInfo, block: number, offset: number) {
    if (this.active.value) this.noteEnd()
    this.doc = doc
    this.lang = book.lang
    this.bookId.value = book.id
    this.noVoice.value = false
    const first = this.sentenceFrom(block, offset)
    if (!first) return
    this.active.value = true
    history.begin(this.at(first))
    this.play(first)
    if ('mediaSession' in navigator) {
      try {
        navigator.mediaSession.metadata = new MediaMetadata({ title: book.title, artist: book.author })
        navigator.mediaSession.setActionHandler('play', () => this.resume())
        navigator.mediaSession.setActionHandler('pause', () => this.pause())
        navigator.mediaSession.setActionHandler('previoustrack', () => this.previous())
        navigator.mediaSession.setActionHandler('nexttrack', () => this.next())
      } catch {
        /* not every browser knows every action */
      }
    }
  }

  private noteEnd() {
    if (this.current.value && this.doc) history.end(this.at(this.current.value))
  }

  toggle = () => (this.playing.value ? this.pause() : this.resume())
  pause() {
    if (!this.playing.value) return
    this.noteEnd()
    this.silence()
    this.playing.value = false
  }
  resume() {
    const s = this.current.value ?? (this.doc && this.sentenceFrom(0, 0))
    if (!s) return
    history.begin(this.at(s))
    this.play(s)
  }
  private go(s: Spoken | null) {
    if (!s) return
    this.playing.value ? this.play(s) : this.setCurrent(s)
  }
  next = () => this.current.value && this.go(this.after(this.current.value))
  previous = () => this.current.value && this.go(this.before(this.current.value))
  setSpeed(v: number) {
    prefs.ttsSpeed = v
    this.replay()
  }
  /** Speed or voice changed: the sentence again. */
  replay() {
    if (this.playing.value) this.go(this.current.value)
  }
  stop() {
    if (!this.active.value) return
    this.noteEnd()
    this.silence()
    this.playing.value = false
    this.active.value = false
    this.current.value = null
    this.bookId.value = null
    this.doc = null
  }

  private silence() {
    this.generation++
    clearTimeout(this.lock)
    synth?.cancel()
  }

  private play(from: Spoken) {
    this.silence()
    const gen = this.generation
    this.setCurrent(from)
    this.playing.value = true
    if (!synth || (voices.value.length && !voicesOf(this.lang).length)) {
      this.noVoice.value = true
      this.playing.value = false
      return
    }
    this.voiceName.value = bestVoice(this.lang)?.name ?? ''
    // the first one is spoken at once: iOS allows speech only straight from a tap
    this.speak(from, gen, this.lang)
  }

  /** The language of a passage that is clearly not the book's (an English quote), when there is a voice for it. */
  private async passageLang(text: string): Promise<string> {
    if (!prefs.ttsMixed || (text.match(/\p{L}/gu)?.length ?? 0) < 20) return this.lang
    const r = await detect(text)
    return r && r.confidence >= 0.75 && r.lang !== this.lang && voicesOf(r.lang).length ? r.lang : this.lang
  }

  private speak(s: Spoken, gen: number, lang: string) {
    const d = this.doc!
    const text = speakable(d.text(s.block).slice(s.start, s.end))
    const u = utterance(text, lang)
    u.rate = prefs.ttsSpeed
    // the next sentence is worked out while this one is heard
    const following = this.after(s)
    const nextLang = following ? this.passageLang(d.text(following.block).slice(following.start, following.end)) : null
    let over = false
    const done = async () => {
      if (over || gen !== this.generation) return
      over = true
      clearTimeout(this.lock)
      if (!following) {
        this.pause()
        return
      }
      const l = await nextLang!.catch(() => this.lang)
      const heading = (b: number) => (d.items[b]?.heading ?? 0) > 0
      const pause = following.block === s.block ? 0 : heading(s.block) || heading(following.block) ? 600 : 300
      if (pause) await new Promise((ok) => setTimeout(ok, pause))
      if (gen !== this.generation) return
      this.setCurrent(following)
      this.speak(following, gen, l)
    }
    u.onend = done
    u.onerror = (e) => {
      if (gen !== this.generation || e.error === 'interrupted' || e.error === 'canceled') return
      if (e.error === 'not-allowed') this.pause()
      else void done()
    }
    keep(u)
    synth!.speak(u)
    if (synth!.paused) synth!.resume()
    // some browsers lose the end of an utterance: go on after a generous time
    this.lock = setTimeout(() => void (synth!.speaking && !synth!.pending ? synth!.cancel() : 0, done()), 8000 + (text.length * 160) / prefs.ttsSpeed)
  }
}

export const readAloud = new ReadAloud()
readingTime.listening = () => (readAloud.playing.value ? readAloud.bookId.value : null)
addEventListener('pagehide', () => readAloud.pause())
