package cl.mesadoble;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.Toast;

import org.json.JSONObject;

/**
 * Apps recientes del principal cuando otra app tapa a ChronOS en el EXTENDIDO (ahí la action bar no se ve).
 * Queda una pestaña chica pegada al borde de abajo, a la derecha, con la forma de la pestaña del logo de la action bar (NAV). Deslizarla
 * hacia arriba (o tocarla) despliega una barra igual a la action bar con la barra de tareas (`TaskbarView`): tocar una
 * app la abre en el principal; mantener presionada la marca para cerrar. El logo vuelve el extendido a ChronOS.
 * Se cierra deslizando hacia abajo o tocando fuera. Pref compartida "recDrawer" (Configuración y pruebas).
 * Usa la ventana de la accesibilidad (`MesaAccess`); la lista llega con recReq / recList como la barra de tareas.
 */
final class RecentsDrawer {

    private RecentsDrawer() { }

    private static final Handler h = new Handler(Looper.getMainLooper());
    private static Drawer view;
    private static WindowManager wm;
    private static Hub hub;
    private static String front = "";
    private static Context appCtx;
    /** (lo pone MainActivity) la mesa de ChronOS está a la vista en este teléfono. */
    static volatile boolean deskVisible = true;

    static boolean enabled(Context c) { return c.getSharedPreferences("mesa", Context.MODE_PRIVATE).getBoolean("recDrawer", true); }

    /** Cambió la app del frente en este teléfono (lo llama MesaAccess). */
    static void onFront(Context c, Hub hb, String pkg) {
        // teclados, avisos y ventanas del sistema no cuentan como "otra app"
        if (pkg.startsWith("com.android.systemui") || pkg.contains("inputmethod") || pkg.equals("android")) return;
        front = pkg;
        hub = hb;
        h.post(() -> refresh(c, hb));
    }

    /** Mostrar u ocultar la pestaña según el papel, la conexión, el ajuste y la app del frente. */
    static void refresh(Context c, Hub hb) {
        if (Looper.myLooper() != Looper.getMainLooper()) { h.post(() -> refresh(c, hb)); return; }
        hub = hb;
        Context app = c.getApplicationContext();
        appCtx = app;
        // la mesa tapada (MainActivity detenida) basta; con la accesibilidad además se mira que lo de adelante no sea
        // otra pantalla de ChronOS (teclado, archivos…)
        boolean other = !deskVisible && (MesaAccess.instance == null || front.isEmpty() || !front.equals(app.getPackageName()));
        boolean can = MesaAccess.instance != null || Settings.canDrawOverlays(app);
        boolean want = hb != null && !hb.isPrincipal() && hb.connected() && enabled(app) && can && other && !hb.keyboardVisible
                && !((android.app.KeyguardManager) app.getSystemService(Context.KEYGUARD_SERVICE)).isKeyguardLocked();
        if (want && view == null) show();
        else if (!want && view != null && !view.open) hide();
        h.removeCallbacks(recheck);
        if (hb != null && !hb.isPrincipal()) h.postDelayed(recheck, 1500);
    }

    private static final Runnable recheck = () -> { if (appCtx != null && hub != null) refresh(appCtx, hub); };

    /** Lista del principal (recList). */
    static void onList(JSONObject m) { if (view != null) view.bar.set(m); }

    private static void show() {
        MesaAccess s = MesaAccess.instance;
        Context ctx = s != null ? s : appCtx;   // sin accesibilidad: ventana flotante normal
        if (ctx == null) return;
        wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
        view = new Drawer(ctx, s != null);
        try { wm.addView(view, view.params(false)); } catch (Exception e) { view = null; }
    }

    static void hide() {
        if (view == null) return;
        view.stop();
        try { wm.removeView(view); } catch (Exception ignored) { }
        view = null;
    }

    /** La pestaña (cerrada) o la barra desplegada (abierta). */
    private static final class Drawer extends FrameLayout {
        final float dp;
        final TaskbarView bar;
        final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), stroke = new Paint(Paint.ANTI_ALIAS_FLAG),
                gloss = new Paint(Paint.ANTI_ALIAS_FLAG), box = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Path shape = new Path();
        final Drawable logo;
        final boolean night;
        boolean open;
        float prog;   // 0 = solo la pestaña, 1 = barra desplegada
        ValueAnimator anim;
        float downX, downY;
        final int slop;
        final boolean acc;

