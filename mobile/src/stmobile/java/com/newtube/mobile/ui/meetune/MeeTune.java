package com.newtube.mobile.ui.meetune;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import android.view.View;

import androidx.annotation.Nullable;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.LifecycleOwner;

import com.liskovsoft.smartyoutubetv2.tv.R;
import com.newtube.mobile.gmie.TasteLearningEngine;
import com.newtube.mobile.ui.common.Motion;

import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.PlaybackPresenter;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * MEETUNE: the music side of MeeTube. Its own settings (prefs "meetune"), its worker, and the
 * music session the player reads: a song played from MeeTune carries a playlist id (the album's,
 * or YouTube Music's radio "RDAMVM" + id), and every video of that playlist - the radio's next
 * songs too - opens in the music player instead of the video one.
 */
public final class MeeTune {
    public static final String EXTRA_MUSIC_SESSION = "com.newtube.mobile.meetune.MUSIC_SESSION";
    private static final String PREF_SESSION_ACTIVE = "music_session_active";
    private static final String PREF_SESSION_VIDEO_ID = "session_video_id";
    private static final String PREF_SESSION_TITLE = "session_title";
    private static final String PREF_SESSION_AUTHOR = "session_author";
    private static final String PREF_SESSION_ART = "session_art";
    private static final String PREF_SESSION_PLAYLIST_ID = "session_playlist_id";

    static final ExecutorService WORKER = Executors.newFixedThreadPool(4);
    /** Serial executor for user mutations (like/subscribe/save) so rapid taps never reorder on the wire. */
    private static final ExecutorService ACTION_SERIAL = Executors.newSingleThreadExecutor(r -> new Thread(r, "meetune-actions"));
    private static final java.util.concurrent.ConcurrentHashMap<String, Integer> LIKE_GEN = new java.util.concurrent.ConcurrentHashMap<>();
    /** Separate pool for Home fan-out subtasks (moods / personal shelves) so {@link #WORKER} never self-deadlocks. */
    private static final ExecutorService BROWSE_WORKER = Executors.newFixedThreadPool(4);
    /** Songs MeeTune handed the player as its radio's next: music, even with no playlist in common. */
    private static final java.util.Set<String> RADIO_NEXT = java.util.Collections.synchronizedSet(new java.util.HashSet<>());

    private static volatile @Nullable Context sAppContext;
    private static volatile boolean sInitialized;
    private static volatile boolean sMusicSessionActive;
    private static volatile boolean sSessionPrefsLoaded;
    private static volatile boolean sExternalVideoLaunch;
    @Nullable
    private static volatile String sSessionTitle;
    @Nullable
    private static volatile String sSessionAuthor;
    @Nullable
    private static volatile String sSessionArt;
    @Nullable
    private static volatile String sResolvedCoverId;
    @Nullable
    private static volatile android.graphics.Bitmap sResolvedCover;
    private static final com.newtube.mobile.ui.signin.UniversalSessionManager.SessionListener SESSION_LISTENER =
            (prev, next) -> notifyAccountChanged();
    private static final List<Runnable> sAccountListeners = new java.util.concurrent.CopyOnWriteArrayList<>();
    private static final List<Runnable> sSessionListeners = new java.util.concurrent.CopyOnWriteArrayList<>();

    static {
        // Defer YouTube history suppression when History Sync is active on an OAuth2-only session so VideoStateController reports playback stats.
        com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers.VideoStateController.sOwnHistory = video ->
                isMusic(video) && (sAppContext == null || !historySync(sAppContext)
                        || MusicApi.hasWebSession(sAppContext)
                        || !com.liskovsoft.youtubeapi.service.YouTubeSignInService.instance().isSigned());
        com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers.VideoStateController.sOwnVolume =
                (context, video) -> isMusic(video) ? volume(context) : null; // issue #272
        // Automix analyzes the next song's opening before the blend: fetch it a minute ahead, not 20 s.
        com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers.VideoLoaderController.sPrefetchLeadMs =
                (context, video) -> context != null && isMusic(video) && automix(context) ? 60_000 : 0;
        com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers.SuggestionsController.sMusicNext = (playing, usual) -> {
            if (!isMusic(playing)) return usual; // a MeeTube video: nothing changes
            Video next = usual;
            if (usual == null || !usual.fromQueue) { // the listener's own queue first, then the radio
                List<Video> radio = upNext(playing);
                if (!radio.isEmpty()) next = radio.get(0);
            }
            if (next != null && next.videoId != null) {
                RADIO_NEXT.add(next.videoId); // it plays as a song too
                registerSessionTrack(sAppContext, next);
                if (sAppContext != null && (usual == null || !usual.fromQueue)) {
                    com.newtube.mobile.gmie.MusicEventTracker.instance(sAppContext).noteProvenance(
                            next.videoId, com.newtube.mobile.gmie.GmieModels.Source.AUTOPLAY,
                            null, playing != null ? playing.videoId : null);
                }
            }
            return next;
        };
    }
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    /** Square art of the songs MeeTune showed, by video id; the player's cover. */
    private static final Map<String, String> ART = java.util.Collections.synchronizedMap(
            new java.util.LinkedHashMap<String, String>(128, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
                    return size() > 500;
                }
            });
    /** The songs MeeTune started or queued, by video id: the music player's menu (album, artist). */
    private static final Map<String, MusicApi.Item> ITEMS = java.util.Collections.synchronizedMap(
            new java.util.LinkedHashMap<String, MusicApi.Item>(128, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, MusicApi.Item> eldest) {
                    return size() > 500;
                }
            });
    /** A page the music player's menu asked for, opened when MeeTune is back on screen. */
    @Nullable
    private static volatile String sOpenOnReturn;
    @Nullable
    private static volatile String sOpenOnReturnTitle;
    @Nullable
    private static volatile String sOpenOnReturnArtist;
    @Nullable
    private static volatile String sPlaylistId;
    /** Songs put in the queue from MeeTune's menu (Play next, Add to queue): they play as MeeTune's too. */
    private static final java.util.Set<String> QUEUED = java.util.Collections.synchronizedSet(new java.util.HashSet<>());
    /**
     * Every song MeeTune played this run. sVideoId alone forgot the last song the moment the next
     * one started, so the last song was saved to MeeTube's History and set aside as MeeTube's video
     * in the mini player.
     */
    private static final java.util.Set<String> SONGS = java.util.Collections.synchronizedSet(new java.util.HashSet<>());
    @Nullable
    private static String sVideoId;

    interface Result<T> {
        void done(@Nullable T value, @Nullable Exception error);
    }

    interface Task<T> {
        T run() throws Exception;
    }

    private MeeTune() {
    }

    /** Registers the persistent universal session listener once at application startup. */
    public static void init(Context context) {
        if (context == null) return;
        sAppContext = context.getApplicationContext();
        restoreSessionFromPrefs(sAppContext);
        com.newtube.mobile.ui.signin.UniversalSessionManager.instance(sAppContext).addListener(SESSION_LISTENER);
        if (sInitialized) return;
        sInitialized = true;
    }

    private static void restoreSessionFromPrefs(@Nullable Context context) {
        if (sSessionPrefsLoaded || context == null) return;
        sSessionPrefsLoaded = true;
        SharedPreferences p = prefs(context);
        if (!p.getBoolean(PREF_SESSION_ACTIVE, false)) return;
        sMusicSessionActive = true;
        String savedId = p.getString(PREF_SESSION_VIDEO_ID, null);
        String savedPlaylistId = p.getString(PREF_SESSION_PLAYLIST_ID, null);
        String savedArt = p.getString(PREF_SESSION_ART, null);
        sSessionTitle = p.getString(PREF_SESSION_TITLE, null);
        sSessionAuthor = p.getString(PREF_SESSION_AUTHOR, null);
        sSessionArt = savedArt;
        if (savedId != null) {
            sVideoId = savedId;
            SONGS.add(savedId);
            if (savedArt != null && !savedArt.isEmpty()) ART.put(savedId, savedArt);
        }
        if (savedPlaylistId != null && !savedPlaylistId.isEmpty()) {
            sPlaylistId = savedPlaylistId;
        }
    }

    public static void addSessionListener(Runnable listener) {
        if (listener != null && !sSessionListeners.contains(listener)) {
            sSessionListeners.add(listener);
        }
    }

    public static void removeSessionListener(Runnable listener) {
        sSessionListeners.remove(listener);
    }

    private static void notifySessionChanged() {
        MAIN.post(() -> {
            for (Runnable listener : sSessionListeners) {
                listener.run();
            }
        });
    }

    public static boolean isMusicSessionActive() {
        restoreSessionFromPrefs(sAppContext);
        return sMusicSessionActive;
    }

    public static void markExternalVideoLaunch() {
        sExternalVideoLaunch = true;
    }

    public static boolean consumeExternalVideoLaunch() {
        boolean pending = sExternalVideoLaunch;
        sExternalVideoLaunch = false;
        return pending;
    }

    public static void startMusicSession(@Nullable Context context, @Nullable Video video) {
        sExternalVideoLaunch = false;
        sMusicSessionActive = true;
        sSessionPrefsLoaded = true;
        registerSessionTrack(context, video);
    }

    public static void registerSessionTrack(@Nullable Context context, @Nullable Video video) {
        Context app = context != null ? context.getApplicationContext() : sAppContext;
        if (app != null && sAppContext == null) sAppContext = app;
        sMusicSessionActive = true;
        sSessionPrefsLoaded = true;
        if (video != null && video.videoId != null) {
            sVideoId = video.videoId;
            SONGS.add(video.videoId);
            RADIO_NEXT.add(video.videoId);
            if (video.playlistId != null && !video.playlistId.isEmpty()) {
                sPlaylistId = video.playlistId;
            }
            String artUrl = ART.get(video.videoId);
            if (artUrl == null && video.cardImageUrl != null && !video.cardImageUrl.isEmpty()) {
                artUrl = video.cardImageUrl;
                ART.put(video.videoId, artUrl);
            }
            sSessionTitle = video.title;
            sSessionAuthor = video.author;
            sSessionArt = artUrl;
        }
        if (app != null) {
            SharedPreferences.Editor ed = prefs(app).edit().putBoolean(PREF_SESSION_ACTIVE, true);
            if (sVideoId != null) ed.putString(PREF_SESSION_VIDEO_ID, sVideoId);
            if (sPlaylistId != null) ed.putString(PREF_SESSION_PLAYLIST_ID, sPlaylistId);
            if (sSessionTitle != null) ed.putString(PREF_SESSION_TITLE, sSessionTitle);
            if (sSessionAuthor != null) ed.putString(PREF_SESSION_AUTHOR, sSessionAuthor);
            if (sSessionArt != null) ed.putString(PREF_SESSION_ART, sSessionArt);
            ed.apply();
        }
        notifySessionChanged();
    }

    public static void pauseActiveMusic() {
        androidx.media3.exoplayer.ExoPlayer player =
                com.newtube.mobile.ui.playback.MiniPlayerBridge.getLivePlayer();
        Video liveVideo = com.newtube.mobile.ui.playback.MiniPlayerBridge.getLiveVideo();
        if (player != null && player.getPlayWhenReady()
                && (isMusicSessionActive() || isMusic(liveVideo))) {
            player.setPlayWhenReady(false);
        }
    }

    public static void syncMiniArt(@Nullable String videoId, @Nullable android.graphics.Bitmap bmp,
                                   @Nullable String artUrl) {
        if (videoId == null) return;
        if (artUrl != null && !artUrl.isEmpty()) {
            ART.put(videoId, artUrl);
            if (videoId.equals(sVideoId)) {
                sSessionArt = artUrl;
            }
        }
        if (bmp != null && !bmp.isRecycled()) {
            sResolvedCoverId = videoId;
            sResolvedCover = bmp;
        } else if (!videoId.equals(sResolvedCoverId)) {
            sResolvedCoverId = null;
            sResolvedCover = null;
        }
        notifySessionChanged();
    }

    @Nullable
    public static android.graphics.Bitmap getResolvedCover(@Nullable String videoId) {
        if (videoId == null) return null;
        android.graphics.Bitmap bmp = sResolvedCover;
        return videoId.equals(sResolvedCoverId) && bmp != null && !bmp.isRecycled() ? bmp : null;
    }

    public static void clearMusicSession(@Nullable Context context) {
        Context app = context != null ? context.getApplicationContext() : sAppContext;
        sMusicSessionActive = false;
        sSessionPrefsLoaded = true;
        sExternalVideoLaunch = false;
        sVideoId = null;
        sPlaylistId = null;
        sSessionTitle = null;
        sSessionAuthor = null;
        sSessionArt = null;
        sResolvedCoverId = null;
        sResolvedCover = null;
        if (app != null) {
            prefs(app).edit()
                    .putBoolean(PREF_SESSION_ACTIVE, false)
                    .remove(PREF_SESSION_VIDEO_ID)
                    .remove(PREF_SESSION_TITLE)
                    .remove(PREF_SESSION_AUTHOR)
                    .remove(PREF_SESSION_ART)
                    .remove(PREF_SESSION_PLAYLIST_ID)
                    .apply();
        }
        notifySessionChanged();
    }

    public static void addAccountListener(Runnable listener) {
        if (!sAccountListeners.contains(listener)) {
            sAccountListeners.add(listener);
        }
    }

    public static void removeAccountListener(Runnable listener) {
        sAccountListeners.remove(listener);
    }

    /** MeeTube to MeeTune: MeeTube blurs and dims away, MeeTune comes in out of the blur. */
    public static void open(Activity from) {
        sHome = null; // a new Home each time MeeTune opens, never the last one again
        closeHomeHint(from); // switched once: the "tap the icon" hint has done its job
        prefetch(from); // Home loads while MeeTube blurs away
        pausePlaying(false); // a MeeTube video doesn't play on into MeeTune
        blurAway(from, () -> {
            from.startActivity(new Intent(from, MeeTuneActivity.class));
            from.overridePendingTransition(R.anim.meetune_switch_enter, R.anim.mobile_stay);
        });
    }

    /** MeeTune back to MeeTube, the same way round: MeeTune blurs away, MeeTube comes back into focus. */
    static void leave(Activity meetune) {
        // a playing song plays on into MeeTube, in its pill there (MeeTubeSongPill, from MiniPlayerBridge.claim)
        closeMeeTubeHint(meetune); // switched back once: its hint has done its job
        blurAway(meetune, () -> {
            // Like issue #171's way back to Browse: the player MeeTune expanded sits between Browse and
            // MeeTune, and a bare finish() put the song's full player on screen over MeeTube.
            meetune.startActivity(new Intent(meetune, com.newtube.mobile.ui.browse.MobileBrowseActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_SINGLE_TOP));
            meetune.finish();
            meetune.overridePendingTransition(0, R.anim.mobile_fade_out);
        });
    }

    /** Pauses the minimized player when it plays the other side's: a MeeTune song ({@code music}) or a MeeTube video. Its card stays, to resume. */
    private static void pausePlaying(boolean music) {
        Video playing = com.newtube.mobile.ui.playback.MiniPlayerBridge.getVideo();
        androidx.media3.exoplayer.ExoPlayer player = com.newtube.mobile.ui.playback.MiniPlayerBridge.getPlayer();
        if (playing != null && player != null && isMusic(playing) == music) {
            player.pause();
        }
    }

    /** The screen being left blurs and dims to its ground, then {@code then}; when it shows again it frosts back in. */
    private static void blurAway(Activity from, Runnable then) {
        View content = from.findViewById(android.R.id.content);
        if (content.getTag(R.id.meetune_switching) != null) return; // a second tap mid-switch
        content.setTag(R.id.meetune_switching, true);
        float radius = 22 * content.getResources().getDisplayMetrics().density;
        ValueAnimator away = ValueAnimator.ofFloat(0f, 1f).setDuration(190);
        away.setInterpolator(Motion.EMPHASIZED_ACCELERATE);
        away.addUpdateListener(a -> {
            float f = (float) a.getAnimatedValue();
            content.setAlpha(1f - 0.75f * f);
            if (Build.VERSION.SDK_INT >= 31 && f > 0.01f) {
                content.setRenderEffect(RenderEffect.createBlurEffect(radius * f, radius * f, Shader.TileMode.CLAMP));
            }
        });
        away.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                then.run();
            }
        });
        // Coming back (MeeTube after MeeTune), the blurred screen comes into focus again.
        ((LifecycleOwner) from).getLifecycle().addObserver(new DefaultLifecycleObserver() {
            private boolean mLeft;

            @Override
            public void onStop(LifecycleOwner owner) {
                mLeft = true;
            }

            @Override
            public void onResume(LifecycleOwner owner) {
                if (!mLeft) return; // the catch-up call when added
                owner.getLifecycle().removeObserver(this);
                content.setTag(R.id.meetune_switching, null);
                Motion.frostIn(content);
            }
        });
        away.start();
    }

    // ----------------------------------------------------------------------------- Home, ready before it opens

    /** Home younger than this shows as it is; older shows at once too, a fresh one loading behind it. */
    private static final long HOME_FRESH_MS = 10 * 60_000L;
    @Nullable
    private static List<MeeTuneAdapter.Row> sHome;
    private static long sHomeAt;
    private static String sHomeAccount = "";
    private static long sHomeTasteGen = -1L;
    private static volatile boolean sForceHomePersonalize;
    private static boolean sHomeLoading;
    private static final List<Runnable> sHomeWaiting = new ArrayList<>();

    /** Cache key identifying the active Web session and/or OAuth2 account, or "" when signed out. */
    public static String accountKey(Context context) {
        return account(context);
    }

    static String account(Context context) {
        com.newtube.mobile.ui.signin.UniversalSessionManager.SessionSnapshot snap =
                com.newtube.mobile.ui.signin.UniversalSessionManager.instance(context).getSnapshot();
        return snap.isSignedIn() ? snap.canonicalIdentity : "";
    }

    private static volatile int sAccountGen;

    /** Called when either main GuTube's OAuth2 account or the Web session signs in, switches, or signs out. */
    public static void notifyAccountChanged() {
        sAccountGen++;
        sHome = null;
        sHomeAccount = "";
        sHomeLoading = false;
        sHomeWaiting.clear();
        sLastRemembered = null;
        LIKED.clear();
        MeeTuneAccountBridge.clearCache();
        AdaptiveSkeletonEngine.clearPageCache();
        if (sAppContext != null) {
            com.newtube.mobile.gmie.PersonalizedFeedRepository.instance(sAppContext).invalidateCache();
        }
        for (Runnable listener : sAccountListeners) {
            MAIN.post(listener);
        }
    }

    static int accountGeneration() {
        return sAppContext != null
                ? (int) com.newtube.mobile.ui.signin.UniversalSessionManager.instance(sAppContext).getSessionGeneration()
                : sAccountGen;
    }

    /** True when either a YouTube Music Web session or main GuTube's OAuth2 account is signed in. */
    static boolean signedIn(Context context) {
        return MusicApi.hasWebSession(context)
                || com.liskovsoft.youtubeapi.service.YouTubeSignInService.instance().isSigned();
    }

    /** Universal sign-in: separate per-tab signed-out mode is disabled. */
    static boolean noAccount(Context context) {
        return false;
    }

    static void setNoAccount(Context context, boolean on) {
        prefs(context).edit().remove("no_account").apply();
    }

    /**
     * Starts loading Home unless it's fresh or already on its way: at the tap that opens MeeTune, so it
     * loads while MeeTube blurs away. Main thread.
     */
    public static void prefetch(Context context) {
        Context app = context.getApplicationContext();
        com.newtube.mobile.ui.signin.UniversalSessionManager sessionManager =
                com.newtube.mobile.ui.signin.UniversalSessionManager.instance(app);
        final long reqSessionGen = sessionManager.getSessionGeneration();
        final String account = account(app);
        long tasteGen = TasteLearningEngine.instance(app).getTasteGeneration();
        boolean fresh = sHome != null && account.equals(sHomeAccount)
                && sHomeTasteGen == tasteGen
                && System.currentTimeMillis() - sHomeAt < HOME_FRESH_MS;
        if (sHomeLoading || fresh) {
            if (sHomeLoading) {
                com.newtube.mobile.gmie.GmieDiagnosticsRepository.instance().incrementDeduplicatedRequest();
                com.newtube.mobile.gmie.GmieObservability.emit(
                        com.newtube.mobile.gmie.GmieDiagnosticEvent.Category.CACHE,
                        "REQUEST_DEDUPLICATED", "HOME", null, "account=" + account, 0L,
                        com.newtube.mobile.gmie.GmieDiagnosticEvent.Outcome.SKIPPED,
                        "Home prefetch already in flight", null);
            } else {
                com.newtube.mobile.gmie.GmieDiagnosticsRepository.instance().incrementCacheHit();
                com.newtube.mobile.gmie.GmieObservability.emit(
                        com.newtube.mobile.gmie.GmieDiagnosticEvent.Category.CACHE,
                        "CACHE_HIT", "HOME", null, "tasteGen=" + tasteGen, 0L,
                        com.newtube.mobile.gmie.GmieDiagnosticEvent.Outcome.SUCCESS,
                        "MeeTune Home cache fresh", null);
            }
            return;
        }
        sHomeLoading = true;
        boolean forcePersonalize = sForceHomePersonalize;
        sForceHomePersonalize = false;
        WORKER.execute(() -> {
            List<MeeTuneAdapter.Row> rows = null;
            MusicApi.HomePage[] first = {null};
            try {
                rows = MeeTuneAdapter.rows(home(app, first, forcePersonalize), false, true);
            } catch (Exception ignored) {
                // the page shows its retry
            }
            List<MeeTuneAdapter.Row> loaded = rows;
            MAIN.post(() -> {
                sHomeLoading = false;
                if (reqSessionGen != sessionManager.getSessionGeneration() || !account.equals(account(app))) {
                    com.newtube.mobile.gmie.GmieObservability.emit(
                            com.newtube.mobile.gmie.GmieDiagnosticEvent.Category.CACHE,
                            "OBSOLETE_RESPONSE_IGNORED", "HOME", null, "reqGen=" + reqSessionGen, 0L,
                            com.newtube.mobile.gmie.GmieDiagnosticEvent.Outcome.SKIPPED,
                            "Discarded stale Home prefetch after session transition", null);
                    sHomeWaiting.clear();
                    return;
                }
                if (loaded != null) {
                    sHome = loaded;
                    sHomeAt = System.currentTimeMillis();
                    sHomeAccount = account;
                    sHomeTasteGen = tasteGen;
                    sHomeChips = movePodcastsChipToEnd(first[0].chips);
                    AdaptiveSkeletonEngine.putCachedEntry(account, "HOME", "__ALL__", "", loaded, tasteGen);
                    com.newtube.mobile.gmie.GmieObservability.emit(
                            com.newtube.mobile.gmie.GmieDiagnosticEvent.Category.CACHE,
                            "CACHE_REFRESH_COMPLETED", "HOME", null, "rows=" + loaded.size() + ",tasteGen=" + tasteGen, 0L,
                            com.newtube.mobile.gmie.GmieDiagnosticEvent.Outcome.SUCCESS,
                            "Refreshed MeeTune Home cache", null);
                    prefetchLikelyMoodChips(app, account, tasteGen, reqSessionGen, sHomeChips);
                }
                List<Runnable> waiting = new ArrayList<>(sHomeWaiting);
                sHomeWaiting.clear();
                for (Runnable then : waiting) then.run();
                if (loaded != null) more(app, loaded, first[0].next);
            });
        });
    }

    static boolean isHomeTasteStale(Context context) {
        if (sHome == null) return false;
        Context app = context.getApplicationContext();
        String account = account(app);
        long tasteGen = TasteLearningEngine.instance(app).getTasteGeneration();
        return !account.equals(sHomeAccount) || sHomeTasteGen != tasteGen;
    }

    static void invalidateHomeCache() {
        sHome = null;
    }

    /** Home's top chips (Feel good, Relax, ..., Podcasts last), from the last Home loaded. */
    static List<MusicApi.Item> sHomeChips = new ArrayList<>();

    @Nullable
    static List<MeeTuneAdapter.Row> peekHome() {
        return sHome;
    }

    private static List<MusicApi.Item> movePodcastsChipToEnd(@Nullable List<MusicApi.Item> chips) {
        if (chips == null || chips.isEmpty()) return new ArrayList<>();
        List<MusicApi.Item> reordered = new ArrayList<>(chips.size());
        List<MusicApi.Item> podcasts = new ArrayList<>();
        for (MusicApi.Item chip : chips) {
            if (chip == null) continue;
            if (isPodcastChip(chip)) {
                podcasts.add(chip);
            } else {
                reordered.add(chip);
            }
        }
        reordered.addAll(podcasts);
        return reordered;
    }

    static boolean isPodcastChip(@Nullable MusicApi.Item chip) {
        if (chip == null) return false;
        if (chip.title != null && "podcasts".equalsIgnoreCase(chip.title.trim())) return true;
        String id = chip.browseId != null ? chip.browseId.toLowerCase(java.util.Locale.ROOT) : "";
        String params = chip.params != null ? chip.params.toLowerCase(java.util.Locale.ROOT) : "";
        return id.contains("podcast") || params.contains("podcast");
    }
    /** MeeTune's screen, handed Home's later shelves as they land (it adds them under the ones shown). */
    @Nullable
    static java.util.function.Consumer<List<MeeTuneAdapter.Row>> sHomeMore;
    /** How many of Home's later pages load: YouTube Music's own Home runs about this long. */
    private static final int HOME_PAGES = 6;

    /**
     * Issue #304: YouTube Music sends Home a few shelves at a time (Quick picks, Listen again...), the
     * rest (Trending, New releases, Mixed for you, Forgotten favorites...) page by page. They load
     * behind the first page, which shows at once, and join {@code home} unless a new Home replaced it.
     */
    private static void more(Context app, List<MeeTuneAdapter.Row> home, @Nullable String token) {
        if (token == null) return;
        WORKER.execute(() -> {
            String next = token;
            for (int i = 0; i < HOME_PAGES && next != null && sHome == home; i++) {
                List<MeeTuneAdapter.Row> rows;
                try {
                    MusicApi.HomePage page = MusicApi.home(app, null, next);
                    MusicApi.filterMusicOnlyShelves(page.shelves, true);
                    if (!MeeTunePersonalization.personalizeMoreShelves(app, page.shelves)) {
                        shuffle(page.shelves);
                    }
                    rows = MeeTuneAdapter.rows(page.shelves, false, false);
                    next = page.next;
                } catch (Exception e) {
                    return; // Home keeps what it has
                }
                MAIN.post(() -> {
                    if (sHome != home || rows.isEmpty()) return;
                    home.addAll(rows);
                    if (sHomeMore != null) sHomeMore.accept(rows);
                });
            }
        });
    }

    private static void shuffle(List<MusicApi.Shelf> shelves) {
        // YouTube Music answers much the same Home each time: each row's picks come in a new order,
        // so every visit and every refresh looks new.
        for (MusicApi.Shelf shelf : shelves) {
            if (shelf.items != null && shelf.items.size() > 2) java.util.Collections.shuffle(shelf.items);
        }
    }

    /**
     * Home's rows for {@code then}: at once when MeeTube already has them for this account (an old
     * copy refreshes behind it, for next time), else when the load in flight lands (null: it failed).
     * {@code force}: a retry or an account switch, never the copy.
     */
    static void home(Activity owner, boolean force, java.util.function.Consumer<List<MeeTuneAdapter.Row>> then) {
        com.newtube.mobile.ui.signin.UniversalSessionManager sessionManager =
                com.newtube.mobile.ui.signin.UniversalSessionManager.instance(owner);
        final long reqSessionGen = sessionManager.getSessionGeneration();
        final String account = account(owner);
        boolean staleTaste = isHomeTasteStale(owner);
        if (force || staleTaste) {
            sHome = null;
            if (force) sForceHomePersonalize = true;
        } else if (sHome != null && account.equals(sHomeAccount)) {
            then.accept(sHome);
            prefetch(owner); // nothing while it's fresh
            return;
        }
        prefetch(owner);
        sHomeWaiting.add(() -> {
            if (owner.isFinishing() || owner.isDestroyed()) return;
            if (reqSessionGen != sessionManager.getSessionGeneration()
                    || !account.equals(account(owner))
                    || (sHome != null && !account.equals(sHomeAccount))) {
                home(owner, true, then); // session changed while load was in flight
                return;
            }
            then.accept(sHome);
        });
    }

    /** YouTube Music's Home, then a "Find Your Mood" row from its moods page, plus OAuth2 personal shelves when needed. */
    private static List<MusicApi.Shelf> home(Context context, MusicApi.HomePage[] first, boolean force) throws Exception {
        java.util.concurrent.Future<List<MusicApi.Shelf>> moods =
                BROWSE_WORKER.submit(() -> MusicApi.browse(context, "FEmusic_moods_and_genres", null));
        java.util.concurrent.Future<List<MusicApi.Shelf>> personal =
                !MusicApi.hasWebSession(context) && com.liskovsoft.youtubeapi.service.YouTubeSignInService.instance().isSigned()
                        ? BROWSE_WORKER.submit(() -> MeeTuneAccountBridge.homePersonalShelves(context)) : null;
        first[0] = MusicApi.home(context, null, null);
        List<MusicApi.Shelf> shelves = first[0].shelves;
        try {
            for (MusicApi.Shelf shelf : moods.get(8, java.util.concurrent.TimeUnit.SECONDS)) {
                if (shelf.allMoods()) {
                    shelf.title = context.getString(R.string.meetune_mood);
                    shelf.moreBrowseId = "FEmusic_moods_and_genres";
                    shelf.moreParams = null;
                    shelves.add(shelf);
                    break;
                }
            }
        } catch (Exception ignored) {
            // Home stands without its moods row.
        }
        if (personal != null) {
            try {
                List<MusicApi.Shelf> accountShelves = personal.get(8, java.util.concurrent.TimeUnit.SECONDS);
                if (accountShelves != null && !accountShelves.isEmpty()) {
                    shelves.addAll(0, accountShelves);
                }
            } catch (Exception ignored) {
            }
        }
        MusicApi.filterMusicOnlyShelves(shelves, true);
        if (!MeeTunePersonalization.personalizeHome(context, shelves, force)) {
            shuffle(shelves);
        }
        return shelves;
    }

    private static final int MAX_PREFETCH_MOODS = 2;
    private static final java.util.Set<String> sPrefetchInFlight =
            java.util.Collections.synchronizedSet(new java.util.HashSet<>());
    private static final java.util.concurrent.ExecutorService PREFETCH_WORKER =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "gmie-mood-prefetch");
                t.setDaemon(true);
                t.setPriority(Thread.NORM_PRIORITY - 2);
                return t;
            });

    static void prefetchLikelyMoodChips(
            Context app,
            String accountKey,
            long tasteGen,
            long reqSessionGen,
            @Nullable List<MusicApi.Item> chips) {
        if (chips == null || chips.isEmpty()) return;
        List<MusicApi.Item> targets = new ArrayList<>(MAX_PREFETCH_MOODS);
        for (MusicApi.Item chip : chips) {
            if (targets.size() >= MAX_PREFETCH_MOODS) break;
            if (chip == null || chip.params == null || isPodcastChip(chip) || AdaptiveDiscoveryChips.isAdaptiveChip(chip)) {
                continue;
            }
            String chipKey = AdaptiveSkeletonEngine.keyForChip(chip);
            AdaptiveSkeletonEngine.CacheEntry existing =
                    AdaptiveSkeletonEngine.getCachedEntry(accountKey, "HOME", chipKey, "");
            if (AdaptiveSkeletonEngine.isEntryFresh(existing, tasteGen, 180_000L)) continue;
            targets.add(chip);
        }
        if (targets.isEmpty()) return;
        PREFETCH_WORKER.execute(() -> {
            for (MusicApi.Item chip : targets) {
                String chipKey = AdaptiveSkeletonEngine.keyForChip(chip);
                String lockKey = accountKey + "|" + chipKey;
                if (!sPrefetchInFlight.add(lockKey)) continue;
                try {
                    List<MeeTuneAdapter.Row> rows = homeChip(app, chip.title, chip.params);
                    if (rows != null && !rows.isEmpty()
                            && reqSessionGen == com.newtube.mobile.ui.signin.UniversalSessionManager
                                    .instance(app).getSessionGeneration()
                            && accountKey.equals(account(app))) {
                        AdaptiveSkeletonEngine.putCachedEntry(
                                accountKey, "HOME", chipKey, "", rows,
                                TasteLearningEngine.instance(app).getTasteGeneration());
                    }
                } catch (Exception ignored) {
                } finally {
                    sPrefetchInFlight.remove(lockKey);
                }
            }
        });
    }

    /** Adaptive discovery chip backed by real catalog search + mood/taste personalization. */
    static List<MeeTuneAdapter.Row> adaptiveChip(Context context, @Nullable String chipTitle, String query) throws Exception {
        List<MusicApi.Shelf> shelves = MusicApi.search(context, query, MusicApi.FILTERS[1]);
        MusicApi.filterMusicOnlyShelves(shelves, true);
        if (!MeeTunePersonalization.personalizeChipShelves(context, chipTitle, shelves)) {
            shuffle(shelves);
        }
        return MeeTuneAdapter.rows(shelves, false, true);
    }

    /** Home filtered by one of its top chips: its first pages, all at once (a chip's Home is short). */
    static List<MeeTuneAdapter.Row> homeChip(Context context, String params) throws Exception {
        return homeChip(context, null, params);
    }

    static List<MeeTuneAdapter.Row> homeChip(Context context, @Nullable String chipTitle, String params) throws Exception {
        MusicApi.HomePage page = MusicApi.home(context, params, null, true);
        List<MusicApi.Shelf> shelves = new ArrayList<>(page.shelves);
        for (int i = 0; i < 2 && page.next != null; i++) { // ponytail: 2 more pages up front, no paging on scroll
            page = MusicApi.home(context, null, page.next, true);
            shelves.addAll(page.shelves);
        }
        if (!MeeTunePersonalization.personalizeChipShelves(context, chipTitle, shelves)) {
            shuffle(shelves);
        }
        List<MeeTuneAdapter.Row> out = MeeTuneAdapter.rows(shelves, false, true);
        if (com.liskovsoft.smartyoutubetv2.tv.BuildConfig.DEBUG) {
            android.util.Log.d("MeeTune_Mood", "homeChip(" + chipTitle + ") shelves=" + shelves.size() + " rows=" + out.size());
        }
        return out;
    }

    static <T> void run(Activity owner, Task<T> task, Result<T> result) {
        WORKER.execute(() -> {
            T value = null;
            Exception error = null;
            try {
                value = task.run();
            } catch (Exception e) {
                error = e;
            }
            T finalValue = value;
            Exception finalError = error;
            MAIN.post(() -> {
                if (!owner.isFinishing() && !owner.isDestroyed()) result.done(finalValue, finalError);
            });
        });
    }

    static void play(Context context, MusicApi.Item item) {
        if (item.videoId == null) return;
        com.newtube.mobile.ui.browse.HomePreview.muteActivePreview();
        ITEMS.put(item.videoId, item);
        if (item.art != null) ART.put(item.videoId, item.art);
        if (!item.videoId.equals(sResolvedCoverId)) {
            sResolvedCoverId = null;
            sResolvedCover = null;
        }
        Video video = video(item);
        offline(context, video);
        sPlaylistId = video.playlistId;
        sVideoId = item.videoId;
        SONGS.add(item.videoId);
        startMusicSession(context, video);
        PlaybackPresenter.instance(context).openVideo(video);
    }

    /** The song's menu's Play next ({@code next}) or Add to queue: MeeTube's playback queue, in the music look. */
    static void queue(Context context, MusicApi.Item item, boolean next) {
        if (item.videoId == null) return;
        ITEMS.put(item.videoId, item);
        if (item.art != null) ART.put(item.videoId, item.art);
        Video video = video(item);
        offline(context, video);
        video.fromQueue = true;
        QUEUED.add(item.videoId);
        com.newtube.mobile.gmie.MusicEventTracker.instance(context).noteProvenance(
                item.videoId, com.newtube.mobile.gmie.GmieModels.Source.QUEUE, null, null);
        if (isMusicSessionActive()) {
            notifySessionChanged();
        }
        com.liskovsoft.smartyoutubetv2.common.app.models.data.Playlist playlist =
                com.liskovsoft.smartyoutubetv2.common.app.models.data.Playlist.instance();
        if (next) playlist.next(video); else playlist.add(video);
    }

    /** A song downloaded on this phone plays from its file: offline too, and with no data used. */
    private static void offline(Context context, Video video) {
        video.localUri = com.newtube.mobile.downloads.DownloadsBridge.instance(context).localSongUri(video.videoId);
        // Else a song whole in the cache (Library's Cached songs) plays from it: no network needed.
        if (video.localUri == null) video.localUri = MeeTuneSongCache.cachedUri(context, video.videoId);
    }

    /** What MeeTune knows of a song (title, artist, cover), or null. */
    @Nullable
    static MusicApi.Item known(String videoId) {
        return ITEMS.get(videoId);
    }

    /** Songs already met in a YouTube Music queue fetched for the player (their art and links are known). */
    private static final java.util.Set<String> RADIO = java.util.Collections.synchronizedSet(new java.util.HashSet<>());
    /** The last queue fetched, in order. */
    private static final List<String> sBatch = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
    /** Songs played lately (newest last): never picked as next again, so a radio can't bounce A, B, A, B. */
    private static final java.util.LinkedHashSet<String> PLAYED = new java.util.LinkedHashSet<>();

    private static void played(String id) {
        synchronized (PLAYED) {
            PLAYED.remove(id);
            PLAYED.add(id);
            if (PLAYED.size() > 200) PLAYED.remove(PLAYED.iterator().next());
        }
    }

    private static boolean wasPlayed(String id) {
        synchronized (PLAYED) {
            return PLAYED.contains(id);
        }
    }

    /**
     * The YouTube Music radio's songs after {@code current} (its Up next, and what plays next), the
     * video twin of a song left out; empty for a MeeTube video or before the radio is in.
     */
    public static List<Video> upNext(@Nullable Video current) {
        List<Video> out = new java.util.ArrayList<>();
        if (!isMusic(current)) return out;
        List<String> snapshot;
        synchronized (sBatch) {
            int at = sBatch.indexOf(current.videoId);
            if (at < 0) return out;
            snapshot = new java.util.ArrayList<>(sBatch.subList(at + 1, sBatch.size()));
        }
        MusicApi.Item playing = ITEMS.get(current.videoId);
        String last = playing != null ? playing.title : current.title;
        for (String id : snapshot) {
            MusicApi.Item item = ITEMS.get(id);
            if (item == null || item.videoId == null || (last != null && last.equals(item.title))
                    || wasPlayed(item.videoId)) continue;
            last = item.title;
            out.add(video(item));
        }
        return out;
    }

    /** The queue page's remove on an AutoPlay song: it leaves the radio's Up next. */
    public static void dropUpNext(String videoId) {
        sBatch.remove(videoId);
    }

    /** The queue page's drag: the AutoPlay songs {@code videoIds} take their old places in this new order. */
    public static void reorderUpNext(List<String> videoIds) {
        synchronized (sBatch) {
            int[] slots = new int[videoIds.size()];
            for (int i = 0; i < slots.length; i++) {
                slots[i] = sBatch.indexOf(videoIds.get(i));
                if (slots[i] < 0) return; // a new batch came in meanwhile
            }
            java.util.Arrays.sort(slots);
            for (int i = 0; i < slots.length; i++) sBatch.set(slots[i], videoIds.get(i));
        }
    }

    /** Not in the last queue, or among its last three: time to ask for the songs after it. */
    private static boolean lastOfBatch(String id) {
        synchronized (sBatch) {
            int at = sBatch.indexOf(id);
            return at < 0 || at >= sBatch.size() - 3;
        }
    }

    /**
     * The playing song's album and artist (the player's menu's Open album and Open artist), and the
     * queue YouTube Music builds around it: each song's square art, title and links, so a radio's
     * next songs show their album covers, not their videos' stills, as soon as they play. Asked once
     * per batch: a song from the last queue fetched asks nothing more until the queue runs past it.
     */
    public static void learn(Activity activity, Video video) {
        if (video == null || video.videoId == null) return;
        String id = video.videoId;
        played(id);
        MusicApi.Item known = ITEMS.get(id);
        boolean knowsSong = known != null && known.albumId != null && known.artistId != null;
        // A new queue only when this one runs out: another fetched mid-queue (for a song's album) is
        // that song's own radio, which leads back to the song before it.
        boolean refill = lastOfBatch(id) || upNext(video).isEmpty(); // or all that is left has played
        if (knowsSong && RADIO.contains(id) && !refill) return;
        String playlistId = video.playlistId;
        run(activity, () -> {
            List<MusicApi.Item> queue = MusicApi.radio(activity, id, playlistId);
            if (refill && queue != null) {
                MeeTunePersonalization.personalizeRadioQueue(activity, id, queue);
            }
            return queue;
        }, (queue, error) -> {
            if (queue == null || queue.isEmpty()) return;
            MusicApi.Item found = null;
            synchronized (sBatch) {
                if (refill) sBatch.clear();
                for (MusicApi.Item song : queue) {
                    RADIO.add(song.videoId);
                    if (refill) sBatch.add(song.videoId);
                    if (song.videoId.equals(id)) {
                        if (found == null) found = song;
                        continue;
                    }
                    if (!ITEMS.containsKey(song.videoId)) ITEMS.put(song.videoId, song);
                    if (song.art != null && !ART.containsKey(song.videoId)) ART.put(song.videoId, song.art);
                }
            }
            // The next songs' covers onto the phone now: a skip, however quick, finds its cover there.
            int ahead = 0;
            for (Video next : upNext(video)) {
                if (ahead++ == 6) break;
                com.bumptech.glide.Glide.with(activity.getApplicationContext()).downloadOnly().load(artHighRes(next)).preload();
            }
            if (found == null) return;
            MusicApi.Item item = ITEMS.get(id);
            if (item == null) {
                item = item(video);
                ITEMS.put(id, item);
            }
            if (item.albumId == null) {
                item.albumId = found.albumId;
                item.album = found.album;
            }
            if (item.artistId == null) item.artistId = found.artistId;
            if (item.artist == null) item.artist = found.artist;
            if (item.durationMs <= 0 && found.durationMs > 0) item.durationMs = found.durationMs;
            if (item.duration == null && found.duration != null) item.duration = found.duration;
            com.newtube.mobile.gmie.GmieModels.TrackSnapshot enriched = trackSnapshot(item, video);
            com.newtube.mobile.gmie.MusicEventTracker.instance(activity).updateTrackMetadata(enriched);
            if (activity instanceof com.newtube.mobile.ui.playback.MobilePlaybackActivity) {
                ((com.newtube.mobile.ui.playback.MobilePlaybackActivity) activity)
                        .notifyGmieMetadataEnriched(enriched);
            }
        });
    }

    /** Convert to video: the song's video in MeeTube's player, picture on; it plays as a MeeTube video now. */
    static void watch(Context context, MusicApi.Item item) {
        if (item.videoId == null) return;
        QUEUED.remove(item.videoId);
        RADIO_NEXT.remove(item.videoId);
        SONGS.remove(item.videoId);
        clearMusicSession(context);
        Video video = Video.from(item.videoId);
        video.title = item.title;
        video.author = artist(item.subtitle);
        PlaybackPresenter.instance(context).openVideo(video);
        MeeTuneActivity.closeUnderPlayer(); // Back from the video goes to MeeTube, not MeeTune
    }

    /** Remove from cache: the song's streams the player kept on disk; how many it found (0: none cached). */
    static int uncache(Context context, String videoId) {
        com.liskovsoft.mediaserviceinterfaces.data.MediaItemFormatInfo info =
                com.liskovsoft.youtubeapi.service.YouTubeMediaItemService.instance().getFormatInfoObserve(videoId).blockingFirst();
        List<String> urls = new java.util.ArrayList<>();
        if (info != null && info.getAdaptiveFormats() != null) {
            for (com.liskovsoft.mediaserviceinterfaces.data.MediaFormat format : info.getAdaptiveFormats()) urls.add(format.getUrl());
        }
        return com.newtube.mobile.player.Media3PlayerCache.remove(context, urls);
    }

    /** A song as MeeTube's video: what plays it, and what its Add to playlist saves. */
    static Video video(MusicApi.Item item) {
        Video video = Video.from(item.videoId);
        video.title = item.title;
        video.author = artist(item.subtitle);
        video.cardImageUrl = item.art;
        video.playlistId = item.playlistId != null ? item.playlistId : "RDAMVM" + item.videoId;
        return video;
    }

    /** "Artist • Album • 3:21" -> "Artist". */
    static String artist(@Nullable String subtitle) {
        if (subtitle == null) return null;
        int dot = subtitle.indexOf(" • ");
        return dot > 0 ? subtitle.substring(0, dot) : subtitle;
    }

    /** The Library's Downloads card and page: not a YouTube Music page, read off this phone's downloads. */
    static final String DOWNLOADS = "meetune:downloads";
    /** The Library's Cached songs card and page: the songs whole in the player's cache (MeeTuneSongCache). */
    static final String CACHED = "meetune:cached";

    /** The song's MeeTune download (done, coming or failed), or null when it has none. */
    @androidx.annotation.Nullable
    static com.newtube.mobile.downloads.DownloadItem songDownload(Context context, String videoId) {
        for (com.newtube.mobile.downloads.DownloadItem download
                : com.newtube.mobile.downloads.DownloadRegistry.instance(context).items()) {
            if (download.song && download.videoId != null && download.videoId.equals(videoId)) return download;
        }
        return null;
    }

    /** A download's state on its song: the subtitle, and for the cover how far it is and how fast. */
    static void fillDownload(Context context, MusicApi.Item item, com.newtube.mobile.downloads.DownloadItem download) {
        boolean coming = !download.isDone() && !download.isFailed();
        int percent = Math.max(0, download.progressPercent());
        boolean moving = download.state == com.newtube.mobile.downloads.DownloadItem.STATE_DOWNLOADING
                && download.bytesPerSec >= 1f;
        String state;
        if (download.isFailed()) {
            state = context.getString(R.string.meetune_download_failed);
        } else if (download.state == com.newtube.mobile.downloads.DownloadItem.STATE_PAUSED) {
            state = context.getString(R.string.mobile_download_badge_paused) + " • " + percent + "%";
        } else if (download.state == com.newtube.mobile.downloads.DownloadItem.STATE_QUEUED) {
            state = context.getString(R.string.mobile_download_badge_queued);
        } else if (coming) {
            state = context.getString(R.string.meetune_downloading, percent);
        } else {
            state = null;
        }
        long left = moving ? download.secondsLeft() : -1;
        if (left >= 0) {
            state += " • " + context.getString(R.string.mobile_download_time_left,
                    left >= 3600 ? left / 3600 + ":" + String.format(java.util.Locale.ROOT, "%02d:%02d", left / 60 % 60, left % 60)
                            : left / 60 + ":" + String.format(java.util.Locale.ROOT, "%02d", left % 60));
        }
        item.subtitle = state == null ? download.author
                : download.author != null ? download.author + " • " + state : state;
        item.downloadPercent = coming ? percent : -1;
        item.downloadSpeed = moving
                ? com.newtube.mobile.downloads.DownloadOptions.formatBytes(Math.round(download.bytesPerSec)) + "/s" : null;
    }

    /** The songs downloaded from MeeTune, newest first, one shelf; a song still coming says how far it is. */
    static List<MusicApi.Shelf> downloads(Context context) {
        MusicApi.Shelf shelf = new MusicApi.Shelf();
        for (com.newtube.mobile.downloads.DownloadItem download
                : com.newtube.mobile.downloads.DownloadRegistry.instance(context).itemsNewestFirst()) {
            if (!download.song) continue;
            MusicApi.Item item = new MusicApi.Item();
            item.kind = MusicApi.SONG;
            item.videoId = download.videoId;
            item.title = download.title;
            item.artist = download.author;
            fillDownload(context, item, download);
            item.art = download.thumbPath != null && new java.io.File(download.thumbPath).exists()
                    ? download.thumbPath : download.thumbUrl;
            if (download.durationMs > 0) {
                long s = download.durationMs / 1000;
                item.duration = s / 60 + ":" + String.format(java.util.Locale.US, "%02d", s % 60);
            }
            shelf.items.add(item);
        }
        List<MusicApi.Shelf> shelves = new java.util.ArrayList<>();
        if (!shelf.items.isEmpty()) shelves.add(shelf);
        return shelves;
    }

    /** The Library's History card and page: the songs played in MeeTune, on this phone only. */
    static final String HISTORY = "meetune:history";
    private static final int HISTORY_MAX = 200;

    /** The music player opened {@code video}: it goes to the top of MeeTune's History. */
    /** MeeTune's screen, told when a song lands in History (its History page reloads). */
    @Nullable
    static Runnable sHistoryChanged;
    @Nullable
    private static volatile String sLastRemembered;

    public static void remember(Context context, Video video) {
        if (video == null || video.videoId == null || video.videoId.equals(sLastRemembered)) return;
        MusicApi.Item item = item(video);
        remember(context, video.videoId, item.title, item.artist != null ? item.artist : artist(item.subtitle), art(video));
    }

    /** A song played in MeeTune (the phone's player or the car's) goes to the top of History. Main thread. */
    static void remember(Context context, String videoId, @Nullable String title, @Nullable String artist,
                         @Nullable String art) {
        if (videoId.equals(sLastRemembered)) return;
        sLastRemembered = videoId;
        // Issue #340: YouTube Music's History is the account's YouTube History, so Settings' "Don't save" stops it too.
        if (webSyncingHistory(context) && com.liskovsoft.smartyoutubetv2.common.prefs.GeneralData.instance(context).isHistorySaved()) { // WEB_REMIX cookies path; OAuth2 path handled by VideoStateController
            Context app = context.getApplicationContext();
            WORKER.execute(() -> {
                try {
                    MusicApi.addToHistory(app, videoId);
                    android.util.Log.d("MeeTune", "History synced: " + videoId);
                } catch (Exception e) {
                    android.util.Log.w("MeeTune", "History sync failed: " + e.getMessage());
                }
            });
        }
        try {
            org.json.JSONArray old = new org.json.JSONArray(prefs(context).getString("history", "[]"));
            org.json.JSONArray now = new org.json.JSONArray();
            now.put(new org.json.JSONObject().put("v", videoId).put("t", title).put("a", artist).put("art", art));
            for (int i = 0; i < old.length() && now.length() < HISTORY_MAX; i++) {
                org.json.JSONObject o = old.optJSONObject(i);
                if (o != null && !videoId.equals(o.optString("v"))) now.put(o);
            }
            prefs(context).edit().putString("history", now.toString()).apply();
            Runnable changed = sHistoryChanged;
            if (changed != null) MAIN.post(changed);
        } catch (org.json.JSONException ignored) {
        }
    }

    static List<MusicApi.Shelf> history(Context context) {
        MusicApi.Shelf shelf = new MusicApi.Shelf();
        try {
            org.json.JSONArray saved = new org.json.JSONArray(prefs(context).getString("history", "[]"));
            for (int i = 0; i < saved.length(); i++) {
                org.json.JSONObject o = saved.getJSONObject(i);
                MusicApi.Item item = new MusicApi.Item();
                item.kind = MusicApi.SONG;
                item.videoId = o.optString("v");
                item.title = o.optString("t", null);
                item.artist = o.optString("a", null);
                item.subtitle = item.artist;
                item.art = o.optString("art", null);
                shelf.items.add(item);
            }
        } catch (org.json.JSONException ignored) {
        }
        List<MusicApi.Shelf> shelves = new java.util.ArrayList<>();
        if (!shelf.items.isEmpty()) shelves.add(shelf);
        return shelves;
    }

    /** The playing song as MeeTune knows it; a radio's next song only by its video's title, artist and cover. */
    static MusicApi.Item item(Video video) {
        MusicApi.Item known = ITEMS.get(video.videoId);
        if (known != null) return known;
        MusicApi.Item item = new MusicApi.Item();
        item.videoId = video.videoId;
        item.title = video.getTitle();
        item.subtitle = video.getAuthor();
        item.art = art(video);
        item.playlistId = video.playlistId;
        return item;
    }

    /** Builds a metadata snapshot from known MeeTune item state and optional Video without inventing fields. */
    public static com.newtube.mobile.gmie.GmieModels.TrackSnapshot trackSnapshot(@Nullable Video video) {
        if (video == null || video.videoId == null) {
            return new com.newtube.mobile.gmie.GmieModels.TrackSnapshot(
                    null, null, null, null, null, null, 0L, null, null);
        }
        return trackSnapshot(ITEMS.get(video.videoId), video);
    }

    public static com.newtube.mobile.gmie.GmieModels.TrackSnapshot trackSnapshot(
            @Nullable MusicApi.Item known, @Nullable Video video) {
        String trackId = known != null && known.videoId != null ? known.videoId
                : (video != null ? video.videoId : null);
        String title = known != null && known.title != null ? known.title
                : (video != null ? video.getTitle() : null);
        String artistId = known != null ? known.artistId : null;
        String artistName = null;
        if (known != null) {
            artistName = known.artist != null ? known.artist : artist(known.subtitle);
        }
        if (artistName == null && video != null) {
            artistName = video.getAuthor();
        }
        String albumId = known != null ? known.albumId : null;
        String albumName = known != null ? known.album : null;
        long durationMs = known != null ? known.durationMs : 0L;
        if (durationMs <= 0L && known != null && known.duration != null) {
            durationMs = MusicApi.parseDurationMs(known.duration);
        }
        String mvt = known != null ? known.musicVideoType : null;
        String artUrl = known != null && known.art != null ? known.art
                : (trackId != null ? ART.get(trackId) : null);
        if (artUrl == null && video != null) {
            artUrl = video.cardImageUrl;
        }
        return new com.newtube.mobile.gmie.GmieModels.TrackSnapshot(
                trackId, title, artistId, artistName, albumId, albumName, durationMs, mvt, artUrl);
    }

    public static com.newtube.mobile.gmie.GmieModels.TrackSnapshot trackSnapshot(
            @Nullable String videoId, @Nullable String title, @Nullable String artist, @Nullable String artUrl) {
        MusicApi.Item known = videoId != null ? ITEMS.get(videoId) : null;
        if (known != null) {
            com.newtube.mobile.gmie.GmieModels.TrackSnapshot base = trackSnapshot(known, null);
            String resolvedTitle = base.title != null ? base.title : com.newtube.mobile.gmie.GmieModels.emptyToNull(title);
            String resolvedArtist = base.artistName != null ? base.artistName : com.newtube.mobile.gmie.GmieModels.emptyToNull(artist);
            String resolvedArt = base.artUrl != null ? base.artUrl : com.newtube.mobile.gmie.GmieModels.emptyToNull(artUrl);
            return new com.newtube.mobile.gmie.GmieModels.TrackSnapshot(
                    base.trackId, resolvedTitle, base.artistId, resolvedArtist,
                    base.albumId, base.albumName, base.durationMs, base.musicVideoType, resolvedArt);
        }
        return new com.newtube.mobile.gmie.GmieModels.TrackSnapshot(
                videoId, com.newtube.mobile.gmie.GmieModels.emptyToNull(title), null,
                com.newtube.mobile.gmie.GmieModels.emptyToNull(artist), null, null, 0L, null,
                com.newtube.mobile.gmie.GmieModels.emptyToNull(artUrl));
    }

    /** Returns the known album name for {@code video}, or null if unavailable. */
    @Nullable
    public static String albumName(@Nullable Video video) {
        if (video == null || video.videoId == null) return null;
        MusicApi.Item known = ITEMS.get(video.videoId);
        return known != null && !android.text.TextUtils.isEmpty(known.album) ? known.album : null;
    }

    /** Not a browse id: the music player's Equalizer row, MeeTune's Equalizer page on return. */
    static final String EQUALIZER = "meetune:equalizer";

    /** Songs liked from the music player this run (YouTube Music's like, not MeeTube's video like). */
    private static final java.util.Set<String> LIKED = java.util.Collections.synchronizedSet(new java.util.HashSet<>());

    /** The song just opened: whether this account already likes it on YouTube Music or YouTube. */
    public static void checkLike(Activity a, @Nullable String videoId, Runnable changed) {
        if (videoId == null || !signedIn(a)) return;
        run(a, () -> MeeTuneAccountBridge.isLiked(a, videoId), (liked, error) -> {
            if (liked == null) return;
            if (liked) LIKED.add(videoId); else LIKED.remove(videoId);
            changed.run();
        });
    }

    public static boolean liked(@Nullable String videoId) {
        return videoId != null && LIKED.contains(videoId);
    }

    /** Runs {@code task} sequentially on {@link #ACTION_SERIAL} and delivers to {@code result} while {@code a} is alive. */
    static <T> void runSerialized(Activity a, Task<T> task, Result<T> result) {
        ACTION_SERIAL.execute(() -> {
            try {
                T value = task.run();
                MAIN.post(() -> {
                    if (!a.isFinishing() && !a.isDestroyed()) result.done(value, null);
                });
            } catch (Exception e) {
                MAIN.post(() -> {
                    if (!a.isFinishing() && !a.isDestroyed()) result.done(null, e);
                });
            }
        });
    }

    /** Releases cached MeeTune browse responses under memory pressure. */
    public static void trimMemory() {
        MusicApi.trimMemory();
    }

    /** Keeps {@link #LIKED} and OAuth2 cache in sync when a song is rated from a menu or Video Player. */
    public static void syncLikedFromMenu(@Nullable String videoId, boolean liked) {
        if (videoId == null) return;
        if (liked) LIKED.add(videoId); else LIKED.remove(videoId);
        MeeTuneAccountBridge.invalidateLikeCache(videoId);
    }

    /** The music player's heart: likes the song on YouTube Music / YouTube, or takes the like back. */
    public static void toggleLike(Activity a, @Nullable String videoId, Runnable changed) {
        if (videoId == null) return;
        if (!signedIn(a)) {
            com.newtube.mobile.ui.common.MobileSnackbar.show(a, R.string.meetune_rate_sign_in);
            return;
        }
        final int gen = LIKE_GEN.merge(videoId, 1, Integer::sum);
        boolean like = !LIKED.contains(videoId);
        if (like) LIKED.add(videoId); else LIKED.remove(videoId);
        changed.run();
        runSerialized(a, () -> MeeTuneAccountBridge.rate(a, videoId, like ? "like" : "removelike"), (ok, error) -> {
            Integer latest = LIKE_GEN.get(videoId);
            boolean isLatest = latest != null && latest == gen;
            if (ok == null) {
                if (isLatest) {
                    if (like) LIKED.remove(videoId); else LIKED.add(videoId);
                    changed.run();
                }
            } else if (like) {
                Video live = com.newtube.mobile.ui.playback.MiniPlayerBridge.getLiveVideo();
                com.newtube.mobile.gmie.MusicEventTracker.instance(a).recordRating(
                        trackSnapshot(known(videoId), live != null && videoId.equals(live.videoId) ? live : null),
                        true,
                        com.newtube.mobile.gmie.GmieModels.Source.PLAYER);
            } else {
                com.newtube.mobile.gmie.MusicEventTracker.instance(a).notifyRatingCleared(videoId);
            }
            if (isLatest) {
                com.newtube.mobile.ui.common.MobileSnackbar.show(a, ok == null ? R.string.meetune_rate_failed
                        : like ? R.string.meetune_liked_done : R.string.meetune_unliked);
            }
        });
    }

    static void openOnReturn(String browseId) {
        openOnReturn(browseId, null, null);
    }

    static void openOnReturn(String browseId, @Nullable String title, @Nullable String artist) {
        sOpenOnReturnTitle = title;
        sOpenOnReturnArtist = artist;
        sOpenOnReturn = browseId;
    }

    @Nullable
    static String takeOpenOnReturn() {
        String browseId = sOpenOnReturn;
        sOpenOnReturn = null;
        return browseId;
    }

    @Nullable
    static String takeOpenOnReturnTitle() {
        String title = sOpenOnReturnTitle;
        sOpenOnReturnTitle = null;
        return title;
    }

    @Nullable
    static String takeOpenOnReturnArtist() {
        String artist = sOpenOnReturnArtist;
        sOpenOnReturnArtist = null;
        return artist;
    }

    /** A song picked from the music player's Up next stays in the music look. */
    public static void keep(Video video) {
        if (video != null) {
            registerSessionTrack(sAppContext, video);
        }
    }

    /** True while {@code video} is a song MeeTune started (or its radio's next one). */
    public static boolean isMusic(@Nullable Video video) {
        if (video == null) return false;
        restoreSessionFromPrefs(sAppContext);
        return SONGS.contains(video.videoId) || QUEUED.contains(video.videoId) || RADIO_NEXT.contains(video.videoId)
                || (sVideoId != null && sVideoId.equals(video.videoId))
                || (sPlaylistId != null && sPlaylistId.equals(video.playlistId));
    }

    /** The player's cover: MeeTune's square art when it has it, else the video's own still. */
    public static String art(Video video) {
        String art = ART.get(video.videoId);
        return art != null ? art : "https://i.ytimg.com/vi/" + video.videoId + "/maxresdefault.jpg";
    }

    /** High-res full-screen player cover (=w1600-h1600-l90-rj for googleusercontent/ggpht; maxresdefault for ytimg). */
    public static String artHighRes(@Nullable Video video) {
        if (video == null || video.videoId == null) return "";
        String art = artSourceUrl(video);
        if (art == null) {
            return "https://i.ytimg.com/vi/" + video.videoId + "/maxresdefault.jpg";
        }
        return highResArtUrl(art, video.videoId, 1600, true);
    }

    /** Secondary high-res fallback (=w1080-h1080 for Google artwork) if 1600px fails. */
    public static String artHighResFallback(@Nullable Video video) {
        if (video == null || video.videoId == null) return "";
        String art = artSourceUrl(video);
        if (art == null) {
            return "https://i.ytimg.com/vi/" + video.videoId + "/sddefault.jpg";
        }
        return highResArtUrl(art, video.videoId, 1080, false);
    }

    /** Original unresized artwork URL recorded for {@code video}, or null. */
    @Nullable
    public static String artOriginal(@Nullable Video video) {
        return video == null ? null : artSourceUrl(video);
    }

    @Nullable
    private static String artSourceUrl(Video video) {
        String art = ART.get(video.videoId);
        if (art != null && !art.isEmpty()) return art;
        String card = video.cardImageUrl;
        if (card != null && !card.isEmpty() && isGoogleArtUrl(card)) return card;
        return null;
    }

    public static boolean isGoogleArtUrl(@Nullable String url) {
        if (url == null || url.isEmpty()) return false;
        return url.contains("googleusercontent.com") || url.contains("yt3.ggpht.com")
                || url.contains("ggpht.com") || url.matches(".*=(?:w\\d+-h\\d+|s\\d+).*");
    }

    private static String highResArtUrl(String url, String videoId, int px, boolean preferRj) {
        if (isGoogleArtUrl(url)) {
            String suffix = "=w" + px + "-h" + px + (preferRj ? "-l90-rj" : "");
            if (url.matches(".*=w\\d+-h\\d+.*")) {
                return url.replaceFirst("=w\\d+-h\\d+[^/?&]*", suffix);
            }
            if (url.matches(".*=s\\d+.*")) {
                return url.replaceFirst("=s\\d+[^/?&]*", suffix);
            }
            return url + suffix;
        }
        if (url.contains("i.ytimg.com/vi/")) {
            return "https://i.ytimg.com/vi/" + videoId + "/maxresdefault.jpg";
        }
        return url;
    }

    @Nullable
    private static java.lang.ref.WeakReference<MeeTuneMiniPill> sPill;
    private static final android.graphics.Rect sPillArt = new android.graphics.Rect();
    private static final android.graphics.Rect sPillText = new android.graphics.Rect();
    private static final android.graphics.Rect sPillBounds = new android.graphics.Rect();

    @Nullable
    private static MeeTuneMiniPill pill() {
        MeeTuneMiniPill pill = sPill != null ? sPill.get() : null;
        // only when the music player minimizes into MeeTune (not into a MeeTube screen over it)
        return pill != null && com.newtube.mobile.ui.playback.MiniPlayerBridge.getMiniHost() instanceof MeeTuneActivity
                ? pill : null;
    }

    /** Full resting screen bounds of MeeTune's bottom mini-pill card when available, else null. */
    @Nullable
    public static android.graphics.Rect pillBounds() {
        return pill() != null && !sPillBounds.isEmpty() ? new android.graphics.Rect(sPillBounds) : null;
    }

    /** Where MeeTune's pill shows its cover (screen pixels) when the player minimizes into it, else null. */
    @Nullable
    public static android.graphics.Rect pillArt() {
        return pill() != null && !sPillArt.isEmpty() ? sPillArt : null;
    }

    /** Where the pill's title and artist sit (screen pixels); valid with {@link #pillArt()}. */
    public static android.graphics.Rect pillText() {
        return sPillText;
    }

    static void setPill(@Nullable MeeTuneMiniPill pill, @Nullable android.graphics.Rect art,
                        @Nullable android.graphics.Rect text, @Nullable android.graphics.Rect bounds) {
        sPill = pill != null ? new java.lang.ref.WeakReference<>(pill) : null;
        if (art != null) sPillArt.set(art); else sPillArt.setEmpty();
        if (text != null) sPillText.set(text); else sPillText.setEmpty();
        if (bounds != null) sPillBounds.set(bounds); else sPillBounds.setEmpty();
    }

    /**
     * The music player minimizing at {@code f} (0: back up or handed off, 1: landed). MeeTune's pill
     * comes up after the finger; {@code carried}: the player flies its own cover and name onto it,
     * so the pill's own stay hidden until it lands.
     */
    /** How far the pill's own cover and name have taken over from the player's at flight fraction {@code f}. */
    public static float handoff(float f) {
        return Math.max(0f, Math.min(1f, (f - 0.8f) / 0.2f));
    }

    public static void flyToPill(float f, @Nullable Video video, boolean playing, boolean carried) {
        MeeTuneMiniPill pill = sPill != null ? sPill.get() : null;
        if (pill != null && (f <= 0f || pill() != null)) pill.fly(f, video, playing, carried);
    }

    // ----------------------------------------------------------------------------- settings

    static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences("meetune", Context.MODE_PRIVATE);
    }

    /** MEETUNE(play mode): after a song, Autoplay (the default), Shuffle, Repeat this song or stop. */
    public static final int[] PLAY_MODES = {
            com.liskovsoft.smartyoutubetv2.common.app.models.playback.manager.PlayerConstants.PLAYBACK_MODE_ALL,
            com.liskovsoft.smartyoutubetv2.common.app.models.playback.manager.PlayerConstants.PLAYBACK_MODE_SHUFFLE,
            com.liskovsoft.smartyoutubetv2.common.app.models.playback.manager.PlayerConstants.PLAYBACK_MODE_ONE,
            com.liskovsoft.smartyoutubetv2.common.app.models.playback.manager.PlayerConstants.PLAYBACK_MODE_PAUSE};

    public static int playMode(Context context) {
        return prefs(context).getInt("play_mode", PLAY_MODES[0]);
    }

    /** The next mode in {@link #PLAY_MODES}, saved; MeeTube's own Autoplay setting stays as it is. */
    public static int nextPlayMode(Context context) {
        int current = playMode(context);
        int next = PLAY_MODES[0];
        for (int i = 0; i < PLAY_MODES.length; i++) {
            if (PLAY_MODES[i] == current) next = PLAY_MODES[(i + 1) % PLAY_MODES.length];
        }
        prefs(context).edit().putInt("play_mode", next).apply();
        return next;
    }

    /** Toggles Shuffle (PLAYBACK_MODE_SHUFFLE <-> previous non-shuffle mode) and returns the new mode. */
    public static int toggleShuffle(Context context) {
        SharedPreferences p = prefs(context);
        int shuffle = com.liskovsoft.smartyoutubetv2.common.app.models.playback.manager.PlayerConstants.PLAYBACK_MODE_SHUFFLE;
        int fallbackAll = com.liskovsoft.smartyoutubetv2.common.app.models.playback.manager.PlayerConstants.PLAYBACK_MODE_ALL;
        int current = playMode(context);
        int next;
        if (current == shuffle) {
            next = p.getInt("non_shuffle_mode", fallbackAll);
            if (next == shuffle) next = fallbackAll;
            p.edit().putInt("play_mode", next).apply();
        } else {
            next = shuffle;
            p.edit().putInt("non_shuffle_mode", current).putInt("play_mode", shuffle).apply();
        }
        return next;
    }

    /** Cycles Repeat cleanly: Off (PAUSE) -> Repeat All (ALL) -> Repeat One (ONE) -> Off (PAUSE). */
    public static int cycleRepeat(Context context) {
        int pause = com.liskovsoft.smartyoutubetv2.common.app.models.playback.manager.PlayerConstants.PLAYBACK_MODE_PAUSE;
        int all = com.liskovsoft.smartyoutubetv2.common.app.models.playback.manager.PlayerConstants.PLAYBACK_MODE_ALL;
        int one = com.liskovsoft.smartyoutubetv2.common.app.models.playback.manager.PlayerConstants.PLAYBACK_MODE_ONE;
        int current = playMode(context);
        int next;
        if (current == all) {
            next = one;
        } else if (current == one) {
            next = pause;
        } else {
            next = all;
        }
        prefs(context).edit().putInt("non_shuffle_mode", next).putInt("play_mode", next).apply();
        return next;
    }

    /** MEETUBE(issue #265): songs' own playback speed, 1x unless picked; a video's speed never touches it. */
    public static float speed(Context context) {
        float speed = prefs(context).getFloat("speed", 1f);
        return speed > 0f ? speed : 1f;
    }

    public static void setSpeed(Context context, float speed) {
        prefs(context).edit().putFloat("speed", speed).apply();
    }

    /** Songs play as sound only (the video track off), as YouTube Music does. Always, since its switch went. */
    public static boolean audioOnly(Context context) {
        return true;
    }

    /** Songs open in MeeTune's music player. Always, since its switch went. */
    public static boolean musicPlayer(Context context) {
        return true;
    }

    /**
     * Home's "tap the icon to switch to MeeTune" hint, and MeeTune Home's twin back to MeeTube: each
     * shows until its X closes it or the user first switches that way ({@link #open} / {@link #leave}).
     */
    public static boolean homeHint(Context context) {
        return !prefs(context).getBoolean("home_hint_closed", false);
    }

    public static void closeHomeHint(Context context) {
        prefs(context).edit().putBoolean("home_hint_closed", true).apply();
    }

    static boolean meeTubeHint(Context context) {
        return !prefs(context).getBoolean("meetube_hint_closed", false);
    }

    static void closeMeeTubeHint(Context context) {
        prefs(context).edit().putBoolean("meetube_hint_closed", true).apply();
    }

    /**
     * Pops a switch hint in under its brand pill and keeps it riding there (the pill moves with its
     * bar). A tap on the hint switches ({@code onTap}); its X closes it for good ({@code onClose}).
     */
    public static void showSwitchHint(Activity activity, android.view.View hint, android.view.View brand,
                                      android.view.View blurSource, int closeId, Runnable onTap, Runnable onClose) {
        if (hint.getVisibility() == android.view.View.VISIBLE) return;
        hint.setOnClickListener(v -> {
            hint.setVisibility(android.view.View.GONE);
            onTap.run();
        });
        hint.findViewById(closeId).setOnClickListener(v -> {
            com.newtube.mobile.ui.common.Haptics.click(v);
            onClose.run();
            hint.animate().alpha(0f).scaleX(0.9f).scaleY(0.9f).setDuration(150)
                    .setInterpolator(com.newtube.mobile.ui.common.Motion.STANDARD)
                    .withEndAction(() -> hint.setVisibility(android.view.View.GONE)).start();
        });
        com.newtube.mobile.ui.common.Glass.blur(hint, blurSource);
        float gap = 8 * activity.getResources().getDisplayMetrics().density;
        int[] at = new int[2];
        int[] home = new int[2];
        hint.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
            @Override
            public boolean onPreDraw() {
                if (hint.getVisibility() != android.view.View.VISIBLE) {
                    hint.getViewTreeObserver().removeOnPreDrawListener(this);
                    return true;
                }
                brand.getLocationInWindow(at);
                ((android.view.View) hint.getParent()).getLocationInWindow(home);
                float x = at[0] - home[0] - hint.getLeft();
                float y = at[1] - home[1] + brand.getHeight() * brand.getScaleY() + gap - hint.getTop();
                if (hint.getTranslationX() != x || hint.getTranslationY() != y) {
                    hint.setTranslationX(x);
                    hint.setTranslationY(y);
                }
                return true;
            }
        });
        hint.setPivotX(0);
        hint.setPivotY(0);
        hint.setAlpha(0f);
        hint.setScaleX(0.8f);
        hint.setScaleY(0.8f);
        hint.setVisibility(android.view.View.VISIBLE);
        hint.animate().alpha(1f).scaleX(1f).scaleY(1f).setStartDelay(400).setDuration(260)
                .setInterpolator(new android.view.animation.OvershootInterpolator(1.5f)).start();
    }

    /**
     * The glowing "MeeTune →" / "MeeTube →" link at the foot of either side's settings: centred bold
     * text with a soft halo.
     */
    public static android.widget.TextView switchLink(Context context, CharSequence text,
                                                     View.OnClickListener onClick) {
        android.widget.TextView link = new android.widget.TextView(context);
        float dp = context.getResources().getDisplayMetrics().density;
        // White on the dark theme (black on the light one, where white would vanish), glowing its own colour.
        int color = androidx.core.content.ContextCompat.getColor(context, R.color.mobile_color_on_surface);
        link.setText(text);
        link.setTextSize(14);
        link.setTypeface(com.newtube.mobile.ui.common.AppFont.bold(link.getContext()));
        link.setLetterSpacing(0.04f);
        link.setTextColor(color);
        link.setShadowLayer(8 * dp, 0, 0, (color & 0x00FFFFFF) | 0xCC000000);
        link.setGravity(android.view.Gravity.CENTER);
        int pad = Math.round(14 * dp);
        link.setPadding(pad, pad, pad, pad);
        link.setOnClickListener(v -> {
            com.newtube.mobile.ui.common.Haptics.click(v);
            Motion.nudge(v);
            onClick.onClick(v);
        });
        return link;
    }

    /** "MeeTune" beside the heart on Home's brand pill; off, the heart alone. */
    static boolean brandName(Context context) {
        return prefs(context).getBoolean("brand_name", true);
    }

    static void setBrandName(Context context, boolean on) {
        prefs(context).edit().putBoolean("brand_name", on).apply();
    }

    /** The name beside the heart, up to 10 characters (Customization); unset, "MeeTune". */
    static String brandLabel(Context context) {
        return com.newtube.mobile.ui.common.BrandLabel.or(prefs(context).getString("brand_label", null),
                context.getString(R.string.meetune_name));
    }

    static void setBrandLabel(Context context, String label) {
        prefs(context).edit().putString("brand_label", label).apply();
    }

    /** Streaming quality, YouTube Music's three: High (the best sound), Normal, Low. */
    static final int STREAM_HIGH = 0;
    static final int STREAM_NORMAL = 1;
    static final int STREAM_LOW = 2;

    static int streamQuality(Context context) {
        return prefs(context).getInt("stream_quality", STREAM_HIGH);
    }

    static void setStreamQuality(Context context, int quality) {
        prefs(context).edit().putInt("stream_quality", quality).apply();
    }

    /** Crossfade between songs, 0 (off: gapless, each song to its end) to 12 seconds. */
    /** MEETUNE(issue #272): songs' own player volume, 0.1 to 2.0 (200%: the volume boost). */
    public static float volume(Context context) {
        return Math.max(0.1f, Math.min(2f, prefs(context).getFloat("volume", 1f)));
    }

    public static void setVolume(Context context, float volume) {
        prefs(context).edit().putFloat("volume", Math.max(0.1f, Math.min(2f, volume))).apply();
    }

    public static int crossfadeSeconds(Context context) {
        return Math.max(0, Math.min(12, prefs(context).getInt("crossfade_s", 0)));
    }

    static void setCrossfadeSeconds(Context context, int seconds) {
        prefs(context).edit().putInt("crossfade_s", Math.max(0, Math.min(12, seconds))).apply();
    }

    /** Automix (Beta): crossfades on the beat, the next song's tempo matched to the playing one's. */
    public static boolean automix(Context context) {
        return prefs(context).getBoolean("automix", false);
    }

    static void setAutomix(Context context, boolean on) {
        prefs(context).edit().putBoolean("automix", on).apply();
    }

    /** Changing song by hand eases the old one out and the new one in (on by default). */
    public static boolean smoothSwitch(Context context) {
        return prefs(context).getBoolean("smooth_switch", true);
    }

    static void setSmoothSwitch(Context context, boolean on) {
        prefs(context).edit().putBoolean("smooth_switch", on).apply();
    }

    /** After the first eased skip, the player shows where to turn it off, until its X closes that. */
    public static void smoothSwitchHint(Context context) {
        if (!prefs(context).getBoolean("smooth_hint_due", false)) prefs(context).edit().putBoolean("smooth_hint_due", true).apply();
    }

    public static boolean showSmoothHint(Context context) {
        return smoothSwitch(context) && prefs(context).getBoolean("smooth_hint_due", false)
                && !prefs(context).getBoolean("smooth_hint_closed", false);
    }

    public static void closeSmoothHint(Context context) {
        prefs(context).edit().putBoolean("smooth_hint_closed", true).apply();
    }

    /** The soft glow behind covers; off spares each frame the glow, for smoother scrolling. */
    static boolean coverGlow(Context context) {
        return prefs(context).getBoolean("cover_glow", true);
    }

    static void setCoverGlow(Context context, boolean on) {
        prefs(context).edit().putBoolean("cover_glow", on).apply();
    }

    /** Songs levelled to the same loudness by YouTube's own value (on by default); off leaves them as recorded. */
    public static boolean loudness(Context context) {
        return prefs(context).getBoolean("loudness", true);
    }

    static void setLoudness(Context context, boolean on) {
        prefs(context).edit().putBoolean("loudness", on).apply();
    }

    /** Home's "Listen again" as Speed dial, pages of 3x3 square tiles as YT Music has it (issue #264). Off: Home as it was. */
    static boolean speedDial(Context context) {
        return prefs(context).getBoolean("speed_dial", false);
    }

    static void setSpeedDial(Context context, boolean on) {
        prefs(context).edit().putBoolean("speed_dial", on).apply();
    }

    /** Streaming quality on mobile data; until picked, the same as on Wi-Fi (what one setting did). */
    static int mobileStreamQuality(Context context) {
        return prefs(context).getInt("stream_quality_mobile", streamQuality(context));
    }

    static void setMobileStreamQuality(Context context, int quality) {
        prefs(context).edit().putInt("stream_quality_mobile", quality).apply();
    }

    /** The phone is on mobile data (or any network it counts by the byte, such as a hotspot). */
    static boolean onMeteredNetwork(Context context) {
        android.net.ConnectivityManager cm = (android.net.ConnectivityManager)
                context.getApplicationContext().getSystemService(Context.CONNECTIVITY_SERVICE);
        return cm != null && cm.isActiveNetworkMetered();
    }

    /**
     * The most a song's sound may take, in bits a second, for the network it streams on now (read at
     * each song's start): Normal stops at AAC's 128k, Low at Opus' 70k.
     */
    public static int maxAudioBitrate(Context context) {
        int quality = onMeteredNetwork(context) ? mobileStreamQuality(context) : streamQuality(context);
        switch (quality) {
            case STREAM_NORMAL: return 135_000;
            case STREAM_LOW: return 72_000;
            default: return Integer.MAX_VALUE;
        }
    }

    /** What a song's Download takes, always sound only: High (AAC 128 kbps) or Low (AAC 48 kbps). */
    static int downloadQuality(Context context) {
        return prefs(context).getInt("download_quality", 0) == com.newtube.mobile.downloads.DownloadPicker.AUDIO_LOW
                ? com.newtube.mobile.downloads.DownloadPicker.AUDIO_LOW : com.newtube.mobile.downloads.AutoDownload.AUDIO;
    }

    static void setDownloadQuality(Context context, int quality) {
        prefs(context).edit().putInt("download_quality", quality).apply();
    }

    /** Whether a song's Download also saves its lyrics, so they show with no internet. */
    static boolean downloadLyrics(Context context) {
        return prefs(context).getBoolean("download_lyrics", true);
    }

    static void setDownloadLyrics(Context context, boolean on) {
        prefs(context).edit().putBoolean("download_lyrics", on).apply();
    }

    /** Issue #305: History is the account's YouTube Music history (read and written), not only the phone's. */
    static boolean historySync(Context context) {
        return prefs(context).getBoolean("history_sync", true);
    }

    static void setHistorySync(Context context, boolean on) {
        prefs(context).edit().putBoolean("history_sync", on).apply();
    }

    /** History syncs now: switched on, and signed in (either OAuth2 or Web session). */
    static boolean syncingHistory(Context context) {
        return historySync(context) && signedIn(context);
    }

    /** History syncs via WEB_REMIX cookies directly. */
    static boolean webSyncingHistory(Context context) {
        return historySync(context) && MusicApi.hasWebSession(context);
    }
}
