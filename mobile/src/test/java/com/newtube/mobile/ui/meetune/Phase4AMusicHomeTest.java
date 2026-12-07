package com.newtube.mobile.ui.meetune;

import android.app.Application;
import android.database.sqlite.SQLiteDatabase;

import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.newtube.mobile.gmie.GmieDatabaseHelper;
import com.newtube.mobile.gmie.GmieTestSeedHelper;
import com.newtube.mobile.gmie.MusicCandidateGenerator;
import com.newtube.mobile.gmie.MusicCandidateGenerator.CandidateItem;
import com.newtube.mobile.gmie.MusicCandidateGenerator.CatalogGateway;
import com.newtube.mobile.gmie.PersonalizedFeedRepository;
import com.newtube.mobile.gmie.PersonalizedFeedRepository.PersonalizedFeedResult;
import com.newtube.mobile.gmie.TasteLearningEngine;
import com.newtube.mobile.gmie.TasteProfileRepository;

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
 * Robolectric unit tests for GMIE Phase 4A: GuTube Music Home Feed integration.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, application = Application.class)
@ConscryptMode(ConscryptMode.Mode.OFF)
public class Phase4AMusicHomeTest {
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
    public void personalizeShelves_reordersQuickPicksAndAlbumsWithRealMetadata() {
        long ts = 1_700_000_000_000L;
        String acct = "acct_phase4a";
        GmieTestSeedHelper.ensureProfile(mDb, acct, ts);
        GmieTestSeedHelper.seedPositiveArtist(mDb, acct, "UC_a1", "Artist One", "seed_1", "Dream (Slowed)", ts);
        GmieTestSeedHelper.seedPositiveArtist(mDb, acct, "UC_a2", "Artist Two", "seed_2", "Night Drive (Lofi)", ts + 100);
        TasteProfileRepository.processUnprocessedEvents(mDb, 100);

        FakeGateway gateway = new FakeGateway();
        gateway.browse.put("UC_a1", Arrays.asList(
                candSong("v_a1_1", "A1 Slowed Hit (Slowed)", "UC_a1", "Artist One", "MPREb_a1", "Album A1"),
                candSong("v_a1_2", "A1 Deep Cut", "UC_a1", "Artist One", "MPREb_a1", "Album A1")));
        gateway.browse.put("UC_a2", Collections.singletonList(
                candSong("v_a2_1", "A2 Lofi Breeze (Lofi)", "UC_a2", "Artist Two", "MPREb_a2", "Album A2")));

        List<MusicApi.Shelf> shelves = new ArrayList<>();
        MusicApi.Shelf quickPicks = new MusicApi.Shelf();
        quickPicks.title = "Quick picks";
        quickPicks.items.add(apiSong("v_other_1", "Generic Pop", "UC_other", "Other Artist", "https://img/other.jpg"));
        quickPicks.items.add(apiSong("v_a1_1", "A1 Slowed Hit (Slowed)", "UC_a1", "Artist One", "https://img/a1.jpg"));
        quickPicks.items.add(apiSong("v_a1_1", "A1 Slowed Hit (Slowed)", "UC_a1", "Artist One", "https://img/a1.jpg")); // duplicate
        shelves.add(quickPicks);

        MusicApi.Shelf albums = new MusicApi.Shelf();
        albums.title = "Recommended albums";
        albums.items.add(apiAlbum("MPREb_other", "Other Album", "UC_other", "Other Artist", "https://img/alb_other.jpg"));
        albums.items.add(apiAlbum("MPREb_a1", "Album A1", "UC_a1", "Artist One", "https://img/alb_a1.jpg"));
        shelves.add(albums);

        MusicApi.Shelf moods = new MusicApi.Shelf();
        moods.title = "Moods";
        MusicApi.Item moodTile = new MusicApi.Item();
        moodTile.kind = MusicApi.MOOD;
        moodTile.title = "Chill";
        moodTile.browseId = "FEmood_chill";
        moods.items.add(moodTile);
        shelves.add(moods);

        List<CandidateItem> preloadedHome = Arrays.asList(
                candSong("v_other_1", "Generic Pop", "UC_other", "Other Artist", null, null),
                candSong("v_a1_1", "A1 Slowed Hit (Slowed)", "UC_a1", "Artist One", "MPREb_a1", "Album A1"));

        PersonalizedFeedRepository repo = new PersonalizedFeedRepository(mApp, gateway);
        PersonalizedFeedResult feed = repo.getPersonalizedFeedWithHome(mDb, acct, preloadedHome, true, ts + 5_000L);
        assertFalse(feed.coldStartFallback);

        boolean applied = MeeTunePersonalization.personalizeShelvesWithResult(shelves, feed, "Picked for you");
        assertTrue(applied);

        // Dedicated "Picked for you" shelf should appear alongside preserved Quick Picks.
        MusicApi.Shelf pickedShelf = null;
        for (MusicApi.Shelf s : shelves) {
            if ("Picked for you".equals(s.title)) {
                pickedShelf = s;
                break;
            }
        }
        assertNotNull("Expected dedicated 'Picked for you' shelf", pickedShelf);
        assertFalse(pickedShelf.items.isEmpty());

        Set<String> seenPickedIds = new HashSet<>();
        Set<String> seenArtists = new HashSet<>();
        for (MusicApi.Item item : pickedShelf.items) {
            assertNotNull(item.videoId);
            assertNotNull(item.art);
            assertTrue("Duplicate videoId in Picked for you: " + item.videoId, seenPickedIds.add(item.videoId));
            if (item.artistId != null) {
                seenArtists.add(item.artistId);
            }
        }
        assertTrue("Expected multi-artist representation in Picked for you", seenArtists.contains("UC_a1"));
        assertTrue("Expected multi-artist representation in Picked for you", seenArtists.contains("UC_a2"));

        // Quick Picks should remain preserved, deduplicated, and put preferred artist first.
        assertFalse(quickPicks.items.isEmpty());
        String firstArtist = quickPicks.items.get(0).artistId;
        assertTrue("Expected preferred artist first in Quick Picks, got " + firstArtist,
                "UC_a1".equals(firstArtist) || "UC_a2".equals(firstArtist));
        Set<String> seenQuickIds = new HashSet<>();
        for (MusicApi.Item item : quickPicks.items) {
            if (item.videoId != null) {
                assertTrue("Duplicate videoId in Quick Picks: " + item.videoId, seenQuickIds.add(item.videoId));
            }
        }

        // Albums shelf should inject/rank learned albums ahead of Other Album without duplicates.
        assertFalse(albums.items.isEmpty());
        assertNotEquals("MPREb_other", albums.items.get(0).browseId);
        Set<String> seenAlbumIds = new HashSet<>();
        for (MusicApi.Item item : albums.items) {
            if (item.browseId != null) {
                assertTrue("Duplicate browseId in Albums: " + item.browseId, seenAlbumIds.add(item.browseId));
            }
        }

        // Moods shelf must remain untouched.
        assertEquals(1, moods.items.size());
        assertEquals("Chill", moods.items.get(0).title);

        // Adapter conversion must succeed without changing card layouts.
        List<MeeTuneAdapter.Row> rows = MeeTuneAdapter.rows(shelves, false, true);
        assertFalse(rows.isEmpty());
    }

