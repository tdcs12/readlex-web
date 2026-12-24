package io.github.meszarosatilla.readlex.core;

import io.github.meszarosatilla.readlex.core.Book.Kind;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;

/**
 * Word 97-2003 binary (.doc) reader: text via the piece table, paragraph styles (headings),
 * alignment, bold/italic. Word 6/95 files fall back to plain text.
 */
public final class DocReader {

    private DocReader() {
    }

    /** Thrown for password-protected documents. */
    public static final class EncryptedException extends IOException {
        public EncryptedException() {
            super("encrypted");
        }
    }

    private static final int HIDDEN = 1 << 20;

    /** A property run: [fcStart, fcEnd) with a value. */
    private static final class Runs {
        int[] start = new int[0], end = new int[0], val = new int[0], extra = new int[0];
        int n;

        void add(int s, int e, int v, int x) {
            if (n == start.length) {
                int c = Math.max(16, n * 2);
                start = Arrays.copyOf(start, c);
                end = Arrays.copyOf(end, c);
                val = Arrays.copyOf(val, c);
                extra = Arrays.copyOf(extra, c);
            }
            start[n] = s;
            end[n] = e;
            val[n] = v;
            extra[n] = x;
            n++;
        }

        /** Index of the run containing fc, or -1. Runs are sorted by start. */
        int find(int fc, int hint) {
            if (hint >= 0 && hint < n && start[hint] <= fc && fc < end[hint]) return hint;
            int lo = 0, hi = n - 1;
            while (lo <= hi) {
                int mid = (lo + hi) >>> 1;
                if (end[mid] <= fc) lo = mid + 1;
                else if (start[mid] > fc) hi = mid - 1;
                else return mid;
            }
            return -1;
        }

        void sort() {
            Integer[] idx = new Integer[n];
            for (int i = 0; i < n; i++) idx[i] = i;
            Arrays.sort(idx, (a, b) -> Integer.compare(start[a], start[b]));
            int[] s = new int[n], e = new int[n], v = new int[n], x = new int[n];
            for (int i = 0; i < n; i++) {
                s[i] = start[idx[i]];
                e[i] = end[idx[i]];
                v[i] = val[idx[i]];
                x[i] = extra[idx[i]];
            }
            start = s;
            end = e;
            val = v;
            extra = x;
        }
    }

