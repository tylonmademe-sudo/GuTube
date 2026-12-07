package com.newtube.mobile.gmie;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;

import androidx.annotation.NonNull;

import com.newtube.mobile.gmie.GmieModels.EventType;
import com.newtube.mobile.gmie.GmieModels.MusicEvent;
import com.newtube.mobile.gmie.MusicCandidateGenerator.CandidateItem;
import com.newtube.mobile.gmie.MusicCandidateGenerator.CatalogGateway;
import com.newtube.mobile.gmie.MusicRecommendationRanker.RankedCandidate;
import com.newtube.mobile.gmie.PersonalizedFeedRepository.PersonalizedFeedResult;
import com.newtube.mobile.gmie.SessionContextProvider.SessionContext;
import com.newtube.mobile.gmie.UserTasteModel.ProfileSummary;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * Deterministic on-device evaluation runner for GMIE 3.3 multi-step user journeys.
 * Runs entirely against local SQLite + deterministic {@link CatalogGateway} fixtures.
 */
public final class GmieEvaluationRunner {
    private GmieEvaluationRunner() {
    }

    public static final class ScenarioOutcome {
        @NonNull public final String name;
        public final boolean passed;
        @NonNull public final String detail;

        public ScenarioOutcome(@NonNull String name, boolean passed, @NonNull String detail) {
            this.name = name;
            this.passed = passed;
            this.detail = detail;
        }
    }

    public static final class EvaluationReport {
        @NonNull public final List<ScenarioOutcome> outcomes;
        public final int passedCount;
        public final int totalCount;

        public EvaluationReport(@NonNull List<ScenarioOutcome> outcomes) {
            this.outcomes = Collections.unmodifiableList(outcomes);
            int p = 0;
            for (ScenarioOutcome o : outcomes) {
                if (o.passed) p++;
            }
            this.passedCount = p;
            this.totalCount = outcomes.size();
        }

        public boolean allPassed() {
            return passedCount == totalCount;
        }
    }

    @NonNull
    public static EvaluationReport runAll(
            @NonNull Context context,
            @NonNull SQLiteDatabase db,
            @NonNull String accountKey) {
        List<ScenarioOutcome> outcomes = new ArrayList<>();
        long baseNow = 1_700_000_000_000L;

        // Scenario 1: Cold-start -> Search "KU LO SA" -> Select -> Complete + 2nd artist track -> Home adapts.
        outcomes.add(runSearchPlayExploreScenario(context, db, accountKey + "_s1", baseNow));

        // Scenario 2: Search-only without playback -> bounded discovery, no permanent taste corruption.
        outcomes.add(runSearchOnlyNoCorruptionScenario(context, db, accountKey + "_s2", baseNow + 100_000L));

        // Scenario 3: Skip / Dislike suppresses track & artist.
        outcomes.add(runNegativeFeedbackScenario(context, db, accountKey + "_s3", baseNow + 200_000L));

        // Scenario 4: ON/OFF toggle preserves data and disables personalization cleanly.
        outcomes.add(runOnOffLifecycleScenario(context, db, accountKey + "_s4", baseNow + 300_000L));

        return new EvaluationReport(outcomes);
    }