    @Test
    public void personalizeMoreShelves_reordersContinuationShelves() {
        long ts = System.currentTimeMillis();
        String acct = com.newtube.mobile.gmie.MusicEventTracker.resolveAccountKey(mApp);
        GmieTestSeedHelper.ensureProfile(mDb, acct, ts);
        GmieTestSeedHelper.seedPositiveArtist(mDb, acct, "UC_fav", "Fav Artist", "seed_fav", "Midnight Echo", ts);
        TasteProfileRepository.processUnprocessedEvents(mDb, 100);

        MusicApi.Shelf shelf = new MusicApi.Shelf();
        shelf.title = "Forgotten favorites";
        shelf.items.add(apiSong("v_cold", "Cold Track", "UC_cold", "Cold Artist", "https://img/cold.jpg"));
        shelf.items.add(apiSong("v_fav", "Fav Track", "UC_fav", "Fav Artist", "https://img/fav.jpg"));

        boolean applied = MeeTunePersonalization.personalizeMoreShelves(mApp, Collections.singletonList(shelf));
        assertTrue(applied);
        assertEquals("v_fav", shelf.items.get(0).videoId);
    }

    @Test
    public void coldStartFallback_preservesOriginalShelves() {
        MusicApi.Shelf quickPicks = new MusicApi.Shelf();
        quickPicks.title = "Quick picks";
        quickPicks.items.add(apiSong("v_1", "First Song", "UC_1", "Artist 1", "https://img/1.jpg"));
        quickPicks.items.add(apiSong("v_2", "Second Song", "UC_2", "Artist 2", "https://img/2.jpg"));

        PersonalizedFeedRepository repo = new PersonalizedFeedRepository(mApp, new FakeGateway());
        PersonalizedFeedResult feed = repo.getPersonalizedFeedWithHome(
                mDb, "acct_empty", Collections.emptyList(), true, 1_700_000_000_000L);
        assertTrue(feed.coldStartFallback);

        List<MusicApi.Shelf> shelves = Collections.singletonList(quickPicks);
        assertFalse(MeeTunePersonalization.personalizeShelvesWithResult(shelves, feed, "Picked for you"));
        assertEquals("v_1", quickPicks.items.get(0).videoId);
        assertEquals("v_2", quickPicks.items.get(1).videoId);
        assertFalse(MeeTunePersonalization.personalizeMoreShelves(mApp, shelves));
    }

