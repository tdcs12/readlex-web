/** The dictionary panel, and the panel of a sentence (three taps). */
import { useSignal } from '@preact/signals'
import type { ComponentChildren } from 'preact'
import { useEffect, useMemo, useRef, useState } from 'preact/hooks'
import { dictsFrom, downloadPack, message, push } from '../app'
import { detect } from '../lib/detect'
import type { Head, Result } from '../lib/dict'
import { dicts } from '../lib/dicts'
import { copyText } from '../lib/export'
import { cap, langName, mb, t } from '../lib/i18n'
import { prefs } from '../lib/prefs'
import { missingVoice, say } from '../lib/speech'
import { store, type Highlight, type Word } from '../lib/store'
import { allWords } from '../lib/text'
import { modelProgress, translate, translates } from '../lib/translate'
import { Button, Chip, Icon, IconButton, Menu, posLabel, Progress, READ_LANGS, useBack } from './kit'
import { HL_COLORS } from './theme'

/** What to look up, and where it was read. */
export interface Query {
  word: string
  sentence: string
  book: string
  block: number
  off: number
  from: string
  paragraph?: string
}

export function removeWord(w: Word) {
  store.deleteWord(w.id)
  message(t('word_removed', w.word), t('undo'), () => store.restoreWord(w))
}
export function removeHighlight(h: Highlight) {
  store.deleteHighlight(h.id)
  message(t('highlight_deleted'), t('undo'), () => store.restoreHighlight(h))
}
export function pronounce(word: string, lang: string) {
  say(word, lang)
  if (missingVoice.value) message(t('no_voice'))
}

/** Text whose words can be tapped. */
function Tap({ text, onWord, class: c }: { text: string; onWord: (w: string) => void; class?: string }) {
  const parts: ComponentChildren[] = []
  let at = 0
  for (const [a, b] of allWords(text)) {
    if (a > at) parts.push(text.slice(at, a))
    const w = text.slice(a, b)
    parts.push(/\p{L}/u.test(w) ? <span class="w" onClick={(e) => (e.stopPropagation(), onWord(w))}>{w}</span> : w)
    at = b
  }
  parts.push(text.slice(at))
  return <span class={c}>{parts}</span>
}

export function Colors({ value, onPick }: { value?: number; onPick: (i: number) => void }) {
  return (
    <>
      {HL_COLORS.map((c, i) => (
        <button type="button" key={c} class={'dot' + (i === value ? ' on' : '')} style={{ background: c }} aria-label={`${t('highlight')} ${i + 1}`} onClick={(e) => (e.stopPropagation(), onPick(i))} />
      ))}
    </>
  )
}

export interface HighlightActions {
  h: Highlight
  onColor: (c: number) => void
  onNote: () => void
  onDelete: () => void
}

