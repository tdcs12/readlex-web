package io.github.meszarosatilla.readlex.core;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Detects the input format, expands archives and runs the right reader. */
public final class Converter {

    private Converter() {
    }

    public enum Format { TXT, MD, HTML, DOCX, DOC, RTF, ODT, MOBI, FB2, EPUB, PDF, ZIP, RAR, SEVENZ, UNKNOWN }

    /** A PDF's text as simple HTML (headings and paragraphs), and its first page as a cover. */
    public static final class PdfText {
        public final String html;
        public final byte[] cover;

        public PdfText(String html, byte[] cover) {
            this.html = html;
            this.cover = cover;
        }
    }

    /** Reads the text of a PDF; set by the app (needs a PDF library), null where PDF is not supported. */
    public interface PdfSource {
        /** Null when the PDF has no text (scanned pages). */
        PdfText read(File f, String name) throws IOException;
    }

    public static volatile PdfSource pdf;

    /** Error categories shown to the user. */
    public enum Problem { DRM, PASSWORD, UNSUPPORTED, EMPTY, TOO_LARGE, DAMAGED }

    public static final class ConvertException extends IOException {
        public final Problem problem;

        public ConvertException(Problem p, String msg) {
            super(msg);
            problem = p;
        }
    }

    public static final class Options {
        /** Charset name or "auto". */
        public String charset = "auto";
        /** Two-letter UI/device language: tie-breaker for detection and fallback book language. */
        public String prefLang = "en";
        /** Book language code or "auto". */
        public String bookLang = "auto";
        public boolean detectChapters = true;
        public boolean fixHungarian = true;
    }

    /** Expands RAR / 7z archives (implemented on Android with libarchive). */
    public interface ArchiveExtractor {
        void extract(File archive, File destDir) throws IOException;
    }

    /** One converted (or failed) book from an input file. */
    public static final class Item {
        public final String name;
        public final Book book;
        public final Problem problem;
        public final String error;

        Item(String name, Book book, Problem problem, String error) {
            this.name = name;
            this.book = book;
            this.problem = problem;
            this.error = error;
        }
    }

    static final long MAX_INPUT = 150L * 1024 * 1024;

    // ------------------------------------------------------------------ detection

    public static Format detect(File f, String name) throws IOException {
        byte[] head = new byte[2048];
        int n;
        try (InputStream in = new FileInputStream(f)) {
            n = in.read(head);
        }
        if (n <= 0) return Format.UNKNOWN;
        byte[] h = n < head.length ? java.util.Arrays.copyOf(head, n) : head;
        String ext = ext(name);
        if (n >= 4 && h[0] == 'P' && h[1] == 'K' && h[2] == 3 && h[3] == 4) {
            try (Zip z = new Zip(f)) {
                byte[] mt = z.get("mimetype");
                String m = mt == null ? "" : new String(mt, StandardCharsets.US_ASCII).trim();
                if (m.equals("application/epub+zip") || z.has("META-INF/container.xml")) return Format.EPUB;
                if (z.has("word/document.xml") || z.has("[Content_Types].xml") && ext.startsWith("doc")) return Format.DOCX;
                if (m.startsWith("application/vnd.oasis.opendocument.text") || (z.has("content.xml") && ext.equals("odt")))
                    return Format.ODT;
            } catch (IOException e) {
                return Format.ZIP;
            }
            return Format.ZIP;
        }
        if (n >= 6 && h[0] == 'R' && h[1] == 'a' && h[2] == 'r' && h[3] == '!' && h[4] == 0x1A && h[5] == 0x07)
            return Format.RAR;
        if (n >= 6 && h[0] == '7' && h[1] == 'z' && (h[2] & 0xFF) == 0xBC && (h[3] & 0xFF) == 0xAF) return Format.SEVENZ;
        if (Cfb.isCfb(h.length >= 512 ? h : pad(h))) return Format.DOC;
        if (new String(h, 0, Math.min(n, 1024), StandardCharsets.ISO_8859_1).contains("%PDF-")) return Format.PDF;
        String s = new String(h, StandardCharsets.ISO_8859_1);
        String st = s.trim();
        if (st.startsWith("{\\rtf")) return Format.RTF;
        if (n >= 68 && (s.startsWith("BOOKMOBI", 60) || s.startsWith("TEXtREAd", 60))) return Format.MOBI;
        if (s.contains("<FictionBook")) return Format.FB2;
        String low = s.toLowerCase(Locale.ROOT);
        switch (ext) {
            case "htm": case "html": case "xhtml": case "xht": case "shtml": case "mht": return Format.HTML;
            case "md": case "markdown": case "mdown": case "mkd": return looksLikeText(h) ? Format.MD : Format.UNKNOWN;
            case "txt": case "text": case "asc": case "nfo": return Format.TXT;
            case "rtf": return Format.RTF;
            case "fb2": return Format.FB2;
            default:
        }
        if (low.contains("<html") || low.contains("<!doctype html") || low.contains("<body")) return Format.HTML;
        if (looksLikeText(h)) return Format.TXT;
        return Format.UNKNOWN;
    }

