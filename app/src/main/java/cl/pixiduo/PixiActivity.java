package cl.pixiduo;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Locale;

/**
 * Pixi Duo: pixel art en dos pantallas.
 *  - "view" (principal, arriba): cómo se ve el dibujo, herramientas, colores y capas.
 *  - "edit" (extendido, abajo): la mesa de trabajo, con deshacer y rehacer. Es el dueño del documento.
 *  - "solo" (un teléfono): todo junto.
 * Mensajes: pxOp {op…} (orden aplicada), pxFull {doc}, pxReq {op} (el principal pide una orden), pxState,
 * pxPick {c} (cuentagotas), pxShow / pxHide / pxVis (mesa a la vista), pxMsg, pxQuit, pxUpdate.
 */
public final class PixiActivity extends Activity implements CanvasView.Host, Net.Listener {

    public static final String VIEW = "view", EDIT = "edit", SOLO = "solo";

    private SharedPreferences prefs;
    private String role;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private final PDoc doc = new PDoc();
    private final State st = new State();
    /** Pantalla de Pixi Duo a la vista (el servicio lo mira antes de traer la mesa al frente). */
    static volatile boolean visible;
    private boolean stageShown, keepStage, connected, hadAutosave;
    /** Principal: dibujo nuevo pedido antes de conectarse con la mesa. */
    private JSONObject pendingNew;

    private FrameLayout root;
    private CanvasView canvas;
    private PreviewView preview, mini;
    private TextView connLabel, mesaLabel, chip, hexLabel, alphaLabel, undoBtn, redoBtn, gridBtn;
    private TextView mirrorBtn, blendBtn, fillBtn;
    private final TextView[] sizeBtns = new TextView[4];
    private SeekBar alphaBar;
    private Swatch swatch;
    private Grid paletteGrid, recentGrid;
    private LinearLayout layerRows;
    private Ui.ToolButton[] toolBtns;
    private int shownSver = -1, shownLayer = -1, shownVer = -1;
    private int[] palette;
    private final ArrayList<Integer> recent = new ArrayList<>();
    private boolean settingAlpha;

    // ================================================================ ciclo de vida
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences("px", MODE_PRIVATE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        WindowManager.LayoutParams wlp = getWindow().getAttributes();
        wlp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        getWindow().setAttributes(wlp);
        String r = getIntent().getStringExtra("role");
        if (r == null) r = prefs.getString("role", null);
        if (r == null) { chooseRole(); return; }
        start(r);
    }

    private void start(String r) {
        role = r;
        if (isEdit()) { setShowWhenLocked(true); setTurnScreenOn(true); }
        if (!isView()) loadAutosave();
        if (!isEdit()) restoreState();
        loadPalette();
        if (isEdit()) buildEdit(); else buildMain();
        if (!isSolo()) { LinkService.start(this, role); LinkService.attach(this); }
        askPermissions();
        if (!isEdit()) Updater.checkQuiet(this);
        refreshAll();
        if (!isEdit()) ui.post(() -> newDialog(true));
    }

    private void askPermissions() {
        if (android.os.Build.VERSION.SDK_INT >= 33 && !isSolo()
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != android.content.pm.PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 5);
        if (isEdit() && xiaomi() && !prefs.getBoolean("miuiAsked", false)) {
            prefs.edit().putBoolean("miuiAsked", true).putBoolean("overlayAsked", true).apply();
            permsDialog();
            return;
        }
        if (isEdit() && !android.provider.Settings.canDrawOverlays(this) && !prefs.getBoolean("overlayAsked", false)) {
            prefs.edit().putBoolean("overlayAsked", true).apply();
            new AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
                    .setTitle("Mesa automática")
                    .setMessage("Para que la mesa de trabajo aparezca sola cuando abras Pixi Duo en el principal, "
                            + "Android pide permitir \"Mostrar sobre otras apps\" para Pixi Duo en este teléfono.")
                    .setNegativeButton("Ahora no", null)
                    .setPositiveButton("Abrir ajustes", (d, w) -> openOr(new Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:" + getPackageName())))).show();
        }
    }

    static boolean xiaomi() {
        String m = (android.os.Build.MANUFACTURER + " " + android.os.Build.BRAND).toLowerCase(Locale.ROOT);
        return m.contains("xiaomi") || m.contains("redmi") || m.contains("poco");
    }

    private void permsDialog() {
        boolean mi = xiaomi();
        String msg = (isView() ? "Esto se revisa en el EXTENDIDO (el de la mesa). En este teléfono basta con permitir los avisos.\n\n" : "")
                + "Para que la mesa aparezca sola al abrir Pixi Duo en el principal:\n\n"
                + "• Mostrar sobre otras apps: " + (android.provider.Settings.canDrawOverlays(this) ? "listo ✓" : "falta") + "\n"
                + (mi ? "• Xiaomi: en Otros permisos, activa \"Mostrar ventanas emergentes mientras se ejecuta en segundo plano\" "
                + "y \"Mostrar en pantalla de bloqueo\".\n• Xiaomi: activa el Inicio automático.\n"
                + "• Ahorro de batería de la app: Sin restricciones.\n" : "")
                + "\nSi aun así no aparece, en el extendido sale un aviso de Pixi Duo para tocar.";
        AlertDialog.Builder b = new AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
                .setTitle("Permisos para la mesa").setMessage(msg).setNegativeButton("Cerrar", null);
        b.setPositiveButton(mi ? "Otros permisos" : "Mostrar sobre otras apps", (d, w) -> {
            Intent i;
            if (mi) i = new Intent("miui.intent.action.APP_PERM_EDITOR")
                    .setClassName("com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity")
                    .putExtra("extra_pkgname", getPackageName());
            else i = new Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName()));
            openOr(i);
        });
        b.setNeutralButton(mi ? "Inicio automático" : "Ajustes de la app", (d, w) -> openOr(mi ? new Intent().setComponent(
                new android.content.ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")) : null));
        b.show();
    }

    private void openOr(Intent i) {
        try { if (i != null) { startActivity(i); return; } } catch (Exception ignored) { }
        try { startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName()))); }
        catch (Exception ignored) { }
    }

    private boolean isView() { return VIEW.equals(role); }
    private boolean isEdit() { return EDIT.equals(role); }
    private boolean isSolo() { return SOLO.equals(role); }

    @Override protected void onResume() { super.onResume(); hideBars(); keepStage = false; }

    @Override protected void onStart() {
        super.onStart();
        visible = true;
        if (role == null) return;
        if (isEdit()) { send("pxVis", "on", true); LinkService.cancelStageNotice(this); }
        else if (isView() && connected) askStage();
    }

    /** Principal: pide la mesa al extendido y lo repite si no aparece. */
    private void askStage() {
        send("pxShow");
        ui.removeCallbacks(stageRetry);
        stageTries = 0;
        ui.postDelayed(stageRetry, 2500);
    }

    private int stageTries;
    private final Runnable stageRetry = new Runnable() {
        @Override public void run() {
            if (!visible || !connected || stageShown || !isView()) return;
            if (++stageTries <= 2) { send("pxShow"); ui.postDelayed(this, 2500); }
            else Ui.toast(PixiActivity.this, "La mesa no se abrió sola: en el extendido toca el aviso de Pixi Duo (☰ › Permisos en Xiaomi)");
        }
    };

