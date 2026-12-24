/** Settings, dictionaries and voices. */
import { useSignal } from '@preact/signals'
import type { ComponentChildren } from 'preact'
import { useEffect } from 'preact/hooks'
import { dictsFrom, downloadPack, message, pickFiles, push } from '../app'
import { dicts, type PackInfo } from '../lib/dicts'
import { cap, fmtNum, langName, loadLang, mb, t, tn, UI_LANGS } from '../lib/i18n'
import { library } from '../lib/library'
import { prefs, setVoice } from '../lib/prefs'
import { bestVoice, say, voices, voicesOf } from '../lib/speech'
import { deleteModels, downloadModels, modelProgress, models, modelsReady } from '../lib/translate'
import { Button, Chip, ChoiceDialog, Dialog, Icon, IconButton, LangPick, Progress, READ_LANGS, Segmented, Slider, Switch, Toggle, TopBar } from './kit'
import { COLORS, isDark, swatch } from './theme'

function ownName(code: string): string {
  try {
    const n = new Intl.DisplayNames([code], { type: 'language' }).of(code) ?? code
    return n[0].toLocaleUpperCase(code) + n.slice(1)
  } catch {
    return code
  }
}

function Item({ title, sub, onClick }: { title: string; sub: string; onClick: () => void }) {
  return (
    <button type="button" class="row pad setting" onClick={onClick}>
      <div class="grow">
        <div>{title}</div>
        <div class="sub">{sub}</div>
      </div>
      <Icon name="keyboard_arrow_right" />
    </button>
  )
}
const Label = ({ children }: { children: ComponentChildren }) => <div class="set-label">{children}</div>
function Numbers({ value, options, label, onPick }: { value: number; options: number[]; label: (n: number) => string; onPick: (n: number) => void }) {
  return <div class="chips scroll inset">{options.map((n) => <Chip key={n} on={n === value} onClick={() => onPick(n)}>{label(n)}</Chip>)}</div>
}

export function SettingsScreen() {
  const dialog = useSignal<'lang' | 'target' | null>(null)
  return (
    <div class="screen">
      <TopBar title={t('settings')} />
      <main class="content settings">
        <h3>{t('set_appearance')}</h3>
        <Label>{t('set_mode')}</Label>
        <div class="inset"><Segmented value={prefs.mode} onPick={(k) => (prefs.mode = k)} options={['system', 'light', 'dark'].map((k) => [k, t('mode_' + k)])} /></div>
        <Label>{t('set_color')}</Label>
        <div class="row inset swatches">
          {COLORS.map((c) => (
            <button type="button" key={c} class={prefs.color === c ? 'on' : ''} aria-pressed={prefs.color === c} onClick={() => (prefs.color = c)}>
              <i style={{ background: swatch(c, isDark()) }}>{prefs.color === c && <Icon name="check" />}</i>
              <span>{t('color_' + c)}</span>
            </button>
          ))}
        </div>
        <Item title={t('set_language')} sub={prefs.uiLang ? ownName(prefs.uiLang) : t('phone_language')} onClick={() => (dialog.value = 'lang')} />

        <h3>{t('set_reading')}</h3>
        <Label>{t('page_color')}</Label>
        <div class="chips scroll inset">
          {['auto', 'white', 'sepia', 'gray', 'black'].map((k) => <Chip key={k} on={prefs.page === k} onClick={() => (prefs.page = k)}>{t('page_' + k)}</Chip>)}
        </div>
        <Toggle title={t('set_screen_on')} value={prefs.keepScreenOn} onChange={(v) => (prefs.keepScreenOn = v)} />
        <Toggle title={t('streak_set')} sub={t('streak_set_sub')} value={prefs.streakOn} onChange={(v) => (prefs.streakOn = v)} />
        {prefs.streakOn && (
          <>
            <Label>{t('streak_goal')}</Label>
            <Numbers value={prefs.readGoal} options={[5, 10, 15, 30]} label={(n) => t('streak_min', n)} onPick={(n) => (prefs.readGoal = n)} />
          </>
        )}
        <p class="small dim inset">{t('set_reading_hint')}</p>

        <h3>{t('read_aloud')}</h3>
        <Item title={t('voices')} sub={t('voices_sub')} onClick={() => push({ name: 'voices' })} />

        <h3>{t('set_dictionary')}</h3>
        <Item title={t('dictionaries')} sub={t('dictionaries_sub')} onClick={() => push({ name: 'dictionaries' })} />
        <Item title={t('set_target')} sub={cap(langName(prefs.target))} onClick={() => (dialog.value = 'target')} />
        <Toggle title={t('set_translation_first')} sub={t('set_translation_first_sub')} value={prefs.translationFirst} onChange={(v) => (prefs.translationFirst = v)} />
        <Label>{t('set_accent')}</Label>
        <div class="inset"><Segmented value={prefs.accent} onPick={(k) => (prefs.accent = k)} options={[['us', t('accent_us')], ['uk', t('accent_uk')]]} /></div>
        <Toggle title={t('set_collect')} sub={t('set_collect_sub')} value={prefs.collectLookups} onChange={(v) => (prefs.collectLookups = v)} />
        <Toggle title={t('set_mark')} sub={t('set_mark_sub')} value={prefs.markWords} onChange={(v) => (prefs.markWords = v)} />

        <h3>{t('set_learning')}</h3>
        <Label>{t('set_new_per_day')}</Label>
        <Numbers value={prefs.newPerDay} options={[5, 10, 15, 20, 30, 50]} label={String} onPick={(n) => (prefs.newPerDay = n)} />
        <Label>{t('set_direction')}</Label>
        <div class="inset"><Segmented value={prefs.direction} onPick={(k) => (prefs.direction = k)} options={['fwd', 'rev', 'mixed'].map((k) => [k, t('dir_' + k)])} /></div>

        <h3>{t('set_about')}</h3>
        <p class="inset">{t('about_text', __VERSION__)}</p>
        <p class="inset small dim">{t('about_sources')}</p>
      </main>
      {dialog.value === 'lang' && <ChoiceDialog title={t('set_language')} options={['', ...UI_LANGS]} value={prefs.uiLang} label={(l) => (l ? ownName(l) : t('phone_language'))} onClose={() => (dialog.value = null)} onPick={(l) => ((prefs.uiLang = l), void loadLang())} />}
      {dialog.value === 'target' && <ChoiceDialog title={t('set_target')} options={UI_LANGS} value={prefs.target} label={(l) => cap(langName(l))} onClose={() => (dialog.value = null)} onPick={(l) => (prefs.target = l)} />}
    </div>
  )
}

