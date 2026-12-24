package io.github.meszarosatilla.readlex.core;

import io.github.meszarosatilla.readlex.core.Book.Block;
import io.github.meszarosatilla.readlex.core.Book.Kind;

import io.github.meszarosatilla.readlex.core.sax.Attributes;
import io.github.meszarosatilla.readlex.core.sax.DefaultHandler;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * EPUB reader used for "repairing" EPUBs: the content is re-read and written again as a clean,
 * standards-conforming EPUB that Send to Kindle accepts.
 */
public final class EpubReader {

    private EpubReader() {
    }

    /** Thrown when the EPUB is DRM protected. */
    public static final class DrmException extends IOException {
        public DrmException() {
            super("drm");
        }
    }

    public static Book read(Zip zip, Book book, String prefLang) throws IOException {
        byte[] enc = zip.get("META-INF/encryption.xml");
        if (enc != null) {
            String e = new String(enc, StandardCharsets.UTF_8);
            if (e.contains("EncryptedData") && (e.contains(".xhtml") || e.contains(".html") || e.contains(".htm\""))
                    && !e.contains("http://www.idpf.org/2008/embedding")) throw new DrmException();
        }
        String opfPath = null;
        byte[] container = zip.get("META-INF/container.xml");
        if (container != null) {
            final String[] p = {null};
            Xml.parse(container, new DefaultHandler() {
                @Override
                public void startElement(String uri, String localName, String qName, Attributes a) {
                    if ("rootfile".equals(Xml.local(localName, qName)) && p[0] == null) p[0] = Xml.attr(a, "full-path");
                }
            });
            opfPath = p[0];
        }
        if (opfPath == null) {
            for (String n : zip.names()) if (n.toLowerCase().endsWith(".opf")) { opfPath = n; break; }
        }
        if (opfPath == null) throw new IOException("no OPF");
        byte[] opf = zip.get(opfPath);
        if (opf == null) throw new IOException("no OPF");
        String opfDir = opfPath.contains("/") ? opfPath.substring(0, opfPath.lastIndexOf('/') + 1) : "";

        Map<String, String[]> manifest = new HashMap<>(); // id -> {href, media-type, properties}
        List<String> spine = new ArrayList<>();
        String[] coverMeta = {null};
        List<String> creators = new ArrayList<>();
        String[] tocId = {null};
        Xml.parse(opf, new DefaultHandler() {
            final StringBuilder sb = new StringBuilder();
            String cur;

            @Override
            public void startElement(String uri, String localName, String qName, Attributes a) {
                String n = Xml.local(localName, qName);
                switch (n) {
                    case "item":
                        manifest.put(Xml.attr(a, "id"), new String[]{Xml.attr(a, "href"), Xml.attr(a, "media-type"),
                                Xml.attr(a, "properties")});
                        break;
                    case "spine":
                        tocId[0] = Xml.attr(a, "toc");
                        break;
                    case "itemref":
                        if (!"no".equals(Xml.attr(a, "linear")) || spine.isEmpty()) spine.add(Xml.attr(a, "idref"));
                        else spine.add(Xml.attr(a, "idref"));
                        break;
                    case "meta":
                        if ("cover".equals(Xml.attr(a, "name"))) coverMeta[0] = Xml.attr(a, "content");
                        break;
                    case "title":
                    case "creator":
                    case "language":
                        cur = n;
                        sb.setLength(0);
                        break;
                    default:
                }
            }

            @Override
            public void characters(char[] ch, int start, int length) {
                if (cur != null) sb.append(ch, start, length);
            }

            @Override
            public void endElement(String uri, String localName, String qName) {
                if (cur == null) return;
                String v = sb.toString().replaceAll("\\s+", " ").trim();
                if (!v.isEmpty()) {
                    if (cur.equals("title") && book.title == null) book.title = v;
                    else if (cur.equals("creator") && !creators.contains(v)) creators.add(v);
                    else if (cur.equals("language") && book.language == null) book.language = v;
                }
                cur = null;
            }
        });
        if (!creators.isEmpty()) book.author = String.join(", ", creators);

        // cover image
        String coverHref = null;
        for (String[] it : manifest.values()) {
            if (it[2] != null && it[2].contains("cover-image")) coverHref = it[0];
        }
        if (coverHref == null && coverMeta[0] != null) {
            String[] it = manifest.get(coverMeta[0]);
            if (it != null && it[1] != null && it[1].startsWith("image/")) coverHref = it[0];
        }
        Map<String, String> imageIds = new HashMap<>();
        String coverPath = null;
        if (coverHref != null) {
            coverPath = HtmlReader.normalize(opfDir + decode(coverHref));
            byte[] cd = zip.get(coverPath);
            if (cd != null) {
                book.cover = book.addImage(null, cd);
                imageIds.put(coverPath, book.cover);
            }
        }

        BookBuilder bb = new BookBuilder(book);
        boolean headings = false;
        boolean first = true;
        for (String idref : spine) {
            String[] it = manifest.get(idref);
            if (it == null || it[0] == null) continue;
            String mt = it[1] == null ? "" : it[1];
            if (!mt.contains("html") && !mt.contains("xml")) continue;
            if (it[2] != null && it[2].contains("nav")) continue;
            String path = HtmlReader.normalize(opfDir + decode(it[0]));
            byte[] d = zip.get(path);
            if (d == null) continue;
            String html = HtmlReader.decode(d, null, prefLang, null);
            int before = book.blocks.size();
            if (!first) bb.pageBreak();
            String base = path.contains("/") ? path.substring(0, path.lastIndexOf('/') + 1) : "";
            HtmlReader hr = new HtmlReader(bb, zip, base, null, imageIds);
            hr.docKey = path;
            hr.multiFile = true;
            bb.anchor(path, true);
            hr.parse(html);
            bb.endPara();
            if (hr.sawHeading) headings = true;
            if (book.title == null && hr.docTitle != null) book.title = hr.docTitle;
            // drop a cover page that only shows the cover image (we write our own)
            if (first && book.cover != null) {
                boolean onlyCover = true;
                for (int k = before; k < book.blocks.size(); k++) {
                    Block b = book.blocks.get(k);
                    if (b.kind == Kind.PAGE) continue;
                    if (!(b.kind == Kind.IMAGE && book.cover.equals(b.image))) onlyCover = false;
                }
                if (onlyCover) {
                    while (book.blocks.size() > before) book.blocks.remove(book.blocks.size() - 1);
                }
            }
            if (book.blocks.size() > before) first = false;
        }
        bb.finish();
        book.hasRealHeadings = headings;
        addToc(zip, book, manifest, opfDir, tocId[0]);
        return book;
    }