    @NonNull
    private static ScenarioOutcome runSearchPlayExploreScenario(
            @NonNull Context context,
            @NonNull SQLiteDatabase db,
            @NonNull String acct,
            long nowMs) {
        String journeyMeta = "{\"journey_id\":\"j_kulosa_1\"}";
        String completeMeta = "{\"journey_id\":\"j_kulosa_1\",\"listen_ms\":148000,\"duration_ms\":148000}";
        String completeMeta2 = "{\"journey_id\":\"j_kulosa_1\",\"listen_ms\":160000,\"duration_ms\":160000}";
        List<MusicEvent> events = Arrays.asList(
                new MusicEvent(UUID.randomUUID().toString(), EventType.SEARCH_SUBMITTED, null, null, null, null, null, null,
                        "KU LO SA", "SEARCH", "s1", acct, nowMs - 50_000L, journeyMeta),
                new MusicEvent(UUID.randomUUID().toString(), EventType.SEARCH_RESULT_SELECTED, "vid_kulosa", "KU LO SA",
                        "art_oxlade", "Oxlade", "alb_oxlade", "KU LO SA", "KU LO SA", "SEARCH", "s1", acct,
                        nowMs - 45_000L, journeyMeta),
                new MusicEvent(UUID.randomUUID().toString(), EventType.TRACK_COMPLETED, "vid_kulosa", "KU LO SA",
                        "art_oxlade", "Oxlade", "alb_oxlade", "KU LO SA", "KU LO SA", "SEARCH", "s1", acct,
                        nowMs - 20_000L, completeMeta),
                new MusicEvent(UUID.randomUUID().toString(), EventType.TRACK_COMPLETED, "vid_oxlade_2", "AWAY",
                        "art_oxlade", "Oxlade", "alb_oxy", "OXY", null, "RADIO", "s1", acct,
                        nowMs - 10_000L, completeMeta2)
        );
        insertEvents(db, acct, nowMs, events);
        TasteLearningEngine.instance(context).learnIncrementalSync(500);

        CatalogGateway gateway = new EvalCatalogGateway();
        PersonalizedFeedRepository repo = new PersonalizedFeedRepository(context, gateway);
        SessionContext session = SessionContextProvider.getSessionContext(db, acct, nowMs);
        RecommendationContext ctx = RecommendationContext.forHome(acct, session, 1L, nowMs);
        PersonalizedFeedResult result = repo.getPersonalizedFeedWithContext(db, ctx, null, true);

        boolean ok = !result.coldStartFallback
                && !result.recommendations.isEmpty()
                && "art_oxlade".equals(result.recommendations.get(0).item.artistId)
                && !session.searchJourneys.isEmpty()
                && session.searchJourneys.get(0).meaningfulPlay;
        return new ScenarioOutcome("search_play_explore", ok,
                "recs=" + result.recommendations.size()
                        + ",topArtist=" + (!result.recommendations.isEmpty() ? result.recommendations.get(0).item.artistId : "none"));
    }

    @NonNull
    private static ScenarioOutcome runSearchOnlyNoCorruptionScenario(
            @NonNull Context context,
            @NonNull SQLiteDatabase db,
            @NonNull String acct,
            long nowMs) {
        List<MusicEvent> events = Collections.singletonList(
                new MusicEvent(UUID.randomUUID().toString(), EventType.SEARCH_SUBMITTED, null, null, null, null, null, null,
                        "lofi beats", "SEARCH", "s2", acct, nowMs - 5_000L, "{\"journey_id\":\"j_lofi\"}"));
        insertEvents(db, acct, nowMs, events);
        TasteLearningEngine.instance(context).learnIncrementalSync(500);
        ProfileSummary summary = TasteProfileRepository.getProfileSummary(db, acct, 5, nowMs);
        SessionContext session = SessionContextProvider.getSessionContext(db, acct, nowMs);
        boolean ok = summary.topArtists.isEmpty()
                && summary.topTracks.isEmpty()
                && session.orderedPositiveTrackIds.isEmpty()
                && !session.recentSearchQueries.isEmpty();
        return new ScenarioOutcome("search_only_no_taste_corruption", ok,
                "topArtists=" + summary.topArtists.size() + ",queries=" + session.recentSearchQueries.size());
    }

    @NonNull
    private static ScenarioOutcome runNegativeFeedbackScenario(
            @NonNull Context context,
            @NonNull SQLiteDatabase db,
            @NonNull String acct,
            long nowMs) {
        List<MusicEvent> events = Arrays.asList(
                new MusicEvent(UUID.randomUUID().toString(), EventType.TRACK_LIKED, "vid_good", "Good Vibe",
                        "art_good", "Good Artist", null, null, null, "HOME", "s3", acct, nowMs - 20_000L, null),
                new MusicEvent(UUID.randomUUID().toString(), EventType.TRACK_DISLIKED, "vid_bad", "Bad Vibe",
                        "art_bad", "Bad Artist", null, null, null, "HOME", "s3", acct, nowMs - 10_000L, null)
        );
        insertEvents(db, acct, nowMs, events);
        TasteLearningEngine.instance(context).learnIncrementalSync(500);
        CatalogGateway gateway = new EvalCatalogGateway();
        PersonalizedFeedRepository repo = new PersonalizedFeedRepository(context, gateway);
        SessionContext session = SessionContextProvider.getSessionContext(db, acct, nowMs);
        PersonalizedFeedResult result = repo.getPersonalizedFeedWithContext(
                db, RecommendationContext.forHome(acct, session, 2L, nowMs), null, true);

        int goodIdx = -1;
        int badIdx = -1;
        for (int i = 0; i < result.recommendations.size(); i++) {
            RankedCandidate rc = result.recommendations.get(i);
            if ("vid_good_2".equals(rc.item.videoId)) goodIdx = i;
            if ("vid_bad".equals(rc.item.videoId)) badIdx = i;
        }
        boolean ok = goodIdx >= 0 && (badIdx < 0 || goodIdx < badIdx);
        return new ScenarioOutcome("negative_feedback_suppression", ok,
                "goodIdx=" + goodIdx + ",badIdx=" + badIdx);
    }

