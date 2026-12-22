package cl.pixiduo;

import java.util.ArrayList;

/**
 * Lee un GIF (animado o no) cuadro por cuadro, con transparencia, entrelazado y los modos de desecho, para volver a
 * abrir en Pixi Duo las animaciones exportadas. Si el GIF es más grande que el máximo del dibujo, cada cuadro se
 * achica tomando el píxel del centro de cada bloque de shrink × shrink.
 */
final class GifReader {
    private GifReader() { }

    static final class Result {
        int w, h, shrink = 1;
        final ArrayList<int[]> frames = new ArrayList<>();
        final ArrayList<Integer> dur = new ArrayList<>();
    }

    static boolean isGif(byte[] b) {
        return b.length > 6 && b[0] == 'G' && b[1] == 'I' && b[2] == 'F' && b[3] == '8';
    }

    static Result read(byte[] b, int max, int maxFrames, long maxPixels) throws Exception {
        int[] p = {6};
        int W = u16(b, p), H = u16(b, p);
        int packed = u8(b, p);
        p[0] += 2; // fondo y proporción
        if (W < 1 || H < 1) throw new Exception("GIF sin tamaño");
        int[] global = (packed & 0x80) != 0 ? table(b, p, 1 << ((packed & 7) + 1)) : null;
        Result r = new Result();
        r.shrink = (int) Math.ceil(Math.max(W, H) / (double) max);
        int k = r.shrink, off = k / 2;
        r.w = Math.max(1, W / k);
        r.h = Math.max(1, H / k);
        int[] canvas = new int[W * H];
        int disposal = 0, delay = 0, trans = -1;
        long used = 0;
        while (p[0] < b.length) {
            int c = u8(b, p);
            if (c == 0x3B) break;
            if (c == 0x21) {
                int label = u8(b, p);
                if (label == 0xF9) {
                    int size = u8(b, p);
                    int start = p[0];
                    int pk = u8(b, p);
                    delay = u16(b, p);
                    int ti = u8(b, p);
                    disposal = (pk >> 2) & 7;
                    trans = (pk & 1) != 0 ? ti : -1;
                    p[0] = start + size;
                    skipBlocks(b, p);
                } else skipBlocks(b, p);
                continue;
            }
            if (c != 0x2C) break; // algo raro: se queda con lo leído
            int ix = u16(b, p), iy = u16(b, p), iw = u16(b, p), ih = u16(b, p), ipk = u8(b, p);
            int[] tab = (ipk & 0x80) != 0 ? table(b, p, 1 << ((ipk & 7) + 1)) : global;
            boolean inter = (ipk & 0x40) != 0;
            int minBits = u8(b, p);
            byte[] data = blocks(b, p);
            if (tab == null) throw new Exception("GIF sin paleta");
            byte[] idx = lzw(data, minBits, iw * ih);
            int[] saved = disposal == 3 ? canvas.clone() : null;
            int[] rows = rowOrder(ih, inter);
            for (int y = 0; y < ih; y++) {
                int cy = iy + rows[y];
                if (cy < 0 || cy >= H) continue;
                for (int x = 0; x < iw; x++) {
                    int cx = ix + x;
                    if (cx < 0 || cx >= W) continue;
                    int i = idx[y * iw + x] & 255;
                    if (i == trans || i >= tab.length) continue;
                    canvas[cy * W + cx] = 0xFF000000 | tab[i];
                }
            }
            int[] fr = new int[r.w * r.h];
            for (int y = 0; y < r.h; y++)
                for (int x = 0; x < r.w; x++)
                    fr[y * r.w + x] = canvas[Math.min(H - 1, y * k + off) * W + Math.min(W - 1, x * k + off)];
            r.frames.add(fr);
            r.dur.add(delay <= 1 ? 100 : delay * 10);
            used += fr.length;
            if (r.frames.size() >= maxFrames || used >= maxPixels) break;
            if (disposal == 2) {
                for (int y = Math.max(0, iy); y < Math.min(H, iy + ih); y++)
                    for (int x = Math.max(0, ix); x < Math.min(W, ix + iw); x++) canvas[y * W + x] = 0;
            } else if (disposal == 3 && saved != null) canvas = saved;
            disposal = 0;
            delay = 0;
            trans = -1;
        }
        if (r.frames.isEmpty()) throw new Exception("El GIF no tiene cuadros");
        return r;
    }

    private static int[] rowOrder(int h, boolean inter) {
        int[] r = new int[h];
        if (!inter) { for (int i = 0; i < h; i++) r[i] = i; return r; }
        int n = 0;
        int[][] pass = {{0, 8}, {4, 8}, {2, 4}, {1, 2}};
        for (int[] ps : pass) for (int y = ps[0]; y < h; y += ps[1]) r[n++] = y;
        return r;
    }

    private static byte[] lzw(byte[] data, int minBits, int count) {
        byte[] out = new byte[count];
        int clear = 1 << minBits, eoi = clear + 1;
        short[] prefix = new short[4096];
        byte[] suffix = new byte[4096], stack = new byte[4097];
        for (int i = 0; i < clear; i++) suffix[i] = (byte) i;
        int bits = minBits + 1, mask = (1 << bits) - 1, next = eoi + 1, old = -1, first = 0;
        int acc = 0, nb = 0, pos = 0, o = 0;
        while (o < count) {
            while (nb < bits) {
                if (pos >= data.length) return out;
                acc |= (data[pos++] & 255) << nb;
                nb += 8;
            }
            int code = acc & mask;
            acc >>>= bits;
            nb -= bits;
            if (code == clear) { bits = minBits + 1; mask = (1 << bits) - 1; next = eoi + 1; old = -1; continue; }
            if (code == eoi) break;
            if (old == -1) {
                if (code >= clear) break;
                out[o++] = suffix[code];
                old = code;
                first = code;
                continue;
            }
            int in = code, sp = 0;
            if (code >= next) { stack[sp++] = (byte) first; code = old; }
            while (code > clear && sp < 4096) { stack[sp++] = suffix[code]; code = prefix[code]; }
            first = suffix[code] & 255;
            stack[sp++] = (byte) first;
            if (next < 4096) {
                prefix[next] = (short) old;
                suffix[next] = (byte) first;
                next++;
                if ((next & mask) == 0 && next < 4096) { bits++; mask = (1 << bits) - 1; }
            }
            old = in;
            while (sp > 0 && o < count) out[o++] = stack[--sp];
        }
        return out;
    }

    private static int[] table(byte[] b, int[] p, int n) {
        int[] t = new int[n];
        for (int i = 0; i < n && p[0] + 2 < b.length; i++) {
            t[i] = ((b[p[0]] & 255) << 16) | ((b[p[0] + 1] & 255) << 8) | (b[p[0] + 2] & 255);
            p[0] += 3;
        }
        return t;
    }

    private static byte[] blocks(byte[] b, int[] p) {
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
        while (p[0] < b.length) {
            int n = b[p[0]++] & 255;
            if (n == 0) break;
            int m = Math.min(n, b.length - p[0]);
            o.write(b, p[0], m);
            p[0] += n;
        }
        return o.toByteArray();
    }

    private static void skipBlocks(byte[] b, int[] p) {
        while (p[0] < b.length) {
            int n = b[p[0]++] & 255;
            if (n == 0) break;
            p[0] += n;
        }
    }

    private static int u8(byte[] b, int[] p) { return p[0] < b.length ? b[p[0]++] & 255 : 0; }

    private static int u16(byte[] b, int[] p) { return u8(b, p) | (u8(b, p) << 8); }
}
