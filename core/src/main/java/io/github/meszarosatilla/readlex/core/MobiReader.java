package io.github.meszarosatilla.readlex.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * MOBI / AZW3 / PRC reader (DRM-free only): PalmDOC and HUFF/CDIC decompression, EXTH metadata,
 * images and cover. Combined MOBI+KF8 files are read from their MOBI 6 part.
 */
public final class MobiReader {

    private MobiReader() {
    }

    /** Thrown for DRM-protected books. */
    public static final class DrmException extends IOException {
        public DrmException() {
            super("drm");
        }
    }

    public static boolean isMobi(byte[] d) {
        if (d.length < 78) return false;
        String t = new String(d, 60, 8, StandardCharsets.ISO_8859_1);
        return t.equals("BOOKMOBI") || t.equals("TEXtREAd");
    }

    private static int u16(byte[] b, int o) {
        return o + 2 > b.length ? 0 : ((b[o] & 0xFF) << 8) | (b[o + 1] & 0xFF);
    }

    private static long u32(byte[] b, int o) {
        return o + 4 > b.length ? 0 : ((long) (b[o] & 0xFF) << 24) | ((b[o + 1] & 0xFF) << 16) | ((b[o + 2] & 0xFF) << 8) | (b[o + 3] & 0xFF);
    }

