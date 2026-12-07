package com.newtube.mobile.gmie;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.liskovsoft.smartyoutubetv2.tv.BuildConfig;
import com.newtube.mobile.gmie.GmieDiagnosticEvent.Category;
import com.newtube.mobile.gmie.GmieDiagnosticEvent.Outcome;
import com.newtube.mobile.gmie.MusicCandidateGenerator.CandidateItem;
import com.newtube.mobile.gmie.MusicCandidateGenerator.CatalogGateway;
import com.newtube.mobile.gmie.MusicCandidateGenerator.GenerationResult;
import com.newtube.mobile.gmie.MusicRecommendationRanker.RankedCandidate;
import com.newtube.mobile.gmie.MusicRecommendationRanker.RankingResult;
import com.newtube.mobile.gmie.UserTasteModel.TastePreference;
import com.newtube.mobile.ui.meetune.MeeTuneCatalogGateway;
import com.newtube.mobile.ui.signin.UniversalSessionManager;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * Coordinates Phase 3 candidate generation and ranking for GuTube Music.
 *
 * <p>Provides bounded per-account caching, cold-start/error fallback, and
 * non-blocking async execution. Not wired into GuTube video feeds.
 */
public final class PersonalizedFeedRepository {
    private static final String TAG = "GMIE_FeedRepo";
    private static final long CACHE_TTL_MS = 5L * 60L * 1000L;

    private static volatile PersonalizedFeedRepository sInstance;

