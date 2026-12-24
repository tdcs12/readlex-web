/** Building blocks of the screens: buttons, switches, sheets, dialogs, menus. */
import { useSignal } from '@preact/signals'
import type { ComponentChildren } from 'preact'
import { createPortal } from 'preact/compat'
import { useEffect, useLayoutEffect, useRef, useState } from 'preact/hooks'
import { onBack, pop } from '../app'
import { cap, langName, t } from '../lib/i18n'
import { library, type BookInfo } from '../lib/library'
import { icons, type IconName } from './icons'

export type { IconName }
type Children = { children?: ComponentChildren }

export function Icon({ name, size = 24, class: c }: { name: IconName; size?: number; class?: string }) {
  return <span class={'icon ' + (c ?? '')} style={{ width: size, height: size }} aria-hidden dangerouslySetInnerHTML={{ __html: icons[name] }} />
}

export function IconButton({ icon, label, onClick, disabled, class: c }: { icon: IconName; label: string; onClick: () => void; disabled?: boolean; class?: string }) {
  return (
    <button type="button" class={'ib ' + (c ?? '')} aria-label={label} title={label} disabled={disabled} onClick={(e) => (e.stopPropagation(), onClick())}>
      <Icon name={icon} />
    </button>
  )
}

export function Button({ kind = 'filled', icon, onClick, disabled, class: c, children }: Children & { kind?: 'filled' | 'tonal' | 'outlined' | 'text'; icon?: IconName; onClick: () => void; disabled?: boolean; class?: string }) {
  return (
    <button type="button" class={`btn ${kind} ${c ?? ''}`} disabled={disabled} onClick={(e) => (e.stopPropagation(), onClick())}>
      {icon && <Icon name={icon} size={18} />}
      <span>{children}</span>
    </button>
  )
}

export function Chip({ on, icon, onClick, children }: Children & { on?: boolean; icon?: IconName; onClick: () => void }) {
  return (
    <button type="button" class={'chip' + (on ? ' on' : '')} aria-pressed={on} onClick={(e) => (e.stopPropagation(), onClick())}>
      {(icon || on) && <Icon name={icon ?? 'check'} size={18} />}
      {children}
    </button>
  )
}

export function Segmented<T extends string | number>({ value, options, onPick }: { value: T; options: [T, ComponentChildren][]; onPick: (v: T) => void }) {
  return (
    <div class="segmented" role="group">
      {options.map(([k, label]) => (
        <button type="button" key={k} class={k === value ? 'on' : ''} aria-pressed={k === value} onClick={() => onPick(k)}>
          {label}
        </button>
      ))}
    </div>
  )
}

export function Switch({ on, onChange, label }: { on: boolean; onChange: (v: boolean) => void; label: string }) {
  return (
    <button type="button" class="switch" role="switch" aria-checked={on} aria-label={label} onClick={(e) => (e.stopPropagation(), onChange(!on))}>
      <i />
    </button>
  )
}

export function Toggle({ title, sub, value, onChange }: { title: string; sub?: string; value: boolean; onChange: (v: boolean) => void }) {
  return (
    <div class="row pad" onClick={() => onChange(!value)}>
      <div class="grow">
        <div>{title}</div>
        {sub && <div class="sub">{sub}</div>}
      </div>
      <Switch on={value} onChange={onChange} label={title} />
    </div>
  )
}

/** Without a value: working, length unknown. */
export function Progress({ value }: { value?: number }) {
  return (
    <div class={'progress' + (value === undefined ? ' busy' : '')} role="progressbar" aria-valuenow={value === undefined ? undefined : Math.round(value * 100)}>
      <i style={value === undefined ? undefined : { width: `${Math.min(1, Math.max(0, value)) * 100}%` }} />
    </div>
  )
}

export function Slider({ value, min, max, step, label, onInput, onDone, class: c }: { value: number; min: number; max: number; step: number; label: string; onInput: (v: number) => void; onDone?: (v: number) => void; class?: string }) {
  return (
    <input
      type="range" class={'slider ' + (c ?? '')} aria-label={label} min={min} max={max} step={step} value={value}
      style={{ '--p': `${((value - min) / (max - min)) * 100}%` } as Record<string, string>}
      onInput={(e) => onInput(Number(e.currentTarget.value))}
      onChange={(e) => onDone?.(Number(e.currentTarget.value))}
    />
  )
}

