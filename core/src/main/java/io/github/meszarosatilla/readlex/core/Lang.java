package io.github.meszarosatilla.readlex.core;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Lightweight stop-word based language detection and language-specific text fixes. */
public final class Lang {

    private Lang() {
    }

    private static final Map<String, Set<String>> STOP = new LinkedHashMap<>();

    private static void add(String lang, String words) {
        Set<String> s = new HashSet<>();
        for (String w : words.split(" ")) s.add(w);
        STOP.put(lang, s);
    }

    static {
        add("en", "the and of to in is that was he it for with his as had you not be her on at by which this but from they she have");
        add("hu", "a az és hogy nem is egy meg de már csak van volt mint még ha el azt ez mert mi ki fel sem vagy én aki amely pedig mindig");
        add("de", "der die und in den von zu das mit sich des auf für ist im dem nicht ein eine als auch es an er hat aus bei sie nach wird");
        add("fr", "de la le et les des en un du une que est pour qui dans il au pas ne sur se plus par je avec ce elle mais sont nous");
        add("es", "de la que el en y los se del las un por con no una su para es al lo como más pero sus le ya este sí");
        add("it", "di e il la che è per un in del non una si da con gli della al ma sono come lo anche ha più nel questo");
        add("pt", "de o que e do da em um para é com não uma os no se na por mais as dos como mas ao ele das à seu sua");
        add("nl", "de en het van een in is dat op te zijn met voor niet die er aan ook als bij maar om hij door ze was nog wat naar dan");
        add("pl", "i w nie się na z do to że jest o jak co ale po tak za od go już tym czy był jego przez mnie by może dla");
        add("cs", "a se na v je že to s z o do jako i ale by k jsem pro tak jeho není byl ve po už jsou když co jen od");
        add("sk", "a sa na v je že to s z o do ako i ale by k som pre tak jeho nie bol vo po už sú keď čo len od");
        add("ro", "și de în a la cu nu să pe o că se din un este mai care ce pentru sunt ca lui al sau dar fost el ei au prin");
        add("sv", "och i att det som en på är av för med till den har de inte om ett han men var jag sig från vi så kan man när");
        add("da", "og i at det en til er som på de med han af for ikke der var mig sig men et har om vi min havde ham hun nu");
        add("no", "og i det er til en som på de med han av ikke for der var meg seg men et har om vi min hadde ham hun nå jeg");
        add("fi", "ja on ei se että oli hän en ole mutta niin kun joka myös sen tai kuin vain jo mitä minä nyt olen hänen sitä ovat kaikki tämä");
        add("hr", "i je u se na da su za od a s ne o koji kao iz to što ali sam bio će po do ga mi smo li bi ili");
        add("sl", "in je v se na da so za od a s ne o ki kot iz to ali sem bil bo po do ga mi smo bi pa tudi");
        add("ru", "и в не на я что он с как а то это все она так его но ты к у же вы за бы по только ее мне было вот");
        add("uk", "і в не на що з я та як він до це у а але так все від вона його ти за ми вже був була щоб коли тільки");
        add("bg", "и на да се в е за не от с че по а си като но той тя са до ще това му ми беше бе след още когато");
        add("el", "και το να η της του την ο με που τα σε για δεν οι των τον από στο είναι θα τη στην ένα μια τις αλλά ότι");
        add("tr", "bir ve bu da de için ile ne çok ama o gibi daha var ben sen en kadar mi sonra her şey olan değil");
    }

    /** Letters that are characteristic of one language (each occurrence adds half a point). */
    private static final Map<String, String> CHARS = new HashMap<>();

    static {
        CHARS.put("hu", "őű");
        CHARS.put("cs", "ěřů");
        CHARS.put("sk", "ľĺŕô");
        CHARS.put("pl", "łąęśćźż");
        CHARS.put("ro", "ăîșțşţ");
        CHARS.put("de", "ß");
        CHARS.put("fr", "çèêœë");
        CHARS.put("es", "ñ¿¡");
        CHARS.put("pt", "ãõ");
        CHARS.put("sv", "å");
        CHARS.put("da", "æø");
        CHARS.put("tr", "ğış");
        CHARS.put("uk", "іїєґ");
        CHARS.put("bg", "ъ");
    }

