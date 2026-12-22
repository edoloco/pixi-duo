package cl.pixiduo;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;

/**
 * Modo 3D (cubitos): dibuja el modelo girado (proyección paralela, como el pixel art isométrico), arma plantillas y
 * exporta. El modelo es un PDoc en modo 3D: x = columna, z = fila (0 = atrás), y = piso (capa).
 * Se dibuja de atrás hacia adelante (pintor) con Canvas.drawVertices: solo las caras que miran a la cámara y que no
 * tapa un cubito opaco del lado.
 */
final class Voxels {
    private Voxels() { }

    /** Caras: +x, −x, +y (arriba), −y, +z (frente), −z. */
    private static final int[][] N = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
    /** Luz fija: cuánto se aclara u oscurece cada cara. */
    private static final float[] SHADE = {0.80f, 0.68f, 1.0f, 0.45f, 0.90f, 0.60f};
    /** Esquinas de cada cara (sumadas a la esquina del cubito). */
    private static final int[][][] CORNERS = {
            {{1, 0, 0}, {1, 1, 0}, {1, 1, 1}, {1, 0, 1}},
            {{0, 0, 0}, {0, 0, 1}, {0, 1, 1}, {0, 1, 0}},
            {{0, 1, 0}, {0, 1, 1}, {1, 1, 1}, {1, 1, 0}},
            {{0, 0, 0}, {1, 0, 0}, {1, 0, 1}, {0, 0, 1}},
            {{0, 0, 1}, {1, 0, 1}, {1, 1, 1}, {0, 1, 1}},
            {{0, 0, 0}, {0, 1, 0}, {1, 1, 0}, {1, 0, 0}}};

    static final float ISO_YAW = 0.785398f, ISO_PITCH = 0.523599f;

    /** Escala (px por cubito) para que el modelo quepa entero en w × h con cualquier giro. */
    static float fitScale(PDoc d, float w, float h) {
        float diag = (float) Math.sqrt(d.w * d.w + d.h * d.h + d.layers.size() * d.layers.size());
        return Math.min(w, h) / Math.max(1, diag * 1.02f);
    }

