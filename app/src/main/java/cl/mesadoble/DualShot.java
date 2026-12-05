package cl.mesadoble;

import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Environment;
import android.os.FileObserver;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.Base64;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Captura doble: las dos pantallas en UNA imagen (principal arriba, extendido abajo), guardada en el PRINCIPAL
 * (Imágenes › Screenshots). Se arma con la captura de la accesibilidad (`Sketch.take`) de cada teléfono.
 *  - Captura normal del sistema en el extendido (botones): `watch` la ve aparecer en su carpeta Screenshots y manda
 *    esa imagen al principal (pref compartida "dualShot", def. sí; necesita el acceso a todos los archivos).
 *  - Accesos rápidos › Captura de pantalla en el principal, conectados: captura doble.
 *   dshotReq (principal → extendido): captura tu pantalla y mándala
 *   dshot {img | err} (extendido → principal): la pantalla del extendido (JPEG); el principal captura la suya y guarda
 */
final class DualShot {

    private DualShot() { }

    private static final Handler h = new Handler(Looper.getMainLooper());
    private static final List<FileObserver> obs = new ArrayList<>();
    private static long lastAuto;
    private static Bitmap pendingP;   // (principal) su pantalla, tomada al pedir la captura desde aquí
    private static long pendingAt;

    static boolean enabled(Context c) { return c.getSharedPreferences("mesa", Context.MODE_PRIVATE).getBoolean("dualShot", true); }

    // ---------------- principal ----------------

    /** Accesos rápidos del principal: captura doble (si no hay extendido, la normal del sistema). */
    static boolean startHere(Context c, Hub hub) {
        MesaAccess s = MesaAccess.instance;
        if (s == null || !hub.isPrincipal() || !hub.connected() || android.os.Build.VERSION.SDK_INT < 30) return false;
        Sketch.take(s, b -> {
            pendingP = b == null ? null : Sketch.rotate(b, Sketch.rot(s));
            pendingAt = System.currentTimeMillis();
            hub.send("dshotReq");
        });
        return true;
    }

    /** (principal) llegó la pantalla del extendido. */
    static void received(Context c, Hub hub, JSONObject m) {
        Context app = c.getApplicationContext();
        String err = m.optString("err");
        if (!err.isEmpty()) { toast(app, "Captura doble: " + err); pendingP = null; return; }
        Bitmap e;
        try { byte[] b = Base64.decode(m.optString("img"), Base64.DEFAULT); e = BitmapFactory.decodeByteArray(b, 0, b.length); }
        catch (Exception x) { e = null; }
        if (e == null) { toast(app, "Captura doble: no llegó la imagen del extendido"); return; }
        final Bitmap ext = e;
        if (pendingP != null && System.currentTimeMillis() - pendingAt < 10_000) {
            Bitmap p = pendingP; pendingP = null;
            RecentApps.worker.execute(() -> save(app, hub, p, ext));
            return;
        }
        MesaAccess s = MesaAccess.instance;
        if (s == null) { toast(app, "Captura doble: activa la accesibilidad de ChronOS en el principal"); hub.send("toast", "x", "Captura doble: activa la accesibilidad de ChronOS en el principal"); return; }
        Sketch.take(s, b -> {
            Bitmap p = b == null ? null : Sketch.rotate(b, Sketch.rot(s));
            RecentApps.worker.execute(() -> save(app, hub, p, ext));
        });
    }

