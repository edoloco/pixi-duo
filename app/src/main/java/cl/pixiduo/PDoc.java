package cl.pixiduo;

import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * El dibujo: ancho × alto y capas de píxeles ARGB (0 = la de más abajo). Admite colores translúcidos.
 * Todo cambio entra por apply({op…}), igual en los dos teléfonos y en el mismo orden, así los dos tienen la misma
 * pila de deshacer.
 *
 * Órdenes: paint {l,c,b,p:[índices],g}, fill {l,x,y,c,b}, shift {l,dx,dy}, clear {l}, flip {l,v},
 * layerAdd {at}, layerDel {l}, layerMove {l,to}, layerDup {l}, layerMerge {l} (con la de abajo),
 * layerSet {l,name?,vis?,a?} (no se deshace), new {w,h,d?,m?}, load {doc}, copyBelow {l}, undo, redo.
 * paint con el mismo g (un trazo) se junta en un solo paso de deshacer.
 *
 * Modo 3D (mode = 1, cubitos): cada capa es un PISO (0 = el piso de abajo), w = ancho (x), h = fondo (filas; la fila
 * 0 es lo de atrás y la última el frente) y la cantidad de capas = alto. Así todas las herramientas y órdenes de
 * pixel art sirven igual para pintar cada piso.
 */
final class PDoc {
    static final int MAX = 512, MAX3 = 64, UNDO_MAX = 200;

    static final class Layer {
        String name;
        boolean vis = true;
        /** Opacidad de la capa, 0–255. */
        int alpha = 255;
        int[] px;

        Layer(String n, int[] p) { name = n; px = p; }
    }

    int w, h;
    /** 0 = pixel art, 1 = 3D (cubitos: las capas son pisos). */
    int mode;
    /** Para nombrar "Capa N". */
    int counter;
    final ArrayList<Layer> layers = new ArrayList<>();
    /** Cambia con todo cambio (los dibujos se rehacen). */
    int version;
    /** Cambia cuando cambian las capas (lista, nombres, visibilidad). */
    int sver;

    // ---------------------------------------------------------------- deshacer
    private static final class IntList {
        int[] a = new int[64];
        int n;

        void add(int v) {
            if (n == a.length) a = Arrays.copyOf(a, n * 2);
            a[n++] = v;
        }
    }

    private static final class Step {
        boolean struct;
        // píxeles
        Layer layer;
        int g = -1;
        final IntList idx = new IntList(), before = new IntList(), after = new IntList();
        // estructura: la lista de capas antes y después (las capas cambiadas son objetos nuevos)
        ArrayList<Layer> bl, al;
        int bw, bh, aw, ah, bc, ac, bm, am;
    }

    private final ArrayList<Step> undo = new ArrayList<>(), redo = new ArrayList<>();

    PDoc() { reset(32, 32); }

    private void reset(int nw, int nh) {
        w = nw;
        h = nh;
        layers.clear();
        layers.add(new Layer("Capa 1", new int[w * h]));
        counter = 2;
        version++;
        sver++;
    }

    Layer layer(int i) { return i >= 0 && i < layers.size() ? layers.get(i) : null; }

    boolean canUndo() { return !undo.isEmpty(); }

    boolean canRedo() { return !redo.isEmpty(); }

    // ---------------------------------------------------------------- órdenes
    boolean apply(JSONObject o) {
        boolean ok;
        switch (o.optString("op")) {
            case "paint": ok = paint(o); break;
            case "fill": ok = fill(o); break;
            case "shift": ok = shift(o); break;
            case "clear": { Layer L = layer(o.optInt("l", -1)); ok = L != null && diff(L, new int[w * h]); break; }
            case "copyBelow": {
                int l = o.optInt("l", -1);
                Layer L = layer(l), B = layer(l - 1);
                ok = L != null && B != null && diff(L, B.px.clone());
                break;
            }
            case "flip": ok = flip(o); break;
            case "layerSet": ok = layerSet(o); break;
            case "undo": ok = undo(); break;
            case "redo": ok = redo(); break;
            default: ok = struct(o);
        }
        if (ok) version++;
        return ok;
    }

    private void push(Step s) {
        undo.add(s);
        if (undo.size() > UNDO_MAX) undo.remove(0);
        redo.clear();
    }

    static boolean same(int a, int b) { return a == b || ((a >>> 24) == 0 && (b >>> 24) == 0); }