    // ------------------------------------------------------------------ table of contents

    /** One entry of the book's own table of contents (EPUB 3 nav or EPUB 2 NCX). */
    static final class TocEntry {
        final int depth;
        final String label, key;

        TocEntry(int depth, String label, String key) {
            this.depth = depth;
            this.label = label;
            this.key = key;
        }
    }

    /**
     * Most books have their table of contents only in the reader's menu (nav / NCX), not on a page.
     * Then a linked contents list is put at the start of the note; when the text already has a
     * contents page with working links, nothing is added.
     */
    static void addToc(Zip zip, Book book, Map<String, String[]> manifest, String opfDir, String ncxId) {
        List<TocEntry> toc = null;
        try {
            for (String[] it : manifest.values()) {
                if (it[2] != null && it[2].contains("nav") && it[0] != null) {
                    String path = HtmlReader.normalize(opfDir + decode(it[0]));
                    byte[] d = zip.get(path);
                    if (d != null) toc = readNav(HtmlReader.decode(d, null, null, null), dirOf(path));
                    break;
                }
            }
            if (toc == null || toc.size() < 2) {
                String[] ncx = ncxId == null ? null : manifest.get(ncxId);
                if (ncx == null) {
                    for (String[] it : manifest.values())
                        if ("application/x-dtbncx+xml".equals(it[1])) ncx = it;
                }
                if (ncx != null && ncx[0] != null) {
                    String path = HtmlReader.normalize(opfDir + decode(ncx[0]));
                    byte[] d = zip.get(path);
                    if (d != null) toc = readNcx(d, dirOf(path));
                }
            }
        } catch (IOException | RuntimeException e) {
            return;
        }
        if (toc == null) return;
        // only entries that lead somewhere in the text
        java.util.Set<String> known = new java.util.HashSet<>();
        book.forEachBlock(b -> {
            if (b.anchors != null) known.addAll(b.anchors);
        });
        List<TocEntry> usable = new ArrayList<>();
        for (TocEntry e : toc) if (!e.label.isEmpty() && (known.contains(e.key) || known.contains(fileOf(e.key)))) usable.add(e);
        if (usable.size() < 2) return;
        // does the text already have a linked contents page?
        java.util.Set<String> linked = new java.util.HashSet<>();
        book.forEachBlock(b -> {
            for (Book.Run r : b.runs) if (r.isInternalLink()) linked.add(r.href.substring(1));
        });
        int hit = 0;
        for (TocEntry e : usable) if (linked.contains(e.key)) hit++;
        if (hit >= Math.min(3, usable.size()) || hit * 2 >= usable.size()) return;

        int minDepth = Integer.MAX_VALUE;
        for (TocEntry e : usable) minDepth = Math.min(minDepth, e.depth);
        int level = 6;
        for (Block b : book.blocks) if (b.kind == Kind.HEADING) level = Math.min(level, b.level);
        if (level == 6) level = 1;
        List<Block> out = new ArrayList<>();
        Block h = new Block(Kind.HEADING);
        h.level = level;
        h.runs.add(new Book.Run("Contents", 0));
        out.add(h);
        book.tocHeading = h;
        for (TocEntry e : usable) {
            Block li = new Block(Kind.PARA);
            li.style = Book.ST_LIST;
            li.depth = Math.min(8, e.depth - minDepth);
            li.runs.add(new Book.Run(e.label, 0, "#" + e.key));
            out.add(li);
        }
        out.add(new Block(Kind.PAGE));
        for (Block b : out) b.generated = true;
        book.blocks.addAll(0, out);
    }

