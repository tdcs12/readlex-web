package io.github.meszarosatilla.readlex.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Rule-based English base forms ("walked" → "walk", "stopping" → "stop", "cities" → "city").
 * Irregular and ambiguous forms come from the dictionary's own form table; these rules only
 * cover the regular rest. tools/build_dict.py has an exact copy of {@link #candidates}: the form
 * table only stores a form when the first candidate found in the dictionary would be wrong.
 */
public final class Lemma {

    private Lemma() {
    }

    /** Dictionary key of a word: lower case, typographic apostrophe → ASCII. */
    public static String key(String word) {
        return key(word, "en");
    }

    /**
     * Dictionary key in a language. Latin: without macrons and breves (books rarely print them).
     * Russian: without stress marks, ё as е (books rarely print either; й keeps its breve).
     */
    public static String key(String word, String lang) {
        if (word == null) return "";
        String s = word.trim().toLowerCase(Locale.ROOT)
                .replace('’', '\'').replace('‘', '\'').replace('ʼ', '\'')
                .replace('‐', '-').replace('‑', '-');
        if ("la".equals(lang)) {
            s = io.github.meszarosatilla.readlex.web.Jdk.normalize(s, "NFD").replace("\u0304", "").replace("\u0306", "");
            s = io.github.meszarosatilla.readlex.web.Jdk.normalize(s, "NFC");
        } else if ("ru".equals(lang)) {
            s = io.github.meszarosatilla.readlex.web.Jdk.normalize(s, "NFD")
                    .replace("\u0301", "").replace("\u0300", "").replace("\u0308", "");
            s = io.github.meszarosatilla.readlex.web.Jdk.normalize(s, "NFC");
        }
        return s;
    }

    /** Possible base forms of a (lower-case) word, most likely first. Never contains the word itself. */
    public static List<String> candidates(String w) {
        List<String> out = new ArrayList<>();
        int n = w.length();
        if (w.endsWith("'s")) add(out, w, w.substring(0, n - 2));
        if (w.endsWith("s'")) add(out, w, w.substring(0, n - 1));
        if (w.endsWith("ies") && n > 4) add(out, w, w.substring(0, n - 3) + "y");
        if (w.endsWith("ves") && n > 4) {
            add(out, w, w.substring(0, n - 3) + "f");
            add(out, w, w.substring(0, n - 3) + "fe");
        }
        if (w.endsWith("es") && n > 3) add(out, w, w.substring(0, n - 2));
        if (w.endsWith("s") && !w.endsWith("ss") && n > 3) add(out, w, w.substring(0, n - 1));
        if (w.endsWith("ied") && n > 4) add(out, w, w.substring(0, n - 3) + "y");
        if (w.endsWith("ed") && n > 3) {
            add(out, w, w.substring(0, n - 2));
            add(out, w, w.substring(0, n - 1));
            if (n > 4 && w.charAt(n - 3) == w.charAt(n - 4)) add(out, w, w.substring(0, n - 3));
        }
        if (w.endsWith("ing") && n > 4) {
            String s = w.substring(0, n - 3);
            add(out, w, s);
            add(out, w, s + "e");
            int m = s.length();
            if (m > 2 && s.charAt(m - 1) == s.charAt(m - 2)) add(out, w, s.substring(0, m - 1));
            if (s.endsWith("y")) add(out, w, s.substring(0, m - 1) + "ie");
        }
        if (w.endsWith("ier") && n > 4) add(out, w, w.substring(0, n - 3) + "y");
        if (w.endsWith("iest") && n > 5) add(out, w, w.substring(0, n - 4) + "y");
        if (w.endsWith("er") && n > 3) {
            add(out, w, w.substring(0, n - 2));
            add(out, w, w.substring(0, n - 1));
            if (n > 4 && w.charAt(n - 3) == w.charAt(n - 4)) add(out, w, w.substring(0, n - 3));
        }
        if (w.endsWith("est") && n > 4) {
            add(out, w, w.substring(0, n - 3));
            add(out, w, w.substring(0, n - 2));
            if (n > 5 && w.charAt(n - 4) == w.charAt(n - 5)) add(out, w, w.substring(0, n - 4));
        }
        if (w.endsWith("ily") && n > 4) add(out, w, w.substring(0, n - 3) + "y");
        if (w.endsWith("ly") && n > 4) add(out, w, w.substring(0, n - 2));
        return out;
    }

    private static void add(List<String> out, String w, String c) {
        if (c.length() >= 2 && !c.equals(w) && !out.contains(c)) out.add(c);
    }
}
