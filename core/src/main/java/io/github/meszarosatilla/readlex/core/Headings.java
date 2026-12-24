package io.github.meszarosatilla.readlex.core;

import io.github.meszarosatilla.readlex.core.Book.Block;
import io.github.meszarosatilla.readlex.core.Book.Kind;
import io.github.meszarosatilla.readlex.core.Book.Run;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Recognizes chapter and part headings in documents that have no real heading markup
 * (plain text, or word processor files formatted by hand).
 */
public final class Headings {

    private Headings() {
    }

    static final String CHAPTER = "(?:chapter|chap\\.|fejezet|kapitel|chapitre|cap[ií]tulo|capitolo|capitolul"
            + "|hoofdstuk|rozdzia[łl]|kapitola|глава|розділ|κεφάλαιο|b[öo]l[üu]m|kapittel|luku|poglavlje)";
    static final String PART = "(?:part|book|volume|r[ée]sz|k[öo]nyv|k[öo]tet|teil|buch|band|partie|livre|tome"
            + "|parte|libro|tomo|deel|boek|cz[ęe][śs][ćc]|ksi[ęe]ga|tom|[čc][áa]st|kniha|d[íi]l|[čc]as[ťt]"
            + "|zv[äa]zok|partea|cartea|volumul|часть|книга|частина)";
    static final String SPECIAL = "(?:prologue|prol[óo]gus|epilogue|epil[óo]gus|el[őo]sz[óo]|ut[óo]sz[óo]"
            + "|bevezet[ée]s|bevezet[őo]|z[áa]r[óo]sz[óo]|aj[áa]nl[áa]s|introduction|preface|foreword|afterword"
            + "|epilog|prolog|vorwort|nachwort|einleitung|pr[ée]face|avant-propos|[ée]pilogue|pr[óo]logo"
            + "|ep[íi]logo|prefacio|introducci[óo]n|prefazione|introduzione|voorwoord|nawoord|proloog|epiloog"
            + "|przedmowa|wst[ęe]p|pos[łl]owie|p[řr]edmluva|[úu]vod|doslov|prefa[țţ][ăa]|interlude|appendix"
            + "|f[üu]ggel[ée]k|anhang|annexe|ap[ée]ndice|appendice|bijlage|aneks|p[řr][íi]loha|пролог|эпилог"
            + "|предисловие|послесловие|вступление)";
    static final String NUM = "(?:\\d{1,4}|[IVXLCDM]{1,8}|[ivxlcdm]{1,8})";
    static final String WORDNUM = "(?:" + NUM + "|\\p{L}{1,14}(?:[- ]\\p{L}{1,14})?)";
    static final String HU_ORD = "(?:els[őo]|utols[óo]|\\p{L}{0,16}dik)";
    static final String TAIL = "(?:\\s*[.:–—-]\\s*.{0,80})?";

    private static final int F = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
    static final String NL = "(?!\\p{L})";
    static final Pattern P_PART_A = Pattern.compile("^" + PART + NL + "\\s+" + WORDNUM + "\\.?" + TAIL + "$", F);
    static final Pattern P_CHAP_A = Pattern.compile("^" + CHAPTER + NL + "\\s*" + WORDNUM + "?\\.?" + TAIL + "$", F);
    static final Pattern P_PART_B = Pattern.compile("^" + NUM + "\\.?\\s*" + PART + NL + "\\.?" + TAIL + "$", F);
    static final Pattern P_CHAP_B = Pattern.compile("^" + NUM + "\\.?\\s*" + CHAPTER + NL + "\\.?" + TAIL + "$", F);
    static final Pattern P_PART_C = Pattern.compile("^" + HU_ORD + "\\s+" + PART + NL + "\\.?" + TAIL + "$", F);
    static final Pattern P_CHAP_C = Pattern.compile("^" + HU_ORD + "\\s+" + CHAPTER + NL + "\\.?" + TAIL + "$", F);
    static final Pattern P_SPECIAL = Pattern.compile("^" + SPECIAL + NL + "\\.?" + TAIL + "$", F);
    static final Pattern P_NUM = Pattern.compile("^(" + NUM + ")\\.?$");
    static final Pattern P_NUM_TITLE = Pattern.compile("^(" + NUM + ")[.)]?\\s+[\\p{Lu}„\"«].{0,70}$");
    static final Pattern P_LABEL_ONLY = Pattern.compile("^(?:" + CHAPTER + "|" + PART + ")" + NL + "\\s*" + WORDNUM
            + "?\\.?$|^" + NUM + "\\.?\\s*(?:" + CHAPTER + "|" + PART + ")\\.?$|^" + HU_ORD + "\\s+(?:"
            + CHAPTER + "|" + PART + ")\\.?$|^" + NUM + "\\.?$|^" + SPECIAL + "\\.?$", F);
    static final Pattern P_SCENE = Pattern.compile("^[*#~§•·◊◆♦❖✱✦=_\\-–—. ]{1,30}$");

