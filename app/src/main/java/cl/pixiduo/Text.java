package cl.pixiduo;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;

import java.util.HashMap;

/**
 * Texto en píxeles: dos letras de píxeles propias (3×5 y 5×7, con ñ, tildes, ¿ y ¡) y las letras del sistema
 * dibujadas sin suavizar a un alto en píxeles. Devuelve una máscara (qué píxeles van pintados) y, si se pide, el
 * contorno de 1 px alrededor.
 */
final class Text {
    private Text() { }

    static final String[] FONTS = {"Píxel 3×5", "Píxel 5×7", "Sistema"};
    static final String[] STYLES = {"Normal", "Negrita", "Mono", "Serif"};

    /** Resultado: ancho, alto, letra y contorno (ambos w × h; el contorno deja 1 px de margen alrededor). */
    static final class Mask {
        int w, h;
        boolean[] fill, outline;
    }

    // 3×5: cada fila es un número de 0 a 7 (3 bits, el de la izquierda es el más alto)
    private static final String F3 =
            "A25755B65656C34443D65556E74647F74644G34553H55755I72227J11152K55655L44447M57755N65555O25552P65644Q25563"
            + "R65655S34216T72222U55557V55522W55775X55255Y55222Z71247075557126227261247361216455711574616634757"
            + "771222875757975716 00000.00002,00024!22202?61202:02020;02024-00700+02720=07070/11244(24442)42224"
            + "'22000\"55000¡20222¿20243*05250#57575%51245<12421>42124_00007♥57720";
    // 5×7: cada fila son dos cifras hexadecimales (5 bits)
    private static final String[] F5 = {
            "A0E11111F111111", "B1E11111E11111E", "C0E11101010110E", "D1C12111111121C", "E1F10101E10101F",
            "F1F10101E101010", "G0E11101711110F", "H1111111F111111", "I0E04040404040E", "J0702020202120C",
            "K11121418141211", "L1010101010101F", "M111B1515111111", "N11111915131111", "O0E11111111110E",
            "P1E11111E101010", "Q0E11111115120D", "R1E11111E141211", "S0F10100E01011E", "T1F040404040404",
            "U1111111111110E", "V11111111110A04", "W1111111515150A", "X11110A040A1111", "Y1111110A040404",
            "Z1F01020408101F", "00E11131519110E", "1040C040404040E", "20E11010204081F", "31F02040201110E",
            "402060A121F0202", "51F101E0101110E", "60608101E11110E", "71F010204080808", "80E11110E11110E",
            "90E11110F01020C", " 00000000000000", ".00000000000C0C", ",000000000C0408", "!04040404040004",
            "?0E110102040004", ":000C0C000C0C00", ";000C0C000C0408", "-0000001F000000", "+0004041F040400",
            "=00001F001F0000", "/00010204081000", "(02040808080402", ")08040202020408", "'0C040800000000",
            "\"0A0A0A00000000", "¡04000404040404", "¿0400040810110E", "*0004150E150400", "#0A0A1F0A1F0A0A",
            "%18190204081303", "<02040810080402", ">08040201020408", "_0000000000001F", "♥000A1F1F0E0400",
            "a00000E010F110F", "b1010161911111E", "c00000E1010110E", "d01010D1311110F", "e00000E111F100E",
            "f0609081C080808", "g000F11110F010E", "h10101619111111", "i04000C0404040E", "j020006020212 C",
            "k10101214181412", "l0C04040404040E", "m00001A15151111", "n00001619111111", "o00000E1111110E",
            "p00001E111E1010", "q00000D130F0101", "r00001619101010", "s00000E100E011E", "t08081C08080906",
            "u0000111111130D", "v00001111110A04", "w0000111115150A", "x0000110A040A11", "y00001111 F010E",
            "z00001F0204081F", "ñ0D120016191111", "Ñ0D120019151311", "á02040E010F110F", "é02040E111F100E",
            "í0204000C04040E", "ó02040E1111110E", "ú0204111111130D", "ü0A00111111130D"};

    private static final HashMap<Character, int[]> G3 = new HashMap<>(), G5 = new HashMap<>();

    static {
        for (int i = 0; i + 5 < F3.length(); i += 6) {
            int[] r = new int[5];
            for (int j = 0; j < 5; j++) r[j] = F3.charAt(i + 1 + j) - '0';
            G3.put(F3.charAt(i), r);
        }
        for (String s : F5) {
            String hx = s.substring(1).replace(' ', '0');
            int[] r = new int[7];
            for (int j = 0; j < 7; j++) r[j] = Integer.parseInt(hx.substring(j * 2, j * 2 + 2), 16);
            G5.put(s.charAt(0), r);
        }
    }

    /** Letra sin tilde (para la 3×5 y las mayúsculas de la 5×7). */
    private static char plain(char c) {
        switch (c) {
            case 'Á': case 'À': case 'Ä': case 'Â': return 'A';
            case 'É': case 'È': case 'Ë': case 'Ê': return 'E';
            case 'Í': case 'Ì': case 'Ï': case 'Î': return 'I';
            case 'Ó': case 'Ò': case 'Ö': case 'Ô': return 'O';
            case 'Ú': case 'Ù': case 'Ü': case 'Û': return 'U';
            case 'à': case 'ä': case 'â': return 'a';
            case 'è': case 'ë': case 'ê': return 'e';
            case 'ì': case 'ï': case 'î': return 'i';
            case 'ò': case 'ö': case 'ô': return 'o';
            case 'ù': case 'û': return 'u';
            case 'ç': return 'c';
            case 'Ç': return 'C';
            default: return c;
        }
    }

