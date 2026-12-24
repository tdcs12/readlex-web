package io.github.meszarosatilla.readlex.core;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.Deflater;

/** Writes an {@link Rld} file (same format as readlex-dictionaries/tools/build.py). */
public final class RldWriter {

    /** Keys sorted by their UTF-8 bytes, like the reader's binary search expects. */
    private final TreeMap<byte[], String> items = new TreeMap<>(io.github.meszarosatilla.readlex.web.Jdk::compareUnsigned);

    public void put(String key, String value) {
        if (key == null || key.isEmpty() || key.indexOf('\t') >= 0 || key.indexOf('\n') >= 0) return;
        byte[] k = key.getBytes(StandardCharsets.UTF_8);
        if (k.length > 250) return;
        String v = value.replace('\n', '\u001d').replace('\t', ' ');
        String old = items.get(k);
        items.put(k, old == null ? v : old + '\u001e' + v);
    }

    public int size() {
        return items.size();
    }

    public void write(File out, Map<String, String> meta) throws IOException {
        List<byte[]> firsts = new ArrayList<>();
        List<byte[]> comps = new ArrayList<>();
        List<Integer> raws = new ArrayList<>();
        ByteArrayOutputStream cur = new ByteArrayOutputStream();
        byte[] first = null;
        for (Map.Entry<byte[], String> e : items.entrySet()) {
            if (first == null) first = e.getKey();
            cur.write(e.getKey());
            cur.write('\t');
            cur.write(e.getValue().getBytes(StandardCharsets.UTF_8));
            cur.write('\n');
            if (cur.size() >= 16384) {
                firsts.add(first);
                raws.add(cur.size());
                comps.add(deflate(cur.toByteArray()));
                cur.reset();
                first = null;
            }
        }
        if (cur.size() > 0) {
            firsts.add(first);
            raws.add(cur.size());
            comps.add(deflate(cur.toByteArray()));
        }
        StringBuilder mb = new StringBuilder();
        for (Map.Entry<String, String> e : meta.entrySet())
            mb.append(e.getKey()).append('=').append(e.getValue().replace('\n', ' ')).append('\n');
        byte[] metaB = mb.toString().getBytes(StandardCharsets.UTF_8);
        long off = 16 + metaB.length;
        for (byte[] f : firsts) off += 2 + f.length + 16;
        try (DataOutputStream o = new DataOutputStream(new java.io.BufferedOutputStream(new FileOutputStream(out)))) {
            o.write("RLD1".getBytes(StandardCharsets.US_ASCII));
            o.writeInt(1);
            o.writeInt(comps.size());
            o.writeInt(metaB.length);
            o.write(metaB);
            for (int i = 0; i < comps.size(); i++) {
                o.writeShort(firsts.get(i).length);
                o.write(firsts.get(i));
                o.writeLong(off);
                o.writeInt(comps.get(i).length);
                o.writeInt(raws.get(i));
                off += comps.get(i).length;
            }
            for (byte[] c : comps) o.write(c);
        }
    }

    private static byte[] deflate(byte[] raw) {
        Deflater d = new Deflater(9);
        try {
            d.setInput(raw);
            d.finish();
            ByteArrayOutputStream bo = new ByteArrayOutputStream(raw.length / 2 + 64);
            byte[] buf = new byte[16384];
            while (!d.finished()) {
                int n = d.deflate(buf);
                bo.write(buf, 0, n);
            }
            return bo.toByteArray();
        } finally {
            d.end();
        }
    }
}
