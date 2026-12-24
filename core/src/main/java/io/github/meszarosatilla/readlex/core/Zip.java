package io.github.meszarosatilla.readlex.core;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Random-access reader for ZIP based formats (DOCX, ODT, EPUB, plain ZIP archives). */
public final class Zip implements Closeable, HtmlReader.Resources {

    /** Refuse to inflate single entries larger than this (zip bombs). */
    static final long MAX_ENTRY = 200L * 1024 * 1024;

    private final byte[] d;
    private final Map<String, Entry> byName = new HashMap<>();
    private final Map<String, Entry> byLower = new HashMap<>();
    private final List<String> names = new ArrayList<>();

    public Zip(File file) throws IOException {
        this(file, nameCharset());
    }

    public Zip(File file, Charset nameCharset) throws IOException {
        d = io.github.meszarosatilla.readlex.web.Jdk.readAllBytes(file);
        for (Entry e : entries(nameCharset)) {
            String n = e.name.replace('\\', '/');
            if (n.startsWith("/")) n = n.substring(1);
            byName.put(n, e);
            byLower.put(n.toLowerCase(Locale.ROOT), e);
            if (!e.name.endsWith("/")) names.add(n);
        }
    }

    /** Legacy Windows ZIPs store names in the DOS code page (852 for Central Europe). */
    static Charset nameCharset() {
        Charset c = Text.charset("IBM852");
        if (c == null) c = Text.charset("IBM437");
        return c != null ? c : StandardCharsets.ISO_8859_1;
    }

    public List<String> names() {
        return names;
    }

    public boolean has(String name) {
        return find(name) != null;
    }

    private Entry find(String name) {
        if (name == null) return null;
        Entry e = byName.get(name);
        if (e == null) e = byLower.get(name.toLowerCase(Locale.ROOT));
        return e;
    }

    @Override
    public byte[] get(String name) {
        Entry e = find(name);
        if (e == null || e.name.endsWith("/")) return null;
        try {
            return read(e);
        } catch (IOException ex) {
            return null;
        }
    }

    public long size(String name) {
        Entry e = find(name);
        return e == null ? -1 : e.size;
    }

    public InputStream open(String name) throws IOException {
        Entry e = find(name);
        if (e == null) throw new IOException("missing " + name);
        return inflate(e);
    }

    private byte[] read(Entry e) throws IOException {
        try (InputStream in = inflate(e)) {
            return readAll(in, MAX_ENTRY);
        }
    }

    public static byte[] readAll(InputStream in, long max) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[65536];
        long total = 0;
        int n;
        while ((n = in.read(buf)) > 0) {
            total += n;
            if (total > max) throw new IOException("too large");
            bo.write(buf, 0, n);
        }
        return bo.toByteArray();
    }

    @Override
    public void close() throws IOException {
        // nothing to close: the file is in memory
    }

    // ------------------------------------------------------------------ the archive itself (java.util.zip.ZipFile's part)

    private static final class Entry {
        String name;
        int method, flags, packed, size, header;
    }

    private int u16(int p) throws IOException {
        if (p < 0 || p + 2 > d.length) throw new IOException("damaged zip");
        return (d[p] & 0xFF) | (d[p + 1] & 0xFF) << 8;
    }

    private int i32(int p) throws IOException {
        return u16(p) | u16(p + 2) << 16;
    }

    private List<Entry> entries(Charset cs) throws IOException {
        int end = -1;
        for (int p = d.length - 22; p >= 0 && p >= d.length - 22 - 65535; p--)
            if (d[p] == 'P' && d[p + 1] == 'K' && d[p + 2] == 5 && d[p + 3] == 6) {
                end = p;
                break;
            }
        if (end < 0) throw new IOException("not a zip file");
        List<Entry> out = new ArrayList<>();
        int count = u16(end + 10), p = i32(end + 16);
        for (int i = 0; i < count; i++) {
            if (i32(p) != 0x02014b50) throw new IOException("damaged zip");
            Entry e = new Entry();
            e.flags = u16(p + 8);
            e.method = u16(p + 10);
            e.packed = i32(p + 20);
            e.size = i32(p + 24);
            e.header = i32(p + 42);
            int nameLen = u16(p + 28);
            if (p + 46 + nameLen > d.length) throw new IOException("damaged zip");
            byte[] raw = java.util.Arrays.copyOfRange(d, p + 46, p + 46 + nameLen);
            e.name = new String(raw, (e.flags & 0x800) != 0 || Text.isUtf8(raw) ? StandardCharsets.UTF_8 : cs);
            out.add(e);
            p += 46 + nameLen + u16(p + 30) + u16(p + 32);
        }
        return out;
    }

    private InputStream inflate(Entry e) throws IOException {
        if ((e.flags & 1) != 0) throw new IOException("encrypted zip entry");
        if (i32(e.header) != 0x04034b50) throw new IOException("damaged zip");
        int p = e.header + 30 + u16(e.header + 26) + u16(e.header + 28);
        if (e.packed < 0 || p + (long) e.packed > d.length) throw new IOException("damaged zip");
        InputStream raw = new java.io.ByteArrayInputStream(d, p, e.packed);
        if (e.method == 0) return raw;
        if (e.method != 8) throw new IOException("zip method " + e.method);
        return new java.util.zip.InflaterInputStream(raw, new java.util.zip.Inflater(true), 65536);
    }
}
