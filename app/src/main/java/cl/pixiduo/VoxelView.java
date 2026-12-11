package cl.pixiduo;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.MotionEvent;
import android.view.View;

/**
 * Modo 3D: cómo se ve el modelo de cubitos. Un dedo gira, dos dedos acercan o alejan, doble toque vuelve a la vista
 * isométrica. Marca el piso que se pinta en la mesa; los pisos de más arriba se ven tenues (u ocultos).
 */
final class VoxelView extends View {

    interface Source {
        PDoc doc();
        /** Piso que se pinta en la mesa. */
        int floor();
        boolean hideAbove();
    }

    static final String[] BGS = {"celeste", "blanco", "negro", "gris"};
    private static final int[] BG = {0xFFDFEEFA, 0xFFFFFFFF, 0xFF1E1E24, 0xFF8C8C8C};

    private final Source src;
    private final float d;
    float yaw = Voxels.ISO_YAW, pitch = Voxels.ISO_PITCH, zoom = 1;
    int bg;
    boolean showInfo;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float lx, ly, dist0, zoom0;
    private boolean pinching;
    private long lastTap;

    VoxelView(Context c, Source s) {
        super(c);
        src = s;
        d = c.getResources().getDisplayMetrics().density;
        // drawVertices con aceleración de hardware llega en Android 10; en Android 9 se dibuja por software
        if (android.os.Build.VERSION.SDK_INT < 29) setLayerType(LAYER_TYPE_SOFTWARE, null);
    }

    void view(float y, float pt) {
        yaw = y;
        pitch = pt;
        zoom = 1;
        invalidate();
    }

    @Override protected void onDraw(Canvas c) {
        c.drawColor(BG[bg]);
        PDoc doc = src.doc();
        float bottom = showInfo ? 18 * d : 0;
        float w = getWidth(), h = getHeight() - bottom;
        float s = Voxels.fitScale(doc, w - 12 * d, h - 12 * d) * zoom;
        Voxels.draw(c, doc, w / 2, h / 2, s, yaw, pitch, doc.mode == 1 ? src.floor() : -1, src.hideAbove(), true);
        if (showInfo) {
            p.setColor(bg == 2 ? 0xFFBBBBBB : 0xFF555555);
            p.setTextSize(12 * d);
            String t = doc.w + " × " + doc.h + " × " + doc.layers.size() + " cubitos · piso " + (src.floor() + 1)
                    + " · un dedo gira, dos acercan, doble toque = isométrico";
            c.drawText(t, 8 * d, getHeight() - 6 * d, p);
        }
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                getParent().requestDisallowInterceptTouchEvent(true);
                lx = e.getX();
                ly = e.getY();
                pinching = false;
                long now = e.getEventTime();
                if (now - lastTap < 300) { view(Voxels.ISO_YAW, Voxels.ISO_PITCH); lastTap = 0; }
                else lastTap = now;
                return true;
            }
            case MotionEvent.ACTION_POINTER_DOWN:
                if (e.getPointerCount() == 2) {
                    pinching = true;
                    dist0 = Math.max(1, (float) Math.hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1)));
                    zoom0 = zoom;
                }
                return true;
            case MotionEvent.ACTION_MOVE:
                if (pinching && e.getPointerCount() >= 2) {
                    float dd = (float) Math.hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1));
                    zoom = Math.max(0.3f, Math.min(6, zoom0 * dd / dist0));
                    invalidate();
                } else if (!pinching) {
                    float dx = e.getX() - lx, dy = e.getY() - ly;
                    if (Math.abs(dx) + Math.abs(dy) > 2) lastTap = 0;
                    yaw -= dx * 0.012f;
                    pitch = Math.max(-0.35f, Math.min(1.5708f, pitch + dy * 0.01f));
                    lx = e.getX();
                    ly = e.getY();
                    invalidate();
                }
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                pinching = false;
                return true;
        }
        return true;
    }
}
