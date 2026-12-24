/** A highlight drawn as a picture to share: the quote and the book, in the highlight's colour. 1080 × 1350. */
import { useEffect, useRef, useState } from 'preact/hooks'
import { shareFile } from '../lib/export'
import { t } from '../lib/i18n'
import type { Highlight } from '../lib/store'
import { Button, Chip, Dialog } from './kit'
import { hlColor } from './theme'

const W = 1080
const H = 1350
type Look = 'light' | 'dark' | 'color'

function mix(a: string, b: string, k: number) {
  const p = (h: string, i: number) => parseInt(h.slice(1 + 2 * i, 3 + 2 * i), 16)
  return '#' + [0, 1, 2].map((i) => Math.round(p(a, i) * (1 - k) + p(b, i) * k).toString(16).padStart(2, '0')).join('')
}

function wrap(g: CanvasRenderingContext2D, text: string, width: number): string[] {
  const out: string[] = []
  let line = ''
  for (const w of text.split(' ')) {
    const next = line ? line + ' ' + w : w
    if (line && g.measureText(next).width > width) {
      out.push(line)
      line = w
    } else line = next
  }
  out.push(line)
  return out
}

function draw(c: HTMLCanvasElement, text: string, source: string, color: string, look: Look) {
  c.width = W
  c.height = H
  const g = c.getContext('2d')!
  const black = '#000000'
  const white = '#ffffff'
  const [bg1, bg2, fg, mark] =
    look === 'dark'
      ? ['#1b1b22', '#101014', '#edeae4', mix(color, white, 0.1)]
      : look === 'color'
        ? [mix(color, white, 0.25), mix(color, black, 0.12), '#1e1c18', mix(color, black, 0.55)]
        : ['#fbf8f1', '#f1ebdd', '#26231e', mix(color, black, 0.45)]
  const bg = g.createLinearGradient(0, 0, W, H)
  bg.addColorStop(0, bg1)
  bg.addColorStop(1, bg2)
  g.fillStyle = bg
  g.fillRect(0, 0, W, H)
  const pad = 104
  g.fillStyle = mark
  g.fillRect(pad - 44, 300, 12, H - 600)
  g.font = 'bold 260px Georgia, serif'
  g.fillText('“', pad - 12, 300)
  // the quote, as large as it fits
  const width = W - 2 * pad
  const top = 330
  const room = H - top - 250
  const body = text.trim().replace(/\s+/g, ' ')
  let size = 66
  let lines: string[]
  for (;;) {
    g.font = `${size}px Georgia, serif`
    lines = wrap(g, body, width)
    if (lines.length * size * 1.4 <= room || size <= 32) break
    size -= 3
  }
  const max = Math.floor(room / (size * 1.4))
  if (lines.length > max) lines = [...lines.slice(0, max - 1), lines[max - 1] + '…']
  g.fillStyle = fg
  const y = top + (room - lines.length * size * 1.4) / 3
  lines.forEach((l, i) => g.fillText(l, pad, y + size * 1.4 * i + size))
  g.globalAlpha = 0.85
  g.font = 'bold 36px system-ui, sans-serif'
  let src = source.trim() ? '— ' + source : ''
  while (src.length > 4 && g.measureText(src).width > width) src = src.slice(0, -2) + '…'
  g.fillText(src, pad, H - 150)
  g.globalAlpha = 0.47
  g.font = '28px system-ui, sans-serif'
  g.textAlign = 'right'
  g.fillText('R E A D L E X', W - pad, H - 72)
}

export function QuoteCard({ h, source, onClose }: { h: Highlight; source: string; onClose: () => void }) {
  const [look, setLook] = useState<Look>('light')
  const canvas = useRef<HTMLCanvasElement>(null)
  useEffect(() => draw(canvas.current!, h.text, source, hlColor(h.color), look), [look])
  // the picture is ready before the tap: iOS opens the share sheet only straight from it
  const share = () => {
    const bin = atob(canvas.current!.toDataURL('image/png').split(',')[1])
    void shareFile('ReadLex.png', 'image/png', Uint8Array.from(bin, (c) => c.charCodeAt(0)))
  }
  return (
    <Dialog
      title={t('qc_title')}
      onClose={onClose}
      actions={
        <>
          <Button kind="text" onClick={onClose}>{t('close')}</Button>
          <Button kind="text" onClick={share}>{t('share')}</Button>
        </>
      }
    >
      <canvas ref={canvas} class="quote" />
      <div class="chips">
        {(['light', 'dark', 'color'] as Look[]).map((k) => (
          <Chip key={k} on={look === k} onClick={() => setLook(k)}>{t('qc_' + k)}</Chip>
        ))}
      </div>
    </Dialog>
  )
}
