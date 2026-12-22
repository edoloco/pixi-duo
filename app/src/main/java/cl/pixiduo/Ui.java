package cl.pixiduo;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

/** Estética común (la misma familia que ChronOS y DUAL Motion): cristal blanco, panel violeta, íconos de píxeles. */
public final class Ui {
    private Ui() { }

    public static final int VIOLET = 0xFF7E57C2, GREEN = 0xFF2FA866, WORK = 0xFF8C8C8C, INK = 0xFF263238,
            BLUE = 0xFF2F7BE0, RED = 0xFFE53935;

    public static int dp(Context c, float v) { return Math.round(v * c.getResources().getDisplayMetrics().density); }

    /** Panel de cristal blanco con borde verde. */
    public static GradientDrawable glass(Context c) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(0xEEFFFFFF);
        g.setCornerRadius(dp(c, 16));
        g.setStroke(dp(c, 1.5f), 0x992FA866);
        return g;
    }

    /** Panel violeta (las herramientas). */
    public static GradientDrawable violet(Context c) {
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xF59575D8, 0xF56A45B0});
        g.setCornerRadius(dp(c, 16));
        g.setStroke(dp(c, 1.5f), 0x88FFFFFF);
        return g;
    }

    public static void panel(View v, GradientDrawable bg) {
        v.setBackground(bg);
        v.setElevation(dp(v.getContext(), 6));
        v.setClipToOutline(true);
    }

    /** Botón con un símbolo grande; el nombre aparece al mantenerlo presionado. */
    public static TextView sym(Context c, String symbol, final String name, final Runnable r) {
        final TextView t = new TextView(c);
        t.setText(symbol);
        t.setTextSize(18);
        t.setTextColor(INK);
        t.setGravity(Gravity.CENTER);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        GradientDrawable g = new GradientDrawable();
        g.setColor(0x14000000);
        g.setCornerRadius(dp(c, 10));
        t.setBackground(g);
        t.setOnClickListener(v -> { if (r != null) r.run(); });
        t.setOnLongClickListener(v -> { toast(c, name); return true; });
        t.setContentDescription(name);
        return t;
    }

    /** Botón que se marca (encendido / apagado). */
    public static void mark(TextView t, boolean on, boolean onDark) {
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(dp(t.getContext(), 10));
        if (onDark) {
            g.setColor(on ? 0xF2FFFFFF : 0x22FFFFFF);
            t.setTextColor(on ? VIOLET : Color.WHITE);
        } else {
            g.setColor(on ? VIOLET : 0x14000000);
            t.setTextColor(on ? Color.WHITE : INK);
        }
        t.setBackground(g);
    }

    public static TextView label(Context c, String s, float size, int color) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        return t;
    }

    public static void toast(Context c, String s) { Toast.makeText(c, s, Toast.LENGTH_SHORT).show(); }

    /** Cuadritos de transparencia dentro de r. */
    public static void checker(Canvas c, RectF r, float s, Paint p) {
        c.save();
        c.clipRect(r);
        for (float y = r.top; y < r.bottom; y += s)
            for (float x = r.left; x < r.right; x += s) {
                boolean dark = (((int) ((x - r.left) / s) + (int) ((y - r.top) / s)) & 1) == 1;
                p.setColor(dark ? 0xFFD6D6D6 : 0xFFFFFFFF);
                c.drawRect(x, y, x + s, y + s, p);
            }
        c.restore();
    }

    // ---------------------------------------------------------------- íconos de herramientas (de píxeles, 12 × 12)
    private static final String[][] ICONS = {
            { // lápiz
                    "........###.",
                    ".......#####",
                    "......#####.",
                    ".....#####..",
                    "....#####...",
                    "...#####....",
                    "..#####.....",
                    ".#.###......",
                    ".#..#.......",
                    ".###........",
                    "............",
                    "............"},
            { // borrador
                    "............",
                    "......###...",
                    ".....#####..",
                    "....#######.",
                    "...#######..",
                    "..#.#####...",
                    ".#...###....",
                    ".#....#.....",
                    "..#..#......",
                    "...##.......",
                    "............",
                    "############"},
            { // cubo de pintura
                    "............",
                    "....##......",
                    "...#..#.....",
                    "..#....#....",
                    ".#......#...",
                    "#.######.#..",
                    ".#######..#.",
                    "..#####...#.",
                    "...###...###",
                    "....#....###",
                    ".........###",
                    "............"},
            { // cuentagotas
                    ".........##.",
                    "........####",
                    ".......#####",
                    "......####..",
                    ".....#.##...",
                    "....#.#.....",
                    "...#.#......",
                    "..#.#.......",
                    ".#.#........",
                    ".##.........",
                    "#...........",
                    "............"},
            { // línea
                    "..........##",
                    ".........##.",
                    "........##..",
                    ".......##...",
                    "......##....",
                    ".....##.....",
                    "....##......",
                    "...##.......",
                    "..##........",
                    ".##.........",
                    "##..........",
                    "............"},
            { // rectángulo
                    "............",
                    "############",
                    "#..........#",
                    "#..........#",
                    "#..........#",
                    "#..........#",
                    "#..........#",
                    "#..........#",
                    "#..........#",
                    "############",
                    "............",
                    "............"},
            { // óvalo
                    "............",
                    "....####....",
                    "..##....##..",
                    ".#........#.",
                    "#..........#",
                    "#..........#",
                    "#..........#",
                    ".#........#.",
                    "..##....##..",
                    "....####....",
                    "............",
                    "............"},
            { // mover capa
                    ".....##.....",
                    "....####....",
                    "...######...",
                    ".....##.....",
                    ".#...##...#.",
                    "############",
                    "############",
                    ".#...##...#.",
                    ".....##.....",
                    "...######...",
                    "....####....",
                    ".....##....."},
            { // texto
                    "............",
                    "############",
                    "############",
                    "##...##...##",
                    ".....##.....",
                    ".....##.....",
                    ".....##.....",
                    ".....##.....",
                    ".....##.....",
                    ".....##.....",
                    "....####....",
                    "............"},
    };

    /** Dibuja el ícono de la herramienta en una caja de 24 × 24. */
    public static void icon(Canvas c, int tool, int color, Paint p) {
        p.setColor(color);
        p.setStyle(Paint.Style.FILL);
        String[] m = ICONS[tool];
        for (int y = 0; y < 12; y++)
            for (int x = 0; x < 12; x++)
                if (m[y].charAt(x) == '#') c.drawRect(x * 2, y * 2, x * 2 + 2, y * 2 + 2, p);
    }

    /** Botón de herramienta: ícono de píxeles. */
    public static final class ToolButton extends View {
        final int tool;
        boolean on;
        private final Paint p = new Paint();
        private final RectF r = new RectF();

        public ToolButton(Context c, int tool) {
            super(c);
            this.tool = tool;
            setContentDescription(State.NAMES[tool]);
            setOnLongClickListener(v -> { toast(c, State.NAMES[tool]); return true; });
        }

        public void setOn(boolean b) { if (on != b) { on = b; invalidate(); } }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            float pad = dp(getContext(), 3);
            r.set(pad, pad, w - pad, h - pad);
            p.setAntiAlias(true);
            if (on) {
                p.setColor(0xF2FFFFFF);
                c.drawRoundRect(r, dp(getContext(), 10), dp(getContext(), 10), p);
            }
            p.setAntiAlias(false);
            float s = Math.min(w, h) * 0.56f;
            c.save();
            c.translate(Math.round(w / 2 - s / 2), Math.round(h / 2 - s / 2));
            c.scale(s / 24f, s / 24f);
            icon(c, tool, on ? VIOLET : Color.WHITE, p);
            c.restore();
        }
    }
}
