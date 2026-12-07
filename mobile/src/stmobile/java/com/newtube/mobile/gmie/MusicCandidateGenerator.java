package com.newtube.mobile.gmie;

import android.database.sqlite.SQLiteDatabase;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.newtube.mobile.gmie.GmieDiagnosticEvent.Category;
import com.newtube.mobile.gmie.GmieDiagnosticEvent.Outcome;
import com.newtube.mobile.gmie.SessionContextProvider.SearchIntentJourney;
import com.newtube.mobile.gmie.SessionContextProvider.SessionContext;
import com.newtube.mobile.gmie.UserTasteModel.EntityType;
import com.newtube.mobile.gmie.UserTasteModel.ProfileSummary;
import com.newtube.mobile.gmie.UserTasteModel.TastePreference;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Generates real, playable music recommendation candidates for GuTube Music
 * by querying {@link CatalogGateway} seeded from the active account's learned
 * {@link UserTasteModel} preferences.
 *
 * <p>Never fabricates tracks, IDs, or playback metadata, and never runs network
 * calls on the main thread.
 */
public final class MusicCandidateGenerator {
    public static final int KIND_SONG = 0;
    public static final int KIND_CARD = 1;

    private static final int MAX_ARTIST_SEEDS = 4;
    private static final int MAX_ALBUM_SEEDS = 2;
    private static final int MAX_TRACK_SEEDS = 3;
    private static final int MAX_STYLE_SEEDS = 2;
    private static final int MAX_CANDIDATES = 80;
    private static final long SEED_FETCH_TIMEOUT_MS = 4_000L;

