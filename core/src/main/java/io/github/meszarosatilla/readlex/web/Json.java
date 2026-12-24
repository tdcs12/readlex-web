package io.github.meszarosatilla.readlex.web;

import io.github.meszarosatilla.readlex.core.Book;

import java.util.List;
import java.util.Map;

/** A book as compact JSON for the reader (see src/lib/book.ts). */
public final class Json {
    private final StringBuilder sb = new StringBuilder();

    private Json() {
    }

    public static String book(Book b) {
        Json j = new Json();
        j.sb.append('{');
        j.field("title", b.title);
        j.field("author", b.author);
        j.field("language", b.language);
        j.field("format", b.format);
        j.field("cover", b.cover);
        j.sb.append("\"images\":[");
        boolean first = true;
        for (Map.Entry<String, Book.Res> e : b.images.entrySet()) {
            if (e.getValue().data == null) continue;
            if (!first) j.sb.append(',');
            first = false;
            j.sb.append('[');
            j.str(e.getKey());
            j.sb.append(',');
            j.str(e.getValue().mime == null ? "" : e.getValue().mime);
            j.sb.append(']');
        }
        j.sb.append("],\"blocks\":[");
        for (int i = 0; i < b.blocks.size(); i++) {
            if (i > 0) j.sb.append(',');
            j.block(b.blocks.get(i));
        }
        return j.sb.append("]}").toString();
    }

    private void block(Book.Block b) {
        sb.append('{');
        if (b.kind == Book.Kind.HEADING) field("toc", b.tocText());
        if (b.level != 0) num("level", b.level);
        if (b.align != 0) num("align", b.align);
        if (b.style != 0) num("style", b.style);
        if (b.depth != 0) num("depth", b.depth);
        field("image", b.image);
        field("alt", b.alt);
        if (b.anchors != null && !b.anchors.isEmpty()) {
            sb.append("\"anchors\":[");
            for (int i = 0; i < b.anchors.size(); i++) {
                if (i > 0) sb.append(',');
                str(b.anchors.get(i));
            }
            sb.append("],");
        }
        if (b.kind == Book.Kind.TABLE) {
            sb.append("\"rows\":[");
            for (int r = 0; r < b.rows.size(); r++) {
                if (r > 0) sb.append(',');
                sb.append('[');
                List<Book.Cell> row = b.rows.get(r);
                for (int c = 0; c < row.size(); c++) {
                    if (c > 0) sb.append(',');
                    sb.append('[');
                    str(row.get(c).text());
                    sb.append(row.get(c).header ? ",1]" : ",0]");
                }
                sb.append(']');
            }
            sb.append("],");
        }
        if (!b.runs.isEmpty()) {
            sb.append("\"runs\":[");
            boolean first = true;
            for (Book.Run r : b.runs) {
                if (r.text == null) continue;
                if (!first) sb.append(',');
                first = false;
                sb.append('[');
                str(r.text);
                if (r.fmt != 0 || r.href != null) sb.append(',').append(r.fmt);
                if (r.href != null) {
                    sb.append(',');
                    str(r.href);
                }
                sb.append(']');
            }
            sb.append("],");
        }
        sb.append("\"kind\":\"").append(b.kind.name()).append("\"}");
    }

    private void field(String k, String v) {
        if (v == null) return;
        sb.append('"').append(k).append("\":");
        str(v);
        sb.append(',');
    }

    private void num(String k, int v) {
        sb.append('"').append(k).append("\":").append(v).append(',');
    }

    private void str(String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') sb.append('\\').append(c);
            else if (c < 0x20 || c == 0x2028 || c == 0x2029 || Character.isSurrogate(c)) {
                String h = Integer.toHexString(c);
                sb.append("\\u").append("0000", 0, 4 - h.length()).append(h);
            } else sb.append(c);
        }
        sb.append('"');
    }
}
