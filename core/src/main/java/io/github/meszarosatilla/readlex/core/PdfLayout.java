package io.github.meszarosatilla.readlex.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Turns the text of a PDF (pages → paragraphs → lines, as the PDF library found them) into a book: running heads,
 * running feet and page numbers dropped, words broken over lines joined, paragraphs going on across pages joined,
 * bookmarks (outline) as chapter headings. Pure Java, so it is tested with the other readers.
 */
public final class PdfLayout {
    private PdfLayout() {}

    /** A bookmark: the page (0-based) it points to, its level (1, 2) and title. */
    public static final class Mark {
        public final int page;
        public final int level;
        public final String title;

        public Mark(int page, int level, String title) {
            this.page = page;
            this.level = level;
            this.title = title;
        }
    }

    private static final Pattern PAGE_NO = Pattern.compile(
            "(?iu)^[\\s\\-–—|•·]*(page|p\\.|oldal|seite|strona|strana|pagina|página|pag\\.)?\\s*[\\divx]{1,6}"
                    + "(\\s*(/|of|z|ze|din|de|di|van|из|\\.)\\s*\\d{1,6})?\\.?(\\s*(oldal|o\\.))?[\\s\\-–—|•·]*$");
    private static final Pattern END = Pattern.compile("[.!?…:;\"”»’)\\]]\\s*$");

    private static String norm(String line) {
        return line.trim().toLowerCase(Locale.ROOT).replaceAll("\\d+", "#").replaceAll("\\s+", " ");
    }

    private static boolean pageNumber(String line) {
        String t = line.trim();
        return !t.isEmpty() && t.length() <= 24 && PAGE_NO.matcher(t).matches();
    }

    /** Lines repeated at the top or bottom of many pages: running heads and feet. */
    static java.util.Set<String> running(List<List<List<String>>> pages) {
        Map<String, Integer> count = new HashMap<>();
        for (List<List<String>> page : pages) {
            java.util.Set<String> seen = new java.util.HashSet<>();
            List<String> lines = flat(page);
            for (int i = 0; i < Math.min(2, lines.size()); i++) seen.add(norm(lines.get(i)));
            for (int i = Math.max(0, lines.size() - 2); i < lines.size(); i++) seen.add(norm(lines.get(i)));
            for (String s : seen) if (!s.isEmpty() && s.length() <= 120) count.merge(s, 1, Integer::sum);
        }
        int need = Math.max(3, (int) Math.ceil(pages.size() * 0.25));
        java.util.Set<String> out = new java.util.HashSet<>();
        for (Map.Entry<String, Integer> e : count.entrySet()) if (e.getValue() >= need) out.add(e.getKey());
        return out;
    }

    private static List<String> flat(List<List<String>> page) {
        List<String> out = new ArrayList<>();
        for (List<String> p : page) for (String l : p) if (!l.trim().isEmpty()) out.add(l);
        return out;
    }

    /** Joins the lines of a paragraph: "infor-" + "mation" → "information", else with a space. */
    static String join(List<String> lines) {
        StringBuilder sb = new StringBuilder();
        for (String raw : lines) {
            String l = raw.trim();
            if (l.isEmpty()) continue;
            append(sb, l);
        }
        return sb.toString();
    }

    private static void append(StringBuilder sb, String l) {
        int n = sb.length();
        if (n == 0) {
            sb.append(l);
            return;
        }
        char last = sb.charAt(n - 1);
        char first = l.charAt(0);
        if (last == '­') {
            sb.setLength(n - 1);
            sb.append(l);
        } else if ((last == '-' || last == '‐') && n >= 2 && Character.isLetter(sb.charAt(n - 2)) && Character.isLowerCase(first)) {
            sb.setLength(n - 1);
            sb.append(l);
        } else {
            sb.append(' ').append(l);
        }
    }

