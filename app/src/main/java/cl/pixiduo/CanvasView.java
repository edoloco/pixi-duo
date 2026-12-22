package cl.pixiduo;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * La mesa de trabajo: el dibujo ampliado con cuadritos de transparencia y grilla. Un dedo dibuja con la
 * herramienta que eligió el principal; dos dedos acercan, alejan y mueven. Las órdenes salen por Host.submit.
 */
final class CanvasView extends View {

    interface Host {
        PDoc doc();
        State st();
        void submit(JSONObject o);
        /** El cuentagotas tomó un color. */
        void pick(int color);
        void say(String s);
    }

    private final Host host;
    private final float d;
    /** Píxeles de pantalla por píxel del dibujo, y dónde queda la esquina del dibujo. */
    private float zoom, ox, oy;
    private int fw = -1, fh = -1;
    boolean grid = true;
    /** Espacio a la derecha que tapan los botones (deshacer, rehacer…). */
    int rightPad;

    private Bitmap bmp;
    private int[] buf;
    private int bver = -1;
    private long bkey = Long.MIN_VALUE;
    private final Paint pix = new Paint(), p = new Paint(), chk = new Paint();
    private final RectF r = new RectF();
    private final Matrix m = new Matrix();

    // ---- toque
    private static final int NONE = 0, PENDING = 1, STROKE = 2, GESTURE = 3, IGNORE = 4;
    private int mode;
    private float x0, y0;
    private int lastX, lastY, ax, ay, cx, cy;
    private static int gSeq = (int) (System.currentTimeMillis() / 1000 % 100000) * 1000;
    private int g;
    private boolean[] visited;
    /** Figura que se está arrastrando (línea, rectángulo, óvalo): celdas aún sin pintar. */
    private int[] shape = new int[0];
    /** Texto que se está ubicando: el contorno (las letras van en shape). */
    private int[] tshape = new int[0];
    private int tshapeN;
    private int[] tmp;
    private Text.Mask tmask;
    private String tkey = "";
    private int shapeN;
    private boolean moving;
    private int mdx, mdy;
    // dos dedos
    private float gDist, gMx, gMy, gZoom, gOx, gOy;

