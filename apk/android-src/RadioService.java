package fr.almeldawy.quranradio;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.Icon;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import androidx.core.content.ContextCompat;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import java.io.InputStream;

/**
 * Lecteur de la radio en direct (ExoPlayer / Media3, fiable avec les flux de type Icecast).
 * Service « au premier plan » : le son continue écran éteint ou application fermée,
 * avec une notification (bouton Arrêter) et les commandes de l'écran de verrouillage / du casque.
 */
public class RadioService extends Service implements AudioManager.OnAudioFocusChangeListener {

    static final String TAG = "RadioService";
    static final String ACTION_PLAY = "fr.almeldawy.quranradio.PLAY";
    static final String ACTION_STOP = "fr.almeldawy.quranradio.STOP";
    static final String DEFAULT_URL = "https://stream.radiojar.com/0tpy1h0kxtzuv";
    /** Flux officiel de la SBA (Saudi Radio Plus, format HLS), essayé si l'adresse principale ne répond pas. */
    static final String SBA_URL = "https://live.kwikmotion.com/sbrksaquranradiolive/ksaquranradio/playlist.m3u8";
    /** Ancienne adresse, gardée en dernier secours. */
    static final String FALLBACK_URL = "https://stream.radiojar.com/4wqre23fytzuv";
    static final String[] ALL_URLS = { DEFAULT_URL, SBA_URL, FALLBACK_URL };
    /** Dernière adresse qui a fonctionné (indice dans la liste), gardée tant que l'appli vit. */
    static volatile int lastGoodIndex = 0;
    static final String CHANNEL = "radio";
    static final int NOTIF_ID = 7204;
    static final int MAX_RETRIES = 8;

    /** Écouteur vers la page (mis en place par RadioPlugin). */
    interface Listener { void onState(String state, String message); }

    static volatile Listener listener;
    static volatile String currentState = "stopped";
    static volatile float volume = 0.7f;
    static volatile RadioService instance;
    /** Fin de la minuterie (horloge elapsedRealtime), 0 = aucune. */
    static volatile long timerEnd = 0;

    private final Handler handler = new Handler(Looper.getMainLooper());
    // Minuteur séparé : « handler » est vidé à chaque reconnexion, la minuterie doit y survivre
    private final Handler timerHandler = new Handler(Looper.getMainLooper());
    private final Runnable timerTick = this::armTimer;
    private ExoPlayer player;
    private MediaSession session;
    private AudioManager audioManager;
    private AudioFocusRequest focusRequest;
    private boolean noisyRegistered = false;
    private boolean ducked = false;
    private boolean pausedForCall = false;
    private String url = DEFAULT_URL;
    private int urlIndex = 0;
    private int retries = 0;
    private Bitmap artwork;
    private ConnectivityManager connectivity;
    private ConnectivityManager.NetworkCallback networkCallback;
    static final long NO_NETWORK_GIVE_UP_MS = 10 * 60 * 1000L; // sans réseau pendant 10 min : on abandonne

    private final Runnable noNetworkGiveUp = () -> {
        Log.w(TAG, "Toujours pas de réseau : abandon");
        setState("error", "Pas de connexion Internet.");
        stopAll();
    };

    private final Runnable prepareTimeout = () -> {
        Log.w(TAG, "Délai de connexion dépassé");
        scheduleRetry();
    };