    @Override protected void onStop() {
        super.onStop();
        visible = false;
        if (role == null) return;
        if (isEdit()) send("pxVis", "on", false);
        else if (isView() && connected && !keepStage && !isChangingConfigurations()) send("pxHide");
    }

    @Override public void startActivityForResult(Intent i, int code, Bundle opts) {
        keepStage = true;
        super.startActivityForResult(i, code, opts);
    }

    @Override public void startActivity(Intent i) {
        keepStage = true;
        super.startActivity(i);
    }

    @Override public void onWindowFocusChanged(boolean f) { super.onWindowFocusChanged(f); if (f) hideBars(); }

    @Override protected void onPause() {
        super.onPause();
        if (role == null) return;
        if (!isView()) { ui.removeCallbacks(saveR); writeAutosave(); }
        if (!isEdit()) saveState();
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        LinkService.detach(this);
    }

    @SuppressWarnings("deprecation")
    private void hideBars() {
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
    }

    private int dp(float v) { return Ui.dp(this, v); }

    // ================================================================ elegir el papel de este teléfono
    private void chooseRole() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setBackgroundColor(Ui.WORK);
        box.setPadding(dp(24), dp(16), dp(24), dp(16));
        TextView t = Ui.label(this, "Pixi Duo", 30, 0xFFFFFFFF);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setGravity(Gravity.CENTER);
        box.addView(t);
        TextView q = Ui.label(this, "¿Qué es este teléfono?", 16, 0xFFFFFFFF);
        q.setGravity(Gravity.CENTER);
        q.setPadding(0, dp(4), 0, dp(16));
        box.addView(q);
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER);
        row.addView(roleCard("Principal", "Arriba: cómo se ve, colores, herramientas y capas", VIEW, true));
        row.addView(roleCard("Extendido", "Abajo: la mesa de trabajo para dibujar", EDIT, false));
        row.addView(roleCard("Un solo teléfono", "Todo junto en esta pantalla", SOLO, false));
        box.addView(row);
        setContentView(box);
    }

    private View roleCard(String title, String sub, final String r, boolean main) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setGravity(Gravity.CENTER);
        c.setPadding(dp(16), dp(18), dp(16), dp(18));
        Ui.panel(c, main ? Ui.violet(this) : Ui.glass(this));
        TextView a = Ui.label(this, title, 20, main ? 0xFFFFFFFF : Ui.INK);
        a.setTypeface(Typeface.DEFAULT_BOLD);
        a.setGravity(Gravity.CENTER);
        TextView b = Ui.label(this, sub, 13, main ? 0xFFFFFFFF : 0xFF555555);
        b.setGravity(Gravity.CENTER);
        c.addView(a);
        c.addView(b);
        c.setOnClickListener(v -> { prefs.edit().putString("role", r).apply(); recreate(); });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(200), dp(130));
        lp.setMargins(dp(8), 0, dp(8), 0);
        c.setLayoutParams(lp);
        return c;
    }

    // ================================================================ armar pantallas
    /** Extendido: la mesa de trabajo, con deshacer y rehacer. */
    private void buildEdit() {
        root = new FrameLayout(this);
        root.setBackgroundColor(Ui.WORK);
        root.addView(buildStage(), new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
    }

    /** La mesa con su barra (↶ ↷ ⊡ ▦) a la derecha y un rótulo con la herramienta y el color arriba. */
    private View buildStage() {
        FrameLayout f = new FrameLayout(this);
        canvas = new CanvasView(this, this);
        canvas.rightPad = dp(64);
        canvas.grid = prefs.getBoolean("grid", true);
        f.addView(canvas, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setPadding(dp(6), dp(6), dp(6), dp(6));
        Ui.panel(bar, Ui.glass(this));
        undoBtn = Ui.sym(this, "↶", "Deshacer", () -> submit(op("undo")));
        redoBtn = Ui.sym(this, "↷", "Rehacer", () -> submit(op("redo")));
        TextView fitB = Ui.sym(this, "⊡", "Encuadrar el dibujo", () -> canvas.fit());
        gridBtn = Ui.sym(this, "▦", "Mostrar u ocultar la grilla", () -> {
            canvas.grid = !canvas.grid;
            prefs.edit().putBoolean("grid", canvas.grid).apply();
            refreshStage();
            canvas.invalidate();
        });
        undoBtn.setTextSize(24);
        redoBtn.setTextSize(24);
        for (TextView t : new TextView[]{undoBtn, redoBtn, fitB, gridBtn}) bar.addView(t, lp(dp(50), dp(50), 0, dp(3), 0, dp(3)));
        FrameLayout.LayoutParams bl = new FrameLayout.LayoutParams(-2, -2, Gravity.END | Gravity.CENTER_VERTICAL);
        bl.setMargins(0, 0, dp(6), 0);
        f.addView(bar, bl);

        chip = Ui.label(this, "", 13, Ui.INK);
        chip.setPadding(dp(10), dp(5), dp(12), dp(5));
        chip.setCompoundDrawablePadding(dp(8));
        chip.setGravity(Gravity.CENTER_VERTICAL);
        Ui.panel(chip, Ui.glass(this));
        FrameLayout.LayoutParams cl = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
        cl.setMargins(dp(8), dp(8), 0, 0);
        f.addView(chip, cl);
        return f;
    }

    /** Principal y modo solo: herramientas | vista (o mesa en solo) | colores | capas. */
    private void buildMain() {
        root = new FrameLayout(this);
        root.setBackgroundColor(Ui.WORK);
        LinearLayout row = new LinearLayout(this);
        row.setPadding(dp(8), dp(8), dp(8), dp(8));
        root.addView(row, new FrameLayout.LayoutParams(-1, -1));

        row.addView(buildTools(), new LinearLayout.LayoutParams(dp(100), -1));
        View center;
        if (isSolo()) center = buildStage();
        else center = buildPreview();
        row.addView(center, lp(0, -1, dp(8), 0, dp(8), 0));
        ((LinearLayout.LayoutParams) center.getLayoutParams()).weight = 1;
        row.addView(buildColors(), new LinearLayout.LayoutParams(dp(196), -1));
        row.addView(buildLayers(), lp(dp(168), -1, dp(8), 0, 0, 0));
        setContentView(root);
    }

    private View buildTools() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(6), dp(6), dp(6), dp(6));
        Ui.panel(col, Ui.violet(this));
        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        LinearLayout in = new LinearLayout(this);
        in.setOrientation(LinearLayout.VERTICAL);
        sv.addView(in);
        col.addView(sv, new LinearLayout.LayoutParams(-1, -1));

        LinearLayout top = new LinearLayout(this);
        TextView menu = Ui.sym(this, "☰", "Menú", this::menu);
        TextView quit = Ui.sym(this, "⏻", "Cerrar Pixi Duo", this::askQuit);
        for (TextView t : new TextView[]{menu, quit}) { t.setTextColor(0xFFFFFFFF); }
        top.addView(menu, weighted(dp(38)));
        top.addView(quit, weightedM(dp(38), dp(6)));
        in.addView(top);

        toolBtns = new Ui.ToolButton[State.COUNT];
        LinearLayout r = null;
        for (int i = 0; i < State.COUNT; i++) {
            if (i % 2 == 0) { r = new LinearLayout(this); in.addView(r, lp(-1, -2, 0, i == 0 ? dp(8) : 0, 0, 0)); }
            final int t = i;
            toolBtns[i] = new Ui.ToolButton(this, i);
            toolBtns[i].setOnClickListener(v -> setTool(t));
            r.addView(toolBtns[i], weighted(dp(42)));
        }

        TextView sz = Ui.label(this, "Tamaño", 12, 0xFFFFFFFF);
        sz.setPadding(dp(2), dp(8), 0, dp(2));
        in.addView(sz);
        LinearLayout srow = new LinearLayout(this);
        for (int i = 0; i < 4; i++) {
            final int s = i + 1;
            sizeBtns[i] = Ui.sym(this, String.valueOf(s), "Pincel de " + s + " px", () -> { st.size = s; stateChanged(); });
            sizeBtns[i].setTextSize(13);
            srow.addView(sizeBtns[i], i == 0 ? weighted(dp(30)) : weightedM(dp(30), dp(3)));
        }
        in.addView(srow);

        mirrorBtn = Ui.sym(this, "◧ Espejo", "Lo que pintas se repite al otro lado", () -> { st.mirror = !st.mirror; stateChanged(); });
        blendBtn = Ui.sym(this, "◑ Mezclar", "Los colores translúcidos se mezclan con lo que hay (si no, lo reemplazan)",
                () -> { st.blend = !st.blend; stateChanged(); });
        fillBtn = Ui.sym(this, "■ Relleno", "Rectángulos y óvalos rellenos", () -> { st.fillShape = !st.fillShape; stateChanged(); });
        for (TextView t : new TextView[]{mirrorBtn, blendBtn, fillBtn}) {
            t.setTextSize(12);
            in.addView(t, lp(-1, dp(32), 0, dp(6), 0, 0));
        }
        return col;
    }

    private View buildPreview() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(10), dp(6), dp(10), dp(4));
        Ui.panel(box, Ui.glass(this));
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        connLabel = Ui.label(this, "", 12, 0xFF555555);
        connLabel.setOnClickListener(v -> connectionDialog());
        head.addView(connLabel, new LinearLayout.LayoutParams(0, -2, 1));
        mesaLabel = Ui.label(this, "", 12, Ui.GREEN);
        mesaLabel.setOnClickListener(v -> { if (connected) askStage(); else connectionDialog(); });
        head.addView(mesaLabel);
        box.addView(head);
        preview = new PreviewView(this, () -> doc, -1);
        preview.showInfo = true;
        preview.bg = prefs.getInt("bg", 0);
        preview.setOnClickListener(v -> {
            preview.bg = (preview.bg + 1) % PreviewView.BGS.length;
            prefs.edit().putInt("bg", preview.bg).apply();
            preview.invalidate();
        });
        box.addView(preview, new LinearLayout.LayoutParams(-1, 0, 1));
        return box;
    }

    private View buildColors() {
        ScrollView sv = new ScrollView(this);
        Ui.panel(sv, Ui.glass(this));
        LinearLayout in = new LinearLayout(this);
        in.setOrientation(LinearLayout.VERTICAL);
        in.setPadding(dp(10), dp(10), dp(10), dp(10));
        sv.addView(in);

        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        swatch = new Swatch(this);
        swatch.setOnClickListener(v -> openMixer());
        swatch.setOnLongClickListener(v -> { Ui.toast(this, "Toca para abrir el mezclador"); return true; });
        top.addView(swatch, new LinearLayout.LayoutParams(dp(54), dp(54)));
        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setPadding(dp(10), 0, 0, 0);
        hexLabel = Ui.label(this, "", 15, Ui.INK);
        hexLabel.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        alphaLabel = Ui.label(this, "", 12, 0xFF555555);
        info.addView(hexLabel);
        info.addView(alphaLabel);
        TextView mixB = Ui.sym(this, "Mezclador…", "Elegir cualquier color, con transparencia", this::openMixer);
        mixB.setTextSize(12);
        info.addView(mixB, lp(-1, dp(28), 0, dp(4), 0, 0));
        top.addView(info, new LinearLayout.LayoutParams(0, -2, 1));
        in.addView(top);

        alphaBar = new SeekBar(this);
        alphaBar.setMax(255);
        alphaBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int v, boolean user) {
                if (!user || settingAlpha) return;
                st.color = (st.color & 0x00FFFFFF) | (v << 24);
                refreshColors();
            }
            @Override public void onStartTrackingTouch(SeekBar s) { }
            @Override public void onStopTrackingTouch(SeekBar s) { stateChanged(); }
        });
        in.addView(alphaBar, lp(-1, dp(32), 0, dp(4), 0, 0));

        in.addView(Ui.label(this, "Paleta (mantén presionado para cambiar un color)", 11, 0xFF555555));
        paletteGrid = new Grid(this);
        paletteGrid.tap = i -> setColor(palette[i], true);
        paletteGrid.hold = this::paletteMenu;
        in.addView(paletteGrid, lp(-1, -2, 0, dp(4), 0, 0));
        in.addView(Ui.label(this, "Recientes", 11, 0xFF555555), lp(-2, -2, 0, dp(8), 0, 0));
        recentGrid = new Grid(this);
        recentGrid.tap = i -> { if (i < recent.size()) setColor(recent.get(i), false); };
        in.addView(recentGrid, lp(-1, -2, 0, dp(4), 0, 0));
        return sv;
    }

    private View buildLayers() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(8), dp(8), dp(8), dp(8));
        Ui.panel(col, Ui.glass(this));
        if (isSolo()) { // en un teléfono, una vista chica de cómo se ve
            mini = new PreviewView(this, () -> doc, -1);
            mini.bg = prefs.getInt("bg", 0);
            mini.setOnClickListener(v -> { mini.bg = (mini.bg + 1) % PreviewView.BGS.length; prefs.edit().putInt("bg", mini.bg).apply(); mini.invalidate(); });
            col.addView(mini, new LinearLayout.LayoutParams(-1, dp(96)));
        }
        TextView t = Ui.label(this, "Capas", 14, Ui.INK);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        col.addView(t);
        LinearLayout btns = new LinearLayout(this);
        String[][] b = {{"＋", "Capa nueva encima"}, {"⧉", "Duplicar la capa"}, {"▲", "Subir la capa"}, {"▼", "Bajar la capa"}, {"✕", "Eliminar la capa"}};
        Runnable[] acts = {
                () -> request(op("layerAdd", "at", st.layer + 1)),
                () -> request(op("layerDup", "l", st.layer)),
                () -> request(op("layerMove", "l", st.layer, "to", st.layer + 1)),
                () -> request(op("layerMove", "l", st.layer, "to", st.layer - 1)),
                this::deleteLayer};
        for (int i = 0; i < b.length; i++) {
            TextView x = Ui.sym(this, b[i][0], b[i][1], acts[i]);
            x.setTextSize(15);
            btns.addView(x, i == 0 ? weighted(dp(32)) : weightedM(dp(32), dp(3)));
        }
        col.addView(btns, lp(-1, -2, 0, dp(4), 0, dp(6)));
        ScrollView sv = new ScrollView(this);
        layerRows = new LinearLayout(this);
        layerRows.setOrientation(LinearLayout.VERTICAL);
        sv.addView(layerRows);
        col.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));
        TextView hint = Ui.label(this, "Mantén presionada una capa para más opciones", 10, 0xFF777777);
        col.addView(hint);
        return col;
    }

    private void deleteLayer() {
        if (doc.layers.size() <= 1) { Ui.toast(this, "El dibujo necesita al menos una capa"); return; }
        request(op("layerDel", "l", st.layer));
    }

    // ================================================================ refrescar
    private void refreshAll() {
        clampState();
        refreshTools();
        refreshColors();
        refreshLayers();
        refreshStage();
        if (preview != null) preview.invalidate();
        if (mini != null) mini.invalidate();
        if (canvas != null) canvas.invalidate();
        refreshConn();
    }

    private void refreshTools() {
        if (toolBtns == null) return;
        for (Ui.ToolButton b : toolBtns) b.setOn(b.tool == st.tool);
        for (int i = 0; i < 4; i++) Ui.mark(sizeBtns[i], st.size == i + 1, true);
        Ui.mark(mirrorBtn, st.mirror, true);
        Ui.mark(blendBtn, st.blend, true);
        Ui.mark(fillBtn, st.fillShape, true);
    }

    private void refreshColors() {
        if (swatch == null) return;
        swatch.invalidate();
        hexLabel.setText("#" + hexOf(st.color));
        int a = st.color >>> 24;
        alphaLabel.setText(a == 255 ? "Opaco" : "Translúcido " + Math.round(a * 100 / 255f) + " %");
        settingAlpha = true;
        alphaBar.setProgress(a);
        settingAlpha = false;
        paletteGrid.set(palette, st.color);
        int[] rc = new int[recent.size()];
        for (int i = 0; i < rc.length; i++) rc[i] = recent.get(i);
        recentGrid.set(rc, st.color);
    }

    /** Lista de capas: la de arriba primero. Se rearma solo si cambiaron las capas o la elegida. */
    private void refreshLayers() {
        if (layerRows == null) return;
        if (shownSver == doc.sver && shownLayer == st.layer) {
            if (shownVer != doc.version) {
                shownVer = doc.version;
                for (int i = 0; i < layerRows.getChildCount(); i++) {
                    View r = layerRows.getChildAt(i).findViewWithTag("thumb");
                    if (r != null) r.invalidate();
                }
            }
            return;
        }
        shownSver = doc.sver;
        shownLayer = st.layer;
        shownVer = doc.version;
        layerRows.removeAllViews();
        for (int i = doc.layers.size() - 1; i >= 0; i--) layerRows.addView(layerRow(i));
    }

    private View layerRow(final int i) {
        PDoc.Layer L = doc.layers.get(i);
        boolean cur = i == st.layer;
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(4), dp(3), dp(4), dp(3));
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(dp(8));
        g.setColor(cur ? 0x337E57C2 : 0x00000000);
        if (cur) g.setStroke(dp(1.5f), Ui.VIOLET);
        r.setBackground(g);
        TextView eye = Ui.label(this, L.vis ? "◉" : "◌", 18, L.vis ? Ui.INK : 0xFF999999);
        eye.setGravity(Gravity.CENTER);
        eye.setOnClickListener(v -> request(op("layerSet", "l", i, "vis", !L.vis)));
        r.addView(eye, new LinearLayout.LayoutParams(dp(26), dp(36)));
        PreviewView th = new PreviewView(this, () -> doc, i);
        th.setTag("thumb");
        r.addView(th, new LinearLayout.LayoutParams(dp(36), dp(36)));
        LinearLayout tx = new LinearLayout(this);
        tx.setOrientation(LinearLayout.VERTICAL);
        tx.setPadding(dp(6), 0, 0, 0);
        TextView n = Ui.label(this, L.name, 13, L.vis ? Ui.INK : 0xFF999999);
        n.setSingleLine(true);
        n.setEllipsize(android.text.TextUtils.TruncateAt.END);
        if (cur) n.setTypeface(Typeface.DEFAULT_BOLD);
        tx.addView(n);
        if (L.alpha < 255) tx.addView(Ui.label(this, "Opacidad " + Math.round(L.alpha * 100 / 255f) + " %", 10, 0xFF777777));
        r.addView(tx, new LinearLayout.LayoutParams(0, -2, 1));
        r.setOnClickListener(v -> { st.layer = i; stateChanged(); });
        r.setOnLongClickListener(v -> { st.layer = i; stateChanged(); layerMenu(i); return true; });
        r.setLayoutParams(lp(-1, -2, 0, 0, 0, dp(2)));
        return r;
    }

    private void refreshStage() {
        if (undoBtn != null) {
            undoBtn.setAlpha(doc.canUndo() ? 1f : 0.35f);
            redoBtn.setAlpha(doc.canRedo() ? 1f : 0.35f);
            gridBtn.setAlpha(canvas.grid ? 1f : 0.5f);
        }
        if (chip != null) {
            PDoc.Layer L = doc.layer(st.layer);
            String s = State.NAMES[st.tool];
            if (st.tool == State.PENCIL || st.tool == State.ERASER || st.tool == State.LINE || st.tool == State.RECT || st.tool == State.OVAL)
                s += " " + st.size + " px";
            if (st.mirror) s += " · espejo";
            s += " · " + (L != null ? L.name : "—");
            if (isEdit() && !connected) s += " · esperando al principal (IP " + Net.localIp() + ")";
            chip.setText(s);
            chip.setCompoundDrawablesRelative(colorChip(st.color), null, null, null);
        }
    }

    private android.graphics.drawable.Drawable colorChip(int c) {
        final int s = dp(18);
        android.graphics.drawable.Drawable dr = new android.graphics.drawable.Drawable() {
            final Paint p = new Paint();
            @Override public void draw(Canvas cv) {
                RectF r = new RectF(getBounds());
                Ui.checker(cv, r, s / 3f, p);
                p.setColor(c);
                cv.drawRect(r, p);
                p.setStyle(Paint.Style.STROKE);
                p.setColor(0x66000000);
                cv.drawRect(r, p);
                p.setStyle(Paint.Style.FILL);
            }
            @Override public void setAlpha(int a) { }
            @Override public void setColorFilter(android.graphics.ColorFilter f) { }
            @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
        };
        dr.setBounds(0, 0, s, s);
        return dr;
    }

    private void refreshConn() {
        if (connLabel != null) connLabel.setText(connected ? "Conectado con la mesa (" + LinkService.peer() + ")"
                : "Buscando la mesa… (toca para escribir la IP)");
        if (mesaLabel != null) {
            mesaLabel.setText(!connected ? "" : stageShown ? "mesa a la vista" : "mesa oculta (toca para mostrarla)");
            mesaLabel.setTextColor(stageShown ? Ui.GREEN : Ui.RED);
        }
    }

    private void clampState() {
        st.layer = Math.max(0, Math.min(st.layer, doc.layers.size() - 1));
    }

    // ================================================================ órdenes
    static JSONObject op(String name, Object... kv) {
        JSONObject o = new JSONObject();
        try {
            o.put("op", name);
            for (int i = 0; i + 1 < kv.length; i += 2) o.put((String) kv[i], kv[i + 1]);
        } catch (JSONException ignored) { }
        return o;
    }

    /** El principal pide la orden al extendido (dueño del documento); en solo se aplica aquí. */
    private void request(JSONObject o) {
        if (isView()) {
            if (!connected) { Ui.toast(this, "Sin conexión con la mesa"); return; }
            JSONObject m = new JSONObject();
            try { m.put("t", "pxReq"); m.put("op", o); } catch (JSONException ignored) { }
            sendRaw(m);
        } else submit(o);
    }

    /** Mesa y modo solo: aplica la orden y (en el extendido) la reenvía al principal, en orden. */
    @Override public void submit(JSONObject o) {
        if (!doc.apply(o)) return;
        if (isEdit()) {
            try {
                JSONObject m = new JSONObject(o.toString());
                m.put("t", "pxOp");
                sendRaw(m);
            } catch (JSONException ignored) { }
        }
        if (!isView()) scheduleSave();
        if (!isEdit()) afterOp(o);
        refreshAll();
    }

    /** Principal o solo: la capa elegida sigue a lo que pasó (capa nueva, movida, combinada…). */
    private void afterOp(JSONObject o) {
        int old = st.layer, l = o.optInt("l", st.layer);
        switch (o.optString("op")) {
            case "layerAdd": st.layer = o.optInt("at", st.layer); break;
            case "layerDup": st.layer = l + 1; break;
            case "layerDel":
            case "layerMerge": st.layer = Math.max(0, l - 1); break;
            case "layerMove": st.layer = o.optInt("to", st.layer); break;
            case "new": st.layer = 0; break;
            case "load": st.layer = doc.layers.size() - 1; break;
        }
        clampState();
        if (old != st.layer) stateChanged();
    }

    private void stateChanged() {
        refreshAll();
        if (isView()) {
            JSONObject m = st.toJson();
            try { m.put("t", "pxState"); } catch (JSONException ignored) { }
            sendRaw(m);
        }
    }

    private void setTool(int t) {
        st.tool = t;
        stateChanged();
    }

    private void setColor(int c, boolean remember) {
        st.color = c;
        if (remember) addRecent(c);
        stateChanged();
    }

    // ---- CanvasView.Host
    @Override public PDoc doc() { return doc; }

    @Override public State st() { return st; }

    @Override public void pick(int color) {
        if (st.color == color) return;
        if (isEdit()) {
            st.color = color;
            refreshStage();
            send("pxPick", "c", color);
        } else setColor(color, true);
    }

    @Override public void say(String s) { Ui.toast(this, s); }

    // ================================================================ red
    private void sendRaw(JSONObject m) { if (!isSolo()) LinkService.send(m); }

    private void send(String t, Object... kv) {
        JSONObject m = new JSONObject();
        try {
            m.put("t", t);
            for (int i = 0; i + 1 < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        } catch (JSONException ignored) { }
        sendRaw(m);
    }

    @Override public void onState(boolean on, String info) {
        connected = on;
        if (isEdit()) {
            if (on) {
                JSONObject m = new JSONObject();
                try { m.put("t", "pxFull"); m.put("doc", doc.toJson()); } catch (JSONException ignored) { }
                sendRaw(m);
                send("pxVis", "on", visible);
            }
        } else if (isView()) {
            if (!on) stageShown = false;
            if (on) {
                stateChanged();
                if (pendingNew != null) { request(pendingNew); pendingNew = null; }
                if (visible) askStage();
            }
        }
        refreshAll();
    }

    @Override public void onMessage(JSONObject m) {
        switch (m.optString("t")) {
            // ---- llegan al principal
            case "pxOp":
                if (doc.apply(m)) { afterOp(m); refreshAll(); }
                break;
            case "pxFull":
                if (doc.load(m.optJSONObject("doc"))) { clampState(); stateChanged(); }
                break;
            case "pxVis":
                stageShown = m.optBoolean("on");
                refreshConn();
                break;
            case "pxPick":
                setColor(m.optInt("c", st.color), true);
                break;
            case "pxMsg":
                Ui.toast(this, m.optString("msg"));
                break;
            case "pxHide":
                if (isEdit() && visible) moveTaskToBack(true);
                break;
            case "pxQuit":
                quit(false);
                break;
            // ---- llegan al extendido
            case "pxReq": {
                JSONObject o = m.optJSONObject("op");
                if (o != null) submit(o);
                break;
            }
            case "pxState":
                st.from(m);
                clampState();
                refreshAll();
                break;
        }
    }

    // ================================================================ dibujo nuevo (al iniciar y en el menú)
    private static final int[][] SIZES = {{8, 8}, {16, 16}, {24, 24}, {32, 32}, {48, 48}, {64, 64}, {96, 96}, {128, 128},
            {256, 256}, {160, 144}, {256, 224}, {320, 180}};
    private static final String[] SIZE_NOTES = {"ícono", "clásico", "", "personaje", "", "detallado", "", "grande",
            "muy grande", "Game Boy", "Super NES", "16:9"};

    private void newDialog(boolean atStart) {
        if (isFinishing()) return;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(8), dp(16), 0);
        final AlertDialog[] dlg = new AlertDialog[1];
        boolean canContinue = atStart && (isView() || hadAutosave);
        if (canContinue) {
            TextView cont = Ui.sym(this, isView() ? "Seguir con el dibujo de la mesa" : "Seguir con el dibujo anterior",
                    "Abrir lo que quedó guardado", () -> dlg[0].dismiss());
            cont.setTextSize(14);
            Ui.mark(cont, true, false);
            box.addView(cont, lp(-1, dp(42), 0, 0, 0, dp(8)));
        }
        box.addView(Ui.label(this, "Resoluciones típicas", 13, 0xFF555555));
        LinearLayout row = null;
        for (int i = 0; i < SIZES.length; i++) {
            if (i % 4 == 0) { row = new LinearLayout(this); box.addView(row, lp(-1, -2, 0, dp(6), 0, 0)); }
            final int w = SIZES[i][0], h = SIZES[i][1];
            TextView b = Ui.sym(this, w + "×" + h + (SIZE_NOTES[i].isEmpty() ? "" : "\n" + SIZE_NOTES[i]), w + " × " + h + " píxeles",
                    () -> { dlg[0].dismiss(); createNew(w, h); });
            b.setTextSize(13);
            b.setPadding(0, dp(4), 0, dp(4));
            row.addView(b, i % 4 == 0 ? weighted(dp(52)) : weightedM(dp(52), dp(6)));
        }
        box.addView(Ui.label(this, "Personalizada (1 a " + PDoc.MAX + " px)", 13, 0xFF555555), lp(-2, -2, 0, dp(12), 0, 0));
        LinearLayout cr = new LinearLayout(this);
        cr.setGravity(Gravity.CENTER_VERTICAL);
        final EditText ew = number("Ancho", prefs.getInt("cw", 40)), eh = number("Alto", prefs.getInt("ch", 30));
        cr.addView(ew, new LinearLayout.LayoutParams(dp(80), -2));
        cr.addView(Ui.label(this, " × ", 16, Ui.INK));
        cr.addView(eh, new LinearLayout.LayoutParams(dp(80), -2));
        TextView mk = Ui.sym(this, "Crear", "Crear con este tamaño", () -> {
            int w = parse(ew), h = parse(eh);
            if (w < 1 || h < 1 || w > PDoc.MAX || h > PDoc.MAX) { Ui.toast(this, "Usa entre 1 y " + PDoc.MAX + " píxeles"); return; }
            prefs.edit().putInt("cw", w).putInt("ch", h).apply();
            dlg[0].dismiss();
            createNew(w, h);
        });
        mk.setTextSize(14);
        cr.addView(mk, lp(0, dp(40), dp(10), 0, 0, 0));
        ((LinearLayout.LayoutParams) mk.getLayoutParams()).weight = 1;
        box.addView(cr, lp(-1, -2, 0, dp(4), 0, dp(8)));
        AlertDialog.Builder b = new AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
                .setTitle(atStart ? "Pixi Duo · ¿qué tamaño?" : "Dibujo nuevo").setView(scrollable(box));
        if (!atStart) b.setNegativeButton("Cancelar", null);
        dlg[0] = b.show();
    }

    private EditText number(String hint, int v) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setInputType(InputType.TYPE_CLASS_NUMBER);
        e.setText(String.valueOf(v));
        e.setGravity(Gravity.CENTER);
        return e;
    }

    private static int parse(EditText e) {
        try { return Integer.parseInt(e.getText().toString().trim()); } catch (Exception x) { return -1; }
    }

    private void createNew(int w, int h) {
        JSONObject o = op("new", "w", w, "h", h);
        if (isView() && !connected) {
            pendingNew = o;
            Ui.toast(this, "El dibujo de " + w + "×" + h + " se crea al conectar con la mesa");
            return;
        }
        request(o);
        if (canvas != null) ui.post(canvas::fit);
    }

    // ================================================================ colores
    static final int[] DEFAULT_PALETTE = {
            // PICO-8
            0xFF000000, 0xFF1D2B53, 0xFF7E2553, 0xFF008751, 0xFFAB5236, 0xFF5F574F, 0xFFC2C3C7, 0xFFFFF1E8,
            0xFFFF004D, 0xFFFFA300, 0xFFFFEC27, 0xFF00E436, 0xFF29ADFF, 0xFF83769C, 0xFFFF77A8, 0xFFFFCCAA,
            // más tonos (y dos translúcidos: luz y sombra)
            0xFFFFFFFF, 0xFF9E9E9E, 0xFF3B3B3B, 0xFF6B3E26, 0xFF8F563B, 0xFFD9A066, 0xFFEEC39A, 0xFF5B6EE1,
            0xFF306082, 0xFF37946E, 0xFF99E550, 0xFFFBF236, 0xFFDF7126, 0xFFAC3232, 0x80FFFFFF, 0x80000000};

    private void loadPalette() {
        palette = DEFAULT_PALETTE.clone();
        try {
            JSONArray a = new JSONArray(prefs.getString("palette", "[]"));
            for (int i = 0; i < Math.min(a.length(), palette.length); i++) palette[i] = a.getInt(i);
            JSONArray r = new JSONArray(prefs.getString("recent", "[]"));
            recent.clear();
            for (int i = 0; i < Math.min(r.length(), 8); i++) recent.add(r.getInt(i));
        } catch (Exception ignored) { }
    }

    private void savePalette() {
        JSONArray a = new JSONArray(), r = new JSONArray();
        for (int c : palette) a.put(c);
        for (int c : recent) r.put(c);
        prefs.edit().putString("palette", a.toString()).putString("recent", r.toString()).apply();
    }

    private void addRecent(int c) {
        recent.remove(Integer.valueOf(c));
        recent.add(0, c);
        while (recent.size() > 8) recent.remove(recent.size() - 1);
        savePalette();
    }

    private void paletteMenu(final int i) {
        String[] items = {"Poner aquí el color actual", "Editar este color…", "Volver al original"};
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
                .setTitle("Color " + (i + 1) + " de la paleta")
                .setItems(items, (d, w) -> {
                    if (w == 0) palette[i] = st.color;
                    else if (w == 1) { mixer(palette[i], "Editar color de la paleta", c -> { palette[i] = c; savePalette(); setColor(c, true); }); return; }
                    else palette[i] = DEFAULT_PALETTE[i];
                    savePalette();
                    refreshColors();
                }).show();
    }

    private void openMixer() { mixer(st.color, "Color", c -> setColor(c, true)); }

    /** Mezclador: cuadro y barras de tono y transparencia, y código hexadecimal (RRGGBB o AARRGGBB). */
    private void mixer(int start, String title, final java.util.function.IntConsumer onOk) {
        final ColorMixer mx = new ColorMixer(this, start);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(8), dp(16), 0);
        box.addView(mx, new LinearLayout.LayoutParams(dp(330), dp(150)));
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(8), 0, 0);
        row.addView(Ui.label(this, "#", 16, Ui.INK));
        final EditText hex = new EditText(this);
        hex.setSingleLine(true);
        hex.setTextSize(15);
        hex.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        hex.setText(hexOf(mx.color()));
        row.addView(hex, new LinearLayout.LayoutParams(dp(130), -2));
        row.addView(Ui.label(this, "  8 cifras = con transparencia", 11, 0xFF777777));
        final boolean[] typing = {false};
        mx.onChange = c -> { if (!typing[0]) hex.setText(hexOf(c)); };
        hex.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(android.text.Editable s) {
                Integer c = parseHex(s.toString());
                if (c == null || !hex.hasFocus()) return;
                typing[0] = true;
                mx.set(c);
                typing[0] = false;
            }
        });
        box.addView(row);
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
                .setTitle(title).setView(scrollable(box))
                .setNegativeButton("Cancelar", null)
                .setPositiveButton("Listo", (d, w) -> onOk.accept(mx.color()))
                .show();
    }

    static String hexOf(int c) {
        return (c >>> 24) == 0xFF ? String.format(Locale.US, "%06X", c & 0xFFFFFF) : String.format(Locale.US, "%08X", c);
    }

    static Integer parseHex(String s) {
        s = s.trim().replace("#", "");
        if (!s.matches("[0-9a-fA-F]{6}|[0-9a-fA-F]{8}")) return null;
        long v = Long.parseLong(s, 16);
        return s.length() == 6 ? (int) (0xFF000000L | v) : (int) v;
    }

    /** El color actual, grande, sobre cuadritos (se nota la transparencia). */
    private final class Swatch extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();

        Swatch(android.content.Context c) { super(c); }

        @Override protected void onDraw(Canvas c) {
            r.set(0, 0, getWidth(), getHeight());
            Ui.checker(c, r, dp(9), p);
            p.setColor(st.color);
            c.drawRect(r, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dp(1.5f));
            p.setColor(0x66000000);
            c.drawRect(r, p);
            p.setStyle(Paint.Style.FILL);
        }
    }

    /** Grilla de colores (8 por fila). Tocar = usar; mantener = opciones. */
    private final class Grid extends View {
        java.util.function.IntConsumer tap, hold;
        private int[] colors = new int[0];
        private int current;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private final GestureDetector gd;

        Grid(android.content.Context c) {
            super(c);
            gd = new GestureDetector(c, new GestureDetector.SimpleOnGestureListener() {
                @Override public boolean onDown(MotionEvent e) { return true; }
                @Override public boolean onSingleTapUp(MotionEvent e) {
                    int i = at(e);
                    if (i >= 0 && tap != null) tap.accept(i);
                    return true;
                }
                @Override public void onLongPress(MotionEvent e) {
                    int i = at(e);
                    if (i >= 0 && hold != null) hold.accept(i);
                }
            });
        }

        void set(int[] c, int cur) {
            boolean grow = c.length != colors.length;
            colors = c;
            current = cur;
            if (grow) requestLayout();
            invalidate();
        }

        private float cell() { return getWidth() / 8f; }

        private int at(MotionEvent e) {
            int i = (int) (e.getY() / cell()) * 8 + (int) (e.getX() / cell());
            return i >= 0 && i < colors.length ? i : -1;
        }

        @Override protected void onMeasure(int ws, int hs) {
            int w = MeasureSpec.getSize(ws);
            int rows = Math.max(1, (colors.length + 7) / 8);
            setMeasuredDimension(w, Math.round(w / 8f * rows));
        }

        @Override protected void onDraw(Canvas c) {
            float s = cell(), g = dp(2);
            if (colors.length == 0) {
                p.setColor(0xFF999999);
                p.setTextSize(dp(11));
                c.drawText("(aún no hay)", g, s * 0.65f, p);
                return;
            }
            for (int i = 0; i < colors.length; i++) {
                float x = (i % 8) * s, y = (i / 8) * s;
                r.set(x + g, y + g, x + s - g, y + s - g);
                Ui.checker(c, r, r.width() / 2, p);
                p.setColor(colors[i]);
                c.drawRect(r, p);
                if (colors[i] == current) {
                    p.setStyle(Paint.Style.STROKE);
                    p.setStrokeWidth(dp(2));
                    p.setColor(Ui.VIOLET);
                    c.drawRect(x + g / 2, y + g / 2, x + s - g / 2, y + s - g / 2, p);
                    p.setStyle(Paint.Style.FILL);
                }
            }
        }

        @Override public boolean onTouchEvent(MotionEvent e) { return gd.onTouchEvent(e); }
    }

    // ================================================================ capas
    private void layerMenu(final int i) {
        PDoc.Layer L = doc.layer(i);
        if (L == null) return;
        String[] items = {"Renombrar…", "Opacidad…", "Duplicar", "Combinar con la de abajo", "Limpiar (dejarla vacía)",
                "Voltear horizontal", "Voltear vertical", L.vis ? "Ocultar" : "Mostrar", "Eliminar"};
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
                .setTitle(L.name)
                .setItems(items, (d, w) -> {
                    switch (w) {
                        case 0: rename(i); break;
                        case 1: opacity(i); break;
                        case 2: request(op("layerDup", "l", i)); break;
                        case 3:
                            if (i == 0) Ui.toast(this, "Es la capa de más abajo");
                            else request(op("layerMerge", "l", i));
                            break;
                        case 4: request(op("clear", "l", i)); break;
                        case 5: request(op("flip", "l", i, "v", 0)); break;
                        case 6: request(op("flip", "l", i, "v", 1)); break;
                        case 7: request(op("layerSet", "l", i, "vis", !L.vis)); break;
                        case 8: deleteLayer(); break;
                    }
                }).show();
    }

    private void rename(final int i) {
        PDoc.Layer L = doc.layer(i);
        if (L == null) return;
        final EditText e = new EditText(this);
        e.setSingleLine(true);
        e.setText(L.name);
        e.selectAll();
        FrameLayout f = new FrameLayout(this);
        f.setPadding(dp(20), dp(8), dp(20), 0);
        f.addView(e);
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
                .setTitle("Nombre de la capa").setView(f)
                .setNegativeButton("Cancelar", null)
                .setPositiveButton("Listo", (d, w) -> {
                    String s = e.getText().toString().trim();
                    if (!s.isEmpty()) request(op("layerSet", "l", i, "name", s));
                }).show();
    }

    private void opacity(final int i) {
        PDoc.Layer L = doc.layer(i);
        if (L == null) return;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        final TextView lab = Ui.label(this, Math.round(L.alpha * 100 / 255f) + " %", 15, Ui.INK);
        box.addView(lab);
        SeekBar sb = new SeekBar(this);
        sb.setMax(100);
        sb.setProgress(Math.round(L.alpha * 100 / 255f));
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int v, boolean u) {
                lab.setText(v + " %");
                if (u) request(op("layerSet", "l", i, "a", Math.round(v * 255 / 100f)));
            }
            @Override public void onStartTrackingTouch(SeekBar s) { }
            @Override public void onStopTrackingTouch(SeekBar s) { }
        });
        box.addView(sb, lp(-1, dp(40), 0, dp(6), 0, 0));
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
                .setTitle("Opacidad de " + L.name).setView(box).setPositiveButton("Listo", null).show();
    }

    // ================================================================ menú
    private static final int REQ_SAVE = 41, REQ_OPEN = 42;

    private void menu() {
        String[] items = {"Dibujo nuevo…", "Exportar PNG…", "Guardar proyecto (.pixi)…", "Abrir proyecto o imagen…",
                "Conexión", "Cambiar el papel de este teléfono", "Buscar actualización", "Permisos para la mesa",
                "Cerrar Pixi Duo", "Acerca de Pixi Duo"};
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
                .setItems(items, (d, w) -> {
                    switch (w) {
                        case 0: newDialog(false); break;
                        case 1: exportDialog(); break;
                        case 2: {
                            Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                                    .setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE, "dibujo-" + stamp() + ".pixi");
                            try { startActivityForResult(i, REQ_SAVE); } catch (Exception e) { Ui.toast(this, "No hay selector de archivos"); }
                            break;
                        }
                        case 3: {
                            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
                            try { startActivityForResult(i, REQ_OPEN); } catch (Exception e) { Ui.toast(this, "No hay selector de archivos"); }
                            break;
                        }
                        case 4: connectionDialog(); break;
                        case 5:
                            prefs.edit().remove("role").apply();
                            LinkService.detach(this);
                            LinkService.stop(this);
                            recreate();
                            break;
                        case 6: Updater.check(this); break;
                        case 7: permsDialog(); break;
                        case 8: askQuit(); break;
                        case 9: about(); break;
                    }
                }).show();
    }

    private static String stamp() {
        return new java.text.SimpleDateFormat("yyMMdd-HHmm", Locale.US).format(new java.util.Date());
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null || data.getData() == null) return;
        final Uri u = data.getData();
        if (req == REQ_SAVE) {
            try {
                Export.writeProject(this, u, doc);
                Ui.toast(this, "Proyecto guardado (con sus capas)");
            } catch (Exception e) { Ui.toast(this, "No se pudo guardar: " + e.getMessage()); }
        } else if (req == REQ_OPEN) {
            try {
                JSONObject d = Export.readAny(this, u);
                request(op("load", "doc", d));
                if (canvas != null) ui.post(canvas::fit);
            } catch (Exception e) {
                new AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert).setTitle("No se pudo abrir")
                        .setMessage(String.valueOf(e.getMessage())).setPositiveButton("Cerrar", null).show();
            }
        }
    }

    // ---- exportar PNG
    private void exportDialog() {
        if (android.os.Build.VERSION.SDK_INT < 29
                && checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.WRITE_EXTERNAL_STORAGE}, 9);
            Ui.toast(this, "Permite guardar imágenes y vuelve a exportar");
            return;
        }
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        box.addView(Ui.label(this, "Nombre", 13, 0xFF555555));
        final EditText name = new EditText(this);
        name.setSingleLine(true);
        name.setText("pixi-" + stamp());
        box.addView(name);
        box.addView(Ui.label(this, "Tamaño (cada píxel se agranda sin suavizar)", 13, 0xFF555555), lp(-2, -2, 0, dp(8), 0, 0));
        LinearLayout row = new LinearLayout(this);
        final int[] scales = {1, 2, 4, 8, 16, 32};
        final int[] chosen = {prefs.getInt("scale", 1)};
        final TextView[] sb = new TextView[scales.length];
        for (int i = 0; i < scales.length; i++) {
            final int s = scales[i];
            boolean ok = doc.w * s <= 8192 && doc.h * s <= 8192;
            sb[i] = Ui.sym(this, "×" + s, (doc.w * s) + " × " + (doc.h * s) + " px", null);
            sb[i].setTextSize(13);
            sb[i].setEnabled(ok);
            sb[i].setAlpha(ok ? 1f : 0.3f);
            row.addView(sb[i], i == 0 ? weighted(dp(36)) : weightedM(dp(36), dp(4)));
        }
        final TextView dims = Ui.label(this, "", 12, 0xFF555555);
        Runnable mark = () -> {
            for (int i = 0; i < scales.length; i++) Ui.mark(sb[i], scales[i] == chosen[0], false);
            dims.setText((doc.w * chosen[0]) + " × " + (doc.h * chosen[0]) + " px · PNG con transparencia");
        };
        for (int i = 0; i < scales.length; i++) {
            final int s = scales[i];
            sb[i].setOnClickListener(v -> { chosen[0] = s; mark.run(); });
        }
        if (doc.w * chosen[0] > 8192 || doc.h * chosen[0] > 8192) chosen[0] = 1;
        mark.run();
        box.addView(row, lp(-1, -2, 0, dp(4), 0, 0));
        box.addView(dims, lp(-2, -2, 0, dp(4), 0, 0));
        final CheckBox only = new CheckBox(this);
        only.setText("Solo la capa actual (" + (doc.layer(st.layer) != null ? doc.layer(st.layer).name : "") + ")");
        box.addView(only);
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
                .setTitle("Exportar PNG").setView(scrollable(box))
                .setNegativeButton("Cancelar", null)
                .setPositiveButton("Exportar", (d, w) -> {
                    prefs.edit().putInt("scale", chosen[0]).apply();
                    exportPng(name.getText().toString().trim(), chosen[0], only.isChecked() ? st.layer : -1);
                }).show();
    }

    private void exportPng(String name, int scale, int layer) {
        if (name.isEmpty()) name = "pixi-" + stamp();
        name = name.replaceAll("[\\\\/:*?\"<>|]", "_");
        try {
            android.graphics.Bitmap b = Export.image(doc, scale, layer);
            final Uri u = Export.savePng(this, b, name);
            b.recycle();
            new AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
                    .setTitle("PNG listo")
                    .setMessage("Quedó en Imágenes › " + Export.FOLDER + " como " + name + ".png")
                    .setNegativeButton("Cerrar", null)
                    .setPositiveButton("Compartir", (d, w) -> {
                        Intent s = new Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, u)
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        try { startActivity(Intent.createChooser(s, "Compartir PNG")); } catch (Exception ignored) { }
                    }).show();
        } catch (Exception e) {
            Ui.toast(this, "No se pudo exportar: " + e.getMessage());
        }
    }

    // ================================================================ cerrar, acerca de, conexión
    private void askQuit() {
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
                .setTitle("Cerrar Pixi Duo")
                .setMessage(isSolo() ? "Tu dibujo queda guardado." : "Se cierra en los dos teléfonos. Tu dibujo queda guardado en la mesa.")
                .setNegativeButton("Cancelar", null)
                .setPositiveButton("Cerrar", (d, w) -> quit(true))
                .show();
    }

    void quit(boolean tell) {
        if (role != null && !isView()) { ui.removeCallbacks(saveR); writeAutosave(); }
        if (tell && !isSolo()) send("pxQuit");
        LinkService.detach(this);
        if (!isSolo()) ui.postDelayed(() -> LinkService.stop(getApplicationContext()), tell ? 600 : 0);
        finishAndRemoveTask();
    }

    private void about() {
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
                .setTitle("Pixi Duo " + Updater.clean(Updater.installed(this)))
                .setMessage("Pixel art en dos pantallas.\nArriba: cómo se ve, colores, herramientas y capas.\n"
                        + "Abajo: la mesa de trabajo, con deshacer y rehacer.\n\nPapel de este teléfono: " + roleName())
                .setPositiveButton("Listo", null).show();
    }

    private String roleName() { return isView() ? "Principal" : isEdit() ? "Extendido" : "Un solo teléfono"; }

    private void connectionDialog() {
        if (isSolo()) { Ui.toast(this, "Modo un solo teléfono: no usa conexión"); return; }
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        String txt = "Este teléfono: " + roleName() + "\nIP en el WiFi: " + Net.localIp() + "\nEstado: "
                + (connected ? "conectado con " + LinkService.peer() : "sin conexión");
        box.addView(Ui.label(this, txt, 15, Ui.INK));
        final EditText ip = new EditText(this);
        if (isView()) {
            box.addView(Ui.label(this, "\nSi no se encuentran solos, escribe la IP del extendido:", 13, 0xFF555555));
            ip.setHint("192.168.0.10");
            ip.setInputType(InputType.TYPE_CLASS_PHONE);
            ip.setText(prefs.getString("ip", ""));
            box.addView(ip);
        }
        AlertDialog.Builder b = new AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
                .setTitle("Conexión").setView(box).setNegativeButton("Cerrar", null);
        if (isView()) b.setPositiveButton("Conectar", (d, w) -> {
            String s = ip.getText().toString().trim();
            prefs.edit().putString("ip", s).apply();
            if (!s.isEmpty()) LinkService.connectTo(s);
        });
        b.show();
    }

    SharedPreferences prefs() { return prefs; }

    // ================================================================ guardado automático (mesa y solo)
    private final Runnable saveR = this::writeAutosave;

    private void scheduleSave() {
        ui.removeCallbacks(saveR);
        ui.postDelayed(saveR, 1500);
    }

    private void writeAutosave() {
        final String json = doc.toJson().toString();
        final File f = new File(getFilesDir(), "actual.json");
        new Thread(() -> {
            synchronized (PixiActivity.class) {
                File tmp = new File(getFilesDir(), "actual.tmp");
                try (FileOutputStream o = new FileOutputStream(tmp)) {
                    o.write(json.getBytes(StandardCharsets.UTF_8));
                } catch (Exception e) { return; }
                //noinspection ResultOfMethodCallIgnored
                tmp.renameTo(f);
            }
        }, "px-guardar").start();
    }

    private void loadAutosave() {
        File f = new File(getFilesDir(), "actual.json");
        if (!f.isFile()) return;
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] b = new byte[(int) f.length()];
            int n = 0;
            while (n < b.length) { int k = in.read(b, n, b.length - n); if (k < 0) break; n += k; }
            hadAutosave = doc.load(new JSONObject(new String(b, 0, n, StandardCharsets.UTF_8)));
        } catch (Exception ignored) { }
    }

    private void saveState() { prefs.edit().putString("state", st.toJson().toString()).apply(); }

    private void restoreState() {
        try { st.from(new JSONObject(prefs.getString("state", "{}"))); } catch (Exception ignored) { }
    }

    // ================================================================ ayudas de diseño
    private View scrollable(View v) {
        ScrollView sv = new ScrollView(this);
        sv.addView(v);
        return sv;
    }

    private static LinearLayout.LayoutParams lp(int w, int h, int l, int t, int r, int b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.setMargins(l, t, r, b);
        return p;
    }

    private static LinearLayout.LayoutParams weighted(int h) { return new LinearLayout.LayoutParams(0, h, 1); }

    private static LinearLayout.LayoutParams weightedM(int h, int left) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, h, 1);
        p.setMargins(left, 0, 0, 0);
        return p;
    }
}