export function Spinner() {
  return <div class="spinner" role="progressbar" />
}

export function TopBar({ title, actions, back = true }: { title: string; actions?: ComponentChildren; back?: boolean }) {
  return (
    <header class="topbar">
      {back && <IconButton icon="arrow_back" label={t('back')} onClick={pop} />}
      <h1>{title}</h1>
      {actions}
    </header>
  )
}

export function EmptyState({ icon, title, text, children }: Children & { icon: IconName; title: string; text: string }) {
  return (
    <div class="empty">
      <div class="badge-icon">
        <Icon name={icon} size={44} />
      </div>
      <h2>{title}</h2>
      <p>{text}</p>
      {children}
    </div>
  )
}

const over = () => document.getElementById('over')!

/** "Back" closes it while it is shown. */
export function useBack(close: () => void) {
  const f = useRef(close)
  f.current = close
  useEffect(() => onBack(() => f.current()), [])
}

export function Dialog({ title, onClose, actions, children }: Children & { title: string; onClose: () => void; actions: ComponentChildren }) {
  useBack(onClose)
  return createPortal(
    <div class="scrim center" onClick={(e) => e.target === e.currentTarget && onClose()}>
      <div class="dialog" role="dialog" aria-modal="true" aria-label={title}>
        <h2>{title}</h2>
        <div class="body">{children}</div>
        <div class="actions">{actions}</div>
      </div>
    </div>,
    over(),
  )
}

export function Confirm({ title, text, ok, onOk, onClose }: { title: string; text: string; ok: string; onOk: () => void; onClose: () => void }) {
  return (
    <Dialog
      title={title}
      onClose={onClose}
      actions={
        <>
          <Button kind="text" onClick={onClose}>{t('cancel')}</Button>
          <Button kind="text" onClick={() => (onClose(), onOk())}>{ok}</Button>
        </>
      }
    >
      <p>{text}</p>
    </Dialog>
  )
}

/** A sheet from the bottom; closed by its scrim, "back", or by pulling its top down. */
export function Sheet({ onClose, children, tall, clear, header }: Children & { onClose: () => void; tall?: boolean; clear?: boolean; header?: ComponentChildren }) {
  useBack(onClose)
  const box = useRef<HTMLDivElement>(null)
  const from = useRef<number | null>(null)
  const dy = useRef(0)
  const move = (y: number) => {
    if (from.current === null) return
    dy.current = Math.max(0, y - from.current)
    box.current!.style.transform = `translateY(${dy.current}px)`
  }
  const end = () => {
    if (from.current === null) return
    from.current = null
    if (dy.current > 90) onClose()
    else box.current!.style.transform = ''
    dy.current = 0
  }
  return createPortal(
    <div class={'scrim' + (clear ? ' clear' : '')} onClick={(e) => e.target === e.currentTarget && onClose()}>
      <div class={'sheet' + (tall ? ' tall' : '')} role="dialog" aria-modal="true" ref={box}>
        <div
          class="sheet-head"
          onPointerDown={(e) => {
            if ((e.target as Element).closest('button,input')) return
            from.current = e.clientY
            e.currentTarget.setPointerCapture(e.pointerId)
          }}
          onPointerMove={(e) => move(e.clientY)}
          onPointerUp={end}
          onPointerCancel={end}
        >
          <div class="grip" />
          {header}
        </div>
        <div class="sheet-body">{children}</div>
      </div>
    </div>,
    over(),
  )
}

