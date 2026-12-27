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
    /** Principal: mensaje (dibujo nuevo o cambio de modo) pedido antes de conectarse con la mesa. */
    private JSONObject pendingMsg;
    /** Modo 3D: vistas del modelo de cubitos y lo que solo se muestra en un modo. */
    private VoxelView voxel, miniVox;
    private final ArrayList<View> only3d = new ArrayList<>();
    private final ArrayList<TextView> hideBtns = new ArrayList<>();
    private TextView layersTitle, floorLabel;
    private boolean hideAbove;
    /** Animación (solo pixel art): lo que se muestra solo en 2D, reproducción y pantalla completa. */
    private final ArrayList<View> only2d = new ArrayList<>();
    private final ArrayList<TextView> onionBtns = new ArrayList<>();
    private TimelineStrip timeline;
    private TextView frameLabel, playBtn, speedBtn, loopBtn, durBtn;
    /** Panel de animación minimizado: queda solo la barra de reproducción (más espacio para dibujar). */
    private boolean animMin;
    private final ArrayList<View> animBodies = new ArrayList<>();
    private final ArrayList<TextView> animMinBtns = new ArrayList<>();
    private boolean playing, loop = true;
    private int playFrame;
    private float speed = 1;
    private FrameLayout full;
    private PreviewView fullView;
    private int shownMode = -1;
    private final VoxelView.Source vsrc = new VoxelView.Source() {
        @Override public PDoc doc() { return doc; }
        @Override public int floor() { return st.layer; }
        @Override public boolean hideAbove() { return hideAbove; }
    };

    private FrameLayout root;
    private CanvasView canvas;
    private PreviewView preview, mini;
    private TextView connLabel, mesaLabel, chip, hexLabel, alphaLabel, undoBtn, redoBtn, gridBtn;
    private TextView mirrorBtn, blendBtn, fillBtn;
    private TextView sizeLabel, roundBtn;
    private final TextView[] quickSize = new TextView[4];
    private static final int[] QUICK = {1, 3, 8, 16};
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
        stopPlay();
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
        // modo 3D: cambiar de piso aquí mismo
        LinearLayout fb = new LinearLayout(this);
        fb.setOrientation(LinearLayout.VERTICAL);
        fb.setGravity(Gravity.CENTER_HORIZONTAL);
        TextView up = Ui.sym(this, "▲", "Piso de arriba", () -> setFloor(st.layer + 1));
        TextView down = Ui.sym(this, "▼", "Piso de abajo", () -> setFloor(st.layer - 1));
        TextView copy = Ui.sym(this, "⇡", "Copiar aquí el piso de abajo", () -> {
            if (st.layer == 0) Ui.toast(this, "Es el piso de abajo");
            else request(op("copyBelow", "l", st.layer));
        });
        floorLabel = Ui.label(this, "", 11, Ui.INK);
        floorLabel.setGravity(Gravity.CENTER);
        fb.addView(up, lp(dp(50), dp(44), 0, dp(10), 0, 0));
        fb.addView(floorLabel, lp(dp(50), -2, 0, dp(2), 0, dp(2)));
        fb.addView(down, lp(dp(50), dp(44), 0, 0, 0, dp(3)));
        fb.addView(copy, lp(dp(50), dp(40), 0, dp(3), 0, 0));
        bar.addView(fb);
        only3d.add(fb);
        // pixel art: cambiar de cuadro y papel cebolla aquí mismo
        LinearLayout fa = new LinearLayout(this);
        fa.setOrientation(LinearLayout.VERTICAL);
        fa.setGravity(Gravity.CENTER_HORIZONTAL);
        TextView fprev = Ui.sym(this, "‹", "Cuadro anterior", () -> setFrame(st.frame - 1));
        TextView fnext = Ui.sym(this, "›", "Cuadro siguiente", () -> setFrame(st.frame + 1));
        fprev.setTextSize(24);
        fnext.setTextSize(24);
        frameLabel = Ui.label(this, "", 11, Ui.INK);
        frameLabel.setGravity(Gravity.CENTER);
        TextView on = Ui.sym(this, "◐", "Papel cebolla: ver el cuadro anterior (y el siguiente) tenue", this::cycleOnion);
        onionBtns.add(on);
        fa.addView(fprev, lp(dp(50), dp(42), 0, dp(10), 0, 0));
        fa.addView(frameLabel, lp(dp(50), -2, 0, dp(2), 0, dp(2)));
        fa.addView(fnext, lp(dp(50), dp(42), 0, 0, 0, dp(3)));
        fa.addView(on, lp(dp(50), dp(38), 0, dp(3), 0, 0));
        bar.addView(fa);
        only2d.add(fa);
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
        if (isSolo()) { // la mesa con la animación debajo
            LinearLayout v = new LinearLayout(this);
            v.setOrientation(LinearLayout.VERTICAL);
            v.addView(buildStage(), new LinearLayout.LayoutParams(-1, 0, 1));
            View a = animPanel();
            a.setPadding(dp(6), dp(6), dp(6), dp(6));
            Ui.panel(a, Ui.glass(this));
            v.addView(a, lp(-1, -2, 0, dp(6), 0, 0));
            center = v;
        } else center = buildPreview();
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
        // − tamaño +  (tocar el número abre todos los tamaños)
        LinearLayout srow = new LinearLayout(this);
        TextView minus = Ui.sym(this, "−", "Pincel más chico", () -> setSize(st.size - 1));
        TextView plus = Ui.sym(this, "+", "Pincel más grande", () -> setSize(st.size + 1));
        sizeLabel = Ui.sym(this, "1", "Elegir el tamaño del lápiz y la goma", this::sizeDialog);
        for (TextView t : new TextView[]{minus, sizeLabel, plus}) { t.setTextSize(14); Ui.mark(t, false, true); }
        srow.addView(minus, weighted(dp(32)));
        srow.addView(sizeLabel, weightedM(dp(32), dp(3)));
        srow.addView(plus, weightedM(dp(32), dp(3)));
        in.addView(srow);
        LinearLayout qrow = new LinearLayout(this);
        for (int i = 0; i < QUICK.length; i++) {
            final int s = QUICK[i];
            quickSize[i] = Ui.sym(this, String.valueOf(s), "Pincel de " + s + " px", () -> setSize(s));
            quickSize[i].setTextSize(11);
            qrow.addView(quickSize[i], i == 0 ? weighted(dp(26)) : weightedM(dp(26), dp(3)));
        }
        in.addView(qrow, lp(-1, -2, 0, dp(3), 0, 0));
        roundBtn = Ui.sym(this, "● Redondo", "Pincel redondo (si no, cuadrado)", () -> { st.round = !st.round; stateChanged(); });
        roundBtn.setTextSize(12);
        in.addView(roundBtn, lp(-1, dp(30), 0, dp(4), 0, 0));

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
        preview.frame = this::shownFrame;
        preview.showInfo = true;
        preview.bg = prefs.getInt("bg", 0);
        preview.setOnClickListener(v -> {
            preview.bg = (preview.bg + 1) % PreviewView.BGS.length;
            prefs.edit().putInt("bg", preview.bg).apply();
            preview.invalidate();
        });
        voxel = new VoxelView(this, vsrc);
        voxel.showInfo = true;
        voxel.bg = prefs.getInt("bg3", 0);
        FrameLayout fr = new FrameLayout(this);
        fr.addView(preview, new FrameLayout.LayoutParams(-1, -1));
        fr.addView(voxel, new FrameLayout.LayoutParams(-1, -1));
        box.addView(fr, new LinearLayout.LayoutParams(-1, 0, 1));
        box.addView(viewButtons(voxel, true), lp(-1, dp(34), 0, dp(4), 0, dp(2)));
        box.addView(animPanel(), lp(-1, -2, 0, dp(4), 0, dp(2)));
        return box;
    }

    // ================================================================ animación (como DUAL Motion, en pixel art)
    /** Barra de reproducción oscura con ▶ rojo, la tira de cuadros y los botones de cuadro. */
    private View animPanel() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(4), dp(3), dp(4), dp(3));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xF0263238);
        bg.setCornerRadius(dp(12));
        bar.setBackground(bg);
        Object[][] b = {
                {"⇤", "Primer cuadro", (Runnable) () -> setFrame(0)},
                {"‹", "Cuadro anterior", (Runnable) () -> setFrame(st.frame - 1)},
                {"▶", "Reproducir / pausa", (Runnable) this::togglePlay},
                {"›", "Cuadro siguiente", (Runnable) () -> setFrame(st.frame + 1)},
                {"⇥", "Último cuadro", (Runnable) () -> setFrame(doc.frames() - 1)},
                {"⤢", "Ver a pantalla completa", (Runnable) this::openFull},
                {"×1", "Velocidad", (Runnable) () -> { speed = speed == 1 ? 2 : speed == 2 ? 0.5f : 1; refreshAnim(); }},
                {"↻", "Repetir", (Runnable) () -> { loop = !loop; refreshAnim(); }},
                {"◐", "Papel cebolla en la mesa: no, el anterior, o el anterior y el siguiente", (Runnable) this::cycleOnion}};
        for (int i = 0; i < b.length; i++) {
            TextView t = Ui.sym(this, (String) b[i][0], (String) b[i][1], (Runnable) b[i][2]);
            t.setTextColor(0xFFFFFFFF);
            t.setTextSize(i == 2 ? 16 : 14);
            t.setBackground(null);
            if (i == 2) {
                GradientDrawable red = new GradientDrawable();
                red.setShape(GradientDrawable.OVAL);
                red.setColor(Ui.RED);
                t.setBackground(red);
                playBtn = t;
                bar.addView(t, lp(dp(30), dp(30), dp(2), 0, dp(2), 0));
                continue;
            }
            if (i == 6) speedBtn = t;
            if (i == 7) loopBtn = t;
            if (i == 8) onionBtns.add(t);
            bar.addView(t, weighted(dp(30)));
        }
        TextView mn = Ui.sym(this, "▾", "Minimizar o mostrar la línea de tiempo", this::toggleAnimMin);
        mn.setTextColor(0xFFFFFFFF);
        mn.setTextSize(14);
        mn.setBackground(null);
        bar.addView(mn, weighted(dp(30)));
        animMinBtns.add(mn);
        col.addView(bar, lp(-1, dp(36), 0, 0, 0, 0));
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        timeline = new TimelineStrip(this, new TimelineStrip.Host() {
            @Override public PDoc doc() { return doc; }
            @Override public int current() { return st.frame; }
            @Override public int playing() { return playing ? playFrame : -1; }
            @Override public void select(int f) { if (playing) stopPlay(); setFrame(f); }
            @Override public void menu(int f) { setFrame(f); frameMenu(f); }
            @Override public void add() { request(op("frameAdd", "at", doc.frames())); }
        });
        body.addView(timeline, lp(-1, dp(66), 0, dp(4), 0, 0));
        LinearLayout fr = new LinearLayout(this);
        Object[][] c = {
                {"＋", "Cuadro vacío después de este", (Runnable) () -> request(op("frameAdd", "at", st.frame + 1))},
                {"⧉", "Duplicar este cuadro", (Runnable) () -> request(op("frameAdd", "at", st.frame + 1, "src", st.frame))},
                {"⇠", "Mover el cuadro a la izquierda", (Runnable) () -> request(op("frameMove", "f", st.frame, "to", st.frame - 1))},
                {"⇢", "Mover el cuadro a la derecha", (Runnable) () -> request(op("frameMove", "f", st.frame, "to", st.frame + 1))},
                {"✕", "Borrar este cuadro", (Runnable) this::deleteFrame},
                {"100 ms", "Duración del cuadro", (Runnable) () -> durDialog(st.frame)}};
        for (int i = 0; i < c.length; i++) {
            TextView t = Ui.sym(this, (String) c[i][0], (String) c[i][1], (Runnable) c[i][2]);
            t.setTextSize(i == 5 ? 11 : 14);
            if (i == 5) durBtn = t;
            fr.addView(t, i == 0 ? weighted(dp(30)) : weightedM(dp(30), dp(4)));
            if (i == 5) ((LinearLayout.LayoutParams) t.getLayoutParams()).weight = 1.6f;
        }
        body.addView(fr, lp(-1, -2, 0, dp(4), 0, 0));
        col.addView(body);
        animBodies.add(body);
        animMin = prefs.getBoolean("animMin", false);
        only2d.add(col);
        return col;
    }

    private int shownFrame() { return playing ? playFrame : st.frame; }

    private void toggleAnimMin() {
        animMin = !animMin;
        prefs.edit().putBoolean("animMin", animMin).apply();
        refreshAnim();
        if (canvas != null) canvas.post(canvas::fit); // la mesa (en un teléfono) aprovecha el espacio
    }

    private void refreshAnim() {
        int n = doc.frames();
        if (frameLabel != null) frameLabel.setText("Cuadro\n" + (st.frame + 1) + "/" + n);
        if (durBtn != null) durBtn.setText(doc.dur(st.frame) + " ms");
        if (playBtn != null) playBtn.setText(playing ? "❚❚" : "▶");
        if (speedBtn != null) speedBtn.setText(speed == 1 ? "×1" : speed == 2 ? "×2" : "×½");
        if (loopBtn != null) loopBtn.setAlpha(loop ? 1f : 0.4f);
        for (TextView t : onionBtns) {
            t.setText(st.onion == 0 ? "◐" : st.onion == 1 ? "◐‹" : "◐‹›");
            t.setAlpha(st.onion == 0 ? 0.45f : 1f);
        }
        for (View v : animBodies) v.setVisibility(animMin ? View.GONE : View.VISIBLE);
        for (TextView t : animMinBtns) t.setText(animMin ? "▴" : "▾");
        if (timeline != null) timeline.invalidate();
        if (fullView != null) fullView.invalidate();
    }

    /** Cambiar el cuadro que se pinta (desde la mesa o el principal). */
    private void setFrame(int f) {
        f = Math.max(0, Math.min(doc.frames() - 1, f));
        if (f == st.frame) return;
        st.frame = f;
        if (isEdit()) { refreshAll(); send("pxSel", "f", f); }
        else stateChanged();
    }

    private void cycleOnion() {
        st.onion = (st.onion + 1) % 3;
        if (isEdit()) { refreshAll(); send("pxSel", "on", st.onion); }
        else stateChanged();
        if (doc.frames() < 2) Ui.toast(this, "El papel cebolla se ve cuando hay más de un cuadro");
    }

    private void deleteFrame() {
        if (doc.frames() <= 1) { Ui.toast(this, "La animación necesita al menos un cuadro"); return; }
        request(op("frameDel", "f", st.frame));
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!playing) return;
            int nf = playFrame + 1;
            if (nf >= doc.frames()) {
                if (!loop) { stopPlay(); return; }
                nf = 0;
            }
            playFrame = nf;
            showPlay();
            ui.postDelayed(this, Math.max(10, (long) (doc.dur(playFrame) / speed)));
        }
    };

    private void togglePlay() { if (playing) stopPlay(); else startPlay(); }

    private void startPlay() {
        if (doc.frames() < 2) { Ui.toast(this, "Agrega más cuadros para animar (＋ o ⧉)"); return; }
        playing = true;
        playFrame = st.frame;
        ui.removeCallbacks(tick);
        ui.postDelayed(tick, Math.max(10, (long) (doc.dur(playFrame) / speed)));
        refreshAnim();
        showPlay();
    }

    private void stopPlay() {
        if (!playing) return;
        playing = false;
        ui.removeCallbacks(tick);
        refreshAnim();
        showPlay();
    }

    private void showPlay() {
        if (preview != null) preview.invalidate();
        if (mini != null) mini.invalidate();
        if (fullView != null) fullView.invalidate();
        if (timeline != null) timeline.invalidate();
    }

    /** La animación a pantalla completa (como la vista previa de DUAL Motion); tocar cierra. */
    private void openFull() {
        if (full != null || root == null) return;
        full = new FrameLayout(this);
        full.setBackgroundColor(0xFF15151A);
        fullView = new PreviewView(this, () -> doc, -1);
        fullView.frame = this::shownFrame;
        fullView.bg = preview != null ? preview.bg : prefs.getInt("bg", 0);
        full.addView(fullView, new FrameLayout.LayoutParams(-1, -1));
        TextView hint = Ui.label(this, "Toca para cerrar", 12, 0xAAFFFFFF);
        FrameLayout.LayoutParams hl = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        hl.setMargins(0, 0, 0, dp(6));
        full.addView(hint, hl);
        View.OnClickListener close = v -> closeFull();
        full.setOnClickListener(close);
        fullView.setOnClickListener(close);
        root.addView(full, new FrameLayout.LayoutParams(-1, -1));
        if (!playing && doc.frames() > 1) startPlay();
    }

    private void closeFull() {
        if (full == null) return;
        root.removeView(full);
        full = null;
        fullView = null;
    }

    private void frameMenu(final int f) {
        String[] items = {"Duplicar", "Cuadro vacío después", "Cuadro vacío antes", "Duración…", "Duración de todos los cuadros…",
                "Mover a la izquierda", "Mover a la derecha", "Exportar este cuadro como PNG…", "Borrar"};
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
                .setTitle("Cuadro " + (f + 1) + " de " + doc.frames())
                .setItems(items, (d, w) -> {
                    switch (w) {
                        case 0: request(op("frameAdd", "at", f + 1, "src", f)); break;
                        case 1: request(op("frameAdd", "at", f + 1)); break;
                        case 2: request(op("frameAdd", "at", f)); break;
                        case 3: durDialog(f); break;
                        case 4: durDialog(-1); break;
                        case 5: request(op("frameMove", "f", f, "to", f - 1)); break;
                        case 6: request(op("frameMove", "f", f, "to", f + 1)); break;
                        case 7: exportFrameDialog(); break;
                        case 8: deleteFrame(); break;
                    }
                }).show();
    }

    /** Duración de un cuadro (f) o de todos (f = −1): en ms, con su equivalente en cuadros por segundo. */
    private void durDialog(final int f) {
        final int[] ms = {40, 50, 63, 83, 100, 125, 150, 200, 250, 333, 500, 1000};
        String[] items = new String[ms.length + 1];
        for (int i = 0; i < ms.length; i++)
            items[i] = ms[i] + " ms  ·  " + (Math.round(10000f / ms[i]) / 10f) + " cuadros por segundo";
        items[ms.length] = "Otra…";
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
                .setTitle(f < 0 ? "Duración de todos los cuadros" : "Duración del cuadro " + (f + 1) + " (ahora " + doc.dur(f) + " ms)")
                .setItems(items, (d, w) -> {
                    if (w < ms.length) setDur(f, ms[w]);
                    else {
                        final EditText e = number("ms", f < 0 ? doc.dur(st.frame) : doc.dur(f));
                        FrameLayout fl = new FrameLayout(this);
                        fl.setPadding(dp(20), dp(8), dp(20), 0);
                        fl.addView(e);
                        new AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
                                .setTitle("Milisegundos (10 a 10000)").setView(fl)
                                .setNegativeButton("Cancelar", null)
                                .setPositiveButton("Listo", (d2, w2) -> { int v = parse(e); if (v >= 10 && v <= 10000) setDur(f, v); })
                                .show();
                    }
                }).show();
    }

    private void setDur(int f, int ms) {
        if (f < 0) request(op("frameDur", "all", true, "ms", ms));
        else request(op("frameDur", "f", f, "ms", ms));
    }

    // ================================================================ texto
    /** Elegir el texto, la letra, el tamaño y el contorno; después se ubica tocando la mesa. */
    private void textDialog() {
        final State t = new State();
        t.from(st.toJson());
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(8), dp(16), 0);
        final EditText et = new EditText(this);
        et.setText(t.text);
        et.setHint("Escribe el texto");
        et.setSingleLine(false);
        et.setMaxLines(4);
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        box.addView(et);
        final View pv = new View(this) {
            final Paint p = new Paint();
            final RectF r = new RectF();
            @Override protected void onDraw(Canvas c) {
                r.set(0, 0, getWidth(), getHeight());
                Ui.checker(c, r, dp(6), p);
                Text.Mask m = Text.raster(t.text, t.font, t.tsize, t.tstyle, t.tscale, t.tout != 0);
                float z = Math.max(1, Math.min((getWidth() - dp(8)) / (float) m.w, (getHeight() - dp(8)) / (float) m.h));
                if (z > 1) z = (float) Math.floor(z);
                float ox = (getWidth() - m.w * z) / 2, oy = (getHeight() - m.h * z) / 2;
                for (int y = 0; y < m.h; y++)
                    for (int x = 0; x < m.w; x++) {
                        int col = m.fill[y * m.w + x] ? st.color : m.outline != null && m.outline[y * m.w + x] ? t.tout : 0;
                        if (col == 0) continue;
                        p.setColor(col);
                        c.drawRect(ox + x * z, oy + y * z, ox + (x + 1) * z, oy + (y + 1) * z, p);
                    }
                p.setColor(0xFF555555);
                p.setTextSize(dp(10));
                c.drawText(m.w + " × " + m.h + " px", dp(4), getHeight() - dp(4), p);
            }
        };
        box.addView(pv, lp(-1, dp(90), 0, dp(6), 0, dp(4)));
        et.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(android.text.Editable s) { t.text = s.toString(); pv.invalidate(); }
        });
        // letra
        box.addView(Ui.label(this, "Letra", 13, 0xFF555555));
        final LinearLayout sysRow = new LinearLayout(this);
        final TextView[] fb = new TextView[Text.FONTS.length];
        LinearLayout frow = new LinearLayout(this);
        for (int i = 0; i < fb.length; i++) {
            final int k = i;
            fb[i] = Ui.sym(this, Text.FONTS[i], Text.FONTS[i], null);
            fb[i].setTextSize(12);
            fb[i].setOnClickListener(v -> {
                t.font = k;
                for (int j = 0; j < fb.length; j++) Ui.mark(fb[j], j == k, false);
                sysRow.setVisibility(k == 2 ? View.VISIBLE : View.GONE);
                pv.invalidate();
            });
            Ui.mark(fb[i], i == t.font, false);
            frow.addView(fb[i], i == 0 ? weighted(dp(34)) : weightedM(dp(34), dp(4)));
        }
        box.addView(frow, lp(-1, -2, 0, dp(4), 0, 0));
        // letras del sistema: alto en px y estilo
        sysRow.setGravity(Gravity.CENTER_VERTICAL);
        sysRow.addView(Ui.label(this, "Alto ", 12, Ui.INK));
        final EditText es = number("px", t.tsize);
        es.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(android.text.Editable s) {
                int v = parse(es);
                if (v >= 5 && v <= 128) { t.tsize = v; pv.invalidate(); }
            }
        });
        sysRow.addView(es, new LinearLayout.LayoutParams(dp(56), -2));
        final TextView[] sb = new TextView[Text.STYLES.length];
        for (int i = 0; i < sb.length; i++) {
            final int k = i;
            sb[i] = Ui.sym(this, Text.STYLES[i], "Estilo " + Text.STYLES[i], null);
            sb[i].setTextSize(11);
            sb[i].setOnClickListener(v -> { t.tstyle = k; for (int j = 0; j < sb.length; j++) Ui.mark(sb[j], j == k, false); pv.invalidate(); });
            Ui.mark(sb[i], i == t.tstyle, false);
            sysRow.addView(sb[i], weightedM(dp(30), dp(3)));
        }
        sysRow.setVisibility(t.font == 2 ? View.VISIBLE : View.GONE);
        box.addView(sysRow, lp(-1, -2, 0, dp(4), 0, 0));
        // tamaño
        box.addView(Ui.label(this, "Tamaño de cada píxel", 13, 0xFF555555), lp(-2, -2, 0, dp(8), 0, 0));
        LinearLayout krow = new LinearLayout(this);
        final TextView[] kb = new TextView[4];
        for (int i = 0; i < 4; i++) {
            final int k = i + 1;
            kb[i] = Ui.sym(this, "×" + k, "Cada píxel de la letra ocupa " + k + " × " + k, null);
            kb[i].setTextSize(13);
            kb[i].setOnClickListener(v -> { t.tscale = k; for (int j = 0; j < 4; j++) Ui.mark(kb[j], j + 1 == k, false); pv.invalidate(); });
            Ui.mark(kb[i], k == t.tscale, false);
            krow.addView(kb[i], i == 0 ? weighted(dp(32)) : weightedM(dp(32), dp(4)));
        }
        box.addView(krow, lp(-1, -2, 0, dp(4), 0, 0));
        // contorno
        box.addView(Ui.label(this, "Contorno (1 píxel alrededor)", 13, 0xFF555555), lp(-2, -2, 0, dp(8), 0, 0));
        LinearLayout orow = new LinearLayout(this);
        final String[] on = {"Sin contorno", "Negro", "Blanco", "Otro…"};
        final TextView[] ob = new TextView[on.length];
        final Runnable markO = () -> {
            Ui.mark(ob[0], t.tout == 0, false);
            Ui.mark(ob[1], t.tout == 0xFF000000, false);
            Ui.mark(ob[2], t.tout == 0xFFFFFFFF, false);
            Ui.mark(ob[3], t.tout != 0 && t.tout != 0xFF000000 && t.tout != 0xFFFFFFFF, false);
            pv.invalidate();
        };
        for (int i = 0; i < on.length; i++) {
            final int k = i;
            ob[i] = Ui.sym(this, on[i], on[i], null);
            ob[i].setTextSize(11);
            ob[i].setOnClickListener(v -> {
                if (k == 3) { mixer(t.tout != 0 ? t.tout : 0xFF7E57C2, "Color del contorno", c -> { t.tout = c == 0 ? 0x01000000 : c; markO.run(); }); return; }
                t.tout = k == 0 ? 0 : k == 1 ? 0xFF000000 : 0xFFFFFFFF;
                markO.run();
            });
            orow.addView(ob[i], i == 0 ? weighted(dp(32)) : weightedM(dp(32), dp(4)));
        }
        markO.run();
        box.addView(orow, lp(-1, -2, 0, dp(4), 0, dp(4)));
        box.addView(Ui.label(this, "Las letras usan el color elegido. Después toca la mesa: el texto sigue al dedo y queda donde lo sueltas.",
                11, 0xFF777777), lp(-2, -2, 0, dp(4), 0, dp(6)));
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
                .setTitle("Texto").setView(scrollable(box))
                .setNegativeButton("Cancelar", null)
                .setPositiveButton("Listo", (d, w) -> {
                    if (t.text.trim().isEmpty()) { Ui.toast(this, "Escribe algo"); return; }
                    st.text = t.text; st.font = t.font; st.tsize = t.tsize; st.tstyle = t.tstyle; st.tscale = t.tscale; st.tout = t.tout;
                    st.tool = State.TEXT;
                    stateChanged();
                    Ui.toast(this, "Toca la mesa donde va el texto");
                }).show();
    }

    /** Botones de la vista 3D: ángulos, fondo y ocultar los pisos de arriba. */
    private View viewButtons(final VoxelView v, boolean words) {
        LinearLayout r = new LinearLayout(this);
        Object[][] b = {
                {words ? "◇ Iso" : "◇", "Vista isométrica", (Runnable) () -> v.view(Voxels.ISO_YAW, Voxels.ISO_PITCH)},
                {words ? "Frente" : "▣", "De frente", (Runnable) () -> v.view(0, 0)},
                {words ? "Lado" : "◨", "De lado", (Runnable) () -> v.view((float) (Math.PI / 2), 0)},
                {words ? "Arriba" : "⬒", "Desde arriba", (Runnable) () -> v.view(0, 1.5708f)},
                {words ? "Fondo" : "◐", "Cambiar el fondo", (Runnable) () -> {
                    v.bg = (v.bg + 1) % VoxelView.BGS.length;
                    prefs.edit().putInt("bg3", v.bg).apply();
                    v.invalidate();
                }}};
        for (int i = 0; i < b.length; i++) {
            TextView t = Ui.sym(this, (String) b[i][0], (String) b[i][1], (Runnable) b[i][2]);
            t.setTextSize(words ? 12 : 14);
            r.addView(t, i == 0 ? weighted(-1) : weightedM(-1, dp(4)));
        }
        TextView h = Ui.sym(this, words ? "Ocultar arriba" : "⇞", "Ocultar los pisos de más arriba que el actual", () -> {
            hideAbove = !hideAbove;
            refreshAll();
        });
        h.setTextSize(words ? 12 : 14);
        r.addView(h, lp(0, -1, dp(4), 0, 0, 0));
        ((LinearLayout.LayoutParams) h.getLayoutParams()).weight = words ? 1.8f : 1;
        hideBtns.add(h);
        only3d.add(r);
        return r;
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
            mini.frame = this::shownFrame;
            mini.bg = prefs.getInt("bg", 0);
            mini.setOnClickListener(v -> { mini.bg = (mini.bg + 1) % PreviewView.BGS.length; prefs.edit().putInt("bg", mini.bg).apply(); mini.invalidate(); });
            miniVox = new VoxelView(this, vsrc);
            miniVox.bg = prefs.getInt("bg3", 0);
            FrameLayout fr = new FrameLayout(this);
            fr.addView(mini, new FrameLayout.LayoutParams(-1, -1));
            fr.addView(miniVox, new FrameLayout.LayoutParams(-1, -1));
            col.addView(fr, new LinearLayout.LayoutParams(-1, dp(120)));
            col.addView(viewButtons(miniVox, false), lp(-1, dp(30), 0, dp(3), 0, dp(4)));
        }
        TextView t = Ui.label(this, "Capas", 14, Ui.INK);
        layersTitle = t;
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
        refreshMode();
        refreshTools();
        refreshColors();
        refreshLayers();
        refreshStage();
        if (preview != null) preview.invalidate();
        if (mini != null) mini.invalidate();
        if (voxel != null) voxel.invalidate();
        if (miniVox != null) miniVox.invalidate();
        if (canvas != null) canvas.invalidate();
        refreshConn();
    }

    /** Lo que cambia entre pixel art y 3D. */
    private void refreshMode() {
        boolean m3 = doc.mode == 1;
        int on = m3 ? View.VISIBLE : View.GONE, off = m3 ? View.GONE : View.VISIBLE;
        if (preview != null) preview.setVisibility(off);
        if (mini != null) mini.setVisibility(off);
        if (voxel != null) voxel.setVisibility(on);
        if (miniVox != null) miniVox.setVisibility(on);
        for (View v : only3d) v.setVisibility(on);
        for (View v : only2d) v.setVisibility(off);
        refreshAnim();
        for (TextView h : hideBtns) Ui.mark(h, hideAbove, false);
        if (floorLabel != null) floorLabel.setText("Piso\n" + (st.layer + 1) + "/" + doc.layers.size());
        if (layersTitle != null) layersTitle.setText(m3 ? "Pisos (arriba primero)" : "Capas");
        if (shownMode != doc.mode) {
            shownMode = doc.mode;
            shownSver = -1;
            if (canvas != null) canvas.post(canvas::fit);
        }
    }

    /** Modo 3D: cambiar el piso que se pinta (desde la mesa o el principal). */
    private void setFloor(int l) {
        l = Math.max(0, Math.min(doc.layers.size() - 1, l));
        if (l == st.layer) return;
        st.layer = l;
        if (isEdit()) { refreshAll(); send("pxSel", "l", l); }
        else stateChanged();
    }

    private void refreshTools() {
        if (toolBtns == null) return;
        for (Ui.ToolButton b : toolBtns) b.setOn(b.tool == st.tool);
        sizeLabel.setText(String.valueOf(st.size));
        for (int i = 0; i < QUICK.length; i++) Ui.mark(quickSize[i], st.size == QUICK[i], true);
        Ui.mark(roundBtn, st.round, true);
        roundBtn.setText(st.round ? "● Redondo" : "■ Cuadrado");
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
        th.frame = () -> st.frame;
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
            s += " · " + (doc.mode == 1 ? "piso " + (st.layer + 1) + " de " + doc.layers.size() : L != null ? L.name : "—");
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
        st.frame = Math.max(0, Math.min(st.frame, doc.frames() - 1));
        if (playFrame >= doc.frames()) playFrame = 0;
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
        int old = st.layer, oldF = st.frame, l = o.optInt("l", st.layer), f = o.optInt("f", -1);
        switch (o.optString("op")) {
            case "layerAdd": st.layer = o.optInt("at", st.layer); break;
            case "layerDup": st.layer = l + 1; break;
            case "layerDel":
            case "layerMerge": st.layer = Math.max(0, l - 1); break;
            case "layerMove": st.layer = o.optInt("to", st.layer); break;
            case "new": st.layer = 0; st.frame = 0; break;
            case "load": st.layer = doc.mode == 1 ? 0 : doc.layers.size() - 1; st.frame = 0; break;
            case "frameAdd": st.frame = o.optInt("at", st.frame); break;
            case "frameDel": if (f < st.frame || st.frame >= doc.frames()) st.frame--; break;
            case "frameMove": if (f == st.frame) st.frame = Math.max(0, Math.min(doc.frames() - 1, o.optInt("to", f))); break;
        }
        clampState();
        if (old != st.layer || oldF != st.frame) stateChanged();
    }

    private void stateChanged() {
        refreshAll();
        if (isView()) {
            JSONObject m = st.toJson();
            try { m.put("t", "pxState"); } catch (JSONException ignored) { }
            sendRaw(m);
        }
    }

    private void setSize(int s) {
        s = Math.max(1, Math.min(State.MAX_SIZE, s));
        if (s == st.size) return;
        st.size = s;
        stateChanged();
    }

    private void sizeDialog() {
        final int[] all = {1, 2, 3, 4, 5, 6, 8, 10, 12, 16, 20, 24, 32};
        String[] items = new String[all.length];
        for (int i = 0; i < all.length; i++) items[i] = all[i] + " px" + (all[i] == st.size ? "  ✓" : "");
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
                .setTitle("Tamaño del lápiz y la goma")
                .setItems(items, (d, w) -> setSize(all[w])).show();
    }

    private void setTool(int t) {
        if (t == State.TEXT) { textDialog(); return; } // el texto se elige antes de ubicarlo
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
                if (pendingMsg != null) { sendRaw(pendingMsg); pendingMsg = null; }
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
            case "pxFull": {
                int old = doc.mode;
                if (doc.load(m.optJSONObject("doc"))) {
                    if (old != doc.mode) st.layer = 0;
                    clampState();
                    stateChanged();
                }
                break;
            }
            case "pxSel": // la mesa cambió de piso, de cuadro o el papel cebolla
                if (isView()) {
                    if (m.has("l")) st.layer = m.optInt("l", st.layer);
                    if (m.has("f")) st.frame = m.optInt("f", st.frame);
                    if (m.has("on")) st.onion = Math.max(0, Math.min(2, m.optInt("on", st.onion)));
                    clampState();
                    stateChanged();
                }
                break;
            case "pxLayer": // la mesa cambió de piso (versión anterior)
                if (isView()) { st.layer = m.optInt("l", st.layer); clampState(); stateChanged(); }
                break;
            case "pxMode": // el principal cambia entre pixel art y 3D (la mesa guarda cada uno aparte)
                if (isEdit()) switchMode(m.optInt("m"), m.optJSONObject("op"));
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

    private static final int[] CUBES = {8, 16, 24, 32, 48, 64};
    private static final String[] CUBE_NOTES = {"chiquito", "un bloque", "", "detallado", "", "grande"};

    /** Al iniciar y en ☰ › Dibujo nuevo: seguir con lo que había, o elegir tamaño de pixel art o de 3D. */
    private void newDialog(boolean atStart) {
        if (isFinishing()) return;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(8), dp(16), 0);
        final AlertDialog[] dlg = new AlertDialog[1];
        boolean known = !isView() || connected;
        if (atStart && (isView() || hadAutosave)) {
            LinearLayout cr = new LinearLayout(this);
            TextView c2 = Ui.sym(this, "Seguir con el pixel art", "Abrir el dibujo guardado", () -> { dlg[0].dismiss(); goMode(0, null); });
            TextView c3 = Ui.sym(this, "Seguir con el 3D", "Abrir el modelo de cubitos guardado", () -> { dlg[0].dismiss(); goMode(1, null); });
            c2.setTextSize(13);
            c3.setTextSize(13);
            Ui.mark(c2, known && doc.mode == 0, false);
            Ui.mark(c3, known && doc.mode == 1, false);
            cr.addView(c2, weighted(dp(42)));
            cr.addView(c3, weightedM(dp(42), dp(6)));
            box.addView(cr, lp(-1, -2, 0, 0, 0, dp(10)));
        }
        // pestañas: pixel art (lo principal) | 3D (modo aparte)
        LinearLayout tabs = new LinearLayout(this);
        final TextView t2 = Ui.sym(this, "Pixel art", "Dibujo plano de píxeles", null);
        final TextView t3 = Ui.sym(this, "3D (cubitos)", "Modelo de cubitos, piso por piso", null);
        t2.setTextSize(14);
        t3.setTextSize(14);
        tabs.addView(t2, weighted(dp(38)));
        tabs.addView(t3, weightedM(dp(38), dp(6)));
        box.addView(tabs);
        final LinearLayout p2 = new LinearLayout(this), p3 = new LinearLayout(this);
        p2.setOrientation(LinearLayout.VERTICAL);
        p3.setOrientation(LinearLayout.VERTICAL);
        box.addView(p2);
        box.addView(p3);
        final Runnable[] show = new Runnable[1];
        final int[] tab = {known ? doc.mode : prefs.getInt("tab", 0)};
        show[0] = () -> {
            Ui.mark(t2, tab[0] == 0, false);
            Ui.mark(t3, tab[0] == 1, false);
            p2.setVisibility(tab[0] == 0 ? View.VISIBLE : View.GONE);
            p3.setVisibility(tab[0] == 1 ? View.VISIBLE : View.GONE);
        };
        t2.setOnClickListener(v -> { tab[0] = 0; prefs.edit().putInt("tab", 0).apply(); show[0].run(); });
        t3.setOnClickListener(v -> { tab[0] = 1; prefs.edit().putInt("tab", 1).apply(); show[0].run(); });

        // ---- pixel art
        p2.addView(Ui.label(this, "Resoluciones típicas", 13, 0xFF555555), lp(-2, -2, 0, dp(10), 0, 0));
        LinearLayout row = null;
        for (int i = 0; i < SIZES.length; i++) {
            if (i % 4 == 0) { row = new LinearLayout(this); p2.addView(row, lp(-1, -2, 0, dp(6), 0, 0)); }
            final int w = SIZES[i][0], h = SIZES[i][1];
            TextView b = Ui.sym(this, w + "×" + h + (SIZE_NOTES[i].isEmpty() ? "" : "\n" + SIZE_NOTES[i]), w + " × " + h + " píxeles",
                    () -> { dlg[0].dismiss(); createNew(w, h, 1, 0, 0); });
            b.setTextSize(13);
            b.setPadding(0, dp(4), 0, dp(4));
            row.addView(b, i % 4 == 0 ? weighted(dp(52)) : weightedM(dp(52), dp(6)));
        }
        p2.addView(Ui.label(this, "Personalizada (1 a " + PDoc.MAX + " px)", 13, 0xFF555555), lp(-2, -2, 0, dp(12), 0, 0));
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
            createNew(w, h, 1, 0, 0);
        });
        mk.setTextSize(14);
        cr.addView(mk, lp(0, dp(40), dp(10), 0, 0, 0));
        ((LinearLayout.LayoutParams) mk.getLayoutParams()).weight = 1;
        p2.addView(cr, lp(-1, -2, 0, dp(4), 0, dp(8)));

        // ---- 3D
        p3.addView(Ui.label(this, "Modelo de cubitos que se pinta piso por piso en la mesa (como en Taller de Mods)", 12, 0xFF777777),
                lp(-2, -2, 0, dp(10), 0, 0));
        p3.addView(Ui.label(this, "Empezar con", 13, 0xFF555555), lp(-2, -2, 0, dp(8), 0, 0));
        final int[] tpl = {0};
        final TextView[] tb = new TextView[Voxels.TEMPLATES.length];
        LinearLayout tr = new LinearLayout(this);
        for (int i = 0; i < tb.length; i++) {
            final int k = i;
            tb[i] = Ui.sym(this, Voxels.TEMPLATES[i], "Plantilla: " + Voxels.TEMPLATES[i], null);
            tb[i].setTextSize(12);
            tb[i].setOnClickListener(v -> { tpl[0] = k; for (int j = 0; j < tb.length; j++) Ui.mark(tb[j], j == k, false); });
            Ui.mark(tb[i], i == 0, false);
            tr.addView(tb[i], i == 0 ? weighted(dp(34)) : weightedM(dp(34), dp(4)));
        }
        p3.addView(tr, lp(-1, -2, 0, dp(4), 0, 0));
        p3.addView(Ui.label(this, "Tamaños (ancho × fondo × alto)", 13, 0xFF555555), lp(-2, -2, 0, dp(10), 0, 0));
        LinearLayout r3 = new LinearLayout(this);
        for (int i = 0; i < CUBES.length; i++) {
            final int n = CUBES[i];
            TextView b = Ui.sym(this, n + "³" + (CUBE_NOTES[i].isEmpty() ? "" : "\n" + CUBE_NOTES[i]), n + " × " + n + " × " + n + " cubitos",
                    () -> { dlg[0].dismiss(); createNew(n, n, n, 1, tpl[0]); });
            b.setTextSize(13);
            b.setPadding(0, dp(4), 0, dp(4));
            r3.addView(b, i == 0 ? weighted(dp(52)) : weightedM(dp(52), dp(5)));
        }
        p3.addView(r3, lp(-1, -2, 0, dp(6), 0, 0));
        p3.addView(Ui.label(this, "Personalizado (1 a " + PDoc.MAX3 + " por lado)", 13, 0xFF555555), lp(-2, -2, 0, dp(12), 0, 0));
        LinearLayout c3r = new LinearLayout(this);
        c3r.setGravity(Gravity.CENTER_VERTICAL);
        final EditText vw = number("Ancho", prefs.getInt("vw", 16)), vd = number("Fondo", prefs.getInt("vd", 16)),
                vh = number("Alto", prefs.getInt("vh", 24));
        c3r.addView(vw, new LinearLayout.LayoutParams(dp(62), -2));
        c3r.addView(Ui.label(this, "×", 16, Ui.INK));
        c3r.addView(vd, new LinearLayout.LayoutParams(dp(62), -2));
        c3r.addView(Ui.label(this, "×", 16, Ui.INK));
        c3r.addView(vh, new LinearLayout.LayoutParams(dp(62), -2));
        TextView mk3 = Ui.sym(this, "Crear", "Crear con este tamaño", () -> {
            int w = parse(vw), d = parse(vd), h = parse(vh), M = PDoc.MAX3;
            if (w < 1 || d < 1 || h < 1 || w > M || d > M || h > M) { Ui.toast(this, "Usa entre 1 y " + M + " por lado"); return; }
            prefs.edit().putInt("vw", w).putInt("vd", d).putInt("vh", h).apply();
            dlg[0].dismiss();
            createNew(w, d, h, 1, tpl[0]);
        });
        mk3.setTextSize(14);
        c3r.addView(mk3, lp(0, dp(40), dp(8), 0, 0, 0));
        ((LinearLayout.LayoutParams) mk3.getLayoutParams()).weight = 1;
        p3.addView(c3r, lp(-1, -2, 0, dp(4), 0, dp(8)));
        show[0].run();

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

    /** Dibujo nuevo: w × h (en 3D, h = fondo y d = alto) en el modo m; en 3D puede partir de una plantilla. */
    private void createNew(int w, int h, int d, int m, int tpl) {
        JSONObject o = null;
        if (m == 1 && tpl > 0) {
            try { o = op("load", "doc", Voxels.template(tpl, w, h, d)); } catch (Exception ignored) { }
        }
        if (o == null) o = op("new", "w", w, "h", h, "d", d, "m", m);
        if (isView() && !connected)
            Ui.toast(this, "El dibujo de " + w + "×" + h + (m == 1 ? "×" + d : "") + " se crea al conectar con la mesa");
        goMode(m, o);
    }

    /** Pasar a pixel art (0) o 3D (1) y, si viene, aplicar la orden o (dibujo nuevo o plantilla). */
    private void goMode(int m, JSONObject o) {
        if (!isView()) { switchMode(m, o); return; }
        JSONObject msg = new JSONObject();
        try { msg.put("t", "pxMode").put("m", m); if (o != null) msg.put("op", o); } catch (JSONException ignored) { }
        if (!connected) { pendingMsg = msg; return; }
        if (m == doc.mode) { if (o != null) request(o); return; }
        sendRaw(msg);
    }

    /**
     * Mesa y solo (dueños del documento): cada modo se guarda en su propio archivo, así el pixel art no se pierde
     * al trabajar en 3D. Al cambiar, el principal recibe el documento entero (las dos pilas de deshacer quedan vacías
     * e iguales) y después la orden o, como cualquier otra.
     */
    private void switchMode(int m, JSONObject o) {
        m = m == 1 ? 1 : 0;
        if (m != doc.mode) {
            ui.removeCallbacks(saveR);
            writeAutosave();
            if (!loadFile(m)) doc.load(blank(m));
            prefs.edit().putInt("mode", m).apply();
            st.layer = 0;
            if (isEdit()) {
                JSONObject f = new JSONObject();
                try { f.put("t", "pxFull"); f.put("doc", doc.toJson()); } catch (JSONException ignored) { }
                sendRaw(f);
            }
        }
        if (o != null) submit(o);
        else refreshAll();
        if (canvas != null) ui.post(canvas::fit);
    }

    /** Documento vacío de cada modo: 32 × 32 en pixel art, 16 × 16 × 16 en 3D. */
    private static JSONObject blank(int m) {
        PDoc t = new PDoc();
        t.apply(op("new", "w", m == 1 ? 16 : 32, "h", m == 1 ? 16 : 32, "d", 16, "m", m));
        return t.toJson();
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
        final boolean m3 = doc.mode == 1;
        ArrayList<String> items = new ArrayList<>();
        final ArrayList<Runnable> acts = new ArrayList<>();
        items.add("Renombrar…"); acts.add(() -> rename(i));
        items.add("Opacidad…"); acts.add(() -> opacity(i));
        items.add("Duplicar"); acts.add(() -> request(op("layerDup", "l", i)));
        if (m3) {
            items.add("Copiar aquí el piso de abajo");
            acts.add(() -> { if (i == 0) Ui.toast(this, "Es el piso de abajo"); else request(op("copyBelow", "l", i, "f", st.frame)); });
        }
        items.add(m3 ? "Combinar con el piso de abajo" : "Combinar con la de abajo");
        acts.add(() -> { if (i == 0) Ui.toast(this, m3 ? "Es el piso de abajo" : "Es la capa de más abajo"); else request(op("layerMerge", "l", i)); });
        items.add("Limpiar (dejarl" + (m3 ? "o" : "a") + " vací" + (m3 ? "o" : "a") + ")"); acts.add(() -> request(op("clear", "l", i, "f", st.frame)));
        items.add("Voltear horizontal"); acts.add(() -> request(op("flip", "l", i, "f", st.frame, "v", 0)));
        items.add(m3 ? "Voltear de adelante hacia atrás" : "Voltear vertical"); acts.add(() -> request(op("flip", "l", i, "f", st.frame, "v", 1)));
        items.add(L.vis ? "Ocultar" : "Mostrar"); acts.add(() -> request(op("layerSet", "l", i, "vis", !L.vis)));
        items.add("Eliminar"); acts.add(this::deleteLayer);
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
                .setTitle(L.name)
                .setItems(items.toArray(new String[0]), (d, w) -> acts.get(w).run())
                .show();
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
    private static final int REQ_SAVE = 41, REQ_OPEN = 42, REQ_VOX = 43;

    private void menu() {
        final boolean m3 = doc.mode == 1;
        ArrayList<String> items = new ArrayList<>();
        final ArrayList<Runnable> acts = new ArrayList<>();
        items.add(m3 ? "Modelo 3D nuevo…" : "Dibujo nuevo…"); acts.add(() -> newDialog(false));
        items.add(m3 ? "Volver al pixel art" : "Modo 3D (cubitos)"); acts.add(() -> goMode(m3 ? 0 : 1, null));
        items.add("Exportar PNG…"); acts.add(this::exportDialog);
        if (!m3) { items.add("Quitar ampliación (achicar)…"); acts.add(this::shrinkDialog); }
        if (m3) { items.add("Exportar .vox (MagicaVoxel)…"); acts.add(this::exportVox); }
        items.add("Guardar proyecto (.pixi)…");
        acts.add(() -> {
            Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE, (m3 ? "modelo-" : "dibujo-") + stamp() + ".pixi");
            try { startActivityForResult(i, REQ_SAVE); } catch (Exception e) { Ui.toast(this, "No hay selector de archivos"); }
        });
        items.add("Abrir proyecto o imagen…");
        acts.add(() -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
            try { startActivityForResult(i, REQ_OPEN); } catch (Exception e) { Ui.toast(this, "No hay selector de archivos"); }
        });
        items.add("Conexión"); acts.add(this::connectionDialog);
        items.add("Cambiar el papel de este teléfono");
        acts.add(() -> {
            prefs.edit().remove("role").apply();
            LinkService.detach(this);
            LinkService.stop(this);
            recreate();
        });
        items.add("Buscar actualización"); acts.add(() -> Updater.check(this));
        items.add("Permisos para la mesa"); acts.add(this::permsDialog);
        items.add("Cerrar Pixi Duo"); acts.add(this::askQuit);
        items.add("Acerca de Pixi Duo"); acts.add(this::about);
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
                .setItems(items.toArray(new String[0]), (d, w) -> acts.get(w).run()).show();
    }

    /**
     * Achicar el dibujo: si es pixel art agrandado (cada píxel es un bloque de k × k) lo detecta y vuelve al tamaño
     * original sin perder nada; también ÷2, ÷3, ÷4, ÷8 a mano (toma el píxel del centro de cada bloque).
     */
    private void shrinkDialog() {
        final int k = doc.detectScale();
        final ArrayList<Integer> ks = new ArrayList<>();
        ArrayList<String> items = new ArrayList<>();
        if (k > 1) {
            ks.add(k);
            items.add("Volver al tamaño original: ÷" + k + " → " + (doc.w / k) + " × " + (doc.h / k) + " px (sin pérdida)");
        }
        for (int m : new int[]{2, 3, 4, 8}) {
            if (m == k || doc.w / m < 1 || doc.h / m < 1) continue;
            boolean exact = k > 1 && k % m == 0;
            ks.add(m);
            items.add("÷" + m + " → " + Math.max(1, doc.w / m) + " × " + Math.max(1, doc.h / m) + " px" + (exact ? " (sin pérdida)" : " (puede perder detalle)"));
        }
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
                .setTitle(k > 1 ? "Este dibujo está ampliado ×" + k : "Achicar (ahora " + doc.w + " × " + doc.h + " px)")
                .setItems(items.toArray(new String[0]), (d, w) -> {
                    request(op("shrink", "k", ks.get(w)));
                    if (canvas != null) ui.post(canvas::fit);
                })
                .setNegativeButton("Cancelar", null).show();
    }

    private void exportVox() {
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE, "modelo-" + stamp() + ".vox");
        try { startActivityForResult(i, REQ_VOX); } catch (Exception e) { Ui.toast(this, "No hay selector de archivos"); }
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
        } else if (req == REQ_VOX) {
            try (java.io.OutputStream o = getContentResolver().openOutputStream(u, "wt")) {
                if (o == null) throw new Exception("no se pudo abrir el archivo");
                Voxels.writeVox(o, doc);
                Ui.toast(this, "Modelo .vox guardado (se abre en MagicaVoxel y otros editores 3D)");
            } catch (Exception e) { Ui.toast(this, "No se pudo guardar: " + e.getMessage()); }
        } else if (req == REQ_OPEN) {
            try {
                JSONObject d = Export.readAny(this, u);
                int shrunk = d.optInt("shrunk", 1);
                PDoc t = PDoc.parse(d);
                final int k = t != null ? t.detectScale() : 1;
                final int tw = t != null ? t.w : 0, th = t != null ? t.h : 0;
                request(op("load", "doc", d));
                if (canvas != null) ui.post(canvas::fit);
                if (shrunk > 1 && k <= 1)
                    Ui.toast(this, "La imagen era muy grande: se abrió achicada ÷" + shrunk + " (" + tw + " × " + th + " px)");
                if (k > 1) {
                    new AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
                            .setTitle("Imagen ampliada ×" + (k * shrunk))
                            .setMessage("Parece pixel art agrandado (cada píxel ocupa " + (k * shrunk) + " × " + (k * shrunk)
                                    + "). ¿Volver a su tamaño original de " + (tw / k) + " × " + (th / k) + " px? No se pierde nada"
                                    + " y se puede deshacer.")
                            .setNegativeButton("Dejarla así", null)
                            .setPositiveButton("Volver al tamaño original", (dd, ww) -> request(op("shrink", "k", k)))
                            .show();
                }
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
        if (doc.mode == 1) { export3dDialog(); return; }
        if (doc.frames() > 1) { animExportDialog(); return; }
        exportFrameDialog();
    }

    /** Pixel art con varios cuadros: este cuadro, GIF animado u hoja de sprites. */
    private void animExportDialog() {
        String[] items = {"Este cuadro como PNG…", "GIF animado…", "Hoja de sprites (PNG, todos los cuadros)…"};
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
                .setTitle("Exportar (" + doc.frames() + " cuadros, " + (Math.round(doc.total() / 100f) / 10f) + " s)")
                .setItems(items, (d, w) -> {
                    if (w == 0) exportFrameDialog();
                    else if (w == 1) gifDialog();
                    else sheetDialog();
                }).show();
    }

    private void gifDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        box.addView(Ui.label(this, "Tamaño (cada píxel se agranda sin suavizar)", 13, 0xFF555555));
        final int[] scales = {1, 2, 4, 8, 16};
        final int[] sc = {Math.min(prefs.getInt("gscale", 4), 16)};
        final TextView[] sb = new TextView[scales.length];
        LinearLayout row = new LinearLayout(this);
        final TextView dims = Ui.label(this, "", 12, 0xFF555555);
        final Runnable mark = () -> {
            for (int i = 0; i < scales.length; i++) Ui.mark(sb[i], scales[i] == sc[0], false);
            dims.setText((doc.w * sc[0]) + " × " + (doc.h * sc[0]) + " px · " + doc.frames() + " cuadros · repite siempre");
        };
        for (int i = 0; i < scales.length; i++) {
            final int s = scales[i];
            boolean ok = doc.w * s <= 2048 && doc.h * s <= 2048;
            sb[i] = Ui.sym(this, "×" + s, (doc.w * s) + " × " + (doc.h * s) + " px", null);
            sb[i].setTextSize(13);
            sb[i].setEnabled(ok);
            sb[i].setAlpha(ok ? 1f : 0.3f);
            sb[i].setOnClickListener(v -> { sc[0] = s; mark.run(); });
            row.addView(sb[i], i == 0 ? weighted(dp(36)) : weightedM(dp(36), dp(4)));
        }
        if (doc.w * sc[0] > 2048 || doc.h * sc[0] > 2048) sc[0] = 1;
        box.addView(row, lp(-1, -2, 0, dp(4), 0, 0));
        box.addView(dims, lp(-2, -2, 0, dp(4), 0, 0));
        box.addView(Ui.label(this, "Fondo (el GIF no tiene transparencia a medias)", 13, 0xFF555555), lp(-2, -2, 0, dp(10), 0, 0));
        final String[] bn = {"Transparente", "Blanco", "Negro"};
        final int[] bgs = {0, 0xFFFFFFFF, 0xFF000000};
        final int[] bg = {prefs.getInt("gbg", 0)};
        final TextView[] bb = new TextView[3];
        LinearLayout brow = new LinearLayout(this);
        for (int i = 0; i < 3; i++) {
            final int k = i;
            bb[i] = Ui.sym(this, bn[i], bn[i], null);
            bb[i].setTextSize(12);
            bb[i].setOnClickListener(v -> { bg[0] = k; for (int j = 0; j < 3; j++) Ui.mark(bb[j], j == k, false); });
            Ui.mark(bb[i], i == bg[0], false);
            brow.addView(bb[i], i == 0 ? weighted(dp(34)) : weightedM(dp(34), dp(4)));
        }
        box.addView(brow, lp(-1, -2, 0, dp(4), 0, dp(6)));
        mark.run();
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
                .setTitle("GIF animado").setView(scrollable(box))
                .setNegativeButton("Cancelar", null)
                .setPositiveButton("Exportar", (d, w) -> {
                    prefs.edit().putInt("gscale", sc[0]).putInt("gbg", bg[0]).apply();
                    final PDoc copy = new PDoc();
                    copy.load(doc.toJson());
                    final int scale = sc[0], color = bgs[bg[0]];
                    final String name = "pixi-anim-" + stamp();
                    Ui.toast(this, "Armando el GIF…");
                    new Thread(() -> {
                        try {
                            byte[] data = Export.gif(copy, scale, color);
                            Uri u = Export.save(this, data, name, "gif", "image/gif");
                            ui.post(() -> savedDialog(u, name + ".gif", "image/gif", "GIF listo"));
                        } catch (Throwable e) {
                            ui.post(() -> Ui.toast(this, "No se pudo exportar: " + e.getMessage()));
                        }
                    }, "px-gif").start();
                }).show();
    }

    private void sheetDialog() {
        final int n = doc.frames(), grid = (int) Math.ceil(Math.sqrt(n));
        final int[][] opts = {{0, 1}, {0, 4}, {grid, 1}, {grid, 4}};
        String[] items = new String[opts.length];
        for (int i = 0; i < opts.length; i++) {
            int cols = opts[i][0] == 0 ? n : opts[i][0], rows = (n + cols - 1) / cols, s = opts[i][1];
            items[i] = (opts[i][0] == 0 ? "Una fila" : "Cuadrícula " + cols + " × " + rows) + " ×" + s + "  ·  "
                    + (doc.w * cols * s) + " × " + (doc.h * rows * s) + " px";
        }
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
                .setTitle("Hoja de sprites")
                .setItems(items, (d, w) -> {
                    final int cols = opts[w][0], s = opts[w][1];
                    int cw = cols == 0 ? n : cols, rows = (n + cw - 1) / cw;
                    if ((long) doc.w * cw * s * doc.h * rows * s > 40_000_000L) { Ui.toast(this, "Queda muy grande: elige ×1"); return; }
                    exportPng("pixi-sprites-" + stamp(), () -> Export.sheet(doc, s, cols));
                }).show();
    }

    private void exportFrameDialog() {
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
                    final int sc = chosen[0], ly = only.isChecked() ? st.layer : -1;
                    exportPng(name.getText().toString().trim(), () -> Export.image(doc, sc, ly, st.frame));
                }).show();
    }

    /** Modo 3D: imagen como se ve (ángulo de la vista 3D), pisos en una tira, o modelo .vox. */
    private void export3dDialog() {
        VoxelView v = voxel != null ? voxel : miniVox;
        final float yaw = v != null ? v.yaw : Voxels.ISO_YAW, pitch = v != null ? v.pitch : Voxels.ISO_PITCH;
        String[] items = {"Imagen 3D como se ve · 512 px", "Imagen 3D como se ve · 1024 px", "Imagen 3D como se ve · 2048 px",
                "Pisos en una tira (pixel art ×1)", "Pisos en una tira ×4", "Pisos en una tira ×8", "Modelo .vox (MagicaVoxel)…"};
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
                .setTitle("Exportar el modelo 3D")
                .setItems(items, (d, w) -> {
                    if (w <= 2) {
                        final int size = w == 0 ? 512 : w == 1 ? 1024 : 2048;
                        exportPng("pixi3d-" + stamp(), () -> Voxels.render(doc, size, yaw, pitch));
                    } else if (w <= 5) {
                        final int sc = w == 3 ? 1 : w == 4 ? 4 : 8;
                        exportPng("pixi3d-pisos-" + stamp(), () -> Voxels.strip(doc, sc));
                    } else exportVox();
                }).show();
    }

    private void exportPng(String name, java.util.function.Supplier<android.graphics.Bitmap> make) {
        if (name.isEmpty()) name = "pixi-" + stamp();
        name = name.replaceAll("[\\\\/:*?\"<>|]", "_");
        try {
            android.graphics.Bitmap b = make.get();
            final Uri u = Export.savePng(this, b, name);
            b.recycle();
            savedDialog(u, name + ".png", "image/png", "PNG listo");
        } catch (Exception e) {
            Ui.toast(this, "No se pudo exportar: " + e.getMessage());
        }
    }

    private void savedDialog(final Uri u, String file, final String mime, String title) {
        if (isFinishing()) return;
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
                .setTitle(title)
                .setMessage("Quedó en Imágenes › " + Export.FOLDER + " como " + file)
                .setNegativeButton("Cerrar", null)
                .setPositiveButton("Compartir", (d, w) -> {
                    Intent s = new Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, u)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    try { startActivity(Intent.createChooser(s, "Compartir")); } catch (Exception ignored) { }
                }).show();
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
        final File f = fileFor(doc.mode);
        prefs.edit().putInt("mode", doc.mode).apply();
        new Thread(() -> {
            synchronized (PixiActivity.class) {
                File tmp = new File(getFilesDir(), f.getName() + ".tmp");
                try (FileOutputStream o = new FileOutputStream(tmp)) {
                    o.write(json.getBytes(StandardCharsets.UTF_8));
                } catch (Exception e) { return; }
                //noinspection ResultOfMethodCallIgnored
                tmp.renameTo(f);
            }
        }, "px-guardar").start();
    }

    /** Pixel art en files/actual.json; 3D en files/actual3d.json. */
    private File fileFor(int m) { return new File(getFilesDir(), m == 1 ? "actual3d.json" : "actual.json"); }

    private void loadAutosave() {
        int m = prefs.getInt("mode", 0);
        hadAutosave = loadFile(m);
        if (!hadAutosave && m == 1) doc.load(blank(1));
    }

    private boolean loadFile(int m) {
        File f = fileFor(m);
        if (!f.isFile()) return false;
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] b = new byte[(int) f.length()];
            int n = 0;
            while (n < b.length) { int k = in.read(b, n, b.length - n); if (k < 0) break; n += k; }
            return doc.load(new JSONObject(new String(b, 0, n, StandardCharsets.UTF_8)));
        } catch (Exception e) { return false; }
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
