package cl.mesadoble;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;

import org.json.JSONObject;

/**
 * Portapapeles: lo que se copia en el PRINCIPAL queda copiado también en el EXTENDIDO (el extendido asiste al principal).
 * Android 10+ solo deja leer el portapapeles en segundo plano al teclado elegido, por eso lo mira `RemoteIme`
 * (el teclado de ChronOS en el principal).
 *   clip {x} (principal → extendido): texto copiado; el extendido lo pone en su portapapeles.
 */
final class ClipSync {

    private ClipSync() { }

    private static ClipboardManager cb;
    private static ClipboardManager.OnPrimaryClipChangedListener lis;
    private static String last = "";
    static final int MAX = 200_000;

    static void watch(Context c, Hub hub) {
        if (lis != null) return;
        Context app = c.getApplicationContext();
        cb = (ClipboardManager) app.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cb == null) return;
        lis = () -> {
            if (!hub.isPrincipal() || !hub.connected()) return;
            try {
                ClipData d = cb.getPrimaryClip();
                if (d == null || d.getItemCount() == 0) return;
                CharSequence t = d.getItemAt(0).coerceToText(app);
                if (t == null || t.length() == 0) return;
                String s = t.length() > MAX ? t.subSequence(0, MAX).toString() : t.toString();
                if (s.equals(last)) return;
                last = s;
                hub.send("clip", "x", s);
            } catch (Exception ignored) { }   // sin permiso para leerlo (ChronOS no es el teclado elegido)
        };
        cb.addPrimaryClipChangedListener(lis);
    }

    static void unwatch(Context c) {
        if (cb != null && lis != null) cb.removePrimaryClipChangedListener(lis);
        lis = null;
    }

    /** (extendido) llegó lo copiado en el principal. */
    static void received(Context c, JSONObject m) {
        String s = m.optString("x");
        if (s.isEmpty()) return;
        ClipboardManager here = (ClipboardManager) c.getSystemService(Context.CLIPBOARD_SERVICE);
        if (here == null) return;
        last = s;
        try { here.setPrimaryClip(ClipData.newPlainText("ChronOS", s)); } catch (Exception ignored) { }
    }
}
