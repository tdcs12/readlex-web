package io.github.meszarosatilla.readlex.core;

import io.github.meszarosatilla.readlex.core.Book.Kind;

import io.github.meszarosatilla.readlex.core.sax.Attributes;
import io.github.meszarosatilla.readlex.core.sax.DefaultHandler;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Word 2007+ (.docx) reader: headings from styles, bold/italic, lists, images, footnotes. */
public final class DocxReader {

    private DocxReader() {
    }

    static final Pattern HEADING_NAME = Pattern.compile(
            "^(?:heading|címsor|cimsor|überschrift|titre|título|titolo|kop|nagłówek|nadpis|titlu)\\s*([1-9])$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    static final class Style {
        String name, basedOn, numId;
        int outline = -1;
        int ilvl = 0;
        Boolean bold, italic;
        int align = -1;
    }

    static final class Lvl {
        String fmt = "decimal", text = "%1.";
        int start = 1;
    }

    public static Book read(Zip zip, Book book) throws IOException {
        String main = "word/document.xml";
        byte[] rootRels = zip.get("_rels/.rels");
        if (rootRels != null) {
            Map<String, String[]> r = rels(rootRels);
            for (String[] v : r.values()) if (v[1].endsWith("/officeDocument")) main = v[0].startsWith("/") ? v[0].substring(1) : v[0];
        }
        String dir = main.contains("/") ? main.substring(0, main.lastIndexOf('/') + 1) : "";
        String relName = dir + "_rels/" + main.substring(dir.length()) + ".rels";
        byte[] docData = zip.get(main);
        if (docData == null) throw new IOException("no document.xml");

        Map<String, String[]> rels = new HashMap<>();
        Map<String, String> links = new HashMap<>();
        byte[] rd = zip.get(relName);
        if (rd != null) {
            rels = rels(rd);
            links = externalLinks(rd);
        }

        Map<String, Style> styles = new HashMap<>();
        String[] defLang = {null};
        byte[] sd = zip.get(dir + "styles.xml");
        if (sd != null) parseStyles(sd, styles, defLang);

        Map<String, Map<Integer, Lvl>> numbering = new HashMap<>();
        byte[] nd = zip.get(dir + "numbering.xml");
        if (nd != null) parseNumbering(nd, numbering);

        Map<String, String> footnotes = new HashMap<>();
        byte[] fd = zip.get(dir + "footnotes.xml");
        if (fd != null) parseNotes(fd, "footnote", footnotes);
        Map<String, String> endnotes = new HashMap<>();
        byte[] ed = zip.get(dir + "endnotes.xml");
        if (ed != null) parseNotes(ed, "endnote", endnotes);

        byte[] core = zip.get("docProps/core.xml");
        if (core != null) Meta.parseDc(core, book);
        if (book.language == null && defLang[0] != null) book.language = defLang[0];

        BookBuilder bb = new BookBuilder(book);
        DocHandler h = new DocHandler(bb, zip, dir, rels, styles, numbering, footnotes, endnotes);
        h.links = links;
        Xml.parse(docData, h);
        bb.endPara();
        if (!h.notes.isEmpty()) {
            bb.notesHeading();
            for (String n : h.notes) bb.para(n);
        }
        bb.finish();
        book.hasRealHeadings = h.headings > 0;
        return book;
    }

    static String notesLabel(String lang) {
        String l = lang == null ? "" : lang.toLowerCase(Locale.ROOT);
        if (l.startsWith("hu")) return "Jegyzetek";
        if (l.startsWith("de")) return "Anmerkungen";
        if (l.startsWith("fr")) return "Notes";
        if (l.startsWith("es") || l.startsWith("pt")) return "Notas";
        if (l.startsWith("it")) return "Note";
        if (l.startsWith("nl")) return "Noten";
        if (l.startsWith("pl")) return "Przypisy";
        if (l.startsWith("cs") || l.startsWith("sk")) return "Poznámky";
        if (l.startsWith("ro")) return "Note";
        return "Notes";
    }

    /** Relationship id -> {target, type}. */
    static Map<String, String[]> rels(byte[] data) throws IOException {
        Map<String, String[]> m = new HashMap<>();
        Xml.parse(data, new DefaultHandler() {
            @Override
            public void startElement(String uri, String localName, String qName, Attributes a) {
                if (!"Relationship".equals(Xml.local(localName, qName))) return;
                if ("External".equals(a.getValue("TargetMode"))) return;
                String id = a.getValue("Id"), t = a.getValue("Target"), type = a.getValue("Type");
                if (id != null && t != null) m.put(id, new String[]{t, type == null ? "" : type});
            }
        });
        return m;
    }

