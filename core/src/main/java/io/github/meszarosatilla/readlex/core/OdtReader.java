package io.github.meszarosatilla.readlex.core;

import io.github.meszarosatilla.readlex.core.Book.Kind;

import io.github.meszarosatilla.readlex.core.sax.Attributes;
import io.github.meszarosatilla.readlex.core.sax.DefaultHandler;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** OpenDocument Text (.odt) reader. */
public final class OdtReader {

    private OdtReader() {
    }

    static final class Style {
        String parent;
        Boolean bold, italic, underline, strike, mark;
        int align = -1;
        int outline;
        boolean pageBefore;
        int vert; // SUP / SUB
    }

    public static Book read(Zip zip, Book book) throws IOException {
        byte[] content = zip.get("content.xml");
        if (content == null) throw new IOException("no content.xml");
        Map<String, Style> styles = new HashMap<>();
        Map<String, Boolean> numberedLists = new HashMap<>();
        String[] lang = {null};
        byte[] st = zip.get("styles.xml");
        if (st != null) Xml.parse(st, new StyleHandler(styles, numberedLists, lang));
        byte[] meta = zip.get("meta.xml");
        if (meta != null) Meta.parseDc(meta, book);
        if (book.language == null && lang[0] != null) book.language = lang[0];

        BookBuilder bb = new BookBuilder(book);
        ContentHandler h = new ContentHandler(bb, zip, styles, numberedLists);
        Xml.parse(content, h);
        bb.endPara();
        if (!h.notes.isEmpty()) {
            bb.notesHeading();
            for (String n : h.notes) bb.para(n);
        }
        bb.finish();
        book.hasRealHeadings = h.headings > 0;
        return book;
    }

    /** Parses style definitions (both styles.xml and automatic styles in content.xml). */
    private static class StyleHandler extends DefaultHandler {
        final Map<String, Style> styles;
        final Map<String, Boolean> numberedLists;
        final String[] lang;
        Style cur;
        String curList;
        boolean inDefault;

        StyleHandler(Map<String, Style> styles, Map<String, Boolean> numberedLists, String[] lang) {
            this.styles = styles;
            this.numberedLists = numberedLists;
            this.lang = lang;
        }

        /** Returns true if the element was a style element (handled). */
        boolean styleStart(String n, Attributes a) {
            switch (n) {
                case "style":
                    cur = new Style();
                    cur.parent = Xml.attr(a, "parent-style-name");
                    String ol = Xml.attr(a, "default-outline-level");
                    if (ol != null) try {
                        cur.outline = Integer.parseInt(ol);
                    } catch (Exception ignored) {
                    }
                    String name = Xml.attr(a, "name");
                    if (name != null) styles.put(name, cur);
                    return true;
                case "default-style":
                    inDefault = true;
                    return true;
                case "text-properties": {
                    if (inDefault && lang != null && lang[0] == null) {
                        String l = Xml.attr(a, "language");
                        if (l != null && !l.equals("zxx") && !l.equals("none")) lang[0] = l;
                    }
                    if (cur == null) return true;
                    String w = Xml.attr(a, "font-weight");
                    if (w != null) cur.bold = w.equals("bold") || w.startsWith("6") || w.startsWith("7")
                            || w.startsWith("8") || w.startsWith("9");
                    String s = Xml.attr(a, "font-style");
                    if (s != null) cur.italic = s.equals("italic") || s.equals("oblique");
                    String u = Xml.attr(a, "text-underline-style");
                    if (u != null) cur.underline = !u.equals("none");
                    String lt = Xml.attr(a, "text-line-through-style");
                    if (lt != null) cur.strike = !lt.equals("none");
                    String bg = Xml.attr(a, "background-color");
                    if (bg != null) cur.mark = !bg.equals("transparent") && !bg.equalsIgnoreCase("#ffffff");
                    String pos = Xml.attr(a, "text-position");
                    if (pos != null) {
                        if (pos.startsWith("super") || pos.startsWith("33%")) cur.vert = Book.SUP;
                        else if (pos.startsWith("sub") || pos.startsWith("-")) cur.vert = Book.SUB;
                    }
                    return true;
                }
                case "paragraph-properties": {
                    if (cur == null) return true;
                    String al = Xml.attr(a, "text-align");
                    if (al != null) cur.align = al.equals("center") ? Book.AL_CENTER
                            : (al.equals("end") || al.equals("right")) ? Book.AL_RIGHT : Book.AL_DEFAULT;
                    String br = Xml.attr(a, "break-before");
                    if ("page".equals(br)) cur.pageBefore = true;
                    return true;
                }
                case "list-style":
                    curList = Xml.attr(a, "name");
                    return true;
                case "list-level-style-number":
                    if (curList != null && "1".equals(Xml.attr(a, "level"))) {
                        String f = Xml.attr(a, "num-format");
                        numberedLists.put(curList, f != null && !f.isEmpty());
                    }
                    return true;
                case "list-level-style-bullet":
                    if (curList != null && "1".equals(Xml.attr(a, "level"))) numberedLists.put(curList, false);
                    return true;
                default:
                    return false;
            }
        }

