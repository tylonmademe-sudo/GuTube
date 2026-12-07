package com.newtube.mobile.ui.meetune;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.liskovsoft.smartyoutubetv2.tv.BuildConfig;
import com.liskovsoft.smartyoutubetv2.tv.R;
import com.newtube.mobile.gmie.GmieDatabaseHelper;
import com.newtube.mobile.gmie.GmieDiagnosticEvent.Category;
import com.newtube.mobile.gmie.GmieDiagnosticEvent.Outcome;
import com.newtube.mobile.gmie.GmieModels.TrackInteraction;
import com.newtube.mobile.gmie.GmieObservability;
import com.newtube.mobile.gmie.MusicCandidateGenerator;
import com.newtube.mobile.gmie.MusicCandidateGenerator.CandidateItem;
import com.newtube.mobile.gmie.MusicEventTracker;
import com.newtube.mobile.gmie.MusicRecommendationRanker;
import com.newtube.mobile.gmie.MusicRecommendationRanker.RankedCandidate;
import com.newtube.mobile.gmie.MusicRecommendationRanker.RankingResult;
import com.newtube.mobile.gmie.PersonalizedFeedRepository;
import com.newtube.mobile.gmie.PersonalizedFeedRepository.PersonalizedFeedResult;
import com.newtube.mobile.gmie.RankingConfig;
import com.newtube.mobile.gmie.RecommendationContext;
import com.newtube.mobile.gmie.RecommendationHistoryRepository;
import com.newtube.mobile.gmie.SessionContextProvider;
import com.newtube.mobile.gmie.SessionContextProvider.SessionContext;
import com.newtube.mobile.gmie.TasteFeatureExtractor;
import com.newtube.mobile.gmie.TasteLearningEngine;
import com.newtube.mobile.gmie.TasteProfileRepository;
import com.newtube.mobile.gmie.TitleNormalizer;
import com.newtube.mobile.gmie.UserTasteModel.EntityRef;
import com.newtube.mobile.gmie.UserTasteModel.ProfileSummary;
import com.newtube.mobile.gmie.UserTasteModel.TastePreference;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * GMIE Phase 4A bridge for personalizing GuTube Music Home shelves using
 * {@link PersonalizedFeedRepository} and {@link MusicRecommendationRanker}.
 *
 * <p>Preserves all existing shelf structures, layouts, and cold-start fallback.
 * Exclusive to GuTube Music; never used by GuTube video feeds.
 */
final class MeeTunePersonalization {
    private static final String TAG = "GMIE_MusicHome";
    private static final int MAX_QUICK_PICKS = 8;
    private static final int MAX_HERO_SONGS = 8;
    private static final int MAX_EXPLORE_RECS = 12;
    private static final int MIN_PICKED_NON_HERO = 3;
    private static final int MIN_SHELF_ITEMS = 3;
    // Provisional quality gates for per-candidate personalized admission.
    private static final double MIN_QUALIFIED_SCORE = 0.45;
    private static final double MIN_QUALIFIED_CONFIDENCE = 0.20;

    private MeeTunePersonalization() {
    }

    /**
     * Personalizes the initial Home shelves on a background worker thread.
     *
     * @return {@code true} if GMIE personalized the shelves, {@code false} for cold-start/error fallback.
     */
    static boolean personalizeHome(
            @NonNull Context context,
            @NonNull List<MusicApi.Shelf> shelves,
            boolean forceRefresh) {
        try {
            Context app = context.getApplicationContext();
            if (!GmieObservability.isEnabled(app)) {
                return false;
            }
            String accountKey = MusicEventTracker.resolveAccountKey(app);
            SQLiteDatabase db = GmieDatabaseHelper.instance(app).getReadableDatabase();
            long nowMs = System.currentTimeMillis();

            List<CandidateItem> preloadedHome = extractCandidates(shelves);
            PersonalizedFeedResult feed = PersonalizedFeedRepository.instance(app)
                    .getPersonalizedFeedWithHome(db, accountKey, preloadedHome, forceRefresh, nowMs);
            SessionContext session = SessionContextProvider.getSessionContext(db, accountKey, nowMs);

            String pickedTitle = app.getString(R.string.meetune_picked_for_you);
            boolean applied = personalizeShelvesWithResult(shelves, feed, pickedTitle, session);
            if (!applied) {
                ensureCatalogSongHeroShelf(shelves, "Recommended for you");
            } else {
                GmieObservability.emit(Category.RECOMMENDATION_DELIVERY, "RECOMMENDATIONS_DELIVERED", "HOME",
                        null, "shelves=" + shelves.size() + ",recs=" + feed.recommendations.size(), 0L,
                        Outcome.SUCCESS, "Delivered personalized Home shelves", null);
            }
            if (BuildConfig.DEBUG) {
                Log.d(TAG, "personalizeHome applied=" + applied + " recs=" + feed.recommendations.size()
                        + " coldStart=" + feed.coldStartFallback + " seeds=" + feed.seedCount);
            }
            return applied;
        } catch (Throwable t) {
            Log.w(TAG, "personalizeHome failed, falling back to default Home: " + t.getMessage());
            GmieObservability.emit(Category.ERROR, "ENGINE_ERROR", "HOME",
                    null, null, 0L, Outcome.FAILED, "personalizeHome failed", t.getMessage());
            return false;
        }
    }

    /**
     * Re-ranks continuation shelves from {@code MeeTune.more()} without extra network calls.
     *
     * @return {@code true} if GMIE re-ranked the shelves, {@code false} for cold-start fallback.
     */
    static boolean personalizeMoreShelves(
            @NonNull Context context,
            @NonNull List<MusicApi.Shelf> shelves) {
        try {
            Context app = context.getApplicationContext();
            if (!GmieObservability.isEnabled(app)) {
                return false;
            }
            String accountKey = MusicEventTracker.resolveAccountKey(app);
            SQLiteDatabase db = GmieDatabaseHelper.instance(app).getReadableDatabase();
            long nowMs = System.currentTimeMillis();

            Map<String, TastePreference> prefs = TasteProfileRepository.getAllPreferencesMap(db, accountKey, nowMs);
            Map<String, TrackInteraction> interactions = TasteProfileRepository.getTrackInteractionsMap(db, accountKey);
            SessionContext session = SessionContextProvider.getSessionContext(db, accountKey, nowMs);
            long tasteGen = TasteLearningEngine.instance(app).getTasteGeneration();
            RecommendationContext ctx = RecommendationContext.forHome(accountKey, session, tasteGen, nowMs);
            PersonalizedFeedResult cachedFeed = PersonalizedFeedRepository.instance(app)
                    .getCachedFeedIfValid(accountKey, nowMs);

            boolean anyRanked = false;
            for (MusicApi.Shelf shelf : shelves) {
                if (shelf == null || shelf.header || shelf.allMoods() || shelf.items.size() <= 1) {
                    continue;
                }
                List<CandidateItem> shelfCandidates = new ArrayList<>(shelf.items.size());
                Map<String, MusicApi.Item> originals = new HashMap<>();
                for (MusicApi.Item item : shelf.items) {
                    CandidateItem c = toCandidate(item, "HOME");
                    if (c != null && c.stableKey() != null) {
                        shelfCandidates.add(c);
                        originals.put(c.stableKey(), item);
                    }
                }
                RankingResult ranked = MusicRecommendationRanker.rank(
                        shelfCandidates, prefs, interactions, ctx, RankingConfig.forSurface(RecommendationContext.Surface.HOME), null);
                if (ranked.coldStartFallback) {
                    return false;
                }
                List<MusicApi.Item> reordered = new ArrayList<>(shelf.items.size());
                for (RankedCandidate rc : ranked.ranked) {
                    String key = rc.item.stableKey();
                    MusicApi.Item orig = key != null ? originals.get(key) : null;
                    if (orig != null) {
                        reordered.add(orig);
                    }
                }
                if (!reordered.isEmpty()) {
                    shelf.items.clear();
                    shelf.items.addAll(reordered);
                    anyRanked = true;
                }
            }
            if (cachedFeed != null && !cachedFeed.coldStartFallback && !cachedFeed.recommendations.isEmpty()) {
                injectCardsIntoAlbumAndArtistShelves(shelves, cachedFeed, new HashMap<>());
            }
            return anyRanked;
        } catch (Throwable t) {
            Log.w(TAG, "personalizeMoreShelves failed: " + t.getMessage());
            return false;
        }
    }