    @NonNull
    private static ScenarioOutcome runOnOffLifecycleScenario(
            @NonNull Context context,
            @NonNull SQLiteDatabase db,
            @NonNull String acct,
            long nowMs) {
        boolean prev = GmieObservability.isEnabled(context);
        try {
            GmieObservability.setEnabled(context, false);
            PersonalizedFeedRepository repo = new PersonalizedFeedRepository(context, new EvalCatalogGateway());
            SessionContext empty = new SessionContext(
                    Collections.emptySet(), Collections.emptySet(), Collections.emptySet());
            PersonalizedFeedResult offRes = repo.getPersonalizedFeedWithContext(
                    db, RecommendationContext.forHome(acct, empty, 0L, nowMs), null, true);
            GmieObservability.setEnabled(context, true);
            boolean ok = offRes.coldStartFallback && offRes.recommendations.isEmpty();
            return new ScenarioOutcome("on_off_lifecycle", ok,
                    "offColdStart=" + offRes.coldStartFallback + ",offRecs=" + offRes.recommendations.size());
        } finally {
            GmieObservability.setEnabled(context, prev);
        }
    }

    private static void insertEvents(
            @NonNull SQLiteDatabase db,
            @NonNull String acct,
            long nowMs,
            @NonNull List<MusicEvent> events) {
        MusicEventTracker.ensureProfileExists(db, acct, nowMs);
        for (MusicEvent e : events) {
            MusicEventTracker.insertEventIfNew(db, e);
        }
    }

    private static final class EvalCatalogGateway implements CatalogGateway {
        @NonNull
        @Override
        public List<CandidateItem> fetchHomeCandidates() {
            return Arrays.asList(
                    song("vid_oxlade_new", "Ovation", "Oxlade", "art_oxlade", "HOME"),
                    song("vid_good_2", "Good Song 2", "Good Artist", "art_good", "HOME"),
                    song("vid_bad", "Bad Vibe", "Bad Artist", "art_bad", "HOME"),
                    song("vid_generic", "Generic Chart", "Chart Artist", "art_chart", "HOME")
            );
        }

        @NonNull
        @Override
        public List<CandidateItem> fetchBrowseCandidates(@NonNull String browseId) {
            return Collections.emptyList();
        }

        @NonNull
        @Override
        public List<CandidateItem> fetchRadioCandidates(@NonNull String videoId) {
            if ("vid_kulosa".equals(videoId) || "vid_oxlade_2".equals(videoId)) {
                return Collections.singletonList(song("vid_oxlade_radio", "Ku Lo Sa Remix", "Oxlade", "art_oxlade", "RADIO"));
            }
            return Collections.emptyList();
        }

        @NonNull
        @Override
        public List<CandidateItem> fetchSearchCandidates(@NonNull String query) {
            return Collections.emptyList();
        }

        @NonNull
        @Override
        public List<CandidateItem> fetchLocalHistoryAndLibrary() {
            return Collections.emptyList();
        }

        private static CandidateItem song(String vid, String title, String artist, String artistId, String src) {
            return new CandidateItem(vid, null, null, null, MusicCandidateGenerator.KIND_SONG,
                    title, artist, artist, artistId, null, null, "https://img/a.jpg", "3:10", 190_000L,
                    "MUSIC_VIDEO_TYPE_ATV", src, null);
        }
    }
}