        void styleEnd(String n) {
            if (n.equals("style")) cur = null;
            else if (n.equals("default-style")) inDefault = false;
            else if (n.equals("list-style")) curList = null;
        }

        @Override
        public void startElement(String uri, String localName, String qName, Attributes a) {
            styleStart(Xml.local(localName, qName), a);
        }

        @Override
        public void endElement(String uri, String localName, String qName) {
            styleEnd(Xml.local(localName, qName));
        }
    }

    private static final class ContentHandler extends StyleHandler {
        final BookBuilder bb;
        final Zip zip;
        final List<String> notes = new ArrayList<>();
        final Map<String, String> imageIds = new HashMap<>();
        int headings;
        boolean inStyles, inBody;
        int skip;
        String skipName;
        final List<Integer> fmtStack = new ArrayList<>();
        final List<String> elStack = new ArrayList<>();
        // lists: numbered flag + counter
        final List<String> listStyles = new ArrayList<>();
        final List<int[]> listCounters = new ArrayList<>();
        int paraDepth;
        boolean noteCitation;
        StringBuilder noteBody;
        int noteDepth;

        ContentHandler(BookBuilder bb, Zip zip, Map<String, Style> styles, Map<String, Boolean> numberedLists) {
            super(styles, numberedLists, null);
            this.bb = bb;
            this.zip = zip;
        }

        private Style style(String name) {
            return name == null ? null : styles.get(name);
        }

        private int fmtOf(String styleName) {
            int f = 0;
            Boolean b = null, i = null, u = null, st = null, mk = null;
            int vert = 0;
            Style s = style(styleName);
            for (int guard = 0; s != null && guard < 10; guard++) {
                if (b == null) b = s.bold;
                if (i == null) i = s.italic;
                if (u == null) u = s.underline;
                if (st == null) st = s.strike;
                if (mk == null) mk = s.mark;
                if (vert == 0) vert = s.vert;
                s = style(s.parent);
            }
            if (b != null && b) f |= Book.B;
            if (i != null && i) f |= Book.I;
            if (u != null && u) f |= Book.U;
            if (st != null && st) f |= Book.S;
            if (mk != null && mk) f |= Book.MARK;
            return f | vert;
        }

        private int alignOf(String styleName) {
            Style s = style(styleName);
            for (int guard = 0; s != null && guard < 10; guard++) {
                if (s.align >= 0) return s.align;
                s = style(s.parent);
            }
            return Book.AL_DEFAULT;
        }

        private int outlineOf(String styleName) {
            Style s = style(styleName);
            for (int guard = 0; s != null && guard < 10; guard++) {
                if (s.outline > 0) return s.outline;
                s = style(s.parent);
            }
            return 0;
        }

        private boolean pageBefore(String styleName) {
            Style s = style(styleName);
            return s != null && s.pageBefore;
        }

        private int fmt() {
            int f = 0;
            for (int v : fmtStack) f |= v;
            return f;
        }

        private static boolean skipElement(String n) {
            switch (n) {
                case "table-of-content-source":
                case "alphabetical-index":
                case "illustration-index":
                case "table-index":
                case "object-index":
                case "user-index":
                case "bibliography":
                case "annotation":
                case "tracked-changes":
                case "sequence-decls":
                case "variable-decls":
                case "user-field-decls":
                case "forms":
                case "note-citation":
                    return true;
                default:
                    return false;
            }
        }

