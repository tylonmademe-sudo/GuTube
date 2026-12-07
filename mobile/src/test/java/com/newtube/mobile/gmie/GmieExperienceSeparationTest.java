package com.newtube.mobile.gmie;

import android.app.Application;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import androidx.media3.common.Player;

import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.newtube.mobile.gmie.GmieModels.Source;
import com.newtube.mobile.gmie.GmieModels.TrackSnapshot;
import com.newtube.mobile.gmie.UserTasteModel.EntityType;
import com.newtube.mobile.gmie.UserTasteModel.TastePreference;
import com.newtube.mobile.ui.meetune.MeeTune;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.ConscryptMode;
import org.robolectric.shadows.ShadowSystemClock;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

/**
 * Regression tests verifying strict separation between GuTube video playback
 * and GuTube Music (GMIE) tracking/learning.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, application = Application.class)
@ConscryptMode(ConscryptMode.Mode.OFF)
public class GmieExperienceSeparationTest {
    private Application mApp;
    private SQLiteDatabase mDb;

    @Before
    public void setUp() throws Exception {
        mApp = RuntimeEnvironment.getApplication();
        drainGmieDb();
        mApp.deleteDatabase(GmieDatabaseHelper.DATABASE_NAME);
        mDb = GmieDatabaseHelper.instance(mApp).getWritableDatabase();
        MeeTune.init(mApp);
    }

    @After
    public void tearDown() throws Exception {
        drainGmieDb();
        if (mDb != null && mDb.isOpen()) {
            mDb.close();
        }
        mApp.deleteDatabase(GmieDatabaseHelper.DATABASE_NAME);
    }

    @Test
    public void nonMusicVideoPlaybackDoesNotRecordGmieEventsOrTaste() throws Exception {
        Video regularVideo = new Video();
        regularVideo.videoId = "vid_regular_1";
        regularVideo.title = "Tech Review Video";
        regularVideo.author = "Tech Channel";

        boolean isMusic = MeeTune.isMusic(regularVideo);
        assertFalse("Regular GuTube video must classify as non-music", isMusic);

        PlaybackSessionTracker tracker = new PlaybackSessionTracker(mApp, PlaybackSessionTracker.ORIGIN_PHONE);
        TrackSnapshot snapshot = MeeTune.trackSnapshot(regularVideo);

        tracker.onTrackBound(snapshot, isMusic, Source.HOME, 0L, 600_000L);
        tracker.onIsPlayingChanged(true, 0L, 600_000L);
        ShadowSystemClock.advanceBy(Duration.ofSeconds(35));
        tracker.onPlaybackStateChanged(Player.STATE_ENDED, true, 600_000L, 600_000L);
        tracker.onPlayerReleased(true);

        drainGmieDb();

        assertEquals(0, countMusicEventsForTrack("vid_regular_1"));
        assertEquals(0, countTasteEntitiesForId("vid_regular_1"));
        assertNull(TasteProfileRepository.getPreference(
                mDb, GmieModels.GUEST_ACCOUNT_KEY, EntityType.TRACK, "vid_regular_1"));
    }

    @Test
    public void musicPlaybackPositiveControlRecordsEventsAndTaste() throws Exception {
        Video musicVideo = new Video();
        musicVideo.videoId = "vid_music_ctrl_1";
        musicVideo.title = "Midnight Synthwave";
        musicVideo.author = "Synth Artist";

        MeeTune.keep(musicVideo);
        boolean isMusic = MeeTune.isMusic(musicVideo);
        assertTrue("MeeTune session track must classify as music", isMusic);

        String expectedAccount = MusicEventTracker.resolveAccountKey(mApp);
        PlaybackSessionTracker tracker = new PlaybackSessionTracker(mApp, PlaybackSessionTracker.ORIGIN_PHONE);
        TrackSnapshot snapshot = MeeTune.trackSnapshot(musicVideo);

        tracker.onTrackBound(snapshot, isMusic, Source.HOME, 0L, 180_000L);
        tracker.onIsPlayingChanged(true, 0L, 180_000L);
        ShadowSystemClock.advanceBy(Duration.ofSeconds(35));
        tracker.onPlaybackStateChanged(Player.STATE_ENDED, true, 180_000L, 180_000L);
        tracker.onPlayerReleased(true);

        drainGmieDb();

        assertTrue(countMusicEventsForTrack("vid_music_ctrl_1") >= 2);
        assertTrue(hasMusicEvent("vid_music_ctrl_1", GmieModels.EventType.TRACK_PLAY_STARTED, expectedAccount));
        assertTrue(hasMusicEvent("vid_music_ctrl_1", GmieModels.EventType.TRACK_COMPLETED, expectedAccount));

        TastePreference trackPref = TasteProfileRepository.getPreference(
                mDb, expectedAccount, EntityType.TRACK, "vid_music_ctrl_1");
        TastePreference artistPref = TasteProfileRepository.getPreference(
                mDb, expectedAccount, EntityType.ARTIST, "name:synth artist");
        assertNotNull(trackPref);
        assertNotNull(artistPref);
        assertTrue(trackPref.affinityScore > 0.0);
        assertTrue(artistPref.affinityScore > 0.0);
        assertTrue(countTasteEntitiesForId("vid_music_ctrl_1") >= 1);
    }

    private void drainGmieDb() throws Exception {
        MusicEventTracker tracker = MusicEventTracker.instance(mApp);
        tracker.flushAsync();
        // Barrier 1: wait for writeBatchInternal; Barrier 2: wait for TasteLearningEngine scheduled by writeBatchInternal.
        tracker.getDbExecutor().submit(() -> {}).get(5, TimeUnit.SECONDS);
        tracker.getDbExecutor().submit(() -> {}).get(5, TimeUnit.SECONDS);
    }

    private int countMusicEventsForTrack(String trackId) {
        try (Cursor c = mDb.rawQuery(
                "SELECT COUNT(*) FROM " + GmieDatabaseHelper.TABLE_MUSIC_EVENTS + " WHERE track_id = ?",
                new String[]{trackId})) {
            return c.moveToFirst() ? c.getInt(0) : 0;
        }
    }

    private boolean hasMusicEvent(String trackId, String eventType, String accountKey) {
        try (Cursor c = mDb.rawQuery(
                "SELECT COUNT(*) FROM " + GmieDatabaseHelper.TABLE_MUSIC_EVENTS
                        + " WHERE track_id = ? AND event_type = ? AND account_key = ?",
                new String[]{trackId, eventType, accountKey})) {
            return c.moveToFirst() && c.getInt(0) > 0;
        }
    }

    private int countTasteEntitiesForId(String entityId) {
        try (Cursor c = mDb.rawQuery(
                "SELECT COUNT(*) FROM " + GmieDatabaseHelper.TABLE_TASTE_ENTITIES + " WHERE entity_id = ?",
                new String[]{entityId})) {
            return c.moveToFirst() ? c.getInt(0) : 0;
        }
    }
}
