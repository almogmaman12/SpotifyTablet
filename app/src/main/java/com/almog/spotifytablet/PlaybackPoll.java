package com.almog.spotifytablet;

import androidx.annotation.NonNull;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongSupplier;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.Request;
import okhttp3.Response;

/**
 * One player refresh. Auto mode joins only the two replies from this round. The worker
 * reads, parses and closes its own response. Only the main executor owns round state.
 * Cancelling a round never touches commands, authorization or other shared-client calls.
 */
final class PlaybackPoll {
    private final Call.Factory http;
    private final Executor main;
    private final Consumer<PlaybackPoll> complete;
    private Call spotifyCall, jellyfinCall;
    private boolean spotifyDone, jellyfinDone, finished;
    JSONObject spotify, jellyfin;
    int spotifyStatus, jellyfinStatus;
    String jellyfinError;
    private Backoff backoff;

    /** A real 429 owns one deadline, even if Jellyfin is slow or this round is cancelled. */
    static final class Backoff {
        private final LongSupplier clock;
        private final long defaultDelayMs;
        private long deadline;

        Backoff(LongSupplier clock, long defaultDelayMs) {
            this.clock = clock;
            this.defaultDelayMs = defaultDelayMs;
        }

        synchronized void limited(String retryAfter) {
            long delay = retryDelay(retryAfter, defaultDelayMs);
            deadline = Math.max(deadline, clock.getAsLong() + delay);
        }

        synchronized long remaining() {
            return Math.max(0L, deadline - clock.getAsLong());
        }
    }

    PlaybackPoll(Call.Factory http, Executor main, String source, Consumer<PlaybackPoll> complete) {
        this.http = http;
        this.main = main;
        this.complete = complete;
        spotifyDone = "jellyfin".equals(source);
        jellyfinDone = !"jellyfin".equals(source) && !"auto".equals(source);
    }

    void start(Consumer<AuthManager.AuthCallback> getToken, Consumer<String> saveToken,
               String server, String key, Function<String, JSONObject> selectSession,
               Backoff backoff) {
        if (finished) return;
        this.backoff = backoff;
        if (!spotifyDone && backoff.remaining() > 0) {
            acceptSpotify(null, 429);
        } else if (!spotifyDone) {
            getToken.accept(new AuthManager.AuthCallback() {
                @Override public void onTokenReceived(String token) {
                    main.execute(() -> {
                        if (finished || spotifyDone || spotifyCall != null) return;
                        saveToken.accept(token);
                        Request request = new Request.Builder()
                                .url("https://api.spotify.com/v1/me/player?additional_types=track,episode")
                                .addHeader("Authorization", "Bearer " + token).build();
                        spotifyCall = http.newCall(request);
                        spotifyCall.enqueue(new Reader(true, null));
                    });
                }
                @Override public void onError(String error) {
                    main.execute(() -> acceptSpotify(null, -1));
                }
            });
        }
        if (jellyfinDone || finished) return;
        if (server == null || server.isEmpty() || key == null || key.isEmpty()) {
            acceptJellyfin(null, -1, null);
            return;
        }
        try {
            String base = server.endsWith("/") ? server.substring(0, server.length() - 1) : server;
            Request request = new Request.Builder().url(base + "/Sessions")
                    .addHeader("Authorization", "MediaBrowser Token=\"" + key + "\"").build();
            jellyfinCall = http.newCall(request);
            jellyfinCall.enqueue(new Reader(false, selectSession));
        } catch (IllegalArgumentException invalidConfiguration) {
            acceptJellyfin(null, -1, null);
        }
    }

    void cancel() {
        if (finished) return;
        finished = true;
        if (spotifyCall != null) spotifyCall.cancel();
        if (jellyfinCall != null) jellyfinCall.cancel();
    }

    private void acceptSpotify(JSONObject root, int code) {
        if (finished || spotifyDone) return;
        spotify = root;
        spotifyStatus = code;
        spotifyDone = true;
        deliverIfReady();
    }

    private void acceptJellyfin(JSONObject session, int code, String error) {
        if (finished || jellyfinDone) return;
        jellyfin = session;
        jellyfinStatus = code;
        jellyfinError = error;
        jellyfinDone = true;
        deliverIfReady();
    }

    private void deliverIfReady() {
        if (!finished && spotifyDone && jellyfinDone) {
            finished = true;
            complete.accept(this);
        }
    }

    boolean spotifyPlaying() {
        return spotify != null && spotify.optBoolean("is_playing", false);
    }

    String activeSource(List<String> priority, String previous, boolean browserPlaying) {
        JSONObject state = jellyfin == null ? null : jellyfin.optJSONObject("PlayState");
        for (String candidate : priority) {
            if (("spotify".equals(candidate) && spotifyPlaying())
                    || ("jellyfin".equals(candidate) && state != null && !state.optBoolean("IsPaused", false))
                    || ("browser".equals(candidate) && browserPlaying)) return candidate;
        }
        return previous;
    }

    static long retryDelay(String header, long fallback) {
        try {
            long seconds = Long.parseLong(header);
            if (seconds > 0 && seconds <= Integer.MAX_VALUE) return seconds * 1000L;
        } catch (NumberFormatException ignored) { }
        return fallback;
    }

    private final class Reader implements Callback {
        private final boolean isSpotify;
        private final Function<String, JSONObject> selectSession;

        Reader(boolean isSpotify, Function<String, JSONObject> selectSession) {
            this.isSpotify = isSpotify;
            this.selectSession = selectSession;
        }

        @Override public void onFailure(@NonNull Call call, @NonNull IOException error) {
            if (call.isCanceled()) return;
            if (isSpotify) main.execute(() -> acceptSpotify(null, 0));
            else main.execute(() -> acceptJellyfin(null, 0, error.getMessage()));
        }

        @Override public void onResponse(@NonNull Call call, @NonNull Response response) {
            int code = response.code();
            JSONObject parsed = null;
            try (Response ignored = response) {
                if (isSpotify && code == 429) backoff.limited(response.header("Retry-After"));
                if (call.isCanceled()) return;
                if (response.isSuccessful() && code != 204 && response.body() != null) {
                    String body = response.body().string();
                    if (!body.isEmpty()) parsed = isSpotify ? new JSONObject(body) : selectSession.apply(body);
                }
            } catch (IOException e) {
                onFailure(call, e);
                return;
            } catch (JSONException ignored) {
                // Treat a malformed player body as a missing result. Always finish this round.
            }
            JSONObject result = parsed;
            if (isSpotify) main.execute(() -> acceptSpotify(result, code));
            else main.execute(() -> acceptJellyfin(result, code, null));
        }
    }
}
