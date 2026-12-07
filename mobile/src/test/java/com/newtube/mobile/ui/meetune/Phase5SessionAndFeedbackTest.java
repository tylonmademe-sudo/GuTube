package com.newtube.mobile.ui.meetune;

import android.app.Application;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import com.newtube.mobile.gmie.GmieDatabaseHelper;
import com.newtube.mobile.gmie.GmieModels.EventType;
import com.newtube.mobile.gmie.GmieModels.MusicEvent;
import com.newtube.mobile.gmie.GmieModels.Source;
import com.newtube.mobile.gmie.GmieModels.TrackInteraction;
import com.newtube.mobile.gmie.GmieTestSeedHelper;
import com.newtube.mobile.gmie.MusicCandidateGenerator;
import com.newtube.mobile.gmie.MusicCandidateGenerator.CandidateItem;
import com.newtube.mobile.gmie.MusicRecommendationRanker;
import com.newtube.mobile.gmie.MusicRecommendationRanker.RankingResult;
import com.newtube.mobile.gmie.RecommendationHistoryRepository;
import com.newtube.mobile.gmie.SessionContextProvider;
import com.newtube.mobile.gmie.SessionContextProvider.SessionContext;
import com.newtube.mobile.gmie.TasteProfileRepository;
import com.newtube.mobile.gmie.UserTasteModel.TastePreference;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.ConscryptMode;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

