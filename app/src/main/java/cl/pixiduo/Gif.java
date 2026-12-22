package cl.pixiduo;

import java.io.ByteArrayOutputStream;
import java.util.HashMap;
import java.util.LinkedHashMap;

/**
 * GIF animado (GIF89a, Java puro): paleta común de hasta 255 colores + 1 transparente, cada cuadro con su
 * duración, repetir siempre. GIF no tiene transparencia parcial: sobre fondo transparente, lo que tiene menos de la
 * mitad de opacidad queda transparente y lo demás opaco; con fondo de color se mezcla sobre ese color.
 * Cada píxel se agranda scale veces (sin suavizar).
 */
final class Gif {
    private Gif() { }

    /** frames = lo que se ve en cada cuadro (w × h, ARGB). bg = 0 para fondo transparente, o un color opaco. */
    static byte[] encode(int[][] frames, int w, int h, int[] durMs, int scale, int bg) {
        int n = frames.length;
        // 1) aplanar (sin transparencia parcial) y contar colores
        int[][] flat = new int[n][];
        LinkedHashMap<Integer, Integer> count = new LinkedHashMap<>();
        boolean anyClear = false;
        for (int f = 0; f < n; f++) {
            int[] src = frames[f], dst = new int[src.length];
            for (int k = 0; k < src.length; k++) {
                int c = src[k];
                int v;
                if (bg != 0) v = 0xFF000000 | (PDoc.over(bg, c, 255) & 0xFFFFFF);
                else v = (c >>> 24) < 128 ? 0 : 0xFF000000 | (c & 0xFFFFFF);
                dst[k] = v;
                if (v == 0) anyClear = true;
                else count.merge(v, 1, Integer::sum);
            }
            flat[f] = dst;
        }
        // 2) paleta: los 255 colores más usados (los demás van al más parecido)
        Integer[] cols = count.keySet().toArray(new Integer[0]);
        java.util.Arrays.sort(cols, (a, b) -> count.get(b) - count.get(a));
        int base = anyClear ? 1 : 0, max = 256 - base;
        int pn = Math.min(cols.length, max);
        int[] pal = new int[Math.max(2, base + pn)];
        HashMap<Integer, Integer> index = new HashMap<>();
        for (int i = 0; i < pn; i++) { pal[base + i] = cols[i]; index.put(cols[i], base + i); }
        int bits = 1;
        while ((1 << bits) < pal.length) bits++;
        int size = 1 << bits;

        ByteArrayOutputStream o = new ByteArrayOutputStream();
        int W = w * scale, H = h * scale;
        ascii(o, "GIF89a");
        short16(o, W);
        short16(o, H);
        o.write(0x80 | 0x70 | (bits - 1));
        o.write(0);
        o.write(0);
        for (int i = 0; i < size; i++) {
            int c = i < pal.length ? pal[i] : 0;
            o.write((c >> 16) & 255); o.write((c >> 8) & 255); o.write(c & 255);
        }
        // repetir siempre
        o.write(0x21); o.write(0xFF); o.write(11); ascii(o, "NETSCAPE2.0"); o.write(3); o.write(1); short16(o, 0); o.write(0);

        byte[] idx = new byte[W * H];
        for (int f = 0; f < n; f++) {
            int[] src = flat[f];
            for (int y = 0; y < H; y++)
                for (int x = 0; x < W; x++) {
                    int c = src[(y / scale) * w + x / scale];
                    int i;
                    if (c == 0) i = 0;
                    else {
                        Integer q = index.get(c);
                        if (q == null) { q = nearest(pal, base, c); index.put(c, q); }
                        i = q;
                    }
                    idx[y * W + x] = (byte) i;
                }
            int cs = Math.max(2, Math.round(durMs[f] / 10f));
            o.write(0x21); o.write(0xF9); o.write(4);
            o.write((2 << 2) | (anyClear ? 1 : 0)); // desecho 2: limpiar antes del siguiente
            short16(o, cs);
            o.write(0);
            o.write(0);
            o.write(0x2C);
            short16(o, 0); short16(o, 0); short16(o, W); short16(o, H);
            o.write(0);
            lzw(o, idx, Math.max(2, bits));
        }
        o.write(0x3B);
        return o.toByteArray();
    }

    private static int nearest(int[] pal, int base, int c) {
        int best = base;
        long bd = Long.MAX_VALUE;
        for (int i = base; i < pal.length; i++) {
            int q = pal[i];
            long dr = ((q >> 16) & 255) - ((c >> 16) & 255), dg = ((q >> 8) & 255) - ((c >> 8) & 255), db = (q & 255) - (c & 255);
            long d = dr * dr * 3 + dg * dg * 4 + db * db * 2;
            if (d < bd) { bd = d; best = i; }
        }
        return best;
    }

    /** LZW de GIF, en sub-bloques de hasta 255 bytes. */
    private static void lzw(ByteArrayOutputStream o, byte[] data, int minBits) {
        o.write(minBits);
        final int clear = 1 << minBits, eoi = clear + 1;
        HashMap<Integer, Integer> dict = new HashMap<>();
        int next = eoi + 1, bits = minBits + 1;
        Block b = new Block(o);
        b.put(clear, bits);
        int prefix = data.length > 0 ? data[0] & 255 : 0;
        for (int i = 1; i < data.length; i++) {
            int k = data[i] & 255, key = (prefix << 8) | k;
            Integer code = dict.get(key);
            if (code != null) { prefix = code; continue; }
            b.put(prefix, bits);
            if (next < 4096) {
                dict.put(key, next++);
                if (next > (1 << bits) && bits < 12) bits++;
            } else {
                b.put(clear, bits);
                dict.clear();
                next = eoi + 1;
                bits = minBits + 1;
            }
            prefix = k;
        }
        if (data.length > 0) b.put(prefix, bits);
        if (next >= (1 << bits) && bits < 12) bits++; // el lector ya agregó la última entrada
        b.put(eoi, bits);
        b.end();
    }

    private static final class Block {
        final ByteArrayOutputStream o;
        final byte[] buf = new byte[255];
        int n, acc, nb;

        Block(ByteArrayOutputStream o) { this.o = o; }

        void put(int code, int bits) {
            acc |= code << nb;
            nb += bits;
            while (nb >= 8) { byteOut(acc & 255); acc >>>= 8; nb -= 8; }
        }

        void byteOut(int v) {
            buf[n++] = (byte) v;
            if (n == 255) { o.write(255); o.write(buf, 0, 255); n = 0; }
        }

        void end() {
            if (nb > 0) { byteOut(acc & 255); acc = 0; nb = 0; }
            if (n > 0) { o.write(n); o.write(buf, 0, n); n = 0; }
            o.write(0);
        }
    }

    private static void short16(ByteArrayOutputStream o, int v) { o.write(v & 255); o.write((v >> 8) & 255); }

    private static void ascii(ByteArrayOutputStream o, String s) { for (int i = 0; i < s.length(); i++) o.write(s.charAt(i)); }
}