        @Override
        public void startElement(String uri, String localName, String qName, Attributes a) {
            String n = Xml.local(localName, qName);
            if (n.equals("automatic-styles")) inStyles = true;
            if (inStyles) {
                styleStart(n, a);
                return;
            }
            if (skip > 0) {
                if (n.equals(skipName)) skip++;
                return;
            }
            if (n.equals("note-citation")) {
                noteCitation = true;
                skip = 1;
                skipName = n;
                return;
            }
            if (skipElement(n)) {
                skip = 1;
                skipName = n;
                return;
            }
            if (noteBody != null) {
                if (n.equals("p") || n.equals("h")) noteBody.append(' ');
                if (n.equals("note")) noteDepth++;
                elStack.add(n);
                return;
            }
            elStack.add(n);
            switch (n) {
                case "note":
                    noteDepth = 1;
                    break;
                case "note-body":
                    noteBody = new StringBuilder();
                    break;
                case "list": {
                    String ls = Xml.attr(a, "style-name");
                    if (ls == null && !listStyles.isEmpty()) ls = listStyles.get(listStyles.size() - 1);
                    listStyles.add(ls);
                    listCounters.add(new int[]{0});
                    break;
                }
                case "p":
                case "h": {
                    bb.endPara();
                    paraDepth++;
                    String sn = Xml.attr(a, "style-name");
                    if (pageBefore(sn)) bb.pageBreak();
                    int level = 0;
                    if (n.equals("h")) {
                        String ol = Xml.attr(a, "outline-level");
                        try {
                            level = ol != null ? Integer.parseInt(ol) : 1;
                        } catch (Exception e) {
                            level = 1;
                        }
                    } else {
                        level = outlineOf(sn);
                    }
                    boolean inList = elStack.contains("list-item");
                    int lists = 0;
                    for (String e : elStack) if (e.equals("list")) lists++;
                    bb.setNextDepth(lists - 1);
                    if (level > 0) {
                        headings++;
                        bb.setNext(Kind.HEADING, Math.min(6, level), Book.AL_DEFAULT, Book.ST_NORMAL);
                    } else {
                        bb.setNext(Kind.PARA, 0, alignOf(sn), inList ? Book.ST_LIST : Book.ST_NORMAL);
                    }
                    fmtStack.add(fmtOf(sn));
                    if (inList && isFirstParaOfItem()) {
                        String ls = listStyles.isEmpty() ? null : listStyles.get(listStyles.size() - 1);
                        Boolean numbered = ls == null ? null : numberedLists.get(ls);
                        if (numbered != null && numbered) {
                            int[] c = listCounters.get(listCounters.size() - 1);
                            c[0]++;
                            bb.text(c[0] + ". ", 0);
                        } else if (level == 0) {
                            bb.text("• ", 0);
                        }
                    }
                    break;
                }
                case "list-item":
                    itemFirstPara = true;
                    break;
                case "index-body":
                    indexBody++;
                    break;
                case "bookmark":
                case "bookmark-start": {
                    String name = Xml.attr(a, "name");
                    if (name != null && !name.isEmpty()) bb.anchor(name);
                    break;
                }
                case "a":
                    linkStack.add(link(Xml.attr(a, "href")));
                    applyLink();
                    fmtStack.add(fmtOf(Xml.attr(a, "style-name")));
                    break;
                case "span":
                    fmtStack.add(fmtOf(Xml.attr(a, "style-name")));
                    break;
                case "table":
                    bb.endPara();
                    bb.tableStart();
                    break;
                case "table-row":
                    bb.rowStart();
                    break;
                case "table-cell": {
                    int span = 1;
                    try {
                        String cs = Xml.attr(a, "number-columns-spanned");
                        if (cs != null) span = Integer.parseInt(cs);
                    } catch (Exception ignored) {
                    }
                    bb.cellStart(false, span);
                    break;
                }
                case "line-break":
                    bb.lineBreak();
                    break;
                case "tab":
                    bb.text(" ", fmt());
                    break;
                case "s": {
                    bb.text(" ", fmt());
                    break;
                }
                case "soft-page-break":
                    break;
                case "image": {
                    String href = Xml.attr(a, "href");
                    if (href != null && !href.contains("://")) {
                        String path = HtmlReader.normalize(href);
                        String id = imageIds.get(path);
                        if (id == null) {
                            byte[] d = zip.get(path);
                            if (d != null) {
                                id = bb.book.addImage(null, d);
                                imageIds.put(path, id);
                            }
                        }
                        if (id != null) bb.image(id);
                    }
                    break;
                }
                case "text":
                case "body":
                    inBody = true;
                    break;
                default:
            }
        }

