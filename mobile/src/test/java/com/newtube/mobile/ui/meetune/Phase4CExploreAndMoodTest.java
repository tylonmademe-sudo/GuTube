package com.newtube.mobile.ui.meetune;

import android.app.Application;
import android.database.sqlite.SQLiteDatabase;

import com.newtube.mobile.gmie.GmieDatabaseHelper;
import com.newtube.mobile.gmie.GmieModels.TrackInteraction;
import com.newtube.mobile.gmie.GmieTestSeedHelper;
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

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

/**
 * Robolectric tests for GMIE 2.0 Stage 3: Personalized Explore and Mood/Category Chips.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, application = Application.class)
@ConscryptMode(ConscryptMode.Mode.OFF)
public class Phase4CExploreAndMoodTest {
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
    public void exploreShelves_reordersNewReleasesAndPreservesMoodsTiles() {
        long ts = System.currentTimeMillis();
        String acct = "acct_explore";
        GmieTestSeedHelper.ensureProfile(mDb, acct, ts);
        GmieTestSeedHelper.seedPositiveArtist(mDb, acct, "UC_pref", "Preferred Artist", "v_seed", "Seed Track", ts);
        TasteProfileRepository.processUnprocessedEvents(mDb, 100);

        Map<String, TastePreference> prefs = TasteProfileRepository.getAllPreferencesMap(mDb, acct, ts + 1_000L);
        Map<String, TrackInteraction> interactions = TasteProfileRepository.getTrackInteractionsMap(mDb, acct);

        MusicApi.Shelf newReleases = new MusicApi.Shelf();
        newReleases.title = "New releases";
        newReleases.items.add(song("v_cold", "Cold Release", "UC_cold", "Cold Artist"));
        newReleases.items.add(song("v_pref", "Preferred Release", "UC_pref", "Preferred Artist"));

        MusicApi.Shelf moods = new MusicApi.Shelf();
        moods.title = "Moods & genres";
        MusicApi.Item mood1 = new MusicApi.Item();
        mood1.kind = MusicApi.MOOD;
        mood1.title = "Chill";
        mood1.browseId = "FEmood_chill";
        MusicApi.Item mood2 = new MusicApi.Item();
        mood2.kind = MusicApi.MOOD;
        mood2.title = "Workout";
        mood2.browseId = "FEmood_workout";
        moods.items.add(mood1);
        moods.items.add(mood2);

        List<MusicApi.Shelf> shelves = Arrays.asList(newReleases, moods);
        boolean applied = MeeTunePersonalization.rankShelvesInPlaceWithTaste(
                shelves, "EXPLORE", prefs, interactions, ts + 1_000L);
        assertTrue(applied);
        assertEquals("v_pref", newReleases.items.get(0).videoId);
        // Moods & genres tiles must stay in original order
        assertEquals("Chill", moods.items.get(0).title);
        assertEquals("Workout", moods.items.get(1).title);
        // Adapter row conversion must succeed
        assertFalse(MeeTuneAdapter.rows(shelves, false, false).isEmpty());
    }

    @Test
    public void moodChipShelves_personalizesWithinCategoryAndFallsBackOnColdStart() {
        long ts = System.currentTimeMillis();
        String acct = "acct_chip";
        GmieTestSeedHelper.ensureProfile(mDb, acct, ts);
        GmieTestSeedHelper.seedPositiveArtist(mDb, acct, "UC_chill", "Chill Artist", "v_seed", "Chill (Lofi)", ts);
        TasteProfileRepository.processUnprocessedEvents(mDb, 100);

        Map<String, TastePreference> prefs = TasteProfileRepository.getAllPreferencesMap(mDb, acct, ts + 1_000L);
        Map<String, TrackInteraction> interactions = TasteProfileRepository.getTrackInteractionsMap(mDb, acct);

        MusicApi.Shelf chipShelf = new MusicApi.Shelf();
        chipShelf.title = "Relaxing picks";
        chipShelf.items.add(song("v_other", "Other Relax", "UC_other", "Other"));
        chipShelf.items.add(song("v_chill", "Chill Vibes (Lofi)", "UC_chill", "Chill Artist"));

        assertTrue(MeeTunePersonalization.rankShelvesInPlaceWithTaste(
                Collections.singletonList(chipShelf), "MOOD", prefs, interactions, ts + 1_000L));
        assertEquals("v_chill", chipShelf.items.get(0).videoId);

        // Cold-start fallback must return false and leave original order intact
        MusicApi.Shelf coldShelf = new MusicApi.Shelf();
        coldShelf.title = "Relaxing picks";
        coldShelf.items.add(song("v_1", "One", "UC_1", "A1"));
        coldShelf.items.add(song("v_2", "Two", "UC_2", "A2"));
        assertFalse(MeeTunePersonalization.rankShelvesInPlaceWithTaste(
                Collections.singletonList(coldShelf), "MOOD", Collections.emptyMap(), Collections.emptyMap(), ts));
        assertEquals("v_1", coldShelf.items.get(0).videoId);
    }

    @Test
    public void moodChips_differentMoodsProduceDifferentSongHeroAndOrdering() {
        long ts = System.currentTimeMillis();
        String acct = com.newtube.mobile.gmie.MusicEventTracker.resolveAccountKey(mApp);
        GmieTestSeedHelper.ensureProfile(mDb, acct, ts);
        GmieTestSeedHelper.seedPositiveArtist(mDb, acct, "UC_a1", "Artist One", "v_seed", "Seed", ts);
        TasteProfileRepository.processUnprocessedEvents(mDb, 100);

        MusicApi.Shelf relaxCatalog = new MusicApi.Shelf();
        relaxCatalog.title = "Quick picks";
        relaxCatalog.items.add(song("v_gym", "Beast Workout Pump", "UC_a1", "Artist One"));
        relaxCatalog.items.add(song("v_relax", "Chill Acoustic Lofi", "UC_a1", "Artist One"));

        List<MusicApi.Shelf> relaxShelves = new java.util.ArrayList<>(Collections.singletonList(relaxCatalog));
        assertTrue(MeeTunePersonalization.personalizeChipShelves(mApp, "Relax", relaxShelves));
        assertTrue("Relax mood must place Song Hero at index 0", relaxShelves.get(0).hero);
        assertEquals("v_relax", relaxShelves.get(0).items.get(0).videoId);

        List<MeeTuneAdapter.Row> relaxRows = MeeTuneAdapter.rows(relaxShelves, false, true);
        assertEquals(MeeTuneAdapter.TITLE, relaxRows.get(0).type);
        assertEquals(MeeTuneAdapter.CAROUSEL, relaxRows.get(1).type);
        assertEquals(MeeTuneAdapter.BIG, relaxRows.get(1).style);

        MusicApi.Shelf workoutCatalog = new MusicApi.Shelf();
        workoutCatalog.title = "Quick picks";
        workoutCatalog.items.add(song("v_relax", "Chill Acoustic Lofi", "UC_a1", "Artist One"));
        workoutCatalog.items.add(song("v_gym", "Beast Workout Pump", "UC_a1", "Artist One"));

        List<MusicApi.Shelf> workoutShelves = new java.util.ArrayList<>(Collections.singletonList(workoutCatalog));
        assertTrue(MeeTunePersonalization.personalizeChipShelves(mApp, "Workout", workoutShelves));
        assertTrue("Workout mood must place Song Hero at index 0", workoutShelves.get(0).hero);
        assertEquals("v_gym", workoutShelves.get(0).items.get(0).videoId);
        assertNotEquals(relaxShelves.get(0).items.get(0).videoId, workoutShelves.get(0).items.get(0).videoId);
    }

    @Test
    public void explorePersonalization_prependsRecommendedForYouAndPreservesCatalogShelves() {
        long ts = System.currentTimeMillis();
        String acct = com.newtube.mobile.gmie.MusicEventTracker.resolveAccountKey(mApp);
        GmieTestSeedHelper.ensureProfile(mDb, acct, ts);
        GmieTestSeedHelper.seedPositiveArtist(mDb, acct, "UC_pref", "Preferred Artist", "v_pref", "Preferred Song", ts);
        TasteProfileRepository.processUnprocessedEvents(mDb, 100);

        MusicApi.Shelf newReleases = new MusicApi.Shelf();
        newReleases.title = "New releases";
        newReleases.items.add(song("v_cold", "Cold Release", "UC_cold", "Cold Artist"));
        newReleases.items.add(song("v_pref", "Preferred Release", "UC_pref", "Preferred Artist"));

        List<MusicApi.Shelf> shelves = new java.util.ArrayList<>(Collections.singletonList(newReleases));
        assertTrue(MeeTunePersonalization.personalizeExploreShelves(mApp, shelves));
        assertEquals("Recommended for you", shelves.get(0).title);
        assertEquals("EXPLORE", shelves.get(0).items.get(0).gmieRecSource);
        assertEquals("New releases", shelves.get(1).title);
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
