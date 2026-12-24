package io.github.meszarosatilla.readlex.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Minimal reader for OLE2 compound files (the container of .doc files). */
public final class Cfb {

    private static final int ENDOFCHAIN = 0xFFFFFFFE, FREESECT = 0xFFFFFFFF;

    private final byte[] d;
    private final int sectorSize, miniSectorSize, miniCutoff;
    private final int[] fat;
    private int[] miniFat = new int[0];
    private byte[] miniStream = new byte[0];
    private final Map<String, int[]> streams = new HashMap<>(); // name -> {start, size}

    public static boolean isCfb(byte[] d) {
        return d.length >= 512 && (d[0] & 0xFF) == 0xD0 && (d[1] & 0xFF) == 0xCF && (d[2] & 0xFF) == 0x11
                && (d[3] & 0xFF) == 0xE0 && (d[4] & 0xFF) == 0xA1 && (d[5] & 0xFF) == 0xB1;
    }

    public Cfb(byte[] data) throws IOException {
        if (!isCfb(data)) throw new IOException("not an OLE2 file");
        this.d = data;
        int shift = u16(0x1E);
        if (shift != 9 && shift != 12) throw new IOException("bad sector size");
        sectorSize = 1 << shift;
        miniSectorSize = 1 << u16(0x20);
        miniCutoff = (int) u32(0x38);
        int numFat = (int) u32(0x2C);
        int dirStart = (int) u32(0x30);
        int miniFatStart = (int) u32(0x3C);
        int numMiniFat = (int) u32(0x40);
        int difatStart = (int) u32(0x44);
        int numDifat = (int) u32(0x48);

        // DIFAT: list of FAT sectors
        List<Integer> fatSectors = new ArrayList<>();
        for (int i = 0; i < 109 && fatSectors.size() < numFat; i++) {
            int s = (int) u32(0x4C + i * 4);
            if (s == FREESECT || s == ENDOFCHAIN) continue;
            fatSectors.add(s);
        }
        int ds = difatStart;
        for (int k = 0; k < numDifat && ds != ENDOFCHAIN && ds != FREESECT && fatSectors.size() < numFat; k++) {
            int off = sectorOffset(ds);
            int per = sectorSize / 4 - 1;
            for (int i = 0; i < per && fatSectors.size() < numFat; i++) {
                int s = (int) u32(off + i * 4);
                if (s != FREESECT && s != ENDOFCHAIN) fatSectors.add(s);
            }
            ds = (int) u32(off + per * 4);
        }
        int per = sectorSize / 4;
        fat = new int[fatSectors.size() * per];
        for (int k = 0; k < fatSectors.size(); k++) {
            int off = sectorOffset(fatSectors.get(k));
            for (int i = 0; i < per; i++) {
                int p = off + i * 4;
                fat[k * per + i] = p + 4 <= d.length ? (int) u32(p) : FREESECT;
            }
        }
        // directory
        byte[] dir = chain(dirStart, -1);
        int rootStart = -1;
        long rootSize = 0;
        for (int off = 0; off + 128 <= dir.length; off += 128) {
            int nameLen = (dir[off + 0x40] & 0xFF) | ((dir[off + 0x41] & 0xFF) << 8);
            int type = dir[off + 0x42] & 0xFF;
            if (type == 0 || nameLen < 2 || nameLen > 64) continue;
            String name = new String(dir, off, nameLen - 2, StandardCharsets.UTF_16LE);
            int start = le32(dir, off + 0x74);
            long size = le32(dir, off + 0x78) & 0xFFFFFFFFL;
            if (type == 5) {
                rootStart = start;
                rootSize = size;
            } else if (type == 2 && !streams.containsKey(name)) {
                streams.put(name, new int[]{start, (int) Math.min(size, Integer.MAX_VALUE)});
            }
        }
        if (rootStart >= 0 && rootSize > 0) miniStream = chain(rootStart, (int) rootSize);
        if (numMiniFat > 0 && miniFatStart != ENDOFCHAIN) {
            byte[] mf = chain(miniFatStart, -1);
            miniFat = new int[mf.length / 4];
            for (int i = 0; i < miniFat.length; i++) miniFat[i] = le32(mf, i * 4);
        }
    }

    public boolean has(String name) {
        return streams.containsKey(name);
    }

    public byte[] stream(String name) throws IOException {
        int[] e = streams.get(name);
        if (e == null) return null;
        if (e[1] < miniCutoff) return miniChain(e[0], e[1]);
        return chain(e[0], e[1]);
    }

    private int sectorOffset(int s) {
        return (s + 1) * sectorSize;
    }

    private byte[] chain(int start, int size) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream(size > 0 ? size : sectorSize * 4);
        int s = start;
        int guard = 0;
        while (s != ENDOFCHAIN && s != FREESECT && s >= 0 && guard++ < fat.length + 1) {
            int off = sectorOffset(s);
            if (off >= d.length) break;
            int len = Math.min(sectorSize, d.length - off);
            bo.write(d, off, len);
            if (size > 0 && bo.size() >= size) break;
            if (s >= fat.length) break;
            s = fat[s];
        }
        byte[] r = bo.toByteArray();
        if (size > 0 && r.length > size) {
            byte[] t = new byte[size];
            System.arraycopy(r, 0, t, 0, size);
            return t;
        }
        return r;
    }

    private byte[] miniChain(int start, int size) {
        ByteArrayOutputStream bo = new ByteArrayOutputStream(size);
        int s = start;
        int guard = 0;
        while (s != ENDOFCHAIN && s != FREESECT && s >= 0 && guard++ < miniFat.length + 1) {
            int off = s * miniSectorSize;
            if (off >= miniStream.length) break;
            int len = Math.min(miniSectorSize, miniStream.length - off);
            bo.write(miniStream, off, len);
            if (bo.size() >= size) break;
            if (s >= miniFat.length) break;
            s = miniFat[s];
        }
        byte[] r = bo.toByteArray();
        if (r.length > size) {
            byte[] t = new byte[size];
            System.arraycopy(r, 0, t, 0, size);
            return t;
        }
        return r;
    }

    private int u16(int off) {
        return (d[off] & 0xFF) | ((d[off + 1] & 0xFF) << 8);
    }

    private long u32(int off) {
        return le32(d, off) & 0xFFFFFFFFL;
    }

    static int le32(byte[] b, int off) {
        if (off + 4 > b.length) return 0;
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8) | ((b[off + 2] & 0xFF) << 16) | ((b[off + 3] & 0xFF) << 24);
    }

    static int le16(byte[] b, int off) {
        if (off + 2 > b.length) return 0;
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }
}
