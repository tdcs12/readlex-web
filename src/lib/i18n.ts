import { signal } from '@preact/signals'
import en from '../i18n/en.json'
import { extra } from '../i18n/extra'
import { prefs } from './prefs'

type Strings = Record<string, string | Record<string, string>>
const files = import.meta.glob<{ default: Strings }>('../i18n/*.json')

export const UI_LANGS = ['en', 'hu', 'de', 'fr', 'es', 'it', 'pt', 'nl', 'pl', 'cs', 'sk', 'ro']

const lang = signal('en')
const strings = signal<Strings>({ ...(en as Strings), ...extra.en })

/** The app's language: the chosen one, or the first language of the phone the app speaks. */
export function wantedLang(): string {
  if (prefs.uiLang) return prefs.uiLang
  for (const l of navigator.languages ?? [navigator.language]) {
    const b = l.slice(0, 2).toLowerCase()
    if (UI_LANGS.includes(b)) return b
  }
  return 'en'
}

export async function loadLang() {
  const l = wantedLang()
  const s: Strings = { ...(en as Strings) }
  if (l !== 'en') {
    const m = await files[`../i18n/${l}.json`]?.()
    for (const [k, v] of Object.entries(m?.default ?? {})) s[k] = v
  }
  // the translator is Bergamot here, not Google ML Kit
  for (const [k, v] of Object.entries(s)) if (typeof v === 'string' && v.includes('Google ML Kit')) s[k] = v.replaceAll('Google ML Kit', 'Bergamot')
  strings.value = { ...s, ...extra.en, ...(extra[l] ?? {}) }
  lang.value = l
  document.documentElement.lang = l
}

export const uiLang = () => lang.value

function format(s: string, args: unknown[]): string {
  let next = 0
  return s.replace(/%(?:(\d+)\$)?([ds%])/g, (_, n, kind) => (kind === '%' ? '%' : String(args[n ? Number(n) - 1 : next++] ?? '')))
}

export function t(key: string, ...args: unknown[]): string {
  const v = strings.value[key]
  if (typeof v !== 'string') return key
  return args.length || v.includes('%%') ? format(v, args) : v
}

/** Plural: the form for {@code n}, filled with the arguments ({@code n} when there are none). */
export function tn(key: string, n: number, ...args: unknown[]): string {
  const v = strings.value[key]
  if (!v || typeof v === 'string') return key
  const form = v[new Intl.PluralRules(lang.value).select(n)] ?? v.other
  return format(form, args.length ? args : [n])
}

/** "angol", "magyar"… in the app's language. */
export function langName(code: string): string {
  try {
    return new Intl.DisplayNames([lang.value], { type: 'language' }).of(code) ?? code
  } catch {
    return code
  }
}

export const cap = (s: string) => (s ? s[0].toLocaleUpperCase(lang.value) + s.slice(1) : s)

const df = (o: Intl.DateTimeFormatOptions) => new Intl.DateTimeFormat(lang.value, o)
export const fmtDate = (ms: number, o: Intl.DateTimeFormatOptions = { dateStyle: 'medium' }) => df(o).format(ms)
export const shortDate = (day: string) => df({ month: 'short', day: 'numeric' }).format(new Date(day + 'T12:00'))
export const fmtNum = (n: number) => new Intl.NumberFormat(lang.value).format(n)

export function mb(bytes: number): string {
  const m = bytes / 1048576
  return `${new Intl.NumberFormat(lang.value, { maximumFractionDigits: m < 10 ? 1 : 0 }).format(m)} MB`
}

/** "5 minutes ago", "yesterday"… */
export function ago(ms: number): string {
  const s = (ms - Date.now()) / 1000
  const f = new Intl.RelativeTimeFormat(lang.value, { numeric: 'auto' })
  const a = Math.abs(s)
  if (a < 60) return f.format(0, 'minute')
  if (a < 3600) return f.format(Math.round(s / 60), 'minute')
  if (a < 86400) return f.format(Math.round(s / 3600), 'hour')
  if (a < 7 * 86400) return f.format(Math.round(s / 86400), 'day')
  return fmtDate(ms)
}

/** "1 h 25 min" / "25 min". */
export function readTime(seconds: number): string {
  const h = Math.floor(seconds / 3600)
  const m = Math.floor(seconds / 60) % 60
  return h > 0 ? t('duration_hm', h, m) : t('duration_m', m)
}