    private static String dirOf(String path) {
        return path.contains("/") ? path.substring(0, path.lastIndexOf('/') + 1) : "";
    }

    private static String fileOf(String key) {
        int h = key.indexOf('#');
        return h < 0 ? key : key.substring(0, h);
    }

    /** Anchor key of a link inside the nav / NCX file. */
    private static String key(String dir, String href) {
        if (href == null) return null;
        href = href.trim();
        if (href.isEmpty() || href.contains("://")) return null;
        int hash = href.indexOf('#');
        String file = hash < 0 ? href : href.substring(0, hash);
        String path = HtmlReader.normalize(dir + decode(file));
        return hash < 0 || hash == href.length() - 1 ? path : path + "#" + decode(href.substring(hash + 1));
    }

    private static final java.util.regex.Pattern TAG = java.util.regex.Pattern.compile("<(/?)([A-Za-z][A-Za-z0-9:]*)([^>]*)>");
    private static final java.util.regex.Pattern HREF = java.util.regex.Pattern.compile("\\bhref\\s*=\\s*(\"[^\"]*\"|'[^']*')");

    /** The "toc" nav of an EPUB 3 navigation document: nested ol / li / a. */
    static List<TocEntry> readNav(String html, String dir) {
        List<TocEntry> out = new ArrayList<>();
        java.util.regex.Matcher m = TAG.matcher(html);
        int navDepth = 0, ol = 0;
        boolean inToc = false, done = false;
        String href = null;
        StringBuilder label = null;
        int last = 0;
        while (m.find() && !done) {
            if (label != null) label.append(html, last, m.start());
            last = m.end();
            boolean close = !m.group(1).isEmpty();
            String name = m.group(2).toLowerCase(java.util.Locale.ROOT);
            String attrs = m.group(3);
            if (name.equals("nav")) {
                if (!close) {
                    if (inToc) navDepth++;
                    else if (attrs.contains("toc") || !attrs.contains("epub:type")) {
                        inToc = true;
                        navDepth = 1;
                    }
                } else if (inToc && --navDepth == 0) {
                    if (!out.isEmpty()) done = true;
                    inToc = false;
                }
                continue;
            }
            if (!inToc) continue;
            if (name.equals("ol") || name.equals("ul")) {
                ol += close ? -1 : 1;
            } else if (name.equals("a")) {
                if (!close) {
                    java.util.regex.Matcher hm = HREF.matcher(attrs);
                    href = hm.find() ? Text.unescape(hm.group(1).substring(1, hm.group(1).length() - 1)) : null;
                    label = new StringBuilder();
                } else if (label != null) {
                    String t = Text.unescape(label.toString().replaceAll("<[^>]*>", "")).replaceAll("\\s+", " ").trim();
                    String k = key(dir, href);
                    if (k != null && !t.isEmpty()) out.add(new TocEntry(Math.max(1, ol), t, k));
                    label = null;
                    href = null;
                }
            }
        }
        return out;
    }

