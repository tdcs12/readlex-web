declare module '*/generated/core.js' {
  export function convert(data: Int8Array, name: string, prefLang: string, pdfHtml: string | null): string
  export function image(id: string): Int8Array | null
  export function pdfHtml(text: string, marks: string, title: string | null, author: string | null): string
  export function starDictFile(name: string, data: Int8Array, start: boolean): void
  export function starDict(id: string, from: string, to: string, source: string): Int8Array | null
}
declare const __VERSION__: string
