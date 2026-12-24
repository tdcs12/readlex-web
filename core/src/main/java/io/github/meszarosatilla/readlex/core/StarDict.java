package io.github.meszarosatilla.readlex.core;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Imports a StarDict dictionary (.ifo + .idx + .dict / .dict.dz, loose or in a .zip / .tar.gz)
 * as a "text" pack of the reader.
 */
public final class StarDict {

    private StarDict() {
    }

    public static final class Info {
        public final String name;
        public final int entries;

        Info(String name, int entries) {
            this.name = name;
            this.entries = entries;
        }
    }

    /** Unpacks archives among {@code files} into {@code dir} (loose files are copied by the caller). */
    public static void unpack(File archive, File dir) throws IOException {
        String n = archive.getName().toLowerCase(Locale.ROOT);
        byte[] head = new byte[4];
        try (InputStream in = new FileInputStream(archive)) {
            if (in.read(head) < 4) return;
        }
        if (head[0] == 'P' && head[1] == 'K') {
            try (ZipInputStream z = new ZipInputStream(new BufferedInputStream(new FileInputStream(archive)))) {
                ZipEntry e;
                while ((e = z.getNextEntry()) != null) {
                    if (e.isDirectory()) continue;
                    File f = safe(dir, e.getName());
                    copy(z, f);
                }
            }
        } else if ((head[0] & 0xFF) == 0x1F && (head[1] & 0xFF) == 0x8B && (n.contains(".tar") || n.endsWith(".tgz"))) {
            try (InputStream in = new GZIPInputStream(new BufferedInputStream(new FileInputStream(archive)))) {
                untar(in, dir);
            }
        } else if (n.endsWith(".tar")) {
            try (InputStream in = new BufferedInputStream(new FileInputStream(archive))) {
                untar(in, dir);
            }
        }
    }

    private static File safe(File dir, String name) throws IOException {
        String base = name.replace('\\', '/');
        base = base.substring(base.lastIndexOf('/') + 1);
        if (base.isEmpty()) base = "x";
        File f = new File(dir, base);
        if (!f.getCanonicalPath().startsWith(dir.getCanonicalPath())) throw new IOException("bad path");
        return f;
    }

    private static void copy(InputStream in, File f) throws IOException {
        try (OutputStream o = new FileOutputStream(f)) {
            byte[] b = new byte[65536];
            int r;
            while ((r = in.read(b)) > 0) o.write(b, 0, r);
        }
    }

    private static void untar(InputStream in, File dir) throws IOException {
        byte[] h = new byte[512];
        while (true) {
            if (!readFully(in, h)) return;
            boolean zero = true;
            for (byte b : h) if (b != 0) zero = false;
            if (zero) return;
            String name = new String(h, 0, 100, StandardCharsets.UTF_8).replace("\0", "").trim();
            String sizeOct = new String(h, 124, 12, StandardCharsets.US_ASCII).replace("\0", "").trim();
            long size = sizeOct.isEmpty() ? 0 : Long.parseLong(sizeOct, 8);
            char type = (char) h[156];
            long padded = (size + 511) / 512 * 512;
            if ((type == '0' || type == 0) && !name.isEmpty()) {
                File f = safe(dir, name);
                try (OutputStream o = new FileOutputStream(f)) {
                    long left = size;
                    byte[] b = new byte[65536];
                    while (left > 0) {
                        int r = in.read(b, 0, (int) Math.min(b.length, left));
                        if (r < 0) throw new IOException("truncated tar");
                        o.write(b, 0, r);
                        left -= r;
                    }
                }
                skip(in, padded - size);
            } else skip(in, padded);
        }
    }

    private static boolean readFully(InputStream in, byte[] b) throws IOException {
        int got = 0;
        while (got < b.length) {
            int r = in.read(b, got, b.length - got);
            if (r < 0) return false;
            got += r;
        }
        return true;
    }