export interface MenuItem {
  text: string
  icon?: IconName
  onClick: () => void
}
/** A button that opens a menu below (or above) itself. */
export function Menu({ items, button }: { items: MenuItem[]; button: (open: () => void) => ComponentChildren }) {
  const open = useSignal(false)
  const anchor = useRef<HTMLSpanElement>(null)
  return (
    <span class="menu-anchor" ref={anchor}>
      {button(() => (open.value = true))}
      {open.value && <MenuBox items={items} anchor={anchor.current!} onClose={() => (open.value = false)} />}
    </span>
  )
}
function MenuBox({ items, anchor, onClose }: { items: MenuItem[]; anchor: HTMLElement; onClose: () => void }) {
  useBack(onClose)
  const box = useRef<HTMLDivElement>(null)
  useLayoutEffect(() => {
    const a = anchor.getBoundingClientRect()
    const b = box.current!
    const { offsetWidth: w, offsetHeight: h } = b
    b.style.left = Math.max(8, Math.min(innerWidth - w - 8, a.right - w)) + 'px'
    b.style.top = Math.max(8, a.bottom + h > innerHeight - 8 ? Math.max(8, Math.min(a.top - h, innerHeight - h - 8)) : a.bottom) + 'px'
  }, [])
  return createPortal(
    <div class="scrim clear" onClick={(e) => (e.stopPropagation(), onClose())}>
      <div class="menu" role="menu" ref={box}>
        {items.map((i) => (
          <button type="button" role="menuitem" key={i.text} onClick={(e) => (e.stopPropagation(), onClose(), i.onClick())}>
            {i.icon && <Icon name={i.icon} />}
            <span>{i.text}</span>
          </button>
        ))}
      </div>
    </div>,
    over(),
  )
}
export const moreButton = (open: () => void) => <IconButton icon="more_vert" label={t('more')} onClick={open} />

/** Languages the reader knows. */
export const READ_LANGS = ['en', 'hu', 'de', 'fr', 'es', 'it', 'pt', 'nl', 'pl', 'cs', 'sk', 'ro', 'ru', 'la']

export function ChoiceDialog({ title, options, value, label, onClose, onPick }: { title: string; options: string[]; value: string; label: (o: string) => string; onClose: () => void; onPick: (o: string) => void }) {
  return (
    <Dialog title={title} onClose={onClose} actions={<Button kind="text" onClick={onClose}>{t('cancel')}</Button>}>
      {options.map((o) => (
        <button type="button" class="radio-row" role="radio" aria-checked={o === value} key={o} onClick={() => (onClose(), onPick(o))}>
          <span class={'radio' + (o === value ? ' on' : '')} />
          {label(o)}
        </button>
      ))}
    </Dialog>
  )
}

export function LangPick({ label, value, options, onPick }: { label: string; value: string; options: string[]; onPick: (l: string) => void }) {
  return (
    <div class="row lang-pick">
      <span class="grow">{label}</span>
      <Menu
        items={options.map((l) => ({ text: cap(langName(l)), onClick: () => onPick(l) }))}
        button={(open) => <Button kind="outlined" onClick={open}>{cap(langName(value))}</Button>}
      />
    </div>
  )
}

/** Cover of a book, or a coloured placeholder with its title. */
export function Cover({ book, width }: { book: BookInfo; width: number }) {
  const [url, setUrl] = useState<string | null>(null)
  useEffect(() => {
    let on = true
    if (book.hasCover) void library.cover(book.id).then((u) => on && setUrl(u))
    return () => void (on = false)
  }, [book.id])
  const size = { width, height: width * 1.5 }
  if (url) return <img class="cover" src={url} alt="" style={size} />
  let h = 0
  for (let i = 0; i < book.title.length; i++) h = (h * 31 + book.title.charCodeAt(i)) | 0
  return (
    <div class="cover" style={{ ...size, background: `hsl(${(h & 0x7fffffff) % 360} 35% 42%)`, fontSize: width < 60 ? 9 : 13 }}>
      <span>{book.title}</span>
    </div>
  )
}

const POS = ['noun', 'verb', 'adj', 'adv', 'pron', 'prep', 'conj', 'intj', 'num', 'det', 'phrase', 'abbrev']
export function posLabel(pos: string): string {
  const p = pos === 'article' ? 'det' : pos === 'prep_phrase' ? 'phrase' : pos
  return POS.includes(p) ? t('pos_' + p) : pos
}