    /** Relationship id -> web address of external hyperlinks. */
    static Map<String, String> externalLinks(byte[] data) throws IOException {
        Map<String, String> m = new HashMap<>();
        Xml.parse(data, new DefaultHandler() {
            @Override
            public void startElement(String uri, String localName, String qName, Attributes a) {
                if (!"Relationship".equals(Xml.local(localName, qName))) return;
                if (!"External".equals(a.getValue("TargetMode"))) return;
                String id = a.getValue("Id"), t = a.getValue("Target"), type = a.getValue("Type");
                if (id != null && t != null && type != null && type.endsWith("/hyperlink")) m.put(id, t);
            }
        });
        return m;
    }

    private static final Pattern FIELD_LINK = Pattern.compile("^\\s*HYPERLINK\\s+\"([^\"]+)\"");
    /** Link to a bookmark of the document: HYPERLINK \\l "name" or a cross-reference REF name. */
    private static final Pattern FIELD_ANCHOR = Pattern.compile(
            "^\\s*(?:HYPERLINK\\s+(?:\\\\[a-km-z]\\s+(?:\"[^\"]*\"\\s+)?)*\\\\l\\s+\"([^\"]+)\"|(?:REF|NOTEREF)\\s+([^\\s\\\\\"]+))");
    private static final Pattern PAGEREF = Pattern.compile("^\\s*PAGEREF\\s+([^\\s\\\\\"]+)");
    /** Fields whose result is a page number: hidden in tables of contents (page numbers mean nothing in a note). */
    private static final Pattern FIELD_PAGE = Pattern.compile("^\\s*(?:PAGEREF|PAGE|NUMPAGES|SECTIONPAGES)\\b");

    static String webLink(String href) {
        if (href == null) return null;
        String h = href.trim();
        String low = h.toLowerCase(Locale.ROOT);
        return low.startsWith("http://") || low.startsWith("https://") || low.startsWith("mailto:") ? h : null;
    }

    static boolean onOff(Attributes a) {
        String v = Xml.attr(a, "val");
        if (v == null) return true;
        v = v.toLowerCase(Locale.ROOT);
        return !(v.equals("0") || v.equals("false") || v.equals("off") || v.equals("none"));
    }

    static int jc(String v) {
        if (v == null) return -1;
        switch (v) {
            case "center": return Book.AL_CENTER;
            case "right":
            case "end": return Book.AL_RIGHT;
            default: return Book.AL_DEFAULT;
        }
    }

    private static void parseStyles(byte[] data, Map<String, Style> styles, String[] defLang) throws IOException {
        Xml.parse(data, new DefaultHandler() {
            Style cur;
            boolean inRPr, inPPr, inDefaults;

            @Override
            public void startElement(String uri, String localName, String qName, Attributes a) {
                String n = Xml.local(localName, qName);
                switch (n) {
                    case "docDefaults": inDefaults = true; break;
                    case "lang":
                        if (inDefaults && defLang[0] == null) defLang[0] = Xml.attr(a, "val");
                        break;
                    case "style":
                        cur = new Style();
                        styles.put(Xml.attr(a, "styleId"), cur);
                        break;
                    case "name": if (cur != null) cur.name = Xml.attr(a, "val"); break;
                    case "basedOn": if (cur != null) cur.basedOn = Xml.attr(a, "val"); break;
                    case "outlineLvl":
                        if (cur != null) try {
                            cur.outline = Integer.parseInt(Xml.attr(a, "val"));
                        } catch (Exception ignored) {
                        }
                        break;
                    case "rPr": inRPr = true; break;
                    case "pPr": inPPr = true; break;
                    case "b": if (cur != null && inRPr) cur.bold = onOff(a); break;
                    case "i": if (cur != null && inRPr) cur.italic = onOff(a); break;
                    case "jc": if (cur != null && inPPr) cur.align = jc(Xml.attr(a, "val")); break;
                    case "numId": if (cur != null && inPPr) cur.numId = Xml.attr(a, "val"); break;
                    case "ilvl":
                        if (cur != null && inPPr) try {
                            cur.ilvl = Integer.parseInt(Xml.attr(a, "val"));
                        } catch (Exception ignored) {
                        }
                        break;
                    default:
                }
            }

            @Override
            public void endElement(String uri, String localName, String qName) {
                String n = Xml.local(localName, qName);
                if (n.equals("rPr")) inRPr = false;
                else if (n.equals("pPr")) inPPr = false;
                else if (n.equals("style")) cur = null;
                else if (n.equals("docDefaults")) inDefaults = false;
            }
        });
    }

