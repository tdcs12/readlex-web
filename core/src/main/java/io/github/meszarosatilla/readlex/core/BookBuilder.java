package io.github.meszarosatilla.readlex.core;

import io.github.meszarosatilla.readlex.core.Book.Block;
import io.github.meszarosatilla.readlex.core.Book.Cell;
import io.github.meszarosatilla.readlex.core.Book.Kind;
import io.github.meszarosatilla.readlex.core.Book.Run;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Streaming sink used by the readers: collects text into paragraphs, collapsing
 * whitespace like a browser does, and merges runs with equal formatting.
 * Tables are collected cell by cell; layout tables (one column, long text) are unwrapped.
 */
public final class BookBuilder {

    public final Book book;
    private Block cur;
    private boolean spacePending;

    private Kind nextKind = Kind.PARA;
    private int nextLevel, nextAlign, nextStyle, nextDepth;
    private String href;
    /** Anchors waiting for the next block (an id before any text of it). */
    private final List<String> pendingAnchors = new ArrayList<>();

    // tables: only the outermost one is kept as a table, inner ones are flattened into its cells
    private int tableDepth;
    private Table table;

    private static final class Table {
        final List<List<Cell>> rows = new ArrayList<>();
        final List<Block> before = new ArrayList<>();
        List<Cell> row;
        Cell cell;
    }

    public BookBuilder(Book book) {
        this.book = book;
    }

    /** Properties of the paragraph that the next text will start. */
    public void setNext(Kind kind, int level, int align, int style) {
        nextKind = kind;
        nextLevel = level;
        nextAlign = align;
        nextStyle = style;
    }

    public void setNextPara() {
        setNext(Kind.PARA, 0, Book.AL_DEFAULT, Book.ST_NORMAL);
    }

    /** List nesting depth of the next paragraph (0 = top level). */
    public void setNextDepth(int depth) {
        nextDepth = Math.max(0, Math.min(8, depth));
    }

    /** Link target of the following text; null ends the link. */
    public void setLink(String target) {
        href = target;
    }

    /**
     * An anchor (element id, bookmark) at the current position. Inside a paragraph that already has
     * text it belongs to that paragraph, otherwise to the next block.
     * {@code fileStart}: the anchor is the start of a source file (see {@link Book#startAnchors}).
     */
    public void anchor(String key, boolean fileStart) {
        if (key == null || key.isEmpty()) return;
        if (fileStart) book.startAnchors.add(key);
        if (cur != null && hasText(cur)) cur.addAnchor(key);
        else if (!pendingAnchors.contains(key)) pendingAnchors.add(key);
    }

    public void anchor(String key) {
        anchor(key, false);
    }

    /** Adds a block to the current target and hands it the waiting anchors. */
    private void add(List<Block> t, Block b) {
        if (!pendingAnchors.isEmpty()) {
            b.addAnchors(pendingAnchors);
            pendingAnchors.clear();
        }
        t.add(b);
    }

    /**
     * Removes a page number at the end of the current paragraph of a table of contents
     * ("Chapter one ........ 12" – page numbers mean nothing in a note).
     */
    public void stripPageNumber() {
        if (cur == null) return;
        for (int k = cur.runs.size() - 1; k >= 0; k--) {
            Run r = cur.runs.get(k);
            if (r.isBreak()) return;
            String t = rtrim(r.text);
            if (t.isEmpty()) {
                if (k > 0) cur.runs.remove(k);
                continue;
            }
            java.util.regex.Matcher m = PAGE_NO.matcher(t);
            if (m.find()) {
                String rest = t.substring(0, m.start());
                boolean before = false;
                for (int j = 0; j < k && !before; j++) if (!cur.runs.get(j).isBreak() && !cur.runs.get(j).text.trim().isEmpty()) before = true;
                if (!rest.trim().isEmpty() || before) {
                    if (rest.trim().isEmpty()) cur.runs.remove(k);
                    else r.text = rest;
                }
            }
            return;
        }
    }

    private static final java.util.regex.Pattern PAGE_NO =
            java.util.regex.Pattern.compile("[\\s.\u2026\u00A0]+\\d{1,5}$|^\\d{1,5}$");

    public boolean inParagraph() {
        return cur != null && hasText(cur);
    }

    /** The list new blocks go to: a table cell, the text before a table, or the book. */
    private List<Block> target() {
        if (table == null) return book.blocks;
        return table.cell != null ? table.cell.blocks : table.before;
    }