        private boolean itemFirstPara;
        /** Inside the entries of a table of contents. */
        private int indexBody;

        /**
         * Link target: a web address, a bookmark of the document ("#name"), or a heading
         * ("#1.Introduction|outline", resolved by its text).
         */
        private String link(String href) {
            if (href == null) return null;
            String h = href.trim();
            if (h.startsWith("#") && h.length() > 1) {
                String t = HtmlReader.decodeHref(h.substring(1));
                if (t.endsWith("|outline")) return "#outline:" + t.substring(0, t.length() - 8);
                int bar = t.lastIndexOf('|');
                if (bar > 0 && t.indexOf(' ', bar) < 0) t = t.substring(0, bar);   // "#Table1|table" and the like
                return "#" + t;
            }
            return DocxReader.webLink(h);
        }
        private final List<String> linkStack = new ArrayList<>();

        private void applyLink() {
            String l = null;
            for (int k = linkStack.size() - 1; k >= 0 && l == null; k--) l = linkStack.get(k);
            bb.setLink(l);
        }

        private boolean isFirstParaOfItem() {
            boolean f = itemFirstPara;
            itemFirstPara = false;
            return f;
        }

        @Override
        public void characters(char[] ch, int start, int length) {
            if (inStyles || skip > 0) return;
            if (noteBody != null) {
                noteBody.append(ch, start, length);
                return;
            }
            if (paraDepth == 0) return;
            bb.text(new String(ch, start, length), fmt());
        }

        @Override
        public void endElement(String uri, String localName, String qName) {
            String n = Xml.local(localName, qName);
            if (inStyles) {
                styleEnd(n);
                if (n.equals("automatic-styles")) inStyles = false;
                return;
            }
            if (skip > 0) {
                if (n.equals(skipName)) skip--;
                return;
            }
            if (!elStack.isEmpty()) elStack.remove(elStack.size() - 1);
            if (noteBody != null) {
                if (n.equals("note")) {
                    noteDepth--;
                    if (noteDepth <= 0) {
                        String t = noteBody.toString().replaceAll("\\s+", " ").trim();
                        noteBody = null;
                        if (!t.isEmpty()) {
                            notes.add(notes.size() + 1 + ". " + t);
                            bb.text(String.valueOf(notes.size()), Book.SUP | Book.NOTE);
                        }
                    }
                }
                return;
            }
            switch (n) {
                case "index-body":
                    indexBody = Math.max(0, indexBody - 1);
                    break;
                case "p":
                case "h":
                    if (indexBody > 0) bb.stripPageNumber();
                    bb.endPara();
                    paraDepth = Math.max(0, paraDepth - 1);
                    if (!fmtStack.isEmpty()) fmtStack.remove(fmtStack.size() - 1);
                    bb.setNextPara();
                    break;
                case "a":
                    if (!linkStack.isEmpty()) linkStack.remove(linkStack.size() - 1);
                    applyLink();
                    if (!fmtStack.isEmpty()) fmtStack.remove(fmtStack.size() - 1);
                    break;
                case "span":
                    if (!fmtStack.isEmpty()) fmtStack.remove(fmtStack.size() - 1);
                    break;
                case "table-cell":
                    bb.cellEnd();
                    break;
                case "table-row":
                    bb.rowEnd();
                    break;
                case "table":
                    bb.tableEnd();
                    break;
                case "list":
                    if (!listStyles.isEmpty()) listStyles.remove(listStyles.size() - 1);
                    if (!listCounters.isEmpty()) listCounters.remove(listCounters.size() - 1);
                    break;
                default:
            }
        }
    }
}