    public static Book read(byte[] d, Book book, String prefLang) throws IOException {
        if (!isMobi(d)) throw new IOException("not a MOBI file");
        int nrec = u16(d, 76);
        int[] off = new int[nrec + 1];
        for (int i = 0; i < nrec; i++) off[i] = (int) u32(d, 78 + i * 8);
        off[nrec] = d.length;
        List<byte[]> rec = new ArrayList<>(nrec);
        for (int i = 0; i < nrec; i++) {
            int s = off[i], e = Math.min(d.length, off[i + 1]);
            if (s < 0 || s > e) rec.add(new byte[0]);
            else rec.add(java.util.Arrays.copyOfRange(d, s, e));
        }
        boolean palmDoc = new String(d, 60, 8, StandardCharsets.ISO_8859_1).equals("TEXtREAd");
        byte[] r0 = rec.get(0);
        int compression = u16(r0, 0);
        int textRecords = u16(r0, 8);
        int encryption = u16(r0, 12);
        // In PalmDOC files these bytes hold the last reading position, not an encryption flag.
        if (encryption != 0 && !palmDoc) throw new DrmException();

        Charset cs = Text.charset("windows-1252");
        int firstImage = -1;
        int extraFlags = 0;
        int huffRec = -1, huffCount = 0;
        int base = 0;
        Map<Integer, List<byte[]>> exth = new HashMap<>();
        boolean kf8 = false;
        int fdst = -1;
        if (!palmDoc && r0.length > 0x20 && new String(r0, 16, 4, StandardCharsets.ISO_8859_1).equals("MOBI")) {
            int hlen = (int) u32(r0, 20);
            long enc = u32(r0, 28);
            if (enc == 65001) cs = StandardCharsets.UTF_8;
            int version = (int) u32(r0, 36);
            firstImage = (int) u32(r0, 0x6C);
            huffRec = (int) u32(r0, 0x70);
            huffCount = (int) u32(r0, 0x74);
            if (hlen >= 0xE4 && r0.length >= 0xF4) extraFlags = u16(r0, 0xF2);
            if ((u32(r0, 0x80) & 0x40) != 0) exth = parseExth(r0, 16 + hlen);
            kf8 = version >= 8;
            if (kf8) fdst = (int) u32(r0, 0xC0);
            // title
            int nameOff = (int) u32(r0, 0x54), nameLen = (int) u32(r0, 0x58);
            if (nameLen > 0 && nameOff + nameLen <= r0.length) {
                String full = new String(r0, nameOff, nameLen, cs).trim();
                if (!full.isEmpty()) book.title = full;
            }
            String t = exthString(exth, 503, cs);
            if (t != null) book.title = t;
            List<byte[]> authors = exth.get(100);
            if (authors != null) {
                List<String> names = new ArrayList<>();
                for (byte[] a : authors) {
                    String s = new String(a, cs).trim();
                    if (!s.isEmpty() && !names.contains(s)) names.add(s);
                }
                if (!names.isEmpty()) book.author = String.join(", ", names);
            }
            String lang = exthString(exth, 524, cs);
            if (lang != null) book.language = lang;
        }
        if (huffRec == 0xFFFFFFFFL || huffRec < 0) huffRec = -1;
        if (firstImage == (int) 0xFFFFFFFFL) firstImage = -1;

        Huff huff = null;
        if (compression == 17480) {
            if (huffRec <= 0 || huffRec >= rec.size()) throw new IOException("bad HUFF");
            huff = new Huff();
            huff.loadHuff(rec.get(huffRec));
            for (int i = 1; i < huffCount && huffRec + i < rec.size(); i++) huff.loadCdic(rec.get(huffRec + i));
        } else if (compression != 1 && compression != 2) {
            throw new IOException("unknown compression " + compression);
        }

        ByteArrayOutputStream text = new ByteArrayOutputStream();
        for (int i = 1; i <= textRecords && base + i < rec.size(); i++) {
            byte[] r = rec.get(base + i);
            int size = r.length - trailing(r, extraFlags);
            if (size < 0) size = 0;
            byte[] data = java.util.Arrays.copyOf(r, size);
            byte[] out;
            if (compression == 2) out = palmdoc(data);
            else if (compression == 17480) out = huff.unpack(data);
            else out = data;
            text.write(out, 0, out.length);
        }
        byte[] raw = text.toByteArray();
        if (kf8 && fdst > 0 && fdst < rec.size()) {
            byte[] f = rec.get(fdst);
            if (f.length >= 20 && new String(f, 0, 4, StandardCharsets.ISO_8859_1).equals("FDST")) {
                int s = (int) u32(f, 12), e = (int) u32(f, 16);
                if (s >= 0 && e > s && e <= raw.length) raw = java.util.Arrays.copyOfRange(raw, s, e);
            }
        }
        String html = new String(raw, cs);

        if (palmDoc) {
            // Plain-text PalmDOC (.prc / .pdb): the code page is not recorded, so it is detected.
            String name = pdbName(d);
            if (book.title == null && name != null) book.title = name;
            Text.Decoded dec = Text.decode(raw, null, prefLang);
            book.encoding = dec.charset;
            String t = dec.text;
            String head = t.substring(0, Math.min(t.length(), 4000)).toLowerCase(Locale.ROOT);
            if (head.contains("<p") || head.contains("<br") || head.contains("<html") || head.contains("<h1")) {
                BookBuilder pb = new BookBuilder(book);
                HtmlReader hr = new HtmlReader(pb, null, "", null, null);
                hr.parse(t);
                pb.finish();
                hr.applyMeta(book);
            } else {
                TxtReader.read(t, book, true);
            }
            return book;
        }
        BookBuilder bb = new BookBuilder(book);
        final int fi = firstImage;
        Map<Integer, String> ids = new HashMap<>();
        HtmlReader.ImageHook hook = (src, attrs) -> {
            int idx = -1;
            String ri = attrs.get("recindex");
            if (ri != null) {
                try {
                    idx = Integer.parseInt(ri.trim()) - 1;
                } catch (NumberFormatException ignored) {
                }
            } else if (src != null && src.startsWith("kindle:embed:")) {
                String code = src.substring(13);
                int q = code.indexOf('?');
                if (q >= 0) code = code.substring(0, q);
                idx = base32(code) - 1;
            }
            if (idx < 0 || fi < 0) return null;
            return image(book, rec, fi + idx, ids);
        };
        HtmlReader hr = new HtmlReader(bb, null, "", hook, null);
        hr.parse(html);
        bb.finish();
        hr.applyMeta(book);

        // cover
        List<byte[]> cov = exth.get(201);
        if (cov != null && !cov.isEmpty() && cov.get(0).length >= 4 && firstImage >= 0) {
            long co = u32(cov.get(0), 0);
            if (co != 0xFFFFFFFFL) book.cover = image(book, rec, firstImage + (int) co, ids);
        }
        return book;
    }

