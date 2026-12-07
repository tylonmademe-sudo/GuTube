package com.newtube.mobile.ui.signin;

import android.app.Application;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.liskovsoft.mediaserviceinterfaces.oauth.Account;
import com.newtube.mobile.gmie.GmieDatabaseHelper;
import com.newtube.mobile.gmie.GmieModels;
import com.newtube.mobile.gmie.GmieModels.EventType;
import com.newtube.mobile.gmie.GmieModels.MusicEvent;
import com.newtube.mobile.gmie.GmieModels.TrackSnapshot;
import com.newtube.mobile.gmie.GmieTestSeedHelper;
import com.newtube.mobile.gmie.MusicCandidateGenerator;
import com.newtube.mobile.gmie.MusicCandidateGenerator.CandidateItem;
import com.newtube.mobile.gmie.MusicCandidateGenerator.CatalogGateway;
import com.newtube.mobile.gmie.MusicEventTracker;
import com.newtube.mobile.gmie.PersonalizedFeedRepository;
import com.newtube.mobile.gmie.PersonalizedFeedRepository.PersonalizedFeedResult;
import com.newtube.mobile.gmie.PlaybackSessionTracker;
import com.newtube.mobile.gmie.TasteLearningEngine;
import com.newtube.mobile.gmie.TasteProfileRepository;
import com.newtube.mobile.gmie.UserTasteModel.ProfileSummary;
import com.newtube.mobile.ui.meetune.MeeTune;
import com.newtube.mobile.ui.signin.UniversalSessionManager.AuthMode;
import com.newtube.mobile.ui.signin.UniversalSessionManager.IdentitySource;
import com.newtube.mobile.ui.signin.UniversalSessionManager.SessionSnapshot;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.ConscryptMode;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, application = Application.class)
@ConscryptMode(ConscryptMode.Mode.OFF)
public class UniversalSessionManagerTest {
    private Application mApp;
    private SQLiteDatabase mDb;
    private MutableIdentitySource mSource;
    private UniversalSessionManager mManager;

    @Before
    public void setUp() {
        mApp = RuntimeEnvironment.getApplication();
        GmieDatabaseHelper.resetInstanceForTests();
        UniversalSessionManager.resetForTests();
        mDb = GmieDatabaseHelper.instance(mApp).getWritableDatabase();
        mSource = new MutableIdentitySource();
        mManager = UniversalSessionManager.instance(mApp);
        mManager.setIdentitySourceForTests(mSource);
        MeeTune.init(mApp);
    }

    @After
    public void tearDown() {
        UniversalSessionManager.resetForTests();
        GmieDatabaseHelper.resetInstanceForTests();
    }

    @Test
    public void identityTransitions_guestToOAuthAToOAuthBToGuest() {
        SessionSnapshot s0 = mManager.getSnapshot();
        assertEquals(AuthMode.GUEST, s0.authMode);
        assertEquals("guest", s0.canonicalIdentity);
        assertEquals("guest", s0.gmieAccountKey);

        long gen0 = mManager.getSessionGeneration();

        // Guest -> OAuth2 Account A
        mSource.setOAuth(acct(101, "Alice", "alice@example.com", "https://img/a"));
        mManager.refreshSession("signin_a");
        SessionSnapshot s1 = mManager.getSnapshot();
        assertEquals(AuthMode.OAUTH2, s1.authMode);
        assertEquals("oauth:101", s1.canonicalIdentity);
        assertEquals("acct_" + UniversalSessionManager.shortSha256("oauth:101"), s1.gmieAccountKey);
        assertEquals(gen0 + 1, mManager.getSessionGeneration());

        // OAuth2 A -> OAuth2 B
        mSource.setOAuth(acct(202, "Bob", "bob@example.com", "https://img/b"));
        mManager.refreshSession("switch_b");
        SessionSnapshot s2 = mManager.getSnapshot();
        assertEquals("oauth:202", s2.canonicalIdentity);
        assertNotEquals(s1.gmieAccountKey, s2.gmieAccountKey);
        assertEquals(gen0 + 2, mManager.getSessionGeneration());

        // OAuth2 B -> Sign out -> Guest
        mSource.setOAuth(null);
        mManager.refreshSession("signout");
        SessionSnapshot s3 = mManager.getSnapshot();
        assertEquals(AuthMode.GUEST, s3.authMode);
        assertEquals("guest", s3.gmieAccountKey);
        assertEquals(gen0 + 3, mManager.getSessionGeneration());
    }