    static final int T_NONE = 0, T_PART = 1, T_CHAPTER = 2, T_NUM = 3, T_NUM_TITLE = 4;

    static int classify(String t) {
        if (t.length() > 90) return T_NONE;
        if (P_PART_A.matcher(t).matches() || P_PART_B.matcher(t).matches() || P_PART_C.matcher(t).matches())
            return T_PART;
        if (P_CHAP_A.matcher(t).matches() || P_CHAP_B.matcher(t).matches() || P_CHAP_C.matcher(t).matches()
                || P_SPECIAL.matcher(t).matches())
            return T_CHAPTER;
        if (P_NUM.matcher(t).matches()) return T_NUM;
        if (P_NUM_TITLE.matcher(t).matches()) return T_NUM_TITLE;
        return T_NONE;
    }

    /** True for lines like "* * *" or "#" used as scene separators. */
    public static boolean isSceneBreak(String t) {
        if (t.isEmpty() || t.length() > 30) return false;
        if (!P_SCENE.matcher(t).matches()) return false;
        // must contain at least one symbol other than '.' / '-' alone ("..." or "-" are not breaks)
        String s = t.replace(" ", "");
        if (s.matches("[.]{1,2}") || s.matches("[-–—]")) return false;
        return true;
    }

    static int parseNum(String t) {
        Matcher m = Pattern.compile("(\\d{1,4})").matcher(t);
        if (m.find()) return Integer.parseInt(m.group(1));
        Matcher r = Pattern.compile("\\b([IVXLCDMivxlcdm]{1,8})\\b").matcher(t);
        while (r.find()) {
            int v = roman(r.group(1).toUpperCase());
            if (v > 0) return v;
        }
        return -1;
    }

    static int roman(String s) {
        int total = 0, prev = 0;
        for (int i = s.length() - 1; i >= 0; i--) {
            int v;
            switch (s.charAt(i)) {
                case 'I': v = 1; break;
                case 'V': v = 5; break;
                case 'X': v = 10; break;
                case 'L': v = 50; break;
                case 'C': v = 100; break;
                case 'D': v = 500; break;
                case 'M': v = 1000; break;
                default: return -1;
            }
            if (v < prev) total -= v;
            else {
                total += v;
                prev = v;
            }
        }
        return total;
    }

    private static boolean sequential(List<Block> blocks) {
        if (blocks.size() < 3) return false;
        int ok = 0, pairs = 0, prev = -1;
        for (Block b : blocks) {
            int n = parseNum(b.text());
            if (n < 0) return false;
            if (prev >= 0) {
                pairs++;
                if (n == prev + 1 || n == 1) ok++;
            }
            prev = n;
        }
        return ok * 10 >= pairs * 6;
    }