    @Test
    public void accountIsolation_separateAccountsGetIndependentFeeds() {
        long ts = 1_700_000_000_000L;
        GmieTestSeedHelper.ensureProfile(mDb, "acct_a", ts);
        GmieTestSeedHelper.ensureProfile(mDb, "acct_b", ts);
        GmieTestSeedHelper.seedPositiveArtist(mDb, "acct_a", "UC_a", "Artist A", "s_a", "Song A", ts);
        GmieTestSeedHelper.seedPositiveArtist(mDb, "acct_b", "UC_b", "Artist B", "s_b", "Song B", ts + 100);
        TasteProfileRepository.processUnprocessedEvents(mDb, 100);

        FakeGateway gateway = new FakeGateway();
        gateway.browse.put("UC_a", Collections.singletonList(
                candSong("v_a", "A Track", "UC_a", "Artist A", null, null)));
        gateway.browse.put("UC_b", Collections.singletonList(
                candSong("v_b", "B Track", "UC_b", "Artist B", null, null)));

        PersonalizedFeedRepository repo = new PersonalizedFeedRepository(mApp, gateway);
        PersonalizedFeedResult feedA = repo.getPersonalizedFeedWithHome(mDb, "acct_a", Collections.emptyList(), true, ts + 1000);
        PersonalizedFeedResult feedB = repo.getPersonalizedFeedWithHome(mDb, "acct_b", Collections.emptyList(), true, ts + 1000);

        assertEquals("v_a", feedA.recommendations.get(0).item.videoId);
        assertEquals("v_b", feedB.recommendations.get(0).item.videoId);
    }

    @Test
    public void tasteGenerationIncrement_detectsNewLearning() {
        TasteLearningEngine engine = TasteLearningEngine.instance(mApp);
        long before = engine.getTasteGeneration();

        long ts = System.currentTimeMillis();
        GmieTestSeedHelper.ensureProfile(mDb, "acct_gen", ts);
        GmieTestSeedHelper.seedPositiveArtist(mDb, "acct_gen", "UC_gen", "Gen Artist", "v_gen", "Gen Song", ts);
        int processed = engine.learnIncrementalSync(50);

        assertTrue(processed > 0);
        assertTrue(engine.getTasteGeneration() > before);
    }

