package com.newtube.mobile.ui.signin;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.liskovsoft.mediaserviceinterfaces.SignInService.OnAccountChange;
import com.liskovsoft.mediaserviceinterfaces.oauth.Account;
import com.liskovsoft.youtubeapi.service.YouTubeSignInService;
import com.liskovsoft.youtubeapi.web.WebSession;
import com.newtube.mobile.gmie.GmieModels;
import com.newtube.mobile.gmie.MusicEventTracker;
import com.newtube.mobile.gmie.PlaybackSessionTracker;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Authoritative shared account and session manager for GuTube and GuTube Music (MeeTune).
 *
 * <p>Provides one canonical {@link SessionSnapshot}, a monotonic {@code sessionGeneration} epoch,
 * deduplicated main-thread observer notifications, and safe playback/tracker transition ordering
 * without duplicating OAuth2 tokens or WebView cookies.
 */
public final class UniversalSessionManager {
    public enum AuthMode {
        GUEST,
        OAUTH2,
        WEB_ONLY
    }

    public static final class SessionSnapshot {
        public final long sessionGeneration;
        @NonNull public final AuthMode authMode;
        @NonNull public final String canonicalIdentity;
        @NonNull public final String gmieAccountKey;
        @NonNull public final List<String> legacyGmieAccountKeys;
        @Nullable public final String oauthAccountId;
        @Nullable public final String displayName;
        @Nullable public final String avatarUrl;
        public final boolean hasWebSession;
        public final int webSlot;

        public SessionSnapshot(
                long sessionGeneration,
                @NonNull AuthMode authMode,
                @NonNull String canonicalIdentity,
                @NonNull String gmieAccountKey,
                @NonNull List<String> legacyGmieAccountKeys,
                @Nullable String oauthAccountId,
                @Nullable String displayName,
                @Nullable String avatarUrl,
                boolean hasWebSession,
                int webSlot) {
            this.sessionGeneration = sessionGeneration;
            this.authMode = authMode;
            this.canonicalIdentity = canonicalIdentity;
            this.gmieAccountKey = gmieAccountKey;
            this.legacyGmieAccountKeys = Collections.unmodifiableList(new ArrayList<>(legacyGmieAccountKeys));
            this.oauthAccountId = oauthAccountId;
            this.displayName = displayName;
            this.avatarUrl = avatarUrl;
            this.hasWebSession = hasWebSession;
            this.webSlot = webSlot;
        }

        public boolean isSignedIn() {
            return authMode != AuthMode.GUEST;
        }

        @NonNull
        public List<String> readAccountKeys() {
            if (legacyGmieAccountKeys.isEmpty()) {
                return Collections.singletonList(gmieAccountKey);
            }
            Set<String> keys = new LinkedHashSet<>();
            keys.add(gmieAccountKey);
            keys.addAll(legacyGmieAccountKeys);
            return Collections.unmodifiableList(new ArrayList<>(keys));
        }

        boolean sameSessionState(@NonNull SessionSnapshot other) {
            return authMode == other.authMode
                    && canonicalIdentity.equals(other.canonicalIdentity)
                    && hasWebSession == other.hasWebSession
                    && webSlot == other.webSlot;
        }
    }

    public interface SessionListener {
        void onSessionChanged(@NonNull SessionSnapshot previous, @NonNull SessionSnapshot current);
    }

    /** Optional test hook overriding OAuth2/Web state without modifying production singletons. */
    public interface IdentitySource {
        boolean isOAuthSignedIn();

        @Nullable
        Account getSelectedOAuthAccount();

        boolean hasWebSession(@NonNull Context context);

        int getSelectedWebSlot(@NonNull Context context);

        @Nullable
        String getWebAccountName(@NonNull Context context);

        @Nullable
        String getWebAccountPhoto(@NonNull Context context);
    }

    private static final IdentitySource DEFAULT_SOURCE = new IdentitySource() {
        @Override
        public boolean isOAuthSignedIn() {
            return YouTubeSignInService.instance().isSigned();
        }

        @Override
        @Nullable
        public Account getSelectedOAuthAccount() {
            return YouTubeSignInService.instance().getSelectedAccount();
        }

        @Override
        public boolean hasWebSession(@NonNull Context context) {
            return WebSignInState.isSignedIn(context) && WebSession.getCookieStore() != null;
        }

        @Override
        public int getSelectedWebSlot(@NonNull Context context) {
            return WebSignInState.selectedSlot(context);
        }

        @Override
        @Nullable
        public String getWebAccountName(@NonNull Context context) {
            String name = WebSignInState.accountName(context);
            return TextUtils.isEmpty(name) ? null : name;
        }

        @Override
        @Nullable
        public String getWebAccountPhoto(@NonNull Context context) {
            return WebSignInState.accountPhoto(context);
        }
    };

