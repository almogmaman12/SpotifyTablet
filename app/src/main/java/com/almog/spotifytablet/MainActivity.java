package com.almog.spotifytablet;

import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.widget.LinearLayout;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.format.DateFormat;
import android.text.format.DateUtils;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import com.google.android.material.button.MaterialButton;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.RelativeLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;

import com.bumptech.glide.Glide;
import com.bumptech.glide.request.target.CustomTarget;
import com.bumptech.glide.request.transition.Transition;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Random;

import jp.wasabeef.blurry.Blurry;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

public class MainActivity extends AppCompatActivity {
    private TextView weatherText;
    private TextView clockWeatherText;
    private ImageView weatherIcon;
    private ImageView clockWeatherIcon;

    //weatherapi
    private final String WEATHER_API_KEY = Constants.WEATHER_API_KEY;
    private final String CITY = Constants.DEFAULT_WEATHER_CITY;

    private static final String TAG = "SpotifyAuth";
    // SONG_UPDATE_INTERVAL / PAUSED_SONG_UPDATE_INTERVAL removed — now driven by songPollInterval / pausedPollInterval (user-configurable via Settings)
    // Progress update interval for linear progress bar and clock timers.
    // LyricsView runs on its own internal Compose withFrameNanos vsync loop.
    private static final int PROGRESS_UPDATE_INTERVAL = 100; // The 1000-step bar moves once per ~180 ms on a 3 minute song, so 10 checks a second look identical to 20
    private static final long CLOCK_MOVE_INTERVAL = 60000L;
    /** How long after playback stops the clock comes back (Settings → Display). */
    private long clockDelayMs() {
        return getSharedPreferences(Constants.PREF_NAME, MODE_PRIVATE).getInt("clock_after_pause_s", 5) * 1000L;
    }
    private static final long VOLUME_REPEAT_INTERVAL = 200L;
    // These two are user-configurable via Settings and refreshed in onResume:
    private volatile boolean pollingSuspended = false;
    // Always-on display options (Settings → Display → Always-on display), refreshed in onResume.
    private boolean aodShowWeather = true, aodShowQuote = true, aodShowShabbat = true, aodShowEvent = false;
    private TextView clockEventText, newUpNextText;
    // No lyrics (new layout): the player slides to the middle of the screen instead of leaving the lyrics area empty.
    private View newCenterMediaColumn, clockDimOverlay;
    private boolean noLyricsNow = false;
    private boolean playerCentered = false;
    private final Runnable applyNoLyricsRunnable = this::applyNoLyricsLayout;
    private View clockWeatherDivider;
    private long lastEventFetch = 0L;
    // "Efficient background blur": the cover is blurred once on the CPU instead of by the GPU every frame.
    private boolean efficientBlur = true;
    private volatile int blurGeneration = 0;
    /** One worker for every background blur (a new executor, and so a new thread that never ended, used to be made each time). */
    private static final java.util.concurrent.ExecutorService BLUR_EXECUTOR =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "blur");
                t.setDaemon(true);
                return t;
            });
    private final java.util.concurrent.ExecutorService activityIo =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "dashboard-io");
                t.setDaemon(true);
                return t;
            });
    private String lastSongIdentity = "";
    private String lastBrowserArtworkUrl = "";
    private boolean browserArtWasData;
    private long lastArtReload;

    /** Title and artist reduced to letters and digits, so the same song from two sources compares equal. */
    private static String songIdentity(String title, String artist) {
        return (title == null ? "" : title).toLowerCase(java.util.Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]", "")
                + "|" + (artist == null ? "" : artist).toLowerCase(java.util.Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]", "");
    }

    /**
     * True when the track id differs from the last one but it is still the song already on screen: another source
     * reporting it, or a flicker. Such a "change" must not reload the lyrics and pictures again (each reload builds
     * thousands of text layouts and several full-size images). A cleared id (set on purpose) still forces a reload.
     */
    private boolean isSameSongOnScreen(String title, String artist) {
        boolean same = !lastBlurredTrackId.isEmpty() && songIdentity(title, artist).equals(lastSongIdentity);
        if (same) MemoryLog.note("same song, new id (a source switch or flicker), not reloaded: " + title);
        return same;
    }
    private long songPollInterval = 5000L;
    private long pausedPollInterval = 15000L;
    private long basePollInterval = 5000L;
    private long basePausedInterval = 15000L;

    /** While the clock is up or the screen is dimmed by the schedule, Spotify and Jellyfin are asked less often (never faster than set). */
    private void updatePollBackoff() {
        boolean quiet = (clockOverlay != null && clockOverlay.getVisibility() == View.VISIBLE) || PowerSettings.scheduleActive();
        songPollInterval = quiet ? Math.max(basePollInterval, 5000L) : basePollInterval;
        pausedPollInterval = quiet ? Math.max(basePausedInterval, 20000L) : basePausedInterval;
    }

    private TextView greetingText, clockGreetingText, clockTimeText, clockSongText,
            songTitle, artistName, timeDisplay, volumeText, clockQuoteText;
    private androidx.compose.ui.platform.ComposeView lyricsComposeView;
    private com.almog.spotifytablet.lyrics.viewmodel.LyricsViewModel lyricsViewModel;
    private TextView clockHourView, clockMinuteView;
    private RelativeLayout clockOverlay;
    private View clockContent;
    private ImageView albumArt, backgroundBlur;
    private View backgroundGrain;
    private boolean bgCrossfade = true;
    private boolean readabilityOn = true;
    private float bgBright = 0f;       // 0 for a dark background, up to 1 for a bright one
    private boolean panelShown = false;
    private View newTitleAccent;
    private boolean titleAccentOn = true;
    private boolean timeEndingOn = true;
    private boolean timeEnding = false;
    private ProgressBar progressBar;
    private MaterialButton btnPlayPause, btnNext, btnPrev, btnVolUp, btnVolDown;
    private TextView shabbatTimeText, clockShabbatTimeText, clockHolidayText;
    private OffsetDateTime shabbatCandlesTime = null;
    private OffsetDateTime shabbatHavdalahTime = null;
    private String shabbatEventName = "שבת";

    private AuthManager authManager;
    private String accessToken;
    private boolean isPlaying;
    private long lastAnchorSyncRealtime = 0L;
    private boolean lastAnchorIsPlaying = false;
    private int progressMs, durationMs;
    private long lastProgressTimestamp;
    private long lastPlayTimestamp = 0;
    private String lastBlurredTrackId = "";
    private boolean isSongPaused;
    private volatile String pausedSongTitle = "";
    private volatile String pausedSongArtist = "";
    private boolean isAuthorizing = false;
    private boolean isSpotifyUpdateEnabled = true;
    private boolean isLyricsAnimationEnabled = true;
    private MaterialButton btnToggleUpdates, btnToggleUpdatesAOD;
    // btnToggleAnimation and btnMediaSource removed — now controlled via SettingsActivity
    private String mediaSource = "auto";
    private String jellyfinServerUrl = Constants.DEFAULT_JELLYFIN_URL;
    private String jellyfinApiKey = Constants.DEFAULT_JELLYFIN_API_KEY;
    private String jellyfinClientName = "";
    private String jellyfinActiveSessionId = "";
    private String jellyfinTargetUserName = Constants.DEFAULT_JELLYFIN_TARGET_USER;

    // Auto Mode & Inactivity Tracking Fields
    private String currentAutoEffectiveSource = "spotify";
    private final Object autoModeLock = new Object();
    private boolean spotifyChecked = false;
    private boolean jellyfinChecked = false;
    private boolean spotifyActive = false;
    private boolean jellyfinActive = false;
    private String tempSpotifyBody = null;
    private String tempJellyfinBody = null;
    private long lastActivePlaybackTimestamp = System.currentTimeMillis();

    private final OkHttpClient http = NetworkClient.getAuthInstance();
    private final Handler handler = new Handler(Looper.getMainLooper());

    private final Runnable songUpdater = this::updateSong;
    private final Runnable progressUpdater = this::updateProgress;
    private final Runnable clockTimeUpdater = this::updateClockTime;
    private final Runnable shabbatUpdater = this::updateShabbatTime;
    private View newMainContent, oldMainContent;
    private View newAlbumFrame, oldAlbumFrame, newSongInfoContainer;
    private ImageView newAlbumArt;
    private ProgressBar newLinearProgressBar;
    private View accentGlow;
    private android.widget.ImageView posterCover;
    private boolean posterOn = false;
    private boolean coverDriftOn = true;
    private android.animation.ObjectAnimator coverDrift;
    private float glowTargetAlpha = -1f;
    private boolean glowOn = true;
    private boolean panelWanted = true;
    private GlassEdge lyricsEdge;
    private boolean edgesAttached = false;
    private boolean journeyOn = true;
    private int[] coverColors;
    private int journeyStep = -1;
    private long lastJourneyAt = 0L;
    private int glowStrengthPct = 100;
    private int momentHoldMs = 1900;
    private int panelStrengthPct = 8;
    private int posterWidthPct = 55;
    private final Runnable visualTick = new Runnable() {
        @Override public void run() {
            updateChorusGlow();
            syncCoverDrift();
            updateColorJourney();
            long now = android.os.SystemClock.elapsedRealtime();
            if (now - lastLockCheck > 20_000L) { lastLockCheck = now; holdScreenOn(); }
            if (activityResumed) handler.postDelayed(this, 500);
        }
    };
    private android.widget.ImageView coverReflection;
    private View songMoment;
    private TextView songMomentTitle, songMomentArtist;
    private boolean reflectionOn = true, momentOn = true;
    private long lastMomentAt = 0L;
    private final Runnable momentHide = this::hideSongMoment;
    private String lastCoverAnimated = "";
    private android.animation.ValueAnimator glowAnimator;
    private int glowColor = 0;
    private int glowColor2 = 0;
    private TextView newSongTitle, newArtistName, newGreetingText, newWeatherText, newTimeDisplayStart, newTimeDisplayEnd, newVolumeText;
    private ImageView newWeatherIcon;
    private TextView newClockHour, newClockMinute;
    private MaterialButton newBtnPlayPause, newBtnNext, newBtnPrev, newBtnVolUp, newBtnVolDown;
    private MaterialButton newBtnSettings, btnSettings, btnSettingsAOD;
    private MaterialButton newBtnLight, newBtnProjectMode, newBtnToggleUpdates;
    private androidx.compose.ui.platform.ComposeView newLyricsComposeView;
    private View newHeaderContainer, newSidebarTopGroup, newVerticalClock, newLyricsContainer, newPlaybackControls;
    private String currentHomeStyle = SettingsActivity.STYLE_NEW;

    private LinearLayout headerContainer, lightControlContainer, verticalClock, songInfoRow;
    private TextView volumeTextViewContainer; // This is the TextView with the id volumeText
    private ValueAnimator progressAnimator;

    private int currentVolume = -1;
    private long lastVolumeUpdateTime = 0;
    private boolean isVolUpPressed = false;
    private boolean isVolDownPressed = false;

    private AodBurnInController aodController;
    private String currentAlbumName = "";
    private String currentIsrc = "";
    private String cachedNextTrackId = "";
    private long lastQueueFetchTime = 0L;
    private int consecutivePlaybackFailures = 0;
    private int autoSpotifyFailures = 0;

    // Cached SharedPreferences values — refreshed in onResume() to avoid disk reads on hot paths.
    private boolean cachedAodShowSong = true;
    // Guards updateProgressDisplay against spurious View invalidations when nothing changed.
    private int lastRenderedProgress = -1;
    private String lastRenderedTimeStr = null;
    // Guards updateSourceTheme against spurious View invalidations — avoids 12+ setTextColor/
    // setIconTint/mutate calls every 5s when the theme color hasn't actually changed.
    private int lastAppliedThemeColor = -1;
    private String lastAppliedSource = null;

    private final Runnable volumeUpdater = new Runnable() {
        @Override
        public void run() {
            if (isVolUpPressed) {
                adjustVolume(true);
                handler.postDelayed(this, VOLUME_REPEAT_INTERVAL);
            } else if (isVolDownPressed) {
                adjustVolume(false);
                handler.postDelayed(this, VOLUME_REPEAT_INTERVAL);
            }
        }
    };

    private final String LIGHT_WEBHOOK_URL = Constants.DEFAULT_LIGHT_WEBHOOK_URL;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // Keep screen awake and show over the system keyguard/lockscreen.
        // FLAG_DISMISS_KEYGUARD + FLAG_SHOW_WHEN_LOCKED prevent the screen from
        // going to the lock-screen on idle, app-crash, or Android's own keyguard timeout.
        getWindow().addFlags(
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD
                | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
            android.app.KeyguardManager km = (android.app.KeyguardManager) getSystemService(KEYGUARD_SERVICE);
            if (km != null) km.requestDismissKeyguard(this, null);
        }

        // Global crash handler: restart the app instead of dying to the lockscreen.
        // Without this, any uncaught exception drops the tablet to the system lock screen.
        Thread.setDefaultUncaughtExceptionHandler((thread, ex) -> {
            android.util.Log.e(TAG, "Uncaught exception — restarting app", ex);
            // Keep the trace for the debug page: this handler replaces the one that normally saves it.
            CrashReporter.record(getApplicationContext(), thread, ex);
            android.content.Intent intent = new android.content.Intent(getApplicationContext(), MainActivity.class);
            intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK | android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK);
            android.app.PendingIntent pendingIntent = android.app.PendingIntent.getActivity(
                    getApplicationContext(), 0, intent,
                    android.app.PendingIntent.FLAG_ONE_SHOT | android.app.PendingIntent.FLAG_IMMUTABLE);
            android.app.AlarmManager am = (android.app.AlarmManager) getSystemService(ALARM_SERVICE);
            if (am != null) {
                am.set(android.app.AlarmManager.ELAPSED_REALTIME,
                        android.os.SystemClock.elapsedRealtime() + 600, pendingIntent);
            }
            android.os.Process.killProcess(android.os.Process.myPid());
            System.exit(1);
        });

        enableFullScreenMode();
        setContentView(R.layout.activity_main);
        if (getSupportActionBar() != null) {
            getSupportActionBar().hide();
        }
        DebugLog.i(TAG, "onCreate: Initializing Spotify Tablet Dashboard");
        StatusBanner.attach(this);
        AppStatus.startNetworkWatch(this);

        authManager = new AuthManager(this);
        com.almog.spotifytablet.lyrics.repository.LyricsRepository.setDefaultDiskCacheDir(getCacheDir());
        lyricsViewModel = new androidx.lifecycle.ViewModelProvider(this).get(com.almog.spotifytablet.lyrics.viewmodel.LyricsViewModel.class);
        initViews();

        activityIo.execute(() -> {
            SharedPreferences prefs = getSharedPreferences("SpotifyPrefs", MODE_PRIVATE);
            currentVolume = prefs.getInt("last_volume", 50);
            isSpotifyUpdateEnabled = prefs.getBoolean("spotify_updates_enabled", true);
            mediaSource = prefs.getString("media_source", "auto");
            jellyfinServerUrl = prefs.getString(Constants.PREF_KEY_JELLYFIN_SERVER_URL, Constants.DEFAULT_JELLYFIN_URL);
            jellyfinApiKey = prefs.getString(Constants.PREF_KEY_JELLYFIN_API_KEY, Constants.DEFAULT_JELLYFIN_API_KEY);
            jellyfinClientName = prefs.getString(Constants.PREF_KEY_JELLYFIN_CLIENT_NAME, "");
            jellyfinTargetUserName = prefs.getString(Constants.PREF_KEY_JELLYFIN_TARGET_USER, Constants.DEFAULT_JELLYFIN_TARGET_USER);

            runOnUiThread(() -> {
                if (isDestroyed()) return;
                if (accessToken != null) TokenProvider.setToken(accessToken);
                syncToggleUI();
                updateVolumeUI();
                updateSourceTheme(mediaSource);
            });
        });

        handler.postDelayed(() -> {
            handler.post(clockTimeUpdater);
            if ("spotify".equals(mediaSource) || "auto".equals(mediaSource)) {
                if (!isAuthorizing) initAuthFlow();
            } else {
                startPlaybackUpdates();
            }
        }, 1000);
    }

    private void toggleLightHA() {
        Button btnLight = findViewById(R.id.btnLight);
        if (btnLight != null) {
            btnLight.animate().scaleX(1.2f).scaleY(1.2f).setDuration(100).withEndAction(() -> {
                btnLight.animate().scaleX(1f).scaleY(1f).setDuration(100).start();
            }).start();
        }
        Button btnLightAOD = findViewById(R.id.btnLightAOD);
        if (btnLightAOD != null) {
            btnLightAOD.animate().scaleX(1.2f).scaleY(1.2f).setDuration(100).withEndAction(() -> {
                btnLightAOD.animate().scaleX(1f).scaleY(1f).setDuration(100).start();
            }).start();
        }
        SharedPreferences prefs = getSharedPreferences("SpotifyPrefs", MODE_PRIVATE);
        String haToken = prefs.getString("ha_token", "");
        if (!haToken.isEmpty()) {
            String haUrl = prefs.getString("ha_url", Constants.DEFAULT_HA_URL);
            String url = haUrl + "/api/services/light/toggle";
            
            JSONObject payload = new JSONObject();
            try {
                JSONArray entities = new JSONArray();
                entities.put("light.lmvg_1");
                entities.put("light.lmvg_2");
                payload.put("entity_id", entities);
            } catch (Exception e) {
                e.printStackTrace();
            }
            
            RequestBody body = RequestBody.create(
                    okhttp3.MediaType.parse("application/json; charset=utf-8"),
                    payload.toString()
            );
            
            Request request = new Request.Builder()
                    .url(url)
                    .addHeader("Authorization", "Bearer " + haToken)
                    .post(body)
                    .build();
                    
            http.newCall(request).enqueue(new Callback() {
                @Override public void onFailure(@NonNull Call call, @NonNull IOException e) {
                    DebugLog.e("HomeAssistant", "HA Toggle Service call failed: " + e.getMessage());
                    runOnUiThread(() -> Toast.makeText(MainActivity.this, "HA Service Error", Toast.LENGTH_SHORT).show());
                }
                @Override public void onResponse(@NonNull Call call, @NonNull Response response) throws IOException {
        try {
                    DebugLog.d("HomeAssistant", "HA Toggle Service call response code: " + response.code());
                    
                } finally {
            if (response != null) response.close();
        }
    }
            });
            return;
        }

        DebugLog.d("HomeAssistant", "Button clicked, sending request to: " + LIGHT_WEBHOOK_URL);

        Request request = new Request.Builder()
                .url(LIGHT_WEBHOOK_URL)
                .post(RequestBody.create(new byte[0]))
                .build();

        http.newCall(request).enqueue(new Callback() {
            @Override public void onFailure(@NonNull Call call, @NonNull IOException e) {
                DebugLog.e("HomeAssistant", "Network Fail: " + e.getMessage());
                runOnUiThread(() -> Toast.makeText(MainActivity.this, "Network Error", Toast.LENGTH_SHORT).show());
            }
            @Override public void onResponse(@NonNull Call call, @NonNull Response response) throws IOException {
        try {
                DebugLog.d("HomeAssistant", "Response Code: " + response.code());
                
            } finally {
            if (response != null) response.close();
        }
    }
        });
    }



    private void launchProjectMode() {
        Intent intent = new Intent(this, ProjectModeActivity.class);
        if (accessToken != null) {
            intent.putExtra("spotify_token", accessToken);
        }
        startActivity(intent);
    }

    private void adjustVolume(boolean up) {
        lastVolumeUpdateTime = System.currentTimeMillis();
        if (currentVolume == -1) currentVolume = 50;

        int step = getSharedPreferences(Constants.PREF_NAME, MODE_PRIVATE)
                .getInt(Constants.PREF_KEY_VOLUME_STEP, Constants.VOLUME_STEP);
        currentVolume = up ? Math.min(currentVolume + step, 100) : Math.max(currentVolume - step, 0);

        updateVolumeUI();

        getSharedPreferences("SpotifyPrefs", MODE_PRIVATE)
                .edit()
                .putInt("last_volume", currentVolume)
                .apply();

        String activeSource = "auto".equals(mediaSource) ? currentAutoEffectiveSource : mediaSource;
        if ("spotify".equals(activeSource)) {
            if (accessToken == null) return;
            Request request = new Request.Builder()
                    .url("https://api.spotify.com/v1/me/player/volume?volume_percent=" + currentVolume)
                    .addHeader("Authorization", "Bearer " + accessToken)
                    .put(RequestBody.create(new byte[0]))
                    .build();

            http.newCall(request).enqueue(new Callback() {
                @Override
                public void onFailure(@NonNull Call call, @NonNull IOException e) {
                    DebugLog.e(TAG, "Failed to adjust volume: " + e.getMessage());
                }

                @Override
                public void onResponse(@NonNull Call call, @NonNull Response response) throws IOException {
        try {
                    
                } finally {
            if (response != null) response.close();
        }
    }
            });
        } else {
            // ✅ JELLYFIN DUAL-PIPELINE TUNNEL (FIXED SYNTAX TYPO)

            // OPTIONAL HOME ASSISTANT WEBHOOK BACKUP:
            // If your Jellyfin player is completely uncooperative, you can uncomment these lines
            // to send the volume adjustments to your Home Assistant server instead!
        /*
        String haUrl = up ? "http://192.168.1.x:8123/api/webhook/volume_up"
                          : "http://192.168.1.x:8123/api/webhook/volume_down";
        Request haRequest = new Request.Builder().url(haUrl).post(RequestBody.create(new byte[0])).build();
        http.newCall(haRequest).enqueue(new Callback() {
            @Override public void onFailure(@NonNull Call c, @NonNull IOException e) {}
            @Override public void onResponse(@NonNull Call c, @NonNull Response r) throws IOException {
        try {  } finally {
            if (r != null) r.close();
        }
    }
        });
        */

            if (jellyfinActiveSessionId == null || jellyfinActiveSessionId.isEmpty()) return;

            String rawUrl = jellyfinServerUrl;
            if (rawUrl.endsWith("/")) {
                rawUrl = rawUrl.substring(0, rawUrl.length() - 1);
            }

            // --- PIPELINE 1: DIRECT SOCKET COMMAND LAYER ---
            // --- PIPELINE 1: DIRECT SOCKET COMMAND LAYER ---
            String commandUrl = rawUrl + "/Sessions/" + jellyfinActiveSessionId + "/Command";
            JSONObject jsonPayload = new JSONObject();
            try {
                JSONObject commandArgs = new JSONObject();
                commandArgs.put("Volume", String.valueOf(currentVolume));
                jsonPayload.put("Name", "SetVolume");
                jsonPayload.put("Arguments", commandArgs);
            } catch (JSONException e) {
                DebugLog.e("Jellyfin", "JSON composition failed: " + e.getMessage());
            }

            RequestBody jsonBody = RequestBody.create(Constants.JSON_MEDIA_TYPE, jsonPayload.toString());

            Request commandRequest = new Request.Builder()
                    .url(commandUrl)
                    .addHeader("Authorization", "MediaBrowser Token=\"" + jellyfinApiKey + "\"")
                    .post(jsonBody)
                    .build();

            http.newCall(commandRequest).enqueue(new Callback() {
                @Override public void onFailure(@NonNull Call c, @NonNull IOException e) {
                    DebugLog.e("Jellyfin", "Volume command failed: " + e.getMessage());
                }
                @Override public void onResponse(@NonNull Call c, @NonNull Response r) throws IOException {
        try {
                    fetchJellyfinVolume();
                    
                } finally {
            if (r != null) r.close();
        }
    }
            });

            // --- PIPELINE 2: URL PARAMETER FALLBACK LAYER ---
            String fallbackUrl = rawUrl + "/Sessions/" + jellyfinActiveSessionId + "/Playing/Volume"
                    + "?Volume=" + currentVolume
                    + "&volume=" + currentVolume
                    + "&VolumeLevel=" + currentVolume
                    + "&volumeLevel=" + currentVolume;

            RequestBody genericFormBody = RequestBody.create(Constants.FORM_MEDIA_TYPE,
                    "Volume=" + currentVolume + "&VolumeLevel=" + currentVolume);

            Request fallbackRequest = new Request.Builder()
                    .url(fallbackUrl)
                    .addHeader("Authorization", "MediaBrowser Token=\"" + jellyfinApiKey + "\"")
                    .post(genericFormBody)
                    .build();

            http.newCall(fallbackRequest).enqueue(new Callback() {
                @Override
                public void onFailure(@NonNull Call call, @NonNull IOException e) {
                    DebugLog.e("Jellyfin", "Fallback volume network path failed");
                }
                @Override
                public void onResponse(@NonNull Call call, @NonNull Response response) throws IOException {
        try {
                    
                } finally {
            if (response != null) response.close();
        }
    }
            });
        }
    }

    // ✅ BACKEND CONTROL CHANNEL FALLBACK