    private static void parseNumbering(byte[] data, Map<String, Map<Integer, Lvl>> numbering) throws IOException {
        Map<String, Map<Integer, Lvl>> abs = new HashMap<>();
        Map<String, String> numToAbs = new HashMap<>();
        Xml.parse(data, new DefaultHandler() {
            Map<Integer, Lvl> curAbs;
            Lvl lvl;
            String curNum;

            @Override
            public void startElement(String uri, String localName, String qName, Attributes a) {
                switch (Xml.local(localName, qName)) {
                    case "abstractNum":
                        curAbs = new HashMap<>();
                        abs.put(Xml.attr(a, "abstractNumId"), curAbs);
                        break;
                    case "lvl":
                        if (curAbs != null) {
                            lvl = new Lvl();
                            try {
                                curAbs.put(Integer.parseInt(Xml.attr(a, "ilvl")), lvl);
                            } catch (Exception ignored) {
                            }
                        }
                        break;
                    case "start":
                        if (lvl != null) try {
                            lvl.start = Integer.parseInt(Xml.attr(a, "val"));
                        } catch (Exception ignored) {
                        }
                        break;
                    case "numFmt": if (lvl != null) lvl.fmt = Xml.attr(a, "val"); break;
                    case "lvlText": if (lvl != null) lvl.text = Xml.attr(a, "val"); break;
                    case "num": curNum = Xml.attr(a, "numId"); break;
                    case "abstractNumId":
                        if (curNum != null) numToAbs.put(curNum, Xml.attr(a, "val"));
                        break;
                    default:
                }
            }

            @Override
            public void endElement(String uri, String localName, String qName) {
                String n = Xml.local(localName, qName);
                if (n.equals("abstractNum")) curAbs = null;
                else if (n.equals("lvl")) lvl = null;
                else if (n.equals("num")) curNum = null;
            }
        });
        for (Map.Entry<String, String> e : numToAbs.entrySet()) {
            Map<Integer, Lvl> l = abs.get(e.getValue());
            if (l != null) numbering.put(e.getKey(), l);
        }
    }

    private static void parseNotes(byte[] data, String tag, Map<String, String> out) throws IOException {
        Xml.parse(data, new DefaultHandler() {
            String id;
            boolean special;
            final StringBuilder sb = new StringBuilder();
            boolean inT;

            @Override
            public void startElement(String uri, String localName, String qName, Attributes a) {
                String n = Xml.local(localName, qName);
                if (n.equals(tag)) {
                    id = Xml.attr(a, "id");
                    String type = Xml.attr(a, "type");
                    special = type != null && !type.equals("normal");
                    sb.setLength(0);
                } else if (n.equals("t")) inT = true;
                else if (n.equals("tab") || n.equals("br")) sb.append(' ');
                else if (n.equals("p") && sb.length() > 0) sb.append(' ');
            }

            @Override
            public void characters(char[] ch, int start, int length) {
                if (inT) sb.append(ch, start, length);
            }

            @Override
            public void endElement(String uri, String localName, String qName) {
                String n = Xml.local(localName, qName);
                if (n.equals("t")) inT = false;
                else if (n.equals(tag)) {
                    if (id != null && !special) out.put(id, sb.toString().replaceAll("\\s+", " ").trim());
                    id = null;
                }
            }
        });
    }

    /** Main document handler. */
    private static final class DocHandler extends DefaultHandler {
        final BookBuilder bb;
        final Zip zip;
        final String dir;
        final Map<String, String[]> rels;
        final Map<String, Style> styles;
        final Map<String, Map<Integer, Lvl>> numbering;
        final Map<String, String> footnotes, endnotes;
        final Map<String, String> imageIds = new HashMap<>();
        final Map<String, int[]> counters = new HashMap<>();
        final List<String> notes = new ArrayList<>();
        Map<String, String> links = new HashMap<>();
        int headings;
        // hyperlinks: <w:hyperlink> elements and HYPERLINK fields
        String elementLink;
        final List<String> fieldLinks = new ArrayList<>();
        /** Per open field: its result is hidden (page numbers). */
        final List<Boolean> fieldHidden = new ArrayList<>();
        final StringBuilder instr = new StringBuilder();

