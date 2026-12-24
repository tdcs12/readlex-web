package io.github.meszarosatilla.readlex.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;

/**
 * Format-independent intermediate representation of a document: a flat list of blocks
 * (paragraphs, headings, images, tables, breaks) plus metadata and image resources.
 * Every reader produces one of these; ReadLex shows it in the reader.
 */
public final class Book {

    public String title;
    public String author;
    /** BCP 47 language tag; null means "detect". */
    public String language;
    /** Original file name (used for fallback title/author). */
    public String sourceName;
    /** Web address of an article (null for files). */
    public String sourceUrl;
    /** Publication date of an article, ISO "yyyy-MM-dd" if known. */
    public String published;
    /** Short summary of an article. */
    public String description;
    /** Name of the web site of an article. */
    public String siteName;
    /** Source format label, e.g. "DOCX". */
    public String format;
    /** Image id of the cover, if the source had one. */
    public String cover;
    /** True when the source had real (styled/tagged) headings. */
    public boolean hasRealHeadings;
    /** Heading block of the collected footnotes, localized in {@link Converter#finish}. */
    public Block notesHeading;
    /** The source itself was Markdown: written out unchanged (with front matter added if it has none). */
    public String rawMarkdown;
    /** Text encoding that was used (only for plain-text-like sources). */
    public String encoding;

    public final List<Block> blocks = new ArrayList<>();
    public final Map<String, Res> images = new LinkedHashMap<>();
    public final List<String> notes = new ArrayList<>();
    /**
     * Anchors that mark the start of a source file (an EPUB chapter file): a link to one of them
     * leads to the first heading at or after it rather than to the section before it.
     */
    public final java.util.Set<String> startAnchors = new java.util.HashSet<>();
    /** Heading of a generated table of contents, localized in {@link Converter#finish}. */
    public Block tocHeading;

    /** Binary resource (image). {@code data} may be null for a web image that could not be downloaded. */
    public static final class Res {
        public final String mime;
        public final byte[] data;
        /** Original web address (articles), or null. */
        public final String url;

        public Res(String mime, byte[] data) {
            this(mime, data, null);
        }

        public Res(String mime, byte[] data, String url) {
            this.mime = mime;
            this.data = data;
            this.url = url;
        }
    }

    /** Character formatting flags. */
    public static final int B = 1, I = 2, U = 4, SUP = 8, SUB = 16, MONO = 32, S = 64;
    /** Footnote reference (always together with SUP). */
    public static final int NOTE = 128;
    /** Highlighted text (HTML mark, Markdown ==text==, Word highlight). */
    public static final int MARK = 256;

    /** A run of text with uniform formatting; text "\n" means a line break. */
    public static final class Run {
        public String text;
        public final int fmt;
        /**
         * Link target: an absolute web or mail address, an internal link ("#" + anchor key, see
         * {@link Block#anchors}), or null.
         */
        public final String href;

        public Run(String text, int fmt) {
            this(text, fmt, null);
        }

        public Run(String text, int fmt, String href) {
            this.text = text;
            this.fmt = fmt;
            this.href = href;
        }

        public boolean isInternalLink() {
            return href != null && href.startsWith("#");
        }

        public boolean isBreak() {
            return "\n".equals(text);
        }
    }

    public enum Kind { PARA, HEADING, IMAGE, SCENE, PAGE, TABLE }

    /** Paragraph styles. */
    public static final int ST_NORMAL = 0, ST_QUOTE = 1, ST_VERSE = 2, ST_PRE = 3, ST_LIST = 4;
    /** Alignment. */
    public static final int AL_DEFAULT = 0, AL_CENTER = 1, AL_RIGHT = 2;

    /** One table cell: its own little list of blocks. */
    public static final class Cell {
        public final List<Block> blocks = new ArrayList<>();
        public boolean header;
        public int colspan = 1;

        public String text() {
            StringBuilder sb = new StringBuilder();
            for (Block b : blocks) {
                String t = b.text();
                if (t.isEmpty()) continue;
                if (sb.length() > 0) sb.append(' ');
                sb.append(t);
            }
            return sb.toString();
        }
    }

    public static final class Block {
        public Kind kind;
        public int level;      // heading level 1..6
        public int align;
        public int style;
        /** Nesting depth of a list item (0 = top level). */
        public int depth;
        public String image;   // image id for IMAGE blocks
        /** Alternative text / caption of an image. */
        public String alt;
        public final List<Run> runs = new ArrayList<>();
        /** Rows of a TABLE block. */
        public final List<List<Cell>> rows = new ArrayList<>();
        /** Plain-text context used by heading inference (blank lines around a TXT line). */
        public int blankBefore, blankAfter;
        /** Made by any2md (a contents list from the EPUB menu), not part of the source text. */
        public boolean generated;
        /** Anchor keys (ids, bookmarks) that point into this block; internal links refer to them. */
        public List<String> anchors;

