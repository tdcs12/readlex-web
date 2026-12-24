package io.github.meszarosatilla.readlex.core;

import io.github.meszarosatilla.readlex.core.Book.Block;
import io.github.meszarosatilla.readlex.core.Book.Kind;
import io.github.meszarosatilla.readlex.core.Book.Run;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Plain text reader: works out how paragraphs are separated (blank lines, indentation,
 * hard-wrapped lines) and marks chapter headings and scene breaks.
 */
public final class TxtReader {

    private TxtReader() {
    }

    private static final class Line {
        final String text;   // trimmed
        final int indent;
        final boolean blank;
        final boolean formFeed;

        Line(String raw) {
            formFeed = raw.indexOf('\f') >= 0;
            String r = raw.replace("\f", "");
            int ind = 0, i = 0;
            while (i < r.length()) {
                char c = r.charAt(i);
                if (c == ' ' || c == ' ' || c == '　') ind++;
                else if (c == '\t') ind += 4;
                else break;
                i++;
            }
            indent = ind;
            text = r.substring(i).trim();
            blank = text.isEmpty();
        }
    }

    private static final class Para {
        final List<String> lines = new ArrayList<>();
        boolean breaks;      // keep line breaks between lines (verse)
        int blankBefore, blankAfter;
        boolean pageBefore;
    }

    private static final Pattern META = Pattern.compile("^(Title|Author|Cím|Szerző|Titel|Autor|Titre|Auteur)\\s*:\\s*(.+)$",
            Pattern.CASE_INSENSITIVE);

    public static Book read(String text, Book book, boolean detectChapters) {
        text = text.replace("\r\n", "\n").replace('\r', '\n');
        String[] raw = text.split("\n", -1);
        List<Line> lines = new ArrayList<>(raw.length);
        for (String r : raw) lines.add(new Line(r));

        readMeta(lines, book);

        // ---- statistics
        int nonBlank = 0, blank = 0, indented = 0;
        List<Integer> lens = new ArrayList<>();
        for (Line l : lines) {
            if (l.blank) blank++;
            else {
                nonBlank++;
                lens.add(l.text.length());
                if (l.indent >= 2) indented++;
            }
        }
        if (nonBlank == 0) return book;
        int[] sorted = new int[lens.size()];
        for (int i = 0; i < sorted.length; i++) sorted[i] = lens.get(i);
        Arrays.sort(sorted);
        int median = sorted[sorted.length / 2];
        int wrap = wrapWidth(sorted);
        boolean blockMode = blank * 100 >= nonBlank * 12;
        boolean indentMode = !blockMode && indented * 100 >= nonBlank * 5 && indented * 100 <= nonBlank * 70;

        // ---- paragraphs
        List<Para> paras = new ArrayList<>();
        int blanks = 2;          // treat start of file like a section start
        boolean page = false;
        Para cur = null;
        for (int i = 0; i < lines.size(); i++) {
            Line l = lines.get(i);
            if (l.formFeed) page = true;
            if (l.blank) {
                blanks++;
                if (cur != null) {
                    paras.add(cur);
                    cur = null;
                }
                continue;
            }
            boolean startNew;
            if (cur == null) startNew = true;
            else if (blockMode) startNew = false;
            else if (wrap > 0) {
                String prev = cur.lines.get(cur.lines.size() - 1);
                startNew = (indentMode && l.indent >= 2)
                        || (prev.length() < wrap * 8 / 10 && endsSentence(prev))
                        || prev.length() < wrap / 2
                        || Headings.isSceneBreak(prev) || Headings.isSceneBreak(l.text);
            } else if (indentMode) {
                startNew = l.indent >= 2;
            } else startNew = true;

            if (startNew && cur != null) {
                paras.add(cur);
                cur = null;
            }
            if (cur == null) {
                cur = new Para();
                cur.blankBefore = blanks;
                cur.pageBefore = page;
                page = false;
                if (!paras.isEmpty() && blanks > 0) paras.get(paras.size() - 1).blankAfter = blanks;
            }
            blanks = 0;
            cur.lines.add(l.text);
        }
        if (cur != null) paras.add(cur);
        if (!paras.isEmpty()) paras.get(paras.size() - 1).blankAfter = 2;

        // In block mode, decide how lines inside a block are joined.
        for (Para p : paras) {
            if (p.lines.size() < 2) continue;
            if (blockMode) {
                if (wrap > 0) {
                    p.breaks = false;
                } else if (median > 90) {
                    p.breaks = false;   // each line is a paragraph: handled below by splitting
                } else {
                    p.breaks = true;    // short unwrapped lines: verse, addresses
                }
            }
        }

        // ---- emit
        BookBuilder bb = new BookBuilder(book);
        for (Para p : paras) {
            if (p.pageBefore) bb.pageBreak();
            if (blockMode && wrap == 0 && median > 90 && p.lines.size() > 1) {
                for (int k = 0; k < p.lines.size(); k++) {
                    Para single = new Para();
                    single.lines.add(p.lines.get(k));
                    single.blankBefore = k == 0 ? p.blankBefore : 0;
                    single.blankAfter = k == p.lines.size() - 1 ? p.blankAfter : 0;
                    emit(bb, single, wrap);
                }
                continue;
            }
            emit(bb, p, wrap);
        }
        bb.finish();
        book.hasRealHeadings = false;
        if (detectChapters) {
            markdownHeadings(book);
            Headings.infer(book, true);
        }
        return book;
    }