    private static String esc(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    private static String key(String s) {
        StringBuilder sb = new StringBuilder(); // TeaVM's regular expressions have no \\p{N}
        for (char c : s.toLowerCase(Locale.ROOT).toCharArray()) if (Character.isLetterOrDigit(c)) sb.append(c);
        return sb.toString();
    }

    /**
     * @param pages for each page its paragraphs, for each paragraph its lines
     * @param marks bookmarks, any order
     */
    public static String html(List<List<List<String>>> pages, List<Mark> marks, String title, String author) {
        java.util.Set<String> run = running(pages);
        Map<Integer, List<Mark>> byPage = new HashMap<>();
        for (Mark m : marks) if (m.title != null && !m.title.trim().isEmpty()) byPage.computeIfAbsent(m.page, k -> new ArrayList<>()).add(m);

        StringBuilder out = new StringBuilder("<html><head><meta charset=\"utf-8\">");
        if (title != null && !title.trim().isEmpty()) out.append("<title>").append(esc(title.trim())).append("</title>");
        if (author != null && !author.trim().isEmpty()) out.append("<meta name=\"author\" content=\"").append(esc(author.trim())).append("\">");
        out.append("</head><body>\n");

        StringBuilder open = null; // the last paragraph, kept open: it may go on on the next page
        for (int pi = 0; pi < pages.size(); pi++) {
            List<List<String>> page = pages.get(pi);
            List<String> paras = new ArrayList<>();
            List<String> lines = flat(page);
            String firstLine = lines.isEmpty() ? null : lines.get(0);
            String lastLine = lines.isEmpty() ? null : lines.get(lines.size() - 1);
            String first2 = lines.size() > 1 ? lines.get(1) : null;
            String last2 = lines.size() > 1 ? lines.get(lines.size() - 2) : null;
            for (List<String> p : page) {
                List<String> keep = new ArrayList<>();
                for (String l : p) {
                    if (l.trim().isEmpty()) continue;
                    boolean edge = l == firstLine || l == lastLine || l == first2 || l == last2;
                    if (edge && (run.contains(norm(l)) || pageNumber(l))) continue;
                    keep.add(l);
                }
                String t = join(keep);
                if (!t.isEmpty()) paras.add(t);
            }
            List<Mark> ms = byPage.get(pi);
            if (ms != null) {
                if (open != null) {
                    out.append("<p>").append(esc(open.toString())).append("</p>\n");
                    open = null;
                }
                for (Mark m : ms) {
                    String h = m.level <= 1 ? "h2" : "h3";
                    out.append('<').append(h).append('>').append(esc(m.title.trim())).append("</").append(h).append(">\n");
                    // the heading printed on the page as well: shown once
                    if (!paras.isEmpty()) {
                        String a = key(paras.get(0));
                        String b = key(m.title);
                        if (!a.isEmpty() && (a.equals(b) || (b.startsWith(a) && a.length() >= 3) || (a.startsWith(b) && a.length() - b.length() <= 3)))
                            paras.remove(0);
                    }
                }
            }
            for (int i = 0; i < paras.size(); i++) {
                String t = paras.get(i);
                if (open != null) {
                    boolean goesOn = !END.matcher(open).find() && Character.isLowerCase(t.charAt(0));
                    if (goesOn) {
                        append(open, t);
                        continue;
                    }
                    out.append("<p>").append(esc(open.toString())).append("</p>\n");
                }
                open = new StringBuilder(t);
            }
        }
        if (open != null) out.append("<p>").append(esc(open.toString())).append("</p>\n");
        out.append("</body></html>");
        return out.toString();
    }

    /** Letters in the text: few means scanned pages. */
    public static int letters(List<List<List<String>>> pages) {
        int n = 0;
        for (List<List<String>> page : pages) for (List<String> p : page) for (String l : p)
            for (int i = 0; i < l.length(); i++) if (Character.isLetter(l.charAt(i))) n++;
        return n;
    }
}
