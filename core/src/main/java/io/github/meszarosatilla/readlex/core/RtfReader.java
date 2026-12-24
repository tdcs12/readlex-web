package io.github.meszarosatilla.readlex.core;

import io.github.meszarosatilla.readlex.core.Book.Kind;

import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;

/** Rich Text Format reader: code pages, Unicode, bold/italic, headings, embedded PNG/JPEG pictures. */
public final class RtfReader {

    private static final Set<String> SKIP_DEST = new HashSet<>(java.util.Arrays.asList(
            "colortbl", "header", "headerl", "headerr", "headerf", "footer", "footerl", "footerr", "footerf",
            "stylesheet", "listtable", "listoverridetable", "revtbl", "rsidtbl", "generator", "xmlnstbl",
            "themedata", "colorschememapping", "latentstyles", "datastore", "fldinst", "object", "objdata",
            "datafield", "pgdsctbl", "bkmkstart", "bkmkend", "xe", "tc", "txe", "comment", "atnid", "atnauthor",
            "annotation", "atrfstart", "atrfend", "nonshppict", "shpinst", "pnseclvl", "fonttbl", "info",
            "listpicture", "mmathPr", "wgrffmtfilter", "passwordhash", "docvar", "userprops", "operator",
            "template", "panose", "falt", "pntext", "pntxta", "pntxtb", "ftnsep", "ftnsepc", "aftnsep",
            "aftnsepc", "ftncn", "aftncn", "printim", "creatim", "revtim", "buptim"));

    private static final class State {
        int fmt;
        boolean skip;
        int font = -1;
        int uc = 1;
        int dest; // 0 normal, 1 font table, 2 info field, 3 pict, 4 stylesheet, 5 footnote
        String infoKey;
        Charset cs;

        State copy() {
            State s = new State();
            s.fmt = fmt;
            s.skip = skip;
            s.font = font;
            s.uc = uc;
            s.dest = dest;
            s.infoKey = infoKey;
            s.cs = cs;
            return s;
        }
    }

    private final String s;
    private int pos;
    private final BookBuilder bb;
    private final List<State> stack = new ArrayList<>();
    private State st = new State();
    private Charset docCs;
    private final Map<Integer, Charset> fontCs = new HashMap<>();
    private final Map<Integer, Integer> styleHeading = new HashMap<>();
    private final ByteArrayOutputStream pending = new ByteArrayOutputStream();
    private final StringBuilder text = new StringBuilder();
    private int ucSkip;

    // paragraph properties
    private int align, outline = -1, styleIdx;
    private boolean inTable;
    // font table parsing
    private int ftFont = -1;
    private Charset ftCs;
    // style sheet parsing
    private int ssStyle = -1;
    private final StringBuilder ssName = new StringBuilder();
    private int ssOutline = -1;
    // info
    private final StringBuilder info = new StringBuilder();
    // pictures
    private String pictType;
    private final StringBuilder pictHex = new StringBuilder();
    // footnotes
    private final List<String> notes = new ArrayList<>();
    private StringBuilder noteText;
    private int noteDepth;
    private int headings;

    private RtfReader(String s, BookBuilder bb, Charset defaultCs) {
        this.s = s;
        this.bb = bb;
        this.docCs = defaultCs;
    }

    public static Book read(byte[] data, Book book, String prefLang) {
        // RTF is 7-bit ASCII; non-ASCII bytes (rare) are kept as Latin-1
        String s = new String(data, java.nio.charset.StandardCharsets.ISO_8859_1);
        Charset def = Text.charset(prefLang != null && ("hu pl cs sk ro hr sl".contains(prefLang)) ? "windows-1250" : "windows-1252");
        BookBuilder bb = new BookBuilder(book);
        RtfReader r = new RtfReader(s, bb, def);
        r.parse();
        bb.endPara();
        if (!r.notes.isEmpty()) {
            bb.notesHeading();
            for (String n : r.notes) bb.para(n);
        }
        bb.finish();
        book.hasRealHeadings = r.headings > 0;
        return book;
    }

    private Charset currentCs() {
        if (st.font >= 0) {
            Charset c = fontCs.get(st.font);
            if (c != null) return c;
        }
        return docCs != null ? docCs : Text.charset("windows-1252");
    }

    private void flushBytes() {
        if (pending.size() == 0) return;
        String t = new String(pending.toByteArray(), currentCs());
        pending.reset();
        out(t);
    }