    @Test
    public void webOnlyAndCapabilityAttachDetach_semanticsAndGeneration() {
        long gen0 = mManager.getSessionGeneration();

        // Web-only slot 0 -> slot 1 -> sign out
        mSource.setWeb(true, 0, "WebUser0");
        mManager.onWebSessionChanged("web0");
        SessionSnapshot w0 = mManager.getSnapshot();
        assertEquals(AuthMode.WEB_ONLY, w0.authMode);
        assertEquals("web_session:slot:0", w0.canonicalIdentity);
        assertEquals(gen0 + 1, mManager.getSessionGeneration());

        mSource.setWeb(true, 1, "WebUser1");
        mManager.onWebSessionChanged("web1");
        SessionSnapshot w1 = mManager.getSnapshot();
        assertEquals("web_session:slot:1", w1.canonicalIdentity);
        assertNotEquals(w0.gmieAccountKey, w1.gmieAccountKey);
        assertEquals(gen0 + 2, mManager.getSessionGeneration());

        mSource.setWeb(false, 0, null);
        mManager.onWebSessionChanged("web_clear");
        assertEquals(AuthMode.GUEST, mManager.getSnapshot().authMode);
        assertEquals(gen0 + 3, mManager.getSessionGeneration());

        // OAuth2 with attached WebView capability retains identical canonicalIdentity & gmieAccountKey,
        // while incrementing generation on attach/detach.
        mSource.setOAuth(acct(101, "Alice", "alice@example.com", null));
        mManager.refreshSession("oauth_only");
        SessionSnapshot oaOnly = mManager.getSnapshot();
        long oaGen = mManager.getSessionGeneration();

        mSource.setWeb(true, 0, "Alice");
        mManager.onWebSessionChanged("attach_web");
        SessionSnapshot oaWithWeb = mManager.getSnapshot();
        assertEquals(oaOnly.canonicalIdentity, oaWithWeb.canonicalIdentity);
        assertEquals(oaOnly.gmieAccountKey, oaWithWeb.gmieAccountKey);
        assertTrue(oaWithWeb.hasWebSession);
        assertEquals(oaGen + 1, mManager.getSessionGeneration());

        mSource.setWeb(false, 0, null);
        mManager.onWebSessionChanged("detach_web");
        SessionSnapshot oaDetached = mManager.getSnapshot();
        assertEquals(oaOnly.gmieAccountKey, oaDetached.gmieAccountKey);
        assertFalse(oaDetached.hasWebSession);
        assertEquals(oaGen + 2, mManager.getSessionGeneration());
    }

    @Test
    public void duplicateNotifications_doNotIncrementGenerationOrFireObservers() {
        AtomicInteger calls = new AtomicInteger(0);
        UniversalSessionManager.SessionListener listener = (prev, next) -> calls.incrementAndGet();
        mManager.addListener(listener);

        mSource.setOAuth(acct(101, "Alice", "alice@example.com", null));
        mManager.refreshSession("first");
        Shadows.shadowOf(mApp.getMainLooper()).idle();
        long genAfterFirst = mManager.getSessionGeneration();
        assertEquals(1, calls.get());

        // Duplicate notification with unchanged snapshot
        mManager.refreshSession("duplicate_1");
        mManager.refreshSession("duplicate_2");
        Shadows.shadowOf(mApp.getMainLooper()).idle();
        assertEquals(genAfterFirst, mManager.getSessionGeneration());
        assertEquals(1, calls.get());
        mManager.removeListener(listener);
    }