        // paragraph state
        int pDepth;
        String pStyle;
        String numId;
        int ilvl;
        int pAlign = -1;
        boolean inPPr, inRPr, inSectPr;
        // run state
        String rStyle;
        Boolean rBold, rItalic;
        int rExtra;
        boolean inT, inInstr;
        // fields: each entry true while in the instruction part
        final List<Boolean> fields = new ArrayList<>();
        int skip;              // inside deleted text / fallback content
        int pendingBreaks;
        boolean paragraphStarted;
        final StringBuilder buf = new StringBuilder();

        DocHandler(BookBuilder bb, Zip zip, String dir, Map<String, String[]> rels, Map<String, Style> styles,
                   Map<String, Map<Integer, Lvl>> numbering, Map<String, String> footnotes, Map<String, String> endnotes) {
            this.bb = bb;
            this.zip = zip;
            this.dir = dir;
            this.rels = rels;
            this.styles = styles;
            this.numbering = numbering;
            this.footnotes = footnotes;
            this.endnotes = endnotes;
        }

        private boolean inFieldInstr() {
            for (Boolean b : fields) if (b) return true;
            for (Boolean b : fieldHidden) if (b) return true;
            return false;
        }

        /** Table of contents paragraph (styles "TOC 1" … "TOC 9"). */
        private boolean tocParagraph() {
            String id = pStyle;
            for (int guard = 0; id != null && guard < 10; guard++) {
                if (id.toLowerCase(Locale.ROOT).matches("toc ?\\d|tj\\d|tartalomjegyz.*\\d|inhaltsverzeichnis ?\\d|verzeichnis ?\\d")) return true;
                Style st = styles.get(id);
                if (st == null) break;
                if (st.name != null && st.name.trim().toLowerCase(Locale.ROOT).matches("toc ?\\d")) return true;
                id = st.basedOn;
            }
            return false;
        }