    private void out(String t) {
        if (st.skip) return;
        if (st.dest == 1) return;
        if (st.dest == 2) {
            info.append(t);
            return;
        }
        if (st.dest == 4) {
            ssName.append(t);
            return;
        }
        if (st.dest == 5) {
            if (noteText != null) noteText.append(t);
            return;
        }
        text.append(t);
    }

    private void flushText() {
        flushBytes();
        if (text.length() == 0) return;
        bb.text(text, st.fmt);
        text.setLength(0);
    }

    private void parse() {
        int n = s.length();
        while (pos < n) {
            char c = s.charAt(pos);
            if (c == '{') {
                pos++;
                flushBytes();
                if (st.dest == 0) flushText();
                stack.add(st);
                st = st.copy();
                if (st.dest == 5) noteDepth++;
            } else if (c == '}') {
                pos++;
                flushBytes();
                if (st.dest == 0) flushText();
                endGroup();
                if (!stack.isEmpty()) st = stack.remove(stack.size() - 1);
            } else if (c == '\\') {
                control();
            } else if (c == '\r' || c == '\n') {
                pos++;
            } else {
                if (st.dest == 3) {
                    if (!st.skip) pictHex.append(c);
                    pos++;
                    continue;
                }
                if (ucSkip > 0) {
                    ucSkip--;
                    pos++;
                    continue;
                }
                if (st.dest == 1 && c == ';') {
                    if (ftFont >= 0 && ftCs != null) fontCs.put(ftFont, ftCs);
                    ftFont = -1;
                    ftCs = null;
                    pos++;
                    continue;
                }
                if (st.dest == 4 && c == ';') {
                    endStyle();
                    pos++;
                    continue;
                }
                flushBytes();
                if (c >= 0x80) pending.write(c); // raw 8-bit (non-standard writers)
                else out(String.valueOf(c));
                pos++;
            }
        }
        flushText();
    }

    private void endStyle() {
        if (ssStyle >= 0) {
            String name = ssName.toString().trim();
            Matcher m = DocxReader.HEADING_NAME.matcher(name);
            int lvl = 0;
            if (m.matches()) lvl = Integer.parseInt(m.group(1));
            else if (ssOutline >= 0 && ssOutline < 9) lvl = ssOutline + 1;
            else if (name.equalsIgnoreCase("title")) lvl = 1;
            if (lvl > 0) styleHeading.put(ssStyle, lvl);
        }
        ssStyle = -1;
        ssOutline = -1;
        ssName.setLength(0);
    }

    private void endGroup() {
        State inner = st;
        State outer = stack.isEmpty() ? null : stack.get(stack.size() - 1);
        if (inner.dest == 3 && (outer == null || outer.dest != 3)) {
            if (pictType != null && pictHex.length() > 0 && !inner.skip) {
                byte[] img = hex(pictHex);
                String id = bb.book.addImage(pictType, img);
                if (id != null) {
                    flushText();
                    bb.image(id);
                    applyNext();
                }
            }
            pictType = null;
            pictHex.setLength(0);
        }
        if (inner.dest == 2 && inner.infoKey != null && (outer == null || !inner.infoKey.equals(outer.infoKey))) {
            String v = info.toString().trim();
            if (!v.isEmpty()) {
                if (inner.infoKey.equals("title") && bb.book.title == null && !Meta.isJunkTitle(v)) bb.book.title = v;
                if (inner.infoKey.equals("author") && bb.book.author == null && !Meta.isJunkAuthor(v)) bb.book.author = v;
            }
            info.setLength(0);
        }
        if (inner.dest == 4 && (outer == null || outer.dest != 4)) endStyle();
        if (inner.dest == 5) {
            noteDepth--;
            if (outer == null || outer.dest != 5) {
                String t = noteText == null ? "" : noteText.toString().replaceAll("\\s+", " ").trim();
                noteText = null;
                if (!t.isEmpty()) {
                    notes.add(notes.size() + 1 + ". " + t);
                    bb.text(String.valueOf(notes.size()), Book.SUP | Book.NOTE);
                }
            }
        }
    }

    private static byte[] hex(CharSequence h) {
        ByteArrayOutputStream bo = new ByteArrayOutputStream(h.length() / 2);
        int hi = -1;
        for (int i = 0; i < h.length(); i++) {
            int v = Character.digit(h.charAt(i), 16);
            if (v < 0) continue;
            if (hi < 0) hi = v;
            else {
                bo.write(hi * 16 + v);
                hi = -1;
            }
        }
        return bo.toByteArray();
    }

