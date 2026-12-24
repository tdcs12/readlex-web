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

/** The bytes of a file, kept in its place where files themselves cannot be stored. */
interface Bytes {
  bytesOf: string
  data: ArrayBuffer
}
const isBytes = (v: unknown): v is Bytes => !!v && typeof v === 'object' && 'bytesOf' in v
const plain = (v: unknown): v is Record<string, unknown> => !!v && Object.getPrototypeOf(v) === Object.prototype
function hasBlob(v: unknown): boolean {
  return v instanceof Blob || (Array.isArray(v) ? v.some(hasBlob) : plain(v) && Object.values(v).some(hasBlob))
}
async function toBytes(v: unknown): Promise<unknown> {
  if (v instanceof Blob) return { bytesOf: v.type, data: await v.arrayBuffer() }
  if (Array.isArray(v)) return Promise.all(v.map(toBytes))
  if (plain(v)) return Object.fromEntries(await Promise.all(Object.entries(v).map(async ([k, x]) => [k, await toBytes(x)])))
  return v
}
function fromBytes(v: unknown): unknown {
  if (isBytes(v)) return new Blob([v.data], { type: v.bytesOf })
  if (Array.isArray(v)) return v.map(fromBytes)
  if (plain(v)) return Object.fromEntries(Object.entries(v).map(([k, x]) => [k, fromBytes(x)]))
  return v
}

export const idb = {
  get: async <T>(s: StoreName, key: string) => {
    const v = await run<unknown>(s, 'readonly', (o) => o.get(key))
    return (s === 'rows' ? v : fromBytes(v)) as T | undefined
  },
  put: async (s: StoreName, key: string, value: unknown) => {
    try {
      await run<void>(s, 'readwrite', (o) => void o.put(value, key))
    } catch (e) {
      // Safari cannot store files in private windows
      if (!hasBlob(value)) throw e
      const bytes = await toBytes(value)
      await run<void>(s, 'readwrite', (o) => void o.put(bytes, key))
    }
  },
  del: (s: StoreName, key: string) => run<void>(s, 'readwrite', (o) => void o.delete(key)),
  keys: (s: StoreName) => run<IDBValidKey[]>(s, 'readonly', (o) => o.getAllKeys()),
  /** Several changes of the rows in one transaction (a value of undefined deletes). */
  batch: (s: StoreName, changes: [string, unknown][]) =>
    run<void>(s, 'readwrite', (o) => {
      for (const [k, v] of changes) v === undefined ? o.delete(k) : o.put(v, k)
    }),
  range: <T>(s: StoreName, prefix: string) => run<T[]>(s, 'readonly', (o) => o.getAll(IDBKeyRange.bound(prefix, prefix + '\uffff'))),
}