    /**
     * Converts paragraphs that look like headings into headings.
     * @param plainText true for TXT input (uses blank-line context)
     */
    public static void infer(Book book, boolean plainText) {
        if (book.hasRealHeadings && book.headingCount() >= 1) return;
        List<Block> paras = new ArrayList<>();
        for (Block b : book.blocks) if (b.kind == Kind.PARA) paras.add(b);
        if (paras.isEmpty()) return;

        List<Block> parts = new ArrayList<>(), chapters = new ArrayList<>(),
                nums = new ArrayList<>(), numTitles = new ArrayList<>();
        for (Block b : paras) {
            if (b.style == Book.ST_LIST || b.style == Book.ST_QUOTE) continue;
            String t = b.text();
            if (t.isEmpty() || t.length() > 90) continue;
            boolean isolated = !plainText || (b.blankBefore >= 1 && b.blankAfter >= 1);
            boolean emphasized = b.allBold() || b.align == Book.AL_CENTER;
            switch (classify(t)) {
                case T_PART:
                    if (isolated || emphasized) parts.add(b);
                    break;
                case T_CHAPTER:
                    if (isolated || emphasized || plainText) chapters.add(b);
                    break;
                case T_NUM:
                    // bare numbers: isolated lines, or (no blank lines at all) short lines checked for sequence below
                    if (isolated || plainText) nums.add(b);
                    break;
                case T_NUM_TITLE:
                    if (plainText ? (b.blankBefore >= 1 && b.blankAfter >= 1 && !t.endsWith("."))
                            : emphasized)
                        numTitles.add(b);
                    break;
                default:
            }
        }
        List<Block> accepted = new ArrayList<>(chapters);
        if (sequential(nums)) accepted.addAll(nums);
        if (sequential(numTitles)) accepted.addAll(numTitles);

        if (accepted.isEmpty() && parts.isEmpty()) {
            // Fallback: emphasized (bold or isolated) short lines used as titles.
            List<Block> styled = new ArrayList<>();
            for (Block b : paras) {
                String t = b.text();
                if (t.isEmpty() || t.length() > 70 || b.style == Book.ST_LIST) continue;
                char last = t.charAt(t.length() - 1);
                if (last == '.' || last == ',' || last == ';' || last == ':') continue;
                if (!Character.isUpperCase(t.codePointAt(0)) && !Character.isDigit(t.charAt(0))) continue;
                boolean ok = plainText ? (b.blankBefore >= 2 && b.blankAfter >= 1)
                        : (b.allBold() || (b.align == Book.AL_CENTER && t.length() <= 50));
                if (ok) styled.add(b);
            }
            if (styled.size() >= 2 && styled.size() * 8 <= paras.size()) accepted.addAll(styled);
        }
        if (accepted.isEmpty() && parts.isEmpty()) return;

        int chapterLevel = parts.isEmpty() ? 1 : 2;
        for (Block b : parts) {
            b.kind = Kind.HEADING;
            b.level = 1;
        }
        for (Block b : accepted) {
            b.kind = Kind.HEADING;
            b.level = chapterLevel;
        }
        mergeSubtitles(book, plainText);
    }

    /** "CHAPTER I" followed by a short title line becomes one heading. */
    private static void mergeSubtitles(Book book, boolean plainText) {
        List<Block> bl = book.blocks;
        for (int i = 0; i + 1 < bl.size(); i++) {
            Block h = bl.get(i);
            if (h.kind != Kind.HEADING) continue;
            if (!P_LABEL_ONLY.matcher(h.text()).matches()) continue;
            Block n = bl.get(i + 1);
            if (n.kind != Kind.PARA) continue;
            String t = n.text();
            if (t.isEmpty() || t.length() > 70) continue;
            char last = t.charAt(t.length() - 1);
            if (last == '.' || last == ',' || last == ';' || last == ':') continue;
            if (classify(t) != T_NONE) continue;
            if ("–—-„\"'«»‚“".indexOf(t.charAt(0)) >= 0 || t.endsWith("?") || t.endsWith("!")) continue;
            if (!Character.isUpperCase(t.codePointAt(0)) && !Character.isDigit(t.charAt(0))) continue;
            Block after = i + 2 < bl.size() ? bl.get(i + 2) : null;
            boolean nextLong = after == null || after.kind != Kind.PARA || after.text().length() > 100;
            boolean ok = plainText
                    ? (n.blankBefore <= 2 && n.blankAfter >= 1) || (n.blankBefore == 0 && n.blankAfter == 0 && nextLong)
                    : (n.allBold() || n.align == Book.AL_CENTER);
            if (!ok) continue;
            h.runs.add(new Run("\n", 0));
            for (Run r : n.runs) h.runs.add(new Run(r.text, 0));
            bl.remove(i + 1);
        }
    }
}
