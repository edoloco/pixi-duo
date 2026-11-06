package cl.pixiduo;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/** PNG (con transparencia, ampliado sin suavizar) en Imágenes › Pixi Duo, y proyectos .pixi (capas incluidas). */
final class Export {
    private Export() { }

    static final String FOLDER = "Pixi Duo";

    /** Lo que se ve (capas visibles), ampliado scale veces píxel por píxel. */
    static Bitmap image(PDoc d, int scale, int onlyLayer) {
        int[] px = new int[d.w * d.h];
        if (onlyLayer >= 0) {
            PDoc.Layer L = d.layer(onlyLayer);
            if (L != null) for (int k = 0; k < px.length; k++) px[k] = (L.px[k] >>> 24) == 0 ? 0 : PDoc.over(0, L.px[k], L.alpha);
        } else d.compose(px, -1, 0, 0);
        Bitmap b = Bitmap.createBitmap(d.w, d.h, Bitmap.Config.ARGB_8888);
        b.setHasAlpha(true);
        b.setPixels(px, 0, d.w, 0, 0, d.w, d.h);
        if (scale <= 1) return b;
        Bitmap s = Bitmap.createScaledBitmap(b, d.w * scale, d.h * scale, false);
        b.recycle();
        return s;
    }

    /** Guarda el PNG; devuelve dónde quedó (o lanza el error). */
    static Uri savePng(Context c, Bitmap b, String name) throws Exception {
        if (!name.toLowerCase(java.util.Locale.ROOT).endsWith(".png")) name += ".png";
        if (Build.VERSION.SDK_INT >= 29) {
            ContentResolver cr = c.getContentResolver();
            ContentValues v = new ContentValues();
            v.put(MediaStore.Images.Media.DISPLAY_NAME, name);
            v.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
            v.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/" + FOLDER);
            v.put(MediaStore.Images.Media.IS_PENDING, 1);
            Uri u = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
            if (u == null) throw new Exception("Android no dejó crear el archivo");
            try (OutputStream out = cr.openOutputStream(u)) {
                if (out == null || !b.compress(Bitmap.CompressFormat.PNG, 100, out)) throw new Exception("No se pudo escribir");
            }
            v.clear();
            v.put(MediaStore.Images.Media.IS_PENDING, 0);
            cr.update(u, v, null, null);
            return u;
        }
        File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), FOLDER);
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        File f = new File(dir, name);
        try (OutputStream out = new FileOutputStream(f)) {
            if (!b.compress(Bitmap.CompressFormat.PNG, 100, out)) throw new Exception("No se pudo escribir");
        }
        android.media.MediaScannerConnection.scanFile(c, new String[]{f.getAbsolutePath()}, new String[]{"image/png"}, null);
        return Uri.fromFile(f);
    }

    // ---------------------------------------------------------------- proyecto .pixi (JSON comprimido)
    static void writeProject(Context c, Uri u, PDoc d) throws Exception {
        try (OutputStream o = c.getContentResolver().openOutputStream(u, "wt")) {
            if (o == null) throw new Exception("No se pudo abrir el archivo");
            try (GZIPOutputStream z = new GZIPOutputStream(o)) {
                z.write(d.toJson().toString().getBytes(StandardCharsets.UTF_8));
            }
        }
    }

    /** Lee un .pixi; también acepta una imagen PNG/JPG (queda como dibujo de una capa). */
    static JSONObject readAny(Context c, Uri u) throws Exception {
        byte[] all;
        try (InputStream in = c.getContentResolver().openInputStream(u)) {
            if (in == null) throw new Exception("No se pudo abrir el archivo");
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
            all = b.toByteArray();
        }
        if (all.length > 2 && (all[0] & 255) == 0x1F && (all[1] & 255) == 0x8B) { // gzip: proyecto
            try (GZIPInputStream z = new GZIPInputStream(new java.io.ByteArrayInputStream(all))) {
                ByteArrayOutputStream b = new ByteArrayOutputStream();
                byte[] buf = new byte[65536];
                int n;
                while ((n = z.read(buf)) > 0) b.write(buf, 0, n);
                all = b.toByteArray();
            }
        }
        if (all.length > 0 && all[0] == '{') {
            JSONObject o = new JSONObject(new String(all, StandardCharsets.UTF_8));
            if (PDoc.parse(o) == null) throw new Exception("El archivo no es un dibujo de Pixi Duo");
            return o;
        }
        android.graphics.BitmapFactory.Options op = new android.graphics.BitmapFactory.Options();
        op.inPremultiplied = false;
        Bitmap bm = android.graphics.BitmapFactory.decodeByteArray(all, 0, all.length, op);
        if (bm == null) throw new Exception("No es un .pixi ni una imagen");
        if (bm.getWidth() > PDoc.MAX || bm.getHeight() > PDoc.MAX)
            throw new Exception("La imagen es muy grande (máximo " + PDoc.MAX + " × " + PDoc.MAX + " píxeles)");
        int[] px = new int[bm.getWidth() * bm.getHeight()];
        bm.getPixels(px, 0, bm.getWidth(), 0, 0, bm.getWidth(), bm.getHeight());
        for (int k = 0; k < px.length; k++) if ((px[k] >>> 24) == 0) px[k] = 0;
        JSONObject o = new JSONObject();
        o.put("w", bm.getWidth()).put("h", bm.getHeight()).put("n", 2);
        JSONObject L = new JSONObject();
        L.put("name", "Imagen").put("vis", true).put("a", 255).put("px", PDoc.enc(px));
        o.put("layers", new org.json.JSONArray().put(L));
        return o;
    }
}