    public static Book read(byte[] data, Book book, String prefLang) throws IOException {
        Cfb cfb = new Cfb(data);
        byte[] wd = cfb.stream("WordDocument");
        if (wd == null || wd.length < 64) throw new IOException("not a Word document");
        int ident = Cfb.le16(wd, 0);
        if (ident != 0xA5EC && ident != 0xA5DC) throw new IOException("not a Word document");
        int nFib = Cfb.le16(wd, 2);
        int flags = Cfb.le16(wd, 0x0A);
        if ((flags & 0x0100) != 0) throw new EncryptedException();
        readSummary(cfb, book);
        if (nFib < 101) return readWord6(wd, book, prefLang);

        byte[] table = cfb.stream((flags & 0x0200) != 0 ? "1Table" : "0Table");
        if (table == null) throw new IOException("missing table stream");

        int pos = 32;
        int csw = Cfb.le16(wd, pos);
        pos += 2 + csw * 2;
        int cslw = Cfb.le16(wd, pos);
        int lwPos = pos + 2;
        pos += 2 + cslw * 4;
        int fcPos = pos + 2;
        int ccpText = Cfb.le32(wd, lwPos + 12);

        int fcClx = Cfb.le32(wd, fcPos + 33 * 8), lcbClx = Cfb.le32(wd, fcPos + 33 * 8 + 4);
        int fcChpx = Cfb.le32(wd, fcPos + 12 * 8), lcbChpx = Cfb.le32(wd, fcPos + 12 * 8 + 4);
        int fcPapx = Cfb.le32(wd, fcPos + 13 * 8), lcbPapx = Cfb.le32(wd, fcPos + 13 * 8 + 4);
        int fcStsh = Cfb.le32(wd, fcPos + 8), lcbStsh = Cfb.le32(wd, fcPos + 8 + 4);

        Map<Integer, Integer> styleLevels = parseStyles(table, fcStsh, lcbStsh);
        Runs papx = parsePapx(wd, table, fcPapx, lcbPapx);
        Runs chpx = parseChpx(wd, table, fcChpx, lcbChpx);

        // piece table
        int p = fcClx, end = fcClx + lcbClx;
        int[] cps = null;
        int[] pfc = null;
        while (p < end && p < table.length) {
            int clxt = table[p] & 0xFF;
            if (clxt == 1) {
                int cb = Cfb.le16(table, p + 1);
                p += 3 + cb;
            } else if (clxt == 2) {
                int lcb = Cfb.le32(table, p + 1);
                int np = (lcb - 4) / 12;
                int base = p + 5;
                cps = new int[np + 1];
                pfc = new int[np];
                for (int i = 0; i <= np; i++) cps[i] = Cfb.le32(table, base + i * 4);
                for (int i = 0; i < np; i++) pfc[i] = Cfb.le32(table, base + (np + 1) * 4 + i * 8 + 2);
                break;
            } else break;
        }
        if (cps == null) throw new IOException("no piece table");

        Parser ps = new Parser(new BookBuilder(book), papx, chpx, styleLevels);
        Charset cp1252 = Text.charset("windows-1252");
        for (int i = 0; i < pfc.length; i++) {
            int cpStart = cps[i], cpEnd = Math.min(cps[i + 1], ccpText);
            if (cpStart >= cpEnd) continue;
            int raw = pfc[i];
            boolean compressed = (raw & 0x40000000) != 0;
            int fc = raw & 0x3FFFFFFF;
            if (compressed) {
                int off = fc / 2;
                int len = cpEnd - cpStart;
                if (off < 0 || off + len > wd.length) len = Math.max(0, wd.length - off);
                String s = new String(wd, off, len, cp1252);
                for (int k = 0; k < s.length(); k++) ps.ch(s.charAt(k), off + k);
            } else {
                int len = cpEnd - cpStart;
                for (int k = 0; k < len; k++) {
                    int o = fc + k * 2;
                    if (o + 1 >= wd.length) break;
                    ps.ch((char) Cfb.le16(wd, o), o);
                }
            }
        }
        ps.finish();
        book.hasRealHeadings = ps.headings > 0;
        return book;
    }

    /** Character stream to paragraphs. */
    private static final class Parser {
        final BookBuilder bb;
        final Runs papx, chpx;
        final Map<Integer, Integer> styleLevels;
        final List<String> texts = new ArrayList<>();
        final List<Integer> fmts = new ArrayList<>();
        final StringBuilder cur = new StringBuilder();
        int curFmt = -1;
        int chHint = -1, paHint = -1;
        // fields: 0 = instruction part, 1 = result part, 2 = result to skip
        final List<int[]> fields = new ArrayList<>();
        final StringBuilder instr = new StringBuilder();
        int headings;

        Parser(BookBuilder bb, Runs papx, Runs chpx, Map<Integer, Integer> styleLevels) {
            this.bb = bb;
            this.papx = papx;
            this.chpx = chpx;
            this.styleLevels = styleLevels;
        }

        boolean skipping() {
            for (int[] f : fields) if (f[0] != 1) return true;
            return false;
        }