    /**
     * Re-ranks Explore shelves (New Releases, Charts, Albums, Artists) using learned taste
     * while preserving Moods & Genres tiles and cold-start order.
     */
    /**
     * Personalizes upcoming automatically generated radio tracks strictly AFTER {@code seedVideoId}.
     * Never moves {@code seedVideoId} or touches manually queued tracks.
     */
    static boolean personalizeRadioQueue(
            @NonNull Context context,
            @NonNull String seedVideoId,
            @NonNull List<MusicApi.Item> queue) {
        if (queue.size() <= 2) return false;
        int seedIndex = -1;
        for (int i = 0; i < queue.size(); i++) {
            if (seedVideoId.equals(queue.get(i).videoId)) {
                seedIndex = i;
                break;
            }
        }
        if (seedIndex < 0 || seedIndex >= queue.size() - 2) {
            return false; // safe attribution unavailable or <= 1 upcoming song
        }
        try {
            Context app = context.getApplicationContext();
            if (!GmieObservability.isEnabled(app)) {
                return false;
            }
            String accountKey = MusicEventTracker.resolveAccountKey(app);
            SQLiteDatabase db = GmieDatabaseHelper.instance(app).getReadableDatabase();
            long nowMs = System.currentTimeMillis();
            Map<String, TastePreference> prefs = TasteProfileRepository.getAllPreferencesMap(db, accountKey, nowMs);
            Map<String, TrackInteraction> interactions = TasteProfileRepository.getTrackInteractionsMap(db, accountKey);
            SessionContextProvider.SessionContext session = SessionContextProvider.getSessionContext(db, accountKey, nowMs);
            Map<String, Integer> impressions = RecommendationHistoryRepository.getRecentImpressionCounts(db, accountKey, nowMs);
            return personalizeRadioTailWithTaste(seedIndex, queue, prefs, interactions, session, impressions, nowMs);
        } catch (Throwable t) {
            Log.w(TAG, "personalizeRadioQueue failed: " + t.getMessage());
            return false;
        }
    }

    static boolean personalizeRadioTailWithTaste(
            int seedIndex,
            @NonNull List<MusicApi.Item> queue,
            @NonNull Map<String, TastePreference> prefs,
            @NonNull Map<String, TrackInteraction> interactions,
            @NonNull SessionContextProvider.SessionContext session,
            @NonNull Map<String, Integer> impressions,
            long nowMs) {
        if (seedIndex < 0 || seedIndex >= queue.size() - 2 || prefs.isEmpty()) return false;
        int tailStart = seedIndex + 1;
        List<MusicApi.Item> tail = new ArrayList<>(queue.subList(tailStart, queue.size()));
        List<CandidateItem> candidates = new ArrayList<>(tail.size());
        Map<String, MusicApi.Item> originals = new HashMap<>();
        for (MusicApi.Item item : tail) {
            CandidateItem c = toCandidate(item, "RADIO");
            if (c != null && c.stableKey() != null && !originals.containsKey(c.stableKey())) {
                candidates.add(c);
                originals.put(c.stableKey(), item);
            }
        }
        RankingResult ranked = MusicRecommendationRanker.rank(
                candidates, prefs, interactions,
                RecommendationContext.forRadio("", session, 0L, nowMs),
                RankingConfig.forSurface(RecommendationContext.Surface.RADIO),
                impressions);
        if (ranked.coldStartFallback) return false;

        List<MusicApi.Item> reordered = new ArrayList<>(tail.size());
        for (RankedCandidate rc : ranked.ranked) {
            String key = rc.item.stableKey();
            MusicApi.Item orig = key != null ? originals.get(key) : null;
            if (orig != null) {
                reordered.add(orig);
            }
        }
        if (reordered.isEmpty()) return false;
        for (int i = 0; i < reordered.size(); i++) {
            queue.set(tailStart + i, reordered.get(i));
        }
        return true;
    }

    static boolean personalizeExploreShelves(
            @NonNull Context context,
            @NonNull List<MusicApi.Shelf> shelves) {
        if (!GmieObservability.isEnabled(context)) {
            return false;
        }
        boolean ranked = rankShelvesInPlace(context, shelves, "EXPLORE");
        try {
            Context app = context.getApplicationContext();
            String accountKey = MusicEventTracker.resolveAccountKey(app);
            SQLiteDatabase db = GmieDatabaseHelper.instance(app).getReadableDatabase();
            long nowMs = System.currentTimeMillis();
            long tasteGen = TasteLearningEngine.instance(app).getTasteGeneration();
            RecommendationContext ctx = RecommendationContext.forExplore(
                    accountKey, SessionContextProvider.getSessionContext(db, accountKey, nowMs), tasteGen, nowMs);
            PersonalizedFeedResult feed = PersonalizedFeedRepository.instance(app)
                    .getPersonalizedFeedWithContext(db, ctx, extractCandidates(shelves), false);
            if (feed.coldStartFallback || feed.recommendations.isEmpty()) {
                return ranked;
            }
            List<MusicApi.Item> exploreRecs = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            for (RankedCandidate rc : feed.recommendations) {
                if (!rc.item.isPlayableSong() || rc.score <= 0.0 || rc.confidence <= 0.0) continue;
                String key = rc.item.stableKey();
                if (key == null || !seen.add(key)) continue;
                MusicApi.Item song = toMusicApiItem(rc.item);
                if (!hasValidPlayableSongMetadata(song)) continue;
                song.gmieRecId = java.util.UUID.randomUUID().toString();
                song.gmieRecSource = "EXPLORE";
                song.gmieShelfTitle = "Recommended for you";
                song.gmieRank = exploreRecs.size();
                song.gmieScore = rc.score;
                exploreRecs.add(song);
                if (exploreRecs.size() >= MAX_EXPLORE_RECS) break;
            }
            if (!exploreRecs.isEmpty()) {
                MusicApi.Shelf recShelf = new MusicApi.Shelf();
                recShelf.title = "Recommended for you";
                recShelf.items.addAll(exploreRecs);
                shelves.add(0, recShelf);
                return true;
            }
        } catch (Throwable t) {
            Log.w(TAG, "personalizeExploreShelves discovery failed: " + t.getMessage());
        }
        return ranked;
    }

    /**
     * Re-ranks items within a mood/category chip's shelves while preserving category relevance.
     */
    static boolean personalizeChipShelves(
            @NonNull Context context,
            @NonNull List<MusicApi.Shelf> shelves) {
        return personalizeChipShelves(context, null, shelves);
    }