// ------------------------------------------------------------------ dictionaries

export function DictsScreen() {
  const recent = [...library.books.value].sort((a, b) => Math.max(b.opened, b.added) - Math.max(a.opened, a.added))[0]
  const from = useSignal(dictsFrom.value ?? recent?.lang ?? 'en')
  const to = useSignal(prefs.target)
  const files = useSignal<File[] | null>(null)
  const busy = useSignal(false)
  useEffect(() => {
    dictsFrom.value = null
    if (!dicts.available.value.length) void dicts.refresh()
  }, [])
  dicts.version.value
  const available = dicts.available.value
  const f = from.value
  const o = to.value
  const rec = dicts.recommended(f, o)
  const others = dicts.others(f, o)
  const shown = new Set([...rec, ...others].map((p) => p.id))
  const rest = dicts.installed.value.filter((p) => p.type !== 'forms' && !shown.has(p.id))
  const missing = rec.filter((p) => !dicts.isInstalled(p.id))
  const via = f !== 'en' && o !== 'en' && f !== o && !rec.some((p) => p.type === 'tr' && p.from === f && p.to === o)
  const group = (title: string, l: PackInfo[]) =>
    l.length > 0 && (
      <>
        <h3>{title}</h3>
        {l.map((p) => <PackCard key={p.id} p={p} />)}
      </>
    )
  return (
    <div class="screen">
      <TopBar title={t('dictionaries')} actions={<IconButton icon="refresh" label={t('refresh')} onClick={() => void dicts.refresh()} />} />
      <main class="content padded">
        <p class="dim">{t('dicts_intro')}</p>
        {!available.length &&
          (dicts.indexOk.value === false ? (
            <div class="card err">
              <div class="row"><Icon name="cloud_off" /><span class="grow">{t(navigator.onLine ? 'dicts_unavailable' : 'dicts_offline')}</span></div>
              <Button kind="tonal" onClick={() => void dicts.refresh()}>{t('retry')}</Button>
            </div>
          ) : (
            <Progress />
          ))}
        <div class="card pri">
          <LangPick label={t('dict_pick_from')} value={f} options={available.length ? dicts.languages() : READ_LANGS} onPick={(l) => (from.value = l)} />
          <LangPick label={t('dict_pick_to')} value={o} options={READ_LANGS.filter((l) => l !== 'la')} onPick={(l) => (to.value = l)} />
          {via && <div class="small">{t('dict_via_english_note', cap(langName(f)), langName(o))}</div>}
          {!rec.length ? (
            <div>{t('dict_pair_none')}</div>
          ) : !missing.length ? (
            <b>{t('dict_pair_ready')}</b>
          ) : (
            <Button icon="download" disabled={dicts.progress.value.size > 0} onClick={async () => { for (const p of missing) await downloadPack(p) }}>
              {t('download_size', mb(missing.reduce((a, p) => a + p.size, 0)))}
            </Button>
          )}
        </div>
        {group(t('dict_recommended_pair', cap(langName(f)), langName(o)), rec)}
        {group(t('dict_more_pair'), others)}
        {group(t('dict_installed_other'), rest)}
        <TranslationCard />
        <div class="card">
          <b>{t('dict_import')}</b>
          <p class="dim">{t('dict_import_text')}</p>
          {busy.value ? <Progress /> : <Button kind="outlined" icon="file_open" onClick={() => pickFiles((l) => l.length && (files.value = l))}>{t('dict_import_button')}</Button>}
        </div>
      </main>
      {files.value && (
        <PairDialog
          onClose={() => (files.value = null)}
          onOk={async (a, b) => {
            const l = files.value!
            files.value = null
            busy.value = true
            const name = await dicts.importStarDict(l, a, b)
            busy.value = false
            message(name === null ? t('dict_import_failed') : t('dict_imported', name))
          }}
        />
      )}
    </div>
  )
}