    private static void emit(BookBuilder bb, Para p, int wrap) {
        String first = p.lines.get(0);
        if (p.lines.size() == 1 && Headings.isSceneBreak(first)) {
            bb.scene();
            return;
        }
        bb.endPara();
        boolean verse = p.breaks && p.lines.size() > 1;
        bb.setNext(Kind.PARA, 0, Book.AL_DEFAULT, verse ? Book.ST_VERSE : Book.ST_NORMAL);
        StringBuilder sb = new StringBuilder();
        for (int k = 0; k < p.lines.size(); k++) {
            String ln = p.lines.get(k);
            if (k == 0) {
                sb.append(ln);
                continue;
            }
            if (p.breaks || (wrap > 0 && sb.length() > 0 && lastLineShort(p.lines.get(k - 1), wrap))) {
                bb.text(sb, 0);
                sb.setLength(0);
                bb.lineBreak();
                sb.append(ln);
                continue;
            }
            join(sb, ln);
        }
        bb.text(sb, 0);
        Block b = currentBlock(bb);
        bb.endPara();
        if (b != null) {
            b.blankBefore = p.blankBefore;
            b.blankAfter = p.blankAfter;
        }
        bb.setNextPara();
    }

    private static boolean lastLineShort(String prevLine, int wrap) {
        return prevLine.length() < wrap * 6 / 10;
    }

    private static Block currentBlock(BookBuilder bb) {
        // The block that endPara() is about to add: peek by ending and re-reading the list size.
        int before = bb.book.blocks.size();
        bb.endPara();
        if (bb.book.blocks.size() > before) return bb.book.blocks.get(bb.book.blocks.size() - 1);
        return null;
    }

    /** Joins a wrapped line, undoing end-of-line hyphenation. */
    static void join(StringBuilder sb, String next) {
        int n = sb.length();
        if (n >= 2 && sb.charAt(n - 1) == '-' && Character.isLetter(sb.charAt(n - 2)) && !next.isEmpty()) {
            if (Character.isLowerCase(next.charAt(0))) {
                sb.setLength(n - 1);
            }
            sb.append(next);
            return;
        }
        if (n > 0 && sb.charAt(n - 1) == '­') {
            sb.setLength(n - 1);
            sb.append(next);
            return;
        }
        sb.append(' ').append(next);
    }

    static boolean endsSentence(String s) {
        if (s.isEmpty()) return true;
        char c = s.charAt(s.length() - 1);
        return ".!?:;\"”»…)]'’".indexOf(c) >= 0;
    }

    /** Detects hard-wrapped text; returns the wrap width or 0. */
    static int wrapWidth(int[] sorted) {
        int n = sorted.length;
        if (n < 20) return 0;
        int p90 = sorted[n * 9 / 10];
        if (p90 < 40 || p90 > 130) return 0;
        int near = 0, over = 0;
        for (int v : sorted) {
            if (v >= p90 - 12 && v <= p90 + 2) near++;
            if (v > p90 + 10) over++;
        }
        if (near * 100 >= n * 35 && over * 100 <= n * 3) return p90;
        return 0;
    }

    /** Reads "Title:" / "Author:" header lines and removes them from the text. */
    private static void readMeta(List<Line> lines, Book book) {
        int lim = Math.min(lines.size(), 60);
        for (int i = 0; i < lim; i++) {
            Matcher m = META.matcher(lines.get(i).text);
            if (!m.matches()) continue;
            String key = m.group(1).toLowerCase();
            String val = m.group(2).trim();
            if (val.isEmpty() || val.length() > 150) continue;
            if (key.startsWith("tit") || key.equals("cím")) {
                if (book.title == null) book.title = val;
            } else if (book.author == null) book.author = val;
            lines.set(i, new Line(""));
        }
    }

    private static final Pattern MD_HEADING = Pattern.compile("^(#{1,6})\\s+(\\S.*?)\\s*#*$");

    /** Markdown-style "# Title" lines become headings (when used at least twice). */
    private static void markdownHeadings(Book book) {
        List<Block> found = new ArrayList<>();
        for (Block b : book.blocks) {
            if (b.kind == Kind.PARA && b.runs.size() == 1 && MD_HEADING.matcher(b.runs.get(0).text).matches()) found.add(b);
        }
        if (found.size() < 2) return;
        for (Block b : found) {
            Matcher m = MD_HEADING.matcher(b.runs.get(0).text);
            if (!m.matches()) continue;
            b.kind = Kind.HEADING;
            b.level = m.group(1).length();
            b.runs.get(0).text = m.group(2);
        }
        book.hasRealHeadings = true;
    }

    /** Builds a book from a plain string (used for shared text snippets). */
    public static Book fromText(String text, String title) {
        Book b = new Book();
        b.title = title;
        b.format = "TXT";
        return read(text, b, true);
    }

    @SuppressWarnings("unused")
    private static String debug(Block b) {
        StringBuilder sb = new StringBuilder(b.kind.name()).append(':');
        for (Run r : b.runs) sb.append(r.isBreak() ? "|" : r.text);
        return sb.toString();
    }
}
