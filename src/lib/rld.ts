/**
 * Dictionary file of readlex-dictionaries: sorted "key TAB value" lines in zlib-compressed blocks, with an index of
 * the first keys. Only the index is kept in memory; a lookup reads and unpacks one block of the stored file.
 */
const enc = new TextEncoder()
const dec = new TextDecoder()

function compare(a: Uint8Array, b: Uint8Array): number {
  const n = Math.min(a.length, b.length)
  for (let i = 0; i < n; i++) if (a[i] !== b[i]) return a[i] - b[i]
  return a.length - b.length
}

async function inflate(b: Blob): Promise<string> {
  return new Response(b.stream().pipeThrough(new DecompressionStream('deflate'))).text()
}

export class Rld {
  private cache = new Map<number, Promise<string>>()

  private constructor(
    private blob: Blob,
    readonly meta: Record<string, string>,
    private keys: Uint8Array[],
    private offsets: number[],
    private lens: number[],
  ) {}

  static async open(blob: Blob): Promise<Rld> {
    const bytes = async (from: number, len: number) => new Uint8Array(await blob.slice(from, from + len).arrayBuffer())
    const h = await bytes(0, 16)
    if (h.length < 16 || dec.decode(h.subarray(0, 4)) !== 'RLD1') throw new Error('not a dictionary file')
    const hv = new DataView(h.buffer)
    const n = hv.getInt32(8)
    const metaLen = hv.getInt32(12)
    const meta: Record<string, string> = {}
    for (const line of dec.decode(await bytes(16, metaLen)).split('\n')) {
      const i = line.indexOf('=')
      if (i > 0) meta[line.slice(0, i).trim()] = line.slice(i + 1).trim()
    }
    const keys: Uint8Array[] = []
    const offsets: number[] = []
    const lens: number[] = []
    let at = 16 + metaLen
    let buf = await bytes(at, 1 << 18)
    let p = 0
    for (let i = 0; i < n; i++) {
      if (buf.length - p < 330) {
        at += p
        p = 0
        buf = await bytes(at, 1 << 18)
      }
      const v = new DataView(buf.buffer, p)
      const kl = v.getUint16(0)
      keys.push(buf.slice(p + 2, p + 2 + kl))
      offsets.push(Number(v.getBigInt64(2 + kl)))
      lens.push(v.getInt32(10 + kl))
      p += 18 + kl
    }
    return new Rld(blob, meta, keys, offsets, lens)
  }

  async get(key: string): Promise<string | null> {
    if (!key) return null
    const k = enc.encode(key)
    let lo = 0
    let hi = this.keys.length - 1
    let blk = -1
    while (lo <= hi) {
      const mid = (lo + hi) >>> 1
      if (compare(this.keys[mid], k) <= 0) {
        blk = mid
        lo = mid + 1
      } else hi = mid - 1
    }
    if (blk < 0) return null
    const text = await this.block(blk)
    const prefix = key + '\t'
    let start = text.startsWith(prefix) ? 0 : text.indexOf('\n' + prefix) + 1
    if (start === 0 && !text.startsWith(prefix)) return null
    start += prefix.length
    const end = text.indexOf('\n', start)
    return text.slice(start, end < 0 ? undefined : end)
  }

  private block(i: number): Promise<string> {
    let b = this.cache.get(i)
    if (b) this.cache.delete(i)
    else {
      b = inflate(this.blob.slice(this.offsets[i], this.offsets[i] + this.lens[i]))
      b.catch(() => this.cache.delete(i))
    }
    this.cache.set(i, b) // the newest is last
    if (this.cache.size > 12) this.cache.delete(this.cache.keys().next().value!)
    return b
  }
}
