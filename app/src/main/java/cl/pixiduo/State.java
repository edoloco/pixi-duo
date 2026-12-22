package cl.pixiduo;

import org.json.JSONObject;

/** Lo que el principal decide y la mesa usa: herramienta, color, pincel, capa, cuadro, texto y opciones. */
final class State {
    static final int PENCIL = 0, ERASER = 1, BUCKET = 2, DROPPER = 3, LINE = 4, RECT = 5, OVAL = 6, MOVE = 7, TEXT = 8,
            COUNT = 9;
    static final String[] NAMES = {"Lápiz", "Borrador", "Cubo de pintura", "Cuentagotas", "Línea", "Rectángulo",
            "Óvalo", "Mover capa", "Texto"};

    static final int MAX_SIZE = 32;

    int tool = PENCIL;
    /** Color ARGB: puede ser translúcido. */
    int color = 0xFF000000;
    /** Tamaño del pincel y la goma (1 a 32 píxeles). */
    int size = 1;
    /** Pincel redondo (si no, cuadrado). */
    boolean round;
    /** Capa actual (0 = la de más abajo). */
    int layer = 0;
    /** Cuadro de animación actual (0 = el primero). */
    int frame = 0;
    /** Papel cebolla en la mesa: 0 = no, 1 = el cuadro anterior, 2 = el anterior y el siguiente. */
    int onion = 1;
    /** Espejo horizontal: lo que se pinta se repite al otro lado. */
    boolean mirror;
    /** Mezclar: un color translúcido se mezcla con lo que hay; si no, lo reemplaza. */
    boolean blend;
    /** Rectángulo y óvalo rellenos. */
    boolean fillShape;
    // ---- texto
    String text = "HOLA";
    /** Letra: 0 = píxel 3×5, 1 = píxel 5×7, 2 = sistema. */
    int font = 1;
    /** Letra del sistema: alto en px y estilo (Text.STYLES). */
    int tsize = 12, tstyle = 1;
    /** Cada píxel de la letra ocupa tscale × tscale. */
    int tscale = 1;
    /** Color del contorno (0 = sin contorno). */
    int tout = 0;

    JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("tool", tool).put("c", color).put("sz", size).put("l", layer).put("f", frame).put("on", onion)
                    .put("rd", round).put("mi", mirror).put("bl", blend).put("fs", fillShape)
                    .put("tx", text).put("tf", font).put("ts", tsize).put("tst", tstyle).put("tk", tscale).put("to", tout);
        } catch (Exception ignored) { }
        return o;
    }

    void from(JSONObject m) {
        tool = Math.max(0, Math.min(COUNT - 1, m.optInt("tool", tool)));
        color = m.optInt("c", color);
        size = Math.max(1, Math.min(MAX_SIZE, m.optInt("sz", size)));
        round = m.optBoolean("rd", round);
        layer = m.optInt("l", layer);
        frame = Math.max(0, m.optInt("f", frame));
        onion = Math.max(0, Math.min(2, m.optInt("on", onion)));
        mirror = m.optBoolean("mi", mirror);
        blend = m.optBoolean("bl", blend);
        fillShape = m.optBoolean("fs", fillShape);
        text = m.optString("tx", text);
        font = Math.max(0, Math.min(2, m.optInt("tf", font)));
        tsize = Math.max(5, Math.min(128, m.optInt("ts", tsize)));
        tstyle = Math.max(0, Math.min(3, m.optInt("tst", tstyle)));
        tscale = Math.max(1, Math.min(8, m.optInt("tk", tscale)));
        tout = m.optInt("to", tout);
    }
}
