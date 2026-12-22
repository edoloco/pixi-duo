package cl.pixiduo;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;

/**
 * Línea de tiempo del pixel art (principal): una tira de cuadros con miniatura, número y duración. Tocar = ir a ese
 * cuadro; mantener = opciones del cuadro; arrastrar = recorrer; la casilla "＋" del final agrega un cuadro.
 * El cuadro actual va con borde violeta y el que suena al reproducir con borde rojo (como el cabezal de DUAL Motion).
 */
final class TimelineStrip extends View {

    interface Host {
        PDoc doc();
        int current();
        /** Cuadro que suena al reproducir (−1 = no se reproduce). */
        int playing();
        void select(int f);
        void menu(int f);
        void add();
    }

    private final Host host;
    private final float d;
    private float scroll;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG), pix = new Paint();
    private final RectF r = new RectF();
    private final GestureDetector gd;
    private final ArrayList<Bitmap> thumbs = new ArrayList<>();
    private final ArrayList<Long> keys = new ArrayList<>();
    private int[] buf;
    private int lastCur = -1;

    TimelineStrip(Context c, Host h) {
        super(c);
        host = h;
        d = c.getResources().getDisplayMetrics().density;
        pix.setFilterBitmap(false);
        gd = new GestureDetector(c, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { return true; }

            @Override public boolean onScroll(MotionEvent a, MotionEvent b, float dx, float dy) {
                scroll = clamp(scroll + dx);
                invalidate();
                return true;
            }

            @Override public boolean onSingleTapUp(MotionEvent e) {
                int f = at(e.getX());
                if (f == host.doc().frames()) host.add();
                else if (f >= 0) host.select(f);
                return true;
            }

            @Override public void onLongPress(MotionEvent e) {
                int f = at(e.getX());
                if (f >= 0 && f < host.doc().frames()) host.menu(f);
            }
        });
    }

    private float cell() { return 54 * d; }

    private float clamp(float s) {
        float max = Math.max(0, (host.doc().frames() + 1) * cell() - getWidth());
        return Math.max(0, Math.min(max, s));
    }

    private int at(float x) {
        int f = (int) ((x + scroll) / cell());
        return f >= 0 && f <= host.doc().frames() ? f : -1;
    }

    /** Que se vea el cuadro f (al cambiar de cuadro o al reproducir). */
    private void follow(int f) {
        float c = cell(), x = f * c - scroll;
        if (x < 0) scroll = clamp(f * c);
        else if (x + c > getWidth()) scroll = clamp((f + 1) * c - getWidth());
    }

    private Bitmap thumb(PDoc doc, int f, int tw, int th) {
        while (thumbs.size() < doc.frames()) { thumbs.add(null); keys.add(0L); }
        long k = doc.frameKey(f) * 31 + tw;
        Bitmap b = thumbs.get(f);
        if (b != null && keys.get(f) == k) return b;
        if (buf == null || buf.length != doc.w * doc.h) buf = new int[doc.w * doc.h];
        doc.compose(buf, f, -1, 0, 0);
        int[] t = new int[tw * th];
        for (int y = 0; y < th; y++)
            for (int x = 0; x < tw; x++) t[y * tw + x] = buf[(y * doc.h / th) * doc.w + x * doc.w / tw];
        if (b == null || b.getWidth() != tw || b.getHeight() != th) {
            b = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888);
            b.setHasAlpha(true);
        }
        b.setPixels(t, 0, tw, 0, 0, tw, th);
        thumbs.set(f, b);
        keys.set(f, k);
        return b;
    }

    @Override protected void onDraw(Canvas c) {
        PDoc doc = host.doc();
        int n = doc.frames(), cur = host.current(), play = host.playing();
        while (thumbs.size() > n) { thumbs.remove(thumbs.size() - 1); keys.remove(keys.size() - 1); }
        int focus = play >= 0 ? play : cur;
        if (focus != lastCur) { follow(focus); lastCur = focus; }
        scroll = clamp(scroll);
        float cw = cell(), H = getHeight(), box = Math.min(cw - 8 * d, H - 18 * d);
        int tmax = (int) Math.max(4, Math.min(48, box / d));
        float s = Math.max(doc.w, doc.h);
        int tw = Math.max(1, Math.round(tmax * doc.w / s)), th = Math.max(1, Math.round(tmax * doc.h / s));
        int f0 = Math.max(0, (int) (scroll / cw)), f1 = Math.min(n, (int) ((scroll + getWidth()) / cw) + 1);
        p.setTextAlign(Paint.Align.CENTER);
        for (int f = f0; f <= f1; f++) {
            float x = f * cw - scroll;
            if (f == n) { // agregar
                r.set(x + 4 * d, 3 * d, x + cw - 4 * d, H - 3 * d);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(1.5f * d);
                p.setColor(0x887E57C2);
                c.drawRoundRect(r, 8 * d, 8 * d, p);
                p.setStyle(Paint.Style.FILL);
                p.setColor(Ui.VIOLET);
                p.setTextSize(22 * d);
                c.drawText("+", r.centerX(), r.centerY() + 8 * d, p);
                continue;
            }
            float bw = box * doc.w / s, bh = box * doc.h / s;
            r.set(x + (cw - bw) / 2, 3 * d + (box - bh) / 2, x + (cw + bw) / 2, 3 * d + (box + bh) / 2);
            Ui.checker(c, r, Math.max(3 * d, r.width() / 6), p);
            c.drawBitmap(thumb(doc, f, tw, th), null, r, pix);
            boolean isCur = f == cur, isPlay = f == play;
            if (isCur || isPlay) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(2.5f * d);
                p.setColor(isPlay ? Ui.RED : Ui.VIOLET);
                c.drawRect(r.left - 2 * d, r.top - 2 * d, r.right + 2 * d, r.bottom + 2 * d, p);
                p.setStyle(Paint.Style.FILL);
            } else {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(d);
                p.setColor(0x44000000);
                c.drawRect(r, p);
                p.setStyle(Paint.Style.FILL);
            }
            p.setTextSize(10 * d);
            p.setColor(isCur ? Ui.VIOLET : 0xFF555555);
            p.setFakeBoldText(isCur);
            c.drawText((f + 1) + " · " + doc.dur(f) + "ms", x + cw / 2, H - 3 * d, p);
            p.setFakeBoldText(false);
        }
        p.setTextAlign(Paint.Align.LEFT);
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        getParent().requestDisallowInterceptTouchEvent(true);
        return gd.onTouchEvent(e);
    }
}
