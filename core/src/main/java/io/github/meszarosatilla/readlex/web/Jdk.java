package io.github.meszarosatilla.readlex.web;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.Base64;

import org.teavm.jso.JSBody;

/** The few calls of the Java library that TeaVM does not have. */
public final class Jdk {
    private Jdk() {
    }

    public static byte[] readAllBytes(File f) throws IOException {
        byte[] d = new byte[(int) f.length()];
        int n = 0;
        try (FileInputStream in = new FileInputStream(f)) {
            while (n < d.length) {
                int r = in.read(d, n, d.length - n);
                if (r <= 0) throw new IOException("short read");
                n += r;
            }
        }
        return d;
    }

    /** Unicode normalisation; form is "NFC" or "NFD". */
    @JSBody(params = {"s", "form"}, script = "return s.normalize(form);")
    public static native String normalize(String s, String form);

    /** Base64 that tolerates line breaks and other foreign characters. */
    public static byte[] base64Mime(String s) {
        return base64Mime(s.getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
    }

    public static byte[] base64Mime(byte[] s) {
        ByteArrayOutputStream o = new ByteArrayOutputStream(s.length);
        for (byte c : s)
            if (c >= 'A' && c <= 'Z' || c >= 'a' && c <= 'z' || c >= '0' && c <= '9' || c == '+' || c == '/') o.write(c);
        int extra = o.size() % 4;
        byte[] d = o.toByteArray();
        if (extra == 1) d = java.util.Arrays.copyOf(d, d.length - 1);
        else if (extra != 0) for (; extra < 4; extra++) {
            o.write('=');
            d = o.toByteArray();
        }
        return Base64.getDecoder().decode(d);
    }

    public static int compareUnsigned(byte[] a, byte[] b) {
        int n = Math.min(a.length, b.length);
        for (int i = 0; i < n; i++) {
            int x = a[i] & 0xFF, y = b[i] & 0xFF;
            if (x != y) return x - y;
        }
        return a.length - b.length;
    }
}
