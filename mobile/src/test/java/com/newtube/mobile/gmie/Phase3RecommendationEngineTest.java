package com.newtube.mobile.gmie;

import android.app.Application;
import android.database.sqlite.SQLiteDatabase;

import com.newtube.mobile.gmie.GmieModels.EventType;
import com.newtube.mobile.gmie.GmieModels.MusicEvent;
import com.newtube.mobile.gmie.GmieModels.Source;
import com.newtube.mobile.gmie.GmieModels.TrackSnapshot;
import com.newtube.mobile.gmie.MusicCandidateGenerator.CandidateItem;
import com.newtube.mobile.gmie.MusicCandidateGenerator.CatalogGateway;
import com.newtube.mobile.gmie.MusicRecommendationRanker.RankedCandidate;
import com.newtube.mobile.gmie.MusicEventTracker.TrackDelta;
import com.newtube.mobile.gmie.PersonalizedFeedRepository.PersonalizedFeedResult;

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
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.*;

/**
 * Deterministic unit tests for GMIE Phase 3: Candidate Generation, Ranking,
 * Diversity, Cooldowns, Account Isolation, and Cold-Start Fallback.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, application = Application.class)
@ConscryptMode(ConscryptMode.Mode.OFF)
public class Phase3RecommendationEngineTest {
    private Application mApp;
    private SQLiteDatabase mDb;

    @Before
    public void setUp() {
        mApp = RuntimeEnvironment.getApplication();
        mApp.deleteDatabase(GmieDatabaseHelper.DATABASE_NAME);
        mDb = GmieDatabaseHelper.instance(mApp).getWritableDatabase();
    }

    @After
    public void tearDown() {
        if (mDb != null && mDb.isOpen()) {
            mDb.close();
        }
        mApp.deleteDatabase(GmieDatabaseHelper.DATABASE_NAME);
    }

    @Test
    public void multiArtistAndStyleInterestsAndMetadataPreserved() {
        long ts = 1_700_000_000_000L;
        String acct = "acct_phase3";
        MusicEventTracker.ensureProfileExists(mDb, acct, ts);

        seedPositiveArtist(acct, "UC_a1", "Artist One", "t_seed_1", "Dream (Slowed & Reverb)", ts);
        seedPositiveArtist(acct, "UC_a2", "Artist Two", "t_seed_2", "Night Drive (Lofi)", ts + 100);
        seedPositiveArtist(acct, "UC_a3", "Artist Three", "t_seed_3", "Pulse (Synthwave)", ts + 200);
        TasteProfileRepository.processUnprocessedEvents(mDb, 100);

        FakeGateway gateway = new FakeGateway();
        gateway.home.add(song("v_home", "Generic Song", "UC_other", "Other Artist", null, null));
        gateway.browse.put("UC_a1", Arrays.asList(
                song("v_a1_1", "A1 Slowed Song (Slowed)", "UC_a1", "Artist One", "MPREb_a1", "Album One"),
                song("v_a1_2", "A1 Second Song", "UC_a1", "Artist One", "MPREb_a1", "Album One")));
        gateway.browse.put("UC_a2", Collections.singletonList(
                song("v_a2_1", "A2 Lofi Beat (Lofi)", "UC_a2", "Artist Two", "MPREb_a2", "Album Two")));
        gateway.browse.put("UC_a3", Collections.singletonList(
                song("v_a3_1", "A3 Synth Track (Synthwave)", "UC_a3", "Artist Three", null, null)));

        PersonalizedFeedRepository repo = new PersonalizedFeedRepository(mApp, gateway);
        PersonalizedFeedResult res = repo.getPersonalizedFeedSync(mDb, acct, true, ts + 10_000L);

        assertFalse(res.coldStartFallback);
        assertTrue(res.seedCount >= 3);
        Set<String> topArtists = new HashSet<>();
        for (RankedCandidate rc : res.recommendations) {
            if (rc.item.artistId != null) topArtists.add(rc.item.artistId);
        }
        assertTrue(topArtists.contains("UC_a1"));
        assertTrue(topArtists.contains("UC_a2"));
        assertTrue(topArtists.contains("UC_a3"));

        // Verify metadata preserved on generated candidate
        RankedCandidate a1 = findById(res.recommendations, "v_a1_1");
        assertNotNull(a1);
        assertEquals("A1 Slowed Song (Slowed)", a1.item.title);
        assertEquals("Artist One", a1.item.artist);
        assertEquals("MPREb_a1", a1.item.albumId);
        assertEquals("https://art.example/v_a1_1.jpg", a1.item.artUrl);
        assertEquals(185_000L, a1.item.durationMs);
    }

    @Test
    public void negativeDislikedArtistDemotedAndCooldownApplied() {
        long ts = 1_700_000_000_000L;
        String acct = "acct_neg";
        MusicEventTracker.ensureProfileExists(mDb, acct, ts);

        seedPositiveArtist(acct, "UC_fav", "Fav Artist", "t_fav", "Fav Track", ts);
        // Dislike an artist repeatedly
        for (int i = 0; i < 3; i++) {
            MusicEventTracker.insertEventIfNew(mDb, new MusicEvent(
                    "ev_dis_" + i, EventType.TRACK_DISLIKED, "v_bad_" + i, "Bad " + i,
                    "UC_bad", "Bad Artist", null, null, null, Source.PLAYER, "s" + i, acct, ts + i, null));
        }
        // Recent interaction cooldown on v_fav_recent (played 10 minutes ago)
        MusicEventTracker.upsertTrackInteraction(
                mDb, acct,
                new TrackSnapshot("v_fav_recent", "Recent Fav", "UC_fav", "Fav Artist", null, null, 180_000L, null, null),
                new TrackDelta(1, 1, 1, 0, 0, 0, 0, 0, 180_000L),
                ts + 50_000L);
        TasteProfileRepository.processUnprocessedEvents(mDb, 100);

        FakeGateway gateway = new FakeGateway();
        gateway.home.add(song("v_bad_cand", "Bad Song", "UC_bad", "Bad Artist", null, null));
        gateway.browse.put("UC_fav", Arrays.asList(
                song("v_fav_recent", "Recent Fav", "UC_fav", "Fav Artist", null, null),
                song("v_fav_fresh", "Fresh Fav", "UC_fav", "Fav Artist", null, null)));

        PersonalizedFeedRepository repo = new PersonalizedFeedRepository(mApp, gateway);
        PersonalizedFeedResult res = repo.getPersonalizedFeedSync(mDb, acct, true, ts + 60_000L);

        RankedCandidate fresh = findById(res.recommendations, "v_fav_fresh");
        RankedCandidate recent = findById(res.recommendations, "v_fav_recent");
        RankedCandidate bad = findById(res.recommendations, "v_bad_cand");
        assertNotNull(fresh);
        assertNotNull(recent);
        assertNotNull(bad);
        assertTrue(fresh.score > recent.score);
        assertTrue(recent.score > bad.score);
        assertTrue(bad.score < 0.0);
    }

    @Test
    public void artistDiversityCapsDominanceAndDeduplicatesCandidates() {
        long ts = 1_700_000_000_000L;
        String acct = "acct_div";
        MusicEventTracker.ensureProfileExists(mDb, acct, ts);
        seedPositiveArtist(acct, "UC_dom", "Dominant", "t_dom", "Dom Track", ts);
        seedPositiveArtist(acct, "UC_alt", "Alternate", "t_alt", "Alt Track", ts + 10);
        TasteProfileRepository.processUnprocessedEvents(mDb, 100);

        FakeGateway gateway = new FakeGateway();
        List<CandidateItem> domSongs = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            domSongs.add(song("v_dom_" + i, "Dom " + i, "UC_dom", "Dominant", null, null));
        }
        // Duplicate v_dom_0 in both home and browse
        gateway.home.add(song("v_dom_0", "Dom 0", "UC_dom", "Dominant", null, null));
        gateway.home.add(song("v_alt_0", "Alt 0", "UC_alt", "Alternate", null, null));
        gateway.browse.put("UC_dom", domSongs);

        PersonalizedFeedRepository repo = new PersonalizedFeedRepository(mApp, gateway);
        PersonalizedFeedResult res = repo.getPersonalizedFeedSync(mDb, acct, true, ts + 1_000L);

        // Deduplicated count: 6 dom + 1 alt = 7
        assertEquals(7, res.recommendations.size());
        // Alternate artist appears within top 4 (not buried after all 6 Dominant songs)
        int altIndex = -1;
        for (int i = 0; i < res.recommendations.size(); i++) {
            if ("v_alt_0".equals(res.recommendations.get(i).item.videoId)) {
                altIndex = i;
                break;
            }
        }
        assertTrue("Alternate artist should surface within top 4, was at " + altIndex, altIndex >= 0 && altIndex < 4);
    }

    @Test
    public void coldStartEmptyProfileAndEmptyApiFallbacksAndAccountIsolation() {
        long ts = 1_700_000_000_000L;
        MusicEventTracker.ensureProfileExists(mDb, "acct_a", ts);
        MusicEventTracker.ensureProfileExists(mDb, "acct_b", ts);
        seedPositiveArtist("acct_a", "UC_only_a", "Only A", "t_a", "Song A", ts);
        TasteProfileRepository.processUnprocessedEvents(mDb, 100);

        FakeGateway gateway = new FakeGateway();
        gateway.home.add(song("v_home_1", "Home Fallback 1", "UC_h1", "Home Artist", null, null));

        PersonalizedFeedRepository repo = new PersonalizedFeedRepository(mApp, gateway);

        // Account B has empty taste -> cold-start fallback returns Home items
        PersonalizedFeedResult resB = repo.getPersonalizedFeedSync(mDb, "acct_b", true, ts + 1_000L);
        assertTrue(resB.coldStartFallback);
        assertEquals(1, resB.unpersonalizedFallback.size());
        assertEquals("v_home_1", resB.unpersonalizedFallback.get(0).videoId);
        assertEquals(0, resB.seedCount);

        // Empty API response -> graceful empty fallback without crash
        PersonalizedFeedRepository emptyRepo = new PersonalizedFeedRepository(mApp, new FakeGateway());
        PersonalizedFeedResult emptyRes = emptyRepo.getPersonalizedFeedSync(mDb, "acct_a", true, ts + 1_000L);
        assertTrue(emptyRes.coldStartFallback);
        assertTrue(emptyRes.recommendations.isEmpty());
    }

    @Test
    public void deterministicRankingAcrossIdenticalRuns() {
        long ts = 1_700_000_000_000L;
        String acct = "acct_det";
        MusicEventTracker.ensureProfileExists(mDb, acct, ts);
        seedPositiveArtist(acct, "UC_1", "Artist 1", "t1", "Song 1", ts);
        seedPositiveArtist(acct, "UC_2", "Artist 2", "t2", "Song 2", ts + 50);
        TasteProfileRepository.processUnprocessedEvents(mDb, 100);

        FakeGateway gateway = new FakeGateway();
        gateway.home.add(song("v1", "One", "UC_1", "Artist 1", null, null));
        gateway.home.add(song("v2", "Two", "UC_2", "Artist 2", null, null));
        gateway.home.add(song("v3", "Three", "UC_3", "Artist 3", null, null));

        PersonalizedFeedRepository repo = new PersonalizedFeedRepository(mApp, gateway);
        PersonalizedFeedResult run1 = repo.getPersonalizedFeedSync(mDb, acct, true, ts + 5_000L);
        PersonalizedFeedResult run2 = repo.getPersonalizedFeedSync(mDb, acct, true, ts + 5_000L);

        assertEquals(run1.recommendations.size(), run2.recommendations.size());
        for (int i = 0; i < run1.recommendations.size(); i++) {
            assertEquals(run1.recommendations.get(i).item.videoId, run2.recommendations.get(i).item.videoId);
            assertEquals(run1.recommendations.get(i).score, run2.recommendations.get(i).score, 1e-9);
        }
    }

    private void seedPositiveArtist(String acct, String artistId, String artistName, String trackId, String title, long ts) {
        for (int i = 0; i < 3; i++) {
            MusicEventTracker.insertEventIfNew(mDb, new MusicEvent(
                    "ev_" + trackId + "_" + i, EventType.TRACK_LIKED, trackId, title,
                    artistId, artistName, null, null, null, Source.PLAYER, "s_" + trackId, acct, ts + i, null));
        }
    }

    private static CandidateItem song(
            String videoId, String title, String artistId, String artist, String albumId, String album) {
        return new CandidateItem(
                videoId, null, null, null, MusicCandidateGenerator.KIND_SONG,
                title, artist, artist, artistId, album, albumId,
                "https://art.example/" + videoId + ".jpg", "3:05", 185_000L,
                "MUSIC_VIDEO_TYPE_ATV", "HOME", null);
    }

    private static RankedCandidate findById(List<RankedCandidate> list, String videoId) {
        for (RankedCandidate rc : list) {
            if (videoId.equals(rc.item.videoId)) return rc;
        }
        return null;
    }

    private static final class FakeGateway implements CatalogGateway {
        final List<CandidateItem> home = new ArrayList<>();
        final Map<String, List<CandidateItem>> browse = new HashMap<>();
        final Map<String, List<CandidateItem>> radio = new HashMap<>();
        final Map<String, List<CandidateItem>> search = new HashMap<>();
        final List<CandidateItem> local = new ArrayList<>();

        @Override
        public List<CandidateItem> fetchHomeCandidates() {
            return home;
        }

        @Override
        public List<CandidateItem> fetchBrowseCandidates(String browseId) {
            return browse.getOrDefault(browseId, Collections.emptyList());
        }

        @Override
        public List<CandidateItem> fetchRadioCandidates(String videoId) {
            return radio.getOrDefault(videoId, Collections.emptyList());
        }

        @Override
        public List<CandidateItem> fetchSearchCandidates(String query) {
            return search.getOrDefault(query, Collections.emptyList());
        }

        @Override
        public List<CandidateItem> fetchLocalHistoryAndLibrary() {
            return local;
        }
    }
}