    private static volatile UniversalSessionManager sInstance;

    private final Context mAppContext;
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private final Object mLock = new Object();
    private final AtomicLong mSessionGeneration = new AtomicLong(1L);
    private final AtomicBoolean mInitialized = new AtomicBoolean(false);
    private final CopyOnWriteArrayList<SessionListener> mListeners = new CopyOnWriteArrayList<>();

    private volatile IdentitySource mSource = DEFAULT_SOURCE;
    private volatile SessionSnapshot mCurrentSnapshot;
    private final OnAccountChange mOAuthListener = account -> refreshSession("oauth_listener");

    private UniversalSessionManager(@NonNull Context context) {
        mAppContext = context.getApplicationContext();
        mCurrentSnapshot = buildSnapshotLocked(mSessionGeneration.get());
    }

    @NonNull
    public static UniversalSessionManager instance(@NonNull Context context) {
        UniversalSessionManager current = sInstance;
        if (current == null) {
            synchronized (UniversalSessionManager.class) {
                current = sInstance;
                if (current == null) {
                    current = new UniversalSessionManager(context.getApplicationContext());
                    sInstance = current;
                }
            }
        }
        return current;
    }

    public void init() {
        if (!mInitialized.compareAndSet(false, true)) {
            return;
        }
        YouTubeSignInService.instance().addOnAccountChange(mOAuthListener);
        refreshSession("init");
    }

    @NonNull
    public SessionSnapshot getSnapshot() {
        return mCurrentSnapshot;
    }

    public long getSessionGeneration() {
        return mSessionGeneration.get();
    }

    @NonNull
    public String getCanonicalAccountKey() {
        return mCurrentSnapshot.gmieAccountKey;
    }

    public void addListener(@NonNull SessionListener listener) {
        mListeners.addIfAbsent(listener);
    }

    public void removeListener(@NonNull SessionListener listener) {
        mListeners.remove(listener);
    }

    public void onWebSessionChanged(@NonNull String reason) {
        refreshSession(reason);
    }

    /**
     * Evaluates the current OAuth2 + WebView session state.
     *
     * <p>Maintains strict lock-order DAG:
     * {@code PlaybackSessionTracker -> UniversalSessionManager.mLock -> MusicEventTracker.mQueueLock}.
     * Never holds {@code mLock} while calling {@link PlaybackSessionTracker}, {@link MusicEventTracker},
     * or {@link SessionListener}s.
     */
    public void refreshSession(@NonNull String reason) {
        SessionSnapshot previewNext;
        SessionSnapshot prev;
        synchronized (mLock) {
            prev = mCurrentSnapshot;
            previewNext = buildSnapshotLocked(prev.sessionGeneration);
            if (prev.sameSessionState(previewNext)) {
                return; // Duplicate notification: no generation increment, no listener dispatch.
            }
        }

        boolean identityChanged = !prev.canonicalIdentity.equals(previewNext.canonicalIdentity)
                || prev.authMode != previewNext.authMode;

        // Step 1: If canonical identity is changing, finalize outgoing playback session BEFORE flipping snapshot.
        if (identityChanged) {
            PlaybackSessionTracker.notifyAllIdentityChanging();
        }

        // Step 2: Atomically flip snapshot and increment generation.
        SessionSnapshot committedNext;
        SessionSnapshot committedPrev;
        synchronized (mLock) {
            committedPrev = mCurrentSnapshot;
            SessionSnapshot latest = buildSnapshotLocked(mSessionGeneration.get() + 1L);
            if (committedPrev.sameSessionState(latest)) {
                return;
            }
            long nextGen = mSessionGeneration.incrementAndGet();
            committedNext = new SessionSnapshot(
                    nextGen,
                    latest.authMode,
                    latest.canonicalIdentity,
                    latest.gmieAccountKey,
                    latest.legacyGmieAccountKeys,
                    latest.oauthAccountId,
                    latest.displayName,
                    latest.avatarUrl,
                    latest.hasWebSession,
                    latest.webSlot);
            mCurrentSnapshot = committedNext;
        }

        // Step 3: Drain & submit outgoing pending events + clear transient provenance/dedup state.
        if (!committedPrev.canonicalIdentity.equals(committedNext.canonicalIdentity)
                || committedPrev.authMode != committedNext.authMode) {
            MusicEventTracker.instance(mAppContext).onSessionIdentityTransition();
        }

        // Step 4: Publish snapshot to UI/cache observers on the main thread without blocking.
        final SessionSnapshot prevToDeliver = committedPrev;
        final SessionSnapshot nextToDeliver = committedNext;
        if (Looper.myLooper() == Looper.getMainLooper()) {
            dispatchListeners(prevToDeliver, nextToDeliver);
        } else {
            mMainHandler.post(() -> dispatchListeners(prevToDeliver, nextToDeliver));
        }
    }

