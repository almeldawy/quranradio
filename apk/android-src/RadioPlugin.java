package fr.almeldawy.quranradio;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import com.getcapacitor.Plugin;
import com.getcapacitor.annotation.CapacitorPlugin;
import org.json.JSONObject;

/**
 * Pont entre la page (index.html) et le lecteur Android.
 * load() est appelé avant le chargement de la page : l'objet « window.AndroidRadio »
 * existe donc dès le premier affichage.
 */
@CapacitorPlugin(name = "RadioNative")
public class RadioPlugin extends Plugin {

    private final Handler main = new Handler(Looper.getMainLooper());

    @Override
    public void load() {
        final WebView wv = getBridge().getWebView();
        wv.addJavascriptInterface(new Api(), "AndroidRadio");
        RadioService.listener = (state, message) -> main.post(() -> {
            try {
                wv.evaluateJavascript("window.__radioNative&&window.__radioNative(" + JSONObject.quote(state) + ","
                        + JSONObject.quote(message == null ? "" : message) + ")", null);
            } catch (Exception ignored) {}
        });
    }

    @Override
    protected void handleOnDestroy() {
        RadioService.listener = null;
        super.handleOnDestroy();
    }

    public class Api {
        @JavascriptInterface
        public void play(String url) {
            android.util.Log.i("RadioService", "Page : lecture demandée");
            askNotificationPermissionOnce();
            Context ctx = getContext();
            Intent i = new Intent(ctx, RadioService.class).setAction(RadioService.ACTION_PLAY).putExtra("url", url);
            main.post(() -> {
                try { ContextCompat.startForegroundService(ctx, i); }
                catch (Exception e) {
                    RadioService.Listener l = RadioService.listener;
                    if (l != null) l.onState("error", "Android a refusé de lancer la lecture. Réessayez.");
                }
            });
        }

        @JavascriptInterface
        public void stop() {
            android.util.Log.i("RadioService", "Page : arrêt demandé");
            main.post(() -> {
                RadioService s = RadioService.instance;
                if (s != null) s.stopAll();
                else {
                    RadioService.currentState = "stopped";
                    RadioService.Listener l = RadioService.listener;
                    if (l != null) l.onState("stopped", null);
                }
            });
        }

        @JavascriptInterface
        public void setVolume(float v) {
            RadioService.volume = Math.max(0f, Math.min(1f, v));
            main.post(() -> { RadioService s = RadioService.instance; if (s != null) s.setVolumeNow(v); });
        }

        /** Minuterie : arrêt automatique dans « ms » millisecondes (0 = aucune). */
        @JavascriptInterface
        public void setTimer(double ms) {
            RadioService.timerEnd = ms > 0 ? SystemClock.elapsedRealtime() + (long) ms : 0;
            main.post(() -> { RadioService s = RadioService.instance; if (s != null) s.armTimer(); });
        }

        /** Temps restant de la minuterie en millisecondes (0 = aucune). */
        @JavascriptInterface
        public double getTimer() {
            long end = RadioService.timerEnd;
            return end > 0 && RadioService.instance != null ? Math.max(0, end - SystemClock.elapsedRealtime()) : 0;
        }

        @JavascriptInterface
        public void keepScreenOn(boolean on) {
            main.post(() -> {
                if (getActivity() == null) return;
                if (on) getActivity().getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                else getActivity().getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            });
        }

        @JavascriptInterface
        public void setDark(boolean sombre) {
            main.post(() -> { if (getActivity() instanceof MainActivity) ((MainActivity) getActivity()).setCoque(sombre); });
        }

        @JavascriptInterface
        public String getState() {
            return RadioService.instance != null ? RadioService.currentState : "stopped";
        }
    }

    // Android 13+ : autorisation d'afficher la notification de lecture (demandée une seule fois)
    private void askNotificationPermissionOnce() {
        if (Build.VERSION.SDK_INT < 33 || getActivity() == null) return;
        if (ContextCompat.checkSelfPermission(getContext(), Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return;
        SharedPreferences sp = getContext().getSharedPreferences("radio", Context.MODE_PRIVATE);
        if (sp.getBoolean("notifAsked", false)) return;
        sp.edit().putBoolean("notifAsked", true).apply();
        main.post(() -> ActivityCompat.requestPermissions(getActivity(), new String[]{Manifest.permission.POST_NOTIFICATIONS}, 7204));
    }
}
