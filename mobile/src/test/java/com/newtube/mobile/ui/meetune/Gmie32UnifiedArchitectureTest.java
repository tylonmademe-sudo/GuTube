package com.newtube.mobile.ui.meetune;

import android.app.Application;
import android.database.sqlite.SQLiteDatabase;

import com.newtube.mobile.gmie.GmieDatabaseHelper;
import com.newtube.mobile.gmie.GmieModels.EventType;
import com.newtube.mobile.gmie.GmieModels.MusicEvent;
import com.newtube.mobile.gmie.GmieModels.TrackInteraction;
import com.newtube.mobile.gmie.GmieTestSeedHelper;
import com.newtube.mobile.gmie.MusicCandidateGenerator;
import com.newtube.mobile.gmie.MusicCandidateGenerator.CandidateItem;
import com.newtube.mobile.gmie.MusicRecommendationRanker;
import com.newtube.mobile.gmie.MusicRecommendationRanker.RankedCandidate;
import com.newtube.mobile.gmie.MusicRecommendationRanker.RankingResult;
import com.newtube.mobile.gmie.PersonalizedFeedRepository;
import com.newtube.mobile.gmie.PersonalizedFeedRepository.PersonalizedFeedResult;
import com.newtube.mobile.gmie.RankingConfig;
import com.newtube.mobile.gmie.RecommendationContext;
import com.newtube.mobile.gmie.TasteProfileRepository;
import com.newtube.mobile.gmie.TasteScoringEngine;
import com.newtube.mobile.gmie.TitleNormalizer;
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
 * Focused Robolectric unit tests for GMIE 3.2 unified architecture.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, application = Application.class)