    private Block ensure() {
        if (cur == null) {
            cur = new Block(nextKind);
            cur.level = nextLevel;
            cur.align = nextAlign;
            cur.style = nextStyle;
            cur.depth = nextStyle == Book.ST_LIST ? nextDepth : 0;
        }
        return cur;
    }

    /** Appends text, collapsing whitespace runs into single spaces. */
    public void text(CharSequence s, int fmt) {
        if (s == null || s.length() == 0) return;
        if (nextStyle == Book.ST_PRE && (cur == null || cur.style == Book.ST_PRE)) {
            preText(s, fmt);
            return;
        }
        StringBuilder out = null;
        boolean started = cur != null && hasText(cur);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (isWs(c)) {
                spacePending = true;
                continue;
            }
            if (Character.isISOControl(c) && c != '\t') continue;
            if (out == null) out = new StringBuilder(s.length());
            if (spacePending && (started || out.length() > 0)) out.append(' ');
            spacePending = false;
            out.append(c);
        }
        if (out != null && out.length() > 0) append(out.toString(), fmt);
    }

    private void preText(CharSequence s, int fmt) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\r') continue;
            if (c == '\n') {
                if (out.length() > 0) append(out.toString(), fmt);
                out.setLength(0);
                ensure().runs.add(new Run("\n", 0));
                continue;
            }
            if (c == '\t') out.append("    ");
            else if (!Character.isISOControl(c)) out.append(c);
        }
        if (out.length() > 0) append(out.toString(), fmt);
    }

    private void append(String t, int fmt) {
        Block b = ensure();
        int n = b.runs.size();
        if (n > 0) {
            Run last = b.runs.get(n - 1);
            if (!last.isBreak() && last.fmt == fmt && Objects.equals(last.href, href)) {
                last.text += t;
                return;
            }
            // a space that only separates two links stays outside of both
        }
        b.runs.add(new Run(t, fmt, href));
    }

    /** Line break inside the current paragraph (ignored at paragraph start). */
    public void lineBreak() {
        if (cur == null || !hasText(cur)) return;
        Run last = cur.runs.get(cur.runs.size() - 1);
        if (last.isBreak() && cur.style != Book.ST_PRE) {
            // two breaks in a row end the paragraph
            endPara();
            return;
        }
        cur.runs.add(new Run("\n", 0));
        spacePending = false;
    }

    public void endPara() {
        if (cur != null) {
            // drop trailing line breaks and whitespace
            while (!cur.runs.isEmpty()) {
                Run last = cur.runs.get(cur.runs.size() - 1);
                if (last.isBreak()) {
                    cur.runs.remove(cur.runs.size() - 1);
                    continue;
                }
                String t = rtrim(last.text);
                if (t.isEmpty()) {
                    cur.runs.remove(cur.runs.size() - 1);
                    continue;
                }
                last.text = t;
                break;
            }
            while (!cur.runs.isEmpty() && cur.runs.get(0).isBreak()) cur.runs.remove(0);
            if (hasText(cur)) add(target(), cur);
        }
        cur = null;
        spacePending = false;
    }

    public void image(String id) {
        image(id, null);
    }

    public void image(String id, String alt) {
        if (id == null) return;
        endPara();
        Block b = new Block(Kind.IMAGE);
        b.image = id;
        if (alt != null && !alt.trim().isEmpty()) b.alt = alt.replaceAll("\\s+", " ").trim();
        add(target(), b);
    }

    public void scene() {
        endPara();
        List<Block> t = target();
        if (table != null && t != book.blocks) return;
        if (!t.isEmpty() && t.get(t.size() - 1).kind == Kind.SCENE) return;
        t.add(new Block(Kind.SCENE));
    }

    public void pageBreak() {
        endPara();
        if (table != null) return;
        if (book.blocks.isEmpty()) return;
        Kind k = book.blocks.get(book.blocks.size() - 1).kind;
        if (k == Kind.PAGE || k == Kind.HEADING) return;
        book.blocks.add(new Block(Kind.PAGE));
    }

    /** Adds a complete heading and returns it. */
    public Block heading(int level, String text) {
        endPara();
        Kind k = nextKind;
        int l = nextLevel, a = nextAlign, s = nextStyle;
        setNext(Kind.HEADING, level, Book.AL_DEFAULT, Book.ST_NORMAL);
        text(text, 0);
        List<Block> t = target();
        int before = t.size();
        endPara();
        setNext(k, l, a, s);
        return t.size() > before ? t.get(t.size() - 1) : null;
    }

    /** Adds the "Notes" heading; its text is localized once the book language is known. */
    public void notesHeading() {
        book.notesHeading = heading(1, "Notes");
    }

    /** Adds a complete plain paragraph. */
    public void para(String text) {
        endPara();
        text(text, 0);
        endPara();
    }

    // ------------------------------------------------------------------ tables

    public void tableStart() {
        endPara();
        tableDepth++;
        if (tableDepth == 1) table = new Table();
    }

    public void rowStart() {
        endPara();
        if (tableDepth != 1 || table == null) return;
        table.row = new ArrayList<>();
        table.rows.add(table.row);
        table.cell = null;
    }

    public void cellStart(boolean header, int colspan) {
        endPara();
        if (tableDepth != 1 || table == null) return;
        if (table.row == null) rowStart();
        Cell c = new Cell();
        c.header = header;
        c.colspan = Math.max(1, Math.min(20, colspan));
        table.row.add(c);
        table.cell = c;
    }

    /** Column span of the current cell (known only after the cell started, e.g. in DOCX). */
    public void cellSpan(int span) {
        if (tableDepth == 1 && table != null && table.cell != null) table.cell.colspan = Math.max(1, Math.min(20, span));
    }

    public void cellEnd() {
        endPara();
        if (tableDepth == 1 && table != null) table.cell = null;
    }

    public void rowEnd() {
        endPara();
        if (tableDepth == 1 && table != null) {
            table.row = null;
            table.cell = null;
        }
    }

    public void tableEnd() {
        endPara();
        if (tableDepth == 0) return;
        tableDepth--;
        if (tableDepth > 0 || table == null) return;
        Table t = table;
        table = null;
        book.blocks.addAll(t.before);
        // drop empty rows
        List<List<Cell>> rows = new ArrayList<>();
        int cols = 0;
        boolean layout = false;
        for (List<Cell> r : t.rows) {
            boolean any = false;
            int n = 0;
            for (Cell c : r) {
                n += c.colspan;
                if (!c.blocks.isEmpty()) any = true;
                int chars = 0;
                for (Block b : c.blocks) {
                    if (b.kind == Kind.HEADING) layout = true;
                    chars += b.text().length();
                }
                if (chars > 1200 || c.blocks.size() > 8) layout = true;
            }
            if (!any) continue;
            rows.add(r);
            cols = Math.max(cols, n);
        }
        if (rows.isEmpty()) return;
        if (layout || cols < 2) {
            // a layout table: keep its text in reading order
            for (List<Cell> r : rows)
                for (Cell c : r) book.blocks.addAll(c.blocks);
            return;
        }
        Block tb = new Block(Kind.TABLE);
        tb.rows.addAll(rows);
        add(book.blocks, tb);
    }

    public Book finish() {
        endPara();
        while (tableDepth > 0) tableEnd();
        // anchors at the very end point to the last block
        if (!pendingAnchors.isEmpty() && !book.blocks.isEmpty()) {
            book.blocks.get(book.blocks.size() - 1).addAnchors(pendingAnchors);
            pendingAnchors.clear();
        }
        // trim leading/trailing breaks
        while (!book.blocks.isEmpty() && isBreakBlock(book.blocks.get(0))) book.blocks.remove(0);
        while (!book.blocks.isEmpty() && isBreakBlock(book.blocks.get(book.blocks.size() - 1)))
            book.blocks.remove(book.blocks.size() - 1);
        return book;
    }

    private static boolean isBreakBlock(Block b) {
        return b.kind == Kind.PAGE || b.kind == Kind.SCENE;
    }

    static boolean hasText(Block b) {
        for (Run r : b.runs) {
            if (r.isBreak()) continue;
            for (int i = 0; i < r.text.length(); i++) {
                char c = r.text.charAt(i);
                if (!isWs(c) && c != '\u00A0') return true;
            }
        }
        return false;
    }

    static boolean isWs(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\f' || c == '\u000B'
                || c == '\u2028' || c == '\u2029' || c == '\u200B' || c == '\uFEFF';
    }

    static String rtrim(String s) {
        int e = s.length();
        while (e > 0 && (isWs(s.charAt(e - 1)) || s.charAt(e - 1) == '\u00A0')) e--;
        return s.substring(0, e);
    }
}