    @Test
    public void videoExperienceIsolation_nonMusicVideoUntouchedByGmie() {
        Video normalVideo = new Video();
        normalVideo.videoId = "yt_regular_video_123";
        normalVideo.title = "Android Architecture Tutorial";
        assertFalse(MeeTune.isMusic(normalVideo));

        PersonalizedFeedRepository repo = new PersonalizedFeedRepository(mApp, new FakeGateway());
        PersonalizedFeedResult feed = repo.getPersonalizedFeedWithHome(
                mDb, "acct_video_only", Collections.emptyList(), true, 1_700_000_000_000L);
        assertTrue(feed.coldStartFallback);
        assertTrue(feed.recommendations.isEmpty());
    }

    @Test
    public void partialNetworkFailure_parallelGenerationStillProducesPersonalizedFeed() {
        long ts = 1_700_000_000_000L;
        String acct = "acct_partial_net";
        GmieTestSeedHelper.ensureProfile(mDb, acct, ts);
        GmieTestSeedHelper.seedPositiveArtist(mDb, acct, "UC_ok", "OK Artist", "seed_ok", "OK Song", ts);
        GmieTestSeedHelper.seedPositiveArtist(mDb, acct, "UC_fail", "Fail Artist", "seed_fail", "Fail Song", ts + 50);
        TasteProfileRepository.processUnprocessedEvents(mDb, 100);

        FakeGateway gateway = new FakeGateway();
        gateway.failingBrowseIds.add("UC_fail");
        gateway.browse.put("UC_ok", Collections.singletonList(
                candSong("v_ok_1", "Working Track", "UC_ok", "OK Artist", "MPREb_ok", "OK Album")));

        PersonalizedFeedRepository repo = new PersonalizedFeedRepository(mApp, gateway);
        PersonalizedFeedResult feed = repo.getPersonalizedFeedWithHome(
                mDb, acct, Collections.emptyList(), true, ts + 5_000L);

        assertFalse(feed.coldStartFallback);
        assertTrue(feed.errorCount >= 1);
        assertFalse(feed.recommendations.isEmpty());
        assertEquals("v_ok_1", feed.recommendations.get(0).item.videoId);
    }

