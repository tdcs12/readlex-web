package io.github.meszarosatilla.readlex.web;

import io.github.meszarosatilla.readlex.core.Book;
import io.github.meszarosatilla.readlex.core.Converter;
import io.github.meszarosatilla.readlex.core.PdfLayout;
import io.github.meszarosatilla.readlex.core.StarDict;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.teavm.jso.JSExport;

/** What the web app calls: the readers of ReadLex, compiled to JavaScript. Files live in memory only. */
public final class Core {
    private static Book last;

    private Core() {
    }

    /** Reads a book; the answer is JSON, its pictures are fetched with {@link #image}. */
    @JSExport
    public static String convert(byte[] data, String name, String prefLang, String pdfHtml) {
        last = null;
        File dir = new File("/tmp/readlex");
        try {
            Converter.pdf = pdfHtml == null ? null : (f, n) -> new Converter.PdfText(pdfHtml, null);
            Converter.deleteTree(dir);
            dir.mkdirs();
            File f = new File(dir, "book");
            write(f, data);
            Converter.Options o = new Converter.Options();
            o.prefLang = prefLang;
            Converter.Problem problem = null;
            for (Converter.Item it : Converter.convert(f, name, o, null, dir)) {
                if (it.book != null) {
                    last = it.book;
                    return Json.book(last);
                }
                if (problem == null) problem = it.problem;
            }
            return "{\"problem\":\"" + (problem == null ? Converter.Problem.UNSUPPORTED : problem) + "\"}";
        } catch (IOException e) {
            return "{\"problem\":\"DAMAGED\"}";
        } finally {
            Converter.deleteTree(dir);
        }
    }

    /** Picture of the book read last, or null. */
    @JSExport
    public static byte[] image(String id) {
        Book.Res r = last == null ? null : last.images.get(id);
        return r == null ? null : r.data;
    }

    /**
     * Text of a PDF → HTML. Pages end with \f, paragraphs with \1, lines with \n; bookmarks are
     * "page TAB level TAB title" lines.
     */
    @JSExport
    public static String pdfHtml(String text, String marks, String title, String author) {
        List<List<List<String>>> pages = new ArrayList<>();
        for (String page : split(text, '\f')) {
            List<List<String>> paras = new ArrayList<>();
            for (String para : split(page, '\1')) {
                List<String> lines = new ArrayList<>();
                for (String l : split(para, '\n')) if (!l.trim().isEmpty()) lines.add(l);
                if (!lines.isEmpty()) paras.add(lines);
            }
            pages.add(paras);
        }
        List<PdfLayout.Mark> ms = new ArrayList<>();
        for (String l : split(marks, '\n')) {
            List<String> p = split(l, '\t');
            if (p.size() == 3) ms.add(new PdfLayout.Mark(Integer.parseInt(p.get(0)), Integer.parseInt(p.get(1)), p.get(2)));
        }
        return PdfLayout.html(pages, ms, title, author);
    }

    private static List<String> split(String s, char c) {
        List<String> out = new ArrayList<>();
        int from = 0, i;
        while ((i = s.indexOf(c, from)) >= 0) {
            out.add(s.substring(from, i));
            from = i + 1;
        }
        out.add(s.substring(from));
        return out;
    }

    private static final File SD = new File("/tmp/stardict");

    /** Files of a StarDict dictionary, one by one; the first call has {@code start} set. */
    @JSExport
    public static void starDictFile(String name, byte[] data, boolean start) throws IOException {
        if (start) {
            Converter.deleteTree(SD);
            SD.mkdirs();
        }
        File f = new File(SD, name.replace('/', '_'));
        write(f, data);
        String n = name.toLowerCase(java.util.Locale.ROOT);
        if (n.endsWith(".zip") || n.endsWith(".tgz") || n.endsWith(".tar.gz") || n.endsWith(".tar")) {
            StarDict.unpack(f, SD);
            f.delete();
        }
    }

    /** The dictionary made from the files, or null when they are not a StarDict dictionary. */
    @JSExport
    public static byte[] starDict(String id, String from, String to, String source) {
        try {
            File ifo = StarDict.findIfo(SD);
            if (ifo == null) return null;
            Map<String, String> meta = new LinkedHashMap<>();
            meta.put("id", id);
            meta.put("from", from);
            meta.put("to", to);
            meta.put("rank", "60");
            meta.put("user", "1");
            meta.put("source", source);
            File out = new File(SD, id + ".rld");
            StarDict.convert(ifo, out, meta, SD);
            return io.github.meszarosatilla.readlex.web.Jdk.readAllBytes(out);
        } catch (IOException | RuntimeException e) {
            return null;
        } finally {
            Converter.deleteTree(SD);
        }
    }

    private static void write(File f, byte[] data) throws IOException {
        try (FileOutputStream o = new FileOutputStream(f)) {
            o.write(data);
        }
    }
}
