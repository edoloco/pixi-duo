package cl.pixiduo;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

/**
 * Cómo se ve el dibujo (principal): las capas visibles a tamaño grande, sin suavizar. Tocar cambia el fondo
 * (cuadritos, blanco, negro, gris) para ver cómo quedan los colores translúcidos. También sirve para la
 * miniatura de una capa (layer >= 0).
 */
final class PreviewView extends View {

    interface Source { PDoc doc(); }

    static final String[] BGS = {"cuadritos", "blanco", "negro", "gris"};
    private final Source src;
    private final int layer;
    private final float d;
    int bg;
    /** Mostrar el tamaño abajo (la vista grande). */
    boolean showInfo;
    private Bitmap bmp;
    private int[] buf;
    private long ver = -1;
    /** Qué cuadro mostrar (el actual, o el que va sonando al reproducir). */
    java.util.function.IntSupplier frame = () -> 0;
    private final Paint pix = new Paint(), p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();

    PreviewView(Context c, Source s, int layer) {
        super(c);
        src = s;
        this.layer = layer;
        d = c.getResources().getDisplayMetrics().density;
        pix.setFilterBitmap(false);
    }

    @Override protected void onDraw(Canvas c) {
        PDoc doc = src.doc();
        if (bmp == null || bmp.getWidth() != doc.w || bmp.getHeight() != doc.h) {
            bmp = Bitmap.createBitmap(doc.w, doc.h, Bitmap.Config.ARGB_8888);
            bmp.setHasAlpha(true);
            buf = new int[doc.w * doc.h];
            ver = -1;
        }
        int f = frame.getAsInt();
        long key = ((long) doc.version << 20) ^ f;
        if (ver != key) {
            if (layer < 0) doc.compose(buf, f, -1, 0, 0);
            else {
                PDoc.Layer L = doc.layer(layer);
                if (L != null) System.arraycopy(L.cel(f), 0, buf, 0, buf.length);
                else java.util.Arrays.fill(buf, 0);
            }
            bmp.setPixels(buf, 0, doc.w, 0, 0, doc.w, doc.h);
            ver = key;
        }
        float pad = layer < 0 ? 10 * d : 2 * d, bottom = showInfo ? 18 * d : 0;
        float aw = getWidth() - 2 * pad, ah = getHeight() - 2 * pad - bottom;
        if (aw <= 0 || ah <= 0) return;
        float z = Math.min(aw / doc.w, ah / doc.h);
        if (z >= 1 && layer < 0) z = (float) Math.floor(z);
        float w = doc.w * z, h = doc.h * z, x = pad + (aw - w) / 2, y = pad + (ah - h) / 2;
        r.set(x, y, x + w, y + h);
        p.setStyle(Paint.Style.FILL);
        switch (bg) {
            case 0: Ui.checker(c, r, Math.max(3 * d, Math.min(10 * d, z * 2)), p); break;
            case 1: p.setColor(0xFFFFFFFF); c.drawRect(r, p); break;
            case 2: p.setColor(0xFF000000); c.drawRect(r, p); break;
            default: p.setColor(0xFF8C8C8C); c.drawRect(r, p);
        }
        c.drawBitmap(bmp, null, r, pix);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(d);
        p.setColor(0x55000000);
        c.drawRect(r, p);
        if (showInfo) {
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFF555555);
            p.setTextSize(12 * d);
            String s = doc.w + " × " + doc.h + " px" + (z >= 1 ? " · ×" + (int) z : "")
                    + (doc.frames() > 1 ? " · cuadro " + (Math.min(f, doc.frames() - 1) + 1) + "/" + doc.frames() : "") + " · fondo: " + BGS[bg] + " (toca para cambiar)";
            c.drawText(s, pad, getHeight() - 6 * d, p);
        }
    }
}
