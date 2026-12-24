/** Words: the word list, everything looked up, all highlights. */
import { signal, useSignal } from '@preact/signals'
import { message, openBook } from '../app'
import { highlightsMarkdown, shareFile, wordsCsv } from '../lib/export'
import { fmtDate, t } from '../lib/i18n'
import { library } from '../lib/library'
import { localDay, store, type Lookup, type Word } from '../lib/store'
import { lemmaKey } from '../lib/text'
import { Button, Chip, Confirm, EmptyState, IconButton, Menu, moreButton, Segmented, Sheet } from './kit'
import { LookupPanel, removeWord, type Query } from './lookup'
import { HighlightRow } from './sheets'

const sub = signal(0)
const title = (id: string) => library.get(id)?.title ?? ''
const langOf = (id: string) => library.get(id)?.lang ?? 'en'

export function WordsTab() {
  store.version.value
  return (
    <main class="content">
      <div class="subtabs" role="tablist">
        {['my_words', 'looked_up', 'highlights'].map((k, i) => (
          <button type="button" role="tab" aria-selected={sub.value === i} class={sub.value === i ? 'on' : ''} key={k} onClick={() => (sub.value = i)}>{t(k)}</button>
        ))}
      </div>
      {sub.value === 0 ? <MyWords /> : sub.value === 1 ? <Lookups /> : <Highlights />}
    </main>
  )
}

const STATUS = ['status_new', 'status_learning', 'status_known']

function MyWords() {
  const filter = useSignal(-1)
  const open = useSignal<number | null>(null)
  const words = store.words()
  if (!words.length) return <EmptyState icon="star" title={t('no_words_title')} text={t('no_words_text')} />
  const w = open.value !== null && store.wordById(open.value)
  return (
    <>
      <div class="row filters">
        <div class="chips scroll grow">
          <Chip on={filter.value < 0} onClick={() => (filter.value = -1)}>{t('filter_all')} {words.length}</Chip>
          {STATUS.map((s, i) => <Chip key={s} on={filter.value === i} onClick={() => (filter.value = i)}>{t(s)}</Chip>)}
        </div>
        <Menu button={moreButton} items={[{ text: t('export_words'), icon: 'ios_share', onClick: () => shareFile('ReadLex-words.csv', 'text/csv', wordsCsv(words, title)) }]} />
      </div>
      {words.filter((x) => filter.value < 0 || x.status === filter.value).map((x) => (
        <button type="button" class="item line" key={x.id} onClick={() => (open.value = x.id)}>
          <div class="row"><b class="grow big">{x.word}</b><span class={'small s' + x.status}>{t(STATUS[x.status])}</span></div>
          {x.meaning && <div class="clamp2">{x.meaning}</div>}
          {x.sentence && <i class="small dim clamp2">{x.sentence}</i>}
        </button>
      ))}
      {w && <WordSheet key={w.id} w={w} onClose={() => (open.value = null)} />}
    </>
  )
}

/** A saved word: its meaning (editable), status, where it was read, and the dictionary entry. */
function WordSheet({ w, onClose }: { w: Word; onClose: () => void }) {
  const meaning = useSignal(w.meaning)
  const q = useSignal({ word: w.word, sentence: w.sentence, book: w.book, block: w.block, off: w.off, from: langOf(w.book) })
  return (
    <Sheet onClose={onClose}>
      <div class="pad stack">
        <label class="field">
          <span>{t('meaning')}</span>
          <input value={meaning.value} onInput={(e) => (meaning.value = e.currentTarget.value)} />
          {meaning.value !== w.meaning && <Button kind="text" onClick={() => store.updateWord(w.id, { meaning: meaning.value.trim() })}>{t('save')}</Button>}
        </label>
        <Segmented value={w.status} options={STATUS.map((s, i) => [i, t(s)])} onPick={(status) => store.updateWord(w.id, { status })} />
        <div class="chips">
          {library.get(w.book) && <Button kind="outlined" icon="menu_book" onClick={() => (onClose(), openBook(w.book, w.block, w.off))}>{t('show_in_book')}</Button>}
          <Button kind="outlined" icon="delete" onClick={() => (removeWord(w), onClose())}>{t('delete')}</Button>
        </div>
      </div>
      <LookupPanel sheet q={q.value} onClose={onClose} />
    </Sheet>
  )
}

