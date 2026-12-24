// The built site in a browser that behaves like an iPhone: a book is added, a word looked up, a passage highlighted,
// and all of it is still there after a restart without a network.
//   node test/site.mjs [chromium|webkit] [folder for screenshots]
import assert from 'node:assert/strict'
import { mkdirSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import * as playwright from 'playwright-core'
import { preview } from 'vite'

const name = process.argv[2] ?? 'chromium'
const shots = process.argv[3]
if (shots) mkdirSync(shots, { recursive: true })
const server = await preview({ preview: { port: 4180, strictPort: true }, logLevel: 'error' })
const browser = await playwright[name].launch(process.env.BROWSER_PATH ? { executablePath: process.env.BROWSER_PATH } : {})
const context = await browser.newContext({ ...playwright.devices['iPhone 15'], locale: 'hu-HU' })
const page = await context.newPage()
page.setDefaultTimeout(process.env.CI ? 20_000 : 8000)
const errors = []
page.on('pageerror', (e) => errors.push(e.stack ?? String(e)))
page.on('console', (m) => m.type() === 'error' && console.log('  console:', m.text()))
let n = 0
const shot = async (what) => shots && page.screenshot({ path: `${shots}/${name}-${++n}-${what}.png` })
const step = (s) => console.log(`${name}: ${s}`)

const spot = (word) =>
  page.evaluate((w) => {
    const all = document.createTreeWalker(document.querySelector('.page-content'), NodeFilter.SHOW_TEXT)
    while (all.nextNode()) {
      const i = all.currentNode.data.indexOf(w)
      if (i < 0) continue
      const r = document.createRange()
      r.setStart(all.currentNode, i)
      r.setEnd(all.currentNode, i + w.length)
      const b = r.getBoundingClientRect()
      return [b.x + b.width / 2, b.y + b.height / 2]
    }
  }, word)
const tap = async (word, times) => {
  const [x, y] = await spot(word)
  for (let i = 0; i < times; i++) await page.touchscreen.tap(x, y)
}

try {
  await page.goto('http://localhost:4180/')
  await page.locator('.empty .btn').waitFor()
  await shot('empty')

  step('dictionaries')
  await page.locator('.topbar .ib').first().click()
  await page.locator('.card.pri .btn.outlined').first().click()
  await page.locator('.menu button', { hasText: 'Angol' }).click()
  await page.locator('.card.pri .btn.filled').click()
  await page.waitForFunction(() => document.querySelector('.card.pri > b'), null, { timeout: 60_000 })
  await shot('dictionaries')
  await page.goBack()

  step('book')
  const file = tmpdir() + '/The Long Walk.txt'
  const line = 'The children ran quickly through the old house. Nobody knew what the strange lights meant.\n\n'
  writeFileSync(file, Array.from({ length: 12 }, (_, i) => `Chapter ${i + 1}\n\n${line.repeat(9)}`).join(''))
  const [chooser] = await Promise.all([page.waitForEvent('filechooser'), page.locator('.empty .btn').click()])
  await chooser.setFiles(file)
  await page.locator('.tip .btn').click()
  await page.locator('.tip').waitFor({ state: 'detached' })

  step('lookup')
  await tap('children', 2)
  await page.locator('.lookup .tr').first().waitFor()
  assert.match(await page.locator('.lookup').innerText(), /gyerek/)
  await shot('lookup')
  await page.locator('.lookup .ib').nth(1).click()
  await page.goBack()
  await page.locator('.lookup').waitFor({ state: 'detached' })
  await page.waitForTimeout(500)

  step('sentence')
  await tap('Nobody', 3)
  await page.locator('.gloss-row').first().waitFor()
  await page.waitForTimeout(400)
  await shot('sentence')
  await page.locator('.panel .dot').nth(1).click()
  await page.locator('.marks .hl').first().waitFor()

  step('place')
  await page.locator('.page').evaluate((e) => e.scrollTo(0, 2000))
  await page.waitForTimeout(1200)
  await page.goBack()
  await page.locator('.continue').waitFor()
  await shot('library')

  step('restart without a network')
  await page.waitForFunction(() => navigator.serviceWorker?.controller, null, { timeout: 30_000 })
  await page.waitForTimeout(1500)
  if (name === 'chromium') await context.setOffline(true) // WebKit's emulation also cuts off the service worker
  await page.reload()
  await page.locator('.continue').click()
  await page.locator('.page').waitFor()
  await page.waitForTimeout(700)
  const top = await page.locator('.page').evaluate((e) => e.scrollTop)
  assert.ok(Math.abs(top - 2000) < 60, `the place in the book: ${top}`)
  await shot('restarted')
  await page.locator('.page').evaluate((e) => e.scrollTo(0, 0)) // marks are drawn near the screen only
  await page.waitForTimeout(400)
  assert.ok((await page.locator('.marks .hl').count()) > 0, 'the highlight is kept')
  assert.ok((await page.locator('.marks .vocab').count()) > 0, 'the word is marked')
  assert.deepEqual(errors, [])
  step('ok')
} catch (e) {
  await shot('failed')
  console.error(e, errors)
  process.exitCode = 1
} finally {
  await browser.close()
  await server.close()
}