@ConscryptMode(ConscryptMode.Mode.OFF)
public class Gmie32UnifiedArchitectureTest {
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
        AdaptiveSkeletonEngine.clearPageCache();
        if (mDb != null && mDb.isOpen()) {
            mDb.close();
        }
        GmieDatabaseHelper.resetInstanceForTests();
        mApp.deleteDatabase(GmieDatabaseHelper.DATABASE_NAME);
    }

    @Test
    public void titleNormalizer_stripsVariantsAndPreservesCoreTitle() {
        assertEquals("love potions", TitleNormalizer.normalizeBaseTitle("Love Potions (Slowed + Reverb)"));
        assertEquals("love potions", TitleNormalizer.normalizeBaseTitle("Love Potions - Sped Up"));
        assertEquals("love potions", TitleNormalizer.normalizeBaseTitle("Love Potions [Official Audio]"));
        assertEquals("midnight drive", TitleNormalizer.normalizeBaseTitle("Midnight Drive"));
        assertTrue(TitleNormalizer.isDerivativeVariant("Love Potions (Slowed + Reverb)"));
        assertFalse(TitleNormalizer.isDerivativeVariant("Midnight Drive"));
    }

    @Test
    public void ranker_balancesDiscoveryOverRepeatedHistory_andCapsSlowedVariants() {
        long ts = 1_700_000_000_000L;
        String acct = "acct_discovery_balance";
        GmieTestSeedHelper.ensureProfile(mDb, acct, ts);
        GmieTestSeedHelper.seedPositiveArtist(mDb, acct, "UC_fav", "Fav Artist", "v_played", "Love Potions", ts);
        TasteProfileRepository.processUnprocessedEvents(mDb, 100);

        Map<String, TastePreference> prefs = TasteProfileRepository.getAllPreferencesMap(mDb, acct, ts + 5_000L);
        Map<String, TrackInteraction> interactions = TasteProfileRepository.getTrackInteractionsMap(mDb, acct);

        List<CandidateItem> candidates = Arrays.asList(
                cand("v_played", "Love Potions", "UC_fav", "Fav Artist", "MPREb_1", "Album 1", "HOME"),
                cand("v_slow1", "Love Potions (Slowed + Reverb)", "UC_fav", "Fav Artist", "MPREb_1", "Album 1", "BROWSE"),
                cand("v_slow2", "Love Potions (Sped Up)", "UC_fav", "Fav Artist", "MPREb_1", "Album 1", "BROWSE"),
                cand("v_new_rel", "Midnight Echo", "UC_fav", "Fav Artist", "MPREb_2", "Album 2", "RADIO"),
                cand("v_new_art", "Golden Horizon", "UC_rel2", "Related Artist", "MPREb_3", "Album 3", "RADIO")
        );

        RecommendationContext ctx = RecommendationContext.forHome(acct, null, 1L, ts + 10_000L);
        RankingResult result = MusicRecommendationRanker.rank(
                candidates, prefs, interactions, ctx, RankingConfig.forHome(), null);
        assertFalse(result.coldStartFallback);

        // Related new track should outrank repeatedly played / slowed variants
        assertEquals("v_new_rel", result.ranked.get(0).item.videoId);

        // At most 1 Love Potions variant in the top 3
        int lovePotionsInTop3 = 0;
        for (int i = 0; i < 3; i++) {
            if ("love potions".equals(TitleNormalizer.normalizeBaseTitle(result.ranked.get(i).item.title))) {
                lovePotionsInTop3++;
            }
        }
        assertTrue("Slowed/reverb variants must be capped in top window", lovePotionsInTop3 <= 1);
    }

    @Test
    public void adaptiveDiscoveryChips_requiresMultiSignalConfidence_andRejectsSearchOnly() {
        long ts = System.currentTimeMillis();
        String acct = "acct_adaptive_gate";
        GmieTestSeedHelper.ensureProfile(mDb, acct, ts);

        // Search-only signal must yield 0 adaptive chips
        MusicEvent searchOnly = new MusicEvent(
                "ev_search_only", EventType.SEARCH_SUBMITTED, null, "Afrobeats",
                null, null, null, null, "Afrobeats", "SEARCH", "s_search", acct, ts, null);
        assertEquals(0.0, TasteScoringEngine.evaluateSignal(searchOnly, 0L).rawWeight, 0.0001);
        ProfileSummary searchSummary = TasteProfileRepository.getProfileSummary(mDb, acct, 6, ts + 100L);
        assertTrue(AdaptiveDiscoveryChips.buildAdaptiveChips(searchSummary, Collections.emptyList()).isEmpty());

        // Multi-signal strong positive listening unlocks adaptive discovery chip
        TastePreference strongStyle = new TastePreference(
                acct, EntityType.STYLE, "style:lofi", "Lofi",
                2.5, 2.5, 3.0, 0.0, 5, 4, 3, 1, 0, 1, 0, 0, 0,
                0.85, 2.5, ts, ts, null);
        TastePreference weakArtist = new TastePreference(
                acct, EntityType.ARTIST, "UC_weak", "Weak Artist",
                0.5, 0.5, 0.5, 0.0, 1, 1, 0, 0, 0, 0, 0, 0, 0,
                0.20, 0.5, ts, ts, null);
        ProfileSummary strongSummary = new ProfileSummary(
                acct, ts, 5, 1, 1, 0, 0,
                Collections.singletonList(weakArtist),
                Collections.emptyList(),
                Collections.emptyList(),
                Collections.singletonList(strongStyle),
                Collections.emptyList());

        List<MusicApi.Item> core = new ArrayList<>();
        MusicApi.Item relax = new MusicApi.Item();
        relax.kind = MusicApi.MOOD;
        relax.title = "Relax";
        core.add(relax);

        List<MusicApi.Item> adaptive = AdaptiveDiscoveryChips.buildAdaptiveChips(strongSummary, core);
        assertEquals(1, adaptive.size());
        assertEquals("More Lofi", adaptive.get(0).title);
        assertTrue(AdaptiveDiscoveryChips.isAdaptiveChip(adaptive.get(0)));
        assertEquals("Relax", core.get(0).title); // core chip preserved
    }

    @Test
    public void moodRanking_differentiatesRelaxWorkoutRomanceAndCommute() {
        long ts = 1_700_000_000_000L;
        String acct = "acct_mood_ctx";
        GmieTestSeedHelper.ensureProfile(mDb, acct, ts);
        GmieTestSeedHelper.seedPositiveArtist(mDb, acct, "UC_a1", "Artist One", "v_seed", "Seed", ts);
        TasteProfileRepository.processUnprocessedEvents(mDb, 100);

        Map<String, TastePreference> prefs = TasteProfileRepository.getAllPreferencesMap(mDb, acct, ts + 1000);
        Map<String, TrackInteraction> interactions = TasteProfileRepository.getTrackInteractionsMap(mDb, acct);

        List<CandidateItem> pool = Arrays.asList(
                cand("v_relax", "Calm Acoustic Lofi", "UC_a1", "Artist One", null, null, "MOOD"),
                cand("v_workout", "Gym Beast Cardio Pump", "UC_a1", "Artist One", null, null, "MOOD"),
                cand("v_romance", "Romantic Soul Love", "UC_a1", "Artist One", null, null, "MOOD"),
                cand("v_commute", "Night Highway Drive", "UC_a1", "Artist One", null, null, "MOOD")
        );

        assertEquals("v_relax", MusicRecommendationRanker.rank(pool, prefs, interactions,
                RecommendationContext.forMood(acct, "Relax", null, 1L, ts + 1000),
                RankingConfig.forMood(), null).ranked.get(0).item.videoId);
        assertEquals("v_workout", MusicRecommendationRanker.rank(pool, prefs, interactions,
                RecommendationContext.forMood(acct, "Workout", null, 1L, ts + 1000),
                RankingConfig.forMood(), null).ranked.get(0).item.videoId);
        assertEquals("v_romance", MusicRecommendationRanker.rank(pool, prefs, interactions,
                RecommendationContext.forMood(acct, "Romance", null, 1L, ts + 1000),
                RankingConfig.forMood(), null).ranked.get(0).item.videoId);
        assertEquals("v_commute", MusicRecommendationRanker.rank(pool, prefs, interactions,
                RecommendationContext.forMood(acct, "Commute", null, 1L, ts + 1000),
                RankingConfig.forMood(), null).ranked.get(0).item.videoId);
    }

    @Test
    public void personalizedSongMixes_composeDiscoverMoreLikeThisWithoutDuplicatingHero() {
        long ts = 1_700_000_000_000L;
        String acct = "acct_mixes";
        GmieTestSeedHelper.ensureProfile(mDb, acct, ts);
        GmieTestSeedHelper.seedPositiveArtist(mDb, acct, "UC_a1", "Artist One", "seed_1", "Dream", ts);
        TasteProfileRepository.processUnprocessedEvents(mDb, 100);

        List<CandidateItem> browseSongs = new ArrayList<>();
        for (int i = 1; i <= 20; i++) {
            browseSongs.add(cand("v_mix_" + i, "Unique Song " + i, "UC_a1", "Artist One", "MPREb_" + i, "Album " + i, "BROWSE"));
        }
        MusicCandidateGenerator.CatalogGateway gateway = new MusicCandidateGenerator.CatalogGateway() {
            @Override public List<CandidateItem> fetchHomeCandidates() { return Collections.emptyList(); }
            @Override public List<CandidateItem> fetchBrowseCandidates(String browseId) { return browseSongs; }
            @Override public List<CandidateItem> fetchRadioCandidates(String videoId) { return Collections.emptyList(); }
            @Override public List<CandidateItem> fetchSearchCandidates(String query) { return Collections.emptyList(); }
            @Override public List<CandidateItem> fetchLocalHistoryAndLibrary() { return Collections.emptyList(); }
        };

        List<MusicApi.Shelf> shelves = new ArrayList<>();
        PersonalizedFeedRepository repo = new PersonalizedFeedRepository(mApp, gateway);
        PersonalizedFeedResult feed = repo.getPersonalizedFeedWithHome(mDb, acct, Collections.emptyList(), true, ts + 1000);
        assertTrue(MeeTunePersonalization.personalizeShelvesWithResult(shelves, feed, "Picked for you"));

        MusicApi.Shelf mixShelf = null;
        for (MusicApi.Shelf s : shelves) {
            if ("Discover more like this".equals(s.title)) {
                mixShelf = s;
                break;
            }
        }
        assertNotNull("Expected personalized mix shelf 'Discover more like this'", mixShelf);
        assertTrue(mixShelf.items.size() >= 3);

        Set<String> heroIds = new HashSet<>();
        for (MusicApi.Item it : shelves.get(0).items) heroIds.add(it.videoId);
        for (MusicApi.Item it : mixShelf.items) {
            assertFalse("Mix must not duplicate Hero tracks", heroIds.contains(it.videoId));
            assertNotNull(it.gmieRecId);
            assertEquals("HOME", it.gmieRecSource);
            assertEquals("Discover more like this", it.gmieShelfTitle);
        }
    }

    @Test
    public void adaptiveSkeletonEngine_isolatesAccountsAndMoods_andSupportsStaleWhileRevalidate() {
        AdaptiveSkeletonEngine.clearPageCache();
        List<MeeTuneAdapter.Row> rowsA = Collections.singletonList(new MeeTuneAdapter.Row(MeeTuneAdapter.TITLE));
        List<MeeTuneAdapter.Row> rowsB = Collections.singletonList(new MeeTuneAdapter.Row(MeeTuneAdapter.TITLE));

        AdaptiveSkeletonEngine.putCachedEntry("acct_a", "HOME", "p:relax", "", rowsA, 1L);
        AdaptiveSkeletonEngine.putCachedEntry("acct_b", "HOME", "p:relax", "", rowsB, 1L);

        AdaptiveSkeletonEngine.CacheEntry entryA = AdaptiveSkeletonEngine.getCachedEntry("acct_a", "HOME", "p:relax", "");
        AdaptiveSkeletonEngine.CacheEntry entryB = AdaptiveSkeletonEngine.getCachedEntry("acct_b", "HOME", "p:relax", "");
        assertNotNull(entryA);
        assertNotNull(entryB);
        assertTrue(AdaptiveSkeletonEngine.isEntryFresh(entryA, 1L, 60_000L));
        assertNull(AdaptiveSkeletonEngine.getCachedEntry("acct_a", "HOME", "p:workout", ""));

        // Mark stale: usable rows MUST remain addressable while isEntryFresh becomes false
        AdaptiveSkeletonEngine.markAllStale();
        AdaptiveSkeletonEngine.CacheEntry staleA = AdaptiveSkeletonEngine.getCachedEntry("acct_a", "HOME", "p:relax", "");
        assertNotNull("Stale entry must remain readable for stale-while-revalidate", staleA);
        assertFalse(staleA.rows.isEmpty());
        assertFalse(AdaptiveSkeletonEngine.isEntryFresh(staleA, 2L, 60_000L));

        // Account clear isolates acct_a without removing acct_b
        AdaptiveSkeletonEngine.clearAccountCache("acct_a");
        assertNull(AdaptiveSkeletonEngine.getCachedEntry("acct_a", "HOME", "p:relax", ""));
        assertNotNull(AdaptiveSkeletonEngine.getCachedEntry("acct_b", "HOME", "p:relax", ""));
    }

    @Test
    public void mixedConfidenceShelf_isRejectedWhenRemainingItemsLackConfidenceAndSession() {
        List<RankedCandidate> recs = Arrays.asList(
                new RankedCandidate(cand("v1", "Good Song", "art_fav", "Fav Artist", null, null, "HOME"), 2.1, 0.85, "{}"),
                new RankedCandidate(cand("v2", "Unmatched Radio 1", "art_r1", "Random 1", null, null, "RADIO"), 1.79, 0.0, "{}"),
                new RankedCandidate(cand("v3", "Unmatched Radio 2", "art_r2", "Random 2", null, null, "BROWSE"), 1.79, 0.0, "{}"),
                new RankedCandidate(cand("v4", "Unmatched Radio 3", "art_r3", "Random 3", null, null, "RADIO"), 1.79, 0.0, "{}")
        );
        PersonalizedFeedResult feed = new PersonalizedFeedResult(
                "acct", recs, Collections.emptyList(), false, 1, 0, 1_700_000_000_000L);
        List<MusicApi.Shelf> shelves = new ArrayList<>();
        MusicApi.Shelf existing = new MusicApi.Shelf();
        existing.title = "Trending";
        shelves.add(existing);

        com.newtube.mobile.gmie.SessionContextProvider.SessionContext empty =
                new com.newtube.mobile.gmie.SessionContextProvider.SessionContext(
                        Collections.emptySet(), Collections.emptySet(), Collections.emptySet());
        boolean applied = MeeTunePersonalization.personalizeShelvesWithResult(
                shelves, feed, "Picked for you", empty);
        assertFalse("Mixed shelf with only 1 qualified candidate must be rejected", applied);
    }

    private static CandidateItem cand(
            String videoId, String title, String artistId, String artist,
            String albumId, String album, String source) {
        return new CandidateItem(
                videoId, null, null, null, MusicCandidateGenerator.KIND_SONG,
                title, artist, artist, artistId, album, albumId,
                "https://img/" + videoId + ".jpg", "3:10", 190_000L,
                "MUSIC_VIDEO_TYPE_ATV", source, null);
    }
}
