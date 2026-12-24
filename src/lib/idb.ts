/** A thin promise layer over IndexedDB. Everything the app keeps (besides the settings) is in one database. */
const STORES = ['kv', 'rows', 'books', 'files', 'covers', 'packs', 'models'] as const
export type StoreName = (typeof STORES)[number]

let opening: Promise<IDBDatabase> | null = null

function open(): Promise<IDBDatabase> {
  if (!opening) {
    opening = new Promise((ok, fail) => {
      const r = indexedDB.open('readlex', 1)
      r.onupgradeneeded = () => {
        for (const s of STORES) if (!r.result.objectStoreNames.contains(s)) r.result.createObjectStore(s)
      }
      r.onsuccess = () => {
        // iOS closes the connection of a page sent to the background now and then: open it again next time
        r.result.onclose = () => (opening = null)
        r.result.onversionchange = () => {
          r.result.close()
          opening = null
        }
        ok(r.result)
      }
      r.onerror = () => {
        opening = null
        fail(r.error)
      }
    })
  }
  return opening
}

async function run<T>(store: StoreName, mode: IDBTransactionMode, f: (s: IDBObjectStore) => IDBRequest<T> | void): Promise<T> {
  for (let attempt = 0; ; attempt++) {
    const db = await open()
    try {
      return await new Promise<T>((ok, fail) => {
        const tx = db.transaction(store, mode)
        const r = f(tx.objectStore(store))
        tx.oncomplete = () => ok((r ? r.result : undefined) as T)
        tx.onerror = tx.onabort = () => fail(tx.error ?? new Error('storage'))
      })
    } catch (e) {
      if (attempt > 0 || (e as DOMException)?.name !== 'InvalidStateError') throw e
      opening = null
    }
  }
}

export const idb = {
  get: <T>(s: StoreName, key: string) => run<T | undefined>(s, 'readonly', (o) => o.get(key)),
  put: (s: StoreName, key: string, value: unknown) => run<void>(s, 'readwrite', (o) => void o.put(value, key)),
  del: (s: StoreName, key: string) => run<void>(s, 'readwrite', (o) => void o.delete(key)),
  keys: (s: StoreName) => run<IDBValidKey[]>(s, 'readonly', (o) => o.getAllKeys()),
  /** Several changes of the rows in one transaction (a value of undefined deletes). */
  batch: (s: StoreName, changes: [string, unknown][]) =>
    run<void>(s, 'readwrite', (o) => {
      for (const [k, v] of changes) v === undefined ? o.delete(k) : o.put(v, k)
    }),
  range: <T>(s: StoreName, prefix: string) => run<T[]>(s, 'readonly', (o) => o.getAll(IDBKeyRange.bound(prefix, prefix + '\uffff'))),
}
