package io.github.meszarosatilla.readlex.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Markdown → HTML, so that a .md file is shown with its real formatting (the HTML reader then turns
 * it into blocks like any other book). Covers CommonMark in practice plus the usual extensions:
 * headings (# and underlined), bold / italic / strikethrough / ==highlight== / ^sup^ / ~sub~,
 * inline and fenced code, block quotes, nested bullet and numbered lists, task lists ([ ] / [x]),
 * tables, links (inline, reference, automatic), images, footnotes, definition lists, horizontal
 * rules, hard line breaks, HTML blocks and front matter (skipped).
 */
public final class Markdown {

    private final Map<String, String[]> refs = new HashMap<>();
    private final Map<String, String> notes = new HashMap<>();
    private final List<String> noteOrder = new ArrayList<>();

    private Markdown() {
    }

    /** The whole document as an HTML page. */
    public static String toHtml(String md) {
        Markdown m = new Markdown();
        String text = md.replace("\r\n", "\n").replace('\r', '\n').replace("\t", "    ");
        if (text.startsWith("\uFEFF")) text = text.substring(1);
        List<String> lines = new ArrayList<>(List.of(text.split("\n", -1)));
        m.skipFrontMatter(lines);
        m.collectDefinitions(lines);
        StringBuilder out = new StringBuilder("<html><body>\n");
        m.blocks(lines, out);
        if (!m.noteOrder.isEmpty()) {
            out.append("<hr/>\n<ol class=\"footnotes\">\n");
            for (String id : m.noteOrder) {
                String t = m.notes.get(id);
                out.append("<li id=\"fn-").append(attr(id)).append("\">").append(m.inline(t == null ? "" : t))
                        .append(" <a href=\"#fnref-").append(attr(id)).append("\">↩</a></li>\n");
            }
            out.append("</ol>\n");
        }
        return out.append("</body></html>\n").toString();
    }

    // ------------------------------------------------------------------ preparation

    private void skipFrontMatter(List<String> lines) {
        if (lines.isEmpty() || !lines.get(0).trim().equals("---")) return;
        for (int i = 1; i < lines.size() && i < 200; i++) {
            String t = lines.get(i).trim();
            if (t.equals("---") || t.equals("...")) {
                lines.subList(0, i + 1).clear();
                return;
            }
        }
    }

    private static final Pattern REF_DEF = Pattern.compile("^ {0,3}\\[([^\\]^][^\\]]*)\\]:\\s*<?(\\S+?)>?(?:\\s+[\"'(](.*)[\"')])?\\s*$");
    private static final Pattern NOTE_DEF = Pattern.compile("^ {0,3}\\[\\^([^\\]]+)\\]:\\s?(.*)$");

    /** Link reference definitions and footnote texts are taken out of the text. */
    private void collectDefinitions(List<String> lines) {
        boolean fence = false;
        for (int i = 0; i < lines.size(); i++) {
            String l = lines.get(i);
            if (FENCE.matcher(l).find()) fence = !fence;
            if (fence) continue;
            Matcher n = NOTE_DEF.matcher(l);
            if (n.matches()) {
                StringBuilder t = new StringBuilder(n.group(2));
                int j = i + 1;
                while (j < lines.size() && (lines.get(j).startsWith("    ") || (!lines.get(j).isBlank() && j + 1 < lines.size()
                        && lines.get(j).startsWith("  ")))) {
                    t.append(' ').append(lines.get(j).trim());
                    j++;
                }
                String id = n.group(1).trim().toLowerCase(Locale.ROOT);
                notes.put(id, t.toString());
                lines.subList(i, j).clear();
                i--;
                continue;
            }
            Matcher r = REF_DEF.matcher(l);
            if (r.matches()) {
                refs.put(norm(r.group(1)), new String[]{r.group(2), r.group(3)});
                lines.remove(i);
                i--;
            }
        }
    }

    private static String norm(String label) {
        return label.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    // ------------------------------------------------------------------ blocks

    private static final Pattern ATX = Pattern.compile("^ {0,3}(#{1,6})(?:[ \\t]+(.*?))?(?:[ \\t]+#+)?[ \\t]*$");
    private static final Pattern FENCE = Pattern.compile("^( {0,3})(`{3,}|~{3,})\\s*([^`\\s]*)");
    private static final Pattern HR = Pattern.compile("^ {0,3}((\\*[ ]*){3,}|(-[ ]*){3,}|(_[ ]*){3,})$");
    private static final Pattern BULLET = Pattern.compile("^( {0,3})([-*+])( +|$)(.*)$");
    private static final Pattern ORDERED = Pattern.compile("^( {0,3})(\\d{1,9})([.)])( +|$)(.*)$");
    private static final Pattern TASK = Pattern.compile("^\\[([ xX])\\]\\s+(.*)$", Pattern.DOTALL);
    private static final Pattern HTML_BLOCK = Pattern.compile("^ {0,3}<(/?[a-zA-Z][a-zA-Z0-9-]*|!--)[\\s/>]?.*");
    private static final Pattern TABLE_DELIM = Pattern.compile("^ {0,3}\\|?\\s*:?-+:?\\s*(\\|\\s*:?-+:?\\s*)*\\|?\\s*$");
    private static final Pattern SETEXT = Pattern.compile("^ {0,3}(=+|-+)\\s*$");

    private void blocks(List<String> lines, StringBuilder out) {
        int i = 0;
        int n = lines.size();
        while (i < n) {
            String l = lines.get(i);
            if (l.isBlank()) {
                i++;
                continue;
            }
            Matcher m;
            // fenced code
            if ((m = FENCE.matcher(l)).find()) {
                String fence = m.group(2);
                int indent = m.group(1).length();
                StringBuilder code = new StringBuilder();
                i++;
                while (i < n) {
                    String c = lines.get(i);
                    if (c.trim().startsWith(fence) && c.trim().replace(fence.substring(0, 1), "").isEmpty()) {
                        i++;
                        break;
                    }
                    code.append(stripIndent(c, indent)).append('\n');
                    i++;
                }
                out.append("<pre><code>").append(esc(trimNl(code))).append("</code></pre>\n");
                continue;
            }
            // indented code
            if (l.startsWith("    ")) {
                StringBuilder code = new StringBuilder();
                while (i < n && (lines.get(i).startsWith("    ") || lines.get(i).isBlank())) {
                    code.append(lines.get(i).length() >= 4 ? lines.get(i).substring(4) : "").append('\n');
                    i++;
                }
                out.append("<pre><code>").append(esc(trimNl(code))).append("</code></pre>\n");
                continue;
            }
            if ((m = ATX.matcher(l)).matches()) {
                int lv = m.group(1).length();
                String t = m.group(2) == null ? "" : m.group(2);
                out.append("<h").append(lv).append('>').append(inline(t)).append("</h").append(lv).append(">\n");
                i++;
                continue;
            }
            if (HR.matcher(l).matches()) {
                out.append("<hr/>\n");
                i++;
                continue;
            }
            if (l.trim().startsWith(">")) {
                List<String> q = new ArrayList<>();
                while (i < n && !lines.get(i).isBlank()) {
                    String c = lines.get(i);
                    String t = c.trim();
                    if (t.startsWith(">")) {
                        t = t.substring(1);
                        if (t.startsWith(" ")) t = t.substring(1);
                        q.add(t);
                    } else if (!q.isEmpty() && !startsBlock(c)) {
                        q.add(c); // lazy continuation
                    } else break;
                    i++;
                    // a blank ">" line keeps the quote going
                    if (i < n && lines.get(i).isBlank() && i + 1 < n && lines.get(i + 1).trim().startsWith(">")) {
                        q.add("");
                        i++;
                    }
                }
                out.append("<blockquote>\n");
                blocks(q, out);
                out.append("</blockquote>\n");
                continue;
            }
            if (BULLET.matcher(l).matches() || ORDERED.matcher(l).matches()) {
                i = list(lines, i, out);
                continue;
            }
            if (HTML_BLOCK.matcher(l).matches() && !l.trim().startsWith("<http") && !l.trim().matches("^<[^>\\s]+@[^>\\s]+>.*")) {
                while (i < n && !lines.get(i).isBlank()) out.append(lines.get(i++)).append('\n');
                continue;
            }
            // table: header row + delimiter row
            if (l.contains("|") && i + 1 < n && TABLE_DELIM.matcher(lines.get(i + 1)).matches() && lines.get(i + 1).contains("-")) {
                List<String> head = cells(l);
                List<String> al = cells(lines.get(i + 1));
                if (head.size() == al.size() || lines.get(i + 1).contains("|")) {
                    i = table(lines, i, head, al, out);
                    continue;
                }
            }
            // paragraph (possibly a setext heading or a definition list term)
            List<String> para = new ArrayList<>();
            while (i < n) {
                String c = lines.get(i);
                if (c.isBlank()) break;
                if (!para.isEmpty() && SETEXT.matcher(c).matches()) {
                    int lv = c.trim().startsWith("=") ? 1 : 2;
                    out.append("<h").append(lv).append('>').append(inline(String.join("\n", para).trim()))
                            .append("</h").append(lv).append(">\n");
                    para.clear();
                    i++;
                    break;
                }
                if (!para.isEmpty() && startsBlock(c)) break;
                if (!para.isEmpty() && c.startsWith(": ")) break;
                para.add(c);
                i++;
            }
            if (para.isEmpty()) continue;
            // definition list: "Term" then ": definition"
            if (i < n && lines.get(i).startsWith(": ")) {
                out.append("<dl>\n");
                for (String t : para) out.append("<dt>").append(inline(t.trim())).append("</dt>\n");
                while (i < n && lines.get(i).startsWith(": ")) {
                    StringBuilder d = new StringBuilder(lines.get(i).substring(2).trim());
                    i++;
                    while (i < n && !lines.get(i).isBlank() && !lines.get(i).startsWith(": ") && lines.get(i).startsWith("  ")) {
                        d.append('\n').append(lines.get(i).trim());
                        i++;
                    }
                    out.append("<dd>").append(inline(d.toString())).append("</dd>\n");
                }
                out.append("</dl>\n");
                continue;
            }
            out.append("<p>").append(inline(String.join("\n", para).trim())).append("</p>\n");
        }
    }

    private static String stripIndent(String s, int k) {
        int j = 0;
        while (j < k && j < s.length() && s.charAt(j) == ' ') j++;
        return s.substring(j);
    }

    private static String trimNl(CharSequence s) {
        String t = s.toString();
        while (t.endsWith("\n")) t = t.substring(0, t.length() - 1);
        return t;
    }

    /** Does this line start something other than a paragraph (ends a paragraph)? */
    private static boolean startsBlock(String l) {
        if (ATX.matcher(l).matches() || HR.matcher(l).matches() || FENCE.matcher(l).find() || l.trim().startsWith(">")) return true;
        Matcher b = BULLET.matcher(l);
        if (b.matches() && !b.group(4).isBlank()) return true;
        Matcher o = ORDERED.matcher(l);
        return o.matches() && o.group(2).equals("1") && !o.group(5).isBlank();
    }

    // ------------------------------------------------------------------ lists

    /** One list (with its nested lists); returns the index after it. */
    private int list(List<String> lines, int i, StringBuilder out) {
        int n = lines.size();
        Matcher first = BULLET.matcher(lines.get(i));
        boolean ordered = !first.matches();
        if (ordered) {
            first = ORDERED.matcher(lines.get(i));
            first.matches();
        }
        String marker = ordered ? first.group(3) : first.group(2);
        int start = ordered ? Integer.parseInt(first.group(2)) : 1;
        List<List<String>> items = new ArrayList<>();
        boolean loose = false;
        while (i < n) {
            String l = lines.get(i);
            Matcher m = ordered ? ORDERED.matcher(l) : BULLET.matcher(l);
            if (!m.matches() || !(ordered ? m.group(3) : m.group(2)).equals(marker)) break;
            int indent = m.group(1).length();
            String sep = ordered ? m.group(4) : m.group(3);
            String marks = ordered ? m.group(2) + m.group(3) : m.group(2);
            int content = indent + marks.length() + (sep.length() > 4 || sep.isEmpty() ? 1 : sep.length());
            List<String> item = new ArrayList<>();
            item.add(ordered ? m.group(5) : m.group(4));
            i++;
            boolean blank = false;
            while (i < n) {
                String c = lines.get(i);
                if (c.isBlank()) {
                    blank = true;
                    item.add("");
                    i++;
                    continue;
                }
                int ind = leading(c);
                if (ind >= content) {
                    if (blank) loose = true;
                    blank = false;
                    item.add(c.substring(Math.min(content, c.length())));
                    i++;
                } else if (!blank && !startsBlock(c) && !BULLET.matcher(c).matches() && !ORDERED.matcher(c).matches()) {
                    item.add(c.trim()); // lazy continuation of the paragraph
                    i++;
                } else break;
            }
            while (!item.isEmpty() && item.get(item.size() - 1).isBlank()) item.remove(item.size() - 1);
            items.add(item);
            // a blank line between items makes the list loose
            if (blank && i < n) {
                Matcher next = ordered ? ORDERED.matcher(lines.get(i)) : BULLET.matcher(lines.get(i));
                if (next.matches()) loose = true;
                else break;
            }
        }
        boolean tasks = false;
        for (List<String> it : items) if (TASK.matcher(it.get(0)).matches()) tasks = true;
        out.append(ordered ? (start != 1 ? "<ol start=\"" + start + "\">" : "<ol>") : (tasks ? "<ul class=\"contains-task-list\">" : "<ul>"))
                .append('\n');
        for (List<String> it : items) {
            String head = it.get(0);
            Matcher t = TASK.matcher(head);
            boolean task = t.matches();
            String box = "";
            if (task) {
                box = "<input type=\"checkbox\" disabled=\"disabled\"" + (t.group(1).equals(" ") ? "" : " checked=\"checked\"") + "/> ";
                it.set(0, t.group(2));
            }
            StringBuilder inner = new StringBuilder();
            blocks(it, inner);
            String s = inner.toString().trim();
            // tight list: the first paragraph without <p>, so the marker stays on its line
            if (s.startsWith("<p>")) {
                int e = s.indexOf("</p>");
                s = s.substring(3, e) + (e + 4 < s.length() ? "\n" + s.substring(e + 4).trim() : "");
            }
            out.append(task ? "<li class=\"task-list-item\">" : "<li>").append(box).append(s).append("</li>\n");
        }
        out.append(ordered ? "</ol>\n" : "</ul>\n");
        return i;
    }

    private static int leading(String s) {
        int k = 0;
        while (k < s.length() && s.charAt(k) == ' ') k++;
        return k;
    }

    // ------------------------------------------------------------------ tables

    private static List<String> cells(String row) {
        String r = row.trim();
        if (r.startsWith("|")) r = r.substring(1);
        if (r.endsWith("|") && !r.endsWith("\\|")) r = r.substring(0, r.length() - 1);
        List<String> out = new ArrayList<>();
        StringBuilder c = new StringBuilder();
        boolean code = false;
        for (int k = 0; k < r.length(); k++) {
            char ch = r.charAt(k);
            if (ch == '\\' && k + 1 < r.length() && r.charAt(k + 1) == '|') {
                c.append('|');
                k++;
            } else if (ch == '`') {
                code = !code;
                c.append(ch);
            } else if (ch == '|' && !code) {
                out.add(c.toString().trim());
                c.setLength(0);
            } else c.append(ch);
        }
        out.add(c.toString().trim());
        return out;
    }

    private int table(List<String> lines, int i, List<String> head, List<String> delim, StringBuilder out) {
        String[] align = new String[head.size()];
        for (int k = 0; k < align.length && k < delim.size(); k++) {
            String d = delim.get(k);
            boolean l = d.startsWith(":"), r = d.endsWith(":");
            align[k] = l && r ? "center" : r ? "right" : null;
        }
        out.append("<table>\n<tr>");
        for (int k = 0; k < head.size(); k++) out.append(cell("th", align[k], head.get(k)));
        out.append("</tr>\n");
        i += 2;
        while (i < lines.size() && !lines.get(i).isBlank() && lines.get(i).contains("|") && !startsBlock(lines.get(i))) {
            List<String> row = cells(lines.get(i));
            out.append("<tr>");
            for (int k = 0; k < head.size(); k++) out.append(cell("td", align[k], k < row.size() ? row.get(k) : ""));
            out.append("</tr>\n");
            i++;
        }
        out.append("</table>\n");
        return i;
    }

    private String cell(String tag, String align, String text) {
        return "<" + tag + (align != null ? " align=\"" + align + "\"" : "") + ">" + inline(text) + "</" + tag + ">";
    }

    // ------------------------------------------------------------------ inline

    private static final String PUNCT = "!\"#$%&'()*+,-./:;<=>?@[\\]^_`{|}~";
    private static final Pattern AUTOLINK = Pattern.compile("^<((?:https?|ftp|mailto):[^\\s<>]+|[^\\s<>@]+@[^\\s<>@]+\\.[^\\s<>@]+)>");
    private static final Pattern TAG = Pattern.compile("^<(/?[a-zA-Z][a-zA-Z0-9-]*(?:\\s+[a-zA-Z_:][-a-zA-Z0-9_:.]*(?:\\s*=\\s*(?:\"[^\"]*\"|'[^']*'|[^\\s\"'=<>`]+))?)*\\s*/?|!--[\\s\\S]*?--)>");
    private static final Pattern BARE_URL = Pattern.compile("^(https?://|www\\.)[^\\s<]*[^\\s<.,:;\"')\\]!?*_~]");

    String inline(String s) {
        StringBuilder out = new StringBuilder();
        int n = s.length();
        int k = 0;
        while (k < n) {
            char c = s.charAt(k);
            // escapes
            if (c == '\\' && k + 1 < n) {
                char d = s.charAt(k + 1);
                if (d == '\n') {
                    out.append("<br/>");
                    k += 2;
                    continue;
                }
                if (PUNCT.indexOf(d) >= 0) {
                    out.append(esc(String.valueOf(d)));
                    k += 2;
                    continue;
                }
            }
            // hard line break: two spaces before a newline
            if (c == '\n') {
                int b = out.length();
                boolean hard = k >= 2 && s.charAt(k - 1) == ' ' && s.charAt(k - 2) == ' ';
                while (b > 0 && out.charAt(b - 1) == ' ') b--;
                out.setLength(b);
                out.append(hard ? "<br/>" : " ");
                k++;
                while (k < n && s.charAt(k) == ' ') k++;
                continue;
            }
            // code span
            if (c == '`') {
                int run = count(s, k, '`');
                int close = findRun(s, k + run, '`', run);
                if (close >= 0) {
                    String code = s.substring(k + run, close).replace('\n', ' ');
                    if (code.length() > 2 && code.startsWith(" ") && code.endsWith(" ") && !code.isBlank()) code = code.substring(1, code.length() - 1);
                    out.append("<code>").append(esc(code)).append("</code>");
                    k = close + run;
                    continue;
                }
                out.append(s, k, k + run);
                k += run;
                continue;
            }
            if (c == '<') {
                Matcher m = AUTOLINK.matcher(s.substring(k));
                if (m.find()) {
                    String u = m.group(1);
                    String href = u.contains("@") && !u.contains(":") ? "mailto:" + u : u;
                    out.append("<a href=\"").append(attr(href)).append("\">").append(esc(u)).append("</a>");
                    k += m.end();
                    continue;
                }
                m = TAG.matcher(s.substring(k));
                if (m.find()) {
                    out.append(m.group());
                    k += m.end();
                    continue;
                }
            }
            // footnote reference
            if (c == '[' && k + 1 < n && s.charAt(k + 1) == '^') {
                int e = s.indexOf(']', k);
                if (e > k + 2) {
                    String id = s.substring(k + 2, e).trim().toLowerCase(Locale.ROOT);
                    if (notes.containsKey(id)) {
                        if (!noteOrder.contains(id)) noteOrder.add(id);
                        int no = noteOrder.indexOf(id) + 1;
                        out.append("<sup id=\"fnref-").append(attr(id)).append("\"><a href=\"#fn-").append(attr(id)).append("\">")
                                .append(no).append("</a></sup>");
                        k = e + 1;
                        continue;
                    }
                }
            }
            // images and links
            if (c == '!' && k + 1 < n && s.charAt(k + 1) == '[' || c == '[') {
                int done = link(s, k, out);
                if (done > k) {
                    k = done;
                    continue;
                }
            }
            // emphasis and the other paired marks
            if (c == '*' || c == '_' || c == '~' || c == '=' || c == '^') {
                int done = emphasis(s, k, out);
                if (done > k) {
                    k = done;
                    continue;
                }
            }
            // bare web address
            if ((c == 'h' || c == 'w') && (k == 0 || !Character.isLetterOrDigit(s.charAt(k - 1)))) {
                Matcher m = BARE_URL.matcher(s.substring(k));
                if (m.find()) {
                    String u = m.group();
                    out.append("<a href=\"").append(attr(u.startsWith("www.") ? "https://" + u : u)).append("\">").append(esc(u)).append("</a>");
                    k += u.length();
                    continue;
                }
            }
            if (c == '&') {
                Matcher m = Pattern.compile("^&(#[0-9]{1,7}|#[xX][0-9a-fA-F]{1,6}|[a-zA-Z][a-zA-Z0-9]{1,31});").matcher(s.substring(k, Math.min(n, k + 40)));
                if (m.find()) {
                    out.append(m.group());
                    k += m.end();
                    continue;
                }
            }
            out.append(esc(String.valueOf(c)));
            k++;
        }
        return out.toString();
    }

    private static int count(String s, int k, char c) {
        int j = k;
        while (j < s.length() && s.charAt(j) == c) j++;
        return j - k;
    }

    /** Start of the next run of exactly [len] [c] characters from [from], or -1. */
    private static int findRun(String s, int from, char c, int len) {
        int j = from;
        while (j < s.length()) {
            if (s.charAt(j) == c) {
                int r = count(s, j, c);
                if (r == len) return j;
                j += r;
            } else j++;
        }
        return -1;
    }

    /** [text](url "title"), ![alt](url), [text][ref], [ref]; returns the index after it, or k. */
    private int link(String s, int k, StringBuilder out) {
        boolean image = s.charAt(k) == '!';
        int open = image ? k + 1 : k;
        int close = matching(s, open, '[', ']');
        if (close < 0) return k;
        String text = s.substring(open + 1, close);
        String url = null, title = null;
        int end = close + 1;
        if (end < s.length() && s.charAt(end) == '(') {
            int pe = matching(s, end, '(', ')');
            if (pe < 0) return k;
            String dest = s.substring(end + 1, pe).trim();
            Matcher m = Pattern.compile("^<?([^\\s>]*)>?(?:\\s+[\"'(]([\\s\\S]*)[\"')])?$").matcher(dest);
            if (!m.matches()) return k;
            url = m.group(1);
            title = m.group(2);
            end = pe + 1;
        } else {
            String label = text;
            if (end + 1 < s.length() && s.charAt(end) == '[') {
                int re = s.indexOf(']', end);
                if (re > end + 1) label = s.substring(end + 1, re);
                if (re >= 0) end = re + 1;
            }
            String[] r = refs.get(norm(label));
            if (r == null) return k;
            url = r[0];
            title = r[1];
        }
        if (image) {
            out.append("<img src=\"").append(attr(url)).append("\" alt=\"").append(attr(plain(text))).append('"');
            if (title != null) out.append(" title=\"").append(attr(title)).append('"');
            out.append("/>");
        } else {
            out.append("<a href=\"").append(attr(url)).append('"');
            if (title != null) out.append(" title=\"").append(attr(title)).append('"');
            out.append('>').append(inline(text)).append("</a>");
        }
        return end;
    }

    private static int matching(String s, int open, char o, char c) {
        int depth = 0;
        for (int j = open; j < s.length(); j++) {
            char ch = s.charAt(j);
            if (ch == '\\') {
                j++;
                continue;
            }
            if (ch == '`') {
                int r = count(s, j, '`');
                int e = findRun(s, j + r, '`', r);
                if (e > 0) {
                    j = e + r - 1;
                    continue;
                }
            }
            if (ch == o) depth++;
            else if (ch == c && --depth == 0) return j;
        }
        return -1;
    }

    private static String plain(String s) {
        return s.replaceAll("[*_`~\\[\\]]", "");
    }

    /** **bold**, *italic*, ***both***, __bold__, _italic_, ~~strike~~, ==mark==, ^sup^, ~sub~. */
    private int emphasis(String s, int k, StringBuilder out) {
        char c = s.charAt(k);
        int run = count(s, k, c);
        int n = s.length();
        // the opener may not be followed by a space
        if (k + run >= n || Character.isWhitespace(s.charAt(k + run))) return k;
        // "_" inside a word is not emphasis (snake_case)
        if (c == '_' && k > 0 && Character.isLetterOrDigit(s.charAt(k - 1))) return k;
        String[] tags;
        int use;
        switch (c) {
            case '~':
                if (run >= 2) {
                    use = 2;
                    tags = new String[]{"<del>", "</del>"};
                } else {
                    use = 1;
                    tags = new String[]{"<sub>", "</sub>"};
                }
                break;
            case '=':
                if (run != 2) return k;
                use = 2;
                tags = new String[]{"<mark>", "</mark>"};
                break;
            case '^':
                use = 1;
                tags = new String[]{"<sup>", "</sup>"};
                break;
            default:
                use = Math.min(run, 3);
                tags = use == 3 ? new String[]{"<strong><em>", "</em></strong>"}
                        : use == 2 ? new String[]{"<strong>", "</strong>"} : new String[]{"<em>", "</em>"};
        }
        // the closer: same characters, not preceded by a space
        int j = k + use;
        while (j < n) {
            char ch = s.charAt(j);
            if (ch == '\\') {
                j += 2;
                continue;
            }
            if (ch == '`') {
                int r = count(s, j, '`');
                int e = findRun(s, j + r, '`', r);
                j = e > 0 ? e + r : j + r;
                continue;
            }
            if (ch == c) {
                int r = count(s, j, c);
                boolean leftOk = !Character.isWhitespace(s.charAt(j - 1));
                boolean rightOk = c != '_' || j + r >= n || !Character.isLetterOrDigit(s.charAt(j + r));
                if (leftOk && rightOk && r >= use && j > k + use) {
                    if (c == '~' && use == 1 && r != 1) {
                        j += r;
                        continue;
                    }
                    String inner = s.substring(k + use, j);
                    if ((c == '^' || (c == '~' && use == 1)) && inner.contains(" ")) return k;
                    out.append(tags[0]).append(inline(inner)).append(tags[1]);
                    return j + use;
                }
                j += r;
                continue;
            }
            j++;
        }
        return k;
    }

    // ------------------------------------------------------------------ escaping

    static String esc(String s) {
        StringBuilder b = new StringBuilder(s.length());
        for (int k = 0; k < s.length(); k++) {
            char c = s.charAt(k);
            switch (c) {
                case '&': b.append("&amp;"); break;
                case '<': b.append("&lt;"); break;
                case '>': b.append("&gt;"); break;
                case '"': b.append("&quot;"); break;
                default: b.append(c);
            }
        }
        return b.toString();
    }

    private static String attr(String s) {
        return esc(s == null ? "" : s);
    }
}