    /** The database name in the PDB header (often the book title). */
    static String pdbName(byte[] d) {
        int n = 0;
        while (n < 32 && d[n] != 0) n++;
        if (n == 0) return null;
        String s = new String(d, 0, n, Text.charset("windows-1252")).replace('_', ' ').trim();
        return s.isEmpty() ? null : s;
    }

    private static String image(Book book, List<byte[]> rec, int idx, Map<Integer, String> ids) {
        if (idx < 0 || idx >= rec.size()) return null;
        String id = ids.get(idx);
        if (id != null) return id;
        byte[] r = rec.get(idx);
        String mime = Book.sniffMime(r);
        if (mime == null) return null;
        id = book.addImage(mime, r);
        ids.put(idx, id);
        return id;
    }

    static int base32(String s) {
        int v = 0;
        for (char c : s.toUpperCase(Locale.ROOT).toCharArray()) {
            int d = Character.digit(c, 32);
            if (d < 0) return -1;
            v = v * 32 + d;
        }
        return v;
    }

    private static String exthString(Map<Integer, List<byte[]>> exth, int type, Charset cs) {
        List<byte[]> l = exth.get(type);
        if (l == null || l.isEmpty()) return null;
        String s = new String(l.get(0), cs).trim();
        return s.isEmpty() ? null : s;
    }

    private static Map<Integer, List<byte[]>> parseExth(byte[] r0, int o) {
        Map<Integer, List<byte[]>> m = new HashMap<>();
        if (o + 12 > r0.length || !new String(r0, o, 4, StandardCharsets.ISO_8859_1).equals("EXTH")) return m;
        long count = u32(r0, o + 8);
        int p = o + 12;
        for (long i = 0; i < count && p + 8 <= r0.length; i++) {
            int type = (int) u32(r0, p);
            int len = (int) u32(r0, p + 4);
            if (len < 8 || p + len > r0.length) break;
            m.computeIfAbsent(type, k -> new ArrayList<>()).add(java.util.Arrays.copyOfRange(r0, p + 8, p + len));
            p += len;
        }
        return m;
    }

    /** Size of trailing entries appended to text records (see MOBI extra data flags). */
    static int trailing(byte[] r, int flags) {
        int size = r.length;
        int num = 0;
        int test = flags >> 1;
        while (test != 0) {
            if ((test & 1) != 0) {
                int s = size - num;
                int bitpos = 0, result = 0;
                while (s > 0) {
                    int v = r[s - 1] & 0xFF;
                    result |= (v & 0x7F) << bitpos;
                    bitpos += 7;
                    s--;
                    if ((v & 0x80) != 0 || bitpos >= 28 || s == 0) break;
                }
                num += result;
            }
            test >>= 1;
        }
        if ((flags & 1) != 0 && size - num - 1 >= 0) num += (r[size - num - 1] & 0x3) + 1;
        return Math.min(num, size);
    }