    CanvasView(Context c, Host h) {
        super(c);
        host = h;
        d = c.getResources().getDisplayMetrics().density;
        pix.setFilterBitmap(false);
        pix.setAntiAlias(false);
        Bitmap cb = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888);
        cb.setPixels(new int[]{0xFFFFFFFF, 0xFFD6D6D6, 0xFFD6D6D6, 0xFFFFFFFF}, 0, 2, 0, 0, 2, 2);
        chk.setShader(new BitmapShader(cb, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT));
        chk.setFilterBitmap(false);
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) { fw = -1; }

    /** Encuadrar: el dibujo entero, lo más grande posible (escala entera si cabe). */
    void fit() {
        PDoc doc = host.doc();
        float aw = getWidth() - 32 * d - rightPad, ah = getHeight() - 32 * d;
        if (aw <= 0 || ah <= 0) return;
        float z = Math.min(aw / doc.w, ah / doc.h);
        if (z >= 1) z = (float) Math.floor(z);
        zoom = Math.max(0.25f, z);
        ox = 16 * d + (aw - doc.w * zoom) / 2;
        oy = 16 * d + (ah - doc.h * zoom) / 2;
        fw = doc.w;
        fh = doc.h;
        invalidate();
    }

    private void refreshBitmap(PDoc doc) {
        long key = moving ? ((long) host.st().layer << 40) ^ ((long) mdx << 20) ^ mdy : Long.MIN_VALUE;
        if (doc.mode == 1) key = key * 31 + host.st().layer + 1; // 3D: se ve solo el piso actual
        else key = (key * 31 + host.st().frame) * 7 + (doc.frames() > 1 ? host.st().onion : 0); // cuadro y papel cebolla
        if (bmp != null && bmp.getWidth() == doc.w && bmp.getHeight() == doc.h && bver == doc.version && bkey == key) return;
        if (bmp == null || bmp.getWidth() != doc.w || bmp.getHeight() != doc.h) {
            bmp = Bitmap.createBitmap(doc.w, doc.h, Bitmap.Config.ARGB_8888);
            bmp.setHasAlpha(true);
            buf = new int[doc.w * doc.h];
        }
        if (doc.mode == 1) doc.composeSlice(buf, host.st().layer, moving ? host.st().layer : -1, mdx, mdy);
        else {
            State st = host.st();
            doc.compose(buf, st.frame, moving ? st.layer : -1, mdx, mdy);
            if (st.onion > 0 && doc.frames() > 1) {
                if (tmp == null || tmp.length != buf.length) tmp = new int[buf.length];
                doc.onion(buf, st.frame, st.onion == 2, tmp);
            }
        }
        bmp.setPixels(buf, 0, doc.w, 0, 0, doc.w, doc.h);
        bver = doc.version;
        bkey = key;
    }

    @Override protected void onDraw(Canvas c) {
        PDoc doc = host.doc();
        if (fw != doc.w || fh != doc.h) fit();
        if (zoom <= 0) return;
        refreshBitmap(doc);
        r.set(ox, oy, ox + doc.w * zoom, oy + doc.h * zoom);
        // sombra y cuadritos (cada cuadrito es un número entero de píxeles del dibujo)
        p.setStyle(Paint.Style.FILL);
        p.setColor(0x33000000);
        c.drawRect(r.left + 3 * d, r.top + 3 * d, r.right + 3 * d, r.bottom + 3 * d, p);
        float cs = zoom * Math.max(1, (float) Math.ceil(8 * d / zoom));
        m.setScale(cs, cs);
        m.postTranslate(ox, oy);
        chk.getShader().setLocalMatrix(m);
        c.drawRect(r, chk);
        c.drawBitmap(bmp, null, r, pix);
        // figura en curso
        if (tshapeN > 0) {
            p.setColor(host.st().tout);
            for (int i = 0; i < tshapeN; i++) {
                int k = tshape[i], x = k % doc.w, y = k / doc.w;
                c.drawRect(ox + x * zoom, oy + y * zoom, ox + (x + 1) * zoom, oy + (y + 1) * zoom, p);
            }
        }
        if (shapeN > 0) {
            State st = host.st();
            p.setColor(st.tool == State.ERASER ? 0x88E53935 : st.color);
            for (int i = 0; i < shapeN; i++) {
                int k = shape[i], x = k % doc.w, y = k / doc.w;
                c.drawRect(ox + x * zoom, oy + y * zoom, ox + (x + 1) * zoom, oy + (y + 1) * zoom, p);
            }
        }
        // grilla (cuando los píxeles se ven grandes); cada 8, más marcada
        if (grid && zoom >= 6 * d) {
            p.setStrokeWidth(1);
            float x1 = Math.max(r.left, 0), x2 = Math.min(r.right, getWidth());
            float y1 = Math.max(r.top, 0), y2 = Math.min(r.bottom, getHeight());
            for (int x = 1; x < doc.w; x++) {
                float sx = ox + x * zoom;
                if (sx < x1 || sx > x2) continue;
                p.setColor(x % 8 == 0 ? 0x55000000 : 0x22000000);
                c.drawLine(sx, y1, sx, y2, p);
            }
            for (int y = 1; y < doc.h; y++) {
                float sy = oy + y * zoom;
                if (sy < y1 || sy > y2) continue;
                p.setColor(y % 8 == 0 ? 0x55000000 : 0x22000000);
                c.drawLine(x1, sy, x2, sy, p);
            }
        }
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(1, d));
        p.setColor(0x88000000);
        c.drawRect(r, p);
        p.setStyle(Paint.Style.FILL);
    }

    // ================================================================ toques
    private final Runnable begin = () -> { if (mode == PENDING) begin(x0, y0); };

    private boolean palm(MotionEvent e) {
        float mm = getResources().getDisplayMetrics().xdpi / 25.4f;
        return e.getTouchMajor() > 20 * mm;
    }

    private boolean edge(float x, float y) {
        float m = 4 * d;
        return x < m || y < m || x > getWidth() - m || y > getHeight() - m;
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (palm(e) || edge(e.getX(), e.getY())) { mode = IGNORE; return true; }
                mode = PENDING;
                x0 = e.getX();
                y0 = e.getY();
                // un instante de espera: si llega el segundo dedo, era para mover o acercar
                postDelayed(begin, 90);
                return true;
            case MotionEvent.ACTION_POINTER_DOWN:
                removeCallbacks(begin);
                if (mode == STROKE) end(true);
                if (mode != IGNORE && e.getPointerCount() >= 2) { mode = GESTURE; startGesture(e); }
                return true;
            case MotionEvent.ACTION_MOVE:
                if (mode == PENDING) {
                    if (Math.hypot(e.getX() - x0, e.getY() - y0) > 6 * d) {
                        removeCallbacks(begin);
                        begin(x0, y0);
                        if (mode == STROKE) drag(e.getX(), e.getY());
                    }
                } else if (mode == STROKE) {
                    for (int i = 0; i < e.getHistorySize(); i++) drag(e.getHistoricalX(i), e.getHistoricalY(i));
                    drag(e.getX(), e.getY());
                } else if (mode == GESTURE && e.getPointerCount() >= 2) gesture(e);
                return true;
            case MotionEvent.ACTION_POINTER_UP:
                if (mode == GESTURE) mode = IGNORE; // termina el gesto; se espera a soltar todo
                return true;
            case MotionEvent.ACTION_UP:
                removeCallbacks(begin);
                if (mode == PENDING) { begin(x0, y0); if (mode == STROKE) end(true); }
                else if (mode == STROKE) { drag(e.getX(), e.getY()); end(true); }
                mode = NONE;
                return true;
            case MotionEvent.ACTION_CANCEL:
                removeCallbacks(begin);
                if (mode == STROKE) end(false);
                mode = NONE;
                return true;
        }
        return true;
    }

    private void startGesture(MotionEvent e) {
        gDist = Math.max(1, dist(e));
        gMx = (e.getX(0) + e.getX(1)) / 2;
        gMy = (e.getY(0) + e.getY(1)) / 2;
        gZoom = zoom; gOx = ox; gOy = oy;
    }

    private static float dist(MotionEvent e) { return (float) Math.hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1)); }

    private void gesture(MotionEvent e) {
        float mx = (e.getX(0) + e.getX(1)) / 2, my = (e.getY(0) + e.getY(1)) / 2;
        float z = gZoom * dist(e) / gDist;
        z = Math.max(0.25f, Math.min(120 * d, z));
        // el punto del dibujo que estaba bajo los dedos sigue bajo los dedos
        float px = (gMx - gOx) / gZoom, py = (gMy - gOy) / gZoom;
        zoom = z;
        ox = mx - px * z;
        oy = my - py * z;
        invalidate();
    }

    private int cellX(float x) { return (int) Math.floor((x - ox) / zoom); }

    private int cellY(float y) { return (int) Math.floor((y - oy) / zoom); }

    private void begin(float x, float y) {
        PDoc doc = host.doc();
        State st = host.st();
        PDoc.Layer L = doc.layer(st.layer);
        mode = STROKE;
        cx = cellX(x); cy = cellY(y);
        if (st.tool != State.DROPPER) {
            if (L == null) { mode = IGNORE; return; }
            if (!L.vis) { host.say("La capa \"" + L.name + "\" está oculta"); mode = IGNORE; return; }
        }
        switch (st.tool) {
            case State.PENCIL:
            case State.ERASER:
                g = ++gSeq;
                visited = new boolean[doc.w * doc.h];
                lastX = cx; lastY = cy;
                Cells out = new Cells(doc.w * doc.h);
                stamp(doc, st, cx, cy, out, visited);
                emit(st, out);
                break;
            case State.DROPPER:
                pickAt(cx, cy);
                break;
            case State.LINE:
            case State.RECT:
            case State.OVAL:
                ax = cx; ay = cy;
                buildShape(doc, st);
                invalidate();
                break;
            case State.MOVE:
                ax = cx; ay = cy;
                moving = true;
                mdx = mdy = 0;
                break;
            case State.BUCKET:
                ax = cx; ay = cy;
                break;
            case State.TEXT:
                buildText(doc, st);
                invalidate();
                break;
        }
    }

    /** Texto: las letras (shape) y el contorno (tshape), centrados en el dedo. */
    private void buildText(PDoc doc, State st) {
        String k = st.text + "|" + st.font + "|" + st.tsize + "|" + st.tstyle + "|" + st.tscale + "|" + (st.tout != 0);
        if (tmask == null || !k.equals(tkey)) {
            tmask = Text.raster(st.text, st.font, st.tsize, st.tstyle, st.tscale, st.tout != 0);
            tkey = k;
        }
        Text.Mask m = tmask;
        int x0 = cx - m.w / 2, y0 = cy - m.h / 2;
        Cells f = new Cells(m.w * m.h), o = new Cells(m.w * m.h);
        for (int y = 0; y < m.h; y++)
            for (int x = 0; x < m.w; x++) {
                int X = x0 + x, Y = y0 + y;
                if (X < 0 || Y < 0 || X >= doc.w || Y >= doc.h) continue;
                if (m.fill[y * m.w + x]) f.add(Y * doc.w + X);
                else if (m.outline != null && m.outline[y * m.w + x]) o.add(Y * doc.w + X);
            }
        shape = f.a; shapeN = f.n;
        tshape = o.a; tshapeN = o.n;
    }

    private void drag(float x, float y) {
        PDoc doc = host.doc();
        State st = host.st();
        int nx = cellX(x), ny = cellY(y);
        if (nx == cx && ny == cy) return;
        cx = nx; cy = ny;
        switch (st.tool) {
            case State.PENCIL:
            case State.ERASER: {
                Cells out = new Cells(doc.w * doc.h);
                line(lastX, lastY, cx, cy, (px, py) -> stamp(doc, st, px, py, out, visited));
                lastX = cx; lastY = cy;
                emit(st, out);
                break;
            }
            case State.DROPPER: pickAt(cx, cy); break;
            case State.LINE:
            case State.RECT:
            case State.OVAL: buildShape(doc, st); invalidate(); break;
            case State.MOVE: mdx = cx - ax; mdy = cy - ay; invalidate(); break;
            case State.TEXT: buildText(doc, st); invalidate(); break;
        }
    }

    private void end(boolean commit) {
        PDoc doc = host.doc();
        State st = host.st();
        switch (st.tool) {
            case State.BUCKET:
                if (commit && ax >= 0 && ay >= 0 && ax < doc.w && ay < doc.h) {
                    JSONObject o = new JSONObject();
                    try {
                        o.put("op", "fill").put("l", st.layer).put("f", st.frame).put("x", ax).put("y", ay).put("c", st.color).put("b", st.blend ? 1 : 0);
                    } catch (Exception ignored) { }
                    host.submit(o);
                }
                break;
            case State.LINE:
            case State.RECT:
            case State.OVAL:
                if (commit && shapeN > 0) {
                    Cells out = new Cells(shapeN);
                    for (int i = 0; i < shapeN; i++) out.add(shape[i]);
                    g = ++gSeq;
                    emit(st, out);
                }
                shapeN = 0;
                break;
            case State.TEXT:
                if (commit && (shapeN > 0 || tshapeN > 0)) {
                    g = ++gSeq; // contorno y letras: un solo paso de deshacer
                    Cells o = new Cells(tshapeN);
                    for (int i = 0; i < tshapeN; i++) o.add(tshape[i]);
                    emitColor(st, o, st.tout);
                    Cells f = new Cells(shapeN);
                    for (int i = 0; i < shapeN; i++) f.add(shape[i]);
                    emitColor(st, f, st.color);
                }
                shapeN = 0;
                tshapeN = 0;
                break;
            case State.MOVE:
                moving = false;
                if (commit && (mdx != 0 || mdy != 0)) {
                    JSONObject o = new JSONObject();
                    try { o.put("op", "shift").put("l", st.layer).put("f", st.frame).put("dx", mdx).put("dy", mdy); } catch (Exception ignored) { }
                    mdx = mdy = 0;
                    host.submit(o);
                }
                mdx = mdy = 0;
                break;
        }
        visited = null;
        invalidate();
    }

    // ================================================================ píxeles
    static final class Cells {
        int[] a;
        int n;

        Cells(int cap) { a = new int[Math.max(16, Math.min(cap, 4096))]; }

        void add(int k) {
            if (n == a.length) a = java.util.Arrays.copyOf(a, n * 2);
            a[n++] = k;
        }
    }

    interface Plot { void at(int x, int y); }

    /** Bresenham: todas las celdas de la línea, sin huecos. */
    static void line(int x0, int y0, int x1, int y1, Plot f) {
        int dx = Math.abs(x1 - x0), dy = -Math.abs(y1 - y0), sx = x0 < x1 ? 1 : -1, sy = y0 < y1 ? 1 : -1, err = dx + dy;
        while (true) {
            f.at(x0, y0);
            if (x0 == x1 && y0 == y1) break;
            int e2 = 2 * err;
            if (e2 >= dy) { err += dy; x0 += sx; }
            if (e2 <= dx) { err += dx; y0 += sy; }
        }
    }

    /** Pincel cuadrado de st.size px (y su reflejo si hay espejo). seen evita pintar dos veces lo mismo. */
    private static void stamp(PDoc doc, State st, int x, int y, Cells out, boolean[] seen) {
        int lo = -(st.size - 1) / 2, hi = st.size / 2;
        // redondo: un círculo de píxeles (desde 3 px; con 1 y 2 es igual al cuadrado)
        boolean round = st.round && st.size >= 3;
        float c = (lo + hi) / 2f, r = st.size / 2f - 0.3f, r2 = r * r;
        for (int j = lo; j <= hi; j++)
            for (int i = lo; i <= hi; i++) {
                if (round && (i - c) * (i - c) + (j - c) * (j - c) > r2) continue;
                put(doc, x + i, y + j, out, seen);
                if (st.mirror) put(doc, doc.w - 1 - (x + i), y + j, out, seen);
            }
    }

    private static void put(PDoc doc, int x, int y, Cells out, boolean[] seen) {
        if (x < 0 || y < 0 || x >= doc.w || y >= doc.h) return;
        int k = y * doc.w + x;
        if (seen[k]) return;
        seen[k] = true;
        out.add(k);
    }

    private void buildShape(PDoc doc, State st) {
        boolean[] seen = new boolean[doc.w * doc.h];
        Cells out = new Cells(doc.w * doc.h);
        int x0 = Math.min(ax, cx), x1 = Math.max(ax, cx), y0 = Math.min(ay, cy), y1 = Math.max(ay, cy);
        if (st.tool == State.LINE) {
            line(ax, ay, cx, cy, (px, py) -> stamp(doc, st, px, py, out, seen));
        } else if (st.tool == State.RECT) {
            for (int y = y0; y <= y1; y++)
                for (int x = x0; x <= x1; x++) {
                    boolean border = x == x0 || x == x1 || y == y0 || y == y1;
                    if (st.fillShape) { if (!border) { put(doc, x, y, out, seen); if (st.mirror) put(doc, doc.w - 1 - x, y, out, seen); } }
                    if (border) stamp(doc, st, x, y, out, seen);
                }
        } else {
            float rx = (x1 - x0 + 1) / 2f, ry = (y1 - y0 + 1) / 2f, ccx = x0 + rx, ccy = y0 + ry;
            for (int y = y0; y <= y1; y++)
                for (int x = x0; x <= x1; x++) {
                    if (!inside(x, y, ccx, ccy, rx, ry)) continue;
                    boolean border = !inside(x - 1, y, ccx, ccy, rx, ry) || !inside(x + 1, y, ccx, ccy, rx, ry)
                            || !inside(x, y - 1, ccx, ccy, rx, ry) || !inside(x, y + 1, ccx, ccy, rx, ry);
                    if (border) stamp(doc, st, x, y, out, seen);
                    else if (st.fillShape) { put(doc, x, y, out, seen); if (st.mirror) put(doc, doc.w - 1 - x, y, out, seen); }
                }
        }
        shape = out.a;
        shapeN = out.n;
    }

    private static boolean inside(int x, int y, float cx, float cy, float rx, float ry) {
        float u = (x + 0.5f - cx) / rx, v = (y + 0.5f - cy) / ry;
        return u * u + v * v <= 1.0001f;
    }

    private void emit(State st, Cells out) {
        boolean erase = st.tool == State.ERASER;
        emitColor(st, out, erase ? 0 : st.color);
    }

    private void emitColor(State st, Cells out, int color) {
        if (out.n == 0) return;
        JSONArray a = new JSONArray();
        for (int i = 0; i < out.n; i++) a.put(out.a[i]);
        boolean erase = st.tool == State.ERASER;
        JSONObject o = new JSONObject();
        try {
            o.put("op", "paint").put("l", st.layer).put("f", st.frame).put("c", color)
                    .put("b", !erase && st.blend ? 1 : 0).put("p", a).put("g", g);
        } catch (Exception ignored) { }
        host.submit(o);
    }

    private void pickAt(int x, int y) {
        PDoc doc = host.doc();
        if (x < 0 || y < 0 || x >= doc.w || y >= doc.h) return;
        int c;
        if (doc.mode == 1) { // 3D: el color del piso actual (no la guía de abajo)
            PDoc.Layer L = doc.layer(host.st().layer);
            c = L != null ? L.cel(0)[y * doc.w + x] : 0;
        } else { // lo que se ve en este cuadro (sin el papel cebolla)
            int[] t = new int[doc.w * doc.h];
            doc.compose(t, host.st().frame, -1, 0, 0);
            c = t[y * doc.w + x];
        }
        if ((c >>> 24) == 0) { host.say("Ahí es transparente"); return; }
        host.pick(c);
    }

    static long now() { return SystemClock.uptimeMillis(); }
}