    private static byte[] pad(byte[] h) {
        return java.util.Arrays.copyOf(h, 512);
    }

    static boolean looksLikeText(byte[] h) {
        int bad = 0;
        for (byte b : h) {
            int c = b & 0xFF;
            if (c == 0) return Text.detect(h, null).startsWith("UTF-16");
            if (c < 0x09 || (c > 0x0D && c < 0x20 && c != 0x1A)) bad++;
        }
        return bad * 50 < h.length;
    }

    static String ext(String name) {
        if (name == null) return "";
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    // ------------------------------------------------------------------ conversion

    /** Converts a file (or every supported file inside an archive). */
    public static List<Item> convert(File file, String name, Options o, ArchiveExtractor ax, File tmp) {
        List<Item> out = new ArrayList<>();
        try {
            convertInto(out, file, name, o, ax, tmp, 0);
        } catch (ConvertException e) {
            out.add(new Item(name, null, e.problem, e.getMessage()));
        } catch (IOException | RuntimeException e) {
            out.add(new Item(name, null, Problem.DAMAGED, String.valueOf(e.getMessage())));
        } catch (OutOfMemoryError e) {
            out.add(new Item(name, null, Problem.TOO_LARGE, "memory"));
        }
        return out;
    }

    private static void convertInto(List<Item> out, File file, String name, Options o, ArchiveExtractor ax, File tmp,
                                    int depth) throws IOException {
        if (file.length() > MAX_INPUT) throw new ConvertException(Problem.TOO_LARGE, name);
        Format f = detect(file, name);
        switch (f) {
            case ZIP:
            case RAR:
            case SEVENZ: {
                if (depth > 2) return;
                File dir = new File(tmp, "x" + System.nanoTime());
                if (!dir.mkdirs()) throw new IOException("tmp");
                try {
                    if (f == Format.ZIP) unzip(file, dir);
                    else {
                        if (ax == null) throw new ConvertException(Problem.UNSUPPORTED, name);
                        ax.extract(file, dir);
                    }
                    int before = out.size();
                    convertDir(out, dir, name, o, ax, tmp, depth);
                    if (out.size() == before) throw new ConvertException(Problem.EMPTY, name);
                } finally {
                    deleteTree(dir);
                }
                return;
            }
            default:
        }
        try {
            Book b = readSingle(file, name, f, o, null, null);
            out.add(new Item(name, b, null, null));
        } catch (ConvertException e) {
            out.add(new Item(name, null, e.problem, e.getMessage()));
        } catch (IOException | RuntimeException e) {
            out.add(new Item(name, null, Problem.DAMAGED, String.valueOf(e.getMessage())));
        }
    }

    /** Reads one non-archive file. */
    static Book readSingle(File file, String name, Format f, Options o, HtmlReader.Resources res, String resPath)
            throws IOException {
        Book b = new Book();
        b.sourceName = name;
        b.format = f.name();
        switch (f) {
            case TXT: {
                Text.Decoded d = Text.decode(io.github.meszarosatilla.readlex.web.Jdk.readAllBytes(file), o.charset, o.prefLang);
                b.encoding = d.charset;
                TxtReader.read(d.text, b, o.detectChapters);
                break;
            }
            case MD: {
                // already Markdown: kept as it is, read only for the title, language and outline
                Text.Decoded d = Text.decode(io.github.meszarosatilla.readlex.web.Jdk.readAllBytes(file), o.charset, o.prefLang);
                b.encoding = d.charset;
                b.rawMarkdown = d.text.replace("\r\n", "\n");
                // shown with its real formatting: Markdown → HTML → blocks
                HtmlReader.read(Markdown.toHtml(b.rawMarkdown).getBytes(java.nio.charset.StandardCharsets.UTF_8), b, "UTF-8",
                        o.prefLang, res, resPath);
                java.util.regex.Matcher fm = MD_TITLE.matcher(b.rawMarkdown);
                if (fm.find()) {
                    String t = fm.group(1) != null ? fm.group(1) : fm.group(2);
                    b.title = t.trim().replaceAll("^[\"']|[\"']$", "").replaceAll("[#*_`]", "").trim();
                }
                break;
            }
            case HTML:
                HtmlReader.read(io.github.meszarosatilla.readlex.web.Jdk.readAllBytes(file), b, o.charset, o.prefLang, res, resPath);
                break;
            case DOCX:
                try (Zip z = new Zip(file)) {
                    DocxReader.read(z, b);
                }
                break;
            case ODT:
                try (Zip z = new Zip(file)) {
                    OdtReader.read(z, b);
                }
                break;
            case EPUB:
                try (Zip z = new Zip(file)) {
                    EpubReader.read(z, b, o.prefLang);
                } catch (EpubReader.DrmException e) {
                    throw new ConvertException(Problem.DRM, name);
                }
                break;
            case DOC:
                try {
                    DocReader.read(io.github.meszarosatilla.readlex.web.Jdk.readAllBytes(file), b, o.prefLang);
                } catch (DocReader.EncryptedException e) {
                    throw new ConvertException(Problem.PASSWORD, name);
                }
                break;
            case RTF:
                RtfReader.read(io.github.meszarosatilla.readlex.web.Jdk.readAllBytes(file), b, o.prefLang);
                break;
            case MOBI:
                try {
                    MobiReader.read(io.github.meszarosatilla.readlex.web.Jdk.readAllBytes(file), b, o.prefLang);
                } catch (MobiReader.DrmException e) {
                    throw new ConvertException(Problem.DRM, name);
                }
                String me = ext(name);
                if (me.equals("prc") || me.equals("pdb")) b.format = "PRC";
                else if (me.startsWith("azw")) b.format = "AZW3";
                break;
            case FB2:
                Fb2Reader.read(io.github.meszarosatilla.readlex.web.Jdk.readAllBytes(file), b);
                break;
            case PDF: {
                PdfSource src = pdf;
                if (src == null) throw new ConvertException(Problem.UNSUPPORTED, name);
                PdfText t = src.read(file, name);
                if (t == null) throw new ConvertException(Problem.EMPTY, name);
                HtmlReader.read(t.html.getBytes(StandardCharsets.UTF_8), b, "UTF-8", o.prefLang, res, resPath);
                if (t.cover != null) {
                    b.images.put("pdf-cover.jpg", new Book.Res("image/jpeg", t.cover));
                    b.cover = "pdf-cover.jpg";
                }
                break;
            }
            default:
                throw new ConvertException(Problem.UNSUPPORTED, name);
        }
        finish(b, o);
        return b;
    }

    /** Language detection, Hungarian fixes, heading inference, title fallback. */
    public static void finish(Book b, Options o) throws ConvertException {
        if (b.blocks.isEmpty() || (b.textLength() == 0 && b.images.isEmpty()))
            throw new ConvertException(Problem.EMPTY, b.sourceName);
        if (b.title != null && Meta.isJunkTitle(b.title)) b.title = null;
        if (b.author != null && Meta.isJunkAuthor(b.author)) b.author = null;
        Meta.fromFileName(b);
        if (o.bookLang != null && !o.bookLang.isEmpty() && !"auto".equals(o.bookLang)) {
            b.language = o.bookLang;
        } else {
            String declared = normLang(b.language);
            String detected = Lang.detect(Lang.sample(b), null);
            if (detected != null) b.language = detected;
            else b.language = declared != null ? declared : o.prefLang;
        }
        if (o.fixHungarian && b.language != null && b.language.startsWith("hu")) Lang.fixHungarian(b);
        if (b.notesHeading != null && !b.notesHeading.runs.isEmpty())
            b.notesHeading.runs.get(0).text = DocxReader.notesLabel(b.language);
        if (b.tocHeading != null && !b.tocHeading.runs.isEmpty())
            b.tocHeading.runs.get(0).text = contentsLabel(b.language);
        if (o.detectChapters && !"TXT".equals(b.format)) Headings.infer(b, false);
        if (b.title == null || b.title.trim().isEmpty()) b.title = "Untitled";
        b.title = b.title.trim();
    }

    /** "Contents" in the language of the book. */
    static String contentsLabel(String lang) {
        String l = lang == null ? "" : lang.toLowerCase(Locale.ROOT);
        if (l.startsWith("hu")) return "Tartalom";
        if (l.startsWith("de")) return "Inhalt";
        if (l.startsWith("fr")) return "Table des matières";
        if (l.startsWith("es")) return "Índice";
        if (l.startsWith("pt")) return "Índice";
        if (l.startsWith("it")) return "Indice";
        if (l.startsWith("nl")) return "Inhoud";
        if (l.startsWith("pl")) return "Spis treści";
        if (l.startsWith("cs")) return "Obsah";
        if (l.startsWith("sk")) return "Obsah";
        if (l.startsWith("ro")) return "Cuprins";
        return "Contents";
    }

    /** Title of a Markdown file: "title:" in its front matter or its first level-1 heading. */
    private static final Pattern MD_TITLE = Pattern.compile("(?m)\\A---\\n(?:.*\\n)*?title:\\s*(.+)$|^#\\s+(.+)$");

    static String normLang(String l) {
        if (l == null) return null;
        l = l.trim().replace('_', '-');
        if (l.isEmpty() || l.equalsIgnoreCase("und") || l.equalsIgnoreCase("zxx")) return null;
        return l;
    }

    // ------------------------------------------------------------------ archives

    private static final Pattern INDEX_NAME = Pattern.compile(
            "(?i)^(index|toc|tartalom|tartalomjegyzek|contents|content|default|main|inhalt|cover|00+|0)\\.x?html?$");

    private static void convertDir(List<Item> out, File dir, String archiveName, Options o, ArchiveExtractor ax,
                                   File tmp, int depth) throws IOException {
        List<String> files = new ArrayList<>();
        listFiles(dir, "", files);
        Collections.sort(files, NATURAL);
        DirResources res = new DirResources(dir);
        Map<String, List<String>> htmlByDir = new LinkedHashMap<>();
        List<String[]> singles = new ArrayList<>(); // {path, format}
        for (String p : files) {
            String lower = p.toLowerCase(Locale.ROOT);
            if (lower.contains("__macosx/") || lower.endsWith(".ds_store") || lower.endsWith("thumbs.db")) continue;
            String ext = ext(p);
            if (isSkippedExt(ext)) continue;
            File f = new File(dir, p);
            Format fmt = detect(f, p);
            if (fmt == Format.UNKNOWN) continue;
            if (fmt == Format.TXT && !(ext.equals("txt") || ext.equals("text") || ext.isEmpty()))
                continue; // e.g. .css, .xml, .opf
            if (fmt == Format.HTML) {
                String d = p.contains("/") ? p.substring(0, p.lastIndexOf('/') + 1) : "";
                htmlByDir.computeIfAbsent(d, k -> new ArrayList<>()).add(p);
            } else singles.add(new String[]{p, fmt.name()});
        }
        for (String[] s : singles) {
            File f = new File(dir, s[0]);
            String display = s[0].contains("/") ? s[0].substring(s[0].lastIndexOf('/') + 1) : s[0];
            Format fmt = Format.valueOf(s[1]);
            if (fmt == Format.ZIP || fmt == Format.RAR || fmt == Format.SEVENZ) {
                convertInto(out, f, display, o, ax, tmp, depth + 1);
                continue;
            }
            try {
                Book b = readSingle(f, display, fmt, o, res, s[0]);
                out.add(new Item(display, b, null, null));
            } catch (ConvertException e) {
                out.add(new Item(display, null, e.problem, e.getMessage()));
            } catch (IOException | RuntimeException e) {
                out.add(new Item(display, null, Problem.DAMAGED, String.valueOf(e.getMessage())));
            }
        }
        for (Map.Entry<String, List<String>> e : htmlByDir.entrySet()) {
            List<String> group = e.getValue();
            if (group.size() == 1) {
                String p = group.get(0);
                String display = p.contains("/") ? p.substring(p.lastIndexOf('/') + 1) : p;
                if (singles.isEmpty() && htmlByDir.size() == 1) display = archiveName;
                try {
                    Book b = readSingle(new File(dir, p), display, Format.HTML, o, res, p);
                    out.add(new Item(display, b, null, null));
                } catch (IOException | RuntimeException ex) {
                    out.add(new Item(display, null, ex instanceof ConvertException
                            ? ((ConvertException) ex).problem : Problem.DAMAGED, String.valueOf(ex.getMessage())));
                }
                continue;
            }
            String display = singles.isEmpty() && htmlByDir.size() == 1 ? archiveName
                    : (e.getKey().isEmpty() ? archiveName : e.getKey().replaceAll("/$", ""));
            try {
                out.add(new Item(display, combineHtml(dir, group, display, o, res), null, null));
            } catch (IOException | RuntimeException ex) {
                out.add(new Item(display, null, ex instanceof ConvertException
                        ? ((ConvertException) ex).problem : Problem.DAMAGED, String.valueOf(ex.getMessage())));
            }
        }
    }

    private static final Pattern HREF = Pattern.compile("(?i)<a\\s[^>]*href\\s*=\\s*[\"']?([^\"'#> ]+)");

    /** Several HTML files of one book (e.g. one per chapter) become one document. */
    static Book combineHtml(File dir, List<String> group, String name, Options o, DirResources res) throws IOException {
        Set<String> members = new LinkedHashSet<>(group);
        String index = null;
        for (String p : group) {
            String fn = p.contains("/") ? p.substring(p.lastIndexOf('/') + 1) : p;
            if (INDEX_NAME.matcher(fn).matches()) {
                index = p;
                break;
            }
        }
        // the file linking to most other members is the index too
        Map<String, List<String>> links = new HashMap<>();
        int best = 0;
        for (String p : group) {
            String html = new String(io.github.meszarosatilla.readlex.web.Jdk.readAllBytes(new File(dir, p)), StandardCharsets.ISO_8859_1);
            String base = p.contains("/") ? p.substring(0, p.lastIndexOf('/') + 1) : "";
            List<String> l = new ArrayList<>();
            Matcher m = HREF.matcher(html);
            while (m.find()) {
                String target = HtmlReader.normalize(base + m.group(1));
                if (members.contains(target) && !target.equals(p) && !l.contains(target)) l.add(target);
            }
            links.put(p, l);
            if (index == null && l.size() > best && l.size() >= 2) {
                best = l.size();
                index = p;
            }
        }
        List<String> order = new ArrayList<>();
        if (index != null && links.get(index) != null) order.addAll(links.get(index));
        for (String p : group) if (!order.contains(p) && !p.equals(index)) order.add(p);
        // include the index page itself only if it has real text
        if (index != null) {
            byte[] d = io.github.meszarosatilla.readlex.web.Jdk.readAllBytes(new File(dir, index));
            String text = new String(d, StandardCharsets.ISO_8859_1).replaceAll("(?s)<[^>]*>", " ").replaceAll("\\s+", " ");
            if (text.length() > 3000 || links.get(index).isEmpty()) order.add(0, index);
        }
        Book b = new Book();
        b.sourceName = name;
        b.format = "HTML";
        BookBuilder bb = new BookBuilder(b);
        Map<String, String> imageIds = new HashMap<>();
        boolean headings = false;
        String firstTitle = null;
        for (String p : order) {
            byte[] d = io.github.meszarosatilla.readlex.web.Jdk.readAllBytes(new File(dir, p));
            String html = HtmlReader.decode(d, o.charset, o.prefLang, b);
            bb.pageBreak();
            String base = p.contains("/") ? p.substring(0, p.lastIndexOf('/') + 1) : "";
            HtmlReader hr = new HtmlReader(bb, res, base, null, imageIds);
            hr.docKey = p;
            hr.multiFile = true;
            bb.anchor(p, true);
            hr.parse(html);
            bb.endPara();
            if (hr.sawHeading) headings = true;
            if (firstTitle == null && hr.docTitle != null && !hr.docTitle.trim().isEmpty()) firstTitle = hr.docTitle;
            if (b.author == null && hr.metaAuthor != null) b.author = hr.metaAuthor;
        }
        bb.finish();
        b.hasRealHeadings = headings;
        if (firstTitle != null && !Meta.isJunkTitle(firstTitle)) b.title = firstTitle.trim();
        finish(b, o);
        return b;
    }

    private static boolean isSkippedExt(String ext) {
        switch (ext) {
            case "css": case "js": case "jpg": case "jpeg": case "png": case "gif": case "bmp": case "svg":
            case "webp": case "ttf": case "otf": case "woff": case "woff2": case "ico": case "xml": case "opf":
            case "ncx": case "json": case "pdf": case "exe": case "dll": case "mp3": case "mp4": case "url":
            case "lnk": case "db": case "sfv": case "md5": case "jar":
                return true;
            default:
                return false;
        }
    }

    static final Comparator<String> NATURAL = (a, b) -> {
        int i = 0, j = 0;
        String x = a.toLowerCase(Locale.ROOT), y = b.toLowerCase(Locale.ROOT);
        while (i < x.length() && j < y.length()) {
            char c = x.charAt(i), d = y.charAt(j);
            if (Character.isDigit(c) && Character.isDigit(d)) {
                int si = i, sj = j;
                while (i < x.length() && Character.isDigit(x.charAt(i))) i++;
                while (j < y.length() && Character.isDigit(y.charAt(j))) j++;
                String n1 = x.substring(si, i).replaceFirst("^0+(?=.)", ""), n2 = y.substring(sj, j).replaceFirst("^0+(?=.)", "");
                if (n1.length() != n2.length()) return n1.length() - n2.length();
                int c2 = n1.compareTo(n2);
                if (c2 != 0) return c2;
            } else {
                if (c != d) return c - d;
                i++;
                j++;
            }
        }
        return (x.length() - i) - (y.length() - j);
    };

    private static void listFiles(File dir, String prefix, List<String> out) {
        File[] fs = dir.listFiles();
        if (fs == null) return;
        for (File f : fs) {
            if (f.isDirectory()) listFiles(f, prefix + f.getName() + "/", out);
            else if (f.isFile()) out.add(prefix + f.getName());
        }
    }

    static void unzip(File zipFile, File dir) throws IOException {
        long total = 0;
        try (Zip z = new Zip(zipFile)) {
            for (String n : z.names()) {
                String safe = HtmlReader.normalize(n);
                if (safe.isEmpty()) continue;
                File f = new File(dir, safe);
                if (!f.getCanonicalPath().startsWith(dir.getCanonicalPath() + File.separator)) continue;
                File parent = f.getParentFile();
                if (parent != null && !parent.exists() && !parent.mkdirs()) continue;
                try (InputStream in = z.open(n); OutputStream os = new FileOutputStream(f)) {
                    byte[] buf = new byte[65536];
                    int r;
                    while ((r = in.read(buf)) > 0) {
                        total += r;
                        if (total > 4 * MAX_INPUT) throw new ConvertException(Problem.TOO_LARGE, "zip");
                        os.write(buf, 0, r);
                    }
                }
            }
        }
    }

    public static void deleteTree(File f) {
        if (f == null || !f.exists()) return;
        File[] fs = f.listFiles();
        if (fs != null) for (File c : fs) deleteTree(c);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    /** Resources from an extracted directory. */
    static final class DirResources implements HtmlReader.Resources {
        private final File dir;

        DirResources(File dir) {
            this.dir = dir;
        }

        @Override
        public byte[] get(String path) {
            File f = new File(dir, path);
            try {
                if (!f.getCanonicalPath().startsWith(dir.getCanonicalPath())) return null;
                if (!f.isFile()) {
                    // case-insensitive fallback (Windows-made archives)
                    File parent = f.getParentFile();
                    File[] fs = parent == null ? null : parent.listFiles();
                    if (fs == null) return null;
                    for (File c : fs) if (c.getName().equalsIgnoreCase(f.getName())) {
                        f = c;
                        break;
                    }
                    if (!f.isFile()) return null;
                }
                if (f.length() > 30L * 1024 * 1024) return null;
                return io.github.meszarosatilla.readlex.web.Jdk.readAllBytes(f);
            } catch (IOException e) {
                return null;
            }
        }
    }

}