    private static void skip(InputStream in, long n) throws IOException {
        byte[] b = new byte[8192];
        while (n > 0) {
            int r = in.read(b, 0, (int) Math.min(b.length, n));
            if (r < 0) return;
            n -= r;
        }
    }

    /** Finds the .ifo file in a folder (the dictionary's other files are next to it). */
    public static File findIfo(File dir) {
        File[] fs = dir.listFiles();
        if (fs == null) return null;
        for (File f : fs) if (f.getName().toLowerCase(Locale.ROOT).endsWith(".ifo")) return f;
        return null;
    }

    private static File sibling(File ifo, String... exts) {
        String base = ifo.getName().substring(0, ifo.getName().length() - 4);
        File[] fs = ifo.getParentFile().listFiles();
        if (fs == null) return null;
        for (String e : exts)
            for (File f : fs) if (f.getName().equalsIgnoreCase(base + e)) return f;
        for (String e : exts)
            for (File f : fs) if (f.getName().toLowerCase(Locale.ROOT).endsWith(e)) return f;
        return null;
    }

    /** Converts the StarDict dictionary of {@code ifo} into a text pack. */
    public static Info convert(File ifo, File out, Map<String, String> meta, File tmp) throws IOException {
        Map<String, String> info = new LinkedHashMap<>();
        for (String line : new String(readAll(new FileInputStream(ifo)), StandardCharsets.UTF_8).split("\n")) {
            int i = line.indexOf('=');
            if (i > 0) info.put(line.substring(0, i).trim(), line.substring(i + 1).trim());
        }
        File idx = sibling(ifo, ".idx", ".idx.gz");
        File dict = sibling(ifo, ".dict", ".dict.dz");
        if (idx == null || dict == null) throw new IOException("missing .idx or .dict file");
        byte[] idxData = readAll(idx.getName().toLowerCase(Locale.ROOT).endsWith(".gz")
                ? new GZIPInputStream(new FileInputStream(idx)) : new FileInputStream(idx));
        File dictFile = dict;
        boolean temp = false;
        if (dict.getName().toLowerCase(Locale.ROOT).endsWith(".dz")) {
            dictFile = new File(tmp, "sd" + System.nanoTime() + ".dict");
            try (InputStream in = new GZIPInputStream(new BufferedInputStream(new FileInputStream(dict)))) {
                copy(in, dictFile);
            }
            temp = true;
        }
        boolean off64 = "64".equals(info.get("idxoffsetbits"));
        String seq = info.get("sametypesequence");
        RldWriter w = new RldWriter();
        try (RandomAccessFile raf = new RandomAccessFile(dictFile, "r")) {
            int p = 0;
            while (p < idxData.length) {
                int z = p;
                while (z < idxData.length && idxData[z] != 0) z++;
                if (z + 1 + (off64 ? 12 : 8) > idxData.length) break;
                String word = new String(idxData, p, z - p, StandardCharsets.UTF_8);
                p = z + 1;
                long off = off64 ? readLong(idxData, p) : readInt(idxData, p) & 0xFFFFFFFFL;
                p += off64 ? 8 : 4;
                long size = readInt(idxData, p) & 0xFFFFFFFFL;
                p += 4;
                if (size <= 0 || size > (1 << 20)) continue;
                byte[] data = new byte[(int) size];
                raf.seek(off);
                raf.readFully(data);
                String text = article(data, seq);
                if (text.isEmpty()) continue;
                w.put(Lemma.key(word), text.length() > 4000 ? text.substring(0, 4000) + "…" : text);
            }
        } finally {
            if (temp) //noinspection ResultOfMethodCallIgnored
                dictFile.delete();
        }
        if (w.size() == 0) throw new IOException("empty dictionary");
        String name = info.getOrDefault("bookname", ifo.getName().replaceAll("(?i)\\.ifo$", ""));
        Map<String, String> m = new LinkedHashMap<>(meta);
        m.put("name", name);
        m.put("type", "text");
        m.put("entries", String.valueOf(w.size()));
        w.write(out, m);
        return new Info(name, w.size());
    }