        @Override
        public void startElement(String uri, String localName, String qName, Attributes a) {
            String n = Xml.local(localName, qName);
            if (skip > 0) {
                if (n.equals("del") || n.equals("moveFrom") || n.equals("Fallback")) skip++;
                return;
            }
            switch (n) {
                case "del":
                case "moveFrom":
                case "Fallback":
                    flushText();
                    skip = 1;
                    return;
                case "p":
                    if (pDepth > 0) endParagraph();
                    pDepth++;
                    pStyle = null;
                    numId = null;
                    ilvl = 0;
                    pAlign = -1;
                    paragraphStarted = false;
                    return;
                case "pPr":
                    inPPr = true;
                    return;
                case "sectPr":
                    inSectPr = true;
                    return;
                case "rPr":
                    if (!inPPr) inRPr = true;
                    return;
                case "pStyle":
                    if (inPPr) pStyle = Xml.attr(a, "val");
                    return;
                case "numId":
                    if (inPPr) numId = Xml.attr(a, "val");
                    return;
                case "ilvl":
                    if (inPPr) try {
                        ilvl = Integer.parseInt(Xml.attr(a, "val"));
                    } catch (Exception ignored) {
                    }
                    return;
                case "jc":
                    if (inPPr && !inSectPr) pAlign = jc(Xml.attr(a, "val"));
                    return;
                case "r":
                    rStyle = null;
                    rBold = null;
                    rItalic = null;
                    rExtra = 0;
                    return;
                case "rStyle":
                    if (inRPr) rStyle = Xml.attr(a, "val");
                    return;
                case "b":
                    if (inRPr) rBold = onOff(a);
                    return;
                case "strike":
                case "dstrike":
                    if (inRPr && onOff(a)) rExtra |= Book.S;
                    return;
                case "highlight": {
                    // Word's highlighter pen
                    String v = Xml.attr(a, "val");
                    if (inRPr && v != null && !v.equals("none")) rExtra |= Book.MARK;
                    return;
                }
                case "hyperlink": {
                    flushText();
                    String rid = Xml.attrQ(a, "r:id");
                    String anchor = Xml.attr(a, "anchor");
                    elementLink = rid != null ? webLink(links.get(rid)) : null;
                    if (elementLink == null && anchor != null && !anchor.isEmpty()) elementLink = "#" + anchor;
                    applyLink();
                    return;
                }
                case "tbl":
                    flushText();
                    if (paragraphStarted) endParagraph();
                    bb.tableStart();
                    return;
                case "tr":
                    bb.rowStart();
                    return;
                case "tc":
                    bb.cellStart(false, 1);
                    return;
                case "gridSpan":
                    try {
                        int span = Integer.parseInt(Xml.attr(a, "val"));
                        if (span > 1) bb.cellSpan(span);
                    } catch (Exception ignored) {
                    }
                    return;
                case "i":
                    if (inRPr) rItalic = onOff(a);
                    return;
                case "u": {
                    if (inRPr) {
                        String v = Xml.attr(a, "val");
                        if (v != null && !v.equals("none")) rExtra |= Book.U;
                    }
                    return;
                }
                case "vertAlign": {
                    if (inRPr) {
                        String v = Xml.attr(a, "val");
                        if ("superscript".equals(v)) rExtra |= Book.SUP;
                        else if ("subscript".equals(v)) rExtra |= Book.SUB;
                    }
                    return;
                }
                case "t":
                    inT = !inFieldInstr();
                    return;
                case "bookmarkStart": {
                    String name = Xml.attr(a, "name");
                    if (name != null && !name.isEmpty() && !name.equals("_GoBack")) {
                        flushText();
                        bb.anchor(name);
                    }
                    return;
                }
                case "instrText":
                    inInstr = true;
                    return;
                case "fldChar": {
                    String t = Xml.attr(a, "fldCharType");
                    flushText();
                    if ("begin".equals(t)) {
                        fields.add(Boolean.TRUE);
                        fieldLinks.add(null);
                        fieldHidden.add(Boolean.FALSE);
                        instr.setLength(0);
                    } else if ("separate".equals(t) && !fields.isEmpty()) {
                        fields.set(fields.size() - 1, Boolean.FALSE);
                        Matcher m = FIELD_LINK.matcher(instr);
                        String fl = m.find() ? webLink(m.group(1)) : null;
                        if (fl == null) {
                            Matcher am = FIELD_ANCHOR.matcher(instr);
                            if (am.find()) fl = "#" + (am.group(1) != null ? am.group(1) : am.group(2));
                        }
                        fieldLinks.set(fieldLinks.size() - 1, fl);
                        if (FIELD_PAGE.matcher(instr).find()) {
                            Matcher pr = PAGEREF.matcher(instr);
                            // page numbers of a table of contents go; a "see page 12" in the text links to its target
                            if (tocParagraph() || !pr.find()) fieldHidden.set(fieldHidden.size() - 1, Boolean.TRUE);
                            else fieldLinks.set(fieldLinks.size() - 1, "#" + pr.group(1));
                        }
                        instr.setLength(0);
                        applyLink();
                    } else if ("end".equals(t) && !fields.isEmpty()) {
                        fields.remove(fields.size() - 1);
                        if (!fieldLinks.isEmpty()) fieldLinks.remove(fieldLinks.size() - 1);
                        if (!fieldHidden.isEmpty()) fieldHidden.remove(fieldHidden.size() - 1);
                        instr.setLength(0);
                        applyLink();
                    }
                    return;
                }
                case "tab":
                    if (!inPPr && !inFieldInstr()) buf.append(' ');
                    return;
                case "br": {
                    if (inFieldInstr()) return;
                    flushText();
                    String t = Xml.attr(a, "type");
                    if ("page".equals(t)) {
                        startParagraphIfNeeded();
                        if (bb.inParagraph()) bb.endPara();
                        bb.pageBreak();
                        paragraphStarted = false;
                    } else {
                        bb.lineBreak();
                    }
                    return;
                }
                case "cr":
                    flushText();
                    bb.lineBreak();
                    return;
                case "noBreakHyphen":
                    buf.append('-');
                    return;
                case "sym":
                    buf.append('•');
                    return;
                case "footnoteReference":
                case "endnoteReference": {
                    String id = Xml.attr(a, "id");
                    String text = (n.startsWith("foot") ? footnotes : endnotes).get(id);
                    if (text != null) {
                        flushText();
                        startParagraphIfNeeded();
                        notes.add((notes.size() + 1) + ". " + text);
                        bb.text(String.valueOf(notes.size()), Book.SUP | Book.NOTE);
                    }
                    return;
                }
                case "blip": {
                    String rid = Xml.attrQ(a, "r:embed");
                    if (rid == null) rid = Xml.attrQ(a, "r:link");
                    image(rid);
                    return;
                }
                case "imagedata": {
                    String rid = Xml.attrQ(a, "r:id");
                    image(rid);
                    return;
                }
                default:
            }
        }

