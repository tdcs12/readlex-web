package io.github.meszarosatilla.readlex.core;

import io.github.meszarosatilla.readlex.core.Book.Kind;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lenient HTML/XHTML reader (tag soup tolerant). Used for HTML files and for the HTML
 * inside MOBI and EPUB books.
 */
public final class HtmlReader {

    /** Loads a resource (image, stylesheet) by normalized path; null if missing. */
    public interface Resources {
        byte[] get(String path);
    }

    /** Resolves an &lt;img&gt; element to an image id in the book (MOBI uses recindex). */
    public interface ImageHook {
        String image(String src, Map<String, String> attrs);
    }

    private static final Set<String> BLOCK = set("p", "div", "h1", "h2", "h3", "h4", "h5", "h6", "li", "ul", "ol",
            "blockquote", "pre", "table", "tr", "td", "th", "thead", "tbody", "tfoot", "caption", "dl", "dt", "dd",
            "section", "article", "header", "footer", "aside", "main", "figure", "figcaption", "center", "address",
            "body", "html", "listing", "xmp", "hgroup", "details", "summary", "fieldset", "legend", "form", "dir",
            "menu", "noscript");
    private static final Set<String> SKIP = set("head", "script", "style", "svg", "math", "object", "iframe",
            "select", "template", "audio", "video", "map", "button", "textarea", "frameset", "applet", "canvas");
    private static final Set<String> RAW = set("script", "style", "title", "textarea", "xmp");
    private static final Set<String> VOID = set("br", "hr", "img", "image", "meta", "link", "base", "input", "wbr",
            "col", "area", "param", "source", "track", "embed", "basefont", "keygen", "mbp:pagebreak");

    private static Set<String> set(String... s) {
        return new HashSet<>(java.util.Arrays.asList(s));
    }

    private static final class El {
        final String name;
        int fmt;
        int align = -1;
        int style = -1;
        int heading;
        boolean block;
        int counter;
        /** Numbering of an <ol>: 1, a, A, i, I. */
        String type;
        String href;

        El(String name) {
            this.name = name;
        }
    }

    private final BookBuilder bb;
    private final Resources res;
    private final String base;
    private final ImageHook hook;
    private final Map<String, String> imageIds;
    private final Css css = new Css();
    private final List<El> stack = new ArrayList<>();
    private int skipDepth;
    private String skipName;

    public String docTitle;
    public String metaAuthor;
    public String metaLang;
    public boolean sawHeading;

    /**
     * Key of this document for anchors: "" for a standalone page, the file's path inside the book for
     * EPUB chapters and merged HTML files (so that links between files can be resolved).
     */
    public String docKey = "";
    /** True when the document is one of several files of a book: relative links point to the others. */
    public boolean multiFile;

    private static final Pattern SCHEME = Pattern.compile("[A-Za-z][A-Za-z0-9+.-]*:");

    static String decodeHref(String s) {
        if (s.indexOf('%') < 0) return s;
        try {
            return java.net.URLDecoder.decode(s.replace("+", "%2B"), "UTF-8");
        } catch (Exception e) {
            return s;
        }
    }

    /** Web address of the page: relative links are resolved against it (articles). */
    public String pageUrl;
    /** Article mode: page chrome (navigation, header, footer, sidebars, forms) is skipped. */
    public boolean articleMode;

    private static final Set<String> CHROME = set("nav", "header", "footer", "aside", "form", "dialog", "menu");
    private static final Pattern UNLIKELY = Pattern.compile(
            "(?i)-ad-|\\bads?\\b|banner|breadcrumb|combx|comment|community|cookie|consent|disqus|extra|footer|gdpr|header|"
                    + "legends|menu|newsletter|related|remark|replies|rss|share|sharing|shoutbox|sidebar|skyscraper|social|"
                    + "sponsor|subscribe|supplemental|paywall|popup|promo|pagination|pager|signup|recommend|outbrain|taboola");
    private static final Pattern MAYBE = Pattern.compile("(?i)and|article|body|column|content|main|story|post|entry|text");