        void ch(char c, int fc) {
            switch (c) {
                case 0x13:
                    fields.add(new int[]{0});
                    instr.setLength(0);
                    return;
                case 0x14:
                    if (!fields.isEmpty()) {
                        String in = instr.toString().trim().toUpperCase();
                        boolean skipResult = in.startsWith("TOC") || in.startsWith("PAGEREF") || in.startsWith("PAGE")
                                || in.startsWith("NUMPAGES") || in.startsWith("INDEX");
                        fields.get(fields.size() - 1)[0] = skipResult ? 2 : 1;
                    }
                    return;
                case 0x15:
                    if (!fields.isEmpty()) fields.remove(fields.size() - 1);
                    return;
                default:
            }
            if (!fields.isEmpty() && fields.get(fields.size() - 1)[0] == 0) {
                instr.append(c);
                return;
            }
            boolean skip = skipping();
            if (c == 0x0D || c == 0x07) {
                endPara(fc);
                return;
            }
            if (skip) return;
            if (c == 0x0C) {
                endPara(fc);
                bb.pageBreak();
                return;
            }
            int fmt = 0;
            int ci = chpx.find(fc, chHint);
            if (ci >= 0) {
                chHint = ci;
                fmt = chpx.val[ci];
            }
            if ((fmt & HIDDEN) != 0) return;
            String t;
            switch (c) {
                case 0x0B: t = "\n"; break;
                case 0x09: t = " "; break;
                case 0x1E: t = "-"; break;
                case 0x1F: case 0x01: case 0x08: case 0x02: case 0x05: return;
                default:
                    if (c < 0x20) return;
                    t = String.valueOf(c);
            }
            if ("\n".equals(t)) {
                flushRun();
                texts.add("\n");
                fmts.add(0);
                return;
            }
            if (fmt != curFmt) flushRun();
            curFmt = fmt;
            cur.append(t);
        }

        void flushRun() {
            if (cur.length() > 0) {
                texts.add(cur.toString());
                fmts.add(curFmt);
                cur.setLength(0);
            }
        }

        void endPara(int fc) {
            flushRun();
            int level = 0, align = Book.AL_DEFAULT;
            int pi = papx.find(fc, paHint);
            if (pi >= 0) {
                paHint = pi;
                int istd = papx.val[pi];
                Integer l = styleLevels.get(istd);
                if (l != null) level = l;
                int ex = papx.extra[pi];
                int outline = (ex >> 4) & 0xF;
                if (level == 0 && outline >= 1 && outline <= 9) level = outline;
                align = ex & 0x3;
            }
            if (level > 0) {
                bb.setNext(Kind.HEADING, Math.min(6, level), Book.AL_DEFAULT, Book.ST_NORMAL);
                headings++;
            } else {
                bb.setNext(Kind.PARA, 0, align, Book.ST_NORMAL);
            }
            for (int i = 0; i < texts.size(); i++) {
                if ("\n".equals(texts.get(i))) bb.lineBreak();
                else bb.text(texts.get(i), fmts.get(i) & ~HIDDEN);
            }
            bb.endPara();
            texts.clear();
            fmts.clear();
            curFmt = -1;
        }

        void finish() {
            if (cur.length() > 0 || !texts.isEmpty()) endPara(Integer.MAX_VALUE - 1);
            bb.finish();
        }
    }

    /** istd -> heading level, using built-in style identifiers (sti) and names. */
    static Map<Integer, Integer> parseStyles(byte[] t, int fc, int lcb) {
        Map<Integer, Integer> m = new HashMap<>();
        if (lcb <= 0 || fc < 0 || fc + lcb > t.length) {
            for (int i = 1; i <= 9; i++) m.put(i, i);
            return m;
        }
        try {
            int cbStshi = Cfb.le16(t, fc);
            int stshi = fc + 2;
            int cstd = Cfb.le16(t, stshi);
            int cbBase = Cfb.le16(t, stshi + 2);
            int p = stshi + cbStshi;
            int end = fc + lcb;
            for (int istd = 0; istd < cstd && p + 2 <= end; istd++) {
                int cbStd = Cfb.le16(t, p);
                int std = p + 2;
                p = std + cbStd;
                if (cbStd == 0) continue;
                int sti = Cfb.le16(t, std) & 0x0FFF;
                int level = 0;
                if (sti >= 1 && sti <= 9) level = sti;
                else if (sti == 62) level = 1; // Title
                else {
                    int np = std + cbBase;
                    int cch = Cfb.le16(t, np);
                    if (cch > 0 && cch < 200 && np + 2 + cch * 2 <= t.length) {
                        String name = new String(t, np + 2, cch * 2, StandardCharsets.UTF_16LE);
                        Matcher mm = DocxReader.HEADING_NAME.matcher(name.trim());
                        if (mm.matches()) level = Integer.parseInt(mm.group(1));
                    }
                }
                if (level > 0) m.put(istd, level);
            }
        } catch (RuntimeException e) {
            for (int i = 1; i <= 9; i++) m.put(i, i);
        }
        return m;
    }