        private void image(String rid) {
            if (rid == null) return;
            String[] r = rels.get(rid);
            if (r == null) return;
            String path = HtmlReader.normalize(r[0].startsWith("/") ? r[0].substring(1) : dir + r[0]);
            String id = imageIds.get(path);
            if (id == null) {
                byte[] d = zip.get(path);
                if (d == null) return;
                id = bb.book.addImage(null, d);
                imageIds.put(path, id);
            }
            flushText();
            startParagraphIfNeeded();
            bb.image(id);
            paragraphStarted = false;
        }

        @Override
        public void characters(char[] ch, int start, int length) {
            if (skip > 0) return;
            if (inInstr) {
                if (instr.length() < 2000) instr.append(ch, start, length);
                return;
            }
            if (!inT) return;
            buf.append(ch, start, length);
        }

        /** The link that applies to the following text: the innermost field link or the hyperlink element. */
        private void applyLink() {
            String l = null;
            for (int k = fieldLinks.size() - 1; k >= 0 && l == null; k--) l = fieldLinks.get(k);
            if (l == null) l = elementLink;
            bb.setLink(l);
        }

        @Override
        public void endElement(String uri, String localName, String qName) {
            String n = Xml.local(localName, qName);
            if (skip > 0) {
                if (n.equals("del") || n.equals("moveFrom") || n.equals("Fallback")) skip--;
                return;
            }
            switch (n) {
                case "t":
                    inT = false;
                    flushText();
                    break;
                case "instrText":
                    inInstr = false;
                    break;
                case "pPr":
                    inPPr = false;
                    break;
                case "sectPr":
                    inSectPr = false;
                    break;
                case "rPr":
                    inRPr = false;
                    break;
                case "r":
                    flushText();
                    break;
                case "p":
                    flushText();
                    endParagraph();
                    pDepth = Math.max(0, pDepth - 1);
                    break;
                case "hyperlink":
                    flushText();
                    elementLink = null;
                    applyLink();
                    break;
                case "tc":
                    flushText();
                    if (paragraphStarted) endParagraph();
                    bb.cellEnd();
                    break;
                case "tr":
                    bb.rowEnd();
                    break;
                case "tbl":
                    flushText();
                    if (paragraphStarted) endParagraph();
                    bb.tableEnd();
                    break;
                default:
            }
        }

        private Style style(String id) {
            return id == null ? null : styles.get(id);
        }

        private int headingLevel() {
            String id = pStyle;
            for (int guard = 0; id != null && guard < 10; guard++) {
                Style s = styles.get(id);
                if (s == null) break;
                if (s.name != null) {
                    Matcher m = HEADING_NAME.matcher(s.name.trim());
                    if (m.matches()) return Integer.parseInt(m.group(1));
                    if (s.name.equalsIgnoreCase("title")) return 1;
                }
                if (s.outline >= 0 && s.outline < 9) return s.outline + 1;
                id = s.basedOn;
            }
            return 0;
        }

        private Boolean styleProp(String id, boolean bold) {
            for (int guard = 0; id != null && guard < 10; guard++) {
                Style s = styles.get(id);
                if (s == null) break;
                Boolean v = bold ? s.bold : s.italic;
                if (v != null) return v;
                id = s.basedOn;
            }
            return null;
        }

        private int styleAlign() {
            String id = pStyle;
            for (int guard = 0; id != null && guard < 10; guard++) {
                Style s = styles.get(id);
                if (s == null) break;
                if (s.align >= 0) return s.align;
                id = s.basedOn;
            }
            return -1;
        }

        private int currentFmt() {
            Boolean b = rBold, i = rItalic;
            if (b == null) b = styleProp(rStyle, true);
            if (i == null) i = styleProp(rStyle, false);
            if (b == null) b = styleProp(pStyle, true);
            if (i == null) i = styleProp(pStyle, false);
            int f = rExtra;
            if (b != null && b) f |= Book.B;
            if (i != null && i) f |= Book.I;
            return f;
        }