    private static final AtomicInteger THREAD_COUNTER = new AtomicInteger(1);
    private static final ExecutorService SEED_EXECUTOR = Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "gmie-seed-" + THREAD_COUNTER.getAndIncrement());
        t.setDaemon(true);
        t.setPriority(Thread.NORM_PRIORITY - 1);
        return t;
    });

    /**
     * Abstraction over GuTube Music's catalog/network APIs ({@code MusicApi}, {@code MeeTune},
     * {@code MeeTuneLibrary}) so Phase 3 stays testable without live network calls.
     */
    public interface CatalogGateway {
        @NonNull List<CandidateItem> fetchHomeCandidates() throws Exception;

        @NonNull List<CandidateItem> fetchBrowseCandidates(@NonNull String browseId) throws Exception;

        @NonNull List<CandidateItem> fetchRadioCandidates(@NonNull String videoId) throws Exception;

        @NonNull List<CandidateItem> fetchSearchCandidates(@NonNull String query) throws Exception;

        @NonNull List<CandidateItem> fetchLocalHistoryAndLibrary();
    }

    public static final class CandidateItem {
        @Nullable public final String videoId;
        @Nullable public final String playlistId;
        @Nullable public final String browseId;
        @Nullable public final String params;
        public final int kind;
        @Nullable public final String title;
        @Nullable public final String subtitle;
        @Nullable public final String artist;
        @Nullable public final String artistId;
        @Nullable public final String album;
        @Nullable public final String albumId;
        @Nullable public final String artUrl;
        @Nullable public final String duration;
        public final long durationMs;
        @Nullable public final String musicVideoType;
        @NonNull public final String candidateSource;
        @Nullable public final String seedReason;

        public CandidateItem(
                @Nullable String videoId,
                @Nullable String playlistId,
                @Nullable String browseId,
                @Nullable String params,
                int kind,
                @Nullable String title,
                @Nullable String subtitle,
                @Nullable String artist,
                @Nullable String artistId,
                @Nullable String album,
                @Nullable String albumId,
                @Nullable String artUrl,
                @Nullable String duration,
                long durationMs,
                @Nullable String musicVideoType,
                @NonNull String candidateSource,
                @Nullable String seedReason) {
            this.videoId = GmieModels.emptyToNull(videoId);
            this.playlistId = GmieModels.emptyToNull(playlistId);
            this.browseId = GmieModels.emptyToNull(browseId);
            this.params = GmieModels.emptyToNull(params);
            this.kind = kind;
            this.title = GmieModels.emptyToNull(title);
            this.subtitle = GmieModels.emptyToNull(subtitle);
            this.artist = GmieModels.emptyToNull(artist);
            this.artistId = GmieModels.emptyToNull(artistId);
            this.album = GmieModels.emptyToNull(album);
            this.albumId = GmieModels.emptyToNull(albumId);
            this.artUrl = GmieModels.emptyToNull(artUrl);
            this.duration = GmieModels.emptyToNull(duration);
            this.durationMs = Math.max(0L, durationMs);
            this.musicVideoType = GmieModels.emptyToNull(musicVideoType);
            this.candidateSource = candidateSource;
            this.seedReason = GmieModels.emptyToNull(seedReason);
        }

        public boolean isPlayableSong() {
            return kind == KIND_SONG && videoId != null;
        }

        @Nullable
        public String stableKey() {
            if (videoId != null) return "v:" + videoId;
            if (browseId != null) return "b:" + browseId;
            return null;
        }

        @NonNull
        CandidateItem mergeMissing(@NonNull CandidateItem other) {
            return new CandidateItem(
                    videoId != null ? videoId : other.videoId,
                    playlistId != null ? playlistId : other.playlistId,
                    browseId != null ? browseId : other.browseId,
                    params != null ? params : other.params,
                    kind,
                    title != null ? title : other.title,
                    subtitle != null ? subtitle : other.subtitle,
                    artist != null ? artist : other.artist,
                    artistId != null ? artistId : other.artistId,
                    album != null ? album : other.album,
                    albumId != null ? albumId : other.albumId,
                    artUrl != null ? artUrl : other.artUrl,
                    duration != null ? duration : other.duration,
                    durationMs > 0L ? durationMs : other.durationMs,
                    musicVideoType != null ? musicVideoType : other.musicVideoType,
                    candidateSource,
                    seedReason != null ? seedReason : other.seedReason);
        }
    }

    public static final class GenerationResult {
        @NonNull public final List<CandidateItem> candidates;
        @NonNull public final List<CandidateItem> homeFallback;
        public final int seedCount;
        public final int errorCount;

        public GenerationResult(
                @NonNull List<CandidateItem> candidates,
                @NonNull List<CandidateItem> homeFallback,
                int seedCount,
                int errorCount) {
            this.candidates = Collections.unmodifiableList(candidates);
            this.homeFallback = Collections.unmodifiableList(homeFallback);
            this.seedCount = seedCount;
            this.errorCount = errorCount;
        }
    }

    private final CatalogGateway mGateway;

    public MusicCandidateGenerator(@NonNull CatalogGateway gateway) {
        mGateway = gateway;
    }

    @NonNull
    public GenerationResult generate(
            @NonNull SQLiteDatabase db,
            @NonNull String accountKey,
            long nowMs) {
        return generate(db, accountKey, nowMs, null);
    }

    @NonNull
    public GenerationResult generate(
            @NonNull SQLiteDatabase db,
            @NonNull String accountKey,
            long nowMs,
            @Nullable List<CandidateItem> preloadedHome) {
        return generate(db, accountKey, nowMs, preloadedHome, null);
    }

    @NonNull
    public GenerationResult generate(
            @NonNull SQLiteDatabase db,
            @NonNull String accountKey,
            long nowMs,
            @Nullable List<CandidateItem> preloadedHome,
            @Nullable SessionContext session) {
        ProfileSummary summary = TasteProfileRepository.getProfileSummary(db, accountKey, 10, nowMs);
        Map<String, CandidateItem> deduped = new LinkedHashMap<>();
        List<CandidateItem> homeFallback = new ArrayList<>();
        Set<String> fetchedBrowseIds = new HashSet<>();
        Set<String> fetchedRadioIds = new HashSet<>();
        Set<String> fetchedQueries = new HashSet<>();
        int seedsUsed = 0;
        int errors = 0;

        GmieObservability.emit(Category.CANDIDATE_GENERATION, "CANDIDATE_SOURCE_STARTED", "HOME",
                null, "preloaded=" + (preloadedHome != null), 0L, Outcome.SUCCESS,
                "Starting candidate generation", null);

        // 1. Use preloaded Home candidates if available (avoids duplicate FEmusic_home fetch), else fetch.
        if (preloadedHome != null) {
            for (CandidateItem item : preloadedHome) {
                if (isValidCandidate(item)) {
                    homeFallback.add(item);
                    addCandidate(deduped, item);
                }
            }
        } else {
            long t0 = System.currentTimeMillis();
            try {
                List<CandidateItem> home = mGateway.fetchHomeCandidates();
                for (CandidateItem item : home) {
                    if (isValidCandidate(item)) {
                        homeFallback.add(item);
                        addCandidate(deduped, item);
                    }
                }
                GmieObservability.emit(Category.CANDIDATE_GENERATION, "CANDIDATE_SOURCE_COMPLETED", "HOME",
                        null, "source=HOME,count=" + home.size(), System.currentTimeMillis() - t0,
                        Outcome.SUCCESS, "Fetched home candidates", null);
            } catch (Exception e) {
                errors++;
                GmieDiagnosticsRepository.instance().incrementCandidateSourceFailure();
                GmieObservability.emit(Category.CANDIDATE_GENERATION, "CANDIDATE_SOURCE_FAILED", "HOME",
                        null, "source=HOME", System.currentTimeMillis() - t0,
                        Outcome.FAILED, "Home candidate fetch failed", e.getMessage());
            }
        }

        // 2. Include local history / saved library items (offline-safe, zero network).
        try {
            for (CandidateItem local : mGateway.fetchLocalHistoryAndLibrary()) {
                if (isValidCandidate(local)) {
                    addCandidate(deduped, local);
                }
            }
        } catch (Exception ignored) {
        }

        boolean hasSessionIntent = session != null
                && (!session.orderedPositiveTrackIds.isEmpty() || !session.searchJourneys.isEmpty());

        // 3. If user has no meaningful learned positive taste and no active session intent, return Home fallback directly.
        if (summary.topArtists.isEmpty() && summary.topTracks.isEmpty()
                && summary.topAlbums.isEmpty() && summary.topStyles.isEmpty()
                && !hasSessionIntent) {
            GmieObservability.emit(Category.CANDIDATE_GENERATION, "CANDIDATES_MERGED", "HOME",
                    null, "total=" + deduped.size() + ",seeds=0,coldStart=true", 0L,
                    Outcome.SKIPPED, "No taste profile or session intent yet", null);
            return new GenerationResult(new ArrayList<>(deduped.values()), homeFallback, 0, errors);
        }

        // 4–7. Collect bounded parallel seed fetches (session radio -> artists -> tracks -> albums -> styles -> unplayed search)
        //      and merge in deterministic order with an overall deadline so Home never stalls.
        List<Callable<List<CandidateItem>>> seedTasks = new ArrayList<>();

        if (session != null) {
            int sessionRadioCount = 0;
            for (String sessionTrackId : session.orderedPositiveTrackIds) {
                if (sessionRadioCount >= 2) break;
                if (!fetchedRadioIds.add(sessionTrackId)) continue;
                sessionRadioCount++;
                seedsUsed++;
                final String tid = sessionTrackId;
                seedTasks.add(() -> tagSeedReason(mGateway.fetchRadioCandidates(tid), "session_radio:" + tid));
            }
            for (SearchIntentJourney journey : session.searchJourneys) {
                if (!journey.meaningfulPlay && journey.query != null && !journey.query.trim().isEmpty()) {
                    String normQ = "sj:" + journey.query.trim().toLowerCase(Locale.US);
                    if (fetchedQueries.add(normQ)) {
                        seedsUsed++;
                        final String q = journey.query.trim();
                        seedTasks.add(() -> tagSeedReason(mGateway.fetchSearchCandidates(q), "session_search:" + q));
                        break;
                    }
                }
            }
        }

        int artistCount = 0;
        for (TastePreference artist : summary.topArtists) {
            if (artistCount >= MAX_ARTIST_SEEDS) break;
            if (artist.affinityScore <= 0.0) continue;
            artistCount++;
            seedsUsed++;
            if (artist.entityId.startsWith("UC") && fetchedBrowseIds.add(artist.entityId)) {
                final String artistId = artist.entityId;
                seedTasks.add(() -> mGateway.fetchBrowseCandidates(artistId));
            } else if (artist.displayName != null && fetchedQueries.add("a:" + artist.displayName.toLowerCase())) {
                final String artistName = artist.displayName;
                seedTasks.add(() -> mGateway.fetchSearchCandidates(artistName));
            }
        }

        int trackCount = 0;
        for (TastePreference track : summary.topTracks) {
            if (trackCount >= MAX_TRACK_SEEDS) break;
            if (track.affinityScore <= 0.0 || !fetchedRadioIds.add(track.entityId)) continue;
            trackCount++;
            seedsUsed++;
            final String trackId = track.entityId;
            seedTasks.add(() -> mGateway.fetchRadioCandidates(trackId));
        }

        int albumCount = 0;
        for (TastePreference album : summary.topAlbums) {
            if (albumCount >= MAX_ALBUM_SEEDS) break;
            if (album.affinityScore <= 0.0) continue;
            if (album.entityId.startsWith("MPREb_") && fetchedBrowseIds.add(album.entityId)) {
                albumCount++;
                seedsUsed++;
                final String albumId = album.entityId;
                seedTasks.add(() -> mGateway.fetchBrowseCandidates(albumId));
            }
        }

        int styleCount = 0;
        for (TastePreference style : summary.topStyles) {
            if (styleCount >= MAX_STYLE_SEEDS) break;
            if (style.affinityScore <= 0.0 || style.confidence < 0.25) continue;
            String query = extractSearchableStyleQuery(style);
            if (query != null && fetchedQueries.add("s:" + query.toLowerCase())) {
                styleCount++;
                seedsUsed++;
                final String styleQuery = query;
                seedTasks.add(() -> mGateway.fetchSearchCandidates(styleQuery));
            }
        }

        // 8. Discovery seed: when top artist has no radio track seed yet, fetch a related mix search
        //    only if we still have budget inside the bounded parallel window.
        if (trackCount == 0 && !summary.topArtists.isEmpty()) {
            TastePreference leadArtist = summary.topArtists.get(0);
            if (leadArtist.affinityScore > 0.0 && leadArtist.displayName != null
                    && fetchedQueries.add("rel:" + leadArtist.displayName.toLowerCase())) {
                seedsUsed++;
                final String relatedQuery = leadArtist.displayName + " mix";
                seedTasks.add(() -> mGateway.fetchSearchCandidates(relatedQuery));
            }
        }

        List<Future<List<CandidateItem>>> futures = new ArrayList<>(seedTasks.size());
        for (Callable<List<CandidateItem>> task : seedTasks) {
            futures.add(SEED_EXECUTOR.submit(task));
        }

        long deadlineMs = System.currentTimeMillis() + SEED_FETCH_TIMEOUT_MS;
        for (Future<List<CandidateItem>> future : futures) {
            if (deduped.size() >= MAX_CANDIDATES) {
                future.cancel(true);
                continue;
            }
            long remainingMs = Math.max(1L, deadlineMs - System.currentTimeMillis());
            try {
                addAllCandidates(deduped, future.get(remainingMs, TimeUnit.MILLISECONDS));
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                future.cancel(true);
                errors++;
                GmieDiagnosticsRepository.instance().incrementCandidateSourceFailure();
            } catch (Exception e) {
                future.cancel(true);
                errors++;
                GmieDiagnosticsRepository.instance().incrementCandidateSourceFailure();
            }
        }

        GmieObservability.emit(Category.CANDIDATE_GENERATION, "CANDIDATES_MERGED", "HOME",
                null, "total=" + deduped.size() + ",seeds=" + seedsUsed + ",errors=" + errors, 0L,
                errors > 0 && deduped.isEmpty() ? Outcome.FAILED : Outcome.SUCCESS,
                "Merged " + deduped.size() + " candidates from " + seedsUsed + " seeds", null);
        return new GenerationResult(new ArrayList<>(deduped.values()), homeFallback, seedsUsed, errors);
    }

    @NonNull
    private static List<CandidateItem> tagSeedReason(
            @Nullable List<CandidateItem> items,
            @NonNull String reason) {
        if (items == null || items.isEmpty()) return Collections.emptyList();
        List<CandidateItem> tagged = new ArrayList<>(items.size());
        for (CandidateItem item : items) {
            if (item == null) continue;
            if (item.seedReason != null && !item.seedReason.isEmpty()) {
                tagged.add(item);
            } else {
                tagged.add(new CandidateItem(
                        item.videoId, item.playlistId, item.browseId, item.params,
                        item.kind, item.title, item.subtitle, item.artist, item.artistId,
                        item.album, item.albumId, item.artUrl, item.duration, item.durationMs,
                        item.musicVideoType, item.candidateSource, reason));
            }
        }
        return tagged;
    }

    private static void addAllCandidates(
            @NonNull Map<String, CandidateItem> map,
            @Nullable List<CandidateItem> items) {
        if (items == null) return;
        for (CandidateItem item : items) {
            if (map.size() >= MAX_CANDIDATES) break;
            if (isValidCandidate(item)) {
                addCandidate(map, item);
            }
        }
    }

    private static void addCandidate(
            @NonNull Map<String, CandidateItem> map,
            @NonNull CandidateItem item) {
        String key = item.stableKey();
        if (key == null) return;
        CandidateItem existing = map.get(key);
        if (existing == null) {
            map.put(key, item);
        } else {
            map.put(key, existing.mergeMissing(item));
        }
    }

    private static boolean isValidCandidate(@Nullable CandidateItem item) {
        if (item == null || item.title == null) return false;
        return item.kind == KIND_SONG ? item.videoId != null : (item.browseId != null || item.videoId != null);
    }

    @Nullable
    private static String extractSearchableStyleQuery(@NonNull TastePreference style) {
        if (!EntityType.STYLE.equals(style.entityType)) return null;
        if (style.entityId.startsWith("style:") || style.entityId.startsWith("mood:")) {
            return style.displayName != null ? style.displayName : style.entityId.substring(style.entityId.indexOf(':') + 1);
        }
        return null; // Do not search raw format tags like format:official_audio
    }
}