export function LookupPanel({ q, onClose, highlight, onResult, closeOnTap, sheet }: { q: Query; onClose: () => void; highlight?: HighlightActions; onResult?: (r: Result) => void; closeOnTap?: boolean; sheet?: boolean }) {
  const target = prefs.target
  // words opened from inside the panel (a word of a definition or a translation); back returns
  const [trail, setTrail] = useState<[string, string][]>([])
  const [r, setResult] = useState<Result | null>(null)
  const box = useRef<HTMLDivElement>(null)
  const inner = trail.length > 0
  const [word, from] = trail[trail.length - 1] ?? [q.word, q.from]
  const version = dicts.version.value
  store.version.value // follow the word list

  useEffect(() => setTrail([]), [q])
  useEffect(() => {
    let on = true
    setResult(null)
    void dicts.lookup(word, from, target).then((x) => {
      if (!on) return
      setResult(x)
      if (!inner) onResult?.(x)
    })
    return () => void (on = false)
  }, [word, from, target, version, q])

  const title = r?.heads[0]?.word ?? word
  const saveKey = r?.lemma ?? word
  const saved = store.word(saveKey)
  const times = r && !r.empty ? store.lookupCount(saveKey) : 0
  const open = (w: string, lang: string) => {
    if (w.toLowerCase() === title.toLowerCase() || w.toLowerCase() === word.toLowerCase()) return
    setTrail([...trail, [w, lang]])
    prefs.tipWordJump = false
    if (box.current) box.current.scrollTop = 0
  }
  const save = () => {
    const meaning = r ? r.shortTranslation(3) || r.shortDefinition() : ''
    // a word opened from a definition was not read in the book's sentence
    store.addWord({ word: saveKey, meaning, ipa: r?.ipa ?? '', sentence: inner ? '' : q.sentence, book: q.book, block: q.block, off: q.off })
    message(t('word_saved', saveKey))
  }

  const body = (
    <>
      {inner && <BackTrail words={[q.word, ...trail.slice(0, -1).map((x) => x[0])]} onBack={() => setTrail(trail.slice(0, -1))} />}
      <div class="row">
        <div class="grow">
          <h2 class="headword">{title}</h2>
          {r?.ipa && <div class="ipa">{r.ipa}</div>}
        </div>
        <IconButton icon="volume_up" label={t('pronounce')} onClick={() => pronounce(title, r?.lang || from)} />
        <IconButton icon={saved ? 'star' : 'star_border'} class={saved ? 'accent filled' : ''} label={t(saved ? 'word_unsave' : 'word_save')} onClick={() => (saved ? removeWord(saved) : save())} />
        <IconButton icon="close" label={t('close')} onClick={onClose} />
      </div>
      {highlight && !inner && (
        <div class="hl-strip">
          <div class="row">
            <b class="grow">{t('highlight')}</b>
            <Colors value={highlight.h.color} onPick={highlight.onColor} />
            <IconButton icon="edit_note" label={t('note')} onClick={highlight.onNote} />
            <IconButton icon="delete" label={t('highlight_delete')} onClick={highlight.onDelete} />
          </div>
          {highlight.h.note && <div>{highlight.h.note}</div>}
        </div>
      )}
      {!saved && times >= 3 && (
        <div class="card ter row">
          <div class="grow">
            <b>{t('repeat_title', times)}</b>
            <div class="small">{t('repeat_text')}</div>
          </div>
          <Button kind="text" onClick={save}>{t('repeat_save')}</Button>
        </div>
      )}
      {!r ? <Progress /> : r.empty ? <NoResult from={from} /> : <Entry r={r} from={from} target={target} open={open} />}
      {q.sentence.trim() && !inner && <SentenceTranslation q={q} target={target} />}
      {r && !r.empty && prefs.tipWordJump && <p class="small accent">{t('tip_word_jump')}</p>}
      {r && !r.empty && <p class="tiny">{t('sources', [...new Set(r.heads.flatMap((h) => [...h.sources]))].join(', '))}</p>}
    </>
  )
  if (sheet) return <div class="lookup" ref={box}>{body}</div>
  return (
    <div class="panel lookup" ref={box} onClick={closeOnTap ? onClose : undefined}>
      <div class="grip" />
      {body}
    </div>
  )
}

function BackTrail({ words, onBack }: { words: string[]; onBack: () => void }) {
  useBack(onBack)
  return (
    <div class="row trail" onClick={(e) => (e.stopPropagation(), onBack())}>
      <IconButton icon="arrow_back" label={t('back')} onClick={onBack} />
      <span class="ellipsis">{words.join(' › ')} ›</span>
    </div>
  )
}

function Entry({ r, from, target, open }: { r: Result; from: string; target: string; open: (w: string, lang: string) => void }) {
  return (
    <div class="entry">
      {r.lang && r.lang !== from && <div class="label ter">{t('found_in_lang', cap(langName(r.lang)))}</div>}
      {r.heads.map((h, i) => {
        const tr = <Translations h={h} onWord={(w) => open(w, target)} onEnglish={(w) => open(w, 'en')} />
        const def = <Definitions key={h.key} h={h} onWord={(w, l) => open(w, l)} />
        return (
          <section key={h.key + i}>
            {(i > 0 || h.base) && <h3>{h.base ? t('base_form', h.word) : h.word}</h3>}
            {prefs.translationFirst ? [tr, def] : [def, tr]}
            {h.texts.map((x) => (
              <div key={x.source}>
                <div class="label">{x.source}</div>
                <Tap class="pre" text={x.text} onWord={(w) => open(w, r.lang || from)} />
              </div>
            ))}
          </section>
        )
      })}
      {r.pivot.length > 0 && (
        <section>
          <div class="label ter">{t('via_english', cap(langName(target)))}</div>
          {r.pivot.map((p) => (
            <div class="tr" key={p.english}>
              <Tap class="dim" text={p.english} onWord={(w) => open(w, 'en')} />
              <span class="dim">{'  →  '}</span>
              <Tap class="strong" text={p.words.join(', ')} onWord={(w) => open(w, target)} />
            </div>
          ))}
        </section>
      )}
    </div>
  )
}

function Translations({ h, onWord, onEnglish }: { h: Head; onWord: (w: string) => void; onEnglish: (w: string) => void }) {
  if (!h.hasTranslation) return null
  return (
    <div>
      {h.trs.map((x) => (
        <div key={x.pos}>
          {x.pos && <div class="label ter">{posLabel(x.pos)}</div>}
          {x.groups.map((g) => (
            <div class="tr" key={g.gloss}>
              <Tap class="strong" text={g.words.join(', ')} onWord={onWord} />
              {g.gloss && <Tap class="gloss" text={`  (${g.gloss})`} onWord={onEnglish} />}
            </div>
          ))}
        </div>
      ))}
      {h.more.length > 0 && (
        <div class="tr">
          <span class="dim">{t('also_means')} </span>
          <Tap text={h.more.join(', ')} onWord={onWord} />
        </div>
      )}
    </div>
  )
}