    private static int[] glyph(int font, char c) {
        if (font == 0) {
            char u = Character.toUpperCase(plain(c));
            if (c == 'ñ' || c == 'Ñ') u = 'N';
            int[] g = G3.get(u);
            return g != null ? g : G3.get('?');
        }
        int[] g = G5.get(c);
        if (g == null) g = G5.get(plain(c));
        if (g == null) g = G5.get(Character.toUpperCase(plain(c)));
        return g != null ? g : G5.get('?');
    }

    /**
     * La máscara del texto. font: 0 = 3×5, 1 = 5×7, 2 = sistema (size = alto en px, style = STYLES).
     * scale agranda cada píxel (1–4). outline: agrega el contorno de 1 px (margen de 1 px alrededor).
     */
    static Mask raster(String text, int font, int size, int style, int scale, boolean outline) {
        if (text == null) text = "";
        scale = Math.max(1, Math.min(8, scale));
        String[] lines = text.split("\n", -1);
        int bw, bh;
        boolean[] base;
        if (font == 2) {
            size = Math.max(5, Math.min(128, size));
            Paint p = new Paint();
            p.setAntiAlias(false);
            p.setTextSize(size);
            p.setTypeface(style == 1 ? Typeface.DEFAULT_BOLD : style == 2 ? Typeface.MONOSPACE : style == 3 ? Typeface.SERIF : Typeface.DEFAULT);
            Paint.FontMetricsInt fm = p.getFontMetricsInt();
            int lh = fm.descent - fm.ascent;
            int maxw = 1;
            for (String L : lines) maxw = Math.max(maxw, (int) Math.ceil(p.measureText(L)));
            bw = maxw + 2;
            bh = Math.max(1, lh * lines.length);
            if ((long) bw * bh > 4_000_000L) return empty(outline);
            Bitmap b = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(b);
            p.setColor(0xFF000000);
            for (int i = 0; i < lines.length; i++) c.drawText(lines[i], 1, i * lh - fm.ascent, p);
            int[] px = new int[bw * bh];
            b.getPixels(px, 0, bw, 0, 0, bw, bh);
            b.recycle();
            base = new boolean[bw * bh];
            for (int k = 0; k < px.length; k++) base[k] = (px[k] >>> 24) >= 128;
        } else {
            int gw = font == 0 ? 3 : 5, gh = font == 0 ? 5 : 7, sp = 1, lsp = font == 0 ? 1 : 2;
            int maxc = 1;
            for (String L : lines) maxc = Math.max(maxc, L.length());
            bw = Math.max(1, maxc * (gw + sp) - sp);
            bh = Math.max(1, lines.length * (gh + lsp) - lsp);
            base = new boolean[bw * bh];
            for (int i = 0; i < lines.length; i++) {
                String L = lines[i];
                for (int j = 0; j < L.length(); j++) {
                    int[] g = glyph(font, L.charAt(j));
                    int ox = j * (gw + sp), oy = i * (gh + lsp);
                    for (int y = 0; y < gh; y++)
                        for (int x = 0; x < gw; x++)
                            if (((g[y] >> (gw - 1 - x)) & 1) != 0) base[(oy + y) * bw + ox + x] = true;
                }
            }
        }
        // recortar lo vacío de los lados (las letras del sistema dejan margen)
        int x0 = bw, x1 = -1, y0 = bh, y1 = -1;
        for (int y = 0; y < bh; y++)
            for (int x = 0; x < bw; x++)
                if (base[y * bw + x]) { x0 = Math.min(x0, x); x1 = Math.max(x1, x); y0 = Math.min(y0, y); y1 = Math.max(y1, y); }
        if (x1 < 0) return empty(outline);
        if (font != 2) { x0 = 0; y0 = 0; } // en las de píxeles se respeta el alto de la línea
        int cw = x1 - x0 + 1, ch = y1 - y0 + 1, m = outline ? 1 : 0;
        Mask r = new Mask();
        r.w = cw * scale + 2 * m;
        r.h = ch * scale + 2 * m;
        r.fill = new boolean[r.w * r.h];
        for (int y = 0; y < ch * scale; y++)
            for (int x = 0; x < cw * scale; x++)
                if (base[(y0 + y / scale) * bw + x0 + x / scale]) r.fill[(y + m) * r.w + x + m] = true;
        if (outline) {
            r.outline = new boolean[r.w * r.h];
            for (int y = 0; y < r.h; y++)
                for (int x = 0; x < r.w; x++) {
                    if (r.fill[y * r.w + x]) continue;
                    boolean near = false;
                    for (int dy = -1; dy <= 1 && !near; dy++)
                        for (int dx = -1; dx <= 1 && !near; dx++) {
                            int X = x + dx, Y = y + dy;
                            near = X >= 0 && Y >= 0 && X < r.w && Y < r.h && r.fill[Y * r.w + X];
                        }
                    r.outline[y * r.w + x] = near;
                }
        }
        return r;
    }

    private static Mask empty(boolean outline) {
        Mask r = new Mask();
        r.w = r.h = 1;
        r.fill = new boolean[1];
        if (outline) r.outline = new boolean[1];
        return r;
    }
}
