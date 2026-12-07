package com.newtube.mobile.gmie;

import android.app.Application;
import android.database.sqlite.SQLiteDatabase;

import com.newtube.mobile.gmie.GmieModels.EventType;
import com.newtube.mobile.gmie.GmieModels.MusicEvent;
import com.newtube.mobile.gmie.GmieModels.ProvenanceInfo;
import com.newtube.mobile.gmie.GmieModels.TrackSnapshot;
import com.newtube.mobile.gmie.MusicCandidateGenerator.CandidateItem;
import com.newtube.mobile.gmie.MusicRecommendationRanker.RankingResult;
import com.newtube.mobile.gmie.SessionContextProvider.SessionContext;
import com.newtube.mobile.gmie.UserTasteModel.EntityType;
import com.newtube.mobile.gmie.UserTasteModel.TastePreference;
import com.newtube.mobile.ui.meetune.AdaptiveDiscoveryChips;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.ConscryptMode;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, application = Application.class)
@ConscryptMode(ConscryptMode.Mode.OFF)
public class GmieControlCenterAndEvaluationTest {
    private Application mApp;
    private SQLiteDatabase mDb;

    @Before
    public void setUp() {
        mApp = RuntimeEnvironment.getApplication();
        GmieDatabaseHelper.resetInstanceForTests();
        GmieObservability.resetForTests(mApp);
        mDb = GmieDatabaseHelper.instance(mApp).getWritableDatabase();
    }

    @After
    public void tearDown() {
        GmieObservability.resetForTests(mApp);
        GmieDatabaseHelper.resetInstanceForTests();
    }

    @Test
    public void evaluationRunner_allScenariosPass() {
        GmieEvaluationRunner.EvaluationReport report = GmieEvaluationRunner.runAll(mApp, mDb, "eval_acct");
        assertTrue("Expected all evaluation scenarios to pass, got " + report.passedCount + "/" + report.totalCount,
                report.allPassed());
    }

    @Test
    public void searchJourneyFifoProvenance_preservesDistinctJourneysAcrossRepeatedTrack() {
        MusicEventTracker tracker = MusicEventTracker.instance(mApp);
        TrackSnapshot trackA = new TrackSnapshot("vid_A", "KU LO SA", "art_ox", "Oxlade", null, null, 148_000L, null, null);
        TrackSnapshot trackB = new TrackSnapshot("vid_B", "Kesariya", "art_ari", "Arijit", null, null, 200_000L, null, null);

        tracker.recordSearchSubmitted("KU LO SA", 0, "Songs");
        tracker.recordSearchResultSelected(trackA, "KU LO SA", 0, true, "SEARCH", null);

        tracker.recordSearchSubmitted("Hindi hits", 0, "Songs");
        tracker.recordSearchResultSelected(trackB, "Hindi hits", 0, true, "SEARCH", null);

        tracker.recordSearchSubmitted("KU LO SA", 0, "Songs");
        tracker.recordSearchResultSelected(trackA, "KU LO SA", 0, true, "SEARCH", null);

        ProvenanceInfo firstA = tracker.consumeOrPeekProvenance("vid_A", "SEARCH");
        ProvenanceInfo firstB = tracker.consumeOrPeekProvenance("vid_B", "SEARCH");
        ProvenanceInfo secondA = tracker.consumeOrPeekProvenance("vid_A", "SEARCH");

        assertNotNull(firstA);
        assertNotNull(firstB);
        assertNotNull(secondA);
        assertNotNull(firstA.searchJourneyId);
        assertNotNull(firstB.searchJourneyId);
        assertNotNull(secondA.searchJourneyId);
        assertNotEquals(firstA.searchJourneyId, firstB.searchJourneyId);
        assertNotEquals(firstA.searchJourneyId, secondA.searchJourneyId);
    }

    @Test
    public void cumulativeListeningAggregation_preventsSingleTrackRepeatFromUnlockingChip() {
        long now = 1_700_000_000_000L;
        String acct = "cumul_acct";
        List<MusicEvent> events = Arrays.asList(
                new MusicEvent(UUID.randomUUID().toString(), EventType.LISTENING_PROGRESS, "vid_1", "Song 1",
                        "art_ox", "Oxlade", null, null, null, "HOME", "sess_1", acct, now - 30_000L,
                        "{\"total_session_listen_ms\":35000,\"duration_ms\":180000}"),
                new MusicEvent(UUID.randomUUID().toString(), EventType.LISTENING_PROGRESS, "vid_1", "Song 1",
                        "art_ox", "Oxlade", null, null, null, "HOME", "sess_1", acct, now - 20_000L,
                        "{\"total_session_listen_ms\":65000,\"duration_ms\":180000}"),
                new MusicEvent(UUID.randomUUID().toString(), EventType.LISTENING_PROGRESS, "vid_1", "Song 1",
                        "art_ox", "Oxlade", null, null, null, "HOME", "sess_1", acct, now - 10_000L,
                        "{\"total_session_listen_ms\":95000,\"duration_ms\":180000}")
        );
        MusicEventTracker.ensureProfileExists(mDb, acct, now);
        for (MusicEvent e : events) {
            MusicEventTracker.insertEventIfNew(mDb, e);
        }
        SessionContext session = SessionContextProvider.getSessionContext(mDb, acct, now);

        assertEquals(1, session.orderedPositiveTrackIds.size());
        assertEquals(1, session.positiveTracksByArtist.get("art_ox").size());

        AdaptiveDiscoveryChips.ChipEvaluationResult eval =
                AdaptiveDiscoveryChips.evaluateChips(null, session, Collections.emptyList());
        assertTrue("Single repeated track must NOT unlock adaptive artist chip", eval.chips.isEmpty());
        assertFalse(eval.snapshot.decisions.isEmpty());
        assertFalse(eval.snapshot.decisions.get(0).accepted);
    }