    /**
     * @param base     directory of the document inside the archive ("" for root), used to resolve links
     * @param imageIds shared map from resource path to image id (so images are stored once)
     */
    public HtmlReader(BookBuilder bb, Resources res, String base, ImageHook hook, Map<String, String> imageIds) {
        this.bb = bb;
        this.res = res;
        this.base = base == null ? "" : base;
        this.hook = hook;
        this.imageIds = imageIds != null ? imageIds : new HashMap<>();
    }

    /** Reads a standalone HTML file. */
    public static Book read(byte[] data, Book book, String forcedCharset, String prefLang, Resources res, String path) {
        String html = decode(data, forcedCharset, prefLang, book);
        BookBuilder bb = new BookBuilder(book);
        String base = path == null || path.lastIndexOf('/') < 0 ? "" : path.substring(0, path.lastIndexOf('/') + 1);
        HtmlReader r = new HtmlReader(bb, res, base, null, null);
        r.parse(html);
        bb.finish();
        r.applyMeta(book);
        return book;
    }

    public void applyMeta(Book book) {
        if (book.title == null && docTitle != null && !docTitle.trim().isEmpty()) book.title = docTitle.trim();
        if (book.author == null && metaAuthor != null && !metaAuthor.trim().isEmpty()) book.author = metaAuthor.trim();
        if (book.language == null && metaLang != null && metaLang.length() >= 2) book.language = metaLang;
        if (sawHeading) book.hasRealHeadings = true;
    }

    private static final Pattern META_CHARSET = Pattern.compile(
            "(?:<meta[^>]+charset\\s*=\\s*[\"']?\\s*([A-Za-z0-9_:.-]+))|(?:<\\?xml[^>]+encoding\\s*=\\s*[\"']([A-Za-z0-9_.-]+))",
            Pattern.CASE_INSENSITIVE);

    /** Decodes HTML bytes using BOM, declared charset or detection. */
    public static String decode(byte[] data, String forced, String prefLang, Book book) {
        if (forced == null || "auto".equalsIgnoreCase(forced)) {
            String head = new String(data, 0, Math.min(data.length, 4096), StandardCharsets.ISO_8859_1);
            boolean bom = data.length >= 2 && ((data[0] & 0xFF) >= 0xFE || (data[0] & 0xFF) == 0xEF);
            Matcher m = META_CHARSET.matcher(head);
            if (!bom && m.find()) {
                String cs = m.group(1) != null ? m.group(1) : m.group(2);
                cs = cs.toLowerCase(Locale.ROOT);
                if (cs.equals("iso-8859-1") || cs.equals("latin1") || cs.equals("us-ascii") || cs.equals("ascii"))
                    cs = "windows-1252";
                if (cs.startsWith("utf-8") || cs.equals("utf8")) {
                    // trust it only if the bytes really are UTF-8
                    if (!Text.isUtf8(data)) cs = null;
                }
                if (cs != null && Text.charset(cs) != null) {
                    if (book != null) book.encoding = Text.charset(cs).name();
                    return Text.stripBom(new String(data, Text.charset(cs)));
                }
            }
        }
        Text.Decoded d = Text.decode(data, forced, prefLang);
        if (book != null) book.encoding = d.charset;
        return d.text;
    }

    // ------------------------------------------------------------------ tokenizer