    // Casque débranché / Bluetooth coupé : on arrête (évite que le son sorte soudain du haut-parleur)
    private final BroadcastReceiver noisyReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(i.getAction())) { Log.i(TAG, "Casque débranché : arrêt"); stopAll(); }
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        audioManager = (AudioManager) getSystemService(AUDIO_SERVICE);
        connectivity = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
        try {
            InputStream in = getAssets().open("public/favicon.png");
            artwork = BitmapFactory.decodeStream(in);
            in.close();
        } catch (Exception e) { artwork = null; }

        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Lecture de la radio", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("Commandes de la Radio du Saint Coran pendant l'écoute");
            ch.setShowBadge(false);
            ch.setSound(null, null);
            getSystemService(NotificationManager.class).createNotificationChannel(ch);
        }

        session = new MediaSession(this, "RadioCoran");
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { Log.i(TAG, "Commande système : lecture"); startPlayback(); }
            @Override public void onPause() { Log.i(TAG, "Commande système : pause"); stopAll(); }
            @Override public void onStop() { Log.i(TAG, "Commande système : arrêt"); stopAll(); }
        });
        MediaMetadata.Builder md = new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, "Radio du Saint Coran")
                .putString(MediaMetadata.METADATA_KEY_ARTIST, "Arabie Saoudite – Direct");
        if (artwork != null) md.putBitmap(MediaMetadata.METADATA_KEY_ART, artwork);
        session.setMetadata(md.build());
        Intent open = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        session.setSessionActivity(PendingIntent.getActivity(this, 1, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
        session.setActive(true);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : null;
        Log.i(TAG, "onStartCommand " + action);
        if (ACTION_STOP.equals(action)) {
            // Toujours passer au premier plan avant de s'arrêter (exigence d'Android si démarré par startForegroundService)
            goForeground("Arrêt…");
            stopAll();
            return START_NOT_STICKY;
        }
        if (intent != null && intent.getStringExtra("url") != null) url = intent.getStringExtra("url");
        if (!goForeground("Connexion au direct…")) { stopSelf(); return START_NOT_STICKY; }
        armTimer();
        startPlayback();
        return START_NOT_STICKY;
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    // ------------------------------------------------------------------ minuterie

    /** Arrête la radio à l'heure prévue ; revérifie au plus toutes les 15 s, même écran éteint. */
    void armTimer() {
        timerHandler.removeCallbacks(timerTick);
        if (timerEnd <= 0) return;
        long reste = timerEnd - SystemClock.elapsedRealtime();
        if (reste <= 0) { Log.i(TAG, "Minuterie : arrêt automatique"); stopAll(); return; }
        timerHandler.postDelayed(timerTick, Math.min(reste, 15000));
    }

    private void clearTimer() {
        timerEnd = 0;
        timerHandler.removeCallbacks(timerTick);
    }

    // ------------------------------------------------------------------ lecture

    void startPlayback() {
        handler.removeCallbacksAndMessages(null);
        retries = 0;
        urlIndex = lastGoodIndex;
        pausedForCall = false;
        if (!requestFocus()) {
            setState("error", "Le son est utilisé par une autre application.");
            stopAll();
            return;
        }
        if (!noisyRegistered) {
            ContextCompat.registerReceiver(this, noisyReceiver,
                    new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED);
            noisyRegistered = true;
        }
        connect();
    }

    @androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
    private void connect() {
        stopWaitingForNetwork();
        releasePlayer();
        setState(retries > 0 ? "reconnecting" : "connecting", retries > 0 ? "Lien perdu, reconnexion..." : null);
        try {
            DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
                    .setUserAgent("RadioCoran-Android/1.0")
                    .setAllowCrossProtocolRedirects(true)
                    .setConnectTimeoutMs(15000)
                    .setReadTimeoutMs(20000);
            final ExoPlayer p = new ExoPlayer.Builder(this)
                    .setMediaSourceFactory(new DefaultMediaSourceFactory(http))
                    .setAudioAttributes(new androidx.media3.common.AudioAttributes.Builder()
                            .setUsage(C.USAGE_MEDIA)
                            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                            .build(), false)           // le focus audio est géré plus bas
                    .setWakeMode(C.WAKE_MODE_NETWORK)   // garde le processeur et le Wi-Fi éveillés
                    .setHandleAudioBecomingNoisy(false) // géré par noisyReceiver
                    .build();
            player = p;
            p.addListener(new Player.Listener() {
                @Override public void onPlaybackStateChanged(int st) {
                    if (p != player) return;
                    if (st == Player.STATE_READY) {
                        lastGoodIndex = urlIndex;
                        handler.removeCallbacks(prepareTimeout);
                        retries = 0;
                        setState("playing", null);
                    } else if (st == Player.STATE_BUFFERING) {
                        if (!"reconnecting".equals(currentState)) setState("connecting", null);
                    } else if (st == Player.STATE_ENDED) {
                        // Un direct ne doit jamais se terminer : si le flux s'arrête, on se reconnecte
                        scheduleRetry();
                    }
                }
                @Override public void onPlayerError(PlaybackException e) {
                    Log.w(TAG, "Erreur du lecteur : " + e.getErrorCodeName() + " — " + e.getMessage());
                    if (p == player) scheduleRetry();
                }
            });
            applyVolume();
            final String current = currentUrl();
            Log.i(TAG, "Flux : " + current);
            p.setMediaItem(MediaItem.fromUri(current));
            p.setPlayWhenReady(true);
            p.prepare();
            handler.postDelayed(prepareTimeout, 25000);
        } catch (Exception e) {
            Log.w(TAG, "Impossible d'ouvrir le flux", e);
            scheduleRetry();
        }
    }

    /** Liste des adresses à essayer : celle demandée par la page d'abord, puis les secours. */
    private java.util.List<String> urls() {
        java.util.List<String> l = new java.util.ArrayList<>();
        l.add(url);
        for (String u : ALL_URLS) if (!l.contains(u)) l.add(u);
        return l;
    }

    private String currentUrl() {
        java.util.List<String> l = urls();
        return l.get(Math.floorMod(urlIndex, l.size()));
    }

    private void scheduleRetry() {
        handler.removeCallbacks(prepareTimeout);
        releasePlayer();
        if (!"playing".equals(currentState) && !"connecting".equals(currentState) && !"reconnecting".equals(currentState)) return;
        // Plus de réseau du tout (tunnel, mode avion…) : on attend son retour sans épuiser les essais
        if (Build.VERSION.SDK_INT >= 24 && !hasNetwork()) {
            setState("reconnecting", "En attente du réseau…");
            waitForNetwork();
            return;
        }
        retries++;
        urlIndex = (urlIndex + 1) % urls().size(); // on essaie l'adresse suivante
        if (retries > MAX_RETRIES) {
            setState("error", "Connexion au direct impossible.");
            stopAll();
            return;
        }
        setState("reconnecting", "Lien perdu, reconnexion...");
        handler.postDelayed(this::connect, retries == 1 ? 300L : Math.min(2000L * (retries - 1), 10000L));
    }

    // ------------------------------------------------------------------ réseau

    private boolean hasNetwork() {
        try {
            Network n = connectivity.getActiveNetwork();
            if (n == null) return false;
            NetworkCapabilities c = connectivity.getNetworkCapabilities(n);
            return c != null && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
        } catch (Exception e) { return true; }
    }

    private void waitForNetwork() {
        if (networkCallback != null || Build.VERSION.SDK_INT < 24) return;
        Log.i(TAG, "En attente du réseau");
        networkCallback = new ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(Network network) {
                handler.post(() -> {
                    if (networkCallback == null) return;
                    Log.i(TAG, "Réseau revenu : reconnexion");
                    stopWaitingForNetwork();
                    retries = 0;
                    connect();
                });
            }
        };
        try { connectivity.registerDefaultNetworkCallback(networkCallback); }
        catch (Exception e) { networkCallback = null; handler.postDelayed(this::connect, 5000); return; }
        handler.postDelayed(noNetworkGiveUp, NO_NETWORK_GIVE_UP_MS);
    }

    private void stopWaitingForNetwork() {
        handler.removeCallbacks(noNetworkGiveUp);
        if (networkCallback != null) {
            try { connectivity.unregisterNetworkCallback(networkCallback); } catch (Exception ignored) {}
            networkCallback = null;
        }
    }

    void stopAll() {
        Log.i(TAG, "Arrêt (état " + currentState + ")");
        clearTimer();
        handler.removeCallbacksAndMessages(null);
        stopWaitingForNetwork();
        releasePlayer();
        abandonFocus();
        if (noisyRegistered) {
            try { unregisterReceiver(noisyReceiver); } catch (Exception ignored) {}
            noisyRegistered = false;
        }
        if (!"error".equals(currentState)) setState("stopped", null);
        else currentState = "stopped";
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE); else stopForeground(true);
        stopSelf();
    }

    void setVolumeNow(float v) {
        volume = Math.max(0f, Math.min(1f, v));
        applyVolume();
    }

    private void applyVolume() {
        if (player == null) return;
        float v = ducked ? volume * 0.3f : volume;
        try { player.setVolume(v); } catch (Exception ignored) {}
    }

    private void releasePlayer() {
        ExoPlayer p = player;
        player = null;
        if (p != null) {
            try { p.stop(); } catch (Exception ignored) {}
            try { p.release(); } catch (Exception ignored) {}
        }
    }

    // ------------------------------------------------------------------ focus audio

    private boolean requestFocus() {
        int r;
        if (Build.VERSION.SDK_INT >= 26) {
            focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                    .setOnAudioFocusChangeListener(this, handler)
                    .build();
            r = audioManager.requestAudioFocus(focusRequest);
        } else {
            r = audioManager.requestAudioFocus(this, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
        }
        return r == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
    }

    private void abandonFocus() {
        if (Build.VERSION.SDK_INT >= 26) { if (focusRequest != null) audioManager.abandonAudioFocusRequest(focusRequest); }
        else audioManager.abandonAudioFocus(this);
    }

    @Override
    public void onAudioFocusChange(int change) {
        Log.i(TAG, "Focus audio : " + change);
        switch (change) {
            case AudioManager.AUDIOFOCUS_LOSS:            // une autre application lit du son
                stopAll();
                break;
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT:  // appel téléphonique, message vocal…
                if (player != null) {
                    pausedForCall = true;
                    handler.removeCallbacksAndMessages(null);
                    releasePlayer();
                    setState("connecting", null);
                }
                break;
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK: // GPS, notification : on baisse le son
                ducked = true; applyVolume();
                break;
            case AudioManager.AUDIOFOCUS_GAIN:
                ducked = false; applyVolume();
                if (pausedForCall) { pausedForCall = false; retries = 0; connect(); } // reprise du direct après l'appel
                break;
        }
    }

    // ------------------------------------------------------------------ état et notification

    private void setState(String state, String message) {
        Log.i(TAG, "État : " + state + (message != null ? " (" + message + ")" : ""));
        currentState = state;
        int ps = "playing".equals(state) ? PlaybackState.STATE_PLAYING
                : ("connecting".equals(state) || "reconnecting".equals(state)) ? PlaybackState.STATE_BUFFERING
                : PlaybackState.STATE_STOPPED;
        if (session != null) {
            session.setPlaybackState(new PlaybackState.Builder()
                    .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE
                            | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_STOP)
                    .setState(ps, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f)
                    .build());
        }
        if (ps != PlaybackState.STATE_STOPPED) {
            String txt = "playing".equals(state) ? "En direct" : "reconnecting".equals(state) ? "Reconnexion…" : "Connexion au direct…";
            try { getSystemService(NotificationManager.class).notify(NOTIF_ID, buildNotification(txt)); } catch (Exception ignored) {}
        }
        Listener l = listener;
        if (l != null) {
            try { l.onState(state, message); } catch (Exception ignored) {}
        }
    }

    private boolean goForeground(String text) {
        try {
            Notification n = buildNotification(text);
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            else startForeground(NOTIF_ID, n);
            return true;
        } catch (Exception e) {
            Log.e(TAG, "Impossible de passer au premier plan", e);
            setState("error", "Android a refusé de lancer la lecture. Réessayez.");
            return false;
        }
    }

    private Notification buildNotification(String text) {
        Intent open = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent content = PendingIntent.getActivity(this, 1, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Intent stop = new Intent(this, RadioService.class).setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(this, 2, stop, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        b.setSmallIcon(R.drawable.ic_stat_radio)
                .setContentTitle("Radio du Saint Coran")
                .setContentText(text)
                .setContentIntent(content)
                .setOngoing(true)
                .setShowWhen(false)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setColor(0xFF1F5F66)
                .addAction(new Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_stop), "Arrêter", stopPi).build())
                .setStyle(new Notification.MediaStyle()
                        .setMediaSession(session != null ? session.getSessionToken() : null)
                        .setShowActionsInCompactView(0));
        if (artwork != null) b.setLargeIcon(artwork);
        if (Build.VERSION.SDK_INT >= 31) b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        return b.build();
    }

    @Override
    public void onDestroy() {
        clearTimer();
        handler.removeCallbacksAndMessages(null);
        stopWaitingForNetwork();
        releasePlayer();
        abandonFocus();
        if (noisyRegistered) { try { unregisterReceiver(noisyReceiver); } catch (Exception ignored) {} noisyRegistered = false; }
        if (session != null) { session.setActive(false); session.release(); session = null; }
        if (!"stopped".equals(currentState)) { currentState = "stopped"; Listener l = listener; if (l != null) try { l.onState("stopped", null); } catch (Exception ignored) {} }
        instance = null;
        super.onDestroy();
    }
}
