package com.newtube.mobile.ui.meetune;

import android.app.Application;
import android.database.sqlite.SQLiteDatabase;

import com.newtube.mobile.gmie.GmieDatabaseHelper;
import com.newtube.mobile.gmie.GmieModels.TrackInteraction;
import com.newtube.mobile.gmie.GmieTestSeedHelper;
import com.newtube.mobile.gmie.TasteProfileRepository;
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

import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

/**
 * Robolectric tests for GMIE 2.0 Stage 2: Personalized Music Search & Suggestions.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, application = Application.class)
@ConscryptMode(ConscryptMode.Mode.OFF)
public class Phase4BMusicSearchTest {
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
    public void zeroPrefixSuggestions_addsLearnedArtistsAndStylesWithoutDuplicates() {
        long ts = System.currentTimeMillis();
        String acct = "acct_search_zero";
        GmieTestSeedHelper.ensureProfile(mDb, acct, ts);
        GmieTestSeedHelper.seedPositiveArtist(mDb, acct, "UC_c418", "C418", "v_1", "Sweden (Slowed)", ts);
        GmieTestSeedHelper.seedPositiveArtist(mDb, acct, "UC_ox", "Oxlade", "v_2", "KU LO SA", ts + 100);
        TasteProfileRepository.processUnprocessedEvents(mDb, 100);

        ProfileSummary summary = TasteProfileRepository.getProfileSummary(mDb, acct, 6, ts + 1_000L);
        MusicApi.Suggestions suggestions = new MusicApi.Suggestions();
        suggestions.words.add("c418"); // existing history entry (case-insensitive dedup check)

        MeeTunePersonalization.appendTasteSuggestionWords("", summary, suggestions.words, 4);
        assertTrue(suggestions.words.contains("c418"));
        assertTrue(suggestions.words.contains("Oxlade"));
        assertEquals("c418", suggestions.words.get(0));
        // Must not add duplicate "C418"
        int c418Count = 0;
        for (String w : suggestions.words) {
            if ("c418".equalsIgnoreCase(w)) c418Count++;
        }
        assertEquals(1, c418Count);
    }

    @Test
    public void queryAwareSuggestions_appendsMatchingTastePreservingRemoteWords() {
        long ts = System.currentTimeMillis();
        String acct = "acct_search_q";
        GmieTestSeedHelper.ensureProfile(mDb, acct, ts);
        GmieTestSeedHelper.seedPositiveArtist(mDb, acct, "UC_c418", "C418", "v_1", "Aria Math (Slowed)", ts);
        GmieTestSeedHelper.seedPositiveArtist(mDb, acct, "UC_ox", "Oxlade", "v_2", "KU LO SA", ts + 100);
        TasteProfileRepository.processUnprocessedEvents(mDb, 100);

        ProfileSummary summary = TasteProfileRepository.getProfileSummary(mDb, acct, 6, ts + 1_000L);
        MusicApi.Suggestions suggestions = new MusicApi.Suggestions();
        suggestions.words.add("c418 minecraft");

        MeeTunePersonalization.appendTasteSuggestionWords("c4", summary, suggestions.words, 4);
        assertEquals("c418 minecraft", suggestions.words.get(0));
        assertTrue(suggestions.words.contains("C418"));
        assertFalse(suggestions.words.contains("Oxlade")); // does not match query "c4"
    }

    @Test
    public void searchResults_relevanceDominatesWeakTasteAndPreservesTopResult() {
        long ts = System.currentTimeMillis();
        String acct = "acct_search_rel";
        GmieTestSeedHelper.ensureProfile(mDb, acct, ts);
        GmieTestSeedHelper.seedPositiveArtist(mDb, acct, "UC_fav", "Fav Artist", "v_seed", "Fav Song", ts);
        TasteProfileRepository.processUnprocessedEvents(mDb, 100);

        Map<String, TastePreference> prefs = TasteProfileRepository.getAllPreferencesMap(mDb, acct, ts + 1_000L);
        Map<String, TrackInteraction> interactions = TasteProfileRepository.getTrackInteractionsMap(mDb, acct);

        MusicApi.Shelf shelf = new MusicApi.Shelf();
        shelf.top = true;
        shelf.title = "Songs";
        // Index 0: top result must stay at index 0
        shelf.items.add(song("v_top", "Top Result", "UC_top", "Top Artist"));
        // Index 1: exact query match by non-fav artist (must beat index 2 partial/non-match even with taste)
        shelf.items.add(song("v_exact", "Aurora", "UC_other", "Other Artist"));
        // Index 2: weak match by fav artist (does not contain "aurora" in title/artist)
        shelf.items.add(song("v_fav_unrelated", "Midnight Echo", "UC_fav", "Fav Artist"));
        // Index 3 & 4: equal-relevance partial matches; fav artist should beat non-fav at tie
        shelf.items.add(song("v_tie_other", "Aurora Borealis", "UC_other2", "Other 2"));
        shelf.items.add(song("v_tie_fav", "Aurora Remix", "UC_fav", "Fav Artist"));

        MeeTunePersonalization.personalizeSearchShelvesWithTaste(
                "aurora", Collections.singletonList(shelf), prefs, interactions, ts + 1_000L);

        assertEquals("v_top", shelf.items.get(0).videoId);
        assertEquals("v_exact", shelf.items.get(1).videoId);
        // Among partial matches, v_tie_fav should rank ahead of v_tie_other, and both ahead of v_fav_unrelated
        int idxTieFav = indexOf(shelf.items, "v_tie_fav");
        int idxTieOther = indexOf(shelf.items, "v_tie_other");
        int idxUnrelated = indexOf(shelf.items, "v_fav_unrelated");
        assertTrue(idxTieFav < idxTieOther);
        assertTrue(idxTieOther < idxUnrelated);
    }

    @Test
    public void searchSuggestions_separateHeadingAndPreserveAttribution() {
        long ts = System.currentTimeMillis();
        String acct = com.newtube.mobile.gmie.MusicEventTracker.resolveAccountKey(mApp);
        GmieTestSeedHelper.ensureProfile(mDb, acct, ts);
        GmieTestSeedHelper.seedPositiveArtist(mDb, acct, "UC_ox", "Oxlade", "v_kulo", "KU LO SA", ts);
        TasteProfileRepository.processUnprocessedEvents(mDb, 100);

        MusicApi.Suggestions suggestions = new MusicApi.Suggestions();
        suggestions.words.add("love potions");
        suggestions.songs.items.add(song("v_other", "Kuka", "UC_other", "Other"));
        suggestions.songs.items.add(song("v_kulo", "KU LO SA", "UC_ox", "Oxlade"));

        MeeTunePersonalization.personalizeSearchSuggestions(mApp, "ku", suggestions);
        assertEquals("Suggestions", suggestions.songs.title);

        List<MeeTuneAdapter.Row> rows = MeeTuneAdapter.searchRows(Collections.singletonList(suggestions.songs));
        assertTrue(rows.size() >= 3);
        assertEquals(MeeTuneAdapter.TITLE, rows.get(0).type);
        assertEquals("Suggestions", rows.get(0).shelf.title);
        assertEquals(MeeTuneAdapter.SONG, rows.get(1).type);
        assertEquals("v_kulo", rows.get(1).item.videoId);
        assertNotNull(rows.get(1).item.gmieRecId);
        assertEquals("SEARCH", rows.get(1).item.gmieRecSource);
        assertEquals("Suggestions", rows.get(1).item.gmieShelfTitle);
    }

    private static int indexOf(List<MusicApi.Item> items, String videoId) {
        for (int i = 0; i < items.size(); i++) {
            if (videoId.equals(items.get(i).videoId)) return i;
        }
        return -1;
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