const queries = new WeakMap<Lookup, Query>()
/** The same object for the same lookup: a new one would be looked up again. */
function query(l: Lookup): Query {
  let q = queries.get(l)
  if (!q) queries.set(l, (q = { ...l, from: langOf(l.book) }))
  return q
}

function Lookups() {
  const open = useSignal<Lookup | null>(null)
  const confirm = useSignal(false)
  const items = store.lookups()
  if (!items.length) return <EmptyState icon="history" title={t('no_lookups_title')} text={t('no_lookups_text')} />
  const counts = store.lookupCounts()
  const saved = new Map(store.words().map((w) => [w.key, w]))
  let day = ''
  const o = open.value
  return (
    <>
      <div class="row pad">
        <span class="small dim grow">{t('lookups_info')}</span>
        <Button kind="text" onClick={() => (confirm.value = true)}>{t('clear')}</Button>
      </div>
      {items.map((l) => {
        const d = localDay(new Date(l.time))
        const head = d !== day && fmtDate(l.time, { dateStyle: 'full' })
        day = d
        const s = saved.get(lemmaKey(l.lemma))
        const n = counts.get(l.lemma.toLowerCase()) ?? 1
        return (
          <div key={l.id}>
            {head && <h3 class="pad">{head}</h3>}
            <div class="item row" role="button" tabIndex={0} onClick={() => (open.value = l)}>
              <div class="grow">
                <div>
                  <b class="big">{l.lemma}</b>
                  {l.word.toLowerCase() !== l.lemma.toLowerCase() && <span class="small dim">  ← {l.word}</span>}
                  {n > 1 && <span class="small ter">  {n}×</span>}
                </div>
                <i class="small dim clamp2">{l.sentence}</i>
                <div class="tiny ellipsis">{title(l.book)}</div>
              </div>
              <IconButton
                icon={s ? 'star' : 'star_border'} class={s ? 'accent filled' : ''} label={t(s ? 'word_unsave' : 'word_save')}
                onClick={() => {
                  if (s) return removeWord(s)
                  // the meaning comes from the dictionary when the word is first shown on a card
                  store.addWord({ word: l.lemma, meaning: '', ipa: '', sentence: l.sentence, book: l.book, block: l.block, off: l.off })
                  message(t('word_saved', l.lemma))
                }}
              />
            </div>
          </div>
        )
      })}
      {o && (
        <Sheet onClose={() => (open.value = null)}>
          <LookupPanel sheet q={query(o)} onClose={() => (open.value = null)} />
          {library.get(o.book) && <Button kind="text" onClick={() => ((open.value = null), openBook(o.book, o.block, o.off))}>{t('show_in_book')}</Button>}
        </Sheet>
      )}
      {confirm.value && <Confirm title={t('clear_lookups')} text={t('clear_lookups_text')} ok={t('clear')} onOk={() => store.clearLookups()} onClose={() => (confirm.value = false)} />}
    </>
  )
}

function Highlights() {
  const all = store.allHighlights()
  if (!all.length) return <EmptyState icon="format_color_text" title={t('no_highlights_title')} text={t('no_highlights_text')} />
  return (
    <>
      <div class="row end">
        <Button kind="text" onClick={() => shareFile('ReadLex-highlights.md', 'text/markdown', highlightsMarkdown([...all], (b) => title(b) || 'ReadLex', t('highlights')))}>{t('export_highlights')}</Button>
      </div>
      {all.map((h) => <HighlightRow key={h.id} h={h} book={title(h.book)} source={title(h.book)} onClick={() => openBook(h.book, h.b1, h.o1)} />)}
    </>
  )
}