// ---------- NEW: Fetch current volume from Jellyfin ----------
private void fetchJellyfinVolume() {
    if (jellyfinActiveSessionId == null || jellyfinActiveSessionId.isEmpty()) return;
    String rawUrl = jellyfinServerUrl;
    if (rawUrl.endsWith("/")) {
        rawUrl = rawUrl.substring(0, rawUrl.length() - 1);
    }
    String url = rawUrl + "/Sessions?Id=" + jellyfinActiveSessionId;
    Request request = new Request.Builder()
            .url(url)
            .addHeader("Authorization", "MediaBrowser Token=\"" + jellyfinApiKey + "\"")
            .get()
            .build();
    http.newCall(request).enqueue(new Callback() {
        @Override
        public void onFailure(@NonNull Call call, @NonNull IOException e) {
            DebugLog.e(TAG, "Failed to fetch Jellyfin volume: " + e.getMessage());
        }

        @Override
        public void onResponse(@NonNull Call call, @NonNull Response response) throws IOException {
            try {
                String body = response.body().string();
                JSONArray sessions = new JSONArray(body);
                if (sessions.length() > 0) {
                    JSONObject session = sessions.getJSONObject(0);
                    if (session.has("PlayState")) {
                        JSONObject playState = session.getJSONObject("PlayState");
                        if (playState.has("VolumeLevel")) {
                            int vol = playState.getInt("VolumeLevel");
                            if (System.currentTimeMillis() - lastVolumeUpdateTime > 3000) {
                                currentVolume = vol;
                                runOnUiThread(() -> updateVolumeUI());
                            }
                        }
                    }
                }
            } catch (Exception ex) {
                DebugLog.e(TAG, "Error parsing volume response: " + ex.getMessage());
            } finally {
                response.close();
            }
        }
    });
}

    private void executeVolumeFallbackCommand(String baseUrl) {
        String commandUrl = baseUrl + "/Sessions/" + jellyfinActiveSessionId + "/Command";

        JSONObject jsonPayload = new JSONObject();
        try {
            JSONObject args = new JSONObject();
            args.put("Volume", String.valueOf(currentVolume));

            jsonPayload.put("Name", "SetVolume");
            jsonPayload.put("Arguments", args);
        } catch (JSONException e) {
            DebugLog.e("Jellyfin", "Fallback payload construction error");
        }

        RequestBody body = RequestBody.create(
                okhttp3.MediaType.parse("application/json; charset=utf-8"),
                jsonPayload.toString()
        );

        Request request = new Request.Builder()
                .url(commandUrl)
                .addHeader("Authorization", "MediaBrowser Token=\"" + jellyfinApiKey + "\"")
                .post(body)
                .build();

        http.newCall(request).enqueue(new Callback() {
            @Override public void onFailure(@NonNull Call c, @NonNull IOException e) {}
            @Override public void onResponse(@NonNull Call c, @NonNull Response r) throws IOException {
        try {  } finally {
            if (r != null) r.close();
        }
    }
        });
    }


    private void updateVolumeUI() {
        if (volumeText != null) {
            volumeText.setText(currentVolume + "%");
        }
        if (newVolumeText != null) {
            newVolumeText.setText(currentVolume + "%");
        }
    }

    private void applyHomeScreenStyle() {
        SharedPreferences prefs = getSharedPreferences(Constants.PREF_NAME, MODE_PRIVATE);
        currentHomeStyle = prefs.getString(SettingsActivity.PREF_HOME_STYLE, SettingsActivity.STYLE_NEW);

        if (SettingsActivity.STYLE_OLD.equals(currentHomeStyle)) {
            if (newMainContent != null) newMainContent.setVisibility(View.GONE);
            if (oldMainContent != null) oldMainContent.setVisibility(View.VISIBLE);
        } else {
            if (oldMainContent != null) oldMainContent.setVisibility(View.GONE);
            if (newMainContent != null) newMainContent.setVisibility(View.VISIBLE);
        }
        // Poster layout: the Modern layout with the cover as a big faded poster on the left instead of the square cover.
        boolean poster = SettingsActivity.STYLE_POSTER.equals(currentHomeStyle);
        if (poster != posterOn) {
            posterOn = poster;
            if (posterCover != null) posterCover.setVisibility(poster ? View.VISIBLE : View.GONE);
            setAlbumFrameVisibility(poster ? View.INVISIBLE : View.VISIBLE);
            lastBlurredTrackId = ""; // the next update loads the cover into the poster
        }
        // Only the visible layout's lyrics view should compose (the hidden one wasted CPU/battery).
        boolean oldStyle = SettingsActivity.STYLE_OLD.equals(currentHomeStyle);
        com.almog.spotifytablet.lyrics.bridge.LyricsComposeBridge.setActive(lyricsComposeView, oldStyle);
        com.almog.spotifytablet.lyrics.bridge.LyricsComposeBridge.setActive(newLyricsComposeView, !oldStyle);
        syncLyricsRendering();
    }

    private void syncLyricsRendering() {
        boolean enabled = !pollingSuspended && (clockOverlay == null || clockOverlay.getVisibility() != View.VISIBLE);
        com.almog.spotifytablet.lyrics.bridge.LyricsComposeBridge.setRenderingEnabled(lyricsComposeView, enabled);
        com.almog.spotifytablet.lyrics.bridge.LyricsComposeBridge.setRenderingEnabled(newLyricsComposeView, enabled);
    }

    private void openSettings() {
        Intent intent = new Intent(this, SettingsActivity.class);
        startActivity(intent);
    }

    private void initViews() {
        newMainContent = findViewById(R.id.newMainContent);
        oldMainContent = findViewById(R.id.oldMainContent);

        // --- New Layout Views ---
        newHeaderContainer = findViewById(R.id.newHeaderContainer);
        newSidebarTopGroup = findViewById(R.id.newSidebarTopGroup);
        newVerticalClock = findViewById(R.id.newVerticalClock);
        newLyricsContainer = findViewById(R.id.newLyricsContainer);
        newPlaybackControls = findViewById(R.id.newPlaybackControls);

        newAlbumFrame = findViewById(R.id.newAlbumFrame);
        newSongInfoContainer = findViewById(R.id.newSongInfoContainer);
        newAlbumArt = findViewById(R.id.newAlbumArt);
        newLinearProgressBar = findViewById(R.id.newLinearProgressBar);
        accentGlow = findViewById(R.id.accentGlow);
        posterCover = findViewById(R.id.posterCover);
        coverReflection = findViewById(R.id.newCoverReflection);
        songMoment = findViewById(R.id.songMoment);
        songMomentTitle = findViewById(R.id.songMomentTitle);
        songMomentArtist = findViewById(R.id.songMomentArtist);
        newSongTitle = findViewById(R.id.newSongTitle);
        newArtistName = findViewById(R.id.newArtistName);
        newGreetingText = findViewById(R.id.newGreetingText);
        newWeatherText = findViewById(R.id.newWeatherText);
        newWeatherIcon = findViewById(R.id.newWeatherIcon);
        newTimeDisplayStart = findViewById(R.id.newTimeDisplayStart);
        newTimeDisplayEnd = findViewById(R.id.newTimeDisplayEnd);
        newTitleAccent = findViewById(R.id.newTitleAccent);
        newClockHour = findViewById(R.id.newClockHour);
        newClockMinute = findViewById(R.id.newClockMinute);

        newBtnPlayPause = findViewById(R.id.newBtnPlayPause);
        newBtnNext = findViewById(R.id.newBtnNext);
        newBtnPrev = findViewById(R.id.newBtnPrev);
        newBtnVolUp = findViewById(R.id.newBtnVolUp);
        newBtnVolDown = findViewById(R.id.newBtnVolDown);
        newVolumeText = findViewById(R.id.newVolumeText);
        newBtnSettings = findViewById(R.id.newBtnSettings);
        newBtnLight = findViewById(R.id.newBtnLight);
        newBtnProjectMode = findViewById(R.id.newBtnProjectMode);
        newBtnToggleUpdates = findViewById(R.id.newBtnToggleUpdates);

        newLyricsComposeView = findViewById(R.id.newLyricsComposeView);
        if (newLyricsComposeView != null && lyricsViewModel != null) {
            com.almog.spotifytablet.lyrics.bridge.LyricsComposeBridge.initLyricsView(
                newLyricsComposeView,
                lyricsViewModel,
                positionMs -> seekToPosition(positionMs)
            );
        }

        // --- Old Layout Views ---
        headerContainer = findViewById(R.id.headerContainer);
        lightControlContainer = findViewById(R.id.lightControlContainer);
        verticalClock = findViewById(R.id.verticalClock);
        songInfoRow = findViewById(R.id.songInfoRow);
        volumeTextViewContainer = findViewById(R.id.volumeText);
        greetingText = findViewById(R.id.greetingText);
        clockGreetingText = findViewById(R.id.clockGreetingText);
        clockTimeText = findViewById(R.id.clockText);
        clockSongText = findViewById(R.id.clockSongText);
        songTitle = findViewById(R.id.songTitle);
        artistName = findViewById(R.id.artistName);
        timeDisplay = findViewById(R.id.timeDisplay);
        volumeText = findViewById(R.id.volumeText);
        clockHourView = findViewById(R.id.clockHour);
        clockMinuteView = findViewById(R.id.clockMinute);
        clockOverlay = findViewById(R.id.clockOverlay);
        clockContent = findViewById(R.id.clockContent);
        backgroundBlur = findViewById(R.id.backgroundBlur);
        backgroundGrain = findViewById(R.id.backgroundGrain);
        if (backgroundGrain != null) backgroundGrain.setBackground(new GrainDrawable());
        oldAlbumFrame = findViewById(R.id.albumFrame);
        albumArt = findViewById(R.id.albumArt);
        progressBar = findViewById(R.id.progressFrameBar);
        btnPlayPause = findViewById(R.id.btnPlayPause);
        btnNext = findViewById(R.id.btnNext);
        btnPrev = findViewById(R.id.btnPrev);
        btnVolUp = findViewById(R.id.btnVolUp);
        btnVolDown = findViewById(R.id.btnVolDown);
        btnSettings = findViewById(R.id.btnSettings);
        weatherText = findViewById(R.id.weatherText);
        clockWeatherText = findViewById(R.id.clockWeatherText);
        weatherIcon = findViewById(R.id.weatherIcon);
        clockWeatherIcon = findViewById(R.id.clockWeatherIcon);
        shabbatTimeText = findViewById(R.id.shabbatTimeText);
        clockShabbatTimeText = findViewById(R.id.clockShabbatTimeText);
        clockHolidayText = findViewById(R.id.clockHolidayText);
        clockQuoteText = findViewById(R.id.clockQuoteText);
        clockEventText = findViewById(R.id.clockEventText);
        newUpNextText = findViewById(R.id.newUpNextText);
        newCenterMediaColumn = findViewById(R.id.newCenterMediaColumn);
        clockDimOverlay = findViewById(R.id.clockDimOverlay);
        com.almog.spotifytablet.lyrics.bridge.LyricsComposeBridge.setNoLyricsListener(noLyrics -> runOnUiThread(() -> {
            noLyricsNow = noLyrics;
            handler.removeCallbacks(applyNoLyricsRunnable);
            if (noLyrics) handler.postDelayed(applyNoLyricsRunnable, 1500); // a new song's lyrics are about to load
            else centerPlayer(false);
        }));
        clockWeatherDivider = findViewById(R.id.clockWeatherDivider);

        lyricsComposeView = findViewById(R.id.lyricsComposeView);
        if (lyricsComposeView != null && lyricsViewModel != null) {
            com.almog.spotifytablet.lyrics.bridge.LyricsComposeBridge.initLyricsView(
                lyricsComposeView,
                lyricsViewModel,
                positionMs -> seekToPosition(positionMs)
            );
        }

        // --- Weather click listeners ---
        if (headerContainer != null) headerContainer.setOnClickListener(v -> launchWeatherActivity());
        if (newHeaderContainer != null) newHeaderContainer.setOnClickListener(v -> launchWeatherActivity());
        View headerClockRow = findViewById(R.id.headerClockRow);
        if (headerClockRow != null) headerClockRow.setOnClickListener(v -> launchWeatherActivity());

        // --- Project Mode listeners ---
        View btnProjectMode = findViewById(R.id.btnProjectMode);
        if (btnProjectMode != null) btnProjectMode.setOnClickListener(v -> launchProjectMode());
        if (newBtnProjectMode != null) newBtnProjectMode.setOnClickListener(v -> launchProjectMode());
        View btnTargetAOD = findViewById(R.id.btnTargetAOD);
        if (btnTargetAOD != null) btnTargetAOD.setOnClickListener(v -> launchProjectMode());

        // --- Settings listeners ---
        btnSettingsAOD = findViewById(R.id.btnSettingsAOD);
        if (newBtnSettings != null) newBtnSettings.setOnClickListener(v -> openSettings());
        if (btnSettings != null) btnSettings.setOnClickListener(v -> openSettings());
        if (btnSettingsAOD != null) btnSettingsAOD.setOnClickListener(v -> openSettings());

        // --- Light listeners ---
        View btnLight = findViewById(R.id.btnLight);
        if (btnLight != null) btnLight.setOnClickListener(v -> toggleLightHA());
        if (newBtnLight != null) newBtnLight.setOnClickListener(v -> toggleLightHA());
        View btnLightAOD = findViewById(R.id.btnLightAOD);
        if (btnLightAOD != null) btnLightAOD.setOnClickListener(v -> toggleLightHA());

        updateGreeting();

        // --- Updates toggle listeners ---
        btnToggleUpdates = findViewById(R.id.btnToggleUpdates);
        btnToggleUpdatesAOD = findViewById(R.id.btnToggleUpdatesAOD);

        View.OnClickListener toggleListener = v -> toggleSpotifyUpdates();
        if (btnToggleUpdates != null) btnToggleUpdates.setOnClickListener(toggleListener);
        if (newBtnToggleUpdates != null) newBtnToggleUpdates.setOnClickListener(toggleListener);
        if (btnToggleUpdatesAOD != null) btnToggleUpdatesAOD.setOnClickListener(toggleListener);

        // --- Animation toggle: controlled via Settings; load pref and apply ---
        isLyricsAnimationEnabled = getSharedPreferences("SpotifyPrefs", MODE_PRIVATE).getBoolean("lyrics_animation_enabled", true);
        if (lyricsViewModel != null) {
            lyricsViewModel.setAnimationEnabled(isLyricsAnimationEnabled);
        }

        // --- AOD Settings button wired in Settings section above ---

        applyHomeScreenStyle();

        aodController = new AodBurnInController(clockContent, btnToggleUpdatesAOD);
        aodController.startToggleMovement();

        clockOverlay.setOnClickListener(v -> togglePlayPause());

        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_FULLSCREEN
        );
    }

    private void launchWeatherActivity() {
        Intent intent = new Intent(this, WeatherActivity.class);
        startActivity(intent);
    }

    @SuppressLint("ClickableViewAccessibility")
    private void startPlaybackUpdates() {
        if (btnPlayPause != null) btnPlayPause.setOnClickListener(v -> togglePlayPause());
        if (newBtnPlayPause != null) newBtnPlayPause.setOnClickListener(v -> togglePlayPause());

        if (btnNext != null) btnNext.setOnClickListener(v -> skipTo("next"));
        if (newBtnNext != null) newBtnNext.setOnClickListener(v -> skipTo("next"));

        if (btnPrev != null) btnPrev.setOnClickListener(v -> skipTo("previous"));
        if (newBtnPrev != null) newBtnPrev.setOnClickListener(v -> skipTo("previous"));

        View.OnTouchListener volUpTouchListener = (v, event) -> {
            if (event.getAction() == MotionEvent.ACTION_DOWN) {
                isVolUpPressed = true;
                handler.post(volumeUpdater);
                return true;
            }
            if (event.getAction() == MotionEvent.ACTION_UP || event.getAction() == MotionEvent.ACTION_CANCEL) {
                isVolUpPressed = false;
                handler.removeCallbacks(volumeUpdater);
                return true;
            }
            return false;
        };

        View.OnTouchListener volDownTouchListener = (v, event) -> {
            if (event.getAction() == MotionEvent.ACTION_DOWN) {
                isVolDownPressed = true;
                handler.post(volumeUpdater);
                return true;
            }
            if (event.getAction() == MotionEvent.ACTION_UP || event.getAction() == MotionEvent.ACTION_CANCEL) {
                isVolDownPressed = false;
                handler.removeCallbacks(volumeUpdater);
                return true;
            }
            return false;
        };

        if (btnVolUp != null) btnVolUp.setOnTouchListener(volUpTouchListener);
        if (newBtnVolUp != null) newBtnVolUp.setOnTouchListener(volUpTouchListener);

        if (btnVolDown != null) btnVolDown.setOnTouchListener(volDownTouchListener);
        if (newBtnVolDown != null) newBtnVolDown.setOnTouchListener(volDownTouchListener);

        handler.postDelayed(songUpdater, 2000);
        handler.post(progressUpdater);
        updateWeather();
        updateShabbatTime();
        updateDailyQuote();
    }

    private void startSpotifyDj() {
        if (accessToken == null) return;

        // Optimistic UI update
        String oldTitle = songTitle.getText().toString();
        String oldArtist = artistName.getText().toString();
        crossfadeText(songTitle, "Starting DJ...");
        crossfadeText(artistName, "");

        // Since the actual AI DJ is blocked via API, and the recommendations endpoint is deprecated,
        // and requesting new scopes for top tracks caused an invalid_scope error for this Client ID,
        // we use a popular Spotify curated DJ-style playlist (Mint - Dance/Electronic Hits) as a fallback.
        
        org.json.JSONObject body = new org.json.JSONObject();
        try {
            // Using Spotify's "Mint" playlist as a simulated DJ mix
            body.put("context_uri", "spotify:playlist:37i9dQZF1DX4dyzvuaRJ0n");
        } catch (org.json.JSONException e) {
            e.printStackTrace();
        }

        okhttp3.Request request = new okhttp3.Request.Builder()
                .url("https://api.spotify.com/v1/me/player/play")
                .addHeader("Authorization", "Bearer " + accessToken)
                .put(okhttp3.RequestBody.create(Constants.JSON_MEDIA_TYPE, body.toString()))
                .build();

        http.newCall(request).enqueue(new okhttp3.Callback() {
            @Override
            public void onFailure(@androidx.annotation.NonNull okhttp3.Call call, @androidx.annotation.NonNull java.io.IOException e) {
                DebugLog.e(TAG, "Failed to start DJ mix: " + e.getMessage());
                runOnUiThread(() -> {
                    Toast.makeText(MainActivity.this, "Failed to start DJ mix", Toast.LENGTH_SHORT).show();
                    crossfadeText(songTitle, oldTitle);
                    crossfadeText(artistName, oldArtist);
                });
            }

            @Override
            public void onResponse(@androidx.annotation.NonNull okhttp3.Call call, @androidx.annotation.NonNull okhttp3.Response response) throws java.io.IOException {
                try {
                    if (response.isSuccessful()) {
                        runOnUiThread(() -> android.widget.Toast.makeText(MainActivity.this, "Started curated DJ mix (Mint)!", android.widget.Toast.LENGTH_LONG).show());
                        handler.removeCallbacks(songUpdater);
                        handler.postDelayed(songUpdater, 1000);
                    } else {
                        String errorBody = response.body() != null ? response.body().string() : "No body";
                        DebugLog.e(TAG, "Failed to start DJ mix: Code " + response.code() + " " + errorBody);
                        runOnUiThread(() -> {
                            Toast.makeText(MainActivity.this, "Error starting DJ mix", Toast.LENGTH_SHORT).show();
                            crossfadeText(songTitle, oldTitle);
                            crossfadeText(artistName, oldArtist);
                        });
                    }
                } finally {
                    if (response != null) response.close();
                }
            }
        });
    }
    private void updateSong() {
        fetchCurrentSong();
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (isPlaying) {
            handler.removeCallbacks(progressUpdater);
            handler.post(progressUpdater);
        }
        // Polling was suspended in onStop (battery); resume it now that we are visible again.
        if (pollingSuspended) {
            pollingSuspended = false;
            syncLyricsRendering();
            handler.post(weatherUpdater);
            handler.removeCallbacks(songUpdater);
            handler.post(songUpdater);
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        handler.removeCallbacks(progressUpdater);
        // Screen off / app hidden: nobody sees the result, so stop polling the servers.
        handler.removeCallbacks(songUpdater);
        pollingSuspended = true;
        syncLyricsRendering();
        handler.removeCallbacks(weatherUpdater);
        if (lyricsViewModel != null) lyricsViewModel.retainPrefetchTracks(java.util.Collections.emptySet());
        synchronized (prefetchedTrackIds) { prefetchedTrackIds.clear(); }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        MemoryLog.setRestartHook(null);
        com.almog.spotifytablet.lyrics.bridge.LyricsComposeBridge.setNoLyricsListener(null);
        activityIo.shutdownNow();
        AppStatus.stopNetworkWatch(this);
        StatusBanner.detach();
        if (aodController != null) {
            aodController.cleanup();
        }
        handler.removeCallbacksAndMessages(null);
        BrowserMedia.stop();
        releaseScreenLock();
    }

    private float playbackSpeed = 1.0f;

    private void updateProgress() {
        if (pollingSuspended || isDestroyed()) return;
        // When the clock overlay is visible we do zero work and do NOT reschedule —
        // showClock(false) will re-post us when it hides the clock.
        if (clockOverlay != null && clockOverlay.getVisibility() == View.VISIBLE) {
            return;
        }
        if (!isPlaying) {
            // Paused but clock hidden: keep timer alive at a lower cadence.
            handler.postDelayed(progressUpdater, 500);
            return;
        }
        if (durationMs > 0) {
            long elapsed = (long) ((System.currentTimeMillis() - lastProgressTimestamp) * playbackSpeed);
            updateProgressDisplay(Math.min(progressMs + (int) elapsed, durationMs));
        }
        handler.postDelayed(progressUpdater, PROGRESS_UPDATE_INTERVAL);
    }

    private void fetchCurrentSong() {
        if (pollingSuspended || isDestroyed()) return;
        if (!isSpotifyUpdateEnabled) {
            DebugLog.d(TAG, "Spotify updates disabled, skipping fetch.");
            handler.removeCallbacks(songUpdater);
            handler.postDelayed(songUpdater, pausedPollInterval);
            return;
        }

        if ("jellyfin".equals(mediaSource)) {
            fetchJellyfinCurrentSong();
            return;
        }

        if ("browser".equals(mediaSource)) {
            parseBrowserState();
            checkInactivityReversion();
            handler.removeCallbacks(songUpdater);
            handler.postDelayed(songUpdater, isPlaying ? Math.min(songPollInterval, 2000) : pausedPollInterval);
            return;
        }

        if ("auto".equals(mediaSource)) {
            fetchAutoCurrentSong();
            return;
        }

        authManager.getAccessToken(new AuthManager.AuthCallback() {
            @Override
            public void onTokenReceived(String token) {
                accessToken = token;
                TokenProvider.setToken(token);
                DebugLog.d(TAG, "fetchCurrentSong: Making request with token...");

                Request request = new Request.Builder()
                        .url("https://api.spotify.com/v1/me/player?additional_types=track,episode")
                        .addHeader("Authorization", "Bearer " + accessToken)
                        .build();

                http.newCall(request).enqueue(new Callback() {
                    @Override public void onFailure(@NonNull Call call, @NonNull IOException e) {
                        consecutivePlaybackFailures++;
                        if (consecutivePlaybackFailures >= 3) {
                            runOnUiThread(() -> showClock(true));
                        }
                        checkInactivityReversion();
                        handler.removeCallbacks(songUpdater);
                        handler.postDelayed(songUpdater, isPlaying ? songPollInterval : pausedPollInterval);
                    }

                    @Override public void onResponse(@NonNull Call call, @NonNull Response response) throws IOException {
        try {
                        if (response.code() == 401) {
                            authManager.clearTokens();
                            
                            runOnUiThread(() -> initAuthFlow());
                            return;
                        }

                        if (response.code() == 429) {
                            String retryAfter = response.header("Retry-After", "60");
                            DebugLog.w(TAG, "fetchCurrentSong: Rate limited! Retrying after " + retryAfter + "s");
                            long waitMs = Long.parseLong(retryAfter) * 1000L;
                            
                            handler.removeCallbacks(songUpdater);
                            handler.postDelayed(songUpdater, waitMs);
                            return;
                        }

                        if (response.code() == 204 || !response.isSuccessful()) {
                            consecutivePlaybackFailures++;
                            if (consecutivePlaybackFailures < 3 && (isPlaying || !pausedSongTitle.isEmpty())) {
                                DebugLog.d(TAG, "fetchCurrentSong: Transient empty/error response (" + response.code() + "), retrying...");
                                checkInactivityReversion();
                                handler.removeCallbacks(songUpdater);
                                handler.postDelayed(songUpdater, songPollInterval);
                                return;
                            }

                            if (response.code() != 204) {
                                DebugLog.d(TAG, "fetchCurrentSong: Request failed (Code " + response.code() + ")");
                            } else if (isPlaying || !pausedSongTitle.isEmpty()) {
                                DebugLog.d(TAG, "fetchCurrentSong: No active playback (204)");
                            }

                            pausedSongTitle = "";
                            pausedSongArtist = "";
                            isSongPaused = false;
                            isPlaying = false;

                            runOnUiThread(() -> {
                                if (clockSongText != null && clockSongText.getVisibility() != View.GONE) {
                                    clockSongText.setText("");
                                    clockSongText.setVisibility(View.GONE);
                                }
                                showClock(true);
                            });
                            
                            checkInactivityReversion();
                            handler.removeCallbacks(songUpdater);
                            handler.postDelayed(songUpdater, pausedPollInterval);
                            return;
                        }

                        parseCurrentSong(response.body().string());
                        
                        checkInactivityReversion();
                        handler.removeCallbacks(songUpdater);
                        handler.postDelayed(songUpdater, isPlaying ? songPollInterval : pausedPollInterval);
                    } finally {
            if (response != null) response.close();
        }
    }
                });
            }

            @Override
            public void onError(String error) {
                handler.removeCallbacks(songUpdater);
                handler.postDelayed(songUpdater, isPlaying ? songPollInterval : pausedPollInterval);
            }
        });
    }

    private void parseCurrentSong(String body) {
        try {
            consecutivePlaybackFailures = 0;
            JSONObject root = new JSONObject(body);

            if (root.has("device") && !root.isNull("device")) {
                JSONObject device = root.getJSONObject("device");
                boolean supportsVolume = device.optBoolean("supports_volume", true);

                runOnUiThread(() -> {
                    int visibility = supportsVolume ? View.VISIBLE : View.GONE;
                    if (btnVolUp != null) btnVolUp.setVisibility(visibility);
                    if (btnVolDown != null) btnVolDown.setVisibility(visibility);
                    if (volumeText != null) volumeText.setVisibility(visibility);
                    if (newBtnVolUp != null) newBtnVolUp.setVisibility(visibility);
                    if (newBtnVolDown != null) newBtnVolDown.setVisibility(visibility);
                    if (newVolumeText != null) newVolumeText.setVisibility(visibility);
                });

                int apiVol = device.optInt("volume_percent", -1);
                if (apiVol != -1) {
                    if (System.currentTimeMillis() - lastVolumeUpdateTime > 3000) {
                        currentVolume = apiVol;
                        runOnUiThread(() -> {
                            updateVolumeUI();
                            getSharedPreferences("SpotifyPrefs", MODE_PRIVATE).edit().putInt("last_volume", currentVolume).apply();
                        });
                    }
                }
            }

            if (root.isNull("item")) {
                return;
            }
            JSONObject item = root.getJSONObject("item");
            String title = item.optString("name", "Unknown Title");
            String artist = "Unknown Artist";
            String img = "";
            String albumName = "";

            String itemType = item.optString("type", root.optString("currently_playing_type", "track"));
            if ("episode".equals(itemType) || item.has("show")) {
                if (item.has("show")) {
                    JSONObject showObj = item.getJSONObject("show");
                    artist = showObj.optString("name", showObj.optString("publisher", "Podcast"));
                    albumName = showObj.optString("name", "");
                } else {
                    artist = item.optString("publisher", "Podcast");
                }

                if (item.has("images") && item.getJSONArray("images").length() > 0) {
                    img = item.getJSONArray("images").getJSONObject(0).optString("url", "");
                } else if (item.has("show") && item.getJSONObject("show").has("images") && item.getJSONObject("show").getJSONArray("images").length() > 0) {
                    img = item.getJSONObject("show").getJSONArray("images").getJSONObject(0).optString("url", "");
                }
            } else {
                if (item.has("artists") && item.getJSONArray("artists").length() > 0) {
                    artist = item.getJSONArray("artists").getJSONObject(0).optString("name", "Unknown Artist");
                }
                if (item.has("album")) {
                    JSONObject albumObj = item.getJSONObject("album");
                    albumName = albumObj.optString("name", "");
                    if (albumObj.has("images") && albumObj.getJSONArray("images").length() > 0) {
                        img = albumObj.getJSONArray("images").getJSONObject(0).optString("url", "");
                    }
                }
            }

            boolean isPodcast = "episode".equals(itemType) || item.has("show");

            String trackId = item.optString("id", "");
            currentAlbumName = albumName;

            // Extract ISRC for exact Musixmatch catalog matching
            String isrc = "";
            if (item.has("external_ids")) {
                isrc = item.getJSONObject("external_ids").optString("isrc", "");
            }
            currentIsrc = isrc;

            durationMs = item.optInt("duration_ms", 0);
            int newProgressMs = root.optInt("progress_ms", 0);
            boolean wasPlaying = isPlaying;
            isPlaying = root.optBoolean("is_playing", false);

            long now = System.currentTimeMillis();
            if (isPlaying && wasPlaying && progressMs > 0) {
                // Calculate expected local position
                long expectedMs = progressMs + (now - lastProgressTimestamp);
                long diff = Math.abs(newProgressMs - expectedMs);
                // Only snap if drift is larger than 1.2s (e.g. user seeked or track changed)
                if (diff > 1200) {
                    progressMs = newProgressMs;
                    lastProgressTimestamp = now;
                }
            } else {
                progressMs = newProgressMs;
                lastProgressTimestamp = now;
            }

            if (!wasPlaying && isPlaying) {
                handler.removeCallbacks(progressUpdater);
                handler.post(progressUpdater);
            }

            isSongPaused = !isPlaying;
            pausedSongTitle = title;
            pausedSongArtist = artist;

            final boolean idChanged = !trackId.equals(lastBlurredTrackId);
            final boolean trackChanged = idChanged && !isSameSongOnScreen(title, artist);
            if (idChanged && !trackChanged) lastBlurredTrackId = trackId;
            if (trackChanged) {
                lastBlurredTrackId = trackId;
                lastSongIdentity = songIdentity(title, artist);
                if (lyricsViewModel != null) {
                    lyricsViewModel.clearLyrics();
                }
                if (!isPodcast) {
                    fetchSyncedLyrics(artist, title, isrc);
                }
                lastQueueFetchTime = 0L;
                fetchNextTrackQueue();
            } else if (isPlaying) {
                fetchNextTrackQueue();
            }

            final String finalArtist = artist;
            final String finalImg = img;
            runOnUiThread(() -> updateUIForSong(title, finalArtist, finalImg, trackChanged));

        } catch (Exception e) {
            DebugLog.e(TAG, "Parse error: " + e.getMessage());
            runOnUiThread(() -> showClock(true));
        }
    }

    private void fetchSyncedLyrics(String artist, String title, String isrc) {
        if (lyricsViewModel == null) return;
        String activeSource = "auto".equals(mediaSource) ? currentAutoEffectiveSource : mediaSource;
        // A page has no Spotify track id: pass none, so the sources match on title and artist.
        String id = "browser".equals(activeSource) ? "" : lastBlurredTrackId;
        lyricsViewModel.loadLyrics(artist, title, currentAlbumName, durationMs, activeSource, id, isrc, jellyfinServerUrl, jellyfinApiKey);
    }

    /** How many songs ahead in the queue get their lyrics fetched early. */
    private int prefetchAhead() {
        int requested = getSharedPreferences(Constants.PREF_NAME, MODE_PRIVATE).getInt("lyrics_prefetch_ahead", 3);
        return PerformancePolicy.prefetchDepth(requested, MemoryLog.isTight(), PowerSettings.coolDownLevel());
    }
    /** Queue songs whose lyrics were already requested, so each is fetched once. */
    private final java.util.LinkedHashSet<String> prefetchedTrackIds = new java.util.LinkedHashSet<>();

    private void fetchNextTrackQueue() {
        if (pollingSuspended || isDestroyed()) return;
        if ("auto".equals(mediaSource) && !"spotify".equals(currentAutoEffectiveSource)) {
            return;
        }
        if ("browser".equals(mediaSource)) return;
        if (prefetchAhead() <= 0) return;
        if (accessToken == null || accessToken.isEmpty()) return;

        long now = System.currentTimeMillis();
        if (now - lastQueueFetchTime < 15000) { // also when the queue is empty: it used to ask on every poll then
            return;
        }
        lastQueueFetchTime = now;

        Request request = new Request.Builder()
                .url("https://api.spotify.com/v1/me/player/queue")
                .addHeader("Authorization", "Bearer " + accessToken)
                .build();

        http.newCall(request).enqueue(new Callback() {
            @Override public void onFailure(@NonNull Call call, @NonNull IOException e) {
                DebugLog.e(TAG, "[LyricsPrefetch] Queue API call failed: " + e.getMessage());
            }

            @Override public void onResponse(@NonNull Call call, @NonNull Response response) throws IOException {
                try {
                    if (response.isSuccessful() && response.body() != null) {
                        JSONObject json = new JSONObject(response.body().string());
                        if (json.has("queue")) {
                            JSONArray queue = json.getJSONArray("queue");
                            if (pollingSuspended || isDestroyed()) return;
                            final java.util.Set<String> queuedIds = new java.util.LinkedHashSet<>();
                            DebugLog.d(TAG, "[LyricsPrefetch] Queue fetched — " + queue.length() + " item(s) ahead");
                            if (queue.length() == 0) runOnUiThread(() -> showUpNext(""));
                            if (queue.length() > 0) {
                                // The next few songs, so skipping or a short song still starts with lyrics ready.
                                int limit = Math.min(queue.length(), prefetchAhead());
                                for (int i = 0; i < limit; i++) {
                                    JSONObject item = queue.getJSONObject(i);
                                    if ("episode".equals(item.optString("type", "")) || item.has("show")) {
                                        DebugLog.d(TAG, "[LyricsPrefetch] Queue item " + i + " is a podcast/episode — skipping");
                                        continue;
                                    }
                                    final String id = item.optString("id", "");
                                    final String title = item.optString("name", "");
                                    final String artist = item.has("artists") && item.getJSONArray("artists").length() > 0
                                            ? item.getJSONArray("artists").getJSONObject(0).optString("name", "") : "";
                                    final int durMs = item.optInt("duration_ms", 0);
                                    final String album = item.has("album")
                                            ? item.getJSONObject("album").optString("name", "") : "";
                                    JSONObject ext = item.optJSONObject("external_ids");
                                    final String isrc = ext != null ? ext.optString("isrc", "") : "";
                                    if (i == 0) {
                                        cachedNextTrackId = id;
                                        final String upNext = title.isEmpty() ? "" : "Up next: " + title + (artist.isEmpty() ? "" : " \u2014 " + artist);
                                        runOnUiThread(() -> showUpNext(upNext));
                                    }
                                    if (id.isEmpty() || title.isEmpty() || artist.isEmpty()) {
                                        DebugLog.w(TAG, "[LyricsPrefetch] Queue item " + i + " missing fields — id='" + id + "' title='" + title + "' artist='" + artist + "'");
                                        continue;
                                    }
                                    queuedIds.add(id);
                                    boolean fresh;
                                    synchronized (prefetchedTrackIds) {
                                        fresh = prefetchedTrackIds.add(id);
                                        while (prefetchedTrackIds.size() > 30) {
                                            java.util.Iterator<String> it = prefetchedTrackIds.iterator();
                                            it.next();
                                            it.remove();
                                        }
                                    }
                                    if (!fresh) continue;
                                    DebugLog.d(TAG, "[LyricsPrefetch] Prefetching #" + (i + 1) + " in queue: \"" + title + "\" by " + artist);
                                    if (lyricsViewModel != null) {
                                        runOnUiThread(() -> {
                                            if (!pollingSuspended && !isDestroyed())
                                                lyricsViewModel.prefetchQueueTrack(artist, title, album, durMs, isrc, id);
                                        });
                                    }
                                }
                            } else {
                                DebugLog.d(TAG, "[LyricsPrefetch] Queue is empty — nothing to prefetch");
                            }
                            synchronized (prefetchedTrackIds) { prefetchedTrackIds.retainAll(queuedIds); }
                            runOnUiThread(() -> {
                                if (lyricsViewModel != null && !isDestroyed())
                                    lyricsViewModel.retainPrefetchTracks(queuedIds);
                            });
                        } else {
                            DebugLog.w(TAG, "[LyricsPrefetch] Queue API response has no 'queue' key — HTTP " + response.code());
                        }
                    } else {
                        DebugLog.w(TAG, "[LyricsPrefetch] Queue API returned HTTP " + response.code());
                    }
                } catch (Exception e) {
                    DebugLog.e(TAG, "Queue fetch error: " + e.getMessage());
                } finally {
                    if (response != null) response.close();
                }
            }
        });
    }

    private void seekToPosition(long positionMs) {
        String activeSource = "auto".equals(mediaSource) ? currentAutoEffectiveSource : mediaSource;
        if ("spotify".equals(activeSource) && accessToken != null && !accessToken.isEmpty()) {
            Request req = new Request.Builder()
                    .url("https://api.spotify.com/v1/me/player/seek?position_ms=" + positionMs)
                    .put(RequestBody.create(new byte[0]))
                    .addHeader("Authorization", "Bearer " + accessToken)
                    .build();
            http.newCall(req).enqueue(new Callback() {
                @Override public void onFailure(@NonNull Call call, @NonNull IOException e) {}
                @Override public void onResponse(@NonNull Call call, @NonNull Response response) {
                    if (response != null) response.close();
                }
            });
        }
    }

    private void updateProgressDisplay(int ms) {
        if (clockOverlay.isShown()) return;

        int targetProgress = durationMs > 0 ? (int) ((long) ms * 1000 / durationMs) : 0;
        // Only push to Views when the progress value has actually changed — avoids
        // ~20 spurious ProgressBar.setProgress + TextView.setText invalidations per second.
        if (targetProgress != lastRenderedProgress) {
            lastRenderedProgress = targetProgress;
            if (progressBar != null) progressBar.setProgress(targetProgress);
            if (newLinearProgressBar != null) newLinearProgressBar.setProgress(targetProgress);
        }

        // Time strings: only recompute and set when the second boundary is crossed.
        String currentTimeStr = formatTime(ms);
        if (!currentTimeStr.equals(lastRenderedTimeStr)) {
            lastRenderedTimeStr = currentTimeStr;
            String endStr = formatTime(durationMs);
            if (timeDisplay != null) timeDisplay.setText(currentTimeStr + " / " + endStr);
            if (newTimeDisplayStart != null) newTimeDisplayStart.setText(currentTimeStr);
            if (newTimeDisplayEnd != null) newTimeDisplayEnd.setText(endStr);
            updateTimeEnding(ms, false);
        }

        if (lyricsViewModel != null) {
            long nowRt = android.os.SystemClock.elapsedRealtime();
            boolean playingChanged = isPlaying != lastAnchorIsPlaying;
            // Sync immediately on play/pause transitions; otherwise only every 2000ms
            // for drift correction. Compose free-runs accurately from the anchor via
            // withFrameNanos — 2s sync interval is plenty and cuts PlaybackAnchor +
            // LyricsUiState copy() allocations from ~2/sec to ~0.5/sec.
            if (playingChanged || (nowRt - lastAnchorSyncRealtime) >= 2000L) {
                // Settings → Lyrics timing: a positive offset shows lyrics earlier, a negative one later.
                long lyricsOffset = getSharedPreferences(Constants.PREF_NAME, MODE_PRIVATE).getInt("lyrics_offset_ms", 0);
                lyricsViewModel.setPlaybackAnchor(ms + lyricsOffset, isPlaying, playbackSpeed);
                lastAnchorSyncRealtime = nowRt;
                lastAnchorIsPlaying = isPlaying;
            }
        }
    }

    private void toggleLyricsAnimation() {
        isLyricsAnimationEnabled = !isLyricsAnimationEnabled;
        getSharedPreferences("SpotifyPrefs", MODE_PRIVATE).edit().putBoolean("lyrics_animation_enabled", isLyricsAnimationEnabled).apply();
        if (lyricsViewModel != null) {
            lyricsViewModel.setAnimationEnabled(isLyricsAnimationEnabled);
        }
        syncAnimationToggleUI();
        DebugLog.d(TAG, "Word-by-word lyrics mode toggled: " + isLyricsAnimationEnabled);
    }

    private void syncAnimationToggleUI() {
        // Animation toggle is now managed exclusively through SettingsActivity.
        // No UI buttons remain to sync.
    }

    private final Runnable weatherUpdater = this::updateWeather;
    private final java.util.concurrent.atomic.AtomicBoolean weatherInFlight =
            new java.util.concurrent.atomic.AtomicBoolean();
    private void scheduleWeather(long delayMs) {
        handler.removeCallbacks(weatherUpdater);
        if (!pollingSuspended && !isDestroyed()) handler.postDelayed(weatherUpdater, delayMs);
    }

    private void updateWeather() {
        if (pollingSuspended || isDestroyed() || !weatherInFlight.compareAndSet(false, true)) return;
        handler.removeCallbacks(weatherUpdater);
        String url = "https://api.weatherapi.com/v1/current.json?key=" + WEATHER_API_KEY + "&q=" + CITY + "&aqi=no";
        Request request = new Request.Builder()
                .url(url)
                .header("Cache-Control", "no-cache")
                .header("Pragma", "no-cache")
                .build();

        http.newCall(request).enqueue(new Callback() {
            @Override
            public void onResponse(@NonNull Call call, @NonNull Response response) throws IOException {
        try {
                final String responseData = response.body() != null ? response.body().string() : null;
                

                if (response.isSuccessful() && responseData != null) {
                    try {
                        JSONObject json = new JSONObject(responseData);
                        JSONObject current = json.getJSONObject("current");

                        double temp = current.getDouble("temp_c");
                        JSONObject condition = current.getJSONObject("condition");
                        String desc = condition.getString("text");

                        switch (desc.toLowerCase(Locale.ROOT)) {
                            case "clear":
                            case "sunny":
                                desc = "בהיר";
                                break;
                            case "partly cloudy":
                            case "partlycloudy":
                                desc = "חלקית מעונן";
                                break;
                            case "cloudy":
                                desc = "מעונן";
                                break;
                            case "mist":
                                desc = "ערפל";
                                break;
                            case "rain":
                                desc = "גשם";
                                break;
                            case "snow":
                                desc = "שלג";
                                break;
                            default:
                                // leave as is for unknown conditions
                                break;
                        }

                        String iconUrl = "https:" + condition.getString("icon");

                        // FIX: Create an effectively final copy of the translated text for the lambda
                        final String finalDesc = desc;

                        runOnUiThread(() -> {
                            if (isDestroyed()) return;
                            // Using finalDesc here fixes the compilation error
                            String weatherString = "|   "+ finalDesc + "  •  " +Math.round(temp)  +  "°"  ;
                            String shortWeatherString = Math.round(temp) + "°C • " + finalDesc;
                            if (weatherText != null) weatherText.setText(weatherString);
                            if (newWeatherText != null) newWeatherText.setText(shortWeatherString);
                            if (clockWeatherText != null) clockWeatherText.setText(weatherString);
                            if (weatherIcon != null) {
                                Glide.with(glideContext()).load(iconUrl).into(weatherIcon);
                            }
                            if (newWeatherIcon != null) {
                                Glide.with(glideContext()).load(iconUrl).into(newWeatherIcon);
                            }
                            if (clockWeatherIcon != null) {
                                Glide.with(glideContext()).load(iconUrl).into(clockWeatherIcon);
                            }
                        });

                        scheduleWeather(900000L);

                    } catch (Exception e) {
                        scheduleWeather(60000L);
                    }
                }
            } finally {
            weatherInFlight.set(false);
            if (!response.isSuccessful()) scheduleWeather(60000L);
            if (response != null) response.close();
        }
    }

            @Override
            public void onFailure(@NonNull Call call, @NonNull IOException e) {
                weatherInFlight.set(false);
                scheduleWeather(20000L);
            }
        });
    }

    private void updateShabbatTime() {
        String url = Constants.SHABBAT_API_URL;
        Request request = new Request.Builder().url(url).build();

        http.newCall(request).enqueue(new Callback() {
            @Override
            public void onResponse(@NonNull Call call, @NonNull Response response) throws IOException {
        try {
                if (response.isSuccessful() && response.body() != null) {
                    try {
                        String body = response.body().string();
                        JSONObject json = new JSONObject(body);
                        JSONArray items = json.getJSONArray("items");

                        OffsetDateTime now = OffsetDateTime.now();

                        // Build ordered list of candle-lighting and havdalah times
                        // For multi-day holidays (Shavuot, Pesach, Sukkot), there may be
                        // multiple candle-lightings before a single havdalah.
                        // We need to find the FIRST candle-lighting whose final havdalah
                        // is still in the future.
                        OffsetDateTime firstCandlesTime = null;
                        JSONObject firstCandlesObj = null;
                        OffsetDateTime finalHavdalahTime = null;
                        JSONObject finalHavdalahObj = null;

                        // Step 1: Find the havdalah that is still in the future
                        for (int i = 0; i < items.length(); i++) {
                            JSONObject item = items.getJSONObject(i);
                            if ("havdalah".equals(item.optString("category"))) {
                                OffsetDateTime hTime = OffsetDateTime.parse(item.getString("date"));
                                if (hTime.isAfter(now)) {
                                    finalHavdalahTime = hTime;
                                    finalHavdalahObj = item;
                                    // Step 2: Walk backward to find the FIRST candle-lighting
                                    // in the consecutive chain leading to this havdalah
                                    for (int j = i - 1; j >= 0; j--) {
                                        JSONObject prev = items.getJSONObject(j);
                                        if ("candles".equals(prev.optString("category"))) {
                                            firstCandlesTime = OffsetDateTime.parse(prev.getString("date"));
                                            firstCandlesObj = prev;
                                            // Keep going backward — there may be earlier
                                            // candle-lightings for multi-day holidays
                                        } else if ("havdalah".equals(prev.optString("category"))) {
                                            // Hit a previous havdalah — stop, the chain starts
                                            // after this previous havdalah
                                            break;
                                        }
                                    }
                                    break;
                                }
                            }
                        }

                        // Fallback: if no havdalah found, look for the next candle-lighting
                        if (finalHavdalahObj == null) {
                            for (int i = 0; i < items.length(); i++) {
                                JSONObject item = items.getJSONObject(i);
                                if ("candles".equals(item.optString("category"))) {
                                    OffsetDateTime cTime = OffsetDateTime.parse(item.getString("date"));
                                    if (cTime.isAfter(now)) {
                                        firstCandlesTime = cTime;
                                        firstCandlesObj = item;
                                        // Find the havdalah after it
                                        for (int j = i + 1; j < items.length(); j++) {
                                            JSONObject next = items.getJSONObject(j);
                                            if ("havdalah".equals(next.optString("category"))) {
                                                finalHavdalahTime = OffsetDateTime.parse(next.getString("date"));
                                                finalHavdalahObj = next;
                                                break;
                                            }
                                        }
                                        break;
                                    }
                                }
                            }
                        }

                        String timeStr = "";
                        if (firstCandlesObj != null && finalHavdalahObj != null) {
                            shabbatCandlesTime = firstCandlesTime;
                            shabbatHavdalahTime = finalHavdalahTime;

                            // Determine event name from nearby holiday items
                            String eventName = "שבת";
                            // Check all candle-lighting memos and holiday items in range
                            for (int i = 0; i < items.length(); i++) {
                                JSONObject item = items.getJSONObject(i);
                                String cat = item.optString("category", "");
                                if ("holiday".equals(cat)) {
                                    String subcat = item.optString("subcat", "");
                                    if ("major".equals(subcat)) {
                                        // Check if this holiday falls within our candles→havdalah window
                                        String dateStr = item.optString("date", "");
                                        if (dateStr.length() == 10) {
                                            // Date-only (e.g. "2026-05-22")
                                            java.time.LocalDate holidayDate = java.time.LocalDate.parse(dateStr);
                                            java.time.LocalDate candlesDate = firstCandlesTime.toLocalDate();
                                            java.time.LocalDate havdalahDate = finalHavdalahTime.toLocalDate();
                                            if (!holidayDate.isBefore(candlesDate) && !holidayDate.isAfter(havdalahDate)) {
                                                String hebrewName = item.optString("hebrew", "");
                                                // Use the holiday name, but skip "Erev" prefix items
                                                if (!hebrewName.isEmpty() && !hebrewName.startsWith("ערב")) {
                                                    eventName = hebrewName;
                                                    break;
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            shabbatEventName = eventName;

                        }
                        updateShabbatDisplay();

                    } catch (Exception e) {
                        DebugLog.e(TAG, "Shabbat parse error: " + e.getMessage());
                    }
                }
                
                handler.removeCallbacks(shabbatUpdater);
                handler.postDelayed(shabbatUpdater, 3600000L);
            } finally {
            if (response != null) response.close();
        }
    }

            @Override
            public void onFailure(@NonNull Call call, @NonNull IOException e) {
                handler.removeCallbacks(shabbatUpdater);
                handler.postDelayed(shabbatUpdater, 600000L);
            }
        });
    }

    private String getHebrewDayOfWeek(java.time.DayOfWeek day) {
        switch (day) {
            case SUNDAY: return "יום א'";
            case MONDAY: return "יום ב'";
            case TUESDAY: return "יום ג'";
            case WEDNESDAY: return "יום ד'";
            case THURSDAY: return "יום ה'";
            case FRIDAY: return "יום ו'";
            case SATURDAY: return "שבת";
            default: return "";
        }
    }

    private void updateShabbatDisplay() {
        if (shabbatCandlesTime == null || shabbatHavdalahTime == null) {
            runOnUiThread(() -> {
                if (shabbatTimeText != null) shabbatTimeText.setVisibility(View.GONE);
                if (clockShabbatTimeText != null) clockShabbatTimeText.setVisibility(View.GONE);
            });
            return;
        }

        OffsetDateTime now = OffsetDateTime.now();
        String timeStr = "";
        java.time.format.DateTimeFormatter timeFmt = java.time.format.DateTimeFormatter.ofPattern(ClockFormat.pattern(this));

        if (now.isBefore(shabbatCandlesTime)) {
            // Before candles lighting time
            boolean isShabbat = "שבת".equals(shabbatEventName);
            long daysBefore = java.time.temporal.ChronoUnit.DAYS.between(now.toLocalDate(), shabbatCandlesTime.toLocalDate());

            if (isShabbat) {
                // Show Shabbat only on the day itself
                if (now.toLocalDate().isEqual(shabbatCandlesTime.toLocalDate())) {
                    String timeOnly = shabbatCandlesTime.format(timeFmt);
                    timeStr = "כניסת " + shabbatEventName + ": " + timeOnly;
                }
            } else {
                // Show holiday up to 3 days before
                if (daysBefore <= 3) {
                    String timeOnly = shabbatCandlesTime.format(timeFmt);
                    if (now.toLocalDate().isEqual(shabbatCandlesTime.toLocalDate())) {
                        timeStr = "כניסת " + shabbatEventName + ": " + timeOnly;
                    } else {
                        String dayName = getHebrewDayOfWeek(shabbatCandlesTime.getDayOfWeek());
                        timeStr = "כניסת " + shabbatEventName + " (" + dayName + "): " + timeOnly;
                    }
                }
            }
        } else if (now.isBefore(shabbatHavdalahTime)) {
            // Inside Shabbat/holiday
            String timeOnly = shabbatHavdalahTime.format(timeFmt);
            timeStr = "יציאת " + shabbatEventName + ": " + timeOnly;
        } else {
            // After Havdalah - show exit info for holidays spanning multiple days
            if (!"שבת".equals(shabbatEventName)) {
                // Show day of week and time for holiday exit
                String dayName = getHebrewDayOfWeek(shabbatHavdalahTime.getDayOfWeek());
                String timeOnly = shabbatHavdalahTime.format(timeFmt);
                timeStr = "יציאת " + shabbatEventName + " (" + dayName + "): " + timeOnly;
            } else if (now.isBefore(shabbatHavdalahTime.plusHours(6))) {
                // For Shabbat, show "שבוע טוב" within 6 hours after Havdalah
                timeStr = "שבוע טוב";
            }
        }

        final String finalTime = timeStr;
        runOnUiThread(() -> {
            if (!finalTime.isEmpty()) {
                if (shabbatTimeText != null) {
                    shabbatTimeText.setText(finalTime);
                    shabbatTimeText.setVisibility(View.VISIBLE);
                }
                if (clockShabbatTimeText != null) {
                    clockShabbatTimeText.setText(finalTime);
                    clockShabbatTimeText.setVisibility(aodShowShabbat ? View.VISIBLE : View.GONE);
                }
            } else {
                if (shabbatTimeText != null) shabbatTimeText.setVisibility(View.GONE);
                if (clockShabbatTimeText != null) clockShabbatTimeText.setVisibility(View.GONE);
            }
            updateGreeting();
        });
    }

    private void initAuthFlow() {
        authManager.getAccessToken(new AuthManager.AuthCallback() {
            @Override
            public void onTokenReceived(String token) {
                accessToken = token;
                startPlaybackUpdates();
                fetchCurrentSong();
            }

            @Override
            public void onError(String error) {
                if (!isAuthorizing) {
                    isAuthorizing = true;
                    authManager.startLogin(MainActivity.this);
                }
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();

        SharedPreferences prefs = getSharedPreferences(Constants.PREF_NAME, MODE_PRIVATE);

        // Slow the lyrics drawing down while the tablet is hot or in Battery Saver (a slower cap only, never a different look).
        PowerSettings.startCoolDownWatch(this);
        activityResumed = true;
        boolean coverOn = prefs.getBoolean(CoverTheme.PREF, true);
        if (coverOn != coverThemeOn) {
            coverThemeOn = coverOn;
            if (!coverOn) applyCoverColors(null);
            else lastBlurredTrackId = ""; // the next update reads the cover's colors again
        }
        boolean reflect = prefs.getBoolean(SettingsActivity.PREF_COVER_REFLECTION, true);
        if (reflect != reflectionOn) { reflectionOn = reflect; setAlbumFrameVisibility(posterOn ? View.INVISIBLE : View.VISIBLE); lastBlurredTrackId = ""; }
        momentOn = prefs.getBoolean(SettingsActivity.PREF_SONG_MOMENT, true);
        coverDriftOn = prefs.getBoolean(SettingsActivity.PREF_COVER_DRIFT, true);
        applyLooksPrefs(prefs);
        handler.removeCallbacks(visualTick);
        handler.post(visualTick);
        com.almog.spotifytablet.lyrics.mobile.canvas.LyricsTheme.INSTANCE.setChorusMode(prefs.getBoolean(SettingsActivity.PREF_CHORUS_MODE, true));
        com.almog.spotifytablet.lyrics.mobile.canvas.LyricsTheme.INSTANCE.setSingerColors(prefs.getBoolean(SettingsActivity.PREF_SINGER_COLORS, true));
        holdScreenOn();
        android.content.IntentFilter screenFilter = new android.content.IntentFilter(android.content.Intent.ACTION_SCREEN_OFF);
        screenFilter.addAction(android.content.Intent.ACTION_SCREEN_ON);
        registerReceiver(screenStateReceiver, screenFilter);
        MemoryLog.setRestartHook(() -> runOnUiThread(() -> {
            // Wait for a moment nobody is watching: nothing playing, the clock showing, or the screen off.
            // Past the ceiling it can't wait any longer, since Android would kill the app anyway.
            android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
            boolean quiet = !isPlaying || (clockOverlay != null && clockOverlay.getVisibility() == View.VISIBLE)
                    || (pm != null && !pm.isInteractive());
            if (quiet || MemoryLog.lastTotalMb >= MemoryLog.RESTART_CEILING_MB) restartForMemory("memory very high");
        }));
        handler.removeCallbacks(memoryCleanup);
        handler.postDelayed(memoryCleanup, 5 * 60_000L);

        // Re-assert show-over-lock / wake flags so waking the tablet always lands on this app.
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);

        // Keep screen on setting
        boolean keepScreenOn = prefs.getBoolean(SettingsActivity.PREF_KEEP_SCREEN_ON, true);
        if (keepScreenOn) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }

        applyHomeScreenStyle();

        // Reload animation preference
        isLyricsAnimationEnabled = prefs.getBoolean("lyrics_animation_enabled", true);
        if (lyricsViewModel != null) {
            lyricsViewModel.setAnimationEnabled(isLyricsAnimationEnabled);
        }
        syncAnimationToggleUI();

        // Reload media source preference
        String savedSource = prefs.getString(Constants.PREF_KEY_MEDIA_SOURCE, "auto");
        if (!savedSource.equals(mediaSource)) {
            mediaSource = savedSource;
            updateSourceTheme(mediaSource);
            lastBlurredTrackId = "";
            if (lyricsViewModel != null) {
                lyricsViewModel.clearLyrics();
            }
            handler.removeCallbacks(songUpdater);
            handler.post(songUpdater);
        }

        // Reload Jellyfin configuration
        jellyfinServerUrl = prefs.getString(Constants.PREF_KEY_JELLYFIN_SERVER_URL, Constants.DEFAULT_JELLYFIN_URL);
        jellyfinApiKey = prefs.getString(Constants.PREF_KEY_JELLYFIN_API_KEY, Constants.DEFAULT_JELLYFIN_API_KEY);
        jellyfinClientName = prefs.getString(Constants.PREF_KEY_JELLYFIN_CLIENT_NAME, "");
        jellyfinTargetUserName = prefs.getString(Constants.PREF_KEY_JELLYFIN_TARGET_USER, Constants.DEFAULT_JELLYFIN_TARGET_USER);

        // Battery options (each its own switch) and the always-on display options.
        boolean hadEfficientBlur = efficientBlur;
        efficientBlur = prefs.getBoolean("efficient_blur", true)
                && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S;
        if (hadEfficientBlur != efficientBlur) lastBlurredTrackId = "";
        boolean hadNoBlur = PowerSettings.noBackgroundBlur;
        PowerSettings.refresh(this);
        syncBrowserServer();
        applyOrientation();
        if (hadNoBlur != PowerSettings.noBackgroundBlur) lastBlurredTrackId = "";
        aodShowWeather = prefs.getBoolean("aod_show_weather", true);
        aodShowQuote = prefs.getBoolean("aod_show_quote", true);
        aodShowShabbat = prefs.getBoolean("aod_show_shabbat", true);
        aodShowEvent = prefs.getBoolean("aod_show_event", false);
        applyAodOptions();
        applyClockBrightness();
        handler.post(applyNoLyricsRunnable); // the "center the player" setting may have changed
        if (!prefs.getBoolean("lyrics_up_next", false)) showUpNext("");

        // Reload user-configurable polling intervals
        songPollInterval   = prefs.getLong(Constants.PREF_KEY_SONG_POLL_INTERVAL,   5000L);
        pausedPollInterval = prefs.getLong(Constants.PREF_KEY_PAUSED_POLL_INTERVAL, 15000L);
        if (PowerSettings.slowPolling) {
            songPollInterval *= 2;
            pausedPollInterval *= 2;
        }
        basePollInterval = songPollInterval;
        basePausedInterval = pausedPollInterval;
        updatePollBackoff();

        // Cache prefs that are read on hot paths (e.g. every showClock call).
        cachedAodShowSong = prefs.getBoolean(Constants.PREF_KEY_AOD_SHOW_SONG, true);

        boolean savedState = prefs.getBoolean(Constants.PREF_KEY_SPOTIFY_UPDATES_ENABLED, true);
        if (savedState != isSpotifyUpdateEnabled) {
            isSpotifyUpdateEnabled = savedState;
            syncToggleUI();
            if (isSpotifyUpdateEnabled) {
                handler.removeCallbacks(songUpdater);
                handler.post(songUpdater);
            } else {
                lastBlurredTrackId = "";
                if (songTitle != null) songTitle.setText("Updates Paused");
                if (newSongTitle != null) newSongTitle.setText("Updates Paused");
                if (artistName != null) artistName.setText("");
                if (newArtistName != null) newArtistName.setText("");
                if (albumArt != null) albumArt.setImageDrawable(null);
                if (newAlbumArt != null) newAlbumArt.setImageDrawable(null);
                if (clockSongText != null) {
                    clockSongText.setText("Updates Paused");
                    clockSongText.setVisibility(View.VISIBLE);
                }
                showClock(true);
            }
        }

        Uri data = getIntent().getData();
        if (data != null && "yourapp".equals(data.getScheme())) {
            handleSpotifyRedirect(getIntent());
            return;
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        PowerSettings.stopCoolDownWatch(this);
        activityResumed = false;
        handler.removeCallbacks(memoryCleanup);
        collectGarbageSoon();
        handler.removeCallbacks(visualTick);
        syncCoverDrift();
        releaseScreenLock();
        try { unregisterReceiver(screenStateReceiver); } catch (Exception ignored) { }
    }

    // Keeps the display on while the app is in front. The window flag alone is lost whenever another window takes focus
    // for a moment (a system dialog, the notification shade, a permission prompt) and the timeout then runs on.
    @SuppressWarnings("deprecation")
    private android.os.PowerManager.WakeLock screenLock;

    @SuppressWarnings("deprecation")
    private void holdScreenOn() {
        boolean keep = getSharedPreferences(Constants.PREF_NAME, MODE_PRIVATE)
                .getBoolean(SettingsActivity.PREF_KEEP_SCREEN_ON, true);
        if (!keep) { releaseScreenLock(); getWindow().getDecorView().setKeepScreenOn(false); return; }
        try {
            if (screenLock == null) {
                android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
                if (pm == null) return;
                screenLock = pm.newWakeLock(android.os.PowerManager.SCREEN_BRIGHT_WAKE_LOCK, "SpotifyTablet:screen");
                screenLock.setReferenceCounted(false);
            }
            if (!screenLock.isHeld()) screenLock.acquire();
            View decor = getWindow().getDecorView();
            if (!decor.getKeepScreenOn()) decor.setKeepScreenOn(true);
        } catch (Exception e) {
            DebugLog.w(TAG, "Screen lock failed: " + e);
        }
    }

    private void releaseScreenLock() {
        try {
            if (screenLock != null && screenLock.isHeld()) screenLock.release();
        } catch (Exception ignored) { }
    }

    private long lastTouchAt = android.os.SystemClock.elapsedRealtime();
    private long lastLockCheck = 0L;

    @Override
    public void onUserInteraction() {
        super.onUserInteraction();
        lastTouchAt = android.os.SystemClock.elapsedRealtime();
    }

    /** Everything that could explain a screen that went off while the app was in front, for the memory log. */
    private String screenOffDetails() {
        StringBuilder sb = new StringBuilder();
        try {
            long since = (android.os.SystemClock.elapsedRealtime() - lastTouchAt) / 1000;
            sb.append("last touch ").append(since).append(" s ago");
            int timeout = android.provider.Settings.System.getInt(getContentResolver(),
                    android.provider.Settings.System.SCREEN_OFF_TIMEOUT, -1);
            sb.append(", system timeout ").append(timeout > 0 ? timeout / 1000 + " s" : "unknown");
            android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null) sb.append(", power saver ").append(pm.isPowerSaveMode() ? "ON" : "off");
            android.content.Intent bat = registerReceiver(null, new android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED));
            if (bat != null) {
                int level = bat.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1);
                int plugged = bat.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0);
                sb.append(", battery ").append(level).append("% ").append(plugged != 0 ? "charging" : "NOT charging");
            }
            sb.append(", keep-screen-on setting ").append(getSharedPreferences(Constants.PREF_NAME, MODE_PRIVATE)
                    .getBoolean(SettingsActivity.PREF_KEEP_SCREEN_ON, true) ? "on" : "OFF");
            sb.append(", wake lock ").append(screenLock != null && screenLock.isHeld() ? "held" : "NOT held");
            sb.append(", window focus ").append(hasWindowFocus() ? "yes" : "NO");
            sb.append(", clock showing ").append(clockOverlay != null && clockOverlay.getVisibility() == View.VISIBLE ? "yes" : "no");
            sb.append(", brightness override ").append(getWindow().getAttributes().screenBrightness);
        } catch (Exception e) {
            sb.append("(details failed: ").append(e).append(")");
        }
        return sb.toString();
    }

    /** Notes in the memory log when the screen goes off or on, so a "the screen turned off" can be matched to what the app was doing. */
    private final android.content.BroadcastReceiver screenStateReceiver = new android.content.BroadcastReceiver() {
        @Override public void onReceive(android.content.Context context, android.content.Intent intent) {
            String a = intent.getAction();
            if (android.content.Intent.ACTION_SCREEN_OFF.equals(a)) {
                MemoryLog.note("screen turned OFF while the app was in front (playing=" + isPlaying + "); " + screenOffDetails());
            } else if (android.content.Intent.ACTION_SCREEN_ON.equals(a)) {
                MemoryLog.note("screen turned on");
            }
        }
    };

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && activityResumed) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            holdScreenOn();
        }
    }

    private boolean activityResumed;
    private boolean restartingForMemory;

    /**
     * Restarts the app the way the crash handler does, but on purpose, before Android ends it for using too much memory.
     * Playback is not affected (it runs in Spotify, Jellyfin or the browser); the screen is back in about a second.
     */
    private void restartForMemory(String why) {
        if (restartingForMemory || !activityResumed) return;
        restartingForMemory = true;
        DebugLog.w(TAG, "Restarting to free memory: " + why);
        MemoryLog.note("restarting to free memory (" + why + ")");
        android.content.Intent intent = new android.content.Intent(getApplicationContext(), MainActivity.class);
        intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK | android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK);
        android.app.PendingIntent pendingIntent = android.app.PendingIntent.getActivity(
                getApplicationContext(), 0, intent,
                android.app.PendingIntent.FLAG_ONE_SHOT | android.app.PendingIntent.FLAG_IMMUTABLE);
        android.app.AlarmManager am = (android.app.AlarmManager) getSystemService(ALARM_SERVICE);
        if (am == null) { restartingForMemory = false; return; }
        am.set(android.app.AlarmManager.ELAPSED_REALTIME, android.os.SystemClock.elapsedRealtime() + 600, pendingIntent);
        android.os.Process.killProcess(android.os.Process.myPid());
        System.exit(0);
    }

    /** Frees memory that is only released when a GC runs (see LyricsView); off the main thread. */
    private void collectGarbageSoon() {
        MemoryLog.requestCollectionIfNeeded(this);
    }

    private final Runnable memoryCleanup = new Runnable() {
        @Override public void run() {
            collectGarbageSoon();
            handler.postDelayed(this, 5 * 60_000L);
        }
    };

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_UI_HIDDEN) collectGarbageSoon();
        // Android is running low on memory: drop what can be fetched again before it kills the app.
        if (level >= TRIM_MEMORY_RUNNING_LOW) {
            com.almog.spotifytablet.lyrics.repository.LyricsRepository.trimMemory();
            Glide.get(this).clearMemory();
            MemoryLog.cleanUpNow(this);
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
    }

    private void handleSpotifyRedirect(Intent intent) {
        Uri data = intent.getData();
        if (data != null && "yourapp".equals(data.getScheme())) {
            authManager.handleAuthResponse(intent, new AuthManager.AuthCallback() {
                @Override
                public void onTokenReceived(String token) {
                    accessToken = token;
                    isAuthorizing = false;
                    runOnUiThread(() -> {
                        Toast.makeText(MainActivity.this, "Spotify Login Successful", Toast.LENGTH_SHORT).show();
                        startPlaybackUpdates();
                        fetchCurrentSong();
                    });
                }

                @Override
                public void onError(String error) {
                    isAuthorizing = false;
                    runOnUiThread(() -> Toast.makeText(MainActivity.this, "Spotify Login Failed: " + error, Toast.LENGTH_LONG).show());
                }
            });
            setIntent(new Intent());
        }
    }