        // medidas, como la action bar del extendido (ChronoBar NAV)
        float strip() { return (4 + ChronoBar.ROW_T + 4) * dp; }
        float tabH() { return strip() + 12 * dp; }
        float tabW() { return 96 * dp; }
        float closedH() { return 26 * dp; }

        Drawer(Context c, boolean acc) {
            super(c);
            this.acc = acc;
            dp = c.getResources().getDisplayMetrics().density;
            slop = ViewConfiguration.get(c).getScaledTouchSlop();
            night = (c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
            setWillNotDraw(false);
            logo = c.getDrawable(R.drawable.chronos);
            int f = CardTheme.barFill(night) | 0xFF000000;
            fill.setColor(f);
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeWidth(1 * dp);
            stroke.setColor(CardTheme.dark(f) ? 0x33FFFFFF : 0x22000000);
            bar = new TaskbarView(c, CardTheme.dark(f) ? 0xFFF5F8FA : 0xFF1D2733);
            bar.setHost(new TaskbarView.Host() {
                @Override public void onOpen(String pkg, String label) {
                    if (hub == null || !hub.connected()) { toast("El principal no está conectado"); return; }
                    hub.send("launch", "pkg", pkg, "label", label);
                    h.postDelayed(() -> setOpen(false), 350);
                }
                @Override public void onClose(String pkg, String label) { if (hub != null && hub.connected()) hub.send("closeApp", "pkg", pkg); }
                @Override public void onNeedAccess() { if (hub != null && hub.connected()) { hub.send("recAccess"); toast("Activa el acceso en el principal"); } }
            });
            bar.setVisibility(GONE);
            addView(bar, new LayoutParams(-1, Math.round(ChronoBar.ROW_T * dp), Gravity.BOTTOM | Gravity.LEFT));
            setAlpha(0.8f);
        }

        void toast(String s) { Toast.makeText(getContext(), s, Toast.LENGTH_SHORT).show(); }

        int navInset() {
            int id = getResources().getIdentifier("navigation_bar_height", "dimen", "android");
            return id > 0 ? getResources().getDimensionPixelSize(id) : 0;
        }

        WindowManager.LayoutParams params(boolean o) {
            int type = acc ? WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY : WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    o ? -1 : Math.round(tabW()), Math.round(o ? tabH() : closedH()), type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.BOTTOM | Gravity.RIGHT;
            lp.y = 0;   // pegada al borde de abajo de la pantalla
            // sin FLAG_LAYOUT_NO_LIMITS (con él Android la ponía fuera de la pantalla): se ignoran las barras del sistema
            if (android.os.Build.VERSION.SDK_INT >= 30) lp.setFitInsetsTypes(0);
            if (android.os.Build.VERSION.SDK_INT >= 28) lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            return lp;
        }

        void setOpen(boolean o) {
            if (open == o) return;
            open = o;
            if (o) {
                try { wm.updateViewLayout(this, params(true)); } catch (Exception ignored) { }
                setAlpha(1f);
                bar.setVisibility(VISIBLE);
                poll.run();
            } else h.removeCallbacks(poll);
            if (anim != null) anim.cancel();
            anim = ValueAnimator.ofFloat(prog, o ? 1 : 0).setDuration(200);
            anim.addUpdateListener(a -> { prog = (float) a.getAnimatedValue(); bar.setTranslationY((1 - prog) * tabH()); invalidate(); });
            anim.addListener(new android.animation.AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(android.animation.Animator a) {
                    if (open || view != Drawer.this) return;
                    if (deskVisible) { hide(); return; }
                    bar.setVisibility(GONE);
                    setAlpha(0.8f);
                    try { wm.updateViewLayout(Drawer.this, params(false)); } catch (Exception ignored) { }
                }
            });
            anim.start();
        }

        /** Mientras está abierta, la lista se refresca cada 2 s (solo viaja si cambió). */
        final Runnable poll = new Runnable() {
            @Override public void run() {
                h.removeCallbacks(this);
                if (!open || hub == null) return;
                if (hub.connected()) hub.send("recReq", "sig", bar.sig());
                h.postDelayed(this, 2000);
            }
        };

        void stop() { h.removeCallbacks(poll); if (anim != null) anim.cancel(); }