    private void applyNext() {
        int lvl = outline >= 0 && outline < 9 ? outline + 1 : styleHeading.getOrDefault(styleIdx, 0);
        if (lvl > 0) bb.setNext(Kind.HEADING, Math.min(6, lvl), Book.AL_DEFAULT, Book.ST_NORMAL);
        else bb.setNext(Kind.PARA, 0, align, Book.ST_NORMAL);
    }

    private void control() {
        int n = s.length();
        pos++; // backslash
        if (pos >= n) return;
        char c = s.charAt(pos);
        if (!Character.isLetter(c)) {
            pos++;
            switch (c) {
                case '\'': {
                    if (pos + 2 <= n) {
                        int v;
                        try {
                            v = Integer.parseInt(s.substring(pos, pos + 2), 16);
                        } catch (NumberFormatException e) {
                            pos++;
                            return;
                        }
                        pos += 2;
                        if (ucSkip > 0) {
                            ucSkip--;
                            return;
                        }
                        if (st.dest == 3) return;
                        pending.write(v);
                    }
                    return;
                }
                case '~': flushBytes(); out(" "); return;
                case '-': return; // optional hyphen
                case '_': flushBytes(); out("-"); return;
                case '*': markIgnorable(); return;
                case '{': case '}': case '\\': flushBytes(); out(String.valueOf(c)); return;
                case '\n': case '\r': par(); return;
                case '|': case ':': return;
                default: return;
            }
        }
        int st0 = pos;
        while (pos < n && Character.isLetter(s.charAt(pos))) pos++;
        String word = s.substring(st0, pos);
        int param = 0;
        boolean hasParam = false;
        int ps = pos;
        if (pos < n && (s.charAt(pos) == '-' || Character.isDigit(s.charAt(pos)))) {
            pos++;
            while (pos < n && Character.isDigit(s.charAt(pos))) pos++;
            try {
                param = Integer.parseInt(s.substring(ps, pos));
                hasParam = true;
            } catch (NumberFormatException e) {
                param = 0;
            }
        }
        if (pos < n && s.charAt(pos) == ' ') pos++;
        word(word, param, hasParam);
    }

    private boolean ignorableNext;

    private void markIgnorable() {
        ignorableNext = true;
    }

    private void par() {
        flushText();
        if (st.dest == 5) {
            if (noteText != null) noteText.append(' ');
            return;
        }
        if (st.dest != 0 || st.skip) return;
        bb.endPara();
        applyNext();
    }