function PairDialog({ onClose, onOk }: { onClose: () => void; onOk: (from: string, to: string) => void }) {
  const from = useSignal('en')
  const to = useSignal('hu')
  return (
    <Dialog
      title={t('dict_import_langs')} onClose={onClose}
      actions={
        <>
          <Button kind="text" onClick={onClose}>{t('cancel')}</Button>
          <Button kind="text" onClick={() => onOk(from.value, to.value)}>{t('dict_import_button')}</Button>
        </>
      }
    >
      <LangPick label={t('dict_lang_from')} value={from.value} options={READ_LANGS} onPick={(l) => (from.value = l)} />
      <LangPick label={t('dict_lang_to')} value={to.value} options={READ_LANGS} onPick={(l) => (to.value = l)} />
    </Dialog>
  )
}

function PackCard({ p }: { p: PackInfo }) {
  const have = dicts.installed.value.find((x) => x.id === p.id)
  const progress = dicts.progress.value.get(p.id)
  const type = p.user ? 'dict_type_own' : p.type === 'def' ? (p.to !== p.from ? 'dict_type_def_en' : 'dict_type_def') : 'dict_type_tr'
  return (
    <div class="card low pack">
      <div class="row">
        <div class="grow">
          <b>{p.name}  ·  {cap(langName(p.from))}{p.type !== 'def' && ` → ${langName(p.to)}`}</b>
          <div class="small dim">{t(type)} · {tn('entries', p.entries).replace(/\d+/, (n) => fmtNum(Number(n)))} · {mb(p.size)}</div>
        </div>
        {have && progress === undefined && <Switch label={p.name} on={dicts.enabled(p.id)} onChange={(on) => dicts.setEnabled(p.id, on)} />}
      </div>
      {(p.source || p.license) && <div class="tiny">{[p.source, p.license].filter(Boolean).join(' · ')}</div>}
      {progress !== undefined ? (
        <>
          <Progress value={progress} />
          <div class="tiny">{t('downloading_pct', Math.floor(progress * 100))}</div>
        </>
      ) : !have ? (
        <Button kind="tonal" icon="download" onClick={() => void downloadPack(p)}>{t('download_size', mb(p.size))}</Button>
      ) : (
        <div class="row">
          <b class="grow small accent">{t('installed')}</b>
          {dicts.hasUpdate(have) && <Button kind="text" onClick={() => void downloadPack(p)}>{t('update')}</Button>}
          <IconButton icon="delete" label={t('delete')} onClick={() => void dicts.delete(have)} />
        </div>
      )}
    </div>
  )
}