    /**
     * Personalizes a mood/category chip feed: builds a mood-tailored Song Hero Carousel at index 0,
     * "Picked for you" at index 1, and re-ranks mood shelves using both mood relevance and learned taste.
     */
    static boolean personalizeChipShelves(
            @NonNull Context context,
            @Nullable String chipTitle,
            @NonNull List<MusicApi.Shelf> shelves) {
        try {
            Context app = context.getApplicationContext();
            if (!GmieObservability.isEnabled(app)) {
                return false;
            }
            String accountKey = MusicEventTracker.resolveAccountKey(app);
            SQLiteDatabase db = GmieDatabaseHelper.instance(app).getReadableDatabase();
            long nowMs = System.currentTimeMillis();
            Map<String, TastePreference> prefs = TasteProfileRepository.getAllPreferencesMap(db, accountKey, nowMs);
            Map<String, TrackInteraction> interactions = TasteProfileRepository.getTrackInteractionsMap(db, accountKey);

            boolean rankedInPlace = personalizeMoodShelvesWithTaste(chipTitle, shelves, prefs, interactions, nowMs);

            // Combine mood catalog songs and personalized feed songs scored with mood relevance.
            PersonalizedFeedResult cachedFeed = PersonalizedFeedRepository.instance(app)
                    .getCachedFeedIfValid(accountKey, nowMs);
            List<CandidateItem> pool = new ArrayList<>();
            Map<String, MusicApi.Item> existingByKey = new HashMap<>();
            for (MusicApi.Shelf shelf : shelves) {
                if (shelf == null || shelf.header || shelf.allMoods()) continue;
                for (MusicApi.Item item : shelf.items) {
                    if (hasValidPlayableSongMetadata(item)) {
                        CandidateItem c = toCandidate(item, "MOOD");
                        if (c != null && c.stableKey() != null && !existingByKey.containsKey(c.stableKey())) {
                            existingByKey.put(c.stableKey(), item);
                            pool.add(c);
                        }
                    }
                }
            }
            if (cachedFeed != null && !cachedFeed.coldStartFallback) {
                for (RankedCandidate rc : cachedFeed.recommendations) {
                    if (rc.item.isPlayableSong() && rc.score > 0.0) {
                        String key = rc.item.stableKey();
                        if (key != null && !existingByKey.containsKey(key)) {
                            pool.add(rc.item);
                        }
                    }
                }
            }

            List<MusicApi.Item> moodSongs = new ArrayList<>();
            if (!pool.isEmpty()) {
                long tasteGen = TasteLearningEngine.instance(app).getTasteGeneration();
                RecommendationContext moodCtx = RecommendationContext.forMood(
                        accountKey, chipTitle, SessionContextProvider.getSessionContext(db, accountKey, nowMs), tasteGen, nowMs);
                RankingResult ranked = MusicRecommendationRanker.rank(
                        pool, prefs, interactions, moodCtx, RankingConfig.forMood(), null);
                Set<String> seen = new HashSet<>();
                for (RankedCandidate rc : ranked.ranked) {
                    if (!rc.item.isPlayableSong()) continue;
                    String key = rc.item.stableKey();
                    if (key == null || !seen.add(key)) continue;
                    MusicApi.Item existing = existingByKey.get(key);
                    MusicApi.Item song = existing != null ? existing : toMusicApiItem(rc.item);
                    if (!hasValidPlayableSongMetadata(song)) continue;
                    if (rc.confidence > 0.0 || !prefs.isEmpty()) {
                        song.gmieRecId = java.util.UUID.randomUUID().toString();
                        song.gmieRecSource = "MOOD";
                        song.gmieScore = rc.score;
                    }
                    moodSongs.add(song);
                    if (moodSongs.size() >= MAX_HERO_SONGS + MAX_QUICK_PICKS) break;
                }
            }

            String heroTitle = (chipTitle != null && !chipTitle.trim().isEmpty())
                    ? chipTitle.trim() + " picks" : "Recommended for you";
            String pickedTitle = app.getString(R.string.meetune_picked_for_you);
            boolean placed = placeSongHeroAndPickedShelves(shelves, moodSongs, heroTitle, pickedTitle, "MOOD");
            return rankedInPlace || placed;
        } catch (Throwable t) {
            Log.w(TAG, "personalizeChipShelves(" + chipTitle + ") failed: " + t.getMessage());
            ensureCatalogSongHeroShelf(shelves, "Recommended for you");
            return false;
        }
    }

    private static boolean personalizeMoodShelvesWithTaste(
            @Nullable String chipTitle,
            @NonNull List<MusicApi.Shelf> shelves,
            @NonNull Map<String, TastePreference> prefs,
            @NonNull Map<String, TrackInteraction> interactions,
            long nowMs) {
        if (prefs.isEmpty() || shelves.isEmpty()) return false;
        boolean anyRanked = false;
        for (MusicApi.Shelf shelf : shelves) {
            if (shelf == null || shelf.header || shelf.allMoods() || shelf.items.size() <= 1) continue;
            List<CandidateItem> shelfCandidates = new ArrayList<>(shelf.items.size());
            Map<String, MusicApi.Item> originals = new HashMap<>();
            for (MusicApi.Item item : shelf.items) {
                CandidateItem c = toCandidate(item, "MOOD");
                if (c != null && c.stableKey() != null && !originals.containsKey(c.stableKey())) {
                    shelfCandidates.add(c);
                    originals.put(c.stableKey(), item);
                }
            }
            RankingResult ranked = MusicRecommendationRanker.rank(
                    shelfCandidates,
                    prefs,
                    interactions,
                    RecommendationContext.forMood("", chipTitle, null, 0L, nowMs),
                    RankingConfig.forMood(),
                    null);
            if (ranked.coldStartFallback) return false;
            List<MusicApi.Item> reordered = new ArrayList<>(shelf.items.size());
            for (RankedCandidate rc : ranked.ranked) {
                String key = rc.item.stableKey();
                MusicApi.Item orig = key != null ? originals.get(key) : null;
                if (orig != null) {
                    if (orig.gmieRecId == null) orig.gmieRecId = java.util.UUID.randomUUID().toString();
                    orig.gmieRecSource = "MOOD";
                    orig.gmieShelfTitle = shelf.title;
                    orig.gmieRank = reordered.size();
                    orig.gmieScore = rc.score;
                    reordered.add(orig);
                }
            }
            if (!reordered.isEmpty()) {
                shelf.items.clear();
                shelf.items.addAll(reordered);
                anyRanked = true;
            }
        }
        return anyRanked;
    }

    static double computeMoodRelevance(@Nullable String chipTitle, @NonNull CandidateItem item) {
        return MusicRecommendationRanker.computeMoodScore(chipTitle, item);
    }

    private static boolean rankShelvesInPlace(
            @NonNull Context context,
            @NonNull List<MusicApi.Shelf> shelves,
            @NonNull String sourceTag) {
        try {
            Context app = context.getApplicationContext();
            String accountKey = MusicEventTracker.resolveAccountKey(app);
            SQLiteDatabase db = GmieDatabaseHelper.instance(app).getReadableDatabase();
            long nowMs = System.currentTimeMillis();
            Map<String, TastePreference> prefs = TasteProfileRepository.getAllPreferencesMap(db, accountKey, nowMs);
            Map<String, TrackInteraction> interactions = TasteProfileRepository.getTrackInteractionsMap(db, accountKey);
            return rankShelvesInPlaceWithTaste(shelves, sourceTag, prefs, interactions, nowMs);
        } catch (Throwable t) {
            Log.w(TAG, "rankShelvesInPlace(" + sourceTag + ") failed: " + t.getMessage());
            return false;
        }
    }

    static boolean rankShelvesInPlaceWithTaste(
            @NonNull List<MusicApi.Shelf> shelves,
            @NonNull String sourceTag,
            @NonNull Map<String, TastePreference> prefs,
            @NonNull Map<String, TrackInteraction> interactions,
            long nowMs) {
        if (prefs.isEmpty() || shelves.isEmpty()) {
            return false;
        }
        boolean anyRanked = false;
        for (MusicApi.Shelf shelf : shelves) {
            if (shelf == null || shelf.header || shelf.allMoods() || shelf.items.size() <= 1) {
                continue;
            }
            List<CandidateItem> shelfCandidates = new ArrayList<>(shelf.items.size());
            Map<String, MusicApi.Item> originals = new HashMap<>();
            for (MusicApi.Item item : shelf.items) {
                CandidateItem c = toCandidate(item, sourceTag);
                if (c != null && c.stableKey() != null && !originals.containsKey(c.stableKey())) {
                    shelfCandidates.add(c);
                    originals.put(c.stableKey(), item);
                }
            }
            RankingResult ranked = MusicRecommendationRanker.rank(shelfCandidates, prefs, interactions, nowMs);
            if (ranked.coldStartFallback) {
                return false;
            }
            List<MusicApi.Item> reordered = new ArrayList<>(shelf.items.size());
            for (RankedCandidate rc : ranked.ranked) {
                String key = rc.item.stableKey();
                MusicApi.Item orig = key != null ? originals.get(key) : null;
                if (orig != null) {
                    if (orig.gmieRecId == null) {
                        orig.gmieRecId = java.util.UUID.randomUUID().toString();
                    }
                    orig.gmieRecSource = sourceTag;
                    orig.gmieShelfTitle = shelf.title;
                    orig.gmieRank = reordered.size();
                    orig.gmieScore = rc.score;
                    reordered.add(orig);
                }
            }
            if (!reordered.isEmpty()) {
                shelf.items.clear();
                shelf.items.addAll(reordered);
                anyRanked = true;
            }
        }
        return anyRanked;
    }