    public void parse(String h) {
        int n = h.length();
        int i = 0;
        StringBuilder text = new StringBuilder();
        while (i < n) {
            char c = h.charAt(i);
            if (c != '<') {
                text.append(c);
                i++;
                continue;
            }
            if (h.startsWith("<!--", i)) {
                flush(text);
                int j = h.indexOf("-->", i + 4);
                i = j < 0 ? n : j + 3;
                continue;
            }
            if (h.startsWith("<![CDATA[", i)) {
                int j = h.indexOf("]]>", i);
                if (j < 0) j = n;
                flush(text);
                if (skipDepth == 0) emit(h.substring(i + 9, j));
                i = Math.min(n, j + 3);
                continue;
            }
            char nx = i + 1 < n ? h.charAt(i + 1) : ' ';
            if (nx == '!' || nx == '?') {
                flush(text);
                int j = h.indexOf('>', i);
                i = j < 0 ? n : j + 1;
                continue;
            }
            if (nx == '/') {
                int j = i + 2;
                int st = j;
                while (j < n && isNameChar(h.charAt(j))) j++;
                if (j == st) {
                    text.append(c);
                    i++;
                    continue;
                }
                flush(text);
                String name = h.substring(st, j).toLowerCase(Locale.ROOT);
                int gt = h.indexOf('>', j);
                i = gt < 0 ? n : gt + 1;
                endTag(name);
                continue;
            }
            if (!Character.isLetter(nx)) {
                text.append(c);
                i++;
                continue;
            }
            flush(text);
            // start tag
            int j = i + 1;
            while (j < n && isNameChar(h.charAt(j))) j++;
            String name = h.substring(i + 1, j).toLowerCase(Locale.ROOT);
            Map<String, String> attrs = new HashMap<>();
            boolean selfClose = false;
            while (j < n) {
                char a = h.charAt(j);
                if (a == '>') {
                    j++;
                    break;
                }
                if (a == '/' && j + 1 < n && h.charAt(j + 1) == '>') {
                    selfClose = true;
                    j += 2;
                    break;
                }
                if (Character.isWhitespace(a) || a == '/') {
                    j++;
                    continue;
                }
                int ns = j;
                while (j < n && !Character.isWhitespace(h.charAt(j)) && h.charAt(j) != '=' && h.charAt(j) != '>'
                        && !(h.charAt(j) == '/' && j + 1 < n && h.charAt(j + 1) == '>')) j++;
                String an = h.substring(ns, j).toLowerCase(Locale.ROOT);
                while (j < n && Character.isWhitespace(h.charAt(j))) j++;
                String av = "";
                if (j < n && h.charAt(j) == '=') {
                    j++;
                    while (j < n && Character.isWhitespace(h.charAt(j))) j++;
                    if (j < n && (h.charAt(j) == '"' || h.charAt(j) == '\'')) {
                        char q = h.charAt(j);
                        int e = h.indexOf(q, j + 1);
                        if (e < 0) e = n;
                        av = h.substring(j + 1, e);
                        j = Math.min(n, e + 1);
                    } else {
                        int vs = j;
                        while (j < n && !Character.isWhitespace(h.charAt(j)) && h.charAt(j) != '>') j++;
                        av = h.substring(vs, j);
                    }
                }
                if (!an.isEmpty() && !attrs.containsKey(an)) attrs.put(an, Text.unescape(av));
            }
            i = j;
            if (RAW.contains(name) && !selfClose) {
                int close = indexOfIgnoreCase(h, "</" + name, i);
                String content = h.substring(i, close < 0 ? n : close);
                int gt = close < 0 ? n : h.indexOf('>', close);
                i = gt < 0 ? n : gt + 1;
                if (name.equals("title")) {
                    if (docTitle == null) docTitle = Text.unescape(content).replaceAll("\\s+", " ").trim();
                } else if (name.equals("style")) {
                    css.parse(content);
                } else if (name.equals("xmp") && skipDepth == 0) {
                    startTag("pre", attrs, false);
                    emit(content);
                    endTag("pre");
                }
                continue;
            }
            startTag(name, attrs, selfClose);
        }
        flush(text);
        while (!stack.isEmpty()) endTag(stack.get(stack.size() - 1).name);
        bb.endPara();
    }

    private static boolean isNameChar(char c) {
        return Character.isLetterOrDigit(c) || c == ':' || c == '-' || c == '_' || c == '.';
    }

    private static int indexOfIgnoreCase(String h, String what, int from) {
        int n = h.length() - what.length();
        for (int i = from; i <= n; i++) if (h.regionMatches(true, i, what, 0, what.length())) return i;
        return -1;
    }

    private void flush(StringBuilder text) {
        if (text.length() == 0) return;
        if (skipDepth == 0) emit(Text.unescape(text.toString()));
        text.setLength(0);
    }