    /** Une las dos (principal arriba, extendido abajo, mismo ancho) y la guarda en el principal. */
    private static void save(Context app, Hub hub, Bitmap p, Bitmap e) {
        boolean ok = false;
        try {
            int W = p != null ? p.getWidth() : e.getWidth();
            int hp = p != null ? p.getHeight() : 0;
            int he = Math.round(e.getHeight() * (W / (float) e.getWidth()));
            int gap = p != null ? Math.max(4, W / 120) : 0;   // la unión entre los teléfonos
            Bitmap out = Bitmap.createBitmap(W, hp + gap + he, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(out);
            c.drawColor(Color.BLACK);
            Paint f = new Paint(Paint.FILTER_BITMAP_FLAG);
            if (p != null) c.drawBitmap(p, 0, 0, f);
            c.drawBitmap(e, null, new Rect(0, hp + gap, W, hp + gap + he), f);
            String name = "ChronOS_doble_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date()) + ".jpg";
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            cv.put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg");
            if (android.os.Build.VERSION.SDK_INT >= 29) cv.put("relative_path", "Pictures/Screenshots");
            Uri u = app.getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
            if (u != null) try (OutputStream o = app.getContentResolver().openOutputStream(u)) {
                if (o != null) ok = out.compress(Bitmap.CompressFormat.JPEG, 92, o);
            }
        } catch (Throwable ignored) { }
        String msg = ok ? (p == null ? "Captura del extendido guardada en el principal (el principal no pudo capturar)" : "Captura doble guardada en el principal (Imágenes › Screenshots)")
                : "No se pudo guardar la captura doble";
        toast(app, msg);
        if (hub.connected()) hub.send("toast", "x", msg);
    }

    // ---------------- extendido ----------------

    /** (extendido) el principal pide la pantalla de aquí. */
    static void capture(Context c, Hub hub) {
        MesaAccess s = MesaAccess.instance;
        if (s == null || android.os.Build.VERSION.SDK_INT < 30) { hub.send("dshot", "err", "activa la accesibilidad de ChronOS en el extendido"); return; }
        Sketch.take(s, b -> {
            if (b == null) { hub.send("dshot", "err", "el extendido no pudo capturar su pantalla"); return; }
            Bitmap r = Sketch.rotate(b, Sketch.rot(s));
            RecentApps.worker.execute(() -> sendImg(hub, r));
        });
    }

    private static void sendImg(Hub hub, Bitmap b) {
        try {
            float k = Math.min(1f, 2000f / Math.max(b.getWidth(), b.getHeight()));
            Bitmap o = k < 1f ? Bitmap.createScaledBitmap(b, Math.round(b.getWidth() * k), Math.round(b.getHeight() * k), true) : b;
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            o.compress(Bitmap.CompressFormat.JPEG, 88, bos);
            hub.send("dshot", "img", Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP));
        } catch (Throwable t) { hub.send("dshot", "err", "no se pudo preparar la imagen del extendido"); }
    }

    /** (extendido) mira las carpetas de capturas: una captura normal del sistema arma la doble en el principal. */
    static void watch(Context c, Hub hub) {
        if (!obs.isEmpty() || hub.isPrincipal() || android.os.Build.VERSION.SDK_INT < 29) return;
        Context app = c.getApplicationContext();
        File[] dirs = {new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "Screenshots"),
                new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM), "Screenshots")};
        for (File d : dirs) {
            FileObserver fo = new FileObserver(d, FileObserver.CLOSE_WRITE | FileObserver.MOVED_TO) {
                @Override public void onEvent(int ev, String name) {
                    if (name == null || name.startsWith(".") || !name.matches("(?i).*\\.(png|jpe?g|webp)$")) return;
                    if (!enabled(app) || !hub.connected() || hub.isPrincipal()) return;
                    long now = System.currentTimeMillis();
                    if (now - lastAuto < 3000) return;
                    lastAuto = now;
                    File f = new File(d, name);
                    h.postDelayed(() -> RecentApps.worker.execute(() -> {
                        Bitmap b = null;
                        try { b = BitmapFactory.decodeFile(f.getAbsolutePath()); } catch (Throwable ignored) { }
                        if (b != null) sendImg(hub, b);
                    }), 400);
                }
            };
            fo.startWatching();
            obs.add(fo);
        }
    }

    private static void toast(Context c, String s) { h.post(() -> Toast.makeText(c, s, Toast.LENGTH_LONG).show()); }
}