    static boolean personalizeShelvesWithResult(
            @NonNull List<MusicApi.Shelf> shelves,
            @NonNull PersonalizedFeedResult feed,
            @NonNull String pickedTitle) {
        return personalizeShelvesWithResult(shelves, feed, pickedTitle, null);
    }

    static boolean personalizeShelvesWithResult(
            @NonNull List<MusicApi.Shelf> shelves,
            @NonNull PersonalizedFeedResult feed,
            @NonNull String pickedTitle,
            @Nullable SessionContext session) {
        if (feed.coldStartFallback || feed.recommendations.isEmpty()) {
            return false;
        }

        // Map global recommendation rank & score, and collect existing MusicApi.Items by stable key.
        Map<String, Integer> rankIndex = new HashMap<>();
        Map<String, Integer> albumRankIndex = new HashMap<>();
        Map<String, Integer> artistRankIndex = new HashMap<>();
        Map<String, Double> scoreIndex = new HashMap<>();
        Map<String, Double> confIndex = new HashMap<>();
        for (int i = 0; i < feed.recommendations.size(); i++) {
            RankedCandidate rc = feed.recommendations.get(i);
            CandidateItem rec = rc.item;
            String key = rec.stableKey();
            if (key != null && !rankIndex.containsKey(key)) {
                rankIndex.put(key, i);
                scoreIndex.put(key, rc.score);
                confIndex.put(key, rc.confidence);
            }
            if (rec.albumId != null && !albumRankIndex.containsKey(rec.albumId)) {
                albumRankIndex.put(rec.albumId, i);
                scoreIndex.put("b:" + rec.albumId, rc.score);
                confIndex.put("b:" + rec.albumId, rc.confidence);
            }
            if (rec.artistId != null && !artistRankIndex.containsKey(rec.artistId)) {
                artistRankIndex.put(rec.artistId, i);
                scoreIndex.put("b:" + rec.artistId, rc.score);
                confIndex.put("b:" + rec.artistId, rc.confidence);
            }
        }

        Map<String, MusicApi.Item> existingItemsByKey = new HashMap<>();
        for (MusicApi.Shelf shelf : shelves) {
            if (shelf == null || shelf.header || shelf.allMoods()) continue;
            for (MusicApi.Item item : shelf.items) {
                String key = stableKey(item);
                if (key != null && !existingItemsByKey.containsKey(key)) {
                    existingItemsByKey.put(key, item);
                }
            }
        }

        // 1. Reorder each existing non-mood shelf according to personalized rank.
        for (MusicApi.Shelf shelf : shelves) {
            if (shelf == null || shelf.header || shelf.allMoods() || shelf.items.size() <= 1) continue;
            List<MusicApi.Item> deduped = new ArrayList<>(shelf.items.size());
            Set<String> seenInShelf = new HashSet<>();
            for (MusicApi.Item item : shelf.items) {
                String key = stableKey(item);
                if (key == null || seenInShelf.add(key)) {
                    deduped.add(item);
                }
            }
            deduped.sort((a, b) -> {
                int ra = rankOf(a, rankIndex, albumRankIndex, artistRankIndex);
                int rb = rankOf(b, rankIndex, albumRankIndex, artistRankIndex);
                return Integer.compare(ra, rb);
            });
            shelf.items.clear();
            shelf.items.addAll(deduped);
            for (int i = 0; i < shelf.items.size(); i++) {
                MusicApi.Item item = shelf.items.get(i);
                int r = rankOf(item, rankIndex, albumRankIndex, artistRankIndex);
                Double sc = scoreOf(item, scoreIndex);
                Double conf = scoreOf(item, confIndex);
                if (r != Integer.MAX_VALUE && sc != null && sc >= MIN_QUALIFIED_SCORE
                        && conf != null && conf >= MIN_QUALIFIED_CONFIDENCE) {
                    if (item.gmieRecId == null) {
                        item.gmieRecId = java.util.UUID.randomUUID().toString();
                    }
                    item.gmieRecSource = "HOME";
                    item.gmieShelfTitle = shelf.title;
                    item.gmieRank = i;
                    item.gmieScore = sc;
                }
            }
        }

        // 2. Per-candidate quality admission: every candidate must pass quality gate individually.
        List<RankedCandidate> qualifiedSongs = new ArrayList<>();
        Set<String> seenKeys = new HashSet<>();
        for (RankedCandidate rc : feed.recommendations) {
            if (!rc.item.isPlayableSong()) continue;
            if (!isQualifiedPersonalizedCandidate(rc, session)) continue;
            String key = rc.item.stableKey();
            if (key == null || !seenKeys.add(key)) continue;
            MusicApi.Item existing = existingItemsByKey.get(key);
            MusicApi.Item song = existing != null ? existing : toMusicApiItem(rc.item);
            if (!hasValidPlayableSongMetadata(song)) continue;
            qualifiedSongs.add(rc);
        }

        if (qualifiedSongs.size() < MIN_SHELF_ITEMS) {
            // Do not pass off a mixed/low-confidence pool as a personalized Home feed.
            return false;
        }

        // 3. Enrich existing Album & Artist shelves with valid real catalog candidates.
        injectCardsIntoAlbumAndArtistShelves(shelves, feed, existingItemsByKey);

        // 4. Order personalized existing shelves ahead of generic editorial shelves.
        List<MusicApi.Shelf> personalizedOther = new ArrayList<>();
        List<MusicApi.Shelf> genericShelves = new ArrayList<>();
        for (MusicApi.Shelf shelf : shelves) {
            if (shelf == null || shelf.hero || pickedTitle.equals(shelf.title)) continue;
            if (hasPersonalizedCardOrSong(shelf)) {
                personalizedOther.add(shelf);
            } else {
                genericShelves.add(shelf);
            }
        }
        shelves.clear();
        shelves.addAll(personalizedOther);
        shelves.addAll(genericShelves);

        // 5. Dynamic FeedCompositionEngine: compose non-overlapping shelves from qualified candidates.
        return composeDynamicPersonalizedShelves(
                shelves, qualifiedSongs, existingItemsByKey, pickedTitle, session);
    }

    static boolean isQualifiedPersonalizedCandidate(
            @NonNull RankedCandidate rc,
            @Nullable SessionContext session) {
        if (rc.score < MIN_QUALIFIED_SCORE) {
            return false;
        }
        return rc.confidence >= MIN_QUALIFIED_CONFIDENCE || isSessionMatched(rc.item, session);
    }

    static boolean isSessionMatched(
            @NonNull CandidateItem item,
            @Nullable SessionContext session) {
        if (session == null || session.isEmpty()) {
            return false;
        }
        if (item.seedReason != null && item.seedReason.startsWith("session_radio:")) {
            return true;
        }
        String artistKey = TasteFeatureExtractor.resolveArtistId(item.artistId, item.artist);
        if (artistKey != null && session.recentArtistIds.contains(artistKey)) {
            return true;
        }
        for (EntityRef ref : TasteFeatureExtractor.extractStyleRefs(item.title, item.album, item.musicVideoType)) {
            if (session.recentStyleIds.contains(ref.entityId)) {
                return true;
            }
        }
        return false;
    }