    private boolean paint(JSONObject o) {
        Layer L = layer(o.optInt("l", -1));
        JSONArray p = o.optJSONArray("p");
        if (L == null || p == null) return false;
        int c = o.optInt("c"), g = o.optInt("g", -1);
        boolean blend = o.optInt("b") == 1;
        Step s = null;
        if (g >= 0 && !undo.isEmpty()) {
            Step t = undo.get(undo.size() - 1);
            if (!t.struct && t.g == g && t.layer == L) s = t;
        }
        boolean fresh = s == null;
        if (fresh) { s = new Step(); s.layer = L; s.g = g; }
        int n = w * h;
        boolean any = false;
        for (int i = 0; i < p.length(); i++) {
            int k = p.optInt(i, -1);
            if (k < 0 || k >= n) continue;
            int old = L.px[k], nw = blend ? over(old, c, 255) : c;
            if ((nw >>> 24) == 0) nw = 0;
            if (same(old, nw)) continue;
            s.idx.add(k); s.before.add(old); s.after.add(nw);
            L.px[k] = nw;
            any = true;
        }
        if (!any) return false;
        if (fresh) push(s);
        return true;
    }

    /** Cambia los píxeles de la capa por np, guardando solo lo que cambió (un paso de deshacer). */
    private boolean diff(Layer L, int[] np) {
        Step s = new Step();
        s.layer = L;
        for (int k = 0; k < np.length; k++) {
            if (same(L.px[k], np[k])) continue;
            s.idx.add(k); s.before.add(L.px[k]); s.after.add(np[k]);
            L.px[k] = np[k];
        }
        if (s.idx.n == 0) return false;
        push(s);
        return true;
    }

    private boolean fill(JSONObject o) {
        Layer L = layer(o.optInt("l", -1));
        int x = o.optInt("x", -1), y = o.optInt("y", -1);
        if (L == null || x < 0 || y < 0 || x >= w || y >= h) return false;
        int c = o.optInt("c");
        boolean blend = o.optInt("b") == 1;
        int[] px = L.px;
        int target = px[y * w + x];
        if (!blend && same(target, c)) return false;
        int[] np = px.clone();
        boolean[] seen = new boolean[w * h];
        int[] q = new int[w * h];
        int qn = 0;
        q[qn++] = y * w + x;
        seen[y * w + x] = true;
        while (qn > 0) {
            int k = q[--qn];
            int nw = blend ? over(px[k], c, 255) : c;
            np[k] = (nw >>> 24) == 0 ? 0 : nw;
            int kx = k % w, ky = k / w;
            if (kx > 0 && !seen[k - 1] && same(px[k - 1], target)) { seen[k - 1] = true; q[qn++] = k - 1; }
            if (kx < w - 1 && !seen[k + 1] && same(px[k + 1], target)) { seen[k + 1] = true; q[qn++] = k + 1; }
            if (ky > 0 && !seen[k - w] && same(px[k - w], target)) { seen[k - w] = true; q[qn++] = k - w; }
            if (ky < h - 1 && !seen[k + w] && same(px[k + w], target)) { seen[k + w] = true; q[qn++] = k + w; }
        }
        return diff(L, np);
    }