    @Test
    public void personalizedHero_containsSongsAtTop_andMovesAlbumsAndEditorialBelowPickedForYou() {
        long ts = 1_700_000_000_000L;
        String acct = "acct_hero_order";
        GmieTestSeedHelper.ensureProfile(mDb, acct, ts);
        GmieTestSeedHelper.seedPositiveArtist(mDb, acct, "UC_a1", "Artist One", "seed_1", "Dream", ts);
        TasteProfileRepository.processUnprocessedEvents(mDb, 100);

        FakeGateway gateway = new FakeGateway();
        List<MusicCandidateGenerator.CandidateItem> a1Songs = new ArrayList<>();
        for (int i = 1; i <= 12; i++) {
            a1Songs.add(candSong("v_a1_" + i, "A1 Hit " + i, "UC_a1", "Artist One", "MPREb_a1", "Album A1"));
        }
        gateway.browse.put("UC_a1", a1Songs);

        MusicApi.Shelf editorial = new MusicApi.Shelf();
        editorial.title = "India's biggest hits";
        editorial.items.add(apiPlaylist("VL_ind_1", "India's Biggest Hits", "https://img/ind1.jpg"));
        editorial.items.add(apiPlaylist("VL_ind_2", "Bollywood Central", "https://img/ind2.jpg"));

        MusicApi.Shelf quickPicks = new MusicApi.Shelf();
        quickPicks.title = "Quick picks";
        quickPicks.items.add(apiSong("v_other", "Other", "UC_other", "Other", "https://img/other.jpg"));

        MusicApi.Shelf albums = new MusicApi.Shelf();
        albums.title = "Recommended albums";
        albums.items.add(apiAlbum("MPREb_other", "Other Album", "UC_other", "Other Artist", "https://img/alb_o.jpg"));
        albums.items.add(apiAlbum("MPREb_a1", "Album A1", "UC_a1", "Artist One", "https://img/alb_a1.jpg"));

        List<MusicApi.Shelf> shelves = new ArrayList<>(Arrays.asList(editorial, quickPicks, albums));
        PersonalizedFeedRepository repo = new PersonalizedFeedRepository(mApp, gateway);
        PersonalizedFeedResult feed = repo.getPersonalizedFeedWithHome(
                mDb, acct, MeeTunePersonalization.extractCandidates(shelves), true, ts + 1000);

        assertTrue(MeeTunePersonalization.personalizeShelvesWithResult(shelves, feed, "Picked for you"));
        assertTrue("Hero shelf must be marked hero", shelves.get(0).hero);
        assertTrue("Hero shelf must contain songs only", shelves.get(0).allSongs());
        assertEquals("Picked for you", shelves.get(1).title);

        // Hero and Picked for you must avoid unnecessary duplicate tracks
        Set<String> heroIds = new HashSet<>();
        for (MusicApi.Item it : shelves.get(0).items) {
            assertEquals(MusicApi.SONG, it.kind);
            heroIds.add(it.videoId);
        }
        for (MusicApi.Item it : shelves.get(1).items) {
            assertFalse("Picked for you should not duplicate Hero tracks when enough exist", heroIds.contains(it.videoId));
        }

        boolean hasEditorial = false;
        boolean hasAlbums = false;
        for (MusicApi.Shelf s : shelves) {
            if ("India's biggest hits".equals(s.title)) hasEditorial = true;
            if ("Recommended albums".equals(s.title)) hasAlbums = true;
        }
        assertTrue("Original editorial shelf must be preserved", hasEditorial);
        assertTrue("Original album shelf must be preserved", hasAlbums);

        List<MeeTuneAdapter.Row> rows = MeeTuneAdapter.rows(shelves, false, true);
        assertEquals(MeeTuneAdapter.TITLE, rows.get(0).type);
        assertTrue(rows.get(0).shelf.hero);
        assertEquals(MeeTuneAdapter.CAROUSEL, rows.get(1).type);
        assertEquals(MeeTuneAdapter.BIG, rows.get(1).style);
        assertEquals("Picked for you", rows.get(2).shelf.title);
    }

    @Test
    public void invalidSongMetadata_neverCreatesSyntheticHeroItems() {
        long ts = 1_700_000_000_000L;
        String acct = "acct_invalid_hero";
        GmieTestSeedHelper.ensureProfile(mDb, acct, ts);
        GmieTestSeedHelper.seedPositiveArtist(mDb, acct, "UC_a1", "Artist One", "seed_1", "Dream", ts);
        TasteProfileRepository.processUnprocessedEvents(mDb, 100);

        FakeGateway gateway = new FakeGateway();
        // Candidate missing artwork URL -> must NOT be placed into Hero
        gateway.browse.put("UC_a1", Collections.singletonList(
                new CandidateItem("v_no_art", null, null, null, MusicCandidateGenerator.KIND_SONG,
                        "No Art Track", "Artist One", "Artist One", "UC_a1", null, null,
                        "", "3:00", 180_000L, "MUSIC_VIDEO_TYPE_ATV", "BROWSE", null)));

        MusicApi.Shelf quickPicks = new MusicApi.Shelf();
        quickPicks.title = "Quick picks";
        quickPicks.items.add(apiSong("v_valid_cat", "Valid Catalog Track", "UC_c", "Catalog Artist", "https://img/cat.jpg"));

        List<MusicApi.Shelf> shelves = new ArrayList<>(Collections.singletonList(quickPicks));
        PersonalizedFeedRepository repo = new PersonalizedFeedRepository(mApp, gateway);
        PersonalizedFeedResult feed = repo.getPersonalizedFeedWithHome(
                mDb, acct, MeeTunePersonalization.extractCandidates(shelves), true, ts + 1000);

        boolean applied = MeeTunePersonalization.personalizeShelvesWithResult(shelves, feed, "Picked for you");
        if (!applied) {
            MeeTunePersonalization.ensureCatalogSongHeroShelf(shelves, "Recommended for you");
        }
        assertTrue(shelves.get(0).hero);
        for (MusicApi.Item it : shelves.get(0).items) {
            assertNotEquals("v_no_art", it.videoId);
            assertNotNull(it.art);
            assertFalse(it.art.trim().isEmpty());
        }
    }