    private final Context mAppContext;
    private final CatalogGateway mGateway;
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService mFeedExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "gmie-feed");
        t.setPriority(Thread.NORM_PRIORITY - 1);
        return t;
    });
    private final Map<String, CachedFeed> mCache = new ConcurrentHashMap<>();

    public static PersonalizedFeedRepository instance(@NonNull Context context) {
        PersonalizedFeedRepository current = sInstance;
        if (current == null) {
            synchronized (PersonalizedFeedRepository.class) {
                current = sInstance;
                if (current == null) {
                    Context app = context.getApplicationContext();
                    current = new PersonalizedFeedRepository(app, new MeeTuneCatalogGateway(app));
                    sInstance = current;
                }
            }
        }
        return current;
    }

    public PersonalizedFeedRepository(@NonNull Context context, @NonNull CatalogGateway gateway) {
        mAppContext = context.getApplicationContext();
        mGateway = gateway;
    }

    public static final class PersonalizedFeedResult {
        @NonNull public final String accountKey;
        @NonNull public final List<RankedCandidate> recommendations;
        @NonNull public final List<CandidateItem> unpersonalizedFallback;
        public final boolean coldStartFallback;
        public final int seedCount;
        public final int errorCount;
        public final long generatedAtMs;

        public PersonalizedFeedResult(
                @NonNull String accountKey,
                @NonNull List<RankedCandidate> recommendations,
                @NonNull List<CandidateItem> unpersonalizedFallback,
                boolean coldStartFallback,
                int seedCount,
                int errorCount,
                long generatedAtMs) {
            this.accountKey = accountKey;
            this.recommendations = Collections.unmodifiableList(recommendations);
            this.unpersonalizedFallback = Collections.unmodifiableList(unpersonalizedFallback);
            this.coldStartFallback = coldStartFallback;
            this.seedCount = seedCount;
            this.errorCount = errorCount;
            this.generatedAtMs = generatedAtMs;
        }
    }

    private static final class CachedFeed {
        final PersonalizedFeedResult result;
        final long tasteGeneration;

        CachedFeed(PersonalizedFeedResult result, long tasteGeneration) {
            this.result = result;
            this.tasteGeneration = tasteGeneration;
        }
    }

    public void invalidateCache() {
        mCache.clear();
    }

    @Nullable
    public PersonalizedFeedResult getCachedFeedIfValid(@NonNull String accountKey, long nowMs) {
        long tasteGen = TasteLearningEngine.instance(mAppContext).getTasteGeneration();
        CachedFeed cached = mCache.get(accountKey);
        if (cached != null
                && cached.tasteGeneration == tasteGen
                && (nowMs - cached.result.generatedAtMs) < CACHE_TTL_MS) {
            return cached.result;
        }
        return null;
    }

    public void getPersonalizedFeedAsync(
            boolean forceRefresh,
            @NonNull Consumer<PersonalizedFeedResult> callback) {
        final UniversalSessionManager sessionManager = UniversalSessionManager.instance(mAppContext);
        final long reqSessionGen = sessionManager.getSessionGeneration();
        final String accountKey = MusicEventTracker.resolveAccountKey(mAppContext);
        mFeedExecutor.execute(() -> {
            PersonalizedFeedResult result;
            try {
                if (reqSessionGen != sessionManager.getSessionGeneration()
                        || !accountKey.equals(MusicEventTracker.resolveAccountKey(mAppContext))) {
                    result = new PersonalizedFeedResult(
                            accountKey, Collections.emptyList(), Collections.emptyList(),
                            true, 0, 0, System.currentTimeMillis());
                } else {
                    SQLiteDatabase db = GmieDatabaseHelper.instance(mAppContext).getReadableDatabase();
                    result = getPersonalizedFeedSync(db, accountKey, forceRefresh, System.currentTimeMillis());
                }
            } catch (Throwable t) {
                Log.w(TAG, "getPersonalizedFeedAsync failed: " + t.getMessage());
                result = new PersonalizedFeedResult(
                        accountKey,
                        Collections.emptyList(),
                        Collections.emptyList(),
                        true,
                        0,
                        1,
                        System.currentTimeMillis());
            }
            if (reqSessionGen != sessionManager.getSessionGeneration()
                    || !accountKey.equals(MusicEventTracker.resolveAccountKey(mAppContext))) {
                GmieObservability.emit(Category.CACHE, "OBSOLETE_RESPONSE_IGNORED", "HOME",
                        null, "reqGen=" + reqSessionGen, 0L, Outcome.SKIPPED,
                        "Discarded stale async personalized feed after session transition", null);
                return;
            }
            PersonalizedFeedResult finalResult = result;
            mMainHandler.post(() -> {
                if (reqSessionGen == sessionManager.getSessionGeneration()
                        && accountKey.equals(MusicEventTracker.resolveAccountKey(mAppContext))) {
                    callback.accept(finalResult);
                }
            });
        });
    }

    @NonNull
    public PersonalizedFeedResult getPersonalizedFeedSync(
            @NonNull SQLiteDatabase db,
            @NonNull String accountKey,
            boolean forceRefresh,
            long nowMs) {
        return getPersonalizedFeedWithHome(db, accountKey, null, forceRefresh, nowMs);
    }

    @NonNull
    public PersonalizedFeedResult getPersonalizedFeedWithHome(
            @NonNull SQLiteDatabase db,
            @NonNull String accountKey,
            @Nullable List<CandidateItem> preloadedHome,
            boolean forceRefresh,
            long nowMs) {
        if (!GmieObservability.isEnabled(mAppContext)) {
            return new PersonalizedFeedResult(
                    accountKey,
                    Collections.emptyList(),
                    preloadedHome != null ? preloadedHome : Collections.emptyList(),
                    true,
                    0,
                    0,
                    nowMs);
        }
        TasteLearningEngine.instance(mAppContext).awaitPendingLearn(250L);
        long tasteGen = TasteLearningEngine.instance(mAppContext).getTasteGeneration();
        java.util.List<String> readKeys = UniversalSessionManager.instance(mAppContext).getSnapshot().readAccountKeys();
        SessionContextProvider.SessionContext session =
                SessionContextProvider.getSessionContext(db, readKeys, nowMs);
        RecommendationContext context = RecommendationContext.forHome(accountKey, session, tasteGen, nowMs);
        return getPersonalizedFeedWithContext(db, context, preloadedHome, forceRefresh);
    }

    @NonNull
    public PersonalizedFeedResult getPersonalizedFeedWithContext(
            @NonNull SQLiteDatabase db,
            @NonNull RecommendationContext context,
            @Nullable List<CandidateItem> preloadedCandidates,
            boolean forceRefresh) {
        String accountKey = context.accountKey;
        long tasteGen = context.tasteGeneration;
        long nowMs = context.nowMs;
        UniversalSessionManager sessionManager = UniversalSessionManager.instance(mAppContext);
        long reqSessionGen = sessionManager.getSessionGeneration();
        if (!GmieObservability.isEnabled(mAppContext)) {
            GmieObservability.emit(Category.ENGINE_LIFECYCLE, "RECOMMENDATIONS_SKIPPED",
                    context.surface.name(), null, "reason=disabled", 0L, Outcome.SKIPPED,
                    "GMIE is disabled", null);
            return new PersonalizedFeedResult(
                    accountKey,
                    Collections.emptyList(),
                    preloadedCandidates != null ? preloadedCandidates : Collections.emptyList(),
                    true,
                    0,
                    0,
                    nowMs);
        }

        long totalStartMs = System.currentTimeMillis();
        String cacheKey = accountKey + "|" + context.surface.name()
                + "|" + (context.moodTitle != null ? context.moodTitle : "");

        if (!forceRefresh) {
            CachedFeed cached = mCache.get(cacheKey);
            if (cached != null
                    && cached.tasteGeneration == tasteGen
                    && (nowMs - cached.result.generatedAtMs) < CACHE_TTL_MS) {
                GmieDiagnosticsRepository.instance().incrementCacheHit();
                GmieObservability.emit(Category.CACHE, "CACHE_HIT",
                        context.surface.name(), null, "tasteGen=" + tasteGen, 0L,
                        Outcome.SUCCESS, "Returned cached personalized feed", null);
                return cached.result;
            }
        }
        GmieDiagnosticsRepository.instance().incrementCacheMiss();
        GmieObservability.emit(Category.CACHE, "CACHE_MISS",
                context.surface.name(), null, "force=" + forceRefresh + ",tasteGen=" + tasteGen, 0L,
                Outcome.SUCCESS, "Generating fresh personalized feed", null);

        TasteLearningEngine.instance(mAppContext).awaitPendingLearn(250L);

        long candStartMs = System.currentTimeMillis();
        MusicCandidateGenerator generator = new MusicCandidateGenerator(mGateway);
        GenerationResult gen = generator.generate(db, accountKey, nowMs, preloadedCandidates, context.sessionContext);
        GmieDiagnosticsRepository.instance().recordCandidateDuration(System.currentTimeMillis() - candStartMs);

        if (gen.candidates.isEmpty()) {
            long totalMs = System.currentTimeMillis() - totalStartMs;
            GmieDiagnosticsRepository.instance().recordTotalLatency(totalMs);
            return new PersonalizedFeedResult(
                    accountKey,
                    Collections.emptyList(),
                    gen.homeFallback,
                    true,
                    gen.seedCount,
                    gen.errorCount,
                    nowMs);
        }

        java.util.List<String> readKeys = sessionManager.getSnapshot().readAccountKeys();
        if (!readKeys.contains(accountKey)) {
            readKeys = Collections.singletonList(accountKey);
        }
        Map<String, TastePreference> prefs = TasteProfileRepository.getAllPreferencesMap(db, readKeys, nowMs);
        Map<String, GmieModels.TrackInteraction> interactions =
                TasteProfileRepository.getTrackInteractionsMap(db, readKeys);
        Map<String, Integer> recentImpressions =
                RecommendationHistoryRepository.getRecentImpressionCounts(db, readKeys, nowMs);

        long rankStartMs = System.currentTimeMillis();
        GmieObservability.emit(Category.RANKING, "RANKING_STARTED",
                context.surface.name(), null, "candidates=" + gen.candidates.size(), 0L,
                Outcome.SUCCESS, "Ranking candidates", null);
        RankingConfig config = RankingConfig.forSurface(context.surface);
        RankingResult ranking = MusicRecommendationRanker.rank(
                gen.candidates, prefs, interactions, context, config, recentImpressions);
        long rankMs = System.currentTimeMillis() - rankStartMs;
        GmieDiagnosticsRepository.instance().recordRankingDuration(rankMs);
        GmieObservability.emit(Category.RANKING, "RANKING_COMPLETED",
                context.surface.name(), null,
                "ranked=" + ranking.ranked.size() + ",coldStart=" + ranking.coldStartFallback,
                rankMs, Outcome.SUCCESS, "Completed candidate ranking", null);

        PersonalizedFeedResult result = new PersonalizedFeedResult(
                accountKey,
                ranking.ranked,
                gen.homeFallback,
                ranking.coldStartFallback,
                gen.seedCount,
                gen.errorCount,
                nowMs);

        if (reqSessionGen != sessionManager.getSessionGeneration()) {
            GmieObservability.emit(Category.CACHE, "OBSOLETE_RESPONSE_IGNORED",
                    context.surface.name(), null, "reqGen=" + reqSessionGen, 0L,
                    Outcome.SKIPPED, "Discarded stale personalized feed before cache write", null);
            return new PersonalizedFeedResult(
                    accountKey, Collections.emptyList(), gen.homeFallback,
                    true, gen.seedCount, gen.errorCount, nowMs);
        }

        mCache.put(cacheKey, new CachedFeed(result, tasteGen));
        if (context.surface == RecommendationContext.Surface.HOME) {
            mCache.put(accountKey, new CachedFeed(result, tasteGen));
        }
        GmieDiagnosticsRepository.instance().recordTotalLatency(System.currentTimeMillis() - totalStartMs);
        if (BuildConfig.DEBUG) {
            Log.d(TAG, "feed surface=" + context.surface + " acct=" + accountKey
                    + " ranked=" + result.recommendations.size()
                    + " coldStart=" + result.coldStartFallback + " seeds=" + result.seedCount);
        }
        return result;
    }
}