    private boolean shift(JSONObject o) {
        Layer L = layer(o.optInt("l", -1));
        int dx = o.optInt("dx"), dy = o.optInt("dy");
        if (L == null || (dx == 0 && dy == 0)) return false;
        int[] np = new int[w * h];
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++) {
                int sx = x - dx, sy = y - dy;
                if (sx >= 0 && sy >= 0 && sx < w && sy < h) np[y * w + x] = L.px[sy * w + sx];
            }
        return diff(L, np);
    }

    private boolean flip(JSONObject o) {
        Layer L = layer(o.optInt("l", -1));
        if (L == null) return false;
        boolean v = o.optInt("v") == 1;
        int[] np = new int[w * h];
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++)
                np[y * w + x] = v ? L.px[(h - 1 - y) * w + x] : L.px[y * w + (w - 1 - x)];
        return diff(L, np);
    }

    /** Nombre, visibilidad y opacidad: se cambian en el lugar y no entran al deshacer. */
    private boolean layerSet(JSONObject o) {
        Layer L = layer(o.optInt("l", -1));
        if (L == null) return false;
        if (o.has("name")) L.name = o.optString("name", L.name);
        if (o.has("vis")) L.vis = o.optBoolean("vis", L.vis);
        if (o.has("a")) L.alpha = Math.max(0, Math.min(255, o.optInt("a", L.alpha)));
        sver++;
        return true;
    }

    private boolean struct(JSONObject o) {
        Step s = new Step();
        s.struct = true;
        s.bl = new ArrayList<>(layers);
        s.bw = w; s.bh = h; s.bc = counter; s.bm = mode;
        int l = o.optInt("l", -1), n = layers.size();
        switch (o.optString("op")) {
            case "layerAdd": {
                int at = Math.max(0, Math.min(n, o.optInt("at", n)));
                layers.add(at, new Layer((mode == 1 ? "Piso " : "Capa ") + counter++, new int[w * h]));
                break;
            }
            case "layerDel":
                if (n <= 1 || layer(l) == null) return false;
                layers.remove(l);
                break;
            case "layerMove": {
                int to = Math.max(0, Math.min(n - 1, o.optInt("to", l)));
                if (layer(l) == null || to == l) return false;
                layers.add(to, layers.remove(l));
                break;
            }
            case "layerDup": {
                Layer a = layer(l);
                if (a == null) return false;
                Layer b = new Layer(a.name + " copia", a.px.clone());
                b.vis = a.vis;
                b.alpha = a.alpha;
                layers.add(l + 1, b);
                break;
            }
            case "layerMerge": {
                Layer top = layer(l), bot = layer(l - 1);
                if (top == null || bot == null) return false;
                int[] np = bot.px.clone();
                if (top.vis) for (int k = 0; k < np.length; k++) np[k] = over(np[k], top.px[k], top.alpha);
                Layer m = new Layer(bot.name, np);
                m.vis = bot.vis;
                m.alpha = bot.alpha;
                layers.set(l - 1, m);
                layers.remove(l);
                break;
            }
            case "new": {
                int m = o.optInt("m", mode) == 1 ? 1 : 0, lim = m == 1 ? MAX3 : MAX;
                int nw = Math.max(1, Math.min(lim, o.optInt("w", 32))), nh = Math.max(1, Math.min(lim, o.optInt("h", 32)));
                int nd = m == 1 ? Math.max(1, Math.min(MAX3, o.optInt("d", 16))) : 1;
                w = nw; h = nh; mode = m;
                layers.clear();
                for (int i = 0; i < nd; i++) layers.add(new Layer((m == 1 ? "Piso " : "Capa ") + (i + 1), new int[w * h]));
                counter = nd + 1;
                break;
            }
            case "load": {
                PDoc t = parse(o.optJSONObject("doc"));
                if (t == null) return false;
                w = t.w; h = t.h; counter = t.counter; mode = t.mode;
                layers.clear();
                layers.addAll(t.layers);
                break;
            }
            default:
                return false;
        }
        s.al = new ArrayList<>(layers);
        s.aw = w; s.ah = h; s.ac = counter; s.am = mode;
        push(s);
        sver++;
        return true;
    }

    private boolean undo() {
        if (undo.isEmpty()) return false;
        Step s = undo.remove(undo.size() - 1);
        if (s.struct) {
            layers.clear();
            layers.addAll(s.bl);
            w = s.bw; h = s.bh; counter = s.bc; mode = s.bm;
            sver++;
        } else {
            for (int k = s.idx.n - 1; k >= 0; k--) s.layer.px[s.idx.a[k]] = s.before.a[k];
        }
        redo.add(s);
        return true;
    }

    private boolean redo() {
        if (redo.isEmpty()) return false;
        Step s = redo.remove(redo.size() - 1);
        if (s.struct) {
            layers.clear();
            layers.addAll(s.al);
            w = s.aw; h = s.ah; counter = s.ac; mode = s.am;
            sver++;
        } else {
            for (int k = 0; k < s.idx.n; k++) s.layer.px[s.idx.a[k]] = s.after.a[k];
        }
        undo.add(s);
        return true;
    }

    // ---------------------------------------------------------------- mezcla de colores
    /** s sobre d (sin premultiplicar), con la opacidad extra a (0–255). */
    static int over(int d, int s, int a) {
        int sa = ((s >>> 24) * a + 127) / 255;
        if (sa == 0) return d;
        int da = d >>> 24;
        if (sa == 255 || da == 0) return (sa << 24) | (s & 0xFFFFFF);
        int fa = da * (255 - sa) / 255;
        int oa = sa + fa;
        int r = (((s >> 16) & 255) * sa + ((d >> 16) & 255) * fa) / oa;
        int g = (((s >> 8) & 255) * sa + ((d >> 8) & 255) * fa) / oa;
        int b = ((s & 255) * sa + (d & 255) * fa) / oa;
        return (oa << 24) | (r << 16) | (g << 8) | b;
    }

    /** Lo que se ve: las capas visibles una sobre otra. moveL se dibuja corrida (dx, dy) mientras se arrastra. */
    void compose(int[] out, int moveL, int dx, int dy) {
        Arrays.fill(out, 0);
        for (int li = 0; li < layers.size(); li++) {
            Layer L = layers.get(li);
            if (!L.vis || L.alpha == 0) continue;
            boolean mv = li == moveL && (dx != 0 || dy != 0);
            for (int y = 0; y < h; y++)
                for (int x = 0; x < w; x++) {
                    int s;
                    if (mv) {
                        int sx = x - dx, sy = y - dy;
                        s = sx >= 0 && sy >= 0 && sx < w && sy < h ? L.px[sy * w + sx] : 0;
                    } else s = L.px[y * w + x];
                    if ((s >>> 24) == 0) continue;
                    int k = y * w + x;
                    out[k] = over(out[k], s, L.alpha);
                }
        }
    }

    /**
     * Modo 3D, la mesa: el piso l con el piso de abajo como guía tenue (30 %), para calzar lo que se construye encima.
     */
    void composeSlice(int[] out, int l, int moveL, int dx, int dy) {
        Arrays.fill(out, 0);
        Layer B = layer(l - 1), L = layer(l);
        if (B != null)
            for (int k = 0; k < out.length; k++) {
                int c = B.px[k], a = c >>> 24;
                if (a != 0) out[k] = ((a * 77 / 255) << 24) | (c & 0xFFFFFF);
            }
        if (L == null) return;
        boolean mv = l == moveL && (dx != 0 || dy != 0);
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++) {
                int s;
                if (mv) {
                    int sx = x - dx, sy = y - dy;
                    s = sx >= 0 && sy >= 0 && sx < w && sy < h ? L.px[sy * w + sx] : 0;
                } else s = L.px[y * w + x];
                if ((s >>> 24) == 0) continue;
                int k = y * w + x;
                out[k] = (s >>> 24) == 255 ? s : over(out[k], s, 255);
            }
    }

    // ---------------------------------------------------------------- guardar
    JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("app", "pixi-duo").put("w", w).put("h", h).put("n", counter).put("m", mode);
            JSONArray a = new JSONArray();
            for (Layer L : layers) {
                JSONObject j = new JSONObject();
                j.put("name", L.name).put("vis", L.vis).put("a", L.alpha).put("px", enc(L.px));
                a.put(j);
            }
            o.put("layers", a);
        } catch (Exception ignored) { }
        return o;
    }

    /** Carga entera (sin deshacer): al abrir la app o al conectarse. */
    boolean load(JSONObject d) {
        PDoc t = parse(d);
        if (t == null) return false;
        w = t.w; h = t.h; counter = t.counter; mode = t.mode;
        layers.clear();
        layers.addAll(t.layers);
        undo.clear();
        redo.clear();
        version++;
        sver++;
        return true;
    }

    static PDoc parse(JSONObject d) {
        if (d == null) return null;
        int w = d.optInt("w"), h = d.optInt("h");
        JSONArray a = d.optJSONArray("layers");
        if (w < 1 || h < 1 || w > MAX || h > MAX || a == null || a.length() == 0) return null;
        PDoc t = new PDoc();
        t.w = w; t.h = h;
        t.mode = d.optInt("m", 0) == 1 ? 1 : 0;
        t.layers.clear();
        for (int i = 0; i < a.length(); i++) {
            JSONObject j = a.optJSONObject(i);
            if (j == null) return null;
            int[] px = dec(j.optString("px"), w * h);
            if (px == null) return null;
            Layer L = new Layer(j.optString("name", "Capa " + (i + 1)), px);
            L.vis = j.optBoolean("vis", true);
            L.alpha = Math.max(0, Math.min(255, j.optInt("a", 255)));
            t.layers.add(L);
        }
        t.counter = Math.max(d.optInt("n", a.length() + 1), a.length() + 1);
        return t;
    }

    static String enc(int[] px) {
        byte[] b = new byte[px.length * 4];
        for (int i = 0; i < px.length; i++) {
            int v = px[i];
            b[i * 4] = (byte) (v >>> 24); b[i * 4 + 1] = (byte) (v >>> 16);
            b[i * 4 + 2] = (byte) (v >>> 8); b[i * 4 + 3] = (byte) v;
        }
        Deflater df = new Deflater(Deflater.BEST_SPEED);
        df.setInput(b);
        df.finish();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        while (!df.finished()) { int n = df.deflate(buf); out.write(buf, 0, n); }
        df.end();
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
    }

    static int[] dec(String s, int n) {
        try {
            byte[] z = Base64.decode(s, Base64.NO_WRAP);
            Inflater in = new Inflater();
            in.setInput(z);
            byte[] b = new byte[n * 4];
            int got = 0;
            while (got < b.length && !in.finished()) {
                int k = in.inflate(b, got, b.length - got);
                if (k == 0 && (in.needsInput() || in.needsDictionary())) break;
                got += k;
            }
            in.end();
            if (got != b.length) return null;
            int[] px = new int[n];
            for (int i = 0; i < n; i++)
                px[i] = ((b[i * 4] & 255) << 24) | ((b[i * 4 + 1] & 255) << 16) | ((b[i * 4 + 2] & 255) << 8) | (b[i * 4 + 3] & 255);
            return px;
        } catch (Exception e) { return null; }
    }
}
