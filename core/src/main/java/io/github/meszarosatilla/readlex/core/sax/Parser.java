package io.github.meszarosatilla.readlex.core.sax;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A small well-formedness-checking XML parser with SAX-like events. External entities and DTDs are
 * never loaded; simple entities of the internal DTD subset are known, but not expanded recursively.
 */
public final class Parser {
    private final String s;
    private final int n;
    private final DefaultHandler h;
    private int p;
    private final Map<String, String> entities = new HashMap<>();
    private final List<String> open = new ArrayList<>();

    private Parser(String s, DefaultHandler h) {
        this.s = s;
        this.n = s.length();
        this.h = h;
        entities.put("amp", "&");
        entities.put("lt", "<");
        entities.put("gt", ">");
        entities.put("quot", "\"");
        entities.put("apos", "'");
    }

    public static void parse(String xml, DefaultHandler h) throws IOException {
        new Parser(xml, h).run();
    }

    private IOException bad(String what) {
        return new IOException("XML: " + what + " at " + p);
    }

    private int find(String what, String error) throws IOException {
        int i = s.indexOf(what, p);
        if (i < 0) throw bad(error);
        return i;
    }

    private void run() throws IOException {
        boolean root = false;
        while (p < n) {
            if (s.charAt(p) != '<') {
                int e = s.indexOf('<', p);
                if (e < 0) e = n;
                if (open.isEmpty()) {
                    if (!s.substring(p, e).trim().isEmpty()) throw bad("text outside the root element");
                } else text(p, e);
                p = e;
            } else if (s.startsWith("<!--", p)) {
                p += 4;
                p = find("-->", "open comment") + 3;
            } else if (s.startsWith("<![CDATA[", p)) {
                int a = p + 9;
                int e = find("]]>", "open CDATA");
                emit(s.substring(a, e).replace("\r\n", "\n"));
                p = e + 3;
            } else if (s.startsWith("<?", p)) {
                p = find("?>", "open instruction") + 2;
            } else if (s.startsWith("<!DOCTYPE", p)) {
                doctype();
            } else if (s.startsWith("</", p)) {
                int e = find(">", "open end tag");
                String q = s.substring(p + 2, e).trim();
                if (open.isEmpty() || !open.remove(open.size() - 1).equals(q)) throw bad("end tag " + q);
                p = e + 1;
                h.endElement("", local(q), q);
            } else {
                if (open.isEmpty() && root) throw bad("second root element");
                root = true;
                element();
            }
        }
        if (!open.isEmpty() || !root) throw bad("unexpected end");
    }

    private static String local(String q) {
        return q.substring(q.indexOf(':') + 1);
    }

    private static boolean space(char c) {
        return c == ' ' || c == '\n' || c == '\t' || c == '\r';
    }

    private void skipSpace() {
        while (p < n && space(s.charAt(p))) p++;
    }

    private String name() throws IOException {
        int a = p;
        while (p < n) {
            char c = s.charAt(p);
            if (space(c) || c == '=' || c == '>' || c == '/' || c == '<' || c == '"' || c == '\'') break;
            p++;
        }
        if (p == a) throw bad("name expected");
        return s.substring(a, p);
    }

    private void element() throws IOException {
        p++;
        String q = name();
        Attributes at = new Attributes();
        while (true) {
            skipSpace();
            if (p >= n) throw bad("open tag");
            char c = s.charAt(p);
            if (c == '>') {
                p++;
                open.add(q);
                h.startElement("", local(q), q, at);
                return;
            }
            if (c == '/') {
                if (p + 1 >= n || s.charAt(p + 1) != '>') throw bad("tag");
                p += 2;
                h.startElement("", local(q), q, at);
                h.endElement("", local(q), q);
                return;
            }
            String a = name();
            skipSpace();
            if (p >= n || s.charAt(p) != '=') throw bad("attribute value");
            p++;
            skipSpace();
            char quote = p < n ? s.charAt(p) : 0;
            if (quote != '"' && quote != '\'') throw bad("attribute quote");
            int e = s.indexOf(quote, p + 1);
            if (e < 0) throw bad("open attribute");
            String v = s.substring(p + 1, e).replace("\r\n", " ").replace('\n', ' ').replace('\t', ' ').replace('\r', ' ');
            // namespace declarations are not reported as attributes (as by a namespace-aware parser)
            if (!a.equals("xmlns") && !a.startsWith("xmlns:")) at.add(a, v.indexOf('&') < 0 ? v : expand(v));
            p = e + 1;
        }
    }

    private void doctype() throws IOException {
        int sub = -1;
        char quote = 0;
        for (int i = p; i < n; i++) {
            char c = s.charAt(i);
            if (quote != 0) {
                if (c == quote) quote = 0;
            } else if (s.startsWith("<!--", i)) {
                int e = s.indexOf("-->", i);
                if (e < 0) break;
                i = e + 2;
            } else if (c == '"' || c == '\'') quote = c;
            else if (c == '[' && sub < 0) sub = i;
            else if (c == ']' && sub >= 0) {
                declarations(s.substring(sub + 1, i));
                sub = -2;
            } else if (c == '>' && sub < 0) {
                p = i + 1;
                return;
            }
        }
        throw bad("open DOCTYPE");
    }

    private void declarations(String d) {
        int i = 0;
        while ((i = d.indexOf("<!ENTITY", i)) >= 0) {
            int e = d.indexOf('>', i);
            if (e < 0) return;
            String body = d.substring(i + 8, e).trim();
            int sp = 0;
            while (sp < body.length() && !space(body.charAt(sp))) sp++;
            String key = body.substring(0, sp), v = body.substring(sp).trim();
            if (v.length() >= 2 && (v.charAt(0) == '"' || v.charAt(0) == '\'') && v.charAt(v.length() - 1) == v.charAt(0)
                    && !entities.containsKey(key))
                entities.put(key, expand(v.substring(1, v.length() - 1)));
            i = e;
        }
    }

    private void text(int a, int b) {
        String t = s.substring(a, b);
        if (t.indexOf('\r') >= 0) t = t.replace("\r\n", "\n").replace('\r', '\n');
        emit(t.indexOf('&') < 0 ? t : expand(t));
    }

    private void emit(String t) {
        if (!t.isEmpty() && !open.isEmpty()) h.characters(t.toCharArray(), 0, t.length());
    }

    private String expand(String t) {
        StringBuilder sb = new StringBuilder();
        int i = 0;
        while (i < t.length()) {
            char c = t.charAt(i);
            int e = c == '&' ? t.indexOf(';', i) : -1;
            if (e < 0 || e - i > 40) {
                sb.append(c);
                i++;
                continue;
            }
            String k = t.substring(i + 1, e);
            String v = null;
            if (k.startsWith("#")) {
                try {
                    int cp = k.startsWith("#x") ? Integer.parseInt(k.substring(2), 16) : Integer.parseInt(k.substring(1));
                    if (cp > 0 && cp <= 0x10FFFF) v = new String(Character.toChars(cp));
                } catch (NumberFormatException ignored) {
                    // left as it is
                }
            } else {
                v = entities.get(k);
                // HTML entities in files without a DTD (&nbsp;): understood rather than refused
                if (v == null) v = io.github.meszarosatilla.readlex.core.Text.unescape("&" + k + ";");
            }
            sb.append(v == null ? t.substring(i, e + 1) : v);
            i = e + 1;
        }
        return sb.toString();
    }
}
