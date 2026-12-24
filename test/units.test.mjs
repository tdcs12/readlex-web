// The checks of the original's CoreTest.java on the port, and the readers compiled from Java against stored results
// (made by the original on the JVM). Run after "npm run core".
import assert from 'node:assert/strict'
import { createHash } from 'node:crypto'
import { openAsBlob, readdirSync, readFileSync } from 'node:fs'
import { after, before, test } from 'node:test'
import { createServer } from 'vite'

const dir = new URL('./parity/', import.meta.url).pathname
let vite, d, text, srs, reading
before(async () => {
  vite = await createServer({ server: { middlewareMode: true, hmr: false, ws: false }, appType: 'custom', logLevel: 'error', optimizeDeps: { noDiscovery: true } })
  const { Dict } = await vite.ssrLoadModule('/src/lib/dict.ts')
  const { Rld } = await vite.ssrLoadModule('/src/lib/rld.ts')
  text = await vite.ssrLoadModule('/src/lib/text.ts')
  srs = await vite.ssrLoadModule('/src/lib/srs.ts')
  reading = await vite.ssrLoadModule('/src/lib/reading.ts')
  const packs = []
  for (const f of readdirSync(dir + 'packs')) {
    const rld = await Rld.open(await openAsBlob(dir + 'packs/' + f))
    const m = rld.meta
    packs.push({ id: m.id, name: m.name, type: m.type, from: m.from, to: m.to, rank: Number(m.rank ?? 50), rld })
  }
  d = new Dict(packs)
})
after(() => vite.close())
const keys = (r) => r.heads.map((h) => h.key)

test('base forms and merged dictionaries', async () => {
  let r = await d.lookup('ran', 'en', 'hu')
  assert.deepEqual(keys(r), ['run'])
  const run = r.heads[0]
  assert.ok(run.base)
  const all = [...run.trs.flatMap((t) => t.groups.flatMap((g) => g.words)), ...run.more]
  assert.equal(new Set(all).size, all.length, 'no repeated translation')
  for (const w of ['fut', 'szalad', 'rohan', 'vezet']) assert.ok(all.includes(w), w)
  assert.ok(run.more.includes('rohan') && !run.more.includes('fut'))
  assert.equal(run.ipa, '/ɹʌn/')
  assert.equal(run.defs.reduce((n, x) => n + x.senses.length, 0), 2)
  assert.ok(run.sources.size >= 3)
  assert.deepEqual(keys(await d.lookup('running', 'en', 'hu')), ['run', 'running'])
  assert.deepEqual(keys(await d.lookup('rated', 'en', 'hu')), ['rate'])
  r = await d.lookup('walked', 'en', 'hu')
  assert.deepEqual([keys(r), r.shortTranslation(3)], [['walk'], 'sétál'])
  r = await d.lookup('went', 'en', 'hu')
  assert.deepEqual([keys(r), r.lemma], [['go'], 'go'])
  assert.equal((await d.lookup('Don’t', 'en', 'hu')).heads.length, 1)
  r = await d.lookup('colour', 'en', 'hu')
  assert.deepEqual([r.heads.length, r.heads[0].key, r.shortTranslation(2)], [2, 'color', 'szín'])
  r = await d.lookup('dogs', 'en', 'hu')
  assert.deepEqual([r.heads[0].key, r.shortTranslation(2)], ['dog', 'kutya, eb'])
  assert.ok((await d.lookup('xyzzy', 'en', 'hu')).empty)
  assert.ok(d.covers('en') && !d.covers('de'))
})

test('Latin, and Hungarian through English', async () => {
  let r = await d.lookup('Amāvit', 'la', 'hu')
  assert.deepEqual(keys(r), ['amo'])
  assert.equal(r.heads[0].defs[0].lang, 'en')
  assert.equal(r.pivot[0].english, 'love')
  assert.ok(r.pivot[0].words.includes('szeret') && r.shortTranslation(3).startsWith('szeret'))
  r = await d.lookup('belli', 'la', 'hu')
  assert.deepEqual([r.heads[0].key, r.shortTranslation(2)], ['bellum', 'háború'])
  assert.equal((await d.lookup('belli', 'la', 'en')).pivot.length, 0)
  r = await d.lookupAny('bellum', 'en', 'hu')
  assert.ok(!r.empty && r.lang === 'la')
  assert.ok((await d.lookup('love', 'en', 'la')).shortTranslation(3).startsWith('amō'))
})

test('words and sentences', () => {
  const c = text.candidates
  assert.ok(c('stopped').includes('stop') && c('cities')[0] === 'city' && c('lying').includes('lie') && c('knives').includes('knife'))
  assert.equal(text.lemmaKey('йод', 'ru'), 'йод')
  const s = 'He didn’t know the well-known man. She left. Then it rained.'
  assert.equal(s.slice(...text.wordAt(s, 5)), 'didn’t')
  assert.equal(s.slice(...text.wordAt(s, 22)), 'well-known')
  assert.equal(s.slice(...text.sentenceAt(s, 40, 'en')), 'He didn’t know the well-known man. She left.')
  assert.equal(text.allWords(s).length, 11)
})

test('spaced repetition', () => {
  let w = { due: 0, ivl: 0, ease: 2.5, reps: 0, lapses: 0 }
  const days = [1, 3, 7.5, 18.75]
  for (const n of days) assert.equal((w = srs.next(w, 2, 0)).due, n * 86_400_000)
  w = srs.next(w, 0, 0)
  assert.deepEqual([w.due, w.reps, w.lapses], [60_000, 0, 1])
})

test('reading streak and its freezes', () => {
  const day = (n) => `2026-03-${String(n).padStart(2, '0')}`
  const days = new Map([1, 2, 3, 4, 5, 6, 7, 9].map((n) => [day(n), 600]))
  let r = reading.streakRun(days, day(10), 600)
  assert.deepEqual([r.streak, r.freezes, [...r.frozen]], [8, 0, [day(8)]])
  r = reading.streakRun(days, day(12), 600)
  assert.deepEqual([r.streak, r.best], [0, 8])
})

test('book readers give what the original gives', async () => {
  const core = await import('../src/generated/core.js')
  const expected = JSON.parse(readFileSync(dir + 'expected.json'))
  for (const f of readdirSync(dir + 'samples')) {
    const s = core.convert(new Int8Array(readFileSync(dir + 'samples/' + f)), f, 'hu', null)
    const h = createHash('sha256').update(s)
    for (const [id] of JSON.parse(s).images ?? []) h.update(new Uint8Array(core.image(id)))
    assert.equal(h.digest('hex'), expected[f], f)
  }
})