    @Test
    public void legacyGmieKeyCompatibility_readsKnownAliasesAndIgnoresUnknownAliases() {
        long now = 1_700_000_000_000L;
        Account alice = acct(101, "Alice", "alice@example.com", "https://img/a");
        mSource.setOAuth(alice);
        mManager.refreshSession("alice");
        SessionSnapshot snap = mManager.getSnapshot();

        // Known legacy key derived from old format "|" + id#email#name
        String knownLegacyKey = "acct_" + UniversalSessionManager.shortSha256("|101#alice@example.com#Alice");
        // Unknown alias (e.g., same display name "Alice" with different email/id) must NOT match
        String unknownAliasKey = "acct_" + UniversalSessionManager.shortSha256("|999#other@example.com#Alice");

        assertTrue(snap.readAccountKeys().contains(knownLegacyKey));
        assertFalse(snap.readAccountKeys().contains(unknownAliasKey));

        GmieTestSeedHelper.ensureProfile(mDb, knownLegacyKey, now);
        GmieTestSeedHelper.seedPositiveArtist(mDb, knownLegacyKey, "art_known", "Known Artist", "v_k", "Known Song", now);
        GmieTestSeedHelper.ensureProfile(mDb, unknownAliasKey, now);
        GmieTestSeedHelper.seedPositiveArtist(mDb, unknownAliasKey, "art_unknown", "Unknown Artist", "v_u", "Unknown Song", now);
        TasteLearningEngine.instance(mApp).learnIncrementalSync(500);

        ProfileSummary summary = TasteProfileRepository.getProfileSummary(mDb, snap.readAccountKeys(), 10, now);
        assertEquals(1, summary.topArtists.size());
        assertEquals("art_known", summary.topArtists.get(0).entityId);
    }

    @Test
    public void guestData_preservedAcrossSignInSwitchAndSignOut() {
        long now = 1_700_000_000_000L;
        GmieTestSeedHelper.ensureProfile(mDb, GmieModels.GUEST_ACCOUNT_KEY, now);
        GmieTestSeedHelper.seedPositiveArtist(mDb, GmieModels.GUEST_ACCOUNT_KEY, "art_guest", "Guest Artist", "v_g", "Guest Song", now);
        TasteLearningEngine.instance(mApp).learnIncrementalSync(500);

        mSource.setOAuth(acct(101, "Alice", "alice@example.com", null));
        mManager.refreshSession("signin");
        mSource.setOAuth(acct(202, "Bob", "bob@example.com", null));
        mManager.refreshSession("switch");
        mSource.setOAuth(null);
        mManager.refreshSession("signout");

        ProfileSummary guestSummary = TasteProfileRepository.getProfileSummary(
                mDb, GmieModels.GUEST_ACCOUNT_KEY, 10, now);
        assertEquals(1, guestSummary.topArtists.size());
        assertEquals("art_guest", guestSummary.topArtists.get(0).entityId);
    }

