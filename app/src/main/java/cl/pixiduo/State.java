package cl.pixiduo;

import org.json.JSONObject;

/** Lo que el principal decide y la mesa usa: herramienta, color, tamaño del pincel, capa y opciones. */
final class State {
    static final int PENCIL = 0, ERASER = 1, BUCKET = 2, DROPPER = 3, LINE = 4, RECT = 5, OVAL = 6, MOVE = 7, COUNT = 8;
    static final String[] NAMES = {"Lápiz", "Borrador", "Cubo de pintura", "Cuentagotas", "Línea", "Rectángulo",
            "Óvalo", "Mover capa"};

    int tool = PENCIL;
    /** Color ARGB: puede ser translúcido. */
    int color = 0xFF000000;
    /** Tamaño del pincel (1 a 4 píxeles). */
    int size = 1;
    /** Capa actual (0 = la de más abajo). */
    int layer = 0;
    /** Espejo horizontal: lo que se pinta se repite al otro lado. */
    boolean mirror;
    /** Mezclar: un color translúcido se mezcla con lo que hay; si no, lo reemplaza. */
    boolean blend;
    /** Rectángulo y óvalo rellenos. */
    boolean fillShape;

    JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("tool", tool).put("c", color).put("sz", size).put("l", layer)
                    .put("mi", mirror).put("bl", blend).put("fs", fillShape);
        } catch (Exception ignored) { }
        return o;
    }

    void from(JSONObject m) {
        tool = Math.max(0, Math.min(COUNT - 1, m.optInt("tool", tool)));
        color = m.optInt("c", color);
        size = Math.max(1, Math.min(4, m.optInt("sz", size)));
        layer = m.optInt("l", layer);
        mirror = m.optBoolean("mi", mirror);
        blend = m.optBoolean("bl", blend);
        fillShape = m.optBoolean("fs", fillShape);
    }
}