        private void startParagraphIfNeeded() {
            if (paragraphStarted) return;
            paragraphStarted = true;
            int level = headingLevel();
            int align = pAlign >= 0 ? pAlign : styleAlign();
            if (align < 0) align = Book.AL_DEFAULT;
            String num = numId;
            int lvl = ilvl;
            if (num == null) {
                // numbering inherited from the paragraph style
                String id = pStyle;
                for (int guard = 0; id != null && guard < 10; guard++) {
                    Style s = styles.get(id);
                    if (s == null) break;
                    if (s.numId != null) {
                        num = s.numId;
                        lvl = s.ilvl;
                        break;
                    }
                    id = s.basedOn;
                }
            }
            if (level > 0) {
                bb.setNext(Kind.HEADING, level, Book.AL_DEFAULT, Book.ST_NORMAL);
                headings++;
            } else {
                bb.setNextDepth(lvl);
                bb.setNext(Kind.PARA, 0, align, num != null && !"0".equals(num) ? Book.ST_LIST : Book.ST_NORMAL);
            }
            if (num != null && !"0".equals(num)) {
                String label = listLabel(num, lvl);
                if (label != null && !label.isEmpty()) bb.text(label + " ", 0);
            }
        }

        private String listLabel(String num, int lvl) {
            Map<Integer, Lvl> levels = numbering.get(num);
            if (levels == null) return "•";
            Lvl l = levels.get(lvl);
            if (l == null) return "•";
            if ("bullet".equals(l.fmt)) return "•";
            if ("none".equals(l.fmt)) return "";
            int[] c = counters.computeIfAbsent(num, k -> new int[9]);
            if (lvl < 0 || lvl > 8) return "";
            for (int k = 0; k < 9; k++) {
                if (k == lvl) c[k] = c[k] == 0 ? startOf(levels, k) : c[k] + 1;
                else if (k > lvl) c[k] = 0;
                else if (c[k] == 0) c[k] = startOf(levels, k);
            }
            String text = l.text == null ? "%" + (lvl + 1) + "." : l.text;
            StringBuilder sb = new StringBuilder();
            for (int k = 0; k < text.length(); k++) {
                char ch = text.charAt(k);
                if (ch == '%' && k + 1 < text.length() && Character.isDigit(text.charAt(k + 1))) {
                    int ref = text.charAt(k + 1) - '1';
                    Lvl rl = levels.get(ref);
                    sb.append(format(ref >= 0 && ref < 9 ? c[ref] : 0, rl == null ? "decimal" : rl.fmt));
                    k++;
                } else sb.append(ch);
            }
            return sb.toString();
        }

        private static int startOf(Map<Integer, Lvl> levels, int k) {
            Lvl l = levels.get(k);
            return l == null ? 1 : l.start;
        }

        private void flushText() {
            if (buf.length() == 0) return;
            startParagraphIfNeeded();
            bb.text(buf, currentFmt());
            buf.setLength(0);
        }

        private void endParagraph() {
            flushText();
            if (paragraphStarted && tocParagraph()) bb.stripPageNumber();
            bb.endPara();
            bb.setNextPara();
            paragraphStarted = false;
        }
    }

    /** Formats a list counter (decimal, letters, roman). */
    static String format(int v, String fmt) {
        if (fmt == null) fmt = "decimal";
        switch (fmt) {
            case "lowerLetter": return letters(v).toLowerCase(Locale.ROOT);
            case "upperLetter": return letters(v);
            case "lowerRoman": return toRoman(v).toLowerCase(Locale.ROOT);
            case "upperRoman": return toRoman(v);
            case "decimalZero": return v < 10 ? "0" + v : String.valueOf(v);
            default: return String.valueOf(v);
        }
    }

    static String letters(int v) {
        if (v <= 0) return "";
        StringBuilder sb = new StringBuilder();
        char c = (char) ('A' + (v - 1) % 26);
        for (int k = 0; k <= (v - 1) / 26; k++) sb.append(c);
        return sb.toString();
    }

    static String toRoman(int v) {
        if (v <= 0 || v >= 4000) return String.valueOf(v);
        int[] val = {1000, 900, 500, 400, 100, 90, 50, 40, 10, 9, 5, 4, 1};
        String[] sym = {"M", "CM", "D", "CD", "C", "XC", "L", "XL", "X", "IX", "V", "IV", "I"};
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < val.length; i++) while (v >= val[i]) {
            v -= val[i];
            sb.append(sym[i]);
        }
        return sb.toString();
    }
}
