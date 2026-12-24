package io.github.meszarosatilla.readlex.core;

import io.github.meszarosatilla.readlex.core.sax.Attributes;
import io.github.meszarosatilla.readlex.core.sax.DefaultHandler;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;


/** XML helpers: robust decoding (any declared charset) and namespace-tolerant SAX parsing. */
public final class Xml {

    private Xml() {
    }

    private static final Pattern DECL = Pattern.compile("^\\s*<\\?xml[^>]*?encoding\\s*=\\s*[\"']([^\"']+)[\"']");

    /** Decodes XML bytes according to BOM / declaration and returns text with a UTF-8 declaration. */
    public static String decode(byte[] data) {
        Charset cs = StandardCharsets.UTF_8;
        if (data.length >= 2 && (data[0] & 0xFF) == 0xFF && (data[1] & 0xFF) == 0xFE) cs = StandardCharsets.UTF_16LE;
        else if (data.length >= 2 && (data[0] & 0xFF) == 0xFE && (data[1] & 0xFF) == 0xFF) cs = StandardCharsets.UTF_16BE;
        else {
            String head = new String(data, 0, Math.min(200, data.length), StandardCharsets.ISO_8859_1);
            Matcher m = DECL.matcher(head);
            if (m.find()) {
                Charset c = Text.charset(m.group(1));
                if (c != null) cs = c;
            } else if (!Text.isUtf8(data)) {
                cs = Text.charset(Text.detect(data, null));
            }
        }
        String s = Text.stripBom(new String(data, cs));
        Matcher m = DECL.matcher(s);
        if (m.find()) s = s.substring(0, m.start(1)) + "UTF-8" + s.substring(m.end(1));
        return s;
    }

    public static void parse(byte[] data, DefaultHandler h) throws IOException {
        parse(decode(data), h);
    }

    public static void parse(String xml, DefaultHandler h) throws IOException {
        io.github.meszarosatilla.readlex.core.sax.Parser.parse(xml, h);
    }

    /** Local element name regardless of namespace support. */
    public static String local(String localName, String qName) {
        if (localName != null && !localName.isEmpty()) return localName;
        int c = qName.indexOf(':');
        return c >= 0 ? qName.substring(c + 1) : qName;
    }

    /** Attribute by local name (ignores prefix). */
    public static String attr(Attributes a, String local) {
        for (int i = 0; i < a.getLength(); i++) {
            String ln = a.getLocalName(i);
            String qn = a.getQName(i);
            if (local.equals(ln) || local.equals(qn)) return a.getValue(i);
            int c = qn.indexOf(':');
            if (c >= 0 && local.equals(qn.substring(c + 1))) return a.getValue(i);
        }
        return null;
    }

    /** Attribute by exact qualified name (e.g. "r:embed"), falling back to local name. */
    public static String attrQ(Attributes a, String qName) {
        String v = a.getValue(qName);
        if (v != null) return v;
        int c = qName.indexOf(':');
        return attr(a, c >= 0 ? qName.substring(c + 1) : qName);
    }
}