    private static boolean composeDynamicPersonalizedShelves(
            @NonNull List<MusicApi.Shelf> shelves,
            @NonNull List<RankedCandidate> qualifiedSongs,
            @NonNull Map<String, MusicApi.Item> existingItemsByKey,
            @NonNull String pickedTitle,
            @Nullable SessionContext session) {
        MusicApi.Shelf oldHero = null;
        MusicApi.Shelf oldPicked = null;
        for (MusicApi.Shelf shelf : shelves) {
            if (shelf == null) continue;
            if (shelf.hero) oldHero = shelf;
            if (pickedTitle.equals(shelf.title)) oldPicked = shelf;
        }
        if (oldHero != null) shelves.remove(oldHero);
        if (oldPicked != null) shelves.remove(oldPicked);

        Set<String> shownVideoIds = new HashSet<>();
        List<MusicApi.Shelf> composed = new ArrayList<>();

        // A. Hero Carousel ("Recommended for you") from top qualified songs, reserving at least
        //    MIN_SHELF_ITEMS for "Picked for you" when enough qualified songs exist.
        int heroCap = qualifiedSongs.size() >= MIN_SHELF_ITEMS * 2
                ? Math.min(MAX_HERO_SONGS, qualifiedSongs.size() - MIN_SHELF_ITEMS)
                : MAX_HERO_SONGS;
        List<MusicApi.Item> heroItems = collectSongs(
                qualifiedSongs, existingItemsByKey, shownVideoIds, heroCap, "Recommended for you", rc -> true);
        if (heroItems.size() >= MIN_SHELF_ITEMS) {
            MusicApi.Shelf heroShelf = new MusicApi.Shelf();
            heroShelf.hero = true;
            heroShelf.title = "Recommended for you";
            heroShelf.items.addAll(heroItems);
            composed.add(heroShelf);
        }

        // B. Active Session Vibe shelf ("Continue your current vibe") when >= 3 qualified session-matched songs remain.
        if (session != null && !session.isEmpty()) {
            List<MusicApi.Item> vibeItems = collectSongs(
                    qualifiedSongs, existingItemsByKey, shownVideoIds, MAX_QUICK_PICKS,
                    "Continue your current vibe", rc -> isSessionMatched(rc.item, session));
            if (vibeItems.size() >= MIN_SHELF_ITEMS) {
                MusicApi.Shelf vibeShelf = new MusicApi.Shelf();
                vibeShelf.title = "Continue your current vibe";
                vibeShelf.items.addAll(vibeItems);
                composed.add(vibeShelf);
            }
        }

        // C. "Picked for you" from remaining qualified songs (or qualified pool if 3..5 total qualified songs).
        List<MusicApi.Item> pickedItems = collectSongs(
                qualifiedSongs, existingItemsByKey, shownVideoIds, MAX_QUICK_PICKS, pickedTitle, rc -> true);
        if (pickedItems.size() < MIN_SHELF_ITEMS && qualifiedSongs.size() >= MIN_SHELF_ITEMS) {
            Set<String> pickedLocalIds = new HashSet<>();
            for (MusicApi.Item it : pickedItems) {
                if (it.videoId != null) pickedLocalIds.add(it.videoId);
            }
            pickedItems.addAll(collectSongs(
                    qualifiedSongs, existingItemsByKey, pickedLocalIds,
                    MIN_SHELF_ITEMS - pickedItems.size(), pickedTitle, rc -> true));
        }
        if (pickedItems.size() >= MIN_SHELF_ITEMS) {
            MusicApi.Shelf pickedShelf = oldPicked != null ? oldPicked : new MusicApi.Shelf();
            pickedShelf.title = pickedTitle;
            pickedShelf.items.clear();
            pickedShelf.items.addAll(pickedItems);
            composed.add(pickedShelf);
        }

        // D. "Discover more like this" from remaining qualified discovery/radio/browse songs.
        List<MusicApi.Item> discoverItems = collectSongs(
                qualifiedSongs, existingItemsByKey, shownVideoIds, MAX_EXPLORE_RECS,
                "Discover more like this",
                rc -> "RADIO".equals(rc.item.candidateSource)
                        || "BROWSE".equals(rc.item.candidateSource)
                        || "SEARCH".equals(rc.item.candidateSource));
        if (discoverItems.size() >= MIN_SHELF_ITEMS) {
            MusicApi.Shelf discoverShelf = new MusicApi.Shelf();
            discoverShelf.title = "Discover more like this";
            discoverShelf.items.addAll(discoverItems);
            composed.add(discoverShelf);
        }

        // E. "Your familiar favorites" from any remaining qualified tracks.
        List<MusicApi.Item> familiarItems = collectSongs(
                qualifiedSongs, existingItemsByKey, shownVideoIds, MAX_QUICK_PICKS,
                "Your familiar favorites", rc -> true);
        if (familiarItems.size() >= MIN_SHELF_ITEMS) {
            MusicApi.Shelf familiarShelf = new MusicApi.Shelf();
            familiarShelf.title = "Your familiar favorites";
            familiarShelf.items.addAll(familiarItems);
            composed.add(familiarShelf);
        }

        if (composed.isEmpty()) {
            return false;
        }
        shelves.addAll(0, composed);
        GmieObservability.emit(Category.ADAPTIVE_CHIPS, "FEED_COMPOSED", "HOME",
                null, "composedShelves=" + composed.size() + ",shown=" + shownVideoIds.size(), 0L,
                Outcome.SUCCESS, "Composed dynamic personalized Home shelves", null);
        return true;
    }

    @NonNull
    private static List<MusicApi.Item> collectSongs(
            @NonNull List<RankedCandidate> qualifiedSongs,
            @NonNull Map<String, MusicApi.Item> existingItemsByKey,
            @NonNull Set<String> shownVideoIds,
            int maxItems,
            @NonNull String shelfTitle,
            @NonNull java.util.function.Predicate<RankedCandidate> filter) {
        List<MusicApi.Item> out = new ArrayList<>();
        Set<String> seenFamilies = new HashSet<>();
        for (RankedCandidate rc : qualifiedSongs) {
            if (out.size() >= maxItems) break;
            if (rc.item.videoId == null || shownVideoIds.contains(rc.item.videoId)) continue;
            if (!filter.test(rc)) continue;
            String fam = TitleNormalizer.baseTrackFamilyKey(rc.item.title, rc.item.artistId, rc.item.artist);
            if (!fam.isEmpty() && !seenFamilies.add(fam)) continue;
            MusicApi.Item existing = existingItemsByKey.get(rc.item.stableKey());
            MusicApi.Item song = existing != null ? existing : toMusicApiItem(rc.item);
            if (!hasValidPlayableSongMetadata(song)) continue;
            song.gmieRecId = java.util.UUID.randomUUID().toString();
            song.gmieRecSource = "HOME";
            song.gmieShelfTitle = shelfTitle;
            song.gmieRank = out.size();
            song.gmieScore = rc.score;
            shownVideoIds.add(rc.item.videoId);
            out.add(song);
        }
        return out;
    }

