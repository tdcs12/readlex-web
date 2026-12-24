package io.github.meszarosatilla.readlex.core;

import io.github.meszarosatilla.readlex.core.sax.Attributes;
import io.github.meszarosatilla.readlex.core.sax.DefaultHandler;

import java.io.IOException;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Metadata helpers: Dublin Core parsing and title/author guessing from file names. */
public final class Meta {

    private Meta() {
    }

    /** Reads dc:title / dc:creator / dc:language (DOCX core.xml, ODT meta.xml). */
    public static void parseDc(byte[] data, Book book) {
        try {
            Xml.parse(data, new DefaultHandler() {
                final StringBuilder sb = new StringBuilder();
                String cur;

                @Override
                public void startElement(String uri, String localName, String qName, Attributes a) {
                    String n = Xml.local(localName, qName);
                    if (n.equals("title") || n.equals("creator") || n.equals("initial-creator") || n.equals("language")) {
                        cur = n;
                        sb.setLength(0);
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
                        switch (cur) {
                            case "title":
                                if (book.title == null && !isJunkTitle(v)) book.title = v;
                                break;
                            case "creator":
                            case "initial-creator":
                                if (book.author == null && !isJunkAuthor(v)) book.author = v;
                                break;
                            case "language":
                                if (book.language == null) book.language = v;
                                break;
                            default:
                        }
                    }
                    cur = null;
                }
            });
        } catch (IOException ignored) {
        }
    }

    private static final Pattern JUNK_TITLE = Pattern.compile(
            "(?i)^(untitled|dokumentum\\s*\\d*|document\\s*\\d*|dokument\\s*\\d*|microsoft word.*|címtelen.*|"
                    + "névtelen.*|sans titre.*|unbenannt.*|new document|új dokumentum|\\s*-?\\s*|[a-z]:\\\\.*|.*\\.(docx?|rtf|odt|txt|html?))$");

    public static boolean isJunkTitle(String t) {
        return t == null || t.trim().length() < 2 || JUNK_TITLE.matcher(t.trim()).matches();
    }

    private static final Pattern JUNK_AUTHOR = Pattern.compile(
            "(?i)^(user|admin|administrator|owner|felhasználó|tulajdonos|unknown|ismeretlen|windows user|"
                    + "microsoft.*|calibre.*|author|szerző|pc|.*@.*|[a-z]\\d*)$");

    public static boolean isJunkAuthor(String a) {
        return a == null || a.trim().length() < 2 || JUNK_AUTHOR.matcher(a.trim()).matches();
    }

    private static final Pattern AUTHOR_TITLE = Pattern.compile("^(.{2,60}?)\\s+[-–—]\\s+(.{2,200})$");

    /** Fills missing title/author from the file name ("Author - Title.ext"). */
    public static void fromFileName(Book book) {
        String name = book.sourceName;
        if (name == null) return;
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        if (slash >= 0) name = name.substring(slash + 1);
        String lower = name.toLowerCase(Locale.ROOT);
        // strip (possibly double) extensions such as .fb2.zip
        for (int k = 0; k < 2; k++) {
            int dot = lower.lastIndexOf('.');
            if (dot > 0 && lower.length() - dot <= 5) {
                name = name.substring(0, dot);
                lower = lower.substring(0, dot);
            }
        }
        name = name.replace('_', ' ').replaceAll("\\s+", " ").trim();
        if (name.isEmpty()) return;
        Matcher m = AUTHOR_TITLE.matcher(name);
        if (m.matches() && looksLikeName(m.group(1))) {
            if (book.author == null) book.author = m.group(1).trim();
            if (book.title == null) book.title = m.group(2).trim();
        } else if (book.title == null) {
            book.title = name;
        }
    }

    static boolean looksLikeName(String s) {
        String[] words = s.trim().split("[ ,.]+");
        if (words.length > 5) return false;
        for (String w : words) {
            if (w.isEmpty()) continue;
            if (!Character.isLetter(w.charAt(0))) return false;
        }
        return true;
    }
}