    /** EPUB 2 NCX: nested navPoints with a label and a content src. */
    static List<TocEntry> readNcx(byte[] data, String dir) throws IOException {
        List<TocEntry> out = new ArrayList<>();
        Xml.parse(data, new DefaultHandler() {
            int depth;
            boolean inMap, inText;
            final StringBuilder sb = new StringBuilder();
            final List<String[]> open = new ArrayList<>(); // {label, src}

            @Override
            public void startElement(String uri, String localName, String qName, Attributes a) {
                String n = Xml.local(localName, qName);
                switch (n) {
                    case "navMap":
                        inMap = true;
                        break;
                    case "navPoint":
                        if (!inMap) break;
                        flush();
                        depth++;
                        open.add(new String[]{null, null});
                        break;
                    case "text":
                        if (!open.isEmpty() && open.get(open.size() - 1)[0] == null) {
                            inText = true;
                            sb.setLength(0);
                        }
                        break;
                    case "content":
                        if (!open.isEmpty() && open.get(open.size() - 1)[1] == null) open.get(open.size() - 1)[1] = Xml.attr(a, "src");
                        break;
                    default:
                }
            }

            @Override
            public void characters(char[] ch, int start, int length) {
                if (inText) sb.append(ch, start, length);
            }

            @Override
            public void endElement(String uri, String localName, String qName) {
                String n = Xml.local(localName, qName);
                if (n.equals("text") && inText) {
                    inText = false;
                    open.get(open.size() - 1)[0] = sb.toString().replaceAll("\\s+", " ").trim();
                } else if (n.equals("navPoint") && inMap && !open.isEmpty()) {
                    flush();
                    open.remove(open.size() - 1);
                    depth--;
                } else if (n.equals("navMap")) {
                    inMap = false;
                }
            }

            /** Emits the innermost open navPoint once its label and target are known (parents come first). */
            private void flush() {
                if (open.isEmpty()) return;
                String[] p = open.get(open.size() - 1);
                if (p[0] == null || p[1] == null || p[0].equals("\u0000")) return;
                String k = key(dir, p[1]);
                if (k != null && !p[0].isEmpty()) out.add(new TocEntry(depth, p[0], k));
                p[0] = "\u0000";
            }
        });
        return out;
    }

    private static String decode(String href) {
        try {
            return java.net.URLDecoder.decode(href.replace("+", "%2B"), "UTF-8");
        } catch (Exception e) {
            return href;
        }
    }
}