    private static boolean placeSongHeroAndPickedShelves(
            @NonNull List<MusicApi.Shelf> shelves,
            @NonNull List<MusicApi.Item> preferredSongs,
            @NonNull String heroTitle,
            @NonNull String pickedTitle,
            @NonNull String sourceTag) {
        MusicApi.Shelf oldPicked = null;
        MusicApi.Shelf oldHero = null;
        for (MusicApi.Shelf shelf : shelves) {
            if (shelf == null) continue;
            if (shelf.hero) oldHero = shelf;
            if (pickedTitle.equals(shelf.title)) oldPicked = shelf;
        }
        if (oldHero != null) shelves.remove(oldHero);
        if (oldPicked != null) shelves.remove(oldPicked);

        int heroCap = preferredSongs.size() > MIN_PICKED_NON_HERO
                ? Math.min(MAX_HERO_SONGS, preferredSongs.size() - MIN_PICKED_NON_HERO)
                : MAX_HERO_SONGS;
        List<MusicApi.Item> heroSongs = new ArrayList<>();
        Set<String> heroKeys = new HashSet<>();
        for (MusicApi.Item song : preferredSongs) {
            if (heroSongs.size() >= heroCap) break;
            if (!hasValidPlayableSongMetadata(song)) continue;
            String key = stableKey(song);
            if (key == null || !heroKeys.add(key)) continue;
            if (song.gmieRecId != null) {
                song.gmieRecSource = sourceTag;
                song.gmieShelfTitle = heroTitle;
                song.gmieRank = heroSongs.size();
            }
            heroSongs.add(song);
        }
        // Valid catalog fallback if personalized songs didn't fill Hero: never fabricate metadata.
        if (heroSongs.isEmpty()) {
            for (MusicApi.Shelf shelf : shelves) {
                if (shelf == null || shelf.header || shelf.allMoods()) continue;
                for (MusicApi.Item item : shelf.items) {
                    if (heroSongs.size() >= MAX_HERO_SONGS) break;
                    if (!hasValidPlayableSongMetadata(item)) continue;
                    String key = stableKey(item);
                    if (key != null && heroKeys.add(key)) {
                        heroSongs.add(item);
                    }
                }
                if (heroSongs.size() >= MAX_HERO_SONGS) break;
            }
        }

        List<MusicApi.Item> pickedSongs = new ArrayList<>();
        Set<String> pickedKeys = new HashSet<>();
        for (MusicApi.Item song : preferredSongs) {
            if (pickedSongs.size() >= MAX_QUICK_PICKS) break;
            if (!hasValidPlayableSongMetadata(song)) continue;
            String key = stableKey(song);
            if (key == null || heroKeys.contains(key) || !pickedKeys.add(key)) continue;
            if (song.gmieRecId != null) {
                song.gmieRecSource = sourceTag;
                song.gmieShelfTitle = pickedTitle;
                song.gmieRank = pickedSongs.size();
            }
            pickedSongs.add(song);
        }
        // Only reuse non-hero fallback if there aren't enough distinct songs for Picked for you.
        if (pickedSongs.size() < MIN_PICKED_NON_HERO) {
            for (MusicApi.Item song : preferredSongs) {
                if (pickedSongs.size() >= MIN_PICKED_NON_HERO) break;
                if (!hasValidPlayableSongMetadata(song)) continue;
                String key = stableKey(song);
                if (key == null || !pickedKeys.add(key)) continue;
                pickedSongs.add(song);
            }
        }

        int insertAt = 0;
        if (!heroSongs.isEmpty()) {
            MusicApi.Shelf heroShelf = new MusicApi.Shelf();
            heroShelf.hero = true;
            heroShelf.title = heroTitle;
            heroShelf.items.addAll(heroSongs);
            shelves.add(insertAt++, heroShelf);
        }
        if (!pickedSongs.isEmpty()) {
            MusicApi.Shelf pickedShelf = oldPicked != null ? oldPicked : new MusicApi.Shelf();
            pickedShelf.title = pickedTitle;
            pickedShelf.items.clear();
            pickedShelf.items.addAll(pickedSongs);
            shelves.add(insertAt, pickedShelf);
        }
        return !heroSongs.isEmpty() || !pickedSongs.isEmpty();
    }

    static void ensureCatalogSongHeroShelf(
            @NonNull List<MusicApi.Shelf> shelves,
            @NonNull String heroTitle) {
        placeSongHeroAndPickedShelves(shelves, Collections.emptyList(), heroTitle, "", "HOME");
    }