    /**
     * Dibuja el modelo con su centro en (cx, cy). floor = piso marcado (−1 = ninguno); hideAbove = no dibujar los
     * pisos de más arriba (si no, se ven tenues). guides = piso de la base y el marco del piso actual.
     */
    static void draw(Canvas c, PDoc d, float cx, float cy, float s, float yaw, float pitch, int floor,
                     boolean hideAbove, boolean guides) {
        final int W = d.w, D = d.h, H = d.layers.size();
        if (W < 1 || D < 1 || H < 1) return;
        float cyw = (float) Math.cos(yaw), syw = (float) Math.sin(yaw), cp = (float) Math.cos(pitch), sp = (float) Math.sin(pitch);
        // proyección lineal (relativa al centro): pantalla x, pantalla y, profundidad (más = más cerca)
        final float sxX = s * cyw, sxZ = s * syw;
        final float syX = -s * sp * syw, syY = -s * cp, syZ = s * sp * cyw;
        final float dX = -cp * syw, dY = sp, dZ = cp * cyw;
        final float ox = cx - (sxX * W / 2f + sxZ * D / 2f), oy = cy - (syX * W / 2f + syY * H / 2f + syZ * D / 2f);
        boolean[] faceOn = new boolean[6];
        for (int f = 0; f < 6; f++) faceOn[f] = N[f][0] * dX + N[f][1] * dY + N[f][2] * dZ > 0.0001f;

        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        if (guides) { // la base: grilla del piso 0
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1, s / 14));
            p.setColor(0x33000000);
            int step = Math.max(1, Math.max(W, D) / 16);
            for (int x = 0; x <= W; x += step) c.drawLine(ox + sxX * x, oy + syX * x, ox + sxX * x + sxZ * D, oy + syX * x + syZ * D, p);
            for (int z = 0; z <= D; z += step) c.drawLine(ox + sxZ * z, oy + syZ * z, ox + sxZ * z + sxX * W, oy + syZ * z + syX * W, p);
            p.setColor(0x66000000);
            float[] q = {0, 0, W, 0, W, D, 0, D};
            for (int i = 0; i < 4; i++) {
                int j = (i + 1) % 4;
                c.drawLine(ox + sxX * q[i * 2] + sxZ * q[i * 2 + 1], oy + syX * q[i * 2] + syZ * q[i * 2 + 1],
                        ox + sxX * q[j * 2] + sxZ * q[j * 2 + 1], oy + syX * q[j * 2] + syZ * q[j * 2 + 1], p);
            }
        }

        // cubitos que se dibujan, ordenados de atrás hacia adelante
        int[][] px = new int[H][];
        int[] la = new int[H];
        boolean[] ghost = new boolean[H];
        for (int y = 0; y < H; y++) {
            PDoc.Layer L = d.layers.get(y);
            boolean hidden = !L.vis || L.alpha == 0 || (hideAbove && floor >= 0 && y > floor);
            px[y] = hidden ? null : L.cel(0);
            la[y] = L.alpha;
            ghost[y] = !hideAbove && floor >= 0 && y > floor;
        }
        long[] keys = new long[64];
        int n = 0;
        for (int y = 0; y < H; y++) {
            if (px[y] == null) continue;
            int[] a = px[y];
            for (int z = 0; z < D; z++)
                for (int x = 0; x < W; x++) {
                    int k = z * W + x;
                    if ((a[k] >>> 24) == 0) continue;
                    float depth = dX * x + dY * y + dZ * z;
                    int bits = Float.floatToIntBits(depth);
                    if (bits < 0) bits ^= 0x7FFFFFFF;
                    if (n == keys.length) keys = Arrays.copyOf(keys, n * 2);
                    keys[n++] = ((long) bits << 32) | ((long) (y * W * D + k) & 0xFFFFFFFFL);
                }
        }
        Arrays.sort(keys, 0, n);

        final int MAXF = 8000;
        float[] v = new float[MAXF * 8];
        int[] col = new int[MAXF * 4];
        short[] idx = new short[MAXF * 6];
        for (int i = 0; i < MAXF; i++) {
            int b = i * 4;
            idx[i * 6] = (short) b; idx[i * 6 + 1] = (short) (b + 1); idx[i * 6 + 2] = (short) (b + 2);
            idx[i * 6 + 3] = (short) b; idx[i * 6 + 4] = (short) (b + 2); idx[i * 6 + 5] = (short) (b + 3);
        }
        Paint vp = new Paint();
        int fn = 0, WD = W * D;
        for (int i = 0; i < n; i++) {
            int id = (int) keys[i], y = id / WD, k = id % WD, z = k / W, x = k % W;
            int color = px[y][k];
            int alpha = (color >>> 24) * la[y] / 255;
            if (ghost[y]) alpha = alpha * 56 / 255;
            if (alpha == 0) continue;
            for (int f = 0; f < 6; f++) {
                if (!faceOn[f]) continue;
                int nx = x + N[f][0], ny = y + N[f][1], nz = z + N[f][2];
                if (nx >= 0 && ny >= 0 && nz >= 0 && nx < W && ny < H && nz < D && px[ny] != null && ghost[ny] == ghost[y]
                        && (px[ny][nz * W + nx] >>> 24) == 255 && la[ny] == 255) continue; // la tapa un cubito opaco
                int sh = shade(color, SHADE[f], alpha);
                int[][] cc = CORNERS[f];
                for (int j = 0; j < 4; j++) {
                    int X = x + cc[j][0], Y = y + cc[j][1], Z = z + cc[j][2];
                    v[fn * 8 + j * 2] = ox + sxX * X + sxZ * Z;
                    v[fn * 8 + j * 2 + 1] = oy + syX * X + syY * Y + syZ * Z;
                    col[fn * 4 + j] = sh;
                }
                if (++fn == MAXF) { flush(c, v, col, idx, fn, vp); fn = 0; }
            }
        }
        if (fn > 0) flush(c, v, col, idx, fn, vp);

        if (guides && floor >= 0 && floor < H) { // marco del piso que se pinta en la mesa
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(2, s / 6));
            p.setColor(0xCC7E57C2);
            p.setPathEffect(new DashPathEffect(new float[]{Math.max(6, s), Math.max(4, s * 0.6f)}, 0));
            Path path = new Path();
            float fy = syY * floor;
            path.moveTo(ox, oy + fy);
            path.lineTo(ox + sxX * W, oy + syX * W + fy);
            path.lineTo(ox + sxX * W + sxZ * D, oy + syX * W + syZ * D + fy);
            path.lineTo(ox + sxZ * D, oy + syZ * D + fy);
            path.close();
            c.drawPath(path, p);
            p.setPathEffect(null);
        }
    }

    private static void flush(Canvas c, float[] v, int[] col, short[] idx, int faces, Paint p) {
        c.drawVertices(Canvas.VertexMode.TRIANGLES, faces * 8, v, 0, null, 0, col, 0, idx, 0, faces * 6, p);
    }

    private static int shade(int c, float f, int a) {
        int r = Math.min(255, (int) (((c >> 16) & 255) * f)), g = Math.min(255, (int) (((c >> 8) & 255) * f)),
                b = Math.min(255, (int) ((c & 255) * f));
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    // ---------------------------------------------------------------- exportar
    /** Imagen del modelo como se ve (fondo transparente), recortada a lo dibujado; size = lado mayor aprox. */
    static Bitmap render(PDoc d, int size, float yaw, float pitch) {
        Bitmap b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        draw(c, d, size / 2f, size / 2f, fitScale(d, size, size), yaw, pitch, -1, false, false);
        int[] px = new int[size * size];
        b.getPixels(px, 0, size, 0, 0, size, size);
        int x0 = size, y0 = size, x1 = -1, y1 = -1;
        for (int y = 0; y < size; y++)
            for (int x = 0; x < size; x++)
                if ((px[y * size + x] >>> 24) != 0) {
                    if (x < x0) x0 = x;
                    if (x > x1) x1 = x;
                    if (y < y0) y0 = y;
                    if (y > y1) y1 = y;
                }
        if (x1 < 0) return b;
        int pad = Math.max(2, size / 64);
        x0 = Math.max(0, x0 - pad); y0 = Math.max(0, y0 - pad);
        x1 = Math.min(size - 1, x1 + pad); y1 = Math.min(size - 1, y1 + pad);
        Bitmap r = Bitmap.createBitmap(b, x0, y0, x1 - x0 + 1, y1 - y0 + 1);
        if (r != b) b.recycle();
        return r;
    }

    /** Todos los pisos lado a lado (el de abajo a la izquierda), con 1 px de separación, ampliado scale veces. */
    static Bitmap strip(PDoc d, int scale) {
        int H = d.layers.size(), W = d.w * H + (H - 1), D = d.h;
        int[] out = new int[W * D];
        for (int y = 0; y < H; y++) {
            PDoc.Layer L = d.layers.get(y);
            for (int k = 0; k < d.w * d.h; k++) {
                int c = L.cel(0)[k];
                if ((c >>> 24) == 0) continue;
                out[(k / d.w) * W + y * (d.w + 1) + k % d.w] = PDoc.over(0, c, L.alpha);
            }
        }
        Bitmap b = Bitmap.createBitmap(W, D, Bitmap.Config.ARGB_8888);
        b.setHasAlpha(true);
        b.setPixels(out, 0, W, 0, 0, W, D);
        if (scale <= 1) return b;
        Bitmap s = Bitmap.createScaledBitmap(b, W * scale, D * scale, false);
        b.recycle();
        return s;
    }

    /**
     * Archivo .vox (MagicaVoxel, versión 150): tamaño, cubitos y paleta de hasta 255 colores (si hay más, cada
     * color va al más parecido). En MagicaVoxel z es la altura: x = columna, y = fila contada desde el frente, z = piso.
     */
    static void writeVox(OutputStream out, PDoc d) throws Exception {
        int W = d.w, D = d.h, H = d.layers.size();
        ArrayList<Integer> pal = new ArrayList<>();
        java.util.HashMap<Integer, Integer> map = new java.util.HashMap<>();
        ByteArrayOutputStream xyzi = new ByteArrayOutputStream();
        int count = 0;
        for (int y = 0; y < H; y++) {
            PDoc.Layer L = d.layers.get(y);
            if (!L.vis) continue;
            for (int k = 0; k < W * D; k++) {
                int c = L.cel(0)[k];
                if ((c >>> 24) == 0) continue;
                Integer i = map.get(c);
                if (i == null) {
                    if (pal.size() < 255) { pal.add(c); i = pal.size(); }
                    else i = nearest(pal, c);
                    map.put(c, i);
                }
                xyzi.write(k % W);
                xyzi.write(D - 1 - k / W);
                xyzi.write(y);
                xyzi.write(i);
                count++;
            }
        }
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        chunk(body, "SIZE", ints(W, D, H));
        ByteArrayOutputStream xz = new ByteArrayOutputStream();
        xz.write(ints(count));
        xz.write(xyzi.toByteArray());
        chunk(body, "XYZI", xz.toByteArray());
        byte[] rgba = new byte[1024];
        for (int i = 0; i < pal.size(); i++) {
            int c = pal.get(i);
            rgba[i * 4] = (byte) (c >> 16); rgba[i * 4 + 1] = (byte) (c >> 8); rgba[i * 4 + 2] = (byte) c; rgba[i * 4 + 3] = (byte) (c >>> 24);
        }
        chunk(body, "RGBA", rgba);
        out.write("VOX ".getBytes("US-ASCII"));
        out.write(ints(150));
        out.write("MAIN".getBytes("US-ASCII"));
        out.write(ints(0, body.size()));
        out.write(body.toByteArray());
    }

    private static int nearest(ArrayList<Integer> pal, int c) {
        int best = 1;
        long bd = Long.MAX_VALUE;
        for (int i = 0; i < pal.size(); i++) {
            int q = pal.get(i);
            long dr = ((q >> 16) & 255) - ((c >> 16) & 255), dg = ((q >> 8) & 255) - ((c >> 8) & 255), db = (q & 255) - (c & 255);
            long dd = dr * dr + dg * dg + db * db;
            if (dd < bd) { bd = dd; best = i + 1; }
        }
        return best;
    }

    private static void chunk(ByteArrayOutputStream o, String id, byte[] content) throws Exception {
        o.write(id.getBytes("US-ASCII"));
        o.write(ints(content.length, 0));
        o.write(content);
    }

    private static byte[] ints(int... a) {
        byte[] b = new byte[a.length * 4];
        for (int i = 0; i < a.length; i++) {
            b[i * 4] = (byte) a[i]; b[i * 4 + 1] = (byte) (a[i] >> 8); b[i * 4 + 2] = (byte) (a[i] >> 16); b[i * 4 + 3] = (byte) (a[i] >> 24);
        }
        return b;
    }

    // ---------------------------------------------------------------- plantillas para empezar
    static final String[] TEMPLATES = {"Vacío", "Esfera", "Pirámide", "Hongo", "Casita"};

    /** Un modelo nuevo (documento JSON en modo 3D) de W × D × H con la plantilla t. */
    static JSONObject template(int t, int W, int D, int H) throws Exception {
        int[][] v = new int[H][W * D];
        float cx = W / 2f, cz = D / 2f;
        for (int y = 0; y < H; y++)
            for (int z = 0; z < D; z++)
                for (int x = 0; x < W; x++) {
                    float a = x + 0.5f - cx, b = z + 0.5f - cz, yy = y + 0.5f;
                    int c = 0;
                    switch (t) {
                        case 1: { // esfera
                            float r = Math.min(Math.min(W, D), H) / 2f - 0.2f, e = yy - H / 2f;
                            if (a * a + b * b + e * e <= r * r) c = y > H * 0.7f ? 0xFF9CCC65 : 0xFF43A047;
                            break;
                        }
                        case 2: { // pirámide escalonada
                            int lvl = (int) (y * Math.min(W, D) / 2f / H);
                            if (Math.abs(a) <= cx - lvl && Math.abs(b) <= cz - lvl) c = (y / Math.max(1, H / 8)) % 2 == 0 ? 0xFFFB8C00 : 0xFFFDD835;
                            break;
                        }
                        case 3: { // hongo
                            float stem = Math.min(W, D) * 0.14f, capY = H * 0.45f, cap = Math.min(W, D) / 2f - 0.3f;
                            if (yy < capY && Math.abs(a) <= stem && Math.abs(b) <= stem) c = 0xFFF5F0DC;
                            else if (yy >= capY && yy < H * 0.85f) {
                                float rr = cap * (1 - (yy - capY) / (H * 0.85f - capY) * 0.55f);
                                if (a * a + b * b <= rr * rr) c = ((x * 7 + z * 3 + y) % 9 == 0) ? 0xFFFFFFFF : 0xFFE53935;
                            }
                            break;
                        }
                        case 4: { // casita: paredes, puerta y techo a dos aguas
                            int wallH = Math.max(2, H / 2);
                            boolean edge = x == 0 || z == 0 || x == W - 1 || z == D - 1;
                            if (y < wallH && edge) {
                                boolean door = z == D - 1 && Math.abs(a) < Math.max(1, W / 8f) && y < wallH * 0.6f;
                                if (!door) c = y == 0 ? 0xFF6B3E26 : 0xFFD9A066;
                            } else if (y >= wallH) {
                                float half = W / 2f - (y - wallH) * W / 2f / Math.max(1, H - wallH);
                                if (Math.abs(a) <= half) c = Math.abs(Math.abs(a) - half) < 1.2f ? 0xFFAC3232 : (y % 2 == 0 ? 0xFF8F2A2A : 0xFFAC3232);
                                if (Math.abs(a) < half - 1.2f && z != 0 && z != D - 1) c = 0;
                            }
                            break;
                        }
                    }
                    v[y][z * W + x] = c;
                }
        JSONObject o = new JSONObject();
        o.put("app", "pixi-duo").put("w", W).put("h", D).put("m", 1).put("n", H + 1);
        JSONArray a = new JSONArray();
        for (int y = 0; y < H; y++)
            a.put(new JSONObject().put("name", "Piso " + (y + 1)).put("vis", true).put("a", 255).put("px", PDoc.enc(v[y])));
        o.put("layers", a);
        return o;
    }
}