function Definitions({ h, onWord }: { h: Head; onWord: (w: string, lang: string) => void }) {
  const all = useSignal(false)
  if (!h.defs.length) return null
  const hidden = h.defs.reduce((n, d) => n + Math.max(0, d.senses.length - 3), 0)
  return (
    <div>
      {h.defs.map((d, k) => (
        <div key={k}>
          <div class="label ter">{posLabel(d.pos)}</div>
          <ol>
            {(all.value ? d.senses : d.senses.slice(0, 3)).map((s, i) => (
              <li key={i}>
                <Tap text={s} onWord={(w) => onWord(w, d.lang || 'en')} />
              </li>
            ))}
          </ol>
        </div>
      ))}
      {hidden > 0 && <Button kind="text" onClick={() => (all.value = !all.value)}>{all.value ? t('show_less') : t('show_more', hidden)}</Button>}
    </div>
  )
}

function NoResult({ from }: { from: string }) {
  const none = dicts.installed.value.every((p) => p.type === 'forms')
  const missing = none || !dicts.covers(from)
  return (
    <div>
      <p>{none ? t('no_dict_installed') : missing ? t('no_dict_for_lang', langName(from)) : t('no_result')}</p>
      {missing && <Button kind="tonal" onClick={() => ((dictsFrom.value = from), push({ name: 'dictionaries' }))}>{t('dict_choose')}</Button>}
    </div>
  )
}

/** A translation in progress, with the download of its model. */
export function Translating() {
  const p = modelProgress.value
  return (
    <div class="translating">
      <div class="small">{p === null ? t('translating') : t('downloading_pct', Math.floor(p * 100))}</div>
      <Progress value={p ?? undefined} />
    </div>
  )
}

function SentenceTranslation({ q, target }: { q: Query; target: string }) {
  // what is translated: 0 nothing yet, 1 the sentence, 2 the paragraph
  const [what, setWhat] = useState(0)
  const [state, setState] = useState<'idle' | 'busy' | 'done' | 'failed'>('idle')
  const [text, setText] = useState('')
  useEffect(() => (setWhat(0), setState('idle')), [q, target])
  const run = async (kind: number) => {
    setWhat(kind)
    setState('busy')
    const x = await translate(kind === 2 ? q.paragraph! : q.sentence, q.from, target)
    if (x !== null) setText(x)
    setState(x === null ? 'failed' : 'done')
  }
  const i = q.sentence.toLowerCase().indexOf(q.word.toLowerCase())
  const can = translates(q.from) && translates(target) && q.from !== target
  const paragraph = q.paragraph?.trim() && q.paragraph.trim().length > q.sentence.trim().length + 2
  return (
    <div class="sentence">
      <div class="label">{t('sentence')}</div>
      <i>{i < 0 ? q.sentence : <>{q.sentence.slice(0, i)}<b>{q.sentence.slice(i, i + q.word.length)}</b>{q.sentence.slice(i + q.word.length)}</>}</i>
      {can && state === 'busy' && <Translating />}
      {can && state === 'done' && (
        <div class="result">
          {what === 2 && <div class="label">{t('paragraph_translation')}</div>}
          <div>{text}</div>
          <div class="tiny">{t('machine_translation')}</div>
        </div>
      )}
      {can && state === 'failed' && <div class="small error">{t('translate_failed')}</div>}
      {can && state !== 'busy' && (
        <div class="chips">
          {!(state === 'done' && what === 1) && <Chip icon="translate" onClick={() => run(1)}>{t('translate_sentence')}</Chip>}
          {paragraph && !(state === 'done' && what === 2) && <Chip icon="translate" onClick={() => run(2)}>{t('translate_paragraph')}</Chip>}
        </div>
      )}
    </div>
  )
}

export interface SentenceQuery {
  text: string
  block: number
  start: number
  end: number
  lang: string
}