    @Test
    public void staleAsyncFeedRequest_rejectedAfterIdentityOrCapabilityChange() throws Exception {
        long now = 1_700_000_000_000L;
        mSource.setOAuth(acct(101, "Alice", "alice@example.com", null));
        mManager.refreshSession("alice");
        String aliceKey = mManager.getCanonicalAccountKey();
        GmieTestSeedHelper.ensureProfile(mDb, aliceKey, now);
        GmieTestSeedHelper.seedPositiveArtist(mDb, aliceKey, "art_a", "Artist A", "v_a", "Song A", now);
        TasteLearningEngine.instance(mApp).learnIncrementalSync(500);

        CountDownLatch inGateway = new CountDownLatch(1);
        CountDownLatch allowGatewayFinish = new CountDownLatch(1);
        CatalogGateway blockingGateway = new CatalogGateway() {
            @NonNull @Override public List<CandidateItem> fetchHomeCandidates() {
                inGateway.countDown();
                try { allowGatewayFinish.await(2, TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
                return Collections.singletonList(new CandidateItem(
                        "v_a2", null, null, null, MusicCandidateGenerator.KIND_SONG,
                        "Song A2", "Artist A", "Artist A", "art_a", null, null,
                        "https://img/a.jpg", "3:00", 180_000L, "MUSIC_VIDEO_TYPE_ATV", "HOME", null));
            }
            @NonNull @Override public List<CandidateItem> fetchBrowseCandidates(@NonNull String b) { return Collections.emptyList(); }
            @NonNull @Override public List<CandidateItem> fetchRadioCandidates(@NonNull String v) { return Collections.emptyList(); }
            @NonNull @Override public List<CandidateItem> fetchSearchCandidates(@NonNull String q) { return Collections.emptyList(); }
            @NonNull @Override public List<CandidateItem> fetchLocalHistoryAndLibrary() { return Collections.emptyList(); }
        };

        PersonalizedFeedRepository repo = new PersonalizedFeedRepository(mApp, blockingGateway);
        AtomicReference<PersonalizedFeedResult> delivered = new AtomicReference<>();
        repo.getPersonalizedFeedAsync(true, delivered::set);

        assertTrue(inGateway.await(2, TimeUnit.SECONDS));
        // Switch capability while Alice's request is in flight.
        mSource.setWeb(true, 0, "Alice");
        mManager.onWebSessionChanged("cap_change");
        allowGatewayFinish.countDown();

        Thread.sleep(200);
        Shadows.shadowOf(mApp.getMainLooper()).idle();
        assertNull("Stale response after capability change must be discarded", delivered.get());
        assertNull("Stale response must not populate feed cache", repo.getCachedFeedIfValid(aliceKey, System.currentTimeMillis()));
    }

    @Test
    public void playbackTransition_enqueuesUnderOutgoingKeyAndHandlesConcurrentEnqueue() throws Exception {
        mSource.setOAuth(acct(101, "Alice", "alice@example.com", null));
        mManager.refreshSession("alice");
        String aliceKey = mManager.getCanonicalAccountKey();

        PlaybackSessionTracker playback = new PlaybackSessionTracker(mApp, PlaybackSessionTracker.ORIGIN_PHONE);
        TrackSnapshot trackA = new TrackSnapshot("vid_out", "Outgoing Track", "art_a", "Artist A", null, null, 180_000L, null, null);
        playback.onTrackBound(trackA, true, "HOME", 0L, 180_000L);
        playback.onIsPlayingChanged(true, 10_000L, 180_000L);

        // Record an outgoing rating under Alice right before the transition boundary.
        MusicEventTracker tracker = MusicEventTracker.instance(mApp);
        tracker.recordRating(trackA, true, "HOME");

        // Switch to Bob -> finalizes playback under Alice, flips snapshot, drains/submits to gmie-db.
        mSource.setOAuth(acct(202, "Bob", "bob@example.com", null));
        mManager.refreshSession("switch_bob");
        String bobKey = mManager.getCanonicalAccountKey();

        // Immediately record an incoming event under Bob.
        TrackSnapshot trackB = new TrackSnapshot("vid_in", "Incoming Track", "art_b", "Artist B", null, null, 180_000L, null, null);
        tracker.recordRating(trackB, true, "HOME");
        tracker.flushAndLearnAsync(500).get(3, TimeUnit.SECONDS);

        // Verify vid_out events persisted strictly under Alice (never Bob), and vid_in strictly under Bob.
        assertEquals(0, countTrackEventsForAccount("vid_out", bobKey));
        assertTrue(countTrackEventsForAccount("vid_out", aliceKey) >= 2);
        assertEquals(1, countTrackEventsForAccount("vid_in", bobKey));
        assertEquals(0, countTrackEventsForAccount("vid_in", aliceKey));
    }

    @Test
    public void bidirectionalObservers_andCacheInvalidationOnSwitch() {
        AtomicInteger browseCalls = new AtomicInteger(0);
        AtomicInteger meetuneCalls = new AtomicInteger(0);
        UniversalSessionManager.SessionListener browseObserver = (p, n) -> browseCalls.incrementAndGet();
        Runnable meetuneObserver = meetuneCalls::incrementAndGet;

        mManager.addListener(browseObserver);
        MeeTune.addAccountListener(meetuneObserver);

        PersonalizedFeedRepository feedRepo = PersonalizedFeedRepository.instance(mApp);
        feedRepo.getPersonalizedFeedWithHome(mDb, GmieModels.GUEST_ACCOUNT_KEY,
                Collections.singletonList(new CandidateItem(
                        "v_g", null, null, null, MusicCandidateGenerator.KIND_SONG,
                        "Guest Song", "Artist G", "Artist G", "art_g", null, null,
                        "https://img/g.jpg", "3:00", 180_000L, "MUSIC_VIDEO_TYPE_ATV", "HOME", null)),
                true, System.currentTimeMillis());
        assertNotNull(feedRepo.getCachedFeedIfValid(GmieModels.GUEST_ACCOUNT_KEY, System.currentTimeMillis()));

        mSource.setOAuth(acct(101, "Alice", "alice@example.com", null));
        mManager.refreshSession("sync_test");
        Shadows.shadowOf(mApp.getMainLooper()).idle();

        assertEquals(1, browseCalls.get());
        assertEquals(1, meetuneCalls.get());
        assertNull("PersonalizedFeedRepository cache must be invalidated on account transition",
                feedRepo.getCachedFeedIfValid(GmieModels.GUEST_ACCOUNT_KEY, System.currentTimeMillis()));

        mManager.removeListener(browseObserver);
        MeeTune.removeAccountListener(meetuneObserver);
    }

    private int countTrackEventsForAccount(String trackId, String accountKey) {
        try (Cursor c = mDb.rawQuery(
                "SELECT COUNT(*) FROM " + GmieDatabaseHelper.TABLE_MUSIC_EVENTS
                        + " WHERE track_id = ? AND account_key = ?",
                new String[]{trackId, accountKey})) {
            return c.moveToFirst() ? c.getInt(0) : 0;
        }
    }

    private static Account acct(int id, String name, String email, String avatar) {
        return new Account() {
            @Override public int getId() { return id; }
            @Override public String getName() { return name; }
            @Override public String getEmail() { return email; }
            @Override public String getAvatarImageUrl() { return avatar; }
            @Override public boolean isSelected() { return true; }
            @Override public boolean isEmpty() { return false; }
        };
    }

    private static final class MutableIdentitySource implements IdentitySource {
        @Nullable private Account mOAuth;
        private boolean mHasWeb;
        private int mWebSlot;
        @Nullable private String mWebName;

        void setOAuth(@Nullable Account account) { mOAuth = account; }
        void setWeb(boolean hasWeb, int slot, @Nullable String name) {
            mHasWeb = hasWeb;
            mWebSlot = slot;
            mWebName = name;
        }

        @Override public boolean isOAuthSignedIn() { return mOAuth != null; }
        @Nullable @Override public Account getSelectedOAuthAccount() { return mOAuth; }
        @Override public boolean hasWebSession(@NonNull Context context) { return mHasWeb; }
        @Override public int getSelectedWebSlot(@NonNull Context context) { return mWebSlot; }
        @Nullable @Override public String getWebAccountName(@NonNull Context context) { return mWebName; }
        @Nullable @Override public String getWebAccountPhoto(@NonNull Context context) { return null; }
    }
}
