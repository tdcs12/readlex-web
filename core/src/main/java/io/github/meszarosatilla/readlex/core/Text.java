package io.github.meszarosatilla.readlex.core;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** Text decoding helpers: charset detection and HTML entities. */
public final class Text {

    private Text() {
    }

    /** Result of decoding bytes to text. */
    public static final class Decoded {
        public final String text;
        public final String charset;

        Decoded(String text, String charset) {
            this.text = text;
            this.charset = charset;
        }
    }

    public static Charset charset(String name) {
        if (name == null) return null;
        try {
            return io.github.meszarosatilla.readlex.web.WebCharset.find(name.trim());
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Decodes text bytes. {@code forced} is a charset name or null/"auto" for detection;
     * {@code prefLang} (two-letter code) breaks ties between Central/Western European code pages.
     */
    public static Decoded decode(byte[] data, String forced, String prefLang) {
        if (data == null) data = new byte[0];
        if (forced != null && !forced.isEmpty() && !"auto".equalsIgnoreCase(forced)) {
            Charset cs = charset(forced);
            if (cs != null) return new Decoded(stripBom(new String(data, cs)), cs.name());
        }
        String cs = detect(data, prefLang);
        return new Decoded(stripBom(new String(data, charset(cs))), cs);
    }

    static String stripBom(String s) {
        return s.startsWith("﻿") ? s.substring(1) : s;
    }

    public static String detect(byte[] d, String prefLang) {
        int n = d.length;
        if (n >= 3 && (d[0] & 0xFF) == 0xEF && (d[1] & 0xFF) == 0xBB && (d[2] & 0xFF) == 0xBF) return "UTF-8";
        if (n >= 2 && (d[0] & 0xFF) == 0xFF && (d[1] & 0xFF) == 0xFE) return "UTF-16LE";
        if (n >= 2 && (d[0] & 0xFF) == 0xFE && (d[1] & 0xFF) == 0xFF) return "UTF-16BE";
        // UTF-16 without BOM: many zero bytes on one side
        int lim = Math.min(n, 4096), zEven = 0, zOdd = 0;
        for (int i = 0; i < lim; i++) if (d[i] == 0) { if ((i & 1) == 0) zEven++; else zOdd++; }
        if (lim > 16) {
            if (zOdd > lim / 5 && zEven < lim / 50) return "UTF-16LE";
            if (zEven > lim / 5 && zOdd < lim / 50) return "UTF-16BE";
        }
        boolean high = false;
        for (byte b : d) if (b < 0) { high = true; break; }
        if (!high) return "UTF-8";
        if (isUtf8(d)) return "UTF-8";
        return detectSingleByte(d, prefLang);
    }

    static boolean isUtf8(byte[] d) {
        try {
            StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(d));
            return true;
        } catch (CharacterCodingException e) {
            // tolerate a truncated last character
            int cut = Math.max(0, d.length - 3);
            for (int i = d.length - 1; i >= cut; i--) {
                if ((d[i] & 0xC0) == 0xC0) {
                    try {
                        StandardCharsets.UTF_8.newDecoder()
                                .onMalformedInput(CodingErrorAction.REPORT)
                                .decode(ByteBuffer.wrap(d, 0, i));
                        return true;
                    } catch (CharacterCodingException e2) {
                        return false;
                    }
                }
            }
            return false;
        }
    }

    private static final String COMMON_LATIN =
            "áéíóöőúüűÁÉÍÓÖŐÚÜŰäßÄàâæçèêëîïôœùûÿÀÂÆÇÈÊËÎÏÔŒÙÛŸñÑ¿¡ìòÌÒãõÃÕ"
            + "ąćęłńśźżĄĆĘŁŃŚŹŻčďěňřšťůýžČĎĚŇŘŠŤŮÝŽľĺŕĽĹŔăîșțşţĂÎȘȚŞŢåøÅØ"
            + "–—„“”‘’…«»";

    static String detectSingleByte(byte[] d, String prefLang) {
        // Cyrillic / Greek: almost every letter is a high byte
        int lim = Math.min(d.length, 200_000);
        int hi = 0, asciiLetters = 0;
        for (int i = 0; i < lim; i++) {
            int b = d[i] & 0xFF;
            if (b >= 0x80) hi++;
            else if ((b >= 'a' && b <= 'z') || (b >= 'A' && b <= 'Z')) asciiLetters++;
        }
        if (hi > asciiLetters) {
            String best = "windows-1251";
            int bestScore = -1;
            for (String cs : new String[]{"windows-1251", "KOI8-R", "IBM866", "windows-1253", "ISO-8859-5"}) {
                Charset c = charset(cs);
                if (c == null) continue;
                String s = new String(d, 0, lim, c);
                int score = 0;
                for (int i = 0; i < s.length(); i++) {
                    char ch = s.charAt(i);
                    if ((ch >= 'а' && ch <= 'я') || ch == 'і' || ch == 'ї' || ch == 'є') score += 2;
                    else if (ch >= 'α' && ch <= 'ω') score += 2;
                    else if (Character.isLetter(ch) && Character.isLowerCase(ch)) score++;
                }
                if (score > bestScore) {
                    bestScore = score;
                    best = cs;
                }
            }
            return best;
        }
        String lang = prefLang == null ? "" : prefLang.toLowerCase(Locale.ROOT);
        boolean central = lang.equals("hu") || lang.equals("pl") || lang.equals("cs") || lang.equals("sk")
                || lang.equals("ro") || lang.equals("hr") || lang.equals("sl") || lang.equals("sr")
                || lang.equals("bs");
        String[] cands = central
                ? new String[]{"windows-1250", "windows-1252", "ISO-8859-2", "IBM852", "IBM850"}
                : new String[]{"windows-1252", "windows-1250", "ISO-8859-2", "IBM850", "IBM852"};
        int[] hist = new int[128];
        for (int i = 0; i < lim; i++) {
            int b = d[i] & 0xFF;
            if (b >= 0x80) hist[b - 0x80]++;
        }
        byte[] highBytes = new byte[128];
        for (int k = 0; k < 128; k++) highBytes[k] = (byte) (0x80 + k);
        String best = cands[0];
        int bestScore = Integer.MIN_VALUE;
        for (String cs : cands) {
            Charset c = charset(cs);
            if (c == null) continue;
            String table = new String(highBytes, c);
            if (table.length() != 128) continue;
            int score = 0;
            for (int k = 0; k < 128; k++) {
                if (hist[k] == 0) continue;
                char ch = table.charAt(k);
                int w;
                if (COMMON_LATIN.indexOf(ch) >= 0) w = 2;
                else if (Character.isLetter(ch) || ch == ' ') w = 0;
                else w = -2;
                score += w * hist[k];
            }
            if (score > bestScore) {
                bestScore = score;
                best = cs;
            }
        }
        return best;
    }

    // ------------------------------------------------------------------ entities

    private static final Map<String, Integer> ENT = new HashMap<>();

    static {
        String all = "apos:27," +
            "AElig:c6,Aacute:c1,Acirc:c2,Agrave:c0,Alpha:391,Aring:c5,Atilde:c3,Auml:c4,Beta:392," +
            "Ccedil:c7,Chi:3a7,Dagger:2021,Delta:394,ETH:d0,Eacute:c9,Ecirc:ca,Egrave:c8,Epsilon:395," +
            "Eta:397,Euml:cb,Gamma:393,Iacute:cd,Icirc:ce,Igrave:cc,Iota:399,Iuml:cf,Kappa:39a," +
            "Lambda:39b,Mu:39c,Ntilde:d1,Nu:39d,OElig:152,Oacute:d3,Ocirc:d4,Ograve:d2,Omega:3a9," +
            "Omicron:39f,Oslash:d8,Otilde:d5,Ouml:d6,Phi:3a6,Pi:3a0,Prime:2033,Psi:3a8,Rho:3a1," +
            "Scaron:160,Sigma:3a3,THORN:de,Tau:3a4,Theta:398,Uacute:da,Ucirc:db,Ugrave:d9,Upsilon:3a5," +
            "Uuml:dc,Xi:39e,Yacute:dd,Yuml:178,Zeta:396,aacute:e1,acirc:e2,acute:b4,aelig:e6,agrave:e0," +
            "alefsym:2135,alpha:3b1,amp:26,and:2227,ang:2220,aring:e5,asymp:2248,atilde:e3,auml:e4," +
            "bdquo:201e,beta:3b2,brvbar:a6,bull:2022,cap:2229,ccedil:e7,cedil:b8,cent:a2,chi:3c7," +
            "circ:2c6,clubs:2663,cong:2245,copy:a9,crarr:21b5,cup:222a,curren:a4,dArr:21d3,dagger:2020," +
            "darr:2193,deg:b0,delta:3b4,diams:2666,divide:f7,eacute:e9,ecirc:ea,egrave:e8,empty:2205," +
            "emsp:2003,ensp:2002,epsilon:3b5,equiv:2261,eta:3b7,eth:f0,euml:eb,euro:20ac,exist:2203," +
            "fnof:192,forall:2200,frac12:bd,frac14:bc,frac34:be,frasl:2044,gamma:3b3,ge:2265,gt:3e," +
            "hArr:21d4,harr:2194,hearts:2665,hellip:2026,iacute:ed,icirc:ee,iexcl:a1,igrave:ec," +
            "image:2111,infin:221e,int:222b,iota:3b9,iquest:bf,isin:2208,iuml:ef,kappa:3ba,lArr:21d0," +
            "lambda:3bb,lang:2329,laquo:ab,larr:2190,lceil:2308,ldquo:201c,le:2264,lfloor:230a," +
            "lowast:2217,loz:25ca,lrm:200e,lsaquo:2039,lsquo:2018,lt:3c,macr:af,mdash:2014,micro:b5," +
            "middot:b7,minus:2212,mu:3bc,nabla:2207,nbsp:a0,ndash:2013,ne:2260,ni:220b,not:ac," +
            "notin:2209,nsub:2284,ntilde:f1,nu:3bd,oacute:f3,ocirc:f4,oelig:153,ograve:f2,oline:203e," +
            "omega:3c9,omicron:3bf,oplus:2295,or:2228,ordf:aa,ordm:ba,oslash:f8,otilde:f5,otimes:2297," +
            "ouml:f6,para:b6,part:2202,permil:2030,perp:22a5,phi:3c6,pi:3c0,piv:3d6,plusmn:b1,pound:a3," +
            "prime:2032,prod:220f,prop:221d,psi:3c8,quot:22,rArr:21d2,radic:221a,rang:232a,raquo:bb," +
            "rarr:2192,rceil:2309,rdquo:201d,real:211c,reg:ae,rfloor:230b,rho:3c1,rlm:200f,rsaquo:203a," +
            "rsquo:2019,sbquo:201a,scaron:161,sdot:22c5,sect:a7,shy:ad,sigma:3c3,sigmaf:3c2,sim:223c," +
            "spades:2660,sub:2282,sube:2286,sum:2211,sup:2283,sup1:b9,sup2:b2,sup3:b3,supe:2287," +
            "szlig:df,tau:3c4,there4:2234,theta:3b8,thetasym:3d1,thinsp:2009,thorn:fe,tilde:2dc," +
            "times:d7,trade:2122,uArr:21d1,uacute:fa,uarr:2191,ucirc:fb,ugrave:f9,uml:a8,upsih:3d2," +
            "upsilon:3c5,uuml:fc,weierp:2118,xi:3be,yacute:fd,yen:a5,yuml:ff,zeta:3b6,zwj:200d," +
            "zwnj:200c,";
        for (String p : all.split(",")) {
            if (p.isEmpty()) continue;
            int c = p.indexOf(':');
            ENT.put(p.substring(0, c), Integer.parseInt(p.substring(c + 1), 16));
        }
    }

    /** Windows-1252 mapping for numeric references 128..159 (common in old HTML). */
    private static final String CP1252_80 =
            "€‚ƒ„…†‡ˆ‰Š‹ŒŽ"
            + "‘’“”•–—˜™š›œžŸ";

    /** Decodes HTML/XML character references. */
    public static String unescape(String s) {
        int amp = s.indexOf('&');
        if (amp < 0) return s;
        StringBuilder sb = new StringBuilder(s.length());
        sb.append(s, 0, amp);
        int i = amp;
        int n = s.length();
        while (i < n) {
            char c = s.charAt(i);
            if (c != '&') {
                sb.append(c);
                i++;
                continue;
            }
            int j = i + 1;
            if (j < n && s.charAt(j) == '#') {
                j++;
                boolean hex = j < n && (s.charAt(j) == 'x' || s.charAt(j) == 'X');
                if (hex) j++;
                int st = j;
                while (j < n && j - st < 8 && (hex ? isHex(s.charAt(j)) : Character.isDigit(s.charAt(j)))) j++;
                if (j > st) {
                    try {
                        int cp = Integer.parseInt(s.substring(st, j), hex ? 16 : 10);
                        if (cp >= 128 && cp < 160) cp = CP1252_80.charAt(cp - 128);
                        if (cp == 0 || cp > 0x10FFFF || (cp >= 0xD800 && cp <= 0xDFFF)) cp = 0xFFFD;
                        sb.appendCodePoint(cp);
                        if (j < n && s.charAt(j) == ';') j++;
                        i = j;
                        continue;
                    } catch (NumberFormatException ignored) {
                    }
                }
            } else {
                int st = j;
                while (j < n && j - st < 10 && Character.isLetterOrDigit(s.charAt(j))) j++;
                boolean done = false;
                for (int e = j; e > st; e--) {
                    Integer cp = ENT.get(s.substring(st, e));
                    boolean semi = e < n && s.charAt(e) == ';';
                    if (cp != null && (semi || e == j)) {
                        sb.appendCodePoint(cp);
                        i = semi ? e + 1 : e;
                        done = true;
                        break;
                    }
                }
                if (done) continue;
            }
            sb.append('&');
            i++;
        }
        return sb.toString();
    }

    private static boolean isHex(char c) {
        return Character.isDigit(c) || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    }
}