    private void dispatchListeners(@NonNull SessionSnapshot prev, @NonNull SessionSnapshot next) {
        for (SessionListener listener : mListeners) {
            listener.onSessionChanged(prev, next);
        }
    }

    @NonNull
    private SessionSnapshot buildSnapshotLocked(long gen) {
        IdentitySource src = mSource;
        boolean hasWeb = src.hasWebSession(mAppContext);
        int webSlot = hasWeb ? src.getSelectedWebSlot(mAppContext) : 0;

        Account oauth = src.isOAuthSignedIn() ? src.getSelectedOAuthAccount() : null;
        if (oauth != null && !oauth.isEmpty()) {
            String oauthId = String.valueOf(oauth.getId());
            String canonical = "oauth:" + oauthId;
            String gmieKey = "acct_" + shortSha256(canonical);

            List<String> legacy = new ArrayList<>();
            String legacyOa = oauth.getId() + "#" + oauth.getEmail() + "#" + oauth.getName();
            legacy.add("acct_" + shortSha256("|" + legacyOa));
            if (hasWeb) {
                legacy.add("acct_" + shortSha256(webSlot + "|" + legacyOa));
                legacy.add("acct_" + shortSha256(webSlot + "|"));
            }

            String display = !TextUtils.isEmpty(oauth.getName()) ? oauth.getName() : oauth.getEmail();
            String avatar = !TextUtils.isEmpty(oauth.getAvatarImageUrl())
                    ? oauth.getAvatarImageUrl()
                    : (hasWeb ? src.getWebAccountPhoto(mAppContext) : null);
            return new SessionSnapshot(
                    gen,
                    AuthMode.OAUTH2,
                    canonical,
                    gmieKey,
                    legacy,
                    oauthId,
                    display,
                    avatar,
                    hasWeb,
                    webSlot);
        }

        if (hasWeb) {
            // Documented limitation: WebSession exposes no verified GAIA/channel ID; slot is local-only.
            String canonical = "web_session:slot:" + webSlot;
            String gmieKey = "acct_" + shortSha256(canonical);
            List<String> legacy = Collections.singletonList("acct_" + shortSha256(webSlot + "|"));
            return new SessionSnapshot(
                    gen,
                    AuthMode.WEB_ONLY,
                    canonical,
                    gmieKey,
                    legacy,
                    null,
                    src.getWebAccountName(mAppContext),
                    src.getWebAccountPhoto(mAppContext),
                    true,
                    webSlot);
        }

        return new SessionSnapshot(
                gen,
                AuthMode.GUEST,
                GmieModels.GUEST_ACCOUNT_KEY,
                GmieModels.GUEST_ACCOUNT_KEY,
                Collections.emptyList(),
                null,
                null,
                null,
                false,
                0);
    }

    @NonNull
    static String shortSha256(@NonNull String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] bytes = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(16);
            for (int i = 0; i < 8 && i < bytes.length; i++) {
                sb.append(String.format(Locale.ROOT, "%02x", bytes[i]));
            }
            return sb.toString();
        } catch (Throwable ignored) {
            return Integer.toHexString(input.hashCode());
        }
    }

    /** Test-only helper to inject deterministic OAuth2/Web state and reset listeners. */
    public void setIdentitySourceForTests(@Nullable IdentitySource source) {
        mSource = source != null ? source : DEFAULT_SOURCE;
        synchronized (mLock) {
            mCurrentSnapshot = buildSnapshotLocked(mSessionGeneration.get());
        }
    }

    /** Test-only reset for Robolectric isolation. */
    public static void resetForTests() {
        sInstance = null;
    }
}
