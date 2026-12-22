package cl.pixiduo;

import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * El dibujo: ancho × alto, capas (0 = la de más abajo) y CUADROS de animación (cada capa tiene un dibujo por cuadro,
 * `cels`, y cada cuadro su duración en ms, `dur`). Píxeles ARGB sin premultiplicar: admite colores translúcidos.
 * Todo cambio entra por apply({op…}), igual en los dos teléfonos y en el mismo orden, así los dos tienen la misma
 * pila de deshacer.
 *
 * Órdenes (f = cuadro, 0 si falta): paint {l,f,c,b,p:[índices],g}, fill {l,f,x,y,c,b}, shift {l,f,dx,dy},
 * clear {l,f}, flip {l,f,v}, copyBelow {l,f}, layerAdd {at}, layerDel {l}, layerMove {l,to}, layerDup {l},
 * layerMerge {l} (con la de abajo, todos los cuadros), layerSet {l,name?,vis?,a?} (no se deshace),
 * frameAdd {at, src?} (cuadro nuevo vacío, o copia del cuadro src), frameDel {f}, frameMove {f,to},
 * frameDur {f, ms} o {all:true, ms}, shrink {k} (achicar ÷k: cada bloque k × k pasa a ser un píxel; toma el del
 * centro), new {w,h,d?,m?}, load {doc}, undo, redo.
 * paint con el mismo g (un trazo; el texto con contorno también) se junta en un solo paso de deshacer.
 *
 * Modo 3D (mode = 1, cubitos): cada capa es un PISO (0 = el piso de abajo), w = ancho (x), h = fondo (filas; la fila
 * 0 es lo de atrás y la última el frente) y la cantidad de capas = alto. Así todas las herramientas y órdenes de
 * pixel art sirven igual para pintar cada piso. En 3D hay un solo cuadro (la animación es del pixel art).
 */
final class PDoc {
    static final int MAX = 512, MAX3 = 64, UNDO_MAX = 200, MAX_FRAMES = 400, DUR = 100;

    static final class Layer {
        String name;
        boolean vis = true;
        /** Opacidad de la capa, 0–255. */
        int alpha = 255;
        /** Un dibujo por cuadro. */
        final ArrayList<int[]> cels;

        Layer(String n, ArrayList<int[]> c) { name = n; cels = c; }

        Layer(String n, int[] first) { name = n; cels = new ArrayList<>(); cels.add(first); }

        /** El dibujo del cuadro f (el más cercano si f no existe). */
        int[] cel(int f) { return cels.get(Math.max(0, Math.min(cels.size() - 1, f))); }

        Layer withCels(ArrayList<int[]> c) {
            Layer L = new Layer(name, c);
            L.vis = vis;
            L.alpha = alpha;
            return L;
        }
    }

