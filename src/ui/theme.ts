/** The colour schemes of the app (Material 3 roles) and the colours of the page. */
import { effect, signal } from '@preact/signals'
import { prefs } from '../lib/prefs'

const ROLES = ['primary', 'on-primary', 'primary-c', 'on-primary-c', 'secondary', 'secondary-c', 'on-secondary-c', 'tertiary', 'tertiary-c', 'on-tertiary-c', 'surface', 'on-surface', 'surface-v', 'on-surface-v', 'outline', 'outline-v']
const S: Record<string, [string, string]> = {
  teal: [
    '00677F FFFFFF B7EAFF 001F28 4C626A CFE6F0 071E25 8A5100 FFDCBC 2C1600 F7FAFC 181C1E DCE4E8 40484B 70787C C0C8CC',
    '5DD5FB 003543 004E60 B7EAFF B3CAD4 354A52 CFE6F0 FFB86E 693C00 FFDCBC 101416 E0E3E5 40484B C0C8CC 8A9296 40484B',
  ],
  blue: [
    '0061A4 FFFFFF D1E4FF 001D36 535F70 D7E3F7 101C2B 6B5778 F2DAFF 251431 F8F9FF 1A1C1E DFE2EB 43474E 73777F C3C7CF',
    '9ECAFF 003258 00497D D1E4FF BBC7DB 3B4858 D7E3F7 D6BEE4 523F5F F2DAFF 111418 E2E2E6 43474E C3C7CF 8D9199 43474E',
  ],
  green: [
    '386A20 FFFFFF B7F397 042100 55624C D9E7CB 131F0D 386666 BBEBEB 002020 F8FAF0 1A1C18 DFE4D7 43483E 73796D C3C8BB',
    '9CD67D 0C3900 205107 B7F397 BDCBB0 3E4A35 D9E7CB A0CFCF 1E4E4E BBEBEB 12140F E3E3DC 43483E C3C8BB 8D9286 43483E',
  ],
  lavender: [
    '6B5598 FFFFFF EBDDFF 250F50 635B70 E9DEF8 1F182B 7E525E FFD9E1 31101B FDF7FF 1D1B1E E7E0EB 49454E 7A757F CBC4CF',
    'D4BBFF 3B2667 533D7F EBDDFF CDC2DB 4B4358 E9DEF8 F0B7C5 643B47 FFD9E1 151318 E7E1E5 49454E CBC4CF 948F99 49454E',
  ],
}
export const COLORS = Object.keys(S)
export const swatch = (c: string, dark: boolean) => '#' + (S[c] ?? S.teal)[dark ? 1 : 0].slice(0, 6)

const rgb = (h: string) => [0, 2, 4].map((i) => parseInt(h.slice(i, i + 2), 16))
function mix(a: string, b: string, t: number) {
  const y = rgb(b)
  return '#' + rgb(a).map((x, i) => Math.round(x + (y[i] - x) * t).toString(16).padStart(2, '0')).join('')
}

const system = matchMedia('(prefers-color-scheme: dark)')
const systemDark = signal(system.matches)
system.addEventListener('change', (e) => (systemDark.value = e.matches))
export const isDark = () => (prefs.mode === 'system' ? systemDark.value : prefs.mode === 'dark')

/** The colour around the page on top (status bar): the screen's own when it is not the app's surface. */
export const barColor = signal<string | null>(null)

export function startTheme() {
  effect(() => {
    const dark = isDark()
    const v = (S[prefs.color] ?? S.teal)[dark ? 1 : 0].split(' ')
    const root = document.documentElement
    ROLES.forEach((r, i) => root.style.setProperty('--' + r, '#' + v[i]))
    ;(dark ? [0.05, 0.08, 0.11, 0.14] : [0.035, 0.06, 0.085, 0.11]).forEach((x, i) => root.style.setProperty('--c' + (i + 1), mix(v[10], v[0], x)))
    root.style.colorScheme = dark ? 'dark' : 'light'
    root.classList.toggle('dark', dark)
    document.querySelector('meta[name=theme-color]')?.setAttribute('content', barColor.value ?? '#' + v[10])
  })
}

// ------------------------------------------------------------------ the page

export interface PageColors {
  bg: string
  fg: string
  dim: string
  dark: boolean
}
export function pageColors(page: string, appDark: boolean): PageColors {
  switch (page) {
    case 'white':
      return { bg: '#ffffff', fg: '#1a1a1a', dim: '#6b6b6b', dark: false }
    case 'sepia':
      return { bg: '#f4ecd8', fg: '#3b3024', dim: '#7a6a55', dark: false }
    case 'gray':
      return { bg: '#3a3c3f', fg: '#e4e4e4', dim: '#a9abae', dark: true }
    case 'black':
      return { bg: '#000000', fg: '#cacaca', dim: '#8a8a8a', dark: true }
    case 'sun':
      return { bg: '#ffffff', fg: '#000000', dim: '#333333', dark: false }
    default:
      return appDark ? { bg: '#131416', fg: '#dcdcdc', dim: '#9a9a9a', dark: true } : { bg: '#fcfbf8', fg: '#1e1e1e', dim: '#6e6e6e', dark: false }
  }
}

/**
 * The reader's own brightness 0..1. A web page cannot set the brightness of the screen: below DIM a dark layer covers
 * the page (darker than the phone's minimum), above SUN the page is black on white with a heavier font.
 */
export const Brightness = {
  DIM: 0.6,
  SUN: 0.9,
  shade: (v: number) => (v >= 0.6 ? 0 : (1 - v / 0.6) * 0.82),
  sun: (v: number) => v >= 0.9,
}

export const HL_COLORS = ['#ffd54f', '#81c784', '#64b5f6', '#f48fb1', '#ffb74d']
export const hlColor = (i: number) => HL_COLORS[Math.max(0, Math.min(HL_COLORS.length - 1, i))]