    private void emit(String t) {
        String link = null;
        for (int k = stack.size() - 1; k >= 0; k--) {
            if (stack.get(k).href != null) {
                link = stack.get(k).href;
                break;
            }
        }
        bb.setLink(link);
        bb.text(t, fmt());
        bb.setLink(null);
    }

    /** Element ids (and old-style {@code <a name>}) become anchors that internal links can point to. */
    private void anchors(String name, Map<String, String> attrs) {
        String id = attrs.get("id");
        if (id != null && !id.trim().isEmpty()) bb.anchor(docKey + "#" + id.trim());
        if (name.equals("a")) {
            String n = attrs.get("name");
            if (n != null && !n.trim().isEmpty()) bb.anchor(docKey + "#" + n.trim());
        }
    }

    /**
     * Target of a link: an absolute web / mail address, an internal link ("#" + anchor key) for links
     * within the document (or to another file of an EPUB), or null for unusable links.
     */
    private String linkTarget(String href) {
        if (href == null) return null;
        String h = href.trim();
        if (h.isEmpty() || h.equals("#")) return null;
        if (h.startsWith("#")) return "#" + docKey + "#" + decodeHref(h.substring(1));
        String low = h.toLowerCase(Locale.ROOT);
        if (low.startsWith("javascript:") || low.startsWith("data:")) return null;
        if (low.startsWith("http://") || low.startsWith("https://") || low.startsWith("mailto:")) return h;
        if (h.startsWith("//")) return "https:" + h;
        if (multiFile && pageUrl == null && !SCHEME.matcher(h).lookingAt()) {
            // another file of the book: "chapter2.xhtml#sec3"
            int hash = h.indexOf('#');
            String file = hash < 0 ? h : h.substring(0, hash);
            int q = file.indexOf('?');
            if (q >= 0) file = file.substring(0, q);
            String key = file.isEmpty() ? docKey : normalize(base + decodeHref(file));
            return hash < 0 || hash == h.length() - 1 ? "#" + key : "#" + key + "#" + decodeHref(h.substring(hash + 1));
        }
        if (pageUrl != null) {
            try {
                return new java.net.URI(pageUrl).resolve(h.replace(" ", "%20")).toString();
            } catch (Exception e) {
                return null;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ tree building

    private int fmt() {
        int f = 0;
        for (El e : stack) f |= e.fmt;
        return f;
    }

    private void applyNext() {
        int heading = 0, align = Book.AL_DEFAULT, style = Book.ST_NORMAL;
        boolean alignSet = false, styleSet = false;
        int lists = 0;
        for (int k = stack.size() - 1; k >= 0; k--) {
            El e = stack.get(k);
            if (e.name.equals("ul") || e.name.equals("ol") || e.name.equals("dir") || e.name.equals("menu")) lists++;
            if (heading == 0 && e.heading > 0) heading = e.heading;
            if (!alignSet && e.align >= 0) {
                align = e.align;
                alignSet = true;
            }
            if (!styleSet && e.style >= 0) {
                style = e.style;
                styleSet = true;
            }
        }
        bb.setNextDepth(lists - 1);
        if (heading > 0) bb.setNext(Kind.HEADING, heading, Book.AL_DEFAULT, Book.ST_NORMAL);
        else bb.setNext(Kind.PARA, 0, align, style);
    }

    private void closeUpTo(String name, Set<String> stopAt) {
        for (int k = stack.size() - 1; k >= 0; k--) {
            String n = stack.get(k).name;
            if (n.equals(name)) {
                endTag(name);
                return;
            }
            if (stopAt != null && stopAt.contains(n)) return;
        }
    }

    private static final Set<String> LIST_STOP = set("ul", "ol", "dl", "table", "body");
    private static final Set<String> CELL_STOP = set("tr", "table", "body");
    private static final Set<String> P_STOP = set("body", "td", "th", "li", "blockquote", "div", "table");

    private void startTag(String name, Map<String, String> attrs, boolean selfClose) {
        if (skipDepth > 0) {
            if (name.equals(skipName) && !selfClose && !VOID.contains(name)) skipDepth++;
            return;
        }
        if (SKIP.contains(name) && !selfClose) {
            skipDepth = 1;
            skipName = name;
            return;
        }
        if ("nav".equals(name) && attrs.containsKey("epub:type")) {
            skipDepth = 1;
            skipName = name;
            return;
        }
        if (articleMode && !selfClose && !VOID.contains(name) && isChrome(name, attrs)) {
            skipDepth = 1;
            skipName = name;
            return;
        }
        switch (name) {
            case "br":
                bb.lineBreak();
                return;
            case "hr":
                bb.scene();
                applyNext();
                return;
            case "img":
            case "image":
            case "svg:image": {
                String src = attrs.get("src");
                if (src == null) src = attrs.get("xlink:href");
                if (src == null) src = attrs.get("href");
                String id = hook != null ? hook.image(src, attrs) : resolveImage(src);
                if (id != null) {
                    bb.image(id, attrs.get("alt"));
                    applyNext();
                }
                return;
            }
            case "input": {
                // task lists (Markdown, GitHub, notes exported to HTML): ☐ / ☑
                String type = attrs.getOrDefault("type", "").toLowerCase(Locale.ROOT);
                if (type.equals("checkbox") || type.equals("radio")) {
                    boolean on = attrs.containsKey("checked");
                    bb.text(type.equals("radio") ? (on ? "◉ " : "○ ") : (on ? "☑ " : "☐ "), 0);
                }
                return;
            }
            case "mbp:pagebreak":
                bb.pageBreak();
                applyNext();
                return;
            case "meta": {
                String mn = attrs.getOrDefault("name", "").toLowerCase(Locale.ROOT);
                String content = attrs.get("content");
                if (content != null) {
                    if (mn.equals("author") || mn.equals("dc.creator") || mn.equals("creator")) metaAuthor = content;
                    else if (mn.equals("dc.title") && docTitle == null) docTitle = content;
                    else if (mn.equals("dc.language")) metaLang = content;
                }
                return;
            }
            case "link": {
                String rel = attrs.getOrDefault("rel", "").toLowerCase(Locale.ROOT);
                String href = attrs.get("href");
                if (rel.contains("stylesheet") && href != null && res != null) {
                    byte[] d = res.get(resolve(href));
                    if (d != null) css.parse(new String(d, StandardCharsets.UTF_8));
                }
                return;
            }
            case "html": {
                String l = attrs.get("lang");
                if (l == null) l = attrs.get("xml:lang");
                if (l != null) metaLang = l;
                break;
            }
            default:
        }
        if (VOID.contains(name)) return;

        boolean block = BLOCK.contains(name);
        int heading = name.length() == 2 && name.charAt(0) == 'h' && name.charAt(1) >= '1' && name.charAt(1) <= '6'
                ? name.charAt(1) - '0' : 0;
        // implicit closing, as browsers do
        if (block || heading > 0) closeUpTo("p", P_STOP);
        if (name.equals("li")) closeUpTo("li", LIST_STOP);
        if (name.equals("dt") || name.equals("dd")) {
            closeUpTo("dt", LIST_STOP);
            closeUpTo("dd", LIST_STOP);
        }
        if (name.equals("td") || name.equals("th")) {
            closeUpTo("td", CELL_STOP);
            closeUpTo("th", CELL_STOP);
        }
        if (name.equals("tr")) closeUpTo("tr", set("table"));

        El e = new El(name);
        e.block = block || heading > 0;
        e.heading = heading;
        e.fmt = tagFmt(name);
        String style = attrs.get("style");
        String cls = attrs.get("class");
        e.fmt |= css.fmt(name, cls);
        int ca = css.align(name, cls);
        if (ca >= 0) e.align = ca;
        if (style != null) {
            int[] p = Css.props(style);
            e.fmt |= p[0];
            if (p[1] >= 0) e.align = p[1];
        }
        String al = attrs.get("align");
        if (al != null) {
            al = al.toLowerCase(Locale.ROOT);
            if (al.equals("center") || al.equals("middle")) e.align = Book.AL_CENTER;
            else if (al.equals("right")) e.align = Book.AL_RIGHT;
            else if (al.equals("left") || al.equals("justify")) e.align = Book.AL_DEFAULT;
        }
        if (name.equals("center")) e.align = Book.AL_CENTER;
        switch (name) {
            case "blockquote":
            case "dd":
                e.style = Book.ST_QUOTE;
                break;
            case "pre":
            case "listing":
                e.style = Book.ST_PRE;
                break;
            case "li":
                e.style = Book.ST_LIST;
                break;
            default:
        }
        if (heading > 0) sawHeading = true;
        if (selfClose) {
            if (e.block) {
                bb.endPara();
                applyNext();
            }
            anchors(name, attrs);
            return;
        }
        if (name.equals("a")) e.href = linkTarget(attrs.get("href"));
        if (name.equals("ol")) {
            String ty = attrs.get("type");
            if (ty != null && !ty.trim().isEmpty()) e.type = ty.trim();
            String st = attrs.getOrDefault("style", "").toLowerCase(Locale.ROOT);
            if (st.contains("lower-alpha") || st.contains("lower-latin")) e.type = "a";
            else if (st.contains("upper-alpha") || st.contains("upper-latin")) e.type = "A";
            else if (st.contains("lower-roman")) e.type = "i";
            else if (st.contains("upper-roman")) e.type = "I";
            try {
                e.counter = Integer.parseInt(attrs.getOrDefault("start", "1").trim()) - 1;
            } catch (NumberFormatException ignored) {
            }
        }
        stack.add(e);
        if (e.block) {
            bb.endPara();
            applyNext();
        }
        anchors(name, attrs);
        switch (name) {
            case "table":
                bb.tableStart();
                break;
            case "tr":
                bb.rowStart();
                break;
            case "td":
            case "th": {
                int span = 1;
                try {
                    span = Integer.parseInt(attrs.getOrDefault("colspan", "1").trim());
                } catch (NumberFormatException ignored) {
                }
                bb.cellStart(name.equals("th"), span);
                applyNext();
                break;
            }
            default:
        }
        if (name.equals("li")) {
            El list = null;
            for (int k = stack.size() - 2; k >= 0; k--) {
                String n = stack.get(k).name;
                if (n.equals("ol") || n.equals("ul")) {
                    list = stack.get(k);
                    break;
                }
            }
            String liCls = attrs.getOrDefault("class", "").toLowerCase(Locale.ROOT);
            if (liCls.contains("task-list-item") || liCls.contains("task-item") || liCls.contains("checklist")) {
                // the checkbox is the marker
            } else if (list != null && list.name.equals("ol")) {
                list.counter++;
                bb.text(olMarker(list, list.counter) + " ", 0);
            } else {
                int depth = 0;
                for (El x : stack) if (x.name.equals("ul") || x.name.equals("ol")) depth++;
                bb.text(depth <= 1 ? "• " : depth == 2 ? "◦ " : "▪ ", 0);
            }
        }
    }

    private void endTag(String name) {
        if (skipDepth > 0) {
            if (name.equals(skipName)) skipDepth--;
            return;
        }
        if (name.equals("br")) {
            bb.lineBreak();
            return;
        }
        if (name.equals("p")) {
            boolean open = false;
            for (El e : stack) if (e.name.equals("p")) open = true;
            if (!open) {
                bb.endPara();
                return;
            }
        }
        int idx = -1;
        for (int k = stack.size() - 1; k >= 0; k--) {
            if (stack.get(k).name.equals(name)) {
                idx = k;
                break;
            }
        }
        if (idx < 0) return;
        boolean block = false;
        while (stack.size() > idx) {
            El e = stack.remove(stack.size() - 1);
            if (e.block) block = true;
            switch (e.name) {
                case "td":
                case "th":
                    bb.cellEnd();
                    break;
                case "tr":
                    bb.rowEnd();
                    break;
                case "table":
                    bb.tableEnd();
                    break;
                default:
            }
        }
        if (block) bb.endPara();
        applyNext();
    }

    /** "3.", "c.", "iii." – after the list's type attribute (1, a, A, i, I). */
    private static String olMarker(El list, int n) {
        String t = list.type == null ? "1" : list.type;
        switch (t) {
            case "a": return alpha(n).toLowerCase(Locale.ROOT) + ".";
            case "A": return alpha(n) + ".";
            case "i": return roman(n).toLowerCase(Locale.ROOT) + ".";
            case "I": return roman(n) + ".";
            default: return n + ".";
        }
    }

    private static String alpha(int n) {
        StringBuilder b = new StringBuilder();
        while (n > 0) {
            n--;
            b.insert(0, (char) ('A' + n % 26));
            n /= 26;
        }
        return b.toString();
    }

    private static String roman(int n) {
        if (n <= 0 || n >= 4000) return String.valueOf(n);
        int[] v = {1000, 900, 500, 400, 100, 90, 50, 40, 10, 9, 5, 4, 1};
        String[] r = {"M", "CM", "D", "CD", "C", "XC", "L", "XL", "X", "IX", "V", "IV", "I"};
        StringBuilder b = new StringBuilder();
        for (int k = 0; k < v.length; k++) while (n >= v[k]) { b.append(r[k]); n -= v[k]; }
        return b.toString();
    }

    private static int tagFmt(String name) {
        switch (name) {
            case "b":
            case "strong":
                return Book.B;
            case "i":
            case "em":
            case "cite":
            case "dfn":
            case "var":
            case "address":
                return Book.I;
            case "u":
            case "ins":
                return Book.U;
            case "s":
            case "strike":
            case "del":
                return Book.S;
            case "mark":
                return Book.MARK;
            case "dt":
            case "th":
                return Book.B;
            case "sup":
                return Book.SUP;
            case "sub":
                return Book.SUB;
            case "code":
            case "tt":
            case "kbd":
            case "samp":
                return Book.MONO;
            default:
                return 0;
        }
    }

    /** Page chrome that article mode leaves out. */
    private static boolean isChrome(String name, Map<String, String> attrs) {
        if (CHROME.contains(name)) return true;
        if (name.equals("body") || name.equals("html") || name.equals("article") || name.equals("main")) return false;
        if (attrs.containsKey("hidden")) return true;
        String style = attrs.get("style");
        if (style != null && style.replace(" ", "").toLowerCase(Locale.ROOT).contains("display:none")) return true;
        String role = attrs.getOrDefault("role", "").toLowerCase(Locale.ROOT);
        switch (role) {
            case "navigation": case "banner": case "contentinfo": case "complementary": case "dialog":
            case "alertdialog": case "menu": case "menubar": case "search":
                return true;
            default:
        }
        String ci = (attrs.getOrDefault("class", "") + " " + attrs.getOrDefault("id", "")).trim();
        if (ci.isEmpty()) return false;
        return UNLIKELY.matcher(ci).find() && !MAYBE.matcher(ci).find();
    }

    // ------------------------------------------------------------------ images

    private String resolve(String href) {
        String h = href;
        int q = h.indexOf('#');
        if (q >= 0) h = h.substring(0, q);
        q = h.indexOf('?');
        if (q >= 0) h = h.substring(0, q);
        try {
            h = java.net.URLDecoder.decode(h.replace("+", "%2B"), "UTF-8");
        } catch (Exception ignored) {
        }
        h = h.replace('\\', '/');
        if (h.startsWith("/")) return normalize(h.substring(1));
        return normalize(base + h);
    }

    static String normalize(String path) {
        List<String> out = new ArrayList<>();
        for (String p : path.split("/")) {
            if (p.isEmpty() || p.equals(".")) continue;
            if (p.equals("..")) {
                if (!out.isEmpty()) out.remove(out.size() - 1);
                continue;
            }
            out.add(p);
        }
        return String.join("/", out);
    }

    private String resolveImage(String src) {
        if (src == null || src.isEmpty()) return null;
        if (src.startsWith("data:")) {
            int comma = src.indexOf(',');
            if (comma < 0 || !src.substring(0, comma).contains("base64")) return null;
            try {
                byte[] d = io.github.meszarosatilla.readlex.web.Jdk.base64Mime(src.substring(comma + 1));
                String key = "data:" + src.hashCode();
                String id = imageIds.get(key);
                if (id == null) {
                    id = bb.book.addImage(null, d);
                    imageIds.put(key, id);
                }
                return id;
            } catch (IllegalArgumentException e) {
                return null;
            }
        }
        if (res == null || src.contains("://")) return null;
        String path = resolve(src);
        String id = imageIds.get(path);
        if (id != null) return id;
        byte[] d = res.get(path);
        if (d == null) return null;
        id = bb.book.addImage(null, d);
        imageIds.put(path, id);
        return id;
    }

    // ------------------------------------------------------------------ minimal CSS

    /** Very small CSS subset: class selectors setting bold, italic and alignment. */
    static final class Css {
        private final Map<String, int[]> rules = new HashMap<>();
        private static final Pattern SIMPLE = Pattern.compile("^([a-z0-9]*)\\.([A-Za-z0-9_-]+)$");

        void parse(String css) {
            css = css.replaceAll("(?s)/\\*.*?\\*/", "");
            for (String rule : css.split("\\}")) {
                int b = rule.indexOf('{');
                if (b < 0) continue;
                String sel = rule.substring(0, b);
                if (sel.contains("@")) continue;
                int[] p = props(rule.substring(b + 1));
                if (p[0] == 0 && p[1] < 0) continue;
                for (String s : sel.split(",")) {
                    Matcher m = SIMPLE.matcher(s.trim().toLowerCase(Locale.ROOT));
                    if (!m.matches()) continue;
                    String key = m.group(1) + "." + m.group(2);
                    int[] old = rules.get(key);
                    if (old == null) rules.put(key, p.clone());
                    else {
                        old[0] |= p[0];
                        if (p[1] >= 0) old[1] = p[1];
                    }
                }
            }
        }

        private int[] lookup(String tag, String cls, int[] acc) {
            if (cls == null || rules.isEmpty()) return acc;
            for (String c : cls.toLowerCase(Locale.ROOT).trim().split("\\s+")) {
                for (String key : new String[]{"." + c, tag + "." + c}) {
                    int[] p = rules.get(key);
                    if (p == null) continue;
                    acc[0] |= p[0];
                    if (p[1] >= 0) acc[1] = p[1];
                }
            }
            return acc;
        }

        int fmt(String tag, String cls) {
            return lookup(tag, cls, new int[]{0, -1})[0];
        }

        int align(String tag, String cls) {
            return lookup(tag, cls, new int[]{0, -1})[1];
        }

        /** Parses declarations: returns {fmt, align}. */
        static int[] props(String decl) {
            int fmt = 0, align = -1;
            for (String d : decl.split(";")) {
                int c = d.indexOf(':');
                if (c < 0) continue;
                String k = d.substring(0, c).trim().toLowerCase(Locale.ROOT);
                String v = d.substring(c + 1).trim().toLowerCase(Locale.ROOT).replace("!important", "").trim();
                switch (k) {
                    case "font-weight":
                        if (v.equals("bold") || v.equals("bolder") || v.equals("700") || v.equals("800")
                                || v.equals("900") || v.equals("600")) fmt |= Book.B;
                        break;
                    case "font-style":
                        if (v.equals("italic") || v.equals("oblique")) fmt |= Book.I;
                        break;
                    case "text-decoration":
                        if (v.contains("underline")) fmt |= Book.U;
                        break;
                    case "text-align":
                        if (v.equals("center")) align = Book.AL_CENTER;
                        else if (v.equals("right")) align = Book.AL_RIGHT;
                        else if (v.equals("left") || v.equals("justify")) align = Book.AL_DEFAULT;
                        break;
                    case "vertical-align":
                        if (v.equals("super")) fmt |= Book.SUP;
                        else if (v.equals("sub")) fmt |= Book.SUB;
                        break;
                    default:
                }
            }
            return new int[]{fmt, align};
        }
    }
}