    /** Text of one article; HTML is turned into plain text. */
    static String article(byte[] d, String seq) {
        StringBuilder sb = new StringBuilder();
        int p = 0;
        if (seq != null && !seq.isEmpty()) {
            for (int t = 0; t < seq.length() && p < d.length; t++) {
                char type = seq.charAt(t);
                boolean last = t == seq.length() - 1;
                int end;
                if (Character.isUpperCase(type)) {
                    int size = last ? d.length - p : readInt(d, p);
                    if (!last) p += 4;
                    end = Math.min(d.length, p + size);
                } else {
                    end = p;
                    if (last) end = d.length;
                    else while (end < d.length && d[end] != 0) end++;
                }
                part(sb, type, d, p, end);
                p = last || Character.isUpperCase(type) ? end : end + 1;
            }
        } else {
            while (p < d.length) {
                char type = (char) d[p++];
                int end;
                if (Character.isUpperCase(type)) {
                    int size = readInt(d, p);
                    p += 4;
                    end = Math.min(d.length, p + size);
                    part(sb, type, d, p, end);
                    p = end;
                } else {
                    end = p;
                    while (end < d.length && d[end] != 0) end++;
                    part(sb, type, d, p, end);
                    p = end + 1;
                }
            }
        }
        return sb.toString().trim();
    }

    private static void part(StringBuilder sb, char type, byte[] d, int from, int to) {
        if (to <= from) return;
        String s = new String(d, from, to - from, StandardCharsets.UTF_8);
        switch (type) {
            case 'm':
            case 'l':
            case 't':
            case 'y':
                break;
            case 'g':
            case 'h':
            case 'x':
                s = html(s);
                break;
            default:
                return;
        }
        if (type == 't') s = "[" + s.trim() + "]";
        if (sb.length() > 0) sb.append('\n');
        sb.append(s.trim());
    }

    private static final Pattern TAG = Pattern.compile("<[^>]*>");
    private static final Pattern ENT = Pattern.compile("&(#x?[0-9a-fA-F]+|[a-zA-Z]+);");

    static String html(String s) {
        s = s.replaceAll("(?i)<br\\s*/?>|</p>|</div>|</li>|</h[1-6]>|</tr>", "\n");
        s = TAG.matcher(s).replaceAll("");
        Matcher m = ENT.matcher(s);
        StringBuffer out = new StringBuffer();
        while (m.find()) {
            String e = m.group(1), r;
            try {
                if (e.startsWith("#x") || e.startsWith("#X")) r = new String(Character.toChars(Integer.parseInt(e.substring(2), 16)));
                else if (e.startsWith("#")) r = new String(Character.toChars(Integer.parseInt(e.substring(1))));
                else switch (e) {
                    case "amp": r = "&"; break;
                    case "lt": r = "<"; break;
                    case "gt": r = ">"; break;
                    case "quot": r = "\""; break;
                    case "apos": r = "'"; break;
                    case "nbsp": r = " "; break;
                    default: r = m.group();
                }
            } catch (RuntimeException ex) {
                r = m.group();
            }
            m.appendReplacement(out, Matcher.quoteReplacement(r));
        }
        m.appendTail(out);
        return out.toString().replaceAll("[ \\t]+", " ").replaceAll("\\n\\s*\\n+", "\n").trim();
    }

    private static int readInt(byte[] b, int p) {
        if (p + 4 > b.length) return 0;
        return ((b[p] & 0xFF) << 24) | ((b[p + 1] & 0xFF) << 16) | ((b[p + 2] & 0xFF) << 8) | (b[p + 3] & 0xFF);
    }

    private static long readLong(byte[] b, int p) {
        return ((long) readInt(b, p) << 32) | (readInt(b, p + 4) & 0xFFFFFFFFL);
    }

    static byte[] readAll(InputStream in) throws IOException {
        try (InputStream i = in) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] b = new byte[65536];
            int r;
            while ((r = i.read(b)) > 0) bo.write(b, 0, r);
            return bo.toByteArray();
        }
    }
}