    @Test
    public void attributionMetadata_survivesConversionAndAdapterRows() {
        long ts = 1_700_000_000_000L;
        String acct = "acct_attrib";
        GmieTestSeedHelper.ensureProfile(mDb, acct, ts);
        GmieTestSeedHelper.seedPositiveArtist(mDb, acct, "UC_a1", "Artist One", "seed_1", "Dream", ts);
        TasteProfileRepository.processUnprocessedEvents(mDb, 100);

        FakeGateway gateway = new FakeGateway();
        List<MusicCandidateGenerator.CandidateItem> songs = new ArrayList<>();
        for (int i = 1; i <= 6; i++) {
            songs.add(candSong("v_a1_" + i, "A1 Hit " + i, "UC_a1", "Artist One", "MPREb_a1", "Album A1"));
        }
        gateway.browse.put("UC_a1", songs);

        MusicApi.Shelf albums = new MusicApi.Shelf();
        albums.title = "Recommended albums";
        albums.items.add(apiAlbum("MPREb_a1", "Album A1", "UC_a1", "Artist One", "https://img/alb_a1.jpg"));
        albums.items.add(apiAlbum("MPREb_other", "Other Album", "UC_other", "Other Artist", "https://img/alb_o.jpg"));

        List<MusicApi.Shelf> shelves = new ArrayList<>(Collections.singletonList(albums));
        PersonalizedFeedRepository repo = new PersonalizedFeedRepository(mApp, gateway);
        PersonalizedFeedResult feed = repo.getPersonalizedFeedWithHome(
                mDb, acct, MeeTunePersonalization.extractCandidates(shelves), true, ts + 1000);

        assertTrue(MeeTunePersonalization.personalizeShelvesWithResult(shelves, feed, "Picked for you"));
        List<MeeTuneAdapter.Row> rows = MeeTuneAdapter.rows(shelves, false, true);

        MusicApi.Item heroItem = rows.get(1).shelf.items.get(0);
        assertNotNull(heroItem.gmieRecId);
        assertEquals("HOME", heroItem.gmieRecSource);
        assertEquals("Recommended for you", heroItem.gmieShelfTitle);
        assertEquals(0, heroItem.gmieRank);
        assertTrue(heroItem.gmieScore != 0.0);

        MusicApi.Item pickedItem = rows.get(3).shelf.items.get(0);
        assertNotNull(pickedItem.gmieRecId);
        assertEquals("HOME", pickedItem.gmieRecSource);
        assertEquals("Picked for you", pickedItem.gmieShelfTitle);
        assertEquals(0, pickedItem.gmieRank);
    }

