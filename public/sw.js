// Offline use: the page comes from the network when there is one (so a new version is seen at once), everything the
// app loads is kept. Dictionaries, translation models and the data of the
// text recognition are kept by the app itself, not here.
const CACHE = 'readlex-1'

self.addEventListener('install', (e) => {
  self.skipWaiting()
  e.waitUntil(
    (async () => {
      const cache = await caches.open(CACHE)
      const page = await fetch('./', { cache: 'no-cache' })
      await cache.put('./', page.clone())
      const files = await fetch('files.json', { cache: 'no-cache' }).then((r) => (r.ok ? r.json() : []))
      await Promise.all(files.map(async (f) => (await cache.match(f, { ignoreVary: true })) || cache.add(f)))
    })(),
  )
})
self.addEventListener('activate', (e) => e.waitUntil(self.clients.claim()))

self.addEventListener('fetch', (e) => {
  const url = new URL(e.request.url)
  const scope = new URL(self.registration.scope)
  if (e.request.method !== 'GET' || url.origin !== scope.origin || !url.pathname.startsWith(scope.pathname)) return
  const path = url.pathname.slice(scope.pathname.length)
  if (/^(packs|ocr)\//.test(path)) return
  e.respondWith(e.request.mode === 'navigate' ? page(e.request) : file(e.request, path))
})

async function page(request) {
  const cache = await caches.open(CACHE)
  try {
    const r = await fetch(request, { signal: AbortSignal.timeout(4000) })
    if (r.ok) {
      await cache.put('./', r.clone())
      void tidy(cache, await r.clone().text())
    }
    return r
  } catch {
    return (await cache.match('./', { ignoreVary: true })) ?? Response.error()
  }
}

/** Forgets the files of older versions (their names carry a hash) once the new page has been loaded. */
async function tidy(cache, html) {
  const entry = html.match(/assets\/index-[\w-]+\.js/)?.[0]
  const r = await fetch('files.json', { cache: 'no-cache' }).catch(() => null)
  if (!entry || !r?.ok) return
  const files = await r.json()
  if (!files.includes(entry)) return
  await Promise.all(files.map(async (f) => (await cache.match(f, { ignoreVary: true })) || cache.add(f).catch(() => {})))
  for (const k of await cache.keys()) {
    const p = k.url.slice(self.registration.scope.length)
    if (p.startsWith('assets/') && !files.includes(p)) await cache.delete(k)
  }
}

async function file(request, path) {
  const cache = await caches.open(CACHE)
  const have = await cache.match(request, { ignoreVary: true })
  // names with a hash never change; the large helpers change with the packages only
  if (have && /^(assets|bergamot|pdfjs|tesseract)\//.test(path)) return have
  try {
    const r = await fetch(request)
    if (r.ok && r.status === 200) await cache.put(request, r.clone())
    return r
  } catch (e) {
    if (have) return have
    throw e
  }
}