    private static boolean hasPersonalizedCardOrSong(@NonNull MusicApi.Shelf shelf) {
        if (shelf.header || shelf.allMoods()) return false;
        for (MusicApi.Item item : shelf.items) {
            if (item != null && item.gmieRecId != null && item.gmieScore > 0.0) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasValidPlayableSongMetadata(@Nullable MusicApi.Item item) {
        return item != null
                && item.kind == MusicApi.SONG
                && item.videoId != null && !item.videoId.trim().isEmpty()
                && item.title != null && !item.title.trim().isEmpty()
                && item.art != null && !item.art.trim().isEmpty();
    }

    private static boolean hasValidCatalogCardMetadata(@Nullable MusicApi.Item item) {
        return item != null
                && item.kind == MusicApi.CARD
                && item.title != null && !item.title.trim().isEmpty()
                && item.art != null && !item.art.trim().isEmpty()
                && item.browseId != null && !item.browseId.trim().isEmpty();
    }

    @Nullable
    private static Double scoreOf(
            @NonNull MusicApi.Item item,
            @NonNull Map<String, Double> scoreIndex) {
        String key = stableKey(item);
        if (key != null && scoreIndex.containsKey(key)) {
            return scoreIndex.get(key);
        }
        if (item.browseId != null) {
            Double s = scoreIndex.get("b:" + item.browseId);
            if (s != null) return s;
        }
        if (item.artistId != null) {
            Double s = scoreIndex.get("b:" + item.artistId);
            if (s != null) return s;
        }
        return null;
    }

    private static void injectCardsIntoAlbumAndArtistShelves(
            @NonNull List<MusicApi.Shelf> shelves,
            @NonNull PersonalizedFeedResult feed,
            @NonNull Map<String, MusicApi.Item> existingItemsByKey) {
        List<MusicApi.Item> learnedAlbums = new ArrayList<>();
        Set<String> seenAlbumIds = new HashSet<>();
        List<MusicApi.Item> learnedArtists = new ArrayList<>();
        Set<String> seenArtistIds = new HashSet<>();

        for (RankedCandidate rc : feed.recommendations) {
            if (rc.score < -1.0) continue;
            CandidateItem c = rc.item;
            if (c.kind == MusicCandidateGenerator.KIND_CARD && c.browseId != null
                    && c.title != null && !c.title.trim().isEmpty()
                    && c.artUrl != null && !c.artUrl.trim().isEmpty()) {
                if (c.browseId.startsWith("MPREb_") && seenAlbumIds.add(c.browseId)) {
                    MusicApi.Item existing = existingItemsByKey.get("b:" + c.browseId);
                    MusicApi.Item alb = existing != null ? existing : toMusicApiItem(c);
                    if (hasValidCatalogCardMetadata(alb)) {
                        alb.pageType = "MUSIC_PAGE_TYPE_ALBUM";
                        if (alb.gmieRecId == null) alb.gmieRecId = java.util.UUID.randomUUID().toString();
                        alb.gmieRecSource = "HOME";
                        alb.gmieScore = rc.score;
                        learnedAlbums.add(alb);
                    }
                } else if (c.browseId.startsWith("UC") && seenArtistIds.add(c.browseId)) {
                    MusicApi.Item existing = existingItemsByKey.get("b:" + c.browseId);
                    MusicApi.Item art = existing != null ? existing : toMusicApiItem(c);
                    if (hasValidCatalogCardMetadata(art)) {
                        art.round = true;
                        if (art.gmieRecId == null) art.gmieRecId = java.util.UUID.randomUUID().toString();
                        art.gmieRecSource = "HOME";
                        art.gmieScore = rc.score;
                        learnedArtists.add(art);
                    }
                }
            } else if (c.albumId != null && c.albumId.startsWith("MPREb_") && seenAlbumIds.add(c.albumId)) {
                MusicApi.Item existing = existingItemsByKey.get("b:" + c.albumId);
                if (hasValidCatalogCardMetadata(existing)) {
                    if (existing.gmieRecId == null) existing.gmieRecId = java.util.UUID.randomUUID().toString();
                    existing.gmieRecSource = "HOME";
                    existing.gmieScore = rc.score;
                    learnedAlbums.add(existing);
                }
            }
        }

        for (MusicApi.Shelf shelf : shelves) {
            if (shelf == null || shelf.header || shelf.allMoods() || shelf.allSongs() || shelf.items.isEmpty()) continue;
            if (isAlbumShelf(shelf) && !learnedAlbums.isEmpty()) {
                mergeUniqueCards(shelf.items, learnedAlbums, 12);
                tagShelfAttribution(shelf, "HOME");
            } else if (isArtistShelf(shelf) && !learnedArtists.isEmpty()) {
                mergeUniqueCards(shelf.items, learnedArtists, 12);
                tagShelfAttribution(shelf, "HOME");
            }
        }
    }

    private static void tagShelfAttribution(@NonNull MusicApi.Shelf shelf, @NonNull String source) {
        for (int i = 0; i < shelf.items.size(); i++) {
            MusicApi.Item item = shelf.items.get(i);
            if (item != null && item.gmieRecId != null) {
                item.gmieRecSource = source;
                item.gmieShelfTitle = shelf.title;
                item.gmieRank = i;
            }
        }
    }

    private static boolean isAlbumShelf(@NonNull MusicApi.Shelf shelf) {
        if (shelf.title != null && shelf.title.toLowerCase(java.util.Locale.US).contains("album")) return true;
        int albumItems = 0;
        for (MusicApi.Item item : shelf.items) {
            if ("MUSIC_PAGE_TYPE_ALBUM".equals(item.pageType)
                    || (item.browseId != null && item.browseId.startsWith("MPREb_"))) {
                albumItems++;
            }
        }
        return albumItems > 0 && albumItems * 2 >= shelf.items.size();
    }

    private static boolean isArtistShelf(@NonNull MusicApi.Shelf shelf) {
        if (shelf.title != null && shelf.title.toLowerCase(java.util.Locale.US).contains("artist")) return true;
        int artistItems = 0;
        for (MusicApi.Item item : shelf.items) {
            if (item.round || (item.browseId != null && item.browseId.startsWith("UC"))) {
                artistItems++;
            }
        }
        return artistItems > 0 && artistItems * 2 >= shelf.items.size();
    }

    private static void mergeUniqueCards(
            @NonNull List<MusicApi.Item> target,
            @NonNull List<MusicApi.Item> preferred,
            int maxSize) {
        List<MusicApi.Item> merged = new ArrayList<>(Math.min(maxSize, target.size() + preferred.size()));
        Set<String> seen = new HashSet<>();
        for (MusicApi.Item item : preferred) {
            if (merged.size() >= maxSize) break;
            String key = stableKey(item);
            if (key == null || seen.add(key)) {
                merged.add(item);
            }
        }
        for (MusicApi.Item item : target) {
            if (merged.size() >= maxSize) break;
            String key = stableKey(item);
            if (key == null || seen.add(key)) {
                merged.add(item);
            }
        }
        target.clear();
        target.addAll(merged);
    }

    /**
     * Enriches zero-prefix or query-aware search suggestions on a background worker thread.
     * Preserves remote words and local search history; never touches the main thread.
     */
    static void personalizeSearchSuggestions(
            @NonNull Context context,
            @NonNull String query,
            @NonNull MusicApi.Suggestions suggestions) {
        try {
            Context app = context.getApplicationContext();
            String accountKey = MusicEventTracker.resolveAccountKey(app);
            SQLiteDatabase db = GmieDatabaseHelper.instance(app).getReadableDatabase();
            long nowMs = System.currentTimeMillis();

            ProfileSummary summary = TasteProfileRepository.getProfileSummary(db, accountKey, 6, nowMs);
            Map<String, TastePreference> prefs = TasteProfileRepository.getAllPreferencesMap(db, accountKey, nowMs);
            Map<String, TrackInteraction> interactions = TasteProfileRepository.getTrackInteractionsMap(db, accountKey);

            String suggestionsTitle = app.getString(R.string.meetune_suggestions_title);
            if (!suggestions.songs.items.isEmpty() && (suggestions.songs.title == null || suggestions.songs.title.isEmpty())) {
                suggestions.songs.title = suggestionsTitle;
            }

            if (query.isEmpty()) {
                long tasteGen = TasteLearningEngine.instance(app).getTasteGeneration();
                RecommendationContext searchCtx = RecommendationContext.forSearch(
                        accountKey, "", SessionContextProvider.getSessionContext(db, accountKey, nowMs), tasteGen, nowMs);
                PersonalizedFeedResult cached = PersonalizedFeedRepository.instance(app)
                        .getCachedFeedIfValid(accountKey, nowMs);
                if (cached == null) {
                    List<CandidateItem> pool = new MeeTuneCatalogGateway(app).fetchLocalHistoryAndLibrary();
                    RankingResult rankedLocal = MusicRecommendationRanker.rank(
                            pool, prefs, interactions, searchCtx, RankingConfig.forSearch(), null);
                    if (!rankedLocal.coldStartFallback) {
                        applyZeroPrefixSongs(suggestions.songs, rankedLocal.ranked, 6, interactions);
                    }
                } else if (!cached.coldStartFallback) {
                    applyZeroPrefixSongs(suggestions.songs, cached.recommendations, 6, interactions);
                }
            } else if (!suggestions.songs.items.isEmpty()) {
                personalizeSearchShelvesWithTaste(query, Collections.singletonList(suggestions.songs), prefs, interactions, nowMs);
            }

            if (!suggestions.songs.items.isEmpty() && (suggestions.songs.title == null || suggestions.songs.title.isEmpty())) {
                suggestions.songs.title = suggestionsTitle;
            }
            appendTasteSuggestionWords(query, summary, suggestions.words, 4);
        } catch (Throwable t) {
            Log.w(TAG, "personalizeSearchSuggestions failed: " + t.getMessage());
        }
    }

    /**
     * Re-ranks search result shelves with query relevance strictly dominant over taste boost.
     * Preserves top-result placement and all result types/filters.
     */
    static void personalizeSearchShelves(
            @NonNull Context context,
            @NonNull String query,
            @NonNull List<MusicApi.Shelf> shelves) {
        try {
            Context app = context.getApplicationContext();
            String accountKey = MusicEventTracker.resolveAccountKey(app);
            SQLiteDatabase db = GmieDatabaseHelper.instance(app).getReadableDatabase();
            long nowMs = System.currentTimeMillis();
            Map<String, TastePreference> prefs = TasteProfileRepository.getAllPreferencesMap(db, accountKey, nowMs);
            Map<String, TrackInteraction> interactions = TasteProfileRepository.getTrackInteractionsMap(db, accountKey);
            personalizeSearchShelvesWithTaste(query, shelves, prefs, interactions, nowMs);
        } catch (Throwable t) {
            Log.w(TAG, "personalizeSearchShelves failed: " + t.getMessage());
        }
    }

    static void personalizeSearchShelvesWithTaste(
            @NonNull String query,
            @NonNull List<MusicApi.Shelf> shelves,
            @NonNull Map<String, TastePreference> prefs,
            @NonNull Map<String, TrackInteraction> interactions,
            long nowMs) {
        if (prefs.isEmpty() || shelves.isEmpty()) return;
        String normQuery = query.trim().toLowerCase(Locale.US);
        for (MusicApi.Shelf shelf : shelves) {
            if (shelf == null || shelf.header || shelf.items.size() <= 1) continue;
            int startIndex = shelf.top ? 1 : 0; // preserve search's top result at index 0
            if (shelf.items.size() - startIndex <= 1) continue;

            List<MusicApi.Item> tail = new ArrayList<>(shelf.items.subList(startIndex, shelf.items.size()));
            List<CandidateItem> candidates = new ArrayList<>(tail.size());
            Map<String, Integer> origIndex = new HashMap<>();
            for (int i = 0; i < tail.size(); i++) {
                MusicApi.Item item = tail.get(i);
                CandidateItem c = toCandidate(item, "SEARCH");
                if (c != null && c.stableKey() != null) {
                    candidates.add(c);
                    origIndex.put(c.stableKey(), i);
                }
            }
            RankingResult ranked = MusicRecommendationRanker.rank(candidates, prefs, interactions, nowMs);
            if (ranked.coldStartFallback) return;

            Map<String, Double> tasteScoreByKey = new HashMap<>();
            for (RankedCandidate rc : ranked.ranked) {
                String k = rc.item.stableKey();
                if (k != null) {
                    double bounded = Math.max(-2.5, Math.min(2.5, rc.score * 0.25));
                    tasteScoreByKey.put(k, bounded);
                }
            }

            Map<MusicApi.Item, Double> finalScore = new HashMap<>(tail.size());
            for (int i = 0; i < tail.size(); i++) {
                MusicApi.Item item = tail.get(i);
                double relevance = computeSearchRelevance(normQuery, item, i);
                String k = stableKey(item);
                double taste = k != null && tasteScoreByKey.containsKey(k) ? tasteScoreByKey.get(k) : 0.0;
                finalScore.put(item, relevance + taste);
            }
            tail.sort((a, b) -> Double.compare(finalScore.get(b), finalScore.get(a)));

            MusicApi.Item topItem = shelf.top ? shelf.items.get(0) : null;
            shelf.items.clear();
            if (topItem != null) shelf.items.add(topItem);
            shelf.items.addAll(tail);
            for (int i = 0; i < shelf.items.size(); i++) {
                MusicApi.Item item = shelf.items.get(i);
                String k = stableKey(item);
                Double taste = k != null ? tasteScoreByKey.get(k) : null;
                if (taste != null && taste > 0.0) {
                    if (item.gmieRecId == null) item.gmieRecId = java.util.UUID.randomUUID().toString();
                    item.gmieRecSource = "SEARCH";
                    item.gmieShelfTitle = shelf.title;
                    item.gmieRank = i;
                    item.gmieScore = taste;
                }
            }
        }
    }

    static void appendTasteSuggestionWords(
            @NonNull String query,
            @NonNull ProfileSummary summary,
            @NonNull List<String> words,
            int maxAdded) {
        Set<String> seen = new HashSet<>();
        for (String w : words) {
            if (w != null) seen.add(w.trim().toLowerCase(Locale.US));
        }
        String qLower = query.trim().toLowerCase(Locale.US);
        int added = 0;
        for (TastePreference artist : summary.topArtists) {
            if (added >= maxAdded) break;
            if (artist.affinityScore <= 0.0 || artist.displayName == null) continue;
            String label = artist.displayName.trim();
            String lower = label.toLowerCase(Locale.US);
            if (!label.isEmpty() && (qLower.isEmpty() || lower.contains(qLower)) && seen.add(lower)) {
                words.add(label);
                added++;
            }
        }
        for (TastePreference style : summary.topStyles) {
            if (added >= maxAdded) break;
            if (style.affinityScore <= 0.0 || style.displayName == null) continue;
            if (!style.entityId.startsWith("style:") && !style.entityId.startsWith("mood:")) continue;
            String label = style.displayName.trim();
            String lower = label.toLowerCase(Locale.US);
            if (!label.isEmpty() && (qLower.isEmpty() || lower.contains(qLower)) && seen.add(lower)) {
                words.add(label);
                added++;
            }
        }
    }

    private static void applyZeroPrefixSongs(
            @NonNull MusicApi.Shelf songShelf,
            @NonNull List<RankedCandidate> ranked,
            int maxSongs,
            @NonNull Map<String, TrackInteraction> interactions) {
        Set<String> seen = new HashSet<>();
        Set<String> seenFamilies = new HashSet<>();
        for (MusicApi.Item existing : songShelf.items) {
            String k = stableKey(existing);
            if (k != null) seen.add(k);
        }
        // First pass: prioritize related new discovery tracks (unplayed) with base-title deduplication.
        for (int pass = 0; pass < 2 && songShelf.items.size() < maxSongs; pass++) {
            boolean discoveryOnly = (pass == 0);
            for (RankedCandidate rc : ranked) {
                if (songShelf.items.size() >= maxSongs) break;
                if (!rc.item.isPlayableSong() || rc.score <= 0.0) continue;
                TrackInteraction ti = rc.item.videoId != null ? interactions.get(rc.item.videoId) : null;
                boolean isFamiliar = ti != null && ti.playCount > 0;
                if (discoveryOnly && isFamiliar) continue;
                String fam = TitleNormalizer.baseTrackFamilyKey(rc.item.title, rc.item.artistId, rc.item.artist);
                if (!fam.isEmpty() && !seenFamilies.add(fam)) continue;
                String k = rc.item.stableKey();
                if (k != null && seen.add(k)) {
                    MusicApi.Item song = toMusicApiItem(rc.item);
                    song.gmieRecId = java.util.UUID.randomUUID().toString();
                    song.gmieRecSource = "SEARCH";
                    song.gmieShelfTitle = songShelf.title != null ? songShelf.title : "Suggestions";
                    song.gmieRank = songShelf.items.size();
                    song.gmieScore = rc.score;
                    songShelf.items.add(song);
                }
            }
        }
    }

    private static double computeSearchRelevance(
            @NonNull String normQuery,
            @NonNull MusicApi.Item item,
            int originalIndex) {
        int tier = 0;
        if (!normQuery.isEmpty()) {
            String title = item.title != null ? item.title.toLowerCase(Locale.US) : "";
            String artist = item.artist != null ? item.artist.toLowerCase(Locale.US) : "";
            if (title.equals(normQuery) || artist.equals(normQuery)) {
                tier = 3;
            } else if (title.startsWith(normQuery) || artist.startsWith(normQuery)) {
                tier = 2;
            } else if (title.contains(normQuery) || artist.contains(normQuery)) {
                tier = 1;
            }
        }
        return (tier * 100.0) - (originalIndex * 0.5);
    }

    @NonNull
    static List<CandidateItem> extractCandidates(@NonNull List<MusicApi.Shelf> shelves) {
        List<CandidateItem> out = new ArrayList<>();
        for (MusicApi.Shelf shelf : shelves) {
            if (shelf == null || shelf.header || shelf.allMoods()) continue;
            for (MusicApi.Item item : shelf.items) {
                CandidateItem c = toCandidate(item, "HOME");
                if (c != null) out.add(c);
            }
        }
        return out;
    }

    @Nullable
    private static CandidateItem toCandidate(@Nullable MusicApi.Item item, @NonNull String source) {
        if (item == null || MusicApi.isNonMusicItem(item)) return null;
        int kind = item.kind == MusicApi.SONG ? MusicCandidateGenerator.KIND_SONG : MusicCandidateGenerator.KIND_CARD;
        return new CandidateItem(
                item.videoId,
                item.playlistId,
                item.browseId,
                item.params,
                kind,
                item.title,
                item.subtitle,
                item.artist != null ? item.artist : MeeTune.artist(item.subtitle),
                item.artistId,
                item.album,
                item.albumId,
                item.art,
                item.duration,
                item.durationMs,
                item.musicVideoType,
                source,
                null);
    }

    @NonNull
    static MusicApi.Item toMusicApiItem(@NonNull CandidateItem c) {
        MusicApi.Item item = new MusicApi.Item();
        item.videoId = c.videoId;
        item.playlistId = c.playlistId;
        item.browseId = c.browseId;
        item.params = c.params;
        item.kind = c.kind == MusicCandidateGenerator.KIND_SONG ? MusicApi.SONG : MusicApi.CARD;
        item.title = c.title;
        item.subtitle = c.subtitle;
        item.artist = c.artist;
        item.artistId = c.artistId;
        item.album = c.album;
        item.albumId = c.albumId;
        item.art = c.artUrl;
        item.duration = c.duration;
        item.durationMs = c.durationMs;
        item.musicVideoType = c.musicVideoType;
        return item;
    }

    private static int rankOf(
            @NonNull MusicApi.Item item,
            @NonNull Map<String, Integer> rankIndex,
            @NonNull Map<String, Integer> albumRankIndex,
            @NonNull Map<String, Integer> artistRankIndex) {
        String key = stableKey(item);
        if (key != null && rankIndex.containsKey(key)) {
            return rankIndex.get(key);
        }
        if (item.browseId != null) {
            Integer alb = albumRankIndex.get(item.browseId);
            if (alb != null) return alb;
            Integer art = artistRankIndex.get(item.browseId);
            if (art != null) return art;
        }
        if (item.artistId != null && artistRankIndex.containsKey(item.artistId)) {
            return artistRankIndex.get(item.artistId);
        }
        return Integer.MAX_VALUE;
    }

    @Nullable
    private static String stableKey(@Nullable MusicApi.Item item) {
        if (item == null) return null;
        if (item.videoId != null && !item.videoId.trim().isEmpty()) return "v:" + item.videoId.trim();
        if (item.browseId != null && !item.browseId.trim().isEmpty()) return "b:" + item.browseId.trim();
        return null;
    }
}
