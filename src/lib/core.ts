import type { CoreApi } from './core.worker'

let worker: Worker | null = null
let next = 0
const waiting = new Map<number, { ok: (r: never) => void; fail: (e: Error) => void }>()

/** Calls a function of the reader core in its worker; ArrayBuffers in the arguments are moved, not copied. */
export function core<F extends keyof CoreApi>(f: F, args: Parameters<CoreApi[F]>, move: Transferable[] = []): Promise<ReturnType<CoreApi[F]>> {
  if (!worker) {
    const w = new Worker(new URL('./core.worker.ts', import.meta.url), { type: 'module' })
    w.onmessage = (e) => {
      const x = waiting.get(e.data.id)
      waiting.delete(e.data.id)
      if (e.data.error) x?.fail(new Error(e.data.error))
      else x?.ok(e.data.r as never)
    }
    // out of memory or a crash: everything waiting fails, the next call starts a new worker
    w.onerror = (e) => {
      for (const x of waiting.values()) x.fail(new Error(e.message || 'worker'))
      waiting.clear()
      w.terminate()
      worker = null
    }
    worker = w
  }
  const id = ++next
  return new Promise((ok, fail) => {
    waiting.set(id, { ok: ok as (r: never) => void, fail })
    worker!.postMessage({ id, f, args }, move)
  })
}