/**
 * Robolectric tests for GMIE 2.0 Stage 4: Session Context, Radio Tail Personalization,
 * Recommendation Impressions, Click Attribution, and Impression Fatigue.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, application = Application.class)
@ConscryptMode(ConscryptMode.Mode.OFF)
public class Phase5SessionAndFeedbackTest {
    private Application mApp;
    private SQLiteDatabase mDb;

    @Before
    public void setUp() {
        mApp = RuntimeEnvironment.getApplication();
        GmieDatabaseHelper.resetInstanceForTests();
        mApp.deleteDatabase(GmieDatabaseHelper.DATABASE_NAME);
        mDb = GmieDatabaseHelper.instance(mApp).getWritableDatabase();
    }

    @After
    public void tearDown() {
        if (mDb != null && mDb.isOpen()) {
            mDb.close();
        }
        GmieDatabaseHelper.resetInstanceForTests();
        mApp.deleteDatabase(GmieDatabaseHelper.DATABASE_NAME);
    }

    @Test
    public void sessionContext_boostsMatchingArtistAndStyleInActiveSession() {
        long now = System.currentTimeMillis();
        String acct = "acct_session";
        GmieTestSeedHelper.ensureProfile(mDb, acct, now - 10_000L);
        GmieTestSeedHelper.seedPositiveArtist(mDb, acct, "UC_a", "Artist A", "seed_a", "Song A", now - 5_000L);
        GmieTestSeedHelper.seedPositiveArtist(mDb, acct, "UC_b", "Artist B", "seed_b", "Song B", now - 5_000L);
        TasteProfileRepository.processUnprocessedEvents(mDb, 100);

        // Active session play for Artist B (Slowed)
        GmieTestSeedHelper.seedPositiveArtist(mDb, acct, "UC_b", "Artist B", "sess_b", "Session Track (Slowed)", now - 1_000L);
        // Also insert an explicit TRACK_PLAY_STARTED event for UC_b
        mDb.execSQL("INSERT INTO music_events(event_id, event_type, track_id, title, artist_id, artist_name, source, session_id, account_key, event_timestamp) "
                        + "VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                new Object[]{"ev_sess_play", EventType.TRACK_PLAY_STARTED, "sess_b", "Session Track (Slowed)",
                        "UC_b", "Artist B", Source.HOME, "s1", acct, now - 500L});

        SessionContext session = SessionContextProvider.getSessionContext(mDb, acct, now);
        assertTrue(session.recentArtistIds.contains("UC_b"));
        assertTrue(session.recentStyleIds.contains("style:slowed"));

        Map<String, TastePreference> prefs = TasteProfileRepository.getAllPreferencesMap(mDb, acct, now);
        Map<String, TrackInteraction> interactions = TasteProfileRepository.getTrackInteractionsMap(mDb, acct);

        List<CandidateItem> candidates = Arrays.asList(
                cand("v_a", "Fresh A", "UC_a", "Artist A"),
                cand("v_b", "Fresh B (Slowed)", "UC_b", "Artist B"));
        RankingResult res = MusicRecommendationRanker.rank(candidates, prefs, interactions, now, session, null);
        assertFalse(res.coldStartFallback);
        assertEquals("v_b", res.ranked.get(0).item.videoId);
    }

    @Test
    public void radioQueuePersonalization_keepsSeedTrackAtIndex0AndReordersTail() {
        long now = System.currentTimeMillis();
        String acct = "acct_radio";
        GmieTestSeedHelper.ensureProfile(mDb, acct, now - 10_000L);
        GmieTestSeedHelper.seedPositiveArtist(mDb, acct, "UC_fav", "Fav Artist", "seed_fav", "Fav Track", now - 1_000L);
        TasteProfileRepository.processUnprocessedEvents(mDb, 100);

        Map<String, TastePreference> prefs = TasteProfileRepository.getAllPreferencesMap(mDb, acct, now);
        Map<String, TrackInteraction> interactions = TasteProfileRepository.getTrackInteractionsMap(mDb, acct);
        SessionContext session = new SessionContext(Collections.emptySet(), Collections.emptySet(), Collections.emptySet());

        List<MusicApi.Item> queue = new ArrayList<>();
        queue.add(song("v_playing", "Currently Playing", "UC_cold", "Cold"));
        queue.add(song("v_cold_next", "Cold Next", "UC_cold2", "Cold 2"));
        queue.add(song("v_fav_next", "Fav Next", "UC_fav", "Fav Artist"));

        boolean applied = MeeTunePersonalization.personalizeRadioTailWithTaste(
                0, queue, prefs, interactions, session, Collections.emptyMap(), now);
        assertTrue(applied);
        assertEquals("v_playing", queue.get(0).videoId); // seed track must never move
        assertEquals("v_fav_next", queue.get(1).videoId);
        assertEquals("v_cold_next", queue.get(2).videoId);
    }

    @Test
    public void recommendationHistory_logsImpressionClickAndFatigue() {
        long now = System.currentTimeMillis();
        String acct = "acct_rec_hist";
        GmieTestSeedHelper.ensureProfile(mDb, acct, now - 10_000L);
        GmieTestSeedHelper.seedPositiveArtist(mDb, acct, "UC_a", "Artist A", "seed_a", "Seed", now - 5_000L);
        TasteProfileRepository.processUnprocessedEvents(mDb, 100);

        // Log 3 unclicked impressions for v_fatigued
        for (int i = 0; i < 3; i++) {
            RecommendationHistoryRepository.recordImpressionSync(
                    mDb, "rec_fat_" + i, acct, "v_fatigued", "UC_a", "HOME", "Picked for you", i, 3.0, now - 1_000L + i);
        }
        // Idempotent duplicate rec_id must be ignored
        RecommendationHistoryRepository.recordImpressionSync(
                mDb, "rec_fat_0", acct, "v_fatigued", "UC_a", "HOME", "Picked for you", 0, 3.0, now);

        // Log 1 clicked impression
        RecommendationHistoryRepository.recordImpressionSync(
                mDb, "rec_clicked", acct, "v_fresh", "UC_a", "HOME", "Picked for you", 1, 3.0, now - 500L);
        RecommendationHistoryRepository.recordClickSync(mDb, "rec_clicked", now - 100L);

        try (Cursor c = mDb.rawQuery(
                "SELECT clicked, feedback_type FROM recommendation_history WHERE rec_id = ?",
                new String[]{"rec_clicked"})) {
            assertTrue(c.moveToFirst());
            assertEquals(1, c.getInt(0));
            assertEquals("CLICK", c.getString(1));
        }

        Map<String, Integer> imps = RecommendationHistoryRepository.getRecentImpressionCounts(mDb, acct, now);
        assertEquals(Integer.valueOf(3), imps.get("v_fatigued"));
        assertNull(imps.get("v_fresh")); // clicked impressions do not trigger fatigue

        Map<String, TastePreference> prefs = TasteProfileRepository.getAllPreferencesMap(mDb, acct, now);
        Map<String, TrackInteraction> interactions = TasteProfileRepository.getTrackInteractionsMap(mDb, acct);
        List<CandidateItem> candidates = Arrays.asList(
                cand("v_fatigued", "Fatigued", "UC_a", "Artist A"),
                cand("v_fresh", "Fresh", "UC_a", "Artist A"));
        RankingResult res = MusicRecommendationRanker.rank(candidates, prefs, interactions, now, null, imps);
        assertEquals("v_fresh", res.ranked.get(0).item.videoId);
    }

    private static CandidateItem cand(String videoId, String title, String artistId, String artist) {
        return new CandidateItem(
                videoId, null, null, null, MusicCandidateGenerator.KIND_SONG,
                title, artist, artist, artistId, null, null,
                "https://img/" + videoId + ".jpg", "3:00", 180_000L,
                "MUSIC_VIDEO_TYPE_ATV", "HOME", null);
    }

    private static MusicApi.Item song(String videoId, String title, String artistId, String artist) {
        MusicApi.Item item = new MusicApi.Item();
        item.kind = MusicApi.SONG;
        item.videoId = videoId;
        item.title = title;
        item.artistId = artistId;
        item.artist = artist;
        item.subtitle = artist;
        item.art = "https://img/" + videoId + ".jpg";
        item.musicVideoType = "MUSIC_VIDEO_TYPE_ATV";
        return item;
    }
}
