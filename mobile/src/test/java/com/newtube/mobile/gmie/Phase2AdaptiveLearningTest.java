package com.newtube.mobile.gmie;

import android.app.Application;
import android.content.ContentValues;
import android.database.sqlite.SQLiteDatabase;

import com.newtube.mobile.gmie.GmieModels.EventType;
import com.newtube.mobile.gmie.GmieModels.MusicEvent;
import com.newtube.mobile.gmie.GmieModels.Source;
import com.newtube.mobile.gmie.UserTasteModel.EntityType;
import com.newtube.mobile.gmie.UserTasteModel.ProfileSummary;
import com.newtube.mobile.gmie.UserTasteModel.TastePreference;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.ConscryptMode;

import java.util.List;

import static org.junit.Assert.*;

/**
 * Unit and SQLite integration tests for GMIE Phase 2 Adaptive Learning Engine.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, application = Application.class)
@ConscryptMode(ConscryptMode.Mode.OFF)
public class Phase2AdaptiveLearningTest {
    private SQLiteDatabase mDb;
    private GmieDatabaseHelper mHelper;

    @Before
    public void setUp() {
        GmieDatabaseHelper.resetInstanceForTests();
        RuntimeEnvironment.getApplication().deleteDatabase(GmieDatabaseHelper.DATABASE_NAME);
        mHelper = GmieDatabaseHelper.instance(RuntimeEnvironment.getApplication());
        mDb = mHelper.getWritableDatabase();
    }

    @After
    public void tearDown() {
        if (mDb != null && mDb.isOpen()) {
            mDb.close();
        }
        GmieDatabaseHelper.resetInstanceForTests();
        RuntimeEnvironment.getApplication().deleteDatabase(GmieDatabaseHelper.DATABASE_NAME);
    }

    @Test
    public void retainsMultipleArtistsAndStylesSimultaneously() {
        long baseTs = 1_700_000_000_000L;
        String acct = "acct_multi";
        MusicEventTracker.ensureProfileExists(mDb, acct, baseTs);

        for (int i = 0; i < 20; i++) {
            String style = (i % 2 == 0) ? "Slowed & Reverb" : "Lofi Instrumental";
            MusicEventTracker.insertEventIfNew(mDb, new MusicEvent(
                    "ev_art_" + i,
                    EventType.TRACK_COMPLETED,
                    "trk_" + i,
                    "Song " + i + " (" + style + ")",
                    "UC_art_" + i,
                    "Artist " + i,
                    "MPRE_alb_" + i,
                    "Album " + i,
                    null,
                    Source.HOME,
                    "sess_" + i,
                    acct,
                    baseTs + i * 1_000L,
                    "{\"duration_ms\":180000,\"listen_ms\":175000}"));
        }

        int learned = TasteProfileRepository.processUnprocessedEvents(mDb, 100);
        assertEquals(20, learned);

        ProfileSummary summary = TasteProfileRepository.getProfileSummary(mDb, acct, 30, baseTs + 30_000L);
        assertEquals(20, summary.artistCount);
        assertEquals(20, summary.trackCount);
        assertTrue(summary.styleCount >= 3); // style:slowed, style:reverb, style:lofi, style:instrumental
    }

    @Test
    public void positiveNegativeAndEarlySkipWeightsBehaveAsExpected() {
        long ts = 1_700_000_000_000L;
        String acct = "acct_signals";
        MusicEventTracker.ensureProfileExists(mDb, acct, ts);

        // Strong positive: like + save + completion
        MusicEventTracker.insertEventIfNew(mDb, new MusicEvent(
                "ev_pos_1", EventType.TRACK_COMPLETED, "trk_good", "Good Song",
                "UC_good", "Good Artist", null, null, null, Source.HOME, "s1", acct, ts + 100, null));
        MusicEventTracker.insertEventIfNew(mDb, new MusicEvent(
                "ev_pos_2", EventType.TRACK_LIKED, "trk_good", "Good Song",
                "UC_good", "Good Artist", null, null, null, Source.PLAYER, "s1", acct, ts + 200, null));
        MusicEventTracker.insertEventIfNew(mDb, new MusicEvent(
                "ev_pos_3", EventType.TRACK_SAVED, "trk_good", "Good Song",
                "UC_good", "Good Artist", null, null, null, Source.LIBRARY, "s1", acct, ts + 300, null));

        // Single early skip on an otherwise liked artist must not destroy artist affinity
        MusicEventTracker.insertEventIfNew(mDb, new MusicEvent(
                "ev_skip_one", EventType.TRACK_SKIPPED, "trk_good_2", "Other Song",
                "UC_good", "Good Artist", null, null, null, Source.AUTOPLAY, "s2", acct, ts + 400,
                "{\"early_skip\":true,\"ratio\":0.05}"));

        // Explicit dislike on another track/artist
        MusicEventTracker.insertEventIfNew(mDb, new MusicEvent(
                "ev_dis_1", EventType.TRACK_DISLIKED, "trk_bad", "Bad Song",
                "UC_bad", "Bad Artist", null, null, null, Source.PLAYER, "s3", acct, ts + 500, null));

        TasteProfileRepository.processUnprocessedEvents(mDb, 100);

        TastePreference goodArtist = TasteProfileRepository.getPreference(mDb, acct, EntityType.ARTIST, "UC_good");
        TastePreference badArtist = TasteProfileRepository.getPreference(mDb, acct, EntityType.ARTIST, "UC_bad");
        assertNotNull(goodArtist);
        assertNotNull(badArtist);
        assertTrue(goodArtist.affinityScore > 0.0);
        assertTrue(badArtist.affinityScore < 0.0);
    }

    @Test
    public void idempotentIncrementalLearningPreventsDuplicates() {
        long ts = 1_700_000_000_000L;
        String acct = "acct_idem";
        MusicEventTracker.ensureProfileExists(mDb, acct, ts);

        MusicEventTracker.insertEventIfNew(mDb, new MusicEvent(
                "ev_once", EventType.TRACK_LIKED, "trk_1", "Song 1",
                "UC_1", "Artist 1", null, null, null, Source.PLAYER, "s1", acct, ts, null));

        int first = TasteProfileRepository.processUnprocessedEvents(mDb, 100);
        TastePreference afterFirst = TasteProfileRepository.getPreference(mDb, acct, EntityType.TRACK, "trk_1");

        int second = TasteProfileRepository.processUnprocessedEvents(mDb, 100);
        TastePreference afterSecond = TasteProfileRepository.getPreference(mDb, acct, EntityType.TRACK, "trk_1");

        assertEquals(1, first);
        assertEquals(0, second);
        assertNotNull(afterFirst);
        assertNotNull(afterSecond);
        assertEquals(1, afterSecond.evidenceCount);
        assertEquals(afterFirst.affinityScore, afterSecond.affinityScore, 1e-9);
    }

    @Test
    public void timeDecayGraduallyReducesOldInterestsWithoutDeletingThem() {
        long ts = 1_700_000_000_000L;
        TastePreference pref = TasteScoringEngine.applySignal(
                null, "acct_decay", EntityType.ARTIST, "UC_old", "Old Artist",
                0.8, new UserTasteModel.SignalDelta(3.0, 0, 0, 1, 0, 0, 0, 0, 0, "like"),
                ts);
        TastePreference decayed14Days = TasteScoringEngine.withTimeDecay(pref, ts + 14L * 24L * 60L * 60L * 1000L);
        assertTrue(decayed14Days.shortTermScore < pref.shortTermScore);
        assertTrue(decayed14Days.shortTermScore > 0.0);
        assertTrue(decayed14Days.longTermScore < pref.longTermScore);
        assertTrue(decayed14Days.longTermScore > decayed14Days.shortTermScore);
    }

    @Test
    public void isolatesAccountsAndHandlesIncompleteMetadata() {
        long ts = 1_700_000_000_000L;
        MusicEventTracker.ensureProfileExists(mDb, "guest", ts);
        MusicEventTracker.ensureProfileExists(mDb, "acct_auth", ts);

        // Incomplete metadata (no artistId, no albumId)
        MusicEventTracker.insertEventIfNew(mDb, new MusicEvent(
                "ev_g1", EventType.TRACK_PLAY_STARTED, "trk_g", "Guest Song",
                null, null, null, null, null, Source.HOME, "sg", "guest", ts, null));
        MusicEventTracker.insertEventIfNew(mDb, new MusicEvent(
                "ev_a1", EventType.TRACK_LIKED, "trk_a", "Auth Song",
                "UC_auth", "Auth Artist", null, null, null, Source.PLAYER, "sa", "acct_auth", ts + 100, null));

        TasteProfileRepository.processUnprocessedEvents(mDb, 100);

        List<TastePreference> guestArtists = TasteProfileRepository.getTopPreferences(mDb, "guest", EntityType.ARTIST, 10, ts + 1000);
        List<TastePreference> authArtists = TasteProfileRepository.getTopPreferences(mDb, "acct_auth", EntityType.ARTIST, 10, ts + 1000);
        assertEquals(0, guestArtists.size());
        assertEquals(1, authArtists.size());
        assertEquals("UC_auth", authArtists.get(0).entityId);
    }

    @Test
    public void migratesV1PopulatedDatabaseToV2WithoutDataLoss() {
        // Simulate v1 upgrade path directly via onUpgrade(db, 1, 2)
        mDb.execSQL("DROP TABLE IF EXISTS " + GmieDatabaseHelper.TABLE_TASTE_PROCESSED_EVENTS);
        mDb.execSQL("DROP TABLE IF EXISTS " + GmieDatabaseHelper.TABLE_TASTE_ENTITIES);

        ContentValues prof = new ContentValues();
        prof.put("account_key", "acct_v1");
        prof.put("created_at", 1000L);
        prof.put("last_active_at", 1000L);
        mDb.insert(GmieDatabaseHelper.TABLE_PROFILES, null, prof);

        MusicEventTracker.insertEventIfNew(mDb, new MusicEvent(
                "ev_v1_1", EventType.TRACK_LIKED, "trk_v1", "Legacy Track",
                "UC_v1", "Legacy Artist", null, null, null, Source.PLAYER, "s_v1", "acct_v1", 2000L, null));

        mHelper.onUpgrade(mDb, 1, 2);

        // Verify PRAGMA integrity_check
        try (android.database.Cursor c = mDb.rawQuery("PRAGMA integrity_check", null)) {
            assertTrue(c.moveToFirst());
            assertEquals("ok", c.getString(0));
        }

        // Verify new tables and indexes exist after migration
        assertTrue(sqliteObjectExists("table", GmieDatabaseHelper.TABLE_TASTE_ENTITIES));
        assertTrue(sqliteObjectExists("table", GmieDatabaseHelper.TABLE_TASTE_PROCESSED_EVENTS));
        assertTrue(sqliteObjectExists("index", "idx_taste_entities_lookup"));
        assertTrue(sqliteObjectExists("index", "idx_taste_entities_recent"));
        assertTrue(sqliteObjectExists("index", "idx_taste_processed_account"));

        // Verify existing Phase 1 interactions & events survive migration
        MusicEventTracker.upsertTrackInteraction(
                mDb, "acct_v1",
                new GmieModels.TrackSnapshot("trk_v1", "Legacy Track", "UC_v1", "Legacy Artist", null, null, 180_000L, null, null),
                new MusicEventTracker.TrackDelta(1, 1, 0, 1, 0, 0, 0, 0, 60_000L),
                2000L);

        int learned = TasteProfileRepository.processUnprocessedEvents(mDb, 100);
        assertEquals(1, learned);
        TastePreference pref = TasteProfileRepository.getPreference(mDb, "acct_v1", EntityType.ARTIST, "UC_v1");
        assertNotNull(pref);
        assertTrue(pref.affinityScore > 0.0);

        // Verify account isolation after migration
        assertNull(TasteProfileRepository.getPreference(mDb, "guest", EntityType.ARTIST, "UC_v1"));
        try (android.database.Cursor c = mDb.rawQuery(
                "SELECT COUNT(*) FROM " + GmieDatabaseHelper.TABLE_MUSIC_EVENTS + " WHERE account_key = 'acct_v1'", null)) {
            assertTrue(c.moveToFirst());
            assertEquals(1, c.getInt(0));
        }
    }

    @Test
    public void repeatedListeningIncreasesPreferenceAndConfidence() {
        long ts = 1_700_000_000_000L;
        String acct = "acct_repeat";
        MusicEventTracker.ensureProfileExists(mDb, acct, ts);

        MusicEventTracker.insertEventIfNew(mDb, new MusicEvent(
                "ev_r1", EventType.TRACK_PLAY_STARTED, "trk_rep", "Repeat Song",
                "UC_rep", "Repeat Artist", null, null, null, Source.HOME, "sr1", acct, ts, null));
        TasteProfileRepository.processUnprocessedEvents(mDb, 100);
        TastePreference afterOne = TasteProfileRepository.getPreference(mDb, acct, EntityType.TRACK, "trk_rep");

        MusicEventTracker.insertEventIfNew(mDb, new MusicEvent(
                "ev_r2", EventType.LISTENING_PROGRESS, "trk_rep", "Repeat Song",
                "UC_rep", "Repeat Artist", null, null, null, Source.HOME, "sr1", acct, ts + 30_000L,
                "{\"listen_delta_ms\":30000,\"duration_ms\":180000}"));
        MusicEventTracker.insertEventIfNew(mDb, new MusicEvent(
                "ev_r3", EventType.TRACK_REPLAYED, "trk_rep", "Repeat Song",
                "UC_rep", "Repeat Artist", null, null, null, Source.HOME, "sr1", acct, ts + 60_000L, null));
        TasteProfileRepository.processUnprocessedEvents(mDb, 100);
        TastePreference afterRepeat = TasteProfileRepository.getPreference(mDb, acct, EntityType.TRACK, "trk_rep");

        assertNotNull(afterOne);
        assertNotNull(afterRepeat);
        assertTrue(afterRepeat.evidenceCount > afterOne.evidenceCount);
        assertTrue(afterRepeat.confidence > afterOne.confidence);
        assertTrue(afterRepeat.affinityScore > afterOne.affinityScore);
    }

    @Test
    public void decayedTopPreferencesReordersStaleInterestsBelowRecent() {
        long oldTs = 1_700_000_000_000L;
        long recentTs = oldTs + (60L * 24L * 60L * 60L * 1000L); // +60 days
        String acct = "acct_decay_order";
        MusicEventTracker.ensureProfileExists(mDb, acct, oldTs);

        // Old artist: 3 likes 60 days ago (higher raw stored score, but heavily decayed at recentTs)
        for (int i = 0; i < 3; i++) {
            MusicEventTracker.insertEventIfNew(mDb, new MusicEvent(
                    "ev_old_" + i, EventType.TRACK_LIKED, "trk_old_" + i, "Old Song " + i,
                    "UC_old", "Old Artist", null, null, null, Source.HOME, "s_old", acct, oldTs + i, null));
        }
        // Recent artist: 2 likes at recentTs (lower raw score than 3 likes, but un-decayed)
        for (int i = 0; i < 2; i++) {
            MusicEventTracker.insertEventIfNew(mDb, new MusicEvent(
                    "ev_new_" + i, EventType.TRACK_LIKED, "trk_new_" + i, "New Song " + i,
                    "UC_new", "New Artist", null, null, null, Source.HOME, "s_new", acct, recentTs + i, null));
        }
        TasteProfileRepository.processUnprocessedEvents(mDb, 100);

        List<TastePreference> top1 = TasteProfileRepository.getTopPreferences(
                mDb, acct, EntityType.ARTIST, 1, recentTs + 1_000L);
        assertEquals(1, top1.size());
        assertEquals("UC_new", top1.get(0).entityId);
    }

    @Test
    public void extractStyleRefsMatchesExpectedTokens() {
        List<UserTasteModel.EntityRef> refs = TasteFeatureExtractor.extractStyleRefs(
                "Midnight (Slowed & Reverb)", "Lofi Tape", "MUSIC_VIDEO_TYPE_ATV");
        boolean hasSlowed = false;
        boolean hasReverb = false;
        boolean hasLofi = false;
        boolean hasAtv = false;
        for (UserTasteModel.EntityRef ref : refs) {
            if ("style:slowed".equals(ref.entityId)) hasSlowed = true;
            if ("style:reverb".equals(ref.entityId)) hasReverb = true;
            if ("style:lofi".equals(ref.entityId)) hasLofi = true;
            if ("format:official_audio".equals(ref.entityId)) hasAtv = true;
        }
        assertTrue(hasSlowed && hasReverb && hasLofi && hasAtv);
    }

    private boolean sqliteObjectExists(String type, String name) {
        try (android.database.Cursor c = mDb.rawQuery(
                "SELECT COUNT(*) FROM sqlite_master WHERE type = ? AND name = ?",
                new String[]{type, name})) {
            return c.moveToFirst() && c.getInt(0) > 0;
        }
    }
}