        @Override protected void dispatchDraw(Canvas c) {
            float W = getWidth(), H = getHeight();
            float S = strip(), T = H, TW = tabW(), D = 30 * dp, rr = 12 * dp;
            shape.reset();
            if (open || prog > 0) {
                // como la action bar: franja con las apps, diagonal y pestaña del logo a la derecha (sube desde abajo)
                float off = (1 - prog) * H;
                float yS = H - S + off, yT = off;
                shape.moveTo(0, H);
                shape.lineTo(0, yS);
                shape.lineTo(W - TW - D, yS);
                shape.lineTo(W - TW, yT);
                shape.lineTo(W - rr, yT);
                shape.quadTo(W, yT, W, yT + rr);
                shape.lineTo(W, H);
                shape.close();
            } else {
                // solo la pestaña chica (cerrada): asoma con el logo
                shape.moveTo(0, H);
                shape.lineTo(D * 0.5f, 0);
                shape.lineTo(W - rr, 0);
                shape.quadTo(W, 0, W, rr);
                shape.lineTo(W, H);
                shape.close();
            }
            c.drawPath(shape, fill);
            gloss.setShader(new LinearGradient(0, 0, 0, H, 0x00FFFFFF, 0x30FFFFFF, Shader.TileMode.CLAMP));
            c.drawPath(shape, gloss);
            c.drawPath(shape, stroke);
            // logo (o una rayita para arrastrar, si está cerrada)
            boolean dark = CardTheme.dark(fill.getColor());
            if (open || prog > 0) {
                float s = Math.min(T - 18 * dp, 40 * dp), cx = W - TW / 2, cy = (1 - prog) * H + T / 2;
                box.setColor(dark ? 0x26FFFFFF : 0x99FFFFFF);
                c.drawRoundRect(cx - s * 0.9f, cy - s / 2 - 3 * dp, cx + s * 0.9f, cy + s / 2 + 3 * dp, 12 * dp, 12 * dp, box);
                if (logo != null) { logo.setBounds(Math.round(cx - s / 2), Math.round(cy - s / 2), Math.round(cx + s / 2), Math.round(cy + s / 2)); logo.draw(c); }
            } else {
                float s = H - 8 * dp, cx = W / 2 + 6 * dp, cy = H / 2 + 1 * dp;
                if (logo != null) { logo.setBounds(Math.round(cx - s / 2), Math.round(cy - s / 2), Math.round(cx + s / 2), Math.round(cy + s / 2)); logo.draw(c); }
                box.setColor(dark ? 0x99FFFFFF : 0x80000000);
                c.drawRoundRect(cx - 34 * dp, 3 * dp, cx - 20 * dp, 6 * dp, 2 * dp, 2 * dp, box);
                c.drawRoundRect(cx + 20 * dp, 3 * dp, cx + 34 * dp, 6 * dp, 2 * dp, 2 * dp, box);
            }
            super.dispatchDraw(c);
        }

        @Override public boolean onInterceptTouchEvent(MotionEvent e) {
            // sobre las apps: un arrastre hacia abajo cierra; los toques van a la barra de tareas
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: downX = e.getX(); downY = e.getY(); return false;
                case MotionEvent.ACTION_MOVE: return open && e.getY() - downY > slop * 2 && Math.abs(e.getY() - downY) > Math.abs(e.getX() - downX);
            }
            return false;
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_OUTSIDE: setOpen(false); return true;
                case MotionEvent.ACTION_DOWN: downX = e.getX(); downY = e.getY(); return true;
                case MotionEvent.ACTION_MOVE:
                    if (!open && downY - e.getY() > slop) setOpen(true);   // deslizar hacia arriba: se despliega
                    else if (open && e.getY() - downY > slop * 2) setOpen(false);
                    return true;
                case MotionEvent.ACTION_UP: {
                    boolean tap = Math.hypot(e.getX() - downX, e.getY() - downY) < slop;
                    if (!tap) return true;
                    if (!open) { setOpen(true); return true; }
                    // el logo: el extendido vuelve a ChronOS
                    if (e.getX() > getWidth() - tabW()) {
                        try {
                            getContext().startActivity(new Intent(getContext(), MainActivity.class)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
                        } catch (Exception ignored) { }
                        setOpen(false);
                    }
                    return true;
                }
            }
            return true;
        }
    }
}