        public void addAnchor(String key) {
            if (key == null || key.isEmpty()) return;
            if (anchors == null) anchors = new ArrayList<>(2);
            if (!anchors.contains(key)) anchors.add(key);
        }

        public void addAnchors(List<String> keys) {
            if (keys != null) for (String k : keys) addAnchor(k);
        }

        public Block(Kind kind) {
            this.kind = kind;
        }

        public String text() {
            if (kind == Kind.TABLE) {
                StringBuilder sb = new StringBuilder();
                for (List<Cell> row : rows)
                    for (Cell c : row) {
                        String t = c.text();
                        if (t.isEmpty()) continue;
                        if (sb.length() > 0) sb.append(' ');
                        sb.append(t);
                    }
                return sb.toString();
            }
            StringBuilder sb = new StringBuilder();
            for (Run r : runs) sb.append(r.isBreak() ? " " : r.text);
            return sb.toString().trim();
        }

        /** Text for the table of contents: line breaks become " – ". */
        public String tocText() {
            StringBuilder sb = new StringBuilder();
            for (Run r : runs) {
                if (r.isBreak()) {
                    if (sb.length() > 0 && !sb.toString().endsWith(" – ")) sb.append(" – ");
                } else sb.append(r.text);
            }
            String s = sb.toString().replaceAll("\\s+", " ").trim();
            if (s.endsWith(" –")) s = s.substring(0, s.length() - 2);
            return s;
        }

        public boolean allBold() {
            boolean any = false;
            for (Run r : runs) {
                if (r.isBreak() || r.text.trim().isEmpty()) continue;
                if ((r.fmt & B) == 0) return false;
                any = true;
            }
            return any;
        }
    }

    public String addImage(String mime, byte[] data) {
        if (data == null || data.length == 0) return null;
        String id = "i" + (images.size() + 1);
        images.put(id, new Res(mime, data));
        return id;
    }

    /** A web image; {@code data} may be null when it could not be downloaded. */
    public String addWebImage(String mime, byte[] data, String url) {
        if ((data == null || data.length == 0) && url == null) return null;
        String id = "i" + (images.size() + 1);
        images.put(id, new Res(mime, data == null || data.length == 0 ? null : data, url));
        return id;
    }

    /** Visits every block, including the blocks inside table cells. */
    public void forEachBlock(Consumer<Block> f) {
        visit(blocks, f);
    }

    private static void visit(List<Block> list, Consumer<Block> f) {
        for (Block b : list) {
            f.accept(b);
            if (b.kind == Kind.TABLE)
                for (List<Cell> row : b.rows)
                    for (Cell c : row) visit(c.blocks, f);
        }
    }

    /** Total characters of text, for statistics. */
    public int textLength() {
        int[] n = {0};
        forEachBlock(b -> {
            for (Run r : b.runs) n[0] += r.text.length();
        });
        return n[0];
    }

    public int headingCount() {
        int n = 0;
        for (Block b : blocks) if (b.kind == Kind.HEADING) n++;
        return n;
    }

    public int tableCount() {
        int n = 0;
        for (Block b : blocks) if (b.kind == Kind.TABLE) n++;
        return n;
    }

    /** Image type from the first bytes, or null. */
    public static String sniffMime(byte[] d) {
        if (d == null || d.length < 4) return null;
        int b0 = d[0] & 0xFF, b1 = d[1] & 0xFF, b2 = d[2] & 0xFF, b3 = d[3] & 0xFF;
        if (b0 == 0xFF && b1 == 0xD8) return "image/jpeg";
        if (b0 == 0x89 && b1 == 'P' && b2 == 'N' && b3 == 'G') return "image/png";
        if (b0 == 'G' && b1 == 'I' && b2 == 'F') return "image/gif";
        if (b0 == 'B' && b1 == 'M') return "image/bmp";
        if (b0 == 'R' && b1 == 'I' && b2 == 'F' && b3 == 'F' && d.length > 12 && d[8] == 'W' && d[9] == 'E')
            return "image/webp";
        if ((b0 == 'I' && b1 == 'I' && b2 == 42) || (b0 == 'M' && b1 == 'M' && b3 == 42)) return "image/tiff";
        if (b0 == 0xD7 && b1 == 0xCD && b2 == 0xC6 && b3 == 0x9A) return "image/wmf";
        if (b0 == 1 && b1 == 0 && b2 == 0 && b3 == 0 && d.length > 44 && d[40] == ' ' && d[41] == 'E') return "image/emf";
        if (d.length > 12 && d[4] == 'f' && d[5] == 't' && d[6] == 'y' && d[7] == 'p') {
            String brand = new String(d, 8, 4, StandardCharsets.ISO_8859_1);
            if (brand.startsWith("avif") || brand.startsWith("avis")) return "image/avif";
        }
        String head = new String(d, 0, Math.min(d.length, 256), StandardCharsets.ISO_8859_1);
        if (head.contains("<svg") || (head.startsWith("<?xml") && head.contains("svg"))) return "image/svg+xml";
        return null;
    }
}