    /** Returns a two-letter language code, or {@code fallback} when the text is too short. */
    public static String detect(CharSequence text, String fallback) {
        Map<String, Integer> score = new HashMap<>();
        int lim0 = Math.min(text.length(), 60_000);
        Map<String, Integer> charHits = new HashMap<>();
        for (int i = 0; i < lim0; i++) {
            char c = Character.toLowerCase(text.charAt(i));
            if (c < 0xC0) continue;
            for (Map.Entry<String, String> e : CHARS.entrySet())
                if (e.getValue().indexOf(c) >= 0) charHits.merge(e.getKey(), 1, Integer::sum);
        }
        int words = 0;
        StringBuilder w = new StringBuilder();
        int n = Math.min(text.length(), 60_000);
        for (int i = 0; i <= n; i++) {
            char c = i < n ? text.charAt(i) : ' ';
            if (Character.isLetter(c)) {
                w.append(Character.toLowerCase(c));
                continue;
            }
            if (w.length() > 0) {
                String word = w.toString();
                w.setLength(0);
                words++;
                for (Map.Entry<String, Set<String>> e : STOP.entrySet()) {
                    if (e.getValue().contains(word)) score.merge(e.getKey(), 1, Integer::sum);
                }
            }
        }
        for (Map.Entry<String, Integer> e : charHits.entrySet()) {
            if (score.containsKey(e.getKey()) || e.getValue() > 20) score.merge(e.getKey(), e.getValue() / 2, Integer::sum);
        }
        String best = null;
        int bestScore = 0;
        for (Map.Entry<String, Integer> e : score.entrySet()) {
            if (e.getValue() > bestScore) {
                bestScore = e.getValue();
                best = e.getKey();
            }
        }
        if (best == null || bestScore < 3 || bestScore < words / 40) return fallback;
        // Disambiguate close relatives by characteristic letters.
        String s = text.subSequence(0, n).toString();
        if (best.equals("cs") || best.equals("sk")) {
            int sk = count(s, "äľĺŕô"), cs = count(s, "ěřů");
            best = sk > cs ? "sk" : "cs";
        }
        if (best.equals("ru") || best.equals("uk") || best.equals("bg")) {
            if (count(s, "іїєґ") > 5) best = "uk";
        }
        return best;
    }

    private static int count(String s, String chars) {
        int c = 0;
        for (int i = 0; i < s.length(); i++) if (chars.indexOf(Character.toLowerCase(s.charAt(i))) >= 0) c++;
        return c;
    }

    /** Sample of the book's text for detection. */
    public static String sample(Book book) {
        StringBuilder sb = new StringBuilder();
        book.forEachBlock(b -> {
            if (b.kind != Book.Kind.PARA || sb.length() > 60_000) return;
            sb.append(b.text()).append('\n');
        });
        return sb.toString();
    }

    /**
     * Old Hungarian texts often use õ/û (Latin-1) or ô instead of ő/ű.
     * Returns the number of replaced characters.
     */
    public static int fixHungarian(Book book) {
        int[] wr = {0, 0};
        book.forEachBlock(b -> {
            for (Book.Run r : b.runs) {
                String t = r.text;
                for (int i = 0; i < t.length(); i++) {
                    char c = t.charAt(i);
                    if ("õûôũÕÛÔŨ".indexOf(c) >= 0) wr[0]++;
                    else if ("őűŐŰ".indexOf(c) >= 0) wr[1]++;
                }
            }
        });
        int wrong = wr[0], right = wr[1];
        if (wrong == 0 || right > wrong) return 0;
        book.forEachBlock(b -> {
            for (Book.Run r : b.runs) r.text = fixHu(r.text);
        });
        if (book.title != null) book.title = fixHu(book.title);
        if (book.author != null) book.author = fixHu(book.author);
        return wrong;
    }

    static String fixHu(String t) {
        StringBuilder sb = null;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i), r;
            switch (c) {
                case 'õ': case 'ô': r = 'ő'; break;
                case 'û': case 'ũ': r = 'ű'; break;
                case 'Õ': case 'Ô': r = 'Ő'; break;
                case 'Û': case 'Ũ': r = 'Ű'; break;
                default: r = c;
            }
            if (r != c) {
                if (sb == null) sb = new StringBuilder(t);
                sb.setCharAt(i, r);
            }
        }
        return sb == null ? t : sb.toString();
    }

    /** Language name for display, in the given UI locale. */
    public static String displayName(String code, Locale ui) {
        if (code == null) return "";
        Locale l = Locale.forLanguageTag(code);
        String s = l.getDisplayLanguage(ui);
        if (s.isEmpty()) return code;
        return s.substring(0, 1).toUpperCase(ui) + s.substring(1);
    }
}