    int w, h;
    /** 0 = pixel art, 1 = 3D (cubitos: las capas son pisos). */
    int mode;
    /** Para nombrar "Capa N". */
    int counter;
    final ArrayList<Layer> layers = new ArrayList<>();
    /** Duración de cada cuadro (ms). Su largo es la cantidad de cuadros. */
    ArrayList<Integer> dur = new ArrayList<>();
    /** Cambia con todo cambio (los dibujos se rehacen). */
    int version;
    /** Cambia cuando cambian las capas o los cuadros (lista, nombres, visibilidad, duraciones). */
    int sver;
    /** Cuántas veces cambió cada dibujo (para rehacer solo las miniaturas que cambiaron). */
    private final IdentityHashMap<int[], Integer> celVer = new IdentityHashMap<>();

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
        // píxeles: el dibujo tocado
        int[] arr;
        int g = -1;
        final IntList idx = new IntList(), before = new IntList(), after = new IntList();
        // estructura: la lista de capas y las duraciones antes y después (las capas cambiadas son objetos nuevos)
        ArrayList<Layer> bl, al;
        ArrayList<Integer> bd, ad;
        int bw, bh, aw, ah, bc, ac, bm, am;
    }

    private final ArrayList<Step> undo = new ArrayList<>(), redo = new ArrayList<>();

    PDoc() {
        w = 32;
        h = 32;
        layers.add(new Layer("Capa 1", new int[w * h]));
        dur.add(DUR);
        counter = 2;
    }

    Layer layer(int i) { return i >= 0 && i < layers.size() ? layers.get(i) : null; }

    int frames() { return dur.size(); }

    int dur(int f) { return f >= 0 && f < dur.size() ? dur.get(f) : DUR; }

    /** Duración total de la animación (ms). */
    int total() { int t = 0; for (int d : dur) t += d; return t; }

    boolean canUndo() { return !undo.isEmpty(); }

    boolean canRedo() { return !redo.isEmpty(); }

    private void touch(int[] a) { Integer v = celVer.get(a); celVer.put(a, v == null ? 1 : v + 1); }

    /** Huella del cuadro f: cambia si cambia algo de lo que se ve en ese cuadro. */
    long frameKey(int f) {
        long k = sver * 1000003L + w * 31L + h;
        for (Layer L : layers) {
            int[] a = L.cel(f);
            Integer v = celVer.get(a);
            k = k * 31 + System.identityHashCode(a) * 7L + (v == null ? 0 : v) + (L.vis ? 1 : 0) * 13L + L.alpha;
        }
        return k;
    }

    /** El dibujo de la capa l en el cuadro f (null si no hay). */
    private int[] arr(JSONObject o) {
        Layer L = layer(o.optInt("l", -1));
        int f = o.optInt("f", 0);
        if (L == null || f < 0 || f >= L.cels.size()) return null;
        return L.cels.get(f);
    }

    // ---------------------------------------------------------------- órdenes
    boolean apply(JSONObject o) {
        boolean ok;
        switch (o.optString("op")) {
            case "paint": ok = paint(o); break;
            case "fill": ok = fill(o); break;
            case "shift": ok = shift(o); break;
            case "clear": { int[] a = arr(o); ok = a != null && diff(a, new int[w * h]); break; }
            case "copyBelow": {
                int l = o.optInt("l", -1), f = o.optInt("f", 0);
                Layer L = layer(l), B = layer(l - 1);
                ok = L != null && B != null && f >= 0 && f < frames() && diff(L.cels.get(f), B.cels.get(f).clone());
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
        int[] A = arr(o);
        JSONArray p = o.optJSONArray("p");
        if (A == null || p == null) return false;
        int c = o.optInt("c"), g = o.optInt("g", -1);
        boolean blend = o.optInt("b") == 1;
        Step s = null;
        if (g >= 0 && !undo.isEmpty()) {
            Step t = undo.get(undo.size() - 1);
            if (!t.struct && t.g == g && t.arr == A) s = t;
        }
        boolean fresh = s == null;
        if (fresh) { s = new Step(); s.arr = A; s.g = g; }
        int n = w * h;
        boolean any = false;
        for (int i = 0; i < p.length(); i++) {
            int k = p.optInt(i, -1);
            if (k < 0 || k >= n) continue;
            int old = A[k], nw = blend ? over(old, c, 255) : c;
            if ((nw >>> 24) == 0) nw = 0;
            if (same(old, nw)) continue;
            s.idx.add(k); s.before.add(old); s.after.add(nw);
            A[k] = nw;
            any = true;
        }
        if (!any) return false;
        touch(A);
        if (fresh) push(s);
        return true;
    }

    /** Cambia los píxeles del dibujo A por np, guardando solo lo que cambió (un paso de deshacer). */
    private boolean diff(int[] A, int[] np) {
        Step s = new Step();
        s.arr = A;
        for (int k = 0; k < np.length; k++) {
            if (same(A[k], np[k])) continue;
            s.idx.add(k); s.before.add(A[k]); s.after.add(np[k]);
            A[k] = np[k];
        }
        if (s.idx.n == 0) return false;
        touch(A);
        push(s);
        return true;
    }

    private boolean fill(JSONObject o) {
        int[] px = arr(o);
        int x = o.optInt("x", -1), y = o.optInt("y", -1);
        if (px == null || x < 0 || y < 0 || x >= w || y >= h) return false;
        int c = o.optInt("c");
        boolean blend = o.optInt("b") == 1;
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
        return diff(px, np);
    }

    private boolean shift(JSONObject o) {
        int[] A = arr(o);
        int dx = o.optInt("dx"), dy = o.optInt("dy");
        if (A == null || (dx == 0 && dy == 0)) return false;
        int[] np = new int[w * h];
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++) {
                int sx = x - dx, sy = y - dy;
                if (sx >= 0 && sy >= 0 && sx < w && sy < h) np[y * w + x] = A[sy * w + sx];
            }
        return diff(A, np);
    }

    private boolean flip(JSONObject o) {
        int[] A = arr(o);
        if (A == null) return false;
        boolean v = o.optInt("v") == 1;
        int[] np = new int[w * h];
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++)
                np[y * w + x] = v ? A[(h - 1 - y) * w + x] : A[y * w + (w - 1 - x)];
        return diff(A, np);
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

    private ArrayList<int[]> emptyCels() {
        ArrayList<int[]> c = new ArrayList<>();
        for (int i = 0; i < frames(); i++) c.add(new int[w * h]);
        return c;
    }

    private boolean struct(JSONObject o) {
        Step s = new Step();
        s.struct = true;
        s.bl = new ArrayList<>(layers);
        s.bd = new ArrayList<>(dur);
        s.bw = w; s.bh = h; s.bc = counter; s.bm = mode;
        int l = o.optInt("l", -1), n = layers.size(), F = frames();
        switch (o.optString("op")) {
            case "layerAdd": {
                int at = Math.max(0, Math.min(n, o.optInt("at", n)));
                layers.add(at, new Layer((mode == 1 ? "Piso " : "Capa ") + counter++, emptyCels()));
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
                ArrayList<int[]> c = new ArrayList<>();
                for (int[] p : a.cels) c.add(p.clone());
                Layer b = a.withCels(c);
                b.name = a.name + " copia";
                layers.add(l + 1, b);
                break;
            }
            case "layerMerge": {
                Layer top = layer(l), bot = layer(l - 1);
                if (top == null || bot == null) return false;
                ArrayList<int[]> c = new ArrayList<>();
                for (int f = 0; f < F; f++) {
                    int[] np = bot.cels.get(f).clone(), tp = top.cels.get(f);
                    if (top.vis) for (int k = 0; k < np.length; k++) np[k] = over(np[k], tp[k], top.alpha);
                    c.add(np);
                }
                layers.set(l - 1, bot.withCels(c));
                layers.remove(l);
                break;
            }
            case "frameAdd": {
                if (mode == 1 || F >= MAX_FRAMES) return false;
                int at = Math.max(0, Math.min(F, o.optInt("at", F))), src = o.optInt("src", -1);
                if (src >= F) src = -1;
                for (int i = 0; i < n; i++) {
                    Layer L = layers.get(i);
                    ArrayList<int[]> c = new ArrayList<>(L.cels);
                    c.add(at, src >= 0 ? L.cels.get(src).clone() : new int[w * h]);
                    layers.set(i, L.withCels(c));
                }
                dur.add(at, src >= 0 ? dur.get(src) : at > 0 ? dur.get(at - 1) : DUR);
                break;
            }
            case "frameDel": {
                int f = o.optInt("f", -1);
                if (F <= 1 || f < 0 || f >= F) return false;
                for (int i = 0; i < n; i++) {
                    Layer L = layers.get(i);
                    ArrayList<int[]> c = new ArrayList<>(L.cels);
                    c.remove(f);
                    layers.set(i, L.withCels(c));
                }
                dur.remove(f);
                break;
            }
            case "frameMove": {
                int f = o.optInt("f", -1), to = Math.max(0, Math.min(F - 1, o.optInt("to", f)));
                if (f < 0 || f >= F || to == f) return false;
                for (int i = 0; i < n; i++) {
                    Layer L = layers.get(i);
                    ArrayList<int[]> c = new ArrayList<>(L.cels);
                    c.add(to, c.remove(f));
                    layers.set(i, L.withCels(c));
                }
                dur.add(to, dur.remove(f));
                break;
            }
            case "frameDur": {
                int ms = Math.max(10, Math.min(10000, o.optInt("ms", DUR)));
                boolean any = false;
                if (o.optBoolean("all")) {
                    for (int f = 0; f < F; f++) if (dur.get(f) != ms) { dur.set(f, ms); any = true; }
                } else {
                    int f = o.optInt("f", -1);
                    if (f >= 0 && f < F && dur.get(f) != ms) { dur.set(f, ms); any = true; }
                }
                if (!any) return false;
                break;
            }
            case "shrink": {
                int k = o.optInt("k", 1);
                if (mode == 1 || k < 2 || (w / k < 1 && h / k < 1)) return false;
                int nw = Math.max(1, w / k), nh = Math.max(1, h / k), off = k / 2;
                for (int i = 0; i < n; i++) {
                    Layer L = layers.get(i);
                    ArrayList<int[]> c = new ArrayList<>();
                    for (int[] a : L.cels) {
                        int[] np = new int[nw * nh];
                        for (int y = 0; y < nh; y++)
                            for (int x = 0; x < nw; x++)
                                np[y * nw + x] = a[Math.min(h - 1, y * k + off) * w + Math.min(w - 1, x * k + off)];
                        c.add(np);
                    }
                    layers.set(i, L.withCels(c));
                }
                w = nw;
                h = nh;
                break;
            }
            case "new": {
                int m = o.optInt("m", mode) == 1 ? 1 : 0, lim = m == 1 ? MAX3 : MAX;
                int nw = Math.max(1, Math.min(lim, o.optInt("w", 32))), nh = Math.max(1, Math.min(lim, o.optInt("h", 32)));
                int nd = m == 1 ? Math.max(1, Math.min(MAX3, o.optInt("d", 16))) : 1;
                w = nw; h = nh; mode = m;
                layers.clear();
                for (int i = 0; i < nd; i++) layers.add(new Layer((m == 1 ? "Piso " : "Capa ") + (i + 1), new int[w * h]));
                dur = new ArrayList<>();
                dur.add(DUR);
                counter = nd + 1;
                break;
            }
            case "load": {
                PDoc t = parse(o.optJSONObject("doc"));
                if (t == null) return false;
                w = t.w; h = t.h; counter = t.counter; mode = t.mode;
                layers.clear();
                layers.addAll(t.layers);
                dur = new ArrayList<>(t.dur);
                break;
            }
            default:
                return false;
        }
        s.al = new ArrayList<>(layers);
        s.ad = new ArrayList<>(dur);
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
            dur = new ArrayList<>(s.bd);
            w = s.bw; h = s.bh; counter = s.bc; mode = s.bm;
            sver++;
        } else {
            for (int k = s.idx.n - 1; k >= 0; k--) s.arr[s.idx.a[k]] = s.before.a[k];
            touch(s.arr);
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
            dur = new ArrayList<>(s.ad);
            w = s.aw; h = s.ah; counter = s.ac; mode = s.am;
            sver++;
        } else {
            for (int k = 0; k < s.idx.n; k++) s.arr[s.idx.a[k]] = s.after.a[k];
            touch(s.arr);
        }
        undo.add(s);
        return true;
    }

    /**
     * ¿El dibujo es una imagen ampliada? Devuelve el mayor k (2 o más) tal que en todas las capas y cuadros cada bloque
     * de k × k es de un solo color, o 1 si no lo es (o si está vacío). Achicar ÷k entonces no pierde nada.
     */
    int detectScale() {
        int g = gcd(w, h);
        boolean any = false;
        for (Layer L : layers) for (int[] a : L.cels) for (int c : a) if ((c >>> 24) != 0) { any = true; break; }
        if (!any) return 1;
        for (int k = g; k >= 2; k--) {
            if (g % k != 0 || w / k < 2 || h / k < 2) continue;
            if (blocky(k)) return k;
        }
        return 1;
    }

    private boolean blocky(int k) {
        for (Layer L : layers)
            for (int[] a : L.cels)
                for (int by = 0; by < h; by += k)
                    for (int bx = 0; bx < w; bx += k) {
                        int c = a[by * w + bx];
                        for (int y = by; y < by + k; y++)
                            for (int x = bx; x < bx + k; x++)
                                if (!same(a[y * w + x], c)) return false;
                    }
        return true;
    }

    private static int gcd(int a, int b) { while (b != 0) { int t = a % b; a = b; b = t; } return a; }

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

    /** Lo que se ve en el cuadro f: las capas visibles una sobre otra. moveL se dibuja corrida (dx, dy). */
    void compose(int[] out, int f, int moveL, int dx, int dy) {
        Arrays.fill(out, 0);
        for (int li = 0; li < layers.size(); li++) {
            Layer L = layers.get(li);
            if (!L.vis || L.alpha == 0) continue;
            int[] px = L.cel(f);
            boolean mv = li == moveL && (dx != 0 || dy != 0);
            for (int y = 0; y < h; y++)
                for (int x = 0; x < w; x++) {
                    int s;
                    if (mv) {
                        int sx = x - dx, sy = y - dy;
                        s = sx >= 0 && sy >= 0 && sx < w && sy < h ? px[sy * w + sx] : 0;
                    } else s = px[y * w + x];
                    if ((s >>> 24) == 0) continue;
                    int k = y * w + x;
                    out[k] = over(out[k], s, L.alpha);
                }
        }
    }

    /**
     * Papel cebolla: debajo de lo que se ve, el cuadro anterior tenue (y si next, el siguiente tenue y azulado),
     * como en DUAL Motion. Se mezcla bajo out (que ya tiene el cuadro actual).
     */
    void onion(int[] out, int f, boolean next, int[] tmp) {
        int F = frames();
        int[] under = new int[out.length];
        if (f > 0) {
            compose(tmp, f - 1, -1, 0, 0);
            for (int k = 0; k < tmp.length; k++) {
                int c = tmp[k], a = c >>> 24;
                if (a != 0) under[k] = ((a * 80 / 255) << 24) | (c & 0xFFFFFF);
            }
        }
        if (next && f < F - 1) {
            compose(tmp, f + 1, -1, 0, 0);
            for (int k = 0; k < tmp.length; k++) {
                int c = tmp[k], a = c >>> 24;
                if (a == 0) continue;
                int r = (((c >> 16) & 255) + 0x30) / 2, g = (((c >> 8) & 255) + 0x90) / 2, b = ((c & 255) + 0xFF) / 2;
                under[k] = over(under[k], ((a * 70 / 255) << 24) | (r << 16) | (g << 8) | b, 255);
            }
        }
        for (int k = 0; k < out.length; k++) if ((under[k] >>> 24) != 0) out[k] = over(under[k], out[k], 255);
    }

    /**
     * Modo 3D, la mesa: el piso l con el piso de abajo como guía tenue (30 %), para calzar lo que se construye encima.
     */
    void composeSlice(int[] out, int l, int moveL, int dx, int dy) {
        Arrays.fill(out, 0);
        Layer B = layer(l - 1), L = layer(l);
        if (B != null) {
            int[] bp = B.cel(0);
            for (int k = 0; k < out.length; k++) {
                int c = bp[k], a = c >>> 24;
                if (a != 0) out[k] = ((a * 77 / 255) << 24) | (c & 0xFFFFFF);
            }
        }
        if (L == null) return;
        int[] px = L.cel(0);
        boolean mv = l == moveL && (dx != 0 || dy != 0);
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++) {
                int s;
                if (mv) {
                    int sx = x - dx, sy = y - dy;
                    s = sx >= 0 && sy >= 0 && sx < w && sy < h ? px[sy * w + sx] : 0;
                } else s = px[y * w + x];
                if ((s >>> 24) == 0) continue;
                int k = y * w + x;
                out[k] = (s >>> 24) == 255 ? s : over(out[k], s, 255);
            }
    }

    // ---------------------------------------------------------------- guardar
    /** JSON: cada capa lleva "px" (cuadro 1) y "fx" (los demás cuadros); el documento lleva "dur". */
    JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("app", "pixi-duo").put("w", w).put("h", h).put("n", counter).put("m", mode);
            JSONArray dj = new JSONArray();
            for (int d : dur) dj.put(d);
            o.put("dur", dj);
            JSONArray a = new JSONArray();
            for (Layer L : layers) {
                JSONObject j = new JSONObject();
                j.put("name", L.name).put("vis", L.vis).put("a", L.alpha).put("px", enc(L.cels.get(0)));
                if (L.cels.size() > 1) {
                    JSONArray fx = new JSONArray();
                    for (int f = 1; f < L.cels.size(); f++) fx.put(enc(L.cels.get(f)));
                    j.put("fx", fx);
                }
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
        dur = new ArrayList<>(t.dur);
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
        t.dur = new ArrayList<>();
        JSONArray dj = d.optJSONArray("dur");
        if (dj != null && t.mode == 0)
            for (int i = 0; i < Math.min(dj.length(), MAX_FRAMES); i++) t.dur.add(Math.max(10, Math.min(10000, dj.optInt(i, DUR))));
        if (t.dur.isEmpty()) t.dur.add(DUR);
        int F = t.dur.size();
        t.layers.clear();
        for (int i = 0; i < a.length(); i++) {
            JSONObject j = a.optJSONObject(i);
            if (j == null) return null;
            int[] px = dec(j.optString("px"), w * h);
            if (px == null) return null;
            ArrayList<int[]> cels = new ArrayList<>();
            cels.add(px);
            JSONArray fx = j.optJSONArray("fx");
            for (int f = 1; f < F; f++) {
                int[] c = fx != null && f - 1 < fx.length() ? dec(fx.optString(f - 1), w * h) : null;
                cels.add(c != null ? c : new int[w * h]);
            }
            Layer L = new Layer(j.optString("name", "Capa " + (i + 1)), cels);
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