    private void word(String w, int p, boolean hasParam) {
        boolean ign = ignorableNext;
        ignorableNext = false;
        if (st.dest == 3) {
            if (ign) {
                st.skip = true;
                return;
            }
            switch (w) {
                case "pngblip": pictType = "image/png"; return;
                case "jpegblip": pictType = "image/jpeg"; return;
                case "emfblip": case "wmetafile": case "macpict": case "dibitmap": case "wbitmap":
                    pictType = null;
                    return;
                case "bin": {
                    // binary data follows: copy p bytes as hex
                    int end = Math.min(s.length(), pos + Math.max(0, p));
                    for (int i = pos; i < end; i++) pictHex.append(String.format("%02x", (int) s.charAt(i) & 0xFF));
                    pos = end;
                    return;
                }
                default: return;
            }
        }
        if (st.dest == 1) {
            if (w.equals("f") && hasParam) ftFont = p;
            else if (w.equals("fcharset")) {
                Charset c = Text.charset(fcharset(p));
                ftCs = c;
            } else if (w.equals("cpg")) {
                Charset c = Text.charset("windows-" + p);
                if (c == null) c = Text.charset("cp" + p);
                if (c != null) ftCs = c;
            } else if (ign || (SKIP_DEST.contains(w) && !w.equals("fonttbl"))) st.skip = true;
            return;
        }
        if (st.dest == 4) {
            if (w.equals("s") || w.equals("cs") || w.equals("ds") || w.equals("ts")) {
                if (w.equals("s")) ssStyle = p;
                else ssStyle = -1;
            } else if (w.equals("outlinelevel")) ssOutline = p;
            return;
        }
        switch (w) {
            case "ansicpg": {
                Charset c = Text.charset("windows-" + p);
                if (c == null) c = Text.charset("cp" + p);
                if (c != null) docCs = c;
                return;
            }
            case "mac": docCs = Text.charset("x-MacRoman"); return;
            case "pc": docCs = Text.charset("IBM437"); return;
            case "pca": docCs = Text.charset("IBM850"); return;
            case "fonttbl": st.dest = 1; return;
            case "stylesheet": st.dest = 4; return;
            case "info": st.dest = 2; st.infoKey = null; return;
            case "title": case "author":
                if (st.dest == 2) {
                    st.infoKey = w;
                    info.setLength(0);
                    return;
                }
                break;
            case "pict":
                flushText();
                st.dest = 3;
                pictType = null;
                pictHex.setLength(0);
                return;
            case "shppict": return;
            case "footnote":
                flushText();
                st.dest = 5;
                noteText = new StringBuilder();
                noteDepth = 1;
                return;
            case "f":
                flushBytes();
                st.font = p;
                return;
            case "uc": st.uc = p; return;
            case "u": {
                flushBytes();
                int cp = p < 0 ? p + 65536 : p;
                out(String.valueOf((char) cp));
                ucSkip = st.uc;
                return;
            }
            case "par": case "sect": par(); return;
            case "line": flushText(); if (st.dest == 0 && !st.skip) bb.lineBreak(); else out(" "); return;
            case "page":
                flushText();
                if (st.dest == 0 && !st.skip) {
                    bb.pageBreak();
                    applyNext();
                }
                return;
            case "tab": flushBytes(); out(" "); return;
            case "cell": case "nestcell": flushBytes(); out(" "); par(); return;
            case "row": case "nestrow": par(); return;
            case "intbl": inTable = true; return;
            case "pard":
                flushText();
                align = Book.AL_DEFAULT;
                outline = -1;
                styleIdx = 0;
                inTable = false;
                applyNext();
                return;
            case "plain": flushText(); st.fmt = 0; st.font = -1; return;
            case "b": flushText(); st.fmt = toggle(st.fmt, Book.B, hasParam, p); return;
            case "i": flushText(); st.fmt = toggle(st.fmt, Book.I, hasParam, p); return;
            case "ul": flushText(); st.fmt = toggle(st.fmt, Book.U, hasParam, p); return;
            case "ulnone": flushText(); st.fmt &= ~Book.U; return;
            case "super": flushText(); st.fmt |= Book.SUP; return;
            case "sub": flushText(); st.fmt |= Book.SUB; return;
            case "nosupersub": flushText(); st.fmt &= ~(Book.SUP | Book.SUB); return;
            case "v": if (!hasParam || p != 0) st.skip = true; return; // hidden text
            case "qc": align = Book.AL_CENTER; applyNext(); return;
            case "qr": align = Book.AL_RIGHT; applyNext(); return;
            case "ql": case "qj": align = Book.AL_DEFAULT; applyNext(); return;
            case "s": styleIdx = p; applyNext(); return;
            case "outlinelevel": outline = p; applyNext(); return;
            case "emdash": flushBytes(); out("—"); return;
            case "endash": flushBytes(); out("–"); return;
            case "lquote": flushBytes(); out("‘"); return;
            case "rquote": flushBytes(); out("’"); return;
            case "ldblquote": flushBytes(); out("“"); return;
            case "rdblquote": flushBytes(); out("”"); return;
            case "bullet": flushBytes(); out("•"); return;
            case "emspace": case "enspace": case "qmspace": flushBytes(); out(" "); return;
            case "fldrslt": return;
            case "field": return;
            case "listtext": return;
            case "bin": pos = Math.min(s.length(), pos + Math.max(0, p)); return;
            default:
        }
        if (SKIP_DEST.contains(w) || ign) {
            flushText();
            st.skip = true;
        }
    }

    private static int toggle(int fmt, int bit, boolean hasParam, int p) {
        if (hasParam && p == 0) return fmt & ~bit;
        return fmt | bit;
    }

    static String fcharset(int c) {
        switch (c) {
            case 0: return "windows-1252";
            case 77: return "x-MacRoman";
            case 128: return "Shift_JIS";
            case 129: return "EUC-KR";
            case 134: return "GBK";
            case 136: return "Big5";
            case 161: return "windows-1253";
            case 162: return "windows-1254";
            case 163: return "windows-1258";
            case 177: return "windows-1255";
            case 178: return "windows-1256";
            case 186: return "windows-1257";
            case 204: return "windows-1251";
            case 222: return "x-windows-874";
            case 238: return "windows-1250";
            case 255: return "IBM437";
            default: return null;
        }
    }
}