//    private void updatePlayPauseUI() {
//        String symbol = isPlaying ? "⏸\uFE0E" : "▶\uFE0E";
//        if (btnPlayPause != null) {
//            btnPlayPause.setText(symbol);
//        }
//        if (newBtnPlayPause != null) {
//            newBtnPlayPause.setText(symbol);
//        }
//    }

    private void updateUIForSong(String title, String artist, String img, boolean trackChanged) {
        if (trackChanged) {
            MemoryLog.note("track: " + title + " | " + artist);
            // About to measure and draw the next song's lyrics, the heaviest moment: restart first if memory is already high.
            if (MemoryLog.shouldRestartNow()) {
                restartForMemory("memory high at a song change");
                return;
            }
        }
        //updatePlayPauseUI();
        boolean forceUpdate = (songTitle != null && "Updates Paused".equals(songTitle.getText().toString()))
                || (newSongTitle != null && "Updates Paused".equals(newSongTitle.getText().toString()));

        if (trackChanged || forceUpdate) {
            if (songTitle != null) crossfadeText(songTitle, title);
            if (newSongTitle != null) crossfadeText(newSongTitle, title);

            if (artistName != null) crossfadeText(artistName, artist);
            if (newArtistName != null) crossfadeText(newArtistName, artist);

            updateCoverTheme(img);
            if (trackChanged) showSongMoment(title, artist);
            DebugLog.i("Cover", "updateUIForSong '" + title + "' cover=" + (img == null || img.isEmpty() ? "(none)" : img.startsWith("data:") ? "data" : "address"));
            if (!isDestroyed() && !isFinishing() && img != null && !img.isEmpty()) {
                if (albumArt != null) {
                    Glide.with(glideContext()).load(img).into(albumArt);
                }
                if (newAlbumArt != null) {
                    // Keep the picture's own shape: by default Glide would crop it to the square view first,
                    // and a widescreen cover could never be shown wide (the view's centerCrop still fits it).
                    Glide.with(glideContext()).load(img)
                            .override(1280, 1280)
                            .downsample(com.bumptech.glide.load.resource.bitmap.DownsampleStrategy.AT_MOST)
                            .dontTransform()
                            .listener(new com.bumptech.glide.request.RequestListener<Drawable>() {
                                @Override
                                public boolean onLoadFailed(com.bumptech.glide.load.engine.GlideException e, Object model,
                                                            com.bumptech.glide.request.target.Target<Drawable> target, boolean first) {
                                    DebugLog.w("Cover", "failed to load " + model + ": " + (e != null ? e.getMessage() : ""));
                                    return false;
                                }

                                @Override
                                public boolean onResourceReady(Drawable r, Object model, com.bumptech.glide.request.target.Target<Drawable> target,
                                                               com.bumptech.glide.load.DataSource src, boolean first) {
                                    if (r.getIntrinsicHeight() > 0) {
                                        coverRatio = (float) r.getIntrinsicWidth() / r.getIntrinsicHeight();
                                        applyCoverShape();
                                    }
                                    // A new cover eases in (a short fade and settle) instead of swapping.
                                    if (!img.equals(lastCoverAnimated)) {
                                        lastCoverAnimated = img;
                                        animateCoverIn(posterOn ? posterCover : newAlbumFrame);
                                    }
                                    DebugLog.i("Cover", "loaded " + r.getIntrinsicWidth() + "x" + r.getIntrinsicHeight() + " from " + src);
                                    return false;
                                }
                            })
                            .into(newAlbumArt);
                }

                if (reflectionOn && !posterOn && coverReflection != null) {
                    // Same request as the square cover, so Glide shares the one decoded picture.
                    Glide.with(glideContext()).load(img)
                            .override(1280, 1280)
                            .downsample(com.bumptech.glide.load.resource.bitmap.DownsampleStrategy.AT_MOST)
                            .dontTransform()
                            .into(coverReflection);
                }
                if (posterOn && posterCover != null) {
                    // Same request as the square cover, so Glide shares the one decoded picture.
                    Glide.with(glideContext()).load(img)
                            .override(1280, 1280)
                            .downsample(com.bumptech.glide.load.resource.bitmap.DownsampleStrategy.AT_MOST)
                            .dontTransform()
                            .into(posterCover);
                }

                if (PowerSettings.noBackgroundBlur) {
                    // Battery saver: no blurred cover behind the lyrics.
                    if (backgroundBlur != null) backgroundBlur.setImageDrawable(null);
                    applyReadability(0f);
                } else if (efficientBlur) {
                    // Same look, blurred once on a small copy instead of by the GPU on every frame.
                    final int sigma = getSharedPreferences(Constants.PREF_NAME, MODE_PRIVATE)
                            .getInt(Constants.PREF_KEY_BLUR_INTENSITY, 100);
                    final int generation = ++blurGeneration;
                    final int vw = backgroundBlur.getWidth() > 0 ? backgroundBlur.getWidth() : getResources().getDisplayMetrics().widthPixels;
                    final int vh = backgroundBlur.getHeight() > 0 ? backgroundBlur.getHeight() : getResources().getDisplayMetrics().heightPixels;
                    backgroundBlur.setRenderEffect(null);
                    Glide.with(glideContext()).asBitmap().disallowHardwareConfig().override(512, 512).load(img)
                            .into(new CustomTarget<Bitmap>() {
                                @Override
                                public void onResourceReady(@NonNull Bitmap resource, Transition<? super Bitmap> transition) {
                                    BLUR_EXECUTOR.execute(() -> {
                                        if (generation != blurGeneration) return; // a newer song is already waiting
                                        Bitmap blurred = BackgroundBlur.render(resource, vw, vh, sigma);
                                        runOnUiThread(() -> {
                                            // A newer song may have arrived while this one was blurring.
                                            if (isDestroyed() || generation != blurGeneration || backgroundBlur == null) return;
                                            showBlurredBackground(blurred);
                                        });
                                    });
                                }

                                @Override public void onLoadCleared(Drawable placeholder) {}
                            });
                } else if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                    int blurRadius = getSharedPreferences(Constants.PREF_NAME, MODE_PRIVATE)
                            .getInt(Constants.PREF_KEY_BLUR_INTENSITY, 100);
                    backgroundBlur.setRenderEffect(android.graphics.RenderEffect.createBlurEffect(
                            blurRadius, blurRadius, android.graphics.Shader.TileMode.CLAMP));
                    Glide.with(glideContext()).load(img).into(backgroundBlur);
                } else {
                    Glide.with(glideContext())
                            .asBitmap()
                            .load(img)
                            .into(new CustomTarget<Bitmap>() {
                                @Override
                                public void onResourceReady(@NonNull Bitmap resource, Transition<? super Bitmap> transition) {
                                    if (!isDestroyed() && !isFinishing()) {
                                        jp.wasabeef.blurry.Blurry.with(MainActivity.this)
                                                .radius(25)
                                                .sampling(8)
                                                .async()
                                                .from(resource)
                                                .into(backgroundBlur);
                                    }
                                }

                                @Override
                                public void onLoadCleared(Drawable placeholder) {}
                            });
                }
            }

            if (songTitle != null) songTitle.setSelected(true);
            if (newSongTitle != null) newSongTitle.setSelected(true);
            if (artistName != null) artistName.setSelected(true);
            if (newArtistName != null) newArtistName.setSelected(true);
        }

        if (isPlaying) {
            lastPlayTimestamp = System.currentTimeMillis();
            showClock(false);
            if (songTitle != null && !songTitle.isSelected()) songTitle.setSelected(true);
            if (newSongTitle != null && !newSongTitle.isSelected()) newSongTitle.setSelected(true);
            if (artistName != null && !artistName.isSelected()) artistName.setSelected(true);
            if (newArtistName != null && !newArtistName.isSelected()) newArtistName.setSelected(true);

        } else if (System.currentTimeMillis() - lastPlayTimestamp > clockDelayMs()) {
            showClock(true);
        }
    }

    private void showClock(boolean show) {
        if (isAuthorizing) return;

        runOnUiThread(() -> {
            int targetVisibility = show ? View.VISIBLE : View.GONE;
            boolean visibilityChanged = clockOverlay.getVisibility() != targetVisibility;

            if (visibilityChanged) {
                if (backgroundBlur != null) {
                    backgroundBlur.setVisibility(show ? View.GONE : View.VISIBLE);
                }
                if (oldAlbumFrame != null) {
                    oldAlbumFrame.setVisibility(show ? View.GONE : View.VISIBLE);
                }
                setAlbumFrameVisibility(show ? View.GONE : (posterOn ? View.INVISIBLE : View.VISIBLE));
                if (posterCover != null) {
                    posterCover.setVisibility(show || !posterOn ? View.GONE : View.VISIBLE);
                }
                if (accentGlow != null) {
                    accentGlow.setVisibility(show || glowColor == 0 ? View.GONE : View.VISIBLE);
                }
            }

            boolean aodShowSong = cachedAodShowSong; // refreshed in onResume; avoids disk read on hot path
            if (show && aodShowSong && isSongPaused && !pausedSongTitle.isEmpty()) {
                clockSongText.setText(pausedSongTitle + " - " + pausedSongArtist);
                clockSongText.setVisibility(View.VISIBLE);
            } else {
                clockSongText.setVisibility(View.GONE);
            }

            if (!visibilityChanged) return;

            clockOverlay.setVisibility(targetVisibility);
            syncLyricsRendering();
            applyClockBrightness();
            updatePollBackoff();
            if (show) updateHoliday();

            if (show) {
                handler.removeCallbacks(progressUpdater);
                if (aodController != null) aodController.startClockMovement();
            } else {
                if (aodController != null) aodController.stopClockMovement();
                handler.post(progressUpdater);
            }
        });
    }

    /** No lyrics for the song that's playing: slide the player to the middle (the setting can turn this off). */
    private void applyNoLyricsLayout() {
        if (!noLyricsNow) return;
        boolean on = getSharedPreferences(Constants.PREF_NAME, MODE_PRIVATE).getBoolean("lyrics_no_lyrics_cover", true);
        boolean newLayout = newMainContent != null && newMainContent.getVisibility() == View.VISIBLE;
        boolean clockUp = clockOverlay != null && clockOverlay.getVisibility() == View.VISIBLE;
        CharSequence title = newSongTitle != null ? newSongTitle.getText() : "";
        boolean hasSong = title != null && title.length() > 0 && !"Updates Paused".contentEquals(title);
        centerPlayer(on && newLayout && !clockUp && hasSong);
    }

    /**
     * Moves the cover, controls and title (and the weather bar above them) to the middle of the free
     * space, or back beside the lyrics. Animated, so it reads as the lyrics making room, not a jump.
     */
    private void centerPlayer(boolean center) {
        if (newCenterMediaColumn == null || playerCentered == center) return;
        float density = getResources().getDisplayMetrics().density;
        int normalW = Math.round(360 * density);
        int colW = normalW;
        float dx = 0f, dxHeader = 0f;
        if (center) {
            View parent = (View) newCenterMediaColumn.getParent();
            float areaStart = newCenterMediaColumn.getLeft() - 16 * density;   // where the sidebar ends
            float areaEnd = parent.getWidth() - 20 * density;
            float targetCenter = (areaStart + areaEnd) / 2f;
            // With no lyrics there is room beside the player: widen the column (up to ~720dp) for long titles.
            float free = areaEnd - newCenterMediaColumn.getLeft() - 32 * density;
            colW = Math.round(Math.max(normalW, Math.min(free, 720 * density)));
            dx = targetCenter - (newCenterMediaColumn.getLeft() + colW / 2f);
            // The weather bar's right edge follows the column's, so it moves with the widening: aim its middle at the same centre.
            float headerW = newHeaderContainer != null ? newHeaderContainer.getWidth() : normalW;
            dxHeader = targetCenter - (newCenterMediaColumn.getLeft() + colW - headerW / 2f);
        }
        playerCentered = center;
        // With no lyrics the lyrics area shrinks to a sliver; its glass panel must not stay behind as an empty bar.
        applyLyricsPanel(panelWanted && !center);
        widenColumn(colW, normalW, density);
        applyCoverShape();
        newCenterMediaColumn.animate().translationX(dx).setDuration(450).start();
        if (newHeaderContainer != null) newHeaderContainer.animate().translationX(dxHeader).setDuration(450).start();
    }

    private float coverRatio = 1f;

    /**
     * With no lyrics (player centred), a widescreen cover such as a YouTube thumbnail is shown wide:
     * same height as the square cover, as wide as its shape and the column allow. Otherwise square.
     */
    private void applyCoverShape() {
        if (newAlbumFrame == null) return;
        float density = getResources().getDisplayMetrics().density;
        boolean on = getSharedPreferences(Constants.PREF_NAME, MODE_PRIVATE).getBoolean("no_lyrics_wide_cover", true);
        int h = Math.round(340 * density);
        int w = h;
        if (playerCentered && on && coverRatio >= 1.3f && newCenterMediaColumn != null) {
            int colW = newCenterMediaColumn.getLayoutParams().width;
            if (colW <= 0) colW = newCenterMediaColumn.getWidth();
            w = Math.max(h, Math.min(Math.round(h * coverRatio), colW));
        }
        ViewGroup.LayoutParams lp = newAlbumFrame.getLayoutParams();
        if (lp.width != w || lp.height != h) {
            lp.width = w;
            lp.height = h;
            newAlbumFrame.setLayoutParams(lp);
        }
    }

    /** Sets the center column's width; the progress bar keeps its normal width, the title and artist use the rest. */
    private void widenColumn(int colW, int normalW, float density) {
        newCenterMediaColumn.getLayoutParams().width = colW;
        View row = findViewById(R.id.newTimeProgressRow);
        if (row != null) row.getLayoutParams().width = colW > normalW ? normalW : ViewGroup.LayoutParams.MATCH_PARENT;
        int maxWidth = colW > normalW ? colW : Math.round(400 * density);
        if (newSongTitle != null) newSongTitle.setMaxWidth(maxWidth);
        if (newArtistName != null) newArtistName.setMaxWidth(maxWidth);
        newCenterMediaColumn.requestLayout();
    }

    /** "Up next" strip over the lyrics (new layout); empty text or the setting being off hides it. */
    private void showUpNext(String text) {
        if (newUpNextText == null) return;
        boolean on = getSharedPreferences(Constants.PREF_NAME, MODE_PRIVATE).getBoolean("lyrics_up_next", false);
        if (!on || text == null || text.isEmpty()) {
            newUpNextText.setVisibility(View.GONE);
        } else {
            newUpNextText.setText(text);
            newUpNextText.setVisibility(View.VISIBLE);
        }
    }

    /** Shows or hides the always-on display's extras according to the Settings switches. */
    private void applyAodOptions() {
        int weather = aodShowWeather ? View.VISIBLE : View.GONE;
        if (clockWeatherText != null) clockWeatherText.setVisibility(weather);
        if (clockWeatherIcon != null) clockWeatherIcon.setVisibility(weather);
        if (clockWeatherDivider != null) clockWeatherDivider.setVisibility(weather);
        if (clockQuoteText != null) clockQuoteText.setVisibility(aodShowQuote ? View.VISIBLE : View.GONE);
        if (!aodShowShabbat && clockShabbatTimeText != null) clockShabbatTimeText.setVisibility(View.GONE);
        if (!aodShowEvent && clockEventText != null) clockEventText.setVisibility(View.GONE);
        lastEventFetch = 0L;
    }

    /** "Dim the clock screen" battery option: low brightness while the clock is up, normal otherwise. */
    private void applyClockBrightness() {
        android.view.WindowManager.LayoutParams lp = getWindow().getAttributes();
        boolean clockUp = clockOverlay != null && clockOverlay.getVisibility() == View.VISIBLE;
        float scheduled = PowerSettings.clockBrightnessNow();
        float target = (clockUp && scheduled >= 0f)
                ? scheduled
                : android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE;
        if (lp.screenBrightness != target) {
            lp.screenBrightness = target;
            getWindow().setAttributes(lp);
        }
        // "Extra dim": a black layer for when even the screen's lowest brightness is too bright.
        if (clockDimOverlay != null) {
            float extra = clockUp ? PowerSettings.extraDimNow() : 0f;
            clockDimOverlay.setAlpha(extra);
            clockDimOverlay.setVisibility(extra > 0f ? View.VISIBLE : View.GONE);
        }
    }

    /** Next calendar event under the clock; re-read every 5 minutes, only while the clock is showing. */
    private void refreshAodEvent() {
        if (!aodShowEvent || clockEventText == null) return;
        if (clockOverlay == null || clockOverlay.getVisibility() != View.VISIBLE) return;
        long now = System.currentTimeMillis();
        if (now - lastEventFetch < 300_000L) return;
        lastEventFetch = now;
        final String pattern = ClockFormat.pattern(this);
        activityIo.execute(() -> {
            String line = GoogleCalendarClient.nextEventLine(getApplicationContext(), pattern);
            runOnUiThread(() -> {
                if (isDestroyed() || clockEventText == null) return;
                if (line == null) {
                    clockEventText.setVisibility(View.GONE);
                } else {
                    clockEventText.setText(line);
                    clockEventText.setVisibility(View.VISIBLE);
                }
            });
        });
    }

    private void updateClockTime() {
        refreshAodEvent();
        applyClockBrightness(); // the dim schedule can start or end at any minute
        long now = System.currentTimeMillis();
        // Compute once; reuse for both the full label and the split display.
        String timeStr = DateFormat.format(ClockFormat.pattern(this), now).toString();
        if (clockTimeText != null) clockTimeText.setText(timeStr);
        String[] parts = timeStr.split(":");
        if (parts.length == 2) {
            if (clockHourView != null) clockHourView.setText(parts[0]);
            if (clockMinuteView != null) clockMinuteView.setText(parts[1]);
            if (newClockHour != null) newClockHour.setText(parts[0]);
            if (newClockMinute != null) newClockMinute.setText(parts[1]);
        }
        updateGreeting();
        updateShabbatDisplay();
        handler.postDelayed(clockTimeUpdater, CLOCK_MOVE_INTERVAL - (now % CLOCK_MOVE_INTERVAL));
    }

    private void togglePlayPause() {
        // Optimistic UI update
        isPlaying = !isPlaying;
        //updatePlayPauseUI();
        if (isPlaying) {
            lastPlayTimestamp = System.currentTimeMillis();
            showClock(false);
            if (songTitle != null && !songTitle.isSelected()) songTitle.setSelected(true);
            if (newSongTitle != null && !newSongTitle.isSelected()) newSongTitle.setSelected(true);
            if (artistName != null && !artistName.isSelected()) artistName.setSelected(true);
            if (newArtistName != null && !newArtistName.isSelected()) newArtistName.setSelected(true);
        } else {
            showClock(true);
        }

        Runnable revert = () -> {
            isPlaying = !isPlaying;
            //updatePlayPauseUI();
            if (isPlaying) showClock(false);
            else showClock(true);
        };

        String activeSource = "auto".equals(mediaSource) ? currentAutoEffectiveSource : mediaSource;
        if ("browser".equals(activeSource)) {
            BrowserMedia.sendCommand(isPlaying ? "play" : "pause");
            return;
        }
        if ("spotify".equals(activeSource)) {
            if (accessToken == null) {
                revert.run();
                return;
            }
            String action = isPlaying ? "play" : "pause";
            Request r = new Request.Builder()
                    .url("https://api.spotify.com/v1/me/player/" + action)
                    .addHeader("Authorization", "Bearer " + accessToken)
                    .put(RequestBody.create(new byte[0]))
                    .build();
            http.newCall(r).enqueue(simpleCb(revert));
        } else {
            if (jellyfinActiveSessionId == null || jellyfinActiveSessionId.isEmpty()) {
                revert.run();
                return;
            }
            String action = isPlaying ? "Unpause" : "Pause";
            String url = jellyfinServerUrl + "/Sessions/" + jellyfinActiveSessionId + "/Playing/" + action;
            if (url.contains("//Sessions")) {
                url = url.replace("//Sessions", "/Sessions");
            }
            Request r = new Request.Builder()
                    .url(url)
                    .addHeader("Authorization", "MediaBrowser Token=\"" + jellyfinApiKey + "\"")
                    .post(RequestBody.create(new byte[0]))
                    .build();
            http.newCall(r).enqueue(simpleCb(revert));
        }
    }

    private void skipTo(String d) {
        String oldTitle = songTitle != null ? songTitle.getText().toString() : "";
        String oldArtist = artistName != null ? artistName.getText().toString() : "";

        // Optimistic update
        String skipText = d.equals("next") ? "Skipping..." : "Previous...";
        if (songTitle != null) crossfadeText(songTitle, skipText);
        if (newSongTitle != null) crossfadeText(newSongTitle, skipText);
        if (artistName != null) crossfadeText(artistName, "");
        if (newArtistName != null) crossfadeText(newArtistName, "");

        Runnable revert = () -> {
            if (songTitle != null) crossfadeText(songTitle, oldTitle);
            if (newSongTitle != null) crossfadeText(newSongTitle, oldTitle);
            if (artistName != null) crossfadeText(artistName, oldArtist);
            if (newArtistName != null) crossfadeText(newArtistName, oldArtist);
        };

        String activeSource = "auto".equals(mediaSource) ? currentAutoEffectiveSource : mediaSource;
        if ("browser".equals(activeSource)) {
            // The page decides what "next" means (YouTube's next video, SoundCloud's next track...).
            BrowserMedia.sendCommand(d);
            final String before = lastBlurredTrackId;
            handler.postDelayed(() -> { if (before.equals(lastBlurredTrackId)) revert.run(); }, 2500);
            return;
        }
        if ("spotify".equals(activeSource)) {
            if (accessToken == null) {
                revert.run();
                return;
            }
            Request r = new Request.Builder()
                    .url("https://api.spotify.com/v1/me/player/" + d)
                    .addHeader("Authorization", "Bearer " + accessToken)
                    .post(RequestBody.create(new byte[0]))
                    .build();
            http.newCall(r).enqueue(simpleCb(revert));
        } else {
            if (jellyfinActiveSessionId == null || jellyfinActiveSessionId.isEmpty()) {
                revert.run();
                return;
            }
            String action = d.equals("next") ? "NextTrack" : "PreviousTrack";
            String url = jellyfinServerUrl + "/Sessions/" + jellyfinActiveSessionId + "/Playing/" + action;
            if (url.contains("//Sessions")) {
                url = url.replace("//Sessions", "/Sessions");
            }
            Request r = new Request.Builder()
                    .url(url)
                    .addHeader("Authorization", "MediaBrowser Token=\"" + jellyfinApiKey + "\"")
                    .post(RequestBody.create(new byte[0]))
                    .build();
            http.newCall(r).enqueue(simpleCb(revert));
        }
    }

    private Callback simpleCb(Runnable revertRunnable) {
        return new Callback() {
            @Override
            public void onFailure(@NonNull Call c, @NonNull IOException e) {
                if (revertRunnable != null) runOnUiThread(revertRunnable);
                runOnUiThread(() -> Toast.makeText(MainActivity.this, "Command Failed: " + e.getMessage(), Toast.LENGTH_SHORT).show());
            }

            @Override
            public void onResponse(@NonNull Call c, @NonNull Response r) throws IOException {
                try {
                    if (!r.isSuccessful()) {
                        if(r.code()!=404){
                            if (revertRunnable != null) runOnUiThread(revertRunnable);
                            runOnUiThread(() -> Toast.makeText(MainActivity.this, "Command Error: " + r.code(), Toast.LENGTH_SHORT).show());
                        }
                    }
                    
                    handler.postDelayed(() -> {
                        handler.removeCallbacks(songUpdater);
                        fetchCurrentSong();
                    }, 500);
                } finally {
                    if (r != null) r.close();
                }
            }
        };
    }

    private void updateGreeting() {
        String g = " " + getGreetingMessage() + ", אלמוג ";
        if (greetingText != null) greetingText.setText(g);
        if (newGreetingText != null) newGreetingText.setText(g);
        if (clockGreetingText != null) clockGreetingText.setText(g);
        updateHoliday();
    }

    /** On a holiday the clock screen shows its greeting (and the Hanukkah candles) in the holiday's color. */
    private void updateHoliday() {
        if (clockHolidayText == null) return;
        boolean on = getSharedPreferences(Constants.PREF_NAME, MODE_PRIVATE).getBoolean(SettingsActivity.PREF_HOLIDAY_THEMES, true);
        String preview = getSharedPreferences(Constants.PREF_NAME, MODE_PRIVATE).getString(SettingsActivity.PREF_HOLIDAY_PREVIEW, "");
        HolidayTheme.Holiday hol = !preview.isEmpty() ? HolidayTheme.preview(preview)
                : on ? HolidayTheme.forTime(System.currentTimeMillis()) : null;
        if (hol == null) {
            clockHolidayText.setVisibility(View.GONE);
            return;
        }
        clockHolidayText.setText(hol.text);
        clockHolidayText.setTextColor(hol.color);
        clockHolidayText.setVisibility(View.VISIBLE);
    }

    private String getGreetingMessage() {
        OffsetDateTime now = OffsetDateTime.now();

        if (shabbatCandlesTime != null && shabbatHavdalahTime != null) {
            if (now.isAfter(shabbatCandlesTime) && now.isBefore(shabbatHavdalahTime)) {
                if ("שבת".equals(shabbatEventName)) {
                    return "שבת שלום";
                } else {
                    return "חג שמח";
                }
            } else if (now.isAfter(shabbatHavdalahTime)) {
                if (now.toLocalDate().isEqual(shabbatHavdalahTime.toLocalDate()) ||
                        now.isBefore(shabbatHavdalahTime.plusHours(6))) {
                    return "שבוע טוב";
                }
            }
        }

        int h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        if (h < 5) return "לילה טוב";
        if (h < 12) return "בוקר טוב";
        if (h < 18) return "צהריים טובים";
        if (h < 22) return "ערב טוב";
        return "לילה טוב";
    }

    private String formatTime(int ms) {
        return DateUtils.formatElapsedTime(ms / 1000L);
    }

    private void crossfadeText(TextView tv, String txt) {
        if (txt == null || tv == null) return;

        if (txt.equals(tv.getText().toString())) {
            return;
        }

        tv.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG_LTR);
        tv.animate().alpha(0f).setDuration(150).withEndAction(() -> {
            tv.setText(txt);
            tv.animate().alpha(1f).setDuration(150).withEndAction(() -> {
                tv.setSelected(true);
            }).start();
        }).start();
    }

    private void enableFullScreenMode() {
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN, WindowManager.LayoutParams.FLAG_FULLSCREEN);
    }

    private void toggleSpotifyUpdates() {
        isSpotifyUpdateEnabled = !isSpotifyUpdateEnabled;
        getSharedPreferences("SpotifyPrefs", MODE_PRIVATE).edit().putBoolean("spotify_updates_enabled", isSpotifyUpdateEnabled).apply();
        syncToggleUI();

        String msg = isSpotifyUpdateEnabled ? "Spotify updates enabled" : "Spotify updates disabled";

        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
        if (isSpotifyUpdateEnabled) {
            handler.removeCallbacks(songUpdater);
            handler.post(songUpdater);
        } else {
            lastBlurredTrackId = "";
            if (songTitle != null) {
                songTitle.animate().cancel();
                songTitle.setText("Updates Paused");
                songTitle.setAlpha(1.0f);
            }
            if (newSongTitle != null) {
                newSongTitle.animate().cancel();
                newSongTitle.setText("Updates Paused");
                newSongTitle.setAlpha(1.0f);
            }
            if (artistName != null) {
                artistName.animate().cancel();
                artistName.setText("");
                artistName.setAlpha(1.0f);
            }
            if (newArtistName != null) {
                newArtistName.animate().cancel();
                newArtistName.setText("");
                newArtistName.setAlpha(1.0f);
            }
            if (albumArt != null) {
                if (!isDestroyed() && !isFinishing()) {
                    Glide.with(glideContext()).clear(albumArt);
                }
                albumArt.setImageDrawable(null);
            }
            if (newAlbumArt != null) {
                if (!isDestroyed() && !isFinishing()) {
                    Glide.with(glideContext()).clear(newAlbumArt);
                }
                newAlbumArt.setImageDrawable(null);
            }
            if (clockSongText != null) {
                clockSongText.setText("Updates Paused");
                clockSongText.setVisibility(View.VISIBLE);
            }
            showClock(true);
        }
    }

    private void syncToggleUI() {
        float alphaMain = isSpotifyUpdateEnabled ? 0.3f : 1.0f;
        float alphaAOD = isSpotifyUpdateEnabled ? 0.2f : 1.0f;
        if (btnToggleUpdates != null) btnToggleUpdates.setAlpha(alphaMain);
        if (newBtnToggleUpdates != null) newBtnToggleUpdates.setAlpha(alphaMain);
        if (btnToggleUpdatesAOD != null) btnToggleUpdatesAOD.setAlpha(alphaAOD);
    }



    private void updateDailyQuote() {
        String today = DateFormat.format("yyyy-MM-dd", System.currentTimeMillis()).toString();
        String savedDate = getSharedPreferences("SpotifyPrefs", MODE_PRIVATE).getString("quote_date", "");
        String savedQuote = getSharedPreferences("SpotifyPrefs", MODE_PRIVATE).getString("quote_text", "");

        if (today.equals(savedDate) && !savedQuote.isEmpty()) {
            if (savedQuote.contains(" — ")) {
                savedQuote = savedQuote.split(" — ")[0];
            }
            if (clockQuoteText != null) clockQuoteText.setText(savedQuote);
            return;
        }

        Request request = new Request.Builder()
                .url("https://zenquotes.io/api/today")
                .build();

        http.newCall(request).enqueue(new Callback() {
            @Override
            public void onFailure(@NonNull Call call, @NonNull IOException e) {
                loadFallbackQuote(today);
            }

            @Override
            public void onResponse(@NonNull Call call, @NonNull Response response) throws IOException {
        try {
                boolean success = false;
                if (response.isSuccessful() && response.body() != null) {
                    try {
                        String body = response.body().string();
                        JSONArray array = new JSONArray(body);
                        if (array.length() > 0) {
                            JSONObject obj = array.getJSONObject(0);
                            String q = obj.getString("q");
                            final String quoteText = "\"" + q + "\"";

                            getSharedPreferences("SpotifyPrefs", MODE_PRIVATE).edit()
                                    .putString("quote_date", today)
                                    .putString("quote_text", quoteText)
                                    .apply();

                            runOnUiThread(() -> {
                                if (clockQuoteText != null) clockQuoteText.setText(quoteText);
                            });
                            success = true;
                        }
                    } catch (Exception e) {
                        DebugLog.e(TAG, "Quote parse error: " + e.getMessage());
                    }
                }
                
                if (!success) {
                    loadFallbackQuote(today);
                }
            } finally {
            if (response != null) response.close();
        }
    }
        });
    }

    private void loadFallbackQuote(String today) {
        String[] fallbackQuotes = {
                "\"The only way to do great work is to love what you do.\" — Steve Jobs",
                "\"Life is what happens when you're busy making other plans.\" — John Lennon",
                "\"The future belongs to those who believe in the beauty of their dreams.\" — Eleanor Roosevelt",
                "\"Success is not final, failure is not fatal: it is the courage to continue that counts.\" — Winston Churchill",
                "\"In the middle of difficulty lies opportunity.\" — Albert Einstein",
                "\"You miss 100% of the shots you don't take.\" — Wayne Gretzky",
                "\"It always seems impossible until it's done.\" — Nelson Mandela",
                "\"The only limit to our realization of tomorrow will be our doubts of today.\" — Franklin D. Roosevelt",
                "\"Believe you can and you're halfway there.\" — Theodore Roosevelt",
                "\"Act as if what you do makes a difference. It does.\" — William James",
                "\"Limit your 'always' and your 'nevers'.\" — Amy Poehler",
                "\"Never let the fear of striking out keep you from playing the game.\" — Babe Ruth"
        };
        String fallback = fallbackQuotes[new Random().nextInt(fallbackQuotes.length)];
        getSharedPreferences("SpotifyPrefs", MODE_PRIVATE).edit()
                .putString("quote_date", today)
                .putString("quote_text", fallback)
                .apply();
        runOnUiThread(() -> {
            if (clockQuoteText != null) clockQuoteText.setText(fallback);
        });
    }

    private JSONObject getJellyfinActiveSession(String body) {
        if (body == null || body.isEmpty()) return null;
        try {
            JSONArray sessions = new JSONArray(body);
            
            // Step 1: Prioritize the exact session we were already controlling (session stickiness)
            if (jellyfinActiveSessionId != null && !jellyfinActiveSessionId.isEmpty()) {
                for (int i = 0; i < sessions.length(); i++) {
                    JSONObject s = sessions.getJSONObject(i);
                    if (!s.has("NowPlayingItem") || s.isNull("NowPlayingItem")) continue;
                    
                    String sId = s.optString("Id", "");
                    if (jellyfinActiveSessionId.equals(sId)) {
                        boolean match = true;
                        if (!jellyfinTargetUserName.isEmpty()) {
                            String uName = s.optString("UserName", "");
                            if (!jellyfinTargetUserName.equalsIgnoreCase(uName)) match = false;
                        }
                        if (!jellyfinClientName.isEmpty()) {
                            String client = s.optString("Client", "");
                            String device = s.optString("DeviceName", "");
                            if (!jellyfinClientName.equalsIgnoreCase(client) && !jellyfinClientName.equalsIgnoreCase(device)) match = false;
                        }
                        if (match) {
                            return s;
                        }
                    }
                }
            }
            
            // Step 2: Fall back to original prioritization logic (non-paused session first)
            JSONObject firstMatch = null;
            for (int i = 0; i < sessions.length(); i++) {
                JSONObject s = sessions.getJSONObject(i);
                if (!s.has("NowPlayingItem") || s.isNull("NowPlayingItem")) continue;
                
                // User filter
                if (!jellyfinTargetUserName.isEmpty()) {
                    String uName = s.optString("UserName", "");
                    if (!jellyfinTargetUserName.equalsIgnoreCase(uName)) continue;
                }
                // Client/device filter
                if (!jellyfinClientName.isEmpty()) {
                    String client = s.optString("Client", "");
                    String device = s.optString("DeviceName", "");
                    if (!jellyfinClientName.equalsIgnoreCase(client) && !jellyfinClientName.equalsIgnoreCase(device)) continue;
                }
                
                if (firstMatch == null) firstMatch = s;
                
                JSONObject playState = s.optJSONObject("PlayState");
                boolean isPaused = playState != null && playState.optBoolean("IsPaused", false);
                if (!isPaused) {
                    return s;
                }
            }
            
            if (firstMatch != null) {
                JSONObject ps = firstMatch.optJSONObject("PlayState");
                boolean isPaused = ps != null && ps.optBoolean("IsPaused", false);
                DebugLog.d("Jellyfin", "Returning session ID: " + firstMatch.optString("Id", "<no-id>") + ", paused: " + isPaused);
            } else {
                DebugLog.d("Jellyfin", "No matching session found");
            }
            return firstMatch;
        } catch (JSONException e) {
            DebugLog.e("Jellyfin", "Failed to parse sessions JSON: " + e.getMessage());
            return null;
        }
    }

    private void parseJellyfinSessionAndUpdate(JSONObject activeSession) {
        try {
            if (activeSession == null) {
                pausedSongTitle = "";
                pausedSongArtist = "";
                isSongPaused = false;
                isPlaying = false;
                jellyfinActiveSessionId = "";

                runOnUiThread(() -> {
                    songTitle.setText("Not Playing");
                    artistName.setText("");
                    albumArt.setImageDrawable(null);
                    if (clockSongText != null) {
                        clockSongText.setText("");
                        clockSongText.setVisibility(View.GONE);
                    }
                    showClock(true);
                });
                return;
            }

            jellyfinActiveSessionId = activeSession.getString("Id");
            String jUserId = activeSession.optString("UserId", "");
            if (!jUserId.isEmpty()) {
                getSharedPreferences("SpotifyPrefs", MODE_PRIVATE).edit().putString("jellyfin_user_id", jUserId).apply();
            }
            JSONObject item = activeSession.getJSONObject("NowPlayingItem");
            JSONObject playState = activeSession.optJSONObject("PlayState");
            if (playState == null) {
                // No PlayState info, assume not playing
                playState = new JSONObject();
                playState.put("IsPaused", true);
            }

            final String title = item.optString("Name", "Unknown Title");
            final JSONArray artistsArr = item.optJSONArray("Artists");
            final String artist = (artistsArr != null && artistsArr.length() > 0) ? artistsArr.getString(0) : "Unknown Artist";
            final String itemId = item.getString("Id");
            currentAlbumName = item.optString("Album", "");

            DebugLog.d("Jellyfin", "Parsed song: " + title + " by " + artist + " from album: " + currentAlbumName);

            long runtimeTicks = item.optLong("RunTimeTicks", 0);
            long positionTicks = playState.optLong("PositionTicks", 0);
            durationMs = (int) (runtimeTicks / 10000);
            progressMs = (int) (positionTicks / 10000);

            boolean wasPlaying = isPlaying;
            isPlaying = !playState.optBoolean("IsPaused", false);
            lastProgressTimestamp = System.currentTimeMillis();

            if (!wasPlaying && isPlaying) {
                handler.removeCallbacks(progressUpdater);
                handler.post(progressUpdater);
            }

            isSongPaused = !isPlaying;
            pausedSongTitle = title;
            pausedSongArtist = artist;

            String baseUrl = jellyfinServerUrl;
            if (baseUrl.endsWith("/")) {
                baseUrl = baseUrl.substring(0, baseUrl.length() - 1);
            }
            
            String imageId = itemId;
            JSONObject imageTags = item.optJSONObject("ImageTags");
            if (imageTags == null || !imageTags.has("Primary")) {
                String albumId = item.optString("AlbumId", "");
                if (!albumId.isEmpty()) {
                    imageId = albumId;
                }
            }
            final String imgUrl = baseUrl + "/Items/" + imageId + "/Images/Primary?api_key=" + jellyfinApiKey;
            final boolean idChanged = !itemId.equals(lastBlurredTrackId);
            final boolean trackChanged = idChanged && !isSameSongOnScreen(title, artist);
            if (idChanged && !trackChanged) lastBlurredTrackId = itemId;

            if (trackChanged) {
                lastBlurredTrackId = itemId;
                lastSongIdentity = songIdentity(title, artist);
                if (lyricsViewModel != null) {
                    lyricsViewModel.clearLyrics();
                }
                fetchSyncedLyrics(artist, title, currentIsrc);
            }

            runOnUiThread(() -> {
                if (btnVolUp != null) btnVolUp.setVisibility(View.VISIBLE);
                if (btnVolDown != null) btnVolDown.setVisibility(View.VISIBLE);
                if (volumeText != null) volumeText.setVisibility(View.VISIBLE);
                if (newBtnVolUp != null) newBtnVolUp.setVisibility(View.VISIBLE);
                if (newBtnVolDown != null) newBtnVolDown.setVisibility(View.VISIBLE);
                if (newVolumeText != null) newVolumeText.setVisibility(View.VISIBLE);
            });

            int apiVol = playState.optInt("VolumeLevel", -1);
            if (apiVol != -1) {
                if (System.currentTimeMillis() - lastVolumeUpdateTime > 3000) {
                    currentVolume = apiVol;
                    runOnUiThread(() -> {
                        updateVolumeUI();
                        getSharedPreferences("SpotifyPrefs", MODE_PRIVATE).edit().putInt("last_volume", currentVolume).apply();
                    });
                }
            }

            runOnUiThread(() -> updateUIForSong(title, artist, imgUrl, trackChanged));
        } catch (Exception e) {
            DebugLog.e("Jellyfin", "parseJellyfinSessionAndUpdate Parse error: " + e.getMessage());
            runOnUiThread(() -> showClock(true));
        }
    }

    private void fetchJellyfinCurrentSong() {
        if (jellyfinServerUrl == null || jellyfinServerUrl.isEmpty() || jellyfinApiKey == null || jellyfinApiKey.isEmpty()) {
            runOnUiThread(() -> {
                songTitle.setText("Jellyfin Not Configured");
                artistName.setText("Long-press bottom-left button to setup");
                albumArt.setImageDrawable(null);
                if (clockSongText != null) {
                    clockSongText.setText("Jellyfin Not Configured");
                    clockSongText.setVisibility(View.VISIBLE);
                }
                showClock(true);
            });
            checkInactivityReversion();
            handler.removeCallbacks(songUpdater);
            handler.postDelayed(songUpdater, pausedPollInterval);
            return;
        }

        String baseUrl = jellyfinServerUrl;
        if (baseUrl.endsWith("/")) {
            baseUrl = baseUrl.substring(0, baseUrl.length() - 1);
        }

        String url = baseUrl + "/Sessions";
        Request request = new Request.Builder()
                .url(url)
                .addHeader("Authorization", "MediaBrowser Token=\"" + jellyfinApiKey + "\"")
                .build();

        http.newCall(request).enqueue(new Callback() {
            @Override
            public void onFailure(@NonNull Call call, @NonNull IOException e) {
                runOnUiThread(() -> {
                    songTitle.setText("Jellyfin Server Offline");
                    artistName.setText(e.getMessage());
                    showClock(true);
                });
                checkInactivityReversion();
                handler.removeCallbacks(songUpdater);
                handler.postDelayed(songUpdater, pausedPollInterval);
            }

            @Override
            public void onResponse(@NonNull Call call, @NonNull Response response) throws IOException {
        try {
                if (!response.isSuccessful()) {
                    runOnUiThread(() -> {
                        songTitle.setText("Jellyfin Connection Error");
                        artistName.setText("Status code: " + response.code());
                        showClock(true);
                    });
                    
                    checkInactivityReversion();
                    handler.removeCallbacks(songUpdater);
                    handler.postDelayed(songUpdater, pausedPollInterval);
                    return;
                }

                String body = response.body().string();
                
                JSONObject activeSession = getJellyfinActiveSession(body);
                parseJellyfinSessionAndUpdate(activeSession);
                checkInactivityReversion();
                handler.removeCallbacks(songUpdater);
                handler.postDelayed(songUpdater, isPlaying ? songPollInterval : pausedPollInterval);
            } finally {
            if (response != null) response.close();
        }
    }
        });
    }

    /** Shows what the browser extension last reported (a video, a song on YouTube Music, SoundCloud...). */
    private void parseBrowserState() {
        BrowserMedia.State st = BrowserMedia.fresh();
        if (st == null || st.title.isEmpty()) {
            pausedSongTitle = "";
            pausedSongArtist = "";
            isSongPaused = false;
            isPlaying = false;
            runOnUiThread(() -> {
                songTitle.setText("Not Playing");
                artistName.setText("");
                albumArt.setImageDrawable(null);
                if (clockSongText != null) {
                    clockSongText.setText("");
                    clockSongText.setVisibility(View.GONE);
                }
                showClock(true);
            });
            return;
        }
        final String title = st.title;
        final String artist = st.artist.isEmpty() ? (st.siteName.isEmpty() ? st.site : st.siteName) : st.artist;
        currentAlbumName = st.album;
        long now = System.currentTimeMillis();
        durationMs = st.durationMs;
        progressMs = (int) Math.min(st.durationMs > 0 ? st.durationMs : Long.MAX_VALUE,
                st.positionMs + (st.playing ? now - st.receivedAt : 0));
        boolean wasPlaying = isPlaying;
        isPlaying = st.playing;
        lastProgressTimestamp = now;
        if (!wasPlaying && isPlaying) {
            handler.removeCallbacks(progressUpdater);
            handler.post(progressUpdater);
        }
        isSongPaused = !isPlaying;
        pausedSongTitle = title;
        pausedSongArtist = artist;

        // The page can update its title and cover a moment after the address changes, so they count as part of the track.
        final String key = "web:" + st.key + "|" + st.title + "|" + st.artist;
        final boolean idChanged = !key.equals(lastBlurredTrackId);
        final boolean trackChanged = idChanged && !isSameSongOnScreen(title, artist);
        if (idChanged && !trackChanged) lastBlurredTrackId = key;
        // A page changes its address, title and cover a moment apart. A new track is acted on only once its report has
        // stayed the same for 1.5 s, so lyrics, blur and measuring start once instead of for every half-updated report.
        if (trackChanged && !lastBlurredTrackId.isEmpty()) {
            if (!key.equals(pendingBrowserKey)) { pendingBrowserKey = key; pendingBrowserSince = now; }
            if (now - pendingBrowserSince < 1500) {
                handler.removeCallbacks(songUpdater);
                handler.postDelayed(songUpdater, 600);
                return;
            }
        }
        if (trackChanged) pendingBrowserKey = "";
        final String cover = !st.artworkData.isEmpty() ? st.artworkData : st.artwork;
        // The cover is reloaded for a new video, when the resized picture arrives for the address already shown (once; this
        // is what keeps YouTube covers from going black), or when its address changes. An address that keeps changing back
        // and forth is limited to one reload per 10 seconds instead of one per report.
        final boolean haveData = !st.artworkData.isEmpty();
        final boolean urlChanged = !st.artwork.equals(lastBrowserArtworkUrl);
        final boolean upgrade = haveData && !browserArtWasData && !urlChanged;
        long nowMs = System.currentTimeMillis();
        final boolean reload = trackChanged || upgrade || (urlChanged && nowMs - lastArtReload > 10_000);
        if (reload) {
            lastBrowserArtworkUrl = st.artwork;
            browserArtWasData = haveData;
            lastArtReload = nowMs;
        }
        final boolean artChanged = reload && !trackChanged;
        lastBrowserArtwork = cover;
        if (trackChanged) {
            lastBlurredTrackId = key;
            lastSongIdentity = songIdentity(title, artist);
            if (lyricsViewModel != null) lyricsViewModel.clearLyrics();
            boolean wantLyrics = getSharedPreferences(Constants.PREF_NAME, MODE_PRIVATE)
                    .getBoolean(BrowserMedia.PREF_LYRICS, true);
            // Films and series sites are never searched for lyrics, even with the "skip non-songs" switch off.
            boolean skip = BrowserMedia.isVideoSite(st) || (getSharedPreferences(Constants.PREF_NAME, MODE_PRIVATE)
                    .getBoolean(BrowserMedia.PREF_SKIP_NON_SONGS, true) && !BrowserMedia.worthLyricLookup(st));
            if (wantLyrics && skip) DebugLog.i("BrowserMedia", "Not a song, no lyric lookup: " + st.title);
            if (wantLyrics && !skip) {
                String[] q = BrowserMedia.lyricsQuery(st);
                fetchSyncedLyrics(q[0], q[1], "");
            }
        }
        runOnUiThread(() -> {
            // The page's own volume is not remote-controlled yet.
            if (btnVolUp != null) btnVolUp.setVisibility(View.GONE);
            if (btnVolDown != null) btnVolDown.setVisibility(View.GONE);
            if (volumeText != null) volumeText.setVisibility(View.GONE);
            if (newBtnVolUp != null) newBtnVolUp.setVisibility(View.GONE);
            if (newBtnVolDown != null) newBtnVolDown.setVisibility(View.GONE);
            if (newVolumeText != null) newVolumeText.setVisibility(View.GONE);
            updateUIForSong(title, artist, cover, trackChanged || artChanged);
        });
    }

    private String lastBrowserArtwork = "";
    private String pendingBrowserKey = "";
    private long pendingBrowserSince = 0L;

    /** Starts or stops the receiver for the browser extension to match the setting. */
    /** Settings → Display → Screen orientation. */
    private void applyOrientation() {
        String o = getSharedPreferences(Constants.PREF_NAME, MODE_PRIVATE).getString("screen_orientation", "auto");
        int want = "landscape".equals(o) ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                : "portrait".equals(o) ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED;
        if (getRequestedOrientation() != want) setRequestedOrientation(want);
    }

    private void syncBrowserServer() {
        if (BrowserMedia.isEnabled(this)) {
            BrowserMedia.start(this, () -> handler.post(() -> {
                // Something changed in the browser (new video, play/pause, seek): show it now, not at the next poll.
                if ("browser".equals(mediaSource) || "auto".equals(mediaSource)) {
                    handler.removeCallbacks(songUpdater);
                    handler.post(songUpdater);
                }
            }));
        } else {
            BrowserMedia.stop();
        }
    }

    private void fetchAutoCurrentSong() {
        // The browser needs no network check, so when it ranks first (Settings → Auto priority) it is used at once;
        // otherwise Spotify and Jellyfin are asked first and checkAutoDecision applies the order.
        final boolean browserPlaying = BrowserMedia.playingNow();
        if (browserPlaying && "browser".equals(autoOrder().get(0))) {
            if (!"browser".equals(currentAutoEffectiveSource)) {
                currentAutoEffectiveSource = "browser";
                runOnUiThread(() -> updateSourceTheme("auto"));
            }
            parseBrowserState();
            checkInactivityReversion();
            handler.removeCallbacks(songUpdater);
            handler.postDelayed(songUpdater, Math.min(songPollInterval, 2000));
            return;
        }
        if ("browser".equals(currentAutoEffectiveSource) && !browserPlaying) {
            currentAutoEffectiveSource = "spotify";
            runOnUiThread(() -> updateSourceTheme("auto"));
        }
        synchronized (autoModeLock) {
            spotifyChecked = false;
            jellyfinChecked = false;
            spotifyActive = false;
            jellyfinActive = false;
            tempSpotifyBody = null;
            tempJellyfinBody = null;
        }

        // 1. Fetch Spotify
        authManager.getAccessToken(new AuthManager.AuthCallback() {
            @Override
            public void onTokenReceived(String token) {
                accessToken = token;
                Request request = new Request.Builder()
                        .url("https://api.spotify.com/v1/me/player?additional_types=track,episode")
                        .addHeader("Authorization", "Bearer " + accessToken)
                        .build();

                http.newCall(request).enqueue(new Callback() {
                    @Override
                    public void onFailure(@NonNull Call call, @NonNull IOException e) {
                        synchronized (autoModeLock) {
                            spotifyChecked = true;
                            autoSpotifyFailures++;
                            if (autoSpotifyFailures >= 3) {
                                spotifyActive = false;
                            }
                            checkAutoDecision();
                        }
                    }

                    @Override
                    public void onResponse(@NonNull Call call, @NonNull Response response) throws IOException {
        try {
                        synchronized (autoModeLock) {
                            spotifyChecked = true;
                            if (response.code() == 200) {
                                tempSpotifyBody = response.body().string();
                                try {
                                    JSONObject json = new JSONObject(tempSpotifyBody);
                                    boolean active = json.optBoolean("is_playing", false);
                                    if (active) {
                                        autoSpotifyFailures = 0;
                                        spotifyActive = true;
                                    } else {
                                        autoSpotifyFailures++;
                                        if (autoSpotifyFailures >= 3 || !spotifyActive) {
                                            spotifyActive = false;
                                        }
                                    }
                                } catch (Exception e) {
                                    autoSpotifyFailures++;
                                    if (autoSpotifyFailures >= 3) spotifyActive = false;
                                }
                            } else {
                                autoSpotifyFailures++;
                                if (autoSpotifyFailures >= 3 || !spotifyActive) {
                                    spotifyActive = false;
                                }
                            }
                            
                            checkAutoDecision();
                        }
                    } finally {
            if (response != null) response.close();
        }
    }
                });
            }

            @Override
            public void onError(String error) {
                synchronized (autoModeLock) {
                    spotifyChecked = true;
                    autoSpotifyFailures++;
                    if (autoSpotifyFailures >= 3) {
                        spotifyActive = false;
                    }
                    checkAutoDecision();
                }
            }
        });

        // 2. Fetch Jellyfin
        if (jellyfinServerUrl == null || jellyfinServerUrl.isEmpty() || jellyfinApiKey == null || jellyfinApiKey.isEmpty()) {
            synchronized (autoModeLock) {
                jellyfinChecked = true;
                jellyfinActive = false;
                checkAutoDecision();
            }
        } else {
            String baseUrl = jellyfinServerUrl;
            if (baseUrl.endsWith("/")) {
                baseUrl = baseUrl.substring(0, baseUrl.length() - 1);
            }
            String url = baseUrl + "/Sessions";
            Request request = new Request.Builder()
                    .url(url)
                    .addHeader("Authorization", "MediaBrowser Token=\"" + jellyfinApiKey + "\"")
                    .build();

            http.newCall(request).enqueue(new Callback() {
                @Override
                public void onFailure(@NonNull Call call, @NonNull IOException e) {
                    synchronized (autoModeLock) {
                        jellyfinChecked = true;
                        jellyfinActive = false;
                        checkAutoDecision();
                    }
                }

                @Override
                public void onResponse(@NonNull Call call, @NonNull Response response) throws IOException {
        try {
                    synchronized (autoModeLock) {
                        jellyfinChecked = true;
                        if (response.isSuccessful()) {
                            tempJellyfinBody = response.body().string();
                            JSONObject activeSession = getJellyfinActiveSession(tempJellyfinBody);
                            if (activeSession != null) {
                                JSONObject playState = activeSession.optJSONObject("PlayState");
                                jellyfinActive = playState != null && !playState.optBoolean("IsPaused", false);
                            } else {
                                jellyfinActive = false;
                            }
                        } else {
                            jellyfinActive = false;
                        }
                        
                        checkAutoDecision();
                    }
                } finally {
            if (response != null) response.close();
        }
    }
            });
        }
    }

    /** Auto mode's priority (Settings): which of spotify, jellyfin and browser wins when several are playing. */
    private java.util.List<String> autoOrder() {
        String raw = getSharedPreferences(Constants.PREF_NAME, MODE_PRIVATE).getString("auto_source_order", "browser,spotify,jellyfin");
        java.util.List<String> out = new java.util.ArrayList<>();
        for (String part : raw.split(",")) {
            String p = part.trim();
            if (("spotify".equals(p) || "jellyfin".equals(p) || "browser".equals(p)) && !out.contains(p)) out.add(p);
        }
        for (String d : new String[]{"browser", "spotify", "jellyfin"}) if (!out.contains(d)) out.add(d);
        return out;
    }

    private void checkAutoDecision() {
        synchronized (autoModeLock) {
            if (!spotifyChecked || !jellyfinChecked) {
                return;
            }

            String oldEffectiveSource = currentAutoEffectiveSource;

            // The first source in the Auto priority that is playing wins.
            for (String candidate : autoOrder()) {
                if (("spotify".equals(candidate) && spotifyActive)
                        || ("jellyfin".equals(candidate) && jellyfinActive)
                        || ("browser".equals(candidate) && BrowserMedia.playingNow())) {
                    currentAutoEffectiveSource = candidate;
                    break;
                }
            }

            final String activeSource = currentAutoEffectiveSource;

            // Only repaint theme colors when the effective source actually changed —
            // avoids posting a runOnUiThread with 12+ view invalidations every poll cycle.
            if (!activeSource.equals(oldEffectiveSource)) {
                runOnUiThread(() -> updateSourceTheme("auto"));
            }

            if ("browser".equals(activeSource)) {
                parseBrowserState();
                checkInactivityReversion();
                handler.removeCallbacks(songUpdater);
                handler.postDelayed(songUpdater, Math.min(songPollInterval, 2000));
                return;
            }

            if ("spotify".equals(activeSource)) {
                if (tempSpotifyBody != null && !tempSpotifyBody.isEmpty()) {
                    parseCurrentSong(tempSpotifyBody);
                } else {
                    if (autoSpotifyFailures >= 3 || (pausedSongTitle.isEmpty() && !isPlaying)) {
                        pausedSongTitle = "";
                        pausedSongArtist = "";
                        isSongPaused = false;
                        isPlaying = false;
                        runOnUiThread(() -> {
                            if (clockSongText != null && clockSongText.getVisibility() != View.GONE) {
                                clockSongText.setText("");
                                clockSongText.setVisibility(View.GONE);
                            }
                            showClock(true);
                        });
                    }
                }
            } else {
                JSONObject activeSession = getJellyfinActiveSession(tempJellyfinBody);
                parseJellyfinSessionAndUpdate(activeSession);
            }

            checkInactivityReversion();

            handler.removeCallbacks(songUpdater);
            handler.postDelayed(songUpdater, isPlaying ? songPollInterval : pausedPollInterval);
        }
    }

    private void checkInactivityReversion() {
        if (isPlaying) {
            lastActivePlaybackTimestamp = System.currentTimeMillis();
        } else {
            if (!"auto".equals(mediaSource)) {
                long elapsed = System.currentTimeMillis() - lastActivePlaybackTimestamp;
                int revertMinutes = getSharedPreferences(Constants.PREF_NAME, MODE_PRIVATE).getInt("auto_revert_minutes", 10);
                if (revertMinutes > 0 && elapsed >= revertMinutes * 60 * 1000L) {
                    revertToAuto();
                }
            }
        }
    }

    private void revertToAuto() {
        runOnUiThread(() -> {
            mediaSource = "auto";
            getSharedPreferences("SpotifyPrefs", MODE_PRIVATE)
                    .edit()
                    .putString("media_source", "auto")
                    .apply();

            syncToggleUI();
            updateSourceTheme("auto");
            Toast.makeText(MainActivity.this, "Inactivity timeout: Reverted to Auto Mode", Toast.LENGTH_LONG).show();

            handler.removeCallbacks(songUpdater);
            handler.post(songUpdater);
        });
    }

    private void showJellyfinConfigDialog() {
        android.app.AlertDialog.Builder builder = new android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert);
        builder.setTitle("Configure Jellyfin");

        android.widget.LinearLayout layout = new android.widget.LinearLayout(this);
        layout.setOrientation(android.widget.LinearLayout.VERTICAL);
        layout.setPadding(40, 20, 40, 20);

        final android.widget.EditText inputUrl = new android.widget.EditText(this);
        inputUrl.setHint("Server URL (e.g. http://192.168.1.x:8096)");
        inputUrl.setText(jellyfinServerUrl);
        inputUrl.setTextColor(android.graphics.Color.WHITE);
        layout.addView(inputUrl);

        final android.widget.EditText inputKey = new android.widget.EditText(this);
        inputKey.setHint("API Key / Token");
        inputKey.setText(jellyfinApiKey);
        inputKey.setTextColor(android.graphics.Color.WHITE);
        layout.addView(inputKey);

        final android.widget.EditText inputClient = new android.widget.EditText(this);
        inputClient.setHint("Preferred Client/Device (Optional)");
        inputClient.setText(jellyfinClientName);
        inputClient.setTextColor(android.graphics.Color.WHITE);
        layout.addView(inputClient);

        builder.setView(layout);

        builder.setPositiveButton("Save", (dialog, which) -> {
            jellyfinServerUrl = inputUrl.getText().toString().trim();
            jellyfinApiKey = inputKey.getText().toString().trim();
            jellyfinClientName = inputClient.getText().toString().trim();

            getSharedPreferences(Constants.PREF_NAME, MODE_PRIVATE).edit()
                    .putString(Constants.PREF_KEY_JELLYFIN_SERVER_URL, jellyfinServerUrl)
                    .putString(Constants.PREF_KEY_JELLYFIN_API_KEY, jellyfinApiKey)
                    .putString(Constants.PREF_KEY_JELLYFIN_CLIENT_NAME, jellyfinClientName)
                    .apply();

            Toast.makeText(this, "Jellyfin Config Saved", Toast.LENGTH_SHORT).show();
            if ("jellyfin".equals(mediaSource) || "auto".equals(mediaSource)) {
                handler.removeCallbacks(songUpdater);
                handler.post(songUpdater);
            }
        });

        builder.setNegativeButton("Cancel", (dialog, which) -> dialog.cancel());
        builder.show();
    }

    private void toggleMediaSource() {
        if ("auto".equals(mediaSource)) {
            mediaSource = "spotify";
        } else if ("spotify".equals(mediaSource)) {
            mediaSource = "jellyfin";
        } else if ("jellyfin".equals(mediaSource)) {
            mediaSource = "browser";
        } else {
            mediaSource = "auto";
        }

        getSharedPreferences("SpotifyPrefs", MODE_PRIVATE).edit()
                .putString("media_source", mediaSource)
                .apply();

        Toast.makeText(this, "Active Source: " + mediaSource.toUpperCase(), Toast.LENGTH_SHORT).show();
        
        lastActivePlaybackTimestamp = System.currentTimeMillis();
        updateSourceTheme(mediaSource);

        lastBlurredTrackId = "";
        if (lyricsViewModel != null) {
            lyricsViewModel.clearLyrics();
        }

        handler.removeCallbacks(songUpdater);
        handler.post(songUpdater);
    }

    /** Colors the short line under the song title in the current theme color. */
    private void paintTitleAccent(int color) {
        if (newTitleAccent == null || !titleAccentOn) return;
        android.graphics.drawable.GradientDrawable d = new android.graphics.drawable.GradientDrawable();
        d.setCornerRadius(4f * getResources().getDisplayMetrics().density);
        d.setColor(color != 0 ? color : 0x66FFFFFF);
        newTitleAccent.setBackground(d);
    }

    /** In the last 10 seconds of a song the two time labels light up in a bright tint of the accent. */
    private void updateTimeEnding(int ms, boolean force) {
        boolean ending = timeEndingOn && durationMs > 0 && ms >= 0 && durationMs - ms <= 10_000 && durationMs > 20_000 && isPlaying;
        if (!force && ending == timeEnding) return;
        timeEnding = ending;
        int base = 0xFFCCCCCC;
        int accent = (coverThemeOn && coverAccent != 0) ? coverAccent : Color.WHITE;
        int lit = androidx.core.graphics.ColorUtils.blendARGB(accent, Color.WHITE, 0.55f);
        if (newTimeDisplayStart != null) newTimeDisplayStart.setTextColor(ending ? lit : base);
        if (newTimeDisplayEnd != null) newTimeDisplayEnd.setTextColor(ending ? lit : base);
    }

    /**
     * Keeps the active lyrics readable on a bright cover: the blurred background dims and the lyrics panel turns dark
     * (a dark background is left exactly as it was). [luma] is the background's brightness, 0 to 1.
     */
    private void applyReadability(float luma) {
        float k = readabilityOn ? Math.max(0f, Math.min(1f, (luma - 0.30f) / 0.35f)) : 0f;
        boolean changed = Math.abs(k - bgBright) > 0.02f;
        bgBright = k;
        if (backgroundBlur != null) backgroundBlur.setAlpha(0.6f - 0.25f * k);
        if (changed && newLyricsContainer != null) applyLyricsPanel(panelShown);
    }

    /** Puts the new blurred cover behind the player, fading from the old one when the switch is on. */
    private void showBlurredBackground(Bitmap blurred) {
        Drawable old = backgroundBlur.getDrawable();
        if (old instanceof android.graphics.drawable.TransitionDrawable) {
            // A fade is still running: continue from the picture it was fading to.
            old = ((android.graphics.drawable.TransitionDrawable) old).getDrawable(1);
        }
        applyReadability(BackgroundBlur.lastLuma);
        if (!bgCrossfade || old == null || !hasWindowFocus()) {
            backgroundBlur.setImageBitmap(blurred);
            return;
        }
        android.graphics.drawable.TransitionDrawable fade = new android.graphics.drawable.TransitionDrawable(
                new Drawable[]{old, new android.graphics.drawable.BitmapDrawable(getResources(), blurred)});
        fade.setCrossFadeEnabled(true);
        backgroundBlur.setImageDrawable(fade);
        fade.startTransition(900);
    }

    /** Over a song the accent slowly moves from the cover's main color to its second color (a new step every 5% of the song). */
    private void updateColorJourney() {
        if (!journeyOn || coverColors == null || !coverThemeOn || newLinearProgressBar == null) return;
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - lastJourneyAt < 3000) return;
        lastJourneyAt = now;
        int max = newLinearProgressBar.getMax();
        if (max <= 0) return;
        float frac = Math.max(0f, Math.min(1f, newLinearProgressBar.getProgress() / (float) max));
        int step = Math.round(frac * 20f);
        if (step == journeyStep) return;
        journeyStep = step;
        int blended = (Integer) new android.animation.ArgbEvaluator().evaluate(step / 20f, coverColors[0], coverColors[1]);
        coverAccent = blended;
        com.almog.spotifytablet.lyrics.mobile.canvas.LyricsTheme.INSTANCE.setAccentArgb(blended);
        applyButtonRings(Integer.valueOf(blended));
        updateSourceTheme(mediaSource);
    }

    /** The glow behind the blurred cover swells during the chorus and settles back for the verses. */
    private void updateChorusGlow() {
        if (accentGlow == null || glowColor == 0) return;
        accentGlow.setVisibility(glowOn && !(clockOverlay != null && clockOverlay.getVisibility() == View.VISIBLE) ? View.VISIBLE : View.GONE);
        boolean chorus = com.almog.spotifytablet.lyrics.mobile.canvas.LyricsTheme.chorusNow
                && com.almog.spotifytablet.lyrics.mobile.canvas.LyricsTheme.INSTANCE.getChorusMode() && isPlaying;
        float gs = glowStrengthPct / 100f;
        // The drawable is 33% stronger than before, so 0.75 is the old look; the strength setting scales both.
        float target = glowOn ? Math.min(1f, (chorus ? 1f : 0.75f) * gs) : 0f;
        if (target == glowTargetAlpha) return;
        glowTargetAlpha = target;
        accentGlow.animate().alpha(target).setDuration(900).start();
    }

    /** The square cover breathes almost invisibly (a 3% zoom and a few pixels of drift over about 30 s). */
    private void syncCoverDrift() {
        boolean want = coverDriftOn && activityResumed && isPlaying && !posterOn && newAlbumArt != null
                && PowerSettings.coolDownLevel() == 0 && !PowerSettings.slowPolling
                && (clockOverlay == null || clockOverlay.getVisibility() != View.VISIBLE);
        if (want && coverDrift == null) {
            float d = getResources().getDisplayMetrics().density;
            coverDrift = android.animation.ObjectAnimator.ofPropertyValuesHolder(newAlbumArt,
                    android.animation.PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 1.03f),
                    android.animation.PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 1.03f),
                    android.animation.PropertyValuesHolder.ofFloat(View.TRANSLATION_X, 0f, 3f * d),
                    android.animation.PropertyValuesHolder.ofFloat(View.TRANSLATION_Y, 0f, -2f * d));
            coverDrift.setDuration(28000);
            coverDrift.setRepeatMode(android.animation.ValueAnimator.REVERSE);
            coverDrift.setRepeatCount(android.animation.ValueAnimator.INFINITE);
            coverDrift.setInterpolator(new android.view.animation.AccelerateDecelerateInterpolator());
            coverDrift.start();
        } else if (!want && coverDrift != null) {
            coverDrift.cancel();
            coverDrift = null;
            if (newAlbumArt != null) {
                newAlbumArt.setScaleX(1f);
                newAlbumArt.setScaleY(1f);
                newAlbumArt.setTranslationX(0f);
                newAlbumArt.setTranslationY(0f);
            }
        }
    }

    /** The square cover and its reflection show and hide together. */
    private void setAlbumFrameVisibility(int visibility) {
        if (newAlbumFrame != null) newAlbumFrame.setVisibility(visibility);
        if (coverReflection != null) {
            coverReflection.setVisibility(visibility == View.VISIBLE && reflectionOn ? View.VISIBLE : View.GONE);
        }
    }

    /** For a moment after a new song starts: its title and artist, large, over the dimmed lyrics. */
    private void showSongMoment(String title, String artist) {
        if (!momentOn || songMoment == null || title == null || title.isEmpty() || isDestroyed()) return;
        if (clockOverlay != null && clockOverlay.getVisibility() == View.VISIBLE) return;
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - lastMomentAt < 8000) return; // not again right after a flicker or a quick skip
        lastMomentAt = now;
        songMomentTitle.setText(title);
        songMomentArtist.setText(artist == null ? "" : artist);
        songMomentArtist.setVisibility(artist == null || artist.isEmpty() ? View.GONE : View.VISIBLE);
        handler.removeCallbacks(momentHide);
        songMoment.animate().cancel();
        songMoment.setVisibility(View.VISIBLE);
        songMoment.animate().alpha(1f).setDuration(280).start();
        if (newLyricsComposeView != null) newLyricsComposeView.animate().alpha(0.18f).setDuration(280).start();
        handler.postDelayed(momentHide, momentHoldMs);
    }

    private void hideSongMoment() {
        if (songMoment == null) return;
        songMoment.animate().alpha(0f).setDuration(450).withEndAction(() -> songMoment.setVisibility(View.GONE)).start();
        if (newLyricsComposeView != null) newLyricsComposeView.animate().alpha(1f).setDuration(450).start();
    }

    private void animateCoverIn(View v) {
        if (v == null || PowerSettings.slowPolling) return;
        v.animate().cancel();
        v.setAlpha(0.15f);
        v.setScaleX(0.94f);
        v.setScaleY(0.94f);
        // The square cover also straightens up from a slight tilt (the poster does not rotate).
        v.setRotation(v == newAlbumFrame ? (Math.random() < 0.5 ? -2.5f : 2.5f) : 0f);
        v.animate().alpha(1f).scaleX(1f).scaleY(1f).rotation(0f).setDuration(420)
                .setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
    }

    /** The glow behind the blurred cover: the main accent rising from the bottom, the second color softly from the top. */
    private void setAccentGlow(int color, int color2) {
        if (accentGlow == null) return;
        if (glowAnimator != null) glowAnimator.cancel();
        final int from = glowColor, from2 = glowColor2;
        glowColor = color;
        glowColor2 = color2;
        if (color == 0) { accentGlow.setVisibility(View.GONE); return; }
        if (glowOn && (clockOverlay == null || clockOverlay.getVisibility() != View.VISIBLE)) accentGlow.setVisibility(View.VISIBLE);
        final int start = from == 0 ? (color & 0x00FFFFFF) : from;
        final int start2 = from2 == 0 ? (color2 & 0x00FFFFFF) : from2;
        final float radius = getResources().getDisplayMetrics().widthPixels * 0.8f;
        final android.graphics.drawable.GradientDrawable bottom = new android.graphics.drawable.GradientDrawable();
        bottom.setGradientType(android.graphics.drawable.GradientDrawable.RADIAL_GRADIENT);
        bottom.setGradientCenter(0.5f, 1.0f);
        bottom.setGradientRadius(radius);
        final android.graphics.drawable.GradientDrawable top = new android.graphics.drawable.GradientDrawable();
        top.setGradientType(android.graphics.drawable.GradientDrawable.RADIAL_GRADIENT);
        top.setGradientCenter(0.5f, 0.0f);
        top.setGradientRadius(radius * 0.8f);
        accentGlow.setBackground(new android.graphics.drawable.LayerDrawable(
                new android.graphics.drawable.Drawable[]{bottom, top}));
        final android.animation.ArgbEvaluator ev = new android.animation.ArgbEvaluator();
        glowAnimator = android.animation.ValueAnimator.ofFloat(0f, 1f);
        glowAnimator.setDuration(700);
        glowAnimator.addUpdateListener(a -> {
            float f = (Float) a.getAnimatedValue();
            int c = (Integer) ev.evaluate(f, start, color);
            int c2 = (Integer) ev.evaluate(f, start2, color2);
            bottom.setColors(new int[]{(c & 0x00FFFFFF) | 0x88000000, c & 0x00FFFFFF});
            top.setColors(new int[]{(c2 & 0x00FFFFFF) | 0x55000000, c2 & 0x00FFFFFF});
        });
        glowAnimator.start();
    }

    /** The sliders and switches of Settings → Looks. */
    private void applyLooksPrefs(SharedPreferences prefs) {
        if (!edgesAttached) {
            edgesAttached = true;
            if (newVerticalClock != null) GlassEdge.attach(newVerticalClock, 16);
            if (newSidebarTopGroup != null) GlassEdge.attach(newSidebarTopGroup, 16);
            if (newHeaderContainer != null) GlassEdge.attach(newHeaderContainer, 16);
            if (newLyricsContainer != null) lyricsEdge = GlassEdge.attach(newLyricsContainer, 22);
        }
        GlassEdge.setAllShown(prefs.getBoolean(SettingsActivity.PREF_GLASS_EDGE, true));
        journeyOn = prefs.getBoolean(SettingsActivity.PREF_COLOR_JOURNEY, true);
        bgCrossfade = prefs.getBoolean(SettingsActivity.PREF_BG_CROSSFADE, true);
        readabilityOn = prefs.getBoolean(SettingsActivity.PREF_READABILITY, true);
        applyReadability(BackgroundBlur.lastLuma);
        titleAccentOn = prefs.getBoolean(SettingsActivity.PREF_TITLE_ACCENT, true);
        boolean trailOn = prefs.getBoolean(SettingsActivity.PREF_PROGRESS_TRAIL, true);
        GlowProgressBar.trail = trailOn;
        timeEndingOn = trailOn;
        if (newLinearProgressBar != null) newLinearProgressBar.invalidate();
        if (newTitleAccent != null) newTitleAccent.setVisibility(titleAccentOn ? View.VISIBLE : View.GONE);
        paintTitleAccent(lastAppliedThemeColor == -1 ? 0 : lastAppliedThemeColor);
        timeEnding = !timeEndingOn && timeEnding;
        updateTimeEnding(progressMs, true);
        if (backgroundGrain != null) backgroundGrain.setVisibility(prefs.getBoolean(SettingsActivity.PREF_BG_GRAIN, true) ? View.VISIBLE : View.GONE);
        com.almog.spotifytablet.lyrics.mobile.canvas.LyricsTheme theme =
                com.almog.spotifytablet.lyrics.mobile.canvas.LyricsTheme.INSTANCE;
        theme.setActiveBar(prefs.getBoolean(SettingsActivity.PREF_ACTIVE_BAR, true));
        theme.setFallAway(prefs.getBoolean(SettingsActivity.PREF_FALL_AWAY, true));
        theme.setContrastPct(prefs.getInt(SettingsActivity.PREF_LYRIC_CONTRAST, 60));
        theme.setLineLanding(prefs.getBoolean(SettingsActivity.PREF_LINE_LANDING, false));
        theme.setNoteStretch(prefs.getBoolean(SettingsActivity.PREF_NOTE_STRETCH, false));
        int vignette = prefs.getInt(SettingsActivity.PREF_BG_VIGNETTE, 35);
        if (vignette != BackgroundBlur.vignettePct) {
            BackgroundBlur.vignettePct = vignette;
            lastBlurredTrackId = ""; // the next update blurs the cover again with the new edge
        }
        theme.setLineGrowPct(prefs.getInt(SettingsActivity.PREF_LINE_GROW, 4));
        theme.setChorusGrowPct(prefs.getInt(SettingsActivity.PREF_CHORUS_GROW, 16));
        theme.setTintPct(prefs.getInt(SettingsActivity.PREF_ACCENT_STRENGTH, 55));
        boolean glow = prefs.getBoolean(SettingsActivity.PREF_GLOW, true);
        int glowPct = prefs.getInt(SettingsActivity.PREF_GLOW_STRENGTH, 100);
        if (glow != glowOn || glowPct != glowStrengthPct) {
            glowOn = glow;
            glowStrengthPct = glowPct;
            glowTargetAlpha = -1f;
            if (accentGlow != null && glowColor != 0) accentGlow.setVisibility(glowOn ? View.VISIBLE : View.GONE);
        }
        momentHoldMs = prefs.getInt(SettingsActivity.PREF_SONG_MOMENT_TENTHS, 19) * 100;
        int panel = prefs.getInt(SettingsActivity.PREF_PANEL_STRENGTH, 8);
        boolean panelOn = prefs.getBoolean(SettingsActivity.PREF_LYRICS_PANEL, true) && panel > 0;
        if (panel != panelStrengthPct) panelStrengthPct = panel;
        panelWanted = panelOn;
        applyLyricsPanel(panelWanted && !playerCentered);
        int posterW = prefs.getInt(SettingsActivity.PREF_POSTER_WIDTH, 55);
        {
            posterWidthPct = posterW;
            if (posterCover != null && posterCover.getLayoutParams() instanceof androidx.constraintlayout.widget.ConstraintLayout.LayoutParams) {
                androidx.constraintlayout.widget.ConstraintLayout.LayoutParams lp =
                        (androidx.constraintlayout.widget.ConstraintLayout.LayoutParams) posterCover.getLayoutParams();
                if (Math.abs(lp.matchConstraintPercentWidth - posterW / 100f) > 0.001f) {
                    lp.matchConstraintPercentWidth = posterW / 100f;
                    posterCover.setLayoutParams(lp);
                }
            }
        }
    }

    /** The frosted panel behind the lyrics (Modern and Poster layouts). */
    private void applyLyricsPanel(boolean on) {
        if (newLyricsContainer == null) return;
        panelShown = on;
        if (lyricsEdge != null) lyricsEdge.setShown(on && getSharedPreferences(Constants.PREF_NAME, MODE_PRIVATE).getBoolean(SettingsActivity.PREF_GLASS_EDGE, true));
        int pad = on ? Math.round(10 * getResources().getDisplayMetrics().density) : 0;
        if (on) {
            // The fill follows the strength setting (8% is the original look); the border is a little stronger.
            int fill = Math.min(255, Math.round(panelStrengthPct * 2.55f));
            int line = Math.min(255, fill + 0x10);
            // On a bright background the pale panel would make the white lyrics blend in: it turns dark instead.
            int tone = Math.round(255 * (1f - bgBright));
            int panelFill = Math.min(255, fill + Math.round(bgBright * 0x50));
            android.graphics.drawable.GradientDrawable panel = new android.graphics.drawable.GradientDrawable();
            panel.setColor((panelFill << 24) | (tone << 16) | (tone << 8) | tone);
            panel.setStroke(Math.max(1, Math.round(getResources().getDisplayMetrics().density)), (line << 24) | 0xFFFFFF);
            panel.setCornerRadius(22 * getResources().getDisplayMetrics().density);
            newLyricsContainer.setBackground(panel);
        } else {
            newLyricsContainer.setBackground(null);
        }
        newLyricsContainer.setPadding(pad, pad, pad, pad);
    }

    /** The square cover casts a soft shadow in the accent color (null puts the plain look back). */
    private void applyCoverShadow(Integer accent) {
        if (newAlbumArt == null || android.os.Build.VERSION.SDK_INT < 28) return;
        float d = getResources().getDisplayMetrics().density;
        if (accent == null) {
            newAlbumArt.setElevation(0f);
            newAlbumArt.setOutlineSpotShadowColor(Color.BLACK);
            newAlbumArt.setOutlineAmbientShadowColor(Color.BLACK);
            return;
        }
        // The shadow falls outside the picture, so the views around it must not clip it.
        View p = newAlbumFrame;
        for (int i = 0; i < 2 && p != null; i++) {
            if (p instanceof ViewGroup) ((ViewGroup) p).setClipChildren(false);
            p = p.getParent() instanceof View ? (View) p.getParent() : null;
        }
        newAlbumArt.setElevation(18 * d);
        newAlbumArt.setOutlineSpotShadowColor(accent);
        newAlbumArt.setOutlineAmbientShadowColor(accent);
    }

    /** A ring in the accent color shows while a transport button is pressed (null puts the plain buttons back). */
    private void applyButtonRings(Integer accent) {
        View[] buttons = {newBtnPrev, newBtnPlayPause, newBtnNext, btnPrev, btnPlayPause, btnNext};
        for (View b : buttons) {
            if (b == null) continue;
            if (accent == null) { b.setForeground(null); continue; }
            android.graphics.drawable.GradientDrawable ring = new android.graphics.drawable.GradientDrawable();
            ring.setShape(android.graphics.drawable.GradientDrawable.OVAL);
            ring.setColor((accent & 0x00FFFFFF) | 0x2A000000);
            ring.setStroke(Math.round(3 * getResources().getDisplayMetrics().density), (accent & 0x00FFFFFF) | 0xDD000000);
            android.graphics.drawable.StateListDrawable states = new android.graphics.drawable.StateListDrawable();
            states.addState(new int[]{android.R.attr.state_pressed}, ring);
            states.addState(new int[]{}, new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
            b.setForeground(states);
        }
    }

    // "Cover colors": 2-3 colors taken from the cover, used for the lyrics, progress bar, borders and the clock minutes.
    private boolean coverThemeOn = true;
    private int coverAccent = 0;
    private volatile int coverThemeGeneration = 0;

    /** Finds the new cover's colors on the blur worker (a small copy of the cover), then applies them. */
    private void updateCoverTheme(String img) {
        if (!coverThemeOn) return;
        if (img == null || img.isEmpty() || isDestroyed() || isFinishing()) { applyCoverColors(null); return; }
        final int generation = ++coverThemeGeneration;
        Glide.with(glideContext()).asBitmap().disallowHardwareConfig().override(160, 160).load(img)
                .into(new CustomTarget<Bitmap>() {
                    @Override
                    public void onResourceReady(@NonNull Bitmap resource, Transition<? super Bitmap> transition) {
                        BLUR_EXECUTOR.execute(() -> {
                            if (generation != coverThemeGeneration) return; // a newer cover is already waiting
                            final int[] colors;
                            try { colors = CoverTheme.extract(resource); } catch (Throwable t) { return; }
                            runOnUiThread(() -> {
                                if (isDestroyed() || generation != coverThemeGeneration) return;
                                applyCoverColors(colors);
                            });
                        });
                    }

                    @Override public void onLoadCleared(Drawable placeholder) {}
                });
    }

    /** null puts every color back to what it was before the feature. */
    private void applyCoverColors(int[] colors) {
        boolean on = coverThemeOn && colors != null;
        coverColors = on ? colors : null;
        journeyStep = -1;
        coverAccent = on ? colors[0] : 0;
        com.almog.spotifytablet.lyrics.mobile.canvas.LyricsTheme.INSTANCE.setAccentArgb(on ? colors[0] : 0);
        com.almog.spotifytablet.lyrics.mobile.canvas.LyricsTheme.INSTANCE.setAccent2Argb(on ? colors[2] : 0);
        if (clockMinuteView != null) clockMinuteView.setTextColor(on ? colors[1] : Color.WHITE);
        setAccentGlow(on ? colors[0] : 0, on ? colors[1] : 0);
        applyCoverShadow(on ? Integer.valueOf(colors[0]) : null);
        // A slightly richer, darker blurred cover, so the lyrics stand out instead of sitting on a milky gray.
        if (backgroundBlur != null) {
            if (on) {
                android.graphics.ColorMatrix cm = new android.graphics.ColorMatrix();
                cm.setSaturation(1.3f);
                android.graphics.ColorMatrix dark = new android.graphics.ColorMatrix(new float[]{
                        0.8f, 0, 0, 0, 0,
                        0, 0.8f, 0, 0, 0,
                        0, 0, 0.8f, 0, 0,
                        0, 0, 0, 1, 0});
                cm.postConcat(dark);
                backgroundBlur.setColorFilter(new android.graphics.ColorMatrixColorFilter(cm));
            } else {
                backgroundBlur.clearColorFilter();
            }
        }
        applyButtonRings(on ? Integer.valueOf(colors[0]) : null);
        updateSourceTheme(mediaSource);
    }

    private void updateSourceTheme(String source) {
        String tempEffectiveSource = source;
        if ("auto".equals(source)) {
            tempEffectiveSource = currentAutoEffectiveSource;
        }
        final String effectiveSource = tempEffectiveSource;

        final int sourceColor = android.graphics.Color.parseColor("spotify".equals(effectiveSource) ? "#1DB954"
                : "browser".equals(effectiveSource) ? "#FF5A4F" : "#A259FF");
        // "Cover colors": the cover's accent replaces the source's color for the progress bar and borders.
        final int themeColor = (coverThemeOn && coverAccent != 0) ? coverAccent : sourceColor;
        int sourceBtnColor = android.graphics.Color.parseColor(
                "auto".equals(source) ? "#007BFF" : ("spotify".equals(source) ? "#1DB954" : "#A259FF")
        );
        String indicatorIcon = "auto".equals(source) ? "🔵" : ("spotify".equals(source) ? "🟢" : "🟣");

        // Skip all view updates if neither the color nor the source label changed.
        // This avoids 12+ setTextColor/setIconTint/mutate() invalidations every poll cycle.
        if (themeColor == lastAppliedThemeColor && source.equals(lastAppliedSource)) {
            return;
        }
        lastAppliedThemeColor = themeColor;
        paintTitleAccent(themeColor);
        lastAppliedSource = source;

        runOnUiThread(() -> {
            // Media source buttons removed from UI — now controlled via SettingsActivity
            if (btnPlayPause != null) btnPlayPause.setTextColor(themeColor);
            if (btnNext != null) btnNext.setTextColor(themeColor);
            if (btnPrev != null) btnPrev.setTextColor(themeColor);
            if (btnVolUp != null) btnVolUp.setIconTint(ColorStateList.valueOf(themeColor));
            if (btnVolDown != null) btnVolDown.setIconTint(ColorStateList.valueOf(themeColor));

            // New layout: playback buttons are kept pure white for clean aesthetic
            if (newBtnPlayPause != null) newBtnPlayPause.setTextColor(Color.WHITE);
            if (newBtnNext != null) newBtnNext.setTextColor(Color.WHITE);
            if (newBtnPrev != null) newBtnPrev.setTextColor(Color.WHITE);
            if (newBtnVolUp != null) newBtnVolUp.setIconTint(ColorStateList.valueOf(Color.WHITE));
            if (newBtnVolDown != null) newBtnVolDown.setIconTint(ColorStateList.valueOf(Color.WHITE));

            if (btnToggleUpdates != null) btnToggleUpdates.setTextColor(themeColor);
            if (newBtnToggleUpdates != null) newBtnToggleUpdates.setTextColor(themeColor);
            if (btnToggleUpdatesAOD != null) btnToggleUpdatesAOD.setTextColor(themeColor);

            // Progress bar indicator & framing ring
            if (progressBar != null) {
                progressBar.setProgressTintList(ColorStateList.valueOf(themeColor));
                Drawable progressDrawable = progressBar.getProgressDrawable();
                if (progressDrawable != null) {
                    progressDrawable.mutate().setTintList(ColorStateList.valueOf(themeColor));
                }
            }
            if (newLinearProgressBar != null) {
                newLinearProgressBar.setProgressTintList(ColorStateList.valueOf(themeColor));
            }

            // Fix: Update stroke border programmatically for containers
            applyStrokeBorderOnly(headerContainer, themeColor);
            applyStrokeBorderOnly(lightControlContainer, themeColor);
            applyStrokeBorderOnly(verticalClock, themeColor);
            applyStrokeBorderOnly(songInfoRow, themeColor);
            applyStrokeBorderOnly(volumeTextViewContainer, themeColor);
        });
    }

    private void applyStrokeBorderOnly(View view, int strokeColor) {
        if (view == null) return;

        Drawable background = view.getBackground();
        if (background instanceof android.graphics.drawable.GradientDrawable) {
            android.graphics.drawable.GradientDrawable shape =
                    (android.graphics.drawable.GradientDrawable) background.mutate();

            // Keeps the layout solid background dark/translucent (#121212 at 90% opacity)
            shape.setColor(android.graphics.Color.parseColor("#E6121212"));

            // Updates the border stroke line to green or purple
            shape.setStroke(10, strokeColor);
        }
    }

    /** For Glide loads that finish after a delay: a destroyed screen can't start one, so fall back to the app. */
    private android.content.Context glideContext() {
        return isDestroyed() ? getApplicationContext() : this;
    }
}