    @Test
    public void tasteGenerationListener_notifiesAndInvalidatesCachesWithoutDuplicates() {
        AdaptiveSkeletonEngine.clearPageCache();
        AdaptiveSkeletonEngine.putCachedPage("__ALL__", Collections.singletonList(new MeeTuneAdapter.Row(MeeTuneAdapter.TITLE)));
        AdaptiveSkeletonEngine.putCachedPage("p:mood_chill", Collections.singletonList(new MeeTuneAdapter.Row(MeeTuneAdapter.TITLE)));
        assertNotNull(AdaptiveSkeletonEngine.getCachedPage("__ALL__"));
        assertNotNull(AdaptiveSkeletonEngine.getCachedPage("p:mood_chill"));

        TasteLearningEngine engine = TasteLearningEngine.instance(mApp);
        final int[] calls = {0};
        final long[] seenGen = {-1L};
        TasteLearningEngine.TasteGenerationListener listener = gen -> {
            calls[0]++;
            seenGen[0] = gen;
            AdaptiveSkeletonEngine.clearPageCache();
        };
        engine.addTasteGenerationListener(listener);
        try {
            long ts = System.currentTimeMillis();
            GmieTestSeedHelper.ensureProfile(mDb, "acct_listener", ts);
            GmieTestSeedHelper.seedPositiveArtist(mDb, "acct_listener", "UC_l1", "Listener Artist", "v_l1", "Song L1", ts);
            int processed = engine.learnIncrementalSync(50);
            assertTrue(processed > 0);
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();

            assertEquals(1, calls[0]);
            assertEquals(engine.getTasteGeneration(), seenGen[0]);
            assertNull(AdaptiveSkeletonEngine.getCachedPage("__ALL__"));
            assertNull(AdaptiveSkeletonEngine.getCachedPage("p:mood_chill"));

            // No duplicate notifications when no new events are learned
            assertEquals(0, engine.learnIncrementalSync(50));
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            assertEquals(1, calls[0]);
        } finally {
            engine.removeTasteGenerationListener(listener);
            AdaptiveSkeletonEngine.clearPageCache();
        }
    }

    private static MusicApi.Item apiPlaylist(String browseId, String title, String art) {
        MusicApi.Item item = new MusicApi.Item();
        item.kind = MusicApi.CARD;
        item.browseId = browseId;
        item.title = title;
        item.subtitle = "Playlist";
        item.art = art;
        return item;
    }

    private static MusicApi.Item apiSong(String videoId, String title, String artistId, String artist, String art) {
        MusicApi.Item item = new MusicApi.Item();
        item.kind = MusicApi.SONG;
        item.videoId = videoId;
        item.title = title;
        item.artistId = artistId;
        item.artist = artist;
        item.subtitle = artist;
        item.art = art;
        item.musicVideoType = "MUSIC_VIDEO_TYPE_ATV";
        return item;
    }

    private static MusicApi.Item apiAlbum(String browseId, String title, String artistId, String artist, String art) {
        MusicApi.Item item = new MusicApi.Item();
        item.kind = MusicApi.CARD;
        item.browseId = browseId;
        item.title = title;
        item.artistId = artistId;
        item.artist = artist;
        item.subtitle = "Album • " + artist;
        item.art = art;
        item.pageType = "MUSIC_PAGE_TYPE_ALBUM";
        return item;
    }

    private static CandidateItem candSong(
            String videoId, String title, String artistId, String artistName, String albumId, String albumTitle) {
        return new CandidateItem(
                videoId, null, null, null, MusicCandidateGenerator.KIND_SONG,
                title, artistName, artistName, artistId, albumTitle, albumId,
                "https://img/" + videoId + ".jpg", "3:05", 185_000L,
                "MUSIC_VIDEO_TYPE_ATV", "HOME", null);
    }

    private static final class FakeGateway implements CatalogGateway {
        final List<CandidateItem> home = new ArrayList<>();
        final Map<String, List<CandidateItem>> browse = new HashMap<>();
        final Set<String> failingBrowseIds = new HashSet<>();
        final Map<String, List<CandidateItem>> radio = new HashMap<>();
        final Map<String, List<CandidateItem>> search = new HashMap<>();
        final List<CandidateItem> local = new ArrayList<>();

        @Override
        public List<CandidateItem> fetchHomeCandidates() {
            return home;
        }

        @Override
        public List<CandidateItem> fetchBrowseCandidates(String browseId) throws Exception {
            if (failingBrowseIds.contains(browseId)) {
                throw new java.io.IOException("Simulated network timeout for " + browseId);
            }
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