    private static int sprmSize(byte[] b, int p, int sprm) {
        int spra = (sprm >> 13) & 7;
        switch (spra) {
            case 0:
            case 1: return 1;
            case 2:
            case 4:
            case 5: return 2;
            case 3: return 4;
            case 7: return 3;
            default: // 6: variable
                if (sprm == 0xD608) return Cfb.le16(b, p) + 1;
                if (sprm == 0xC615) {
                    int cb = b[p] & 0xFF;
                    return cb == 255 ? 1 + 255 : 1 + cb;
                }
                return 1 + (b[p] & 0xFF);
        }
    }

    /** Paragraph runs: val = istd, extra = alignment | outline << 4. */
    static Runs parsePapx(byte[] wd, byte[] t, int fc, int lcb) {
        Runs r = new Runs();
        if (lcb <= 4 || fc + lcb > t.length) return r;
        int n = (lcb - 4) / 8;
        for (int i = 0; i < n; i++) {
            int pn = Cfb.le32(t, fc + (n + 1) * 4 + i * 4) & 0x3FFFFF;
            int page = pn * 512;
            if (page + 512 > wd.length) continue;
            int crun = wd[page + 511] & 0xFF;
            for (int k = 0; k < crun; k++) {
                int s = Cfb.le32(wd, page + k * 4), e = Cfb.le32(wd, page + (k + 1) * 4);
                int bOff = wd[page + 4 * (crun + 1) + 13 * k] & 0xFF;
                int istd = 0, align = 0, outline = 0;
                if (bOff != 0) {
                    int px = page + bOff * 2;
                    int cb = wd[px] & 0xFF;
                    int gs, glen;
                    if (cb == 0) {
                        int cb2 = wd[px + 1] & 0xFF;
                        gs = px + 2;
                        glen = cb2 * 2;
                    } else {
                        gs = px + 1;
                        glen = cb * 2 - 1;
                    }
                    if (gs + 2 <= wd.length) {
                        istd = Cfb.le16(wd, gs);
                        int q = gs + 2, qe = Math.min(wd.length, gs + glen);
                        while (q + 2 <= qe) {
                            int sprm = Cfb.le16(wd, q);
                            int sz = sprmSize(wd, q + 2, sprm);
                            if (sprm == 0x2403 || sprm == 0x2461) {
                                int v = wd[q + 2] & 0xFF;
                                align = v == 1 ? Book.AL_CENTER : v == 2 ? Book.AL_RIGHT : 0;
                            } else if (sprm == 0x2640) {
                                int v = wd[q + 2] & 0xFF;
                                if (v < 9) outline = v + 1;
                            }
                            q += 2 + sz;
                        }
                    }
                }
                r.add(s, e, istd, align | (outline << 4));
            }
        }
        r.sort();
        return r;
    }

    /** Character runs: val = format flags. */
    static Runs parseChpx(byte[] wd, byte[] t, int fc, int lcb) {
        Runs r = new Runs();
        if (lcb <= 4 || fc + lcb > t.length) return r;
        int n = (lcb - 4) / 8;
        for (int i = 0; i < n; i++) {
            int pn = Cfb.le32(t, fc + (n + 1) * 4 + i * 4) & 0x3FFFFF;
            int page = pn * 512;
            if (page + 512 > wd.length) continue;
            int crun = wd[page + 511] & 0xFF;
            for (int k = 0; k < crun; k++) {
                int s = Cfb.le32(wd, page + k * 4), e = Cfb.le32(wd, page + (k + 1) * 4);
                int off = (wd[page + 4 * (crun + 1) + k] & 0xFF) * 2;
                int fmt = 0;
                if (off != 0) {
                    int cx = page + off;
                    int cb = wd[cx] & 0xFF;
                    int q = cx + 1, qe = Math.min(wd.length, cx + 1 + cb);
                    while (q + 2 <= qe) {
                        int sprm = Cfb.le16(wd, q);
                        int sz = sprmSize(wd, q + 2, sprm);
                        int v = q + 2 < wd.length ? wd[q + 2] & 0xFF : 0;
                        switch (sprm) {
                            case 0x0835: if (v == 1 || v == 0x81) fmt |= Book.B; break;
                            case 0x0836: if (v == 1 || v == 0x81) fmt |= Book.I; break;
                            case 0x2A3E: if (v != 0) fmt |= Book.U; break;
                            case 0x2A48: if (v == 1) fmt |= Book.SUP; else if (v == 2) fmt |= Book.SUB; break;
                            case 0x083C: if (v == 1 || v == 0x81) fmt |= HIDDEN; break;
                            default:
                        }
                        q += 2 + sz;
                    }
                }
                r.add(s, e, fmt, 0);
            }
        }
        r.sort();
        return r;
    }