    @Test
    public void adaptiveChips_unlockWithTwoDistinctPositiveTracksInSession() {
        long now = 1_700_000_000_000L;
        String acct = "chip_acct";
        List<MusicEvent> events = Arrays.asList(
                new MusicEvent(UUID.randomUUID().toString(), EventType.TRACK_COMPLETED, "vid_1", "Song 1",
                        "art_ox", "Oxlade", null, null, null, "HOME", "sess_1", acct, now - 20_000L,
                        "{\"listen_ms\":180000,\"duration_ms\":180000}"),
                new MusicEvent(UUID.randomUUID().toString(), EventType.TRACK_COMPLETED, "vid_2", "Song 2",
                        "art_ox", "Oxlade", null, null, null, "HOME", "sess_1", acct, now - 10_000L,
                        "{\"listen_ms\":180000,\"duration_ms\":180000}")
        );
        MusicEventTracker.ensureProfileExists(mDb, acct, now);
        for (MusicEvent e : events) {
            MusicEventTracker.insertEventIfNew(mDb, e);
        }
        SessionContext session = SessionContextProvider.getSessionContext(mDb, acct, now);

        AdaptiveDiscoveryChips.ChipEvaluationResult eval =
                AdaptiveDiscoveryChips.evaluateChips(null, session, Collections.emptyList());
        assertEquals(1, eval.chips.size());
        assertEquals("Similar to Oxlade", eval.snapshot.activeAdaptiveChips.get(0));
        assertTrue(eval.snapshot.decisions.get(0).accepted);
    }

    @Test
    public void ranker_emitsRealRecommendationTracesAndRespectsOnOff() {
        long now = 1_700_000_000_000L;
        GmieTestSeedHelper.ensureProfile(mDb, "acct", now);
        GmieTestSeedHelper.seedPositiveArtist(mDb, "acct", "art_ox", "Oxlade", "v1", "Ku Lo Sa", now);
        TasteLearningEngine.instance(mApp).learnIncrementalSync(500);
        Map<String, TastePreference> prefs = TasteProfileRepository.getAllPreferencesMap(mDb, "acct", now);
        List<CandidateItem> candidates = Arrays.asList(
                song("v1", "Ku Lo Sa", "Oxlade", "art_ox", "HOME"),
                song("v2", "Other Song", "Other", "art_other", "HOME")
        );
        RankingResult result = MusicRecommendationRanker.rank(candidates, prefs, Collections.emptyMap(), now);
        assertFalse(result.coldStartFallback);
        List<GmieRecommendationTrace> traces = GmieDiagnosticsRepository.instance().getRecentTraces();
        assertEquals(2, traces.size());
        GmieRecommendationTrace v1Trace = "v1".equals(traces.get(0).itemId) ? traces.get(0) : traces.get(1);
        assertEquals(1, v1Trace.finalRank);
        assertEquals("v1", v1Trace.itemId);
    }

    @Test
    public void learningEngine_awaitPendingLearnSafeOnDbThreadAndAsync() throws Exception {
        TasteLearningEngine engine = TasteLearningEngine.instance(mApp);
        MusicEventTracker tracker = MusicEventTracker.instance(mApp);
        TrackSnapshot snap = new TrackSnapshot("vid_async", "Async Song", "art_async", "Async Artist", null, null, 180_000L, null, null);
        tracker.recordRating(snap, true, "HOME");
        tracker.flushAndLearnAsync(500).get(3, TimeUnit.SECONDS);
        engine.awaitPendingLearn(1_000L);

        // Verify calling awaitPendingLearn from inside gmie-db does not deadlock.
        CountDownLatch latch = new CountDownLatch(1);
        final boolean[] completed = {false};
        tracker.getDbExecutor().execute(() -> {
            engine.awaitPendingLearn(500L);
            completed[0] = true;
            latch.countDown();
        });
        assertTrue(latch.await(3, TimeUnit.SECONDS));
        assertTrue(completed[0]);
    }

    private static CandidateItem song(String vid, String title, String artist, String artistId, String src) {
        return new CandidateItem(vid, null, null, null, MusicCandidateGenerator.KIND_SONG,
                title, artist, artist, artistId, null, null, "https://img/a.jpg", "3:10", 190_000L,
                "MUSIC_VIDEO_TYPE_ATV", src, null);
    }
}