    static byte[] palmdoc(byte[] in) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(in.length * 2);
        int o = 0;
        byte[] ob = new byte[Math.max(8192, in.length * 8)];
        int i = 0;
        while (i < in.length) {
            int c = in[i++] & 0xFF;
            if (c >= 1 && c <= 8) {
                for (int k = 0; k < c && i < in.length; k++) {
                    ob = ensure(ob, o + 1);
                    ob[o++] = in[i++];
                }
            } else if (c < 128) {
                ob = ensure(ob, o + 1);
                ob[o++] = (byte) c;
            } else if (c >= 192) {
                ob = ensure(ob, o + 2);
                ob[o++] = ' ';
                ob[o++] = (byte) (c ^ 0x80);
            } else {
                if (i >= in.length) break;
                c = (c << 8) | (in[i++] & 0xFF);
                int m = (c >> 3) & 0x07FF;
                int n = (c & 7) + 3;
                if (m <= 0 || m > o) continue;
                ob = ensure(ob, o + n);
                for (int k = 0; k < n; k++) {
                    ob[o] = ob[o - m];
                    o++;
                }
            }
        }
        out.write(ob, 0, o);
        return out.toByteArray();
    }

    private static byte[] ensure(byte[] b, int n) {
        if (n <= b.length) return b;
        return java.util.Arrays.copyOf(b, Math.max(n, b.length * 2));
    }

    /** HUFF/CDIC decompressor (port of the algorithm used by KindleUnpack). */
    static final class Huff {
        private final int[] dict1Len = new int[256];
        private final boolean[] dict1Term = new boolean[256];
        private final long[] dict1Max = new long[256];
        private final long[] minCode = new long[33];
        private final long[] maxCode = new long[33];
        private final List<byte[]> dict = new ArrayList<>();
        private final List<Boolean> dictDone = new ArrayList<>();

        void loadHuff(byte[] h) throws IOException {
            if (h.length < 24 || !new String(h, 0, 4, StandardCharsets.ISO_8859_1).equals("HUFF"))
                throw new IOException("bad HUFF");
            int off1 = (int) u32(h, 8), off2 = (int) u32(h, 12);
            for (int i = 0; i < 256; i++) {
                long v = u32(h, off1 + i * 4);
                int codelen = (int) (v & 0x1F);
                boolean term = (v & 0x80) != 0;
                long max = v >>> 8;
                if (codelen == 0) throw new IOException("bad HUFF");
                max = ((max + 1) << (32 - codelen)) - 1;
                dict1Len[i] = codelen;
                dict1Term[i] = term;
                dict1Max[i] = max;
            }
            minCode[0] = 0;
            maxCode[0] = 0xFFFFFFFFL;
            for (int codelen = 1; codelen <= 32; codelen++) {
                long mn = u32(h, off2 + (codelen - 1) * 8);
                long mx = u32(h, off2 + (codelen - 1) * 8 + 4);
                minCode[codelen] = (mn << (32 - codelen)) & 0xFFFFFFFFFFL;
                maxCode[codelen] = (((mx + 1) << (32 - codelen)) - 1) & 0xFFFFFFFFFFL;
            }
        }

        void loadCdic(byte[] c) throws IOException {
            if (c.length < 16 || !new String(c, 0, 4, StandardCharsets.ISO_8859_1).equals("CDIC"))
                throw new IOException("bad CDIC");
            long phrases = u32(c, 8);
            int bits = (int) u32(c, 12);
            long n = Math.min(1L << bits, phrases - dict.size());
            for (int i = 0; i < n; i++) {
                int off = u16(c, 16 + i * 2);
                int blen = u16(c, 16 + off);
                int len = blen & 0x7FFF;
                int st = 18 + off;
                byte[] slice = java.util.Arrays.copyOfRange(c, Math.min(st, c.length), Math.min(st + len, c.length));
                dict.add(slice);
                dictDone.add((blen & 0x8000) != 0);
            }
        }

        byte[] unpack(byte[] data) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(data.length * 3);
            unpack(data, out, 0);
            return out.toByteArray();
        }

        private void unpack(byte[] data, ByteArrayOutputStream out, int depth) {
            long bitsLeft = (long) data.length * 8;
            byte[] d = java.util.Arrays.copyOf(data, data.length + 8);
            int pos = 0;
            long x = q(d, pos);
            int n = 32;
            while (true) {
                if (n <= 0) {
                    pos += 4;
                    x = q(d, pos);
                    n += 32;
                }
                long code = (x >>> n) & 0xFFFFFFFFL;
                int idx = (int) (code >>> 24);
                int codelen = dict1Len[idx];
                long max = dict1Max[idx];
                if (!dict1Term[idx]) {
                    while (codelen < 32 && code < minCode[codelen]) codelen++;
                    max = maxCode[codelen];
                }
                n -= codelen;
                bitsLeft -= codelen;
                if (bitsLeft < 0) break;
                int r = (int) ((max - code) >>> (32 - codelen));
                if (r < 0 || r >= dict.size()) break;
                byte[] slice = dict.get(r);
                if (!dictDone.get(r)) {
                    if (depth > 30) break;
                    ByteArrayOutputStream sub = new ByteArrayOutputStream();
                    unpack(slice, sub, depth + 1);
                    slice = sub.toByteArray();
                    dict.set(r, slice);
                    dictDone.set(r, Boolean.TRUE);
                }
                out.write(slice, 0, slice.length);
            }
        }

        private static long q(byte[] d, int p) {
            long v = 0;
            for (int i = 0; i < 8; i++) v = (v << 8) | (p + i < d.length ? d[p + i] & 0xFF : 0);
            return v;
        }
    }
}