    /** Word 6 / Word 95: text between fcMin and fcMac, 8-bit code page. */
    private static Book readWord6(byte[] wd, Book book, String prefLang) {
        int fcMin = Cfb.le32(wd, 0x18), fcMac = Cfb.le32(wd, 0x1C);
        if (fcMin < 0 || fcMac > wd.length || fcMin >= fcMac) {
            fcMin = 0x300;
            fcMac = wd.length;
        }
        byte[] tb = Arrays.copyOfRange(wd, fcMin, fcMac);
        String s = Text.decode(tb, null, prefLang).text;
        BookBuilder bb = new BookBuilder(book);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == 0x0D || c == 0x07) {
                bb.para(sb.toString());
                sb.setLength(0);
            } else if (c == 0x0B) sb.append('\n');
            else if (c == 0x09) sb.append(' ');
            else if (c >= 0x20) sb.append(c);
        }
        bb.para(sb.toString());
        bb.finish();
        return book;
    }

    /** Title / author from the \005SummaryInformation property set. */
    static void readSummary(Cfb cfb, Book book) {
        try {
            byte[] s = cfb.stream("\u0005SummaryInformation");
            if (s == null || s.length < 48) return;
            int secOff = Cfb.le32(s, 44);
            int count = Cfb.le32(s, secOff + 4);
            Charset cs = Text.charset("windows-1252");
            Map<Integer, Integer> offs = new HashMap<>();
            for (int i = 0; i < count && i < 200; i++) {
                int pid = Cfb.le32(s, secOff + 8 + i * 8);
                int off = Cfb.le32(s, secOff + 12 + i * 8);
                offs.put(pid, secOff + off);
            }
            Integer cpOff = offs.get(1);
            if (cpOff != null && Cfb.le32(s, cpOff) == 2) {
                int cp = Cfb.le16(s, cpOff + 4);
                Charset c = cp == 65001 ? StandardCharsets.UTF_8 : Text.charset("windows-" + cp);
                if (c != null) cs = c;
            }
            String title = prop(s, offs.get(2), cs), author = prop(s, offs.get(4), cs);
            if (book.title == null && title != null && !Meta.isJunkTitle(title)) book.title = title;
            if (book.author == null && author != null && !Meta.isJunkAuthor(author)) book.author = author;
        } catch (Exception ignored) {
        }
    }

    private static String prop(byte[] s, Integer off, Charset cs) {
        if (off == null || off + 8 > s.length) return null;
        int type = Cfb.le32(s, off);
        int len = Cfb.le32(s, off + 4);
        if (len <= 0 || len > 1000) return null;
        String v;
        if (type == 0x1E) {
            if (off + 8 + len > s.length) return null;
            v = new String(s, off + 8, len, cs);
        } else if (type == 0x1F) {
            if (off + 8 + len * 2 > s.length) return null;
            v = new String(s, off + 8, len * 2, StandardCharsets.UTF_16LE);
        } else return null;
        int z = v.indexOf('\0');
        if (z >= 0) v = v.substring(0, z);
        v = v.trim();
        return v.isEmpty() ? null : v;
    }
}