/** Three taps: the sentence, its language, its translation and the meaning of every word. */
export function SentencePanel({ q, onClose, onHighlight, onReadAloud, onWord }: { q: SentenceQuery; onClose: () => void; onHighlight: (c: number) => void; onReadAloud: () => void; onWord: (w: string, lang: string) => void }) {
  const target = prefs.target
  const [detected, setDetected] = useState<string | null>(null)
  const [chosen, setChosen] = useState<string | null>(null)
  const [translation, setTranslation] = useState<string | null>(null)
  const [busy, setBusy] = useState<'' | 'translate' | 'download' | 'failed'>('')
  const [glosses, setGlosses] = useState<Map<string, string> | null>(null)
  const lang = chosen ?? detected
  const version = dicts.version.value

  useEffect(() => {
    setChosen(null)
    void detect(q.text).then((r) => setDetected(r && r.confidence >= 0.7 && READ_LANGS.includes(r.lang) ? r.lang : q.lang))
  }, [q])
  useEffect(() => (setTranslation(null), setBusy('')), [q, lang, target])
  const words = useMemo(() => {
    const m = new Map<string, string>()
    for (const [a, b] of allWords(q.text)) {
      const w = q.text.slice(a, b)
      if (/\p{L}/u.test(w) && !m.has(w.toLowerCase())) m.set(w.toLowerCase(), w)
    }
    return [...m.values()].slice(0, 40)
  }, [q])
  useEffect(() => {
    if (!lang) return
    let on = true
    setGlosses(null)
    void (async () => {
      const m = new Map<string, string>()
      for (const w of words) {
        const r = await dicts.lookupIn(w, lang, target)
        m.set(w, r.empty ? '' : (r.lemma.toLowerCase() === w.toLowerCase() ? '' : r.lemma + ': ') + (r.shortTranslation(3) || r.shortDefinition()))
      }
      if (on) setGlosses(m)
    })()
    return () => void (on = false)
  }, [words, lang, target, version])

  const missing = lang && !dicts.covers(lang) ? dicts.recommended(lang, target).filter((p) => !dicts.isInstalled(p.id)) : []
  return (
    <div class="panel">
      <div class="row sentence-head">
        <b class="grow ellipsis">{t('sentence_title')}</b>
        <Colors onPick={onHighlight} />
        <IconButton icon="headphones" label={t('read_from_here')} onClick={onReadAloud} />
        <IconButton icon="content_copy" label={t('copy')} onClick={async () => void ((await copyText(q.text)) && message(t('copied')))} />
        <IconButton icon="close" label={t('close')} onClick={onClose} />
      </div>
      <i>{q.text}</i>
      {!lang ? (
        <div>
          <div class="label">{t('detecting_language')}</div>
          <Progress />
        </div>
      ) : (
        <>
          <div class="row">
            <span class={'label' + (lang !== q.lang ? ' ter' : '')}>{t(chosen ? 'language_value' : 'language_detected', cap(langName(lang)))}</span>
            <Menu
              items={READ_LANGS.map((l) => ({ text: cap(langName(l)), onClick: () => setChosen(l) }))}
              button={(open) => <Button kind="text" onClick={open}>{t('change')}</Button>}
            />
          </div>
          {lang !== target &&
            (translates(lang) && translates(target) ? (
              translation !== null ? (
                <div class="result">
                  <div>{translation}</div>
                  <div class="tiny">{t('machine_translation')}</div>
                </div>
              ) : busy === 'translate' ? (
                <Translating />
              ) : (
                <>
                  {busy === 'failed' && <div class="small error">{t('translate_failed')}</div>}
                  <Chip
                    icon="translate"
                    onClick={async () => {
                      setBusy('translate')
                      const x = await translate(q.text, lang, target)
                      setTranslation(x)
                      setBusy(x === null ? 'failed' : '')
                    }}
                  >
                    {t('translate_sentence')}
                  </Chip>
                </>
              )
            ) : (
              <p class="small dim">{t('no_machine_translation', cap(langName(lang)))}</p>
            ))}
          <hr />
          {!dicts.covers(lang) ? (
            <>
              <p>{t('no_dict_for_lang', langName(lang))}</p>
              {missing.length > 0 &&
                (busy === 'download' ? (
                  <Progress />
                ) : (
                  <Button
                    kind="tonal" icon="download"
                    onClick={async () => {
                      setBusy('download')
                      for (const p of missing) await downloadPack(p)
                      setBusy('')
                    }}
                  >
                    {t('download_dict_for', cap(langName(lang)), mb(missing.reduce((a, p) => a + p.size, 0)))}
                  </Button>
                ))}
            </>
          ) : (
            <>
              <div class="label accent">{t('word_by_word')}</div>
              {!glosses ? (
                <Progress />
              ) : (
                words.map((w) => (
                  <div class="gloss-row" key={w} onClick={() => onWord(w, lang)}>
                    <b class="ellipsis">{w}</b>
                    <span class="clamp2">{glosses.get(w) || '—'}</span>
                    <Icon name="keyboard_arrow_right" size={18} class="dim" />
                  </div>
                ))
              )}
            </>
          )}
        </>
      )}
    </div>
  )
}