function TranslationCard() {
  const target = prefs.target
  const busy = useSignal(false)
  const have = models.value
  const names = [...new Set(have.flatMap((m) => m.split('-')).filter((l) => l !== 'en'))].map(langName)
  const p = modelProgress.value
  return (
    <div class="card">
      <b>{t('mlkit_title')}</b>
      <p class="dim">{t('mlkit_text', langName(target))}</p>
      <div class="small strong">{names.length ? t('mlkit_have', names.join(', ')) : t('mlkit_none')}</div>
      {busy.value ? (
        <Progress value={p ?? undefined} />
      ) : (
        <div class="chips">
          {target !== 'en' && !modelsReady('en', target) && (
            <Button
              kind="tonal"
              onClick={async () => {
                busy.value = true
                await downloadModels('en', target).catch(() => message(t('translate_failed')))
                busy.value = false
              }}
            >
              {cap(t('mlkit_download', langName(target)))}
            </Button>
          )}
          {have.length > 0 && <Button kind="text" onClick={() => void deleteModels()}>{t('mlkit_delete')}</Button>}
        </div>
      )}
    </div>
  )
}

// ------------------------------------------------------------------ voices

/** A sample sentence in the voice's own language. */
const SAMPLE: Record<string, string> = {
  hu: 'Szép napot! Ez a ReadLex felolvasó hangja.',
  en: 'Hello! This is the reading voice of ReadLex.',
  es: '¡Hola! Esta es la voz de lectura de ReadLex.',
  de: 'Hallo! Das ist die Vorlesestimme von ReadLex.',
  fr: 'Bonjour ! Voici la voix de lecture de ReadLex.',
  it: 'Ciao! Questa è la voce di lettura di ReadLex.',
  pt: 'Olá! Esta é a voz de leitura do ReadLex.',
  nl: 'Hallo! Dit is de voorleesstem van ReadLex.',
  pl: 'Cześć! To jest głos lektora ReadLex.',
  cs: 'Ahoj! Toto je předčítací hlas aplikace ReadLex.',
  sk: 'Ahoj! Toto je hlas na čítanie aplikácie ReadLex.',
  ro: 'Bună! Aceasta este vocea de citire ReadLex.',
  ru: 'Здравствуйте! Это голос для чтения ReadLex.',
}

export function VoicesScreen() {
  voices.value
  const order = [...new Set([...library.books.value.map((b) => b.lang), prefs.target, 'hu', 'en', 'es', ...READ_LANGS])].filter((l) => voicesOf(l).length)
  return (
    <div class="screen">
      <TopBar title={t('voices')} />
      <main class="content padded voices">
        <p class="dim">{t('voices_intro')}</p>
        <b>{t('speed')}  {fmtNum(prefs.ttsSpeed)}×</b>
        <Slider label={t('speed')} min={0.6} max={1.8} step={0.1} value={prefs.ttsSpeed} onInput={(v) => (prefs.ttsSpeed = Math.round(v * 10) / 10)} />
        <div class="bleed">
          <Toggle title={t('tts_follow')} value={prefs.ttsFollow} onChange={(v) => (prefs.ttsFollow = v)} />
          <Toggle title={t('tts_mixed')} sub={t('tts_mixed_sub')} value={prefs.ttsMixed} onChange={(v) => (prefs.ttsMixed = v)} />
        </div>
        {!order.length && <p class="error">{t('no_voice')}</p>}
        {order.map((l) => (
          <section key={l}>
            <h3>{cap(langName(l))}</h3>
            {voicesOf(l).map((v) => {
              const on = bestVoice(l) === v
              return (
                <div class="card low row voice-row" key={v.voiceURI + v.lang} role="radio" aria-checked={on} onClick={() => setVoice(l, v.voiceURI)}>
                  <span class={'radio' + (on ? ' on' : '')} />
                  <div class="grow">
                    <b>{v.name}</b>
                    <div class="small dim">{v.lang.replace('_', '-')}</div>
                  </div>
                  <IconButton icon="play_arrow" label={t('voice_preview')} onClick={() => say(SAMPLE[l] ?? 'ReadLex', l, v)} />
                </div>
              )
            })}
          </section>
        ))}
      </main>
    </div>
  )
}
