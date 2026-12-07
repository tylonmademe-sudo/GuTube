package com.newtube.mobile.gmie;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.media3.common.Player;

import com.liskovsoft.smartyoutubetv2.tv.BuildConfig;
import com.newtube.mobile.gmie.GmieModels.EventType;
import com.newtube.mobile.gmie.GmieModels.ProvenanceInfo;
import com.newtube.mobile.gmie.GmieModels.Source;
import com.newtube.mobile.gmie.GmieModels.TrackSnapshot;
import com.newtube.mobile.gmie.MusicEventTracker.TrackDelta;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;

/**
 * Accurate Media3 playback session tracker for GMIE Phase 1.
 *
 * <p>Guarantees:
 * <ul>
 *   <li>Only counts actual active playback ({@code STATE_READY && playWhenReady && isPlaying}).</li>
 *   <li>Excludes paused time, buffering time, and seek discontinuities.</li>
 *   <li>Deduplicates Activity recreation via a short-lived process session handoff.</li>
 *   <li>Avoids double-counting Repeat-One loops as multiple track completions.</li>
 *   <li>Isolates Phone Main Player and Android Auto {@code CarMediaService} independently.</li>
 *   <li>Never attached to {@code MeeTuneCanvas} muted video players.</li>
 * </ul>
 */
public final class PlaybackSessionTracker {
    private static final String TAG = "GMIE_Playback";
    public static final String ORIGIN_PHONE = "PHONE_MAIN";
    public static final String ORIGIN_CAR = "CAR_AUTO";

    private static final long PROGRESS_MILESTONE_MS = 30_000L;
    private static final long MIN_RESIDUAL_PROGRESS_MS = 3_000L;
    private static final long RECREATE_HANDOFF_TTL_MS = 20_000L;
    private static final long MAX_SEGMENT_DELTA_MS = 120_000L;
    private static final long PENDING_SKIP_TIMEOUT_MS = 4_000L;

    private static @Nullable SessionSnapshot sPhoneHandoff;

    private final Context mAppContext;
    private final String mOrigin;
    private final MusicEventTracker mTracker;
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private final Runnable mMilestoneCheck = this::onMilestoneTimer;
    private final Runnable mPendingSkipTimeoutCheck = this::onPendingSkipTimeout;
    @Nullable private volatile PlayerPositionProvider mPositionProvider;

    @Nullable private TrackSnapshot mTrack;
    private boolean mIsMusic;
    @NonNull private String mSource = Source.UNKNOWN;
    @Nullable private String mSearchQuery;
    @Nullable private String mSearchJourneyId;
    @NonNull private String mSessionId = "";
    @NonNull private String mAccountKey = GmieModels.GUEST_ACCOUNT_KEY;

    private boolean mActivelyPlaying;
    private long mSegmentStartRealtimeMs;
    private long mSegmentStartPositionMs;
    private long mActiveListenMs;
    private long mUnreportedListenMs;
    private long mDurationMs;
    private long mLastPositionMs;
    private boolean mHasUncertainGap;

    private boolean mStartLogged;
    private boolean mQualifiedLogged;
    private boolean mCompletedLogged;
    private boolean mSkippedLogged;
    private long mLastReplayRealtimeMs;
    @Nullable private PendingSkip mPendingSkip;

    public interface PlayerPositionProvider {
        /**
         * Samples the active player's current playback state on the main thread
         * (Media3 application looper). Returns {@code null} if no player or item is active.
         */
        @Nullable PlayerSample samplePlayback();
    }

    public static final class PlayerSample {
        @Nullable public final String trackId;
        public final boolean isPlaying;
        public final long positionMs;
        public final long durationMs;

        public PlayerSample(@Nullable String trackId, boolean isPlaying, long positionMs, long durationMs) {
            this.trackId = trackId;
            this.isPlaying = isPlaying;
            this.positionMs = positionMs;
            this.durationMs = durationMs;
        }
    }

    private static final Set<PlaybackSessionTracker> ACTIVE_TRACKERS =
            Collections.newSetFromMap(new WeakHashMap<>());

    public PlaybackSessionTracker(@NonNull Context context, @NonNull String origin) {
        mAppContext = context.getApplicationContext();
        mOrigin = origin;
        mTracker = MusicEventTracker.instance(mAppContext);
        synchronized (ACTIVE_TRACKERS) {
            ACTIVE_TRACKERS.add(this);
        }
    }

    /**
     * Finalizes all live playback sessions before an identity transition flips the active snapshot.
     * Guarantees residual playback progress is enqueued under each session's outgoing account key.
     */
    public static void notifyAllIdentityChanging() {
        List<PlaybackSessionTracker> snapshot;
        synchronized (ACTIVE_TRACKERS) {
            snapshot = new ArrayList<>(ACTIVE_TRACKERS);
        }
        for (PlaybackSessionTracker tracker : snapshot) {
            if (tracker != null) {
                tracker.onSessionIdentityChanging();
            }
        }
    }

    public synchronized void onSessionIdentityChanging() {
        if (mTrack != null && mIsMusic) {
            closeSessionInternal();
        } else {
            resetState();
        }
        if (ORIGIN_PHONE.equals(mOrigin)) {
            sPhoneHandoff = null;
        }
    }

    public void setPositionProvider(@Nullable PlayerPositionProvider provider) {
        mPositionProvider = provider;
    }

    public synchronized void onTrackBound(
            @Nullable TrackSnapshot track,
            boolean isMusic,
            @NonNull String fallbackSource,
            long positionMs,
            long durationMs) {
        String newId = track != null ? track.trackId : null;
        String currentId = mTrack != null ? mTrack.trackId : null;
        String activeAccount = MusicEventTracker.resolveAccountKey(mAppContext);

        if (currentId != null && currentId.equals(newId) && mIsMusic == isMusic
                && mAccountKey.equals(activeAccount)) {
            clearPendingSkip();
            if (track != null) {
                mTrack = mergeTrack(mTrack, track);
                if (mDurationMs <= 0 && durationMs > 0) mDurationMs = durationMs;
            }
            return;
        }

        // Confirm any pending skip ONLY if the player actually moved away from the pending track.
        if (mPendingSkip != null && currentId != null && currentId.equals(mPendingSkip.trackId)
                && (newId == null || !newId.equals(mPendingSkip.trackId))) {
            PendingSkip confirmed = mPendingSkip;
            clearPendingSkip();
            closeActiveSegment(true);
            emitConfirmedSkip(confirmed.direction);
            resetState();
        } else {
            clearPendingSkip();
            // Flush previous track cleanly before switching.
            closeSessionInternal();
        }

        if (!isMusic || track == null || track.trackId == null) {
            if (ORIGIN_PHONE.equals(mOrigin)) {
                sPhoneHandoff = null;
            }
            resetState();
            return;
        }

        // Check short-lived phone recreation/restartEngine handoff when rebinding the same live track.
        if (ORIGIN_PHONE.equals(mOrigin) && sPhoneHandoff != null) {
            SessionSnapshot h = sPhoneHandoff;
            sPhoneHandoff = null;
            long ageMs = SystemClock.elapsedRealtime() - h.savedAtRealtimeMs;
            if (track.trackId.equals(h.trackId) && ageMs <= RECREATE_HANDOFF_TTL_MS && !h.sessionId.isEmpty()) {
                mTrack = mergeTrack(h.track, track);
                mIsMusic = true;
                mSource = h.source;
                mSearchQuery = h.searchQuery;
                mSessionId = h.sessionId;
                mAccountKey = h.accountKey;
                mStartLogged = h.startLogged;
                mQualifiedLogged = h.qualifiedLogged;
                mCompletedLogged = h.completedLogged;
                mSkippedLogged = h.skippedLogged;
                mActiveListenMs = h.activeListenMs;
                mUnreportedListenMs = h.unreportedListenMs;
                mDurationMs = Math.max(durationMs, Math.max(h.durationMs, mTrack.durationMs));
                mLastPositionMs = Math.max(0L, positionMs);
                mHasUncertainGap = false;
                if (BuildConfig.DEBUG) {
                    Log.d(TAG, "handoff_restored origin=" + mOrigin + " track=" + mTrack.trackId
                            + " posMs=" + mLastPositionMs + " session=" + mSessionId);
                }
                return;
            }
        }

        ProvenanceInfo prov = mTracker.consumeOrPeekProvenance(track.trackId, fallbackSource);
        mTrack = track;
        mIsMusic = true;
        mSource = ORIGIN_CAR.equals(mOrigin) ? Source.CAR_AUTO : prov.source;
        mSearchQuery = prov.searchQuery;
        mSearchJourneyId = prov.searchJourneyId;
        mSessionId = "play_" + UUID.randomUUID().toString();
        mAccountKey = MusicEventTracker.resolveAccountKey(mAppContext);
        mDurationMs = durationMs > 0 ? durationMs : track.durationMs;
        mLastPositionMs = Math.max(0L, positionMs);
        mActiveListenMs = 0L;
        mUnreportedListenMs = 0L;
        mHasUncertainGap = false;
        mStartLogged = false;
        mQualifiedLogged = false;
        mCompletedLogged = false;
        mSkippedLogged = false;
        mActivelyPlaying = false;
        mSegmentStartRealtimeMs = 0L;
        mSegmentStartPositionMs = 0L;
        mLastReplayRealtimeMs = 0L;
        if (BuildConfig.DEBUG) {
            Log.d(TAG, "track_bound origin=" + mOrigin + " track=" + mTrack.trackId
                    + " src=" + mSource + " acct=" + mAccountKey + " posMs=" + mLastPositionMs);
        }
    }

    public synchronized void onMetadataEnriched(@NonNull TrackSnapshot enriched) {
        if (!mIsMusic || mTrack == null || enriched.trackId == null) return;
        mTracker.updateTrackMetadata(enriched);
        if (enriched.trackId.equals(mTrack.trackId)) {
            mTrack = mergeTrack(mTrack, enriched);
            if (mDurationMs <= 0 && enriched.durationMs > 0) {
                mDurationMs = enriched.durationMs;
            }
        }
    }

    public synchronized void onPlaybackStateChanged(
            int playbackState, boolean playWhenReady, long positionMs, long durationMs) {
        if (!mIsMusic || mTrack == null) return;
        if (durationMs > 0) mDurationMs = durationMs;
        if (positionMs >= 0) mLastPositionMs = positionMs;

        // onIsPlayingChanged(true) is authoritative for starting active listening segments.
        if ((playbackState != Player.STATE_READY || !playWhenReady) && mActivelyPlaying) {
            closeActiveSegment(playbackState == Player.STATE_ENDED);
        }

        if (playbackState == Player.STATE_ENDED && playWhenReady) {
            clearPendingSkip();
            handleEnded();
        }
    }

    public synchronized void onIsPlayingChanged(boolean isPlaying, long positionMs, long durationMs) {
        if (!mIsMusic || mTrack == null) return;
        if (durationMs > 0) mDurationMs = durationMs;
        if (positionMs >= 0) mLastPositionMs = positionMs;

        if (isPlaying && !mActivelyPlaying) {
            beginActiveSegment(positionMs);
        } else if (!isPlaying && mActivelyPlaying) {
            closeActiveSegment(false);
        }
    }

    public synchronized void onPositionDiscontinuity(int reason, long oldPosMs, long newPosMs, long durationMs) {
        if (!mIsMusic || mTrack == null) return;
        if (durationMs > 0) mDurationMs = durationMs;

        // Close active wall-clock delta BEFORE applying the seek jump so seeking adds 0 ms.
        boolean wasPlaying = mActivelyPlaying;
        if (wasPlaying) {
            if (oldPosMs >= 0L && oldPosMs >= mLastPositionMs
                    && (mDurationMs <= 0L || oldPosMs <= mDurationMs + 10_000L)) {
                mLastPositionMs = oldPosMs;
            }
            closeActiveSegment(false);
        }

        if (reason == Player.DISCONTINUITY_REASON_SEEK || reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT) {
            // Restarting the same track to the start via Previous is not a track skip.
            if (mPendingSkip != null && newPosMs >= 0L && newPosMs < 5_000L) {
                clearPendingSkip();
            }
            // Detect Repeat-One loop seek-to-0 (or user rewind replay back near start).
            if (mCompletedLogged && newPosMs < 5_000L && oldPosMs >= 0L) {
                emitReplayEvent("repeat_one_or_post_end");
            } else if (mStartLogged && !mCompletedLogged) {
                long halfTrack = mDurationMs > 0 ? Math.max(20_000L, mDurationMs / 2L) : 30_000L;
                if (oldPosMs > halfTrack && newPosMs >= 0L && newPosMs < 5_000L) {
                    emitReplayEvent("seek_back_replay");
                }
            }
        }

        if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION) {
            return;
        }

        if (newPosMs >= 0L) {
            mLastPositionMs = newPosMs;
        }
        if (wasPlaying) {
            beginActiveSegment(newPosMs >= 0L ? newPosMs : mLastPositionMs);
        }
    }

    public synchronized void onManualReplayAfterEnd(long durationMs) {
        if (!mIsMusic || mTrack == null) return;
        if (durationMs > 0) mDurationMs = durationMs;
        emitReplayEvent("manual_replay");
    }

    public synchronized void onCrossfadeEnded() {
        onCrossfadeEnded(-1L, -1L);
    }

    public synchronized void onCrossfadeEnded(long outgoingPositionMs, long durationMs) {
        if (!mIsMusic || mTrack == null) return;
        if (durationMs > 0L) mDurationMs = durationMs;
        if (outgoingPositionMs >= 0L) {
            mLastPositionMs = outgoingPositionMs;
        }
        clearPendingSkip();
        closeActiveSegment(true);
        handleEnded();
    }

    public synchronized void markPendingSkip(@NonNull String direction, long positionMs, long durationMs) {
        if (!mIsMusic || mTrack == null || mTrack.trackId == null) return;
        if (durationMs > 0) mDurationMs = durationMs;
        if (positionMs >= 0) mLastPositionMs = positionMs;
        if (!mStartLogged || mCompletedLogged || mSkippedLogged) {
            return;
        }
        clearPendingSkip();
        mPendingSkip = new PendingSkip(mTrack.trackId, direction);
        mMainHandler.postDelayed(mPendingSkipTimeoutCheck, PENDING_SKIP_TIMEOUT_MS);
        if (BuildConfig.DEBUG) {
            Log.d(TAG, "pending_skip origin=" + mOrigin + " track=" + mTrack.trackId + " dir=" + direction);
        }
    }

    public synchronized void onUserSkip(@NonNull String direction, long positionMs, long durationMs) {
        markPendingSkip(direction, positionMs, durationMs);
    }

    private void onPendingSkipTimeout() {
        synchronized (this) {
            if (mPendingSkip != null) {
                if (BuildConfig.DEBUG) {
                    Log.d(TAG, "skip_cancelled timeout origin=" + mOrigin + " track=" + mPendingSkip.trackId
                            + " dir=" + mPendingSkip.direction);
                }
                mPendingSkip = null;
            }
        }
    }

    private void clearPendingSkip() {
        mMainHandler.removeCallbacks(mPendingSkipTimeoutCheck);
        mPendingSkip = null;
    }

    private void emitConfirmedSkip(@NonNull String direction) {
        if (!mIsMusic || mTrack == null || mTrack.trackId == null || !mStartLogged || mCompletedLogged || mSkippedLogged) {
            return;
        }
        mSkippedLogged = true;

        float ratio = mDurationMs > 0 ? Math.min(1f, (float) mActiveListenMs / (float) mDurationMs) : 0f;
        boolean earlySkip = mActiveListenMs < 10_000L || (mDurationMs > 0 && ratio < 0.15f);
        JSONObject meta = baseMetadata(mLastPositionMs);
        try {
            meta.put("listen_ms", mActiveListenMs);
            meta.put("ratio", Math.round(ratio * 1000f) / 1000f);
            meta.put("direction", direction);
            meta.put("early_skip", earlySkip);
        } catch (JSONException ignored) {
        }
        int qualifiedDelta = (!mQualifiedLogged && isQualifiedPlay()) ? 1 : 0;
        if (qualifiedDelta > 0) mQualifiedLogged = true;
        if (BuildConfig.DEBUG) {
            Log.d(TAG, "skip_confirmed origin=" + mOrigin + " track=" + mTrack.trackId
                    + " dir=" + direction + " listenMs=" + mActiveListenMs + " early=" + earlySkip);
        }
        mTracker.recordPlaybackEvent(
                EventType.TRACK_SKIPPED,
                mTrack,
                mSource,
                mSearchQuery,
                mSessionId,
                meta.toString(),
                new TrackDelta(0, qualifiedDelta, 0, 1, 0, 0, 0, 0, 0L),
                true,
                mAccountKey);
    }

    public synchronized void onCarMediaItemTransition(
            int reason, @Nullable TrackSnapshot newTrack, long durationMs) {
        onCarMediaItemTransition(reason, newTrack, -1L, 0L, durationMs, false);
    }

    public synchronized void onCarMediaItemTransition(
            int reason, @Nullable TrackSnapshot newTrack, long positionMs, long durationMs, boolean suppressErrorSkip) {
        onCarMediaItemTransition(reason, newTrack, -1L, positionMs, durationMs, suppressErrorSkip);
    }

    public synchronized void onCarMediaItemTransition(
            int reason,
            @Nullable TrackSnapshot newTrack,
            long outgoingPositionMs,
            long incomingPositionMs,
            long durationMs,
            boolean suppressErrorSkip) {
        if (mIsMusic && mTrack != null && outgoingPositionMs >= 0L) {
            mLastPositionMs = outgoingPositionMs;
        }
        if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) {
            clearPendingSkip();
            closeActiveSegment(true);
            if (!mCompletedLogged) {
                handleEnded();
            } else {
                emitReplayEvent("car_repeat_one");
            }
            return;
        }
        String currentId = mTrack != null ? mTrack.trackId : null;
        String nextId = newTrack != null ? newTrack.trackId : null;
        boolean changedToDifferentTrack = currentId != null && (nextId == null || !currentId.equals(nextId));

        if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
            clearPendingSkip();
            closeActiveSegment(true);
            handleEnded();
        } else if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK) {
            clearPendingSkip();
            if (!suppressErrorSkip && changedToDifferentTrack) {
                closeActiveSegment(true);
                emitConfirmedSkip("CAR_TRANSPORT");
            }
        } else {
            // Playlist changed (initial phone->car handoff or new queue load): close cleanly without false skip.
            clearPendingSkip();
        }
        onTrackBound(newTrack, newTrack != null && newTrack.trackId != null, Source.CAR_AUTO, incomingPositionMs, durationMs);
    }

    public synchronized void onPlayerReleased(boolean finishing) {
        clearPendingSkip();
        closeActiveSegment(true);
        if (ORIGIN_PHONE.equals(mOrigin)) {
            if (!finishing && mIsMusic && mTrack != null && mTrack.trackId != null) {
                sPhoneHandoff = new SessionSnapshot(
                        mTrack.trackId, mTrack, mSource, mSearchQuery, mSessionId, mAccountKey,
                        mStartLogged, mQualifiedLogged, mCompletedLogged, mSkippedLogged,
                        mActiveListenMs, mUnreportedListenMs, mDurationMs, SystemClock.elapsedRealtime());
            } else {
                sPhoneHandoff = null;
            }
        }
        resetState();
        mTracker.flushAsync();
    }

    private void beginActiveSegment(long positionMs) {
        mActivelyPlaying = true;
        mSegmentStartRealtimeMs = SystemClock.elapsedRealtime();
        long safePos = Math.max(0L, positionMs);
        mSegmentStartPositionMs = safePos;
        mLastPositionMs = safePos;

        if (!mStartLogged && mTrack != null) {
            mStartLogged = true;
            if (BuildConfig.DEBUG) {
                Log.d(TAG, "play_started origin=" + mOrigin + " track=" + mTrack.trackId
                        + " src=" + mSource + " session=" + mSessionId);
            }
            mTracker.recordPlaybackEvent(
                    EventType.TRACK_PLAY_STARTED,
                    mTrack,
                    mSource,
                    mSearchQuery,
                    mSessionId,
                    baseMetadata(positionMs).toString(),
                    new TrackDelta(1, 0, 0, 0, 0, 0, 0, 0, 0L),
                    false,
                    mAccountKey);
        }
        scheduleMilestone();
    }

    private void closeActiveSegment(boolean flushResidualProgress) {
        cancelMilestone();
        long now = SystemClock.elapsedRealtime();
        if (mActivelyPlaying && mSegmentStartRealtimeMs > 0L) {
            creditElapsedDelta(now - mSegmentStartRealtimeMs);
        }
        mActivelyPlaying = false;
        mSegmentStartRealtimeMs = 0L;
        mSegmentStartPositionMs = mLastPositionMs;

        if (mTrack != null && mIsMusic) {
            boolean becameQualified = !mQualifiedLogged && isQualifiedPlay();
            if (becameQualified) mQualifiedLogged = true;

            if (mUnreportedListenMs >= PROGRESS_MILESTONE_MS
                    || (flushResidualProgress && mUnreportedListenMs >= MIN_RESIDUAL_PROGRESS_MS)) {
                emitProgressChunk(becameQualified ? 1 : 0);
            } else if (becameQualified || (flushResidualProgress && mUnreportedListenMs > 0L)) {
                long delta = mUnreportedListenMs;
                mUnreportedListenMs = 0L;
                mTracker.recordListeningDeltaOnly(mTrack, becameQualified ? 1 : 0, delta, mAccountKey);
            }
        }
    }

    private void creditElapsedDelta(long rawDeltaMs) {
        if (rawDeltaMs <= 0L) return;
        long credited = rawDeltaMs;
        if (rawDeltaMs > MAX_SEGMENT_DELTA_MS) {
            mHasUncertainGap = true;
            long posAdvance = mLastPositionMs > mSegmentStartPositionMs ? (mLastPositionMs - mSegmentStartPositionMs) : 0L;
            if (posAdvance > 0L) {
                credited = Math.min(rawDeltaMs, posAdvance + 2_000L);
            } else {
                credited = 0L;
            }
            if (BuildConfig.DEBUG) {
                Log.d(TAG, "uncertain_gap origin=" + mOrigin + " track=" + (mTrack != null ? mTrack.trackId : null)
                        + " rawDeltaMs=" + rawDeltaMs + " creditedMs=" + credited);
            }
        }
        mActiveListenMs += credited;
        mUnreportedListenMs += credited;
    }

    @Nullable
    private PlayerSample samplePlayerOnMainThread() {
        PlayerPositionProvider provider = mPositionProvider;
        if (provider == null || Looper.myLooper() != Looper.getMainLooper()) {
            return null;
        }
        return provider.samplePlayback();
    }

    private void creditTimerDelta(long rawDeltaMs, @Nullable PlayerSample sample) {
        if (rawDeltaMs <= 0L) return;
        if (sample == null) {
            creditElapsedDelta(rawDeltaMs);
            return;
        }
        if (sample.trackId != null && mTrack != null && mTrack.trackId != null
                && !sample.trackId.equals(mTrack.trackId)) {
            // Active player already moved to another track; never attribute its position to outgoing track.
            if (rawDeltaMs > MAX_SEGMENT_DELTA_MS) {
                mHasUncertainGap = true;
            }
            return;
        }
        if (sample.positionMs < 0L) {
            creditElapsedDelta(rawDeltaMs);
            return;
        }
        if (sample.durationMs > 0L && mDurationMs <= 0L) {
            mDurationMs = sample.durationMs;
        }
        if (mDurationMs > 0L && sample.positionMs > mDurationMs + 10_000L) {
            if (rawDeltaMs > MAX_SEGMENT_DELTA_MS) {
                mHasUncertainGap = true;
            }
            return;
        }

        long posDelta = sample.positionMs - mLastPositionMs;
        long maxPlausible = Math.round(rawDeltaMs * 2.5d) + 10_000L;
        boolean delayed = rawDeltaMs > MAX_SEGMENT_DELTA_MS;

        if (posDelta < 0L) {
            // Backward seek missed by listener; do not credit jump and update position only if non-jitter seek.
            if (delayed) {
                mHasUncertainGap = true;
            }
            if (posDelta < -2_000L) {
                mLastPositionMs = sample.positionMs;
            }
            return;
        }

        if (posDelta == 0L) {
            // Stalled or paused playback.
            if (delayed) {
                mHasUncertainGap = true;
            }
            return;
        }

        if (posDelta > maxPlausible) {
            // Implausible forward jump (un-notified seek); do not credit seek distance or taint mLastPositionMs.
            if (delayed) {
                mHasUncertainGap = true;
            }
            return;
        }

        // Validated forward progress sample.
        mLastPositionMs = sample.positionMs;
        if (delayed) {
            mHasUncertainGap = true;
            if (BuildConfig.DEBUG) {
                Log.d(TAG, "doze_validated origin=" + mOrigin + " track=" + (mTrack != null ? mTrack.trackId : null)
                        + " rawDeltaMs=" + rawDeltaMs + " posDeltaMs=" + posDelta);
            }
        }
        long credited = Math.min(rawDeltaMs, posDelta + 2_000L);
        mActiveListenMs += credited;
        mUnreportedListenMs += credited;
    }

    private void onMilestoneTimer() {
        PlayerSample sample = samplePlayerOnMainThread();
        synchronized (this) {
            if (!mActivelyPlaying || !mIsMusic || mTrack == null || mSessionId.isEmpty()
                    || mSegmentStartRealtimeMs <= 0L) {
                return;
            }
            long now = SystemClock.elapsedRealtime();
            long delta = now - mSegmentStartRealtimeMs;
            if (delta > 0L) {
                creditTimerDelta(delta, sample);
                mSegmentStartRealtimeMs = now;
                mSegmentStartPositionMs = mLastPositionMs;
            }
            boolean becameQualified = !mQualifiedLogged && isQualifiedPlay();
            if (becameQualified) mQualifiedLogged = true;
            if (mUnreportedListenMs >= PROGRESS_MILESTONE_MS) {
                emitProgressChunk(becameQualified ? 1 : 0);
            } else if (becameQualified) {
                mTracker.recordListeningDeltaOnly(mTrack, 1, 0L, mAccountKey);
            }
            scheduleMilestone();
        }
    }

    private void emitProgressChunk(int qualifiedDelta) {
        if (mTrack == null) return;
        long deltaMs = mUnreportedListenMs;
        mUnreportedListenMs = 0L;
        if (deltaMs <= 0L && qualifiedDelta <= 0) return;
        JSONObject meta = baseMetadata(mLastPositionMs);
        try {
            meta.put("listen_delta_ms", deltaMs);
            meta.put("total_session_listen_ms", mActiveListenMs);
        } catch (JSONException ignored) {
        }
        mTracker.recordPlaybackEvent(
                EventType.LISTENING_PROGRESS,
                mTrack,
                mSource,
                mSearchQuery,
                mSessionId,
                meta.toString(),
                new TrackDelta(0, qualifiedDelta, 0, 0, 0, 0, 0, 0, deltaMs),
                false,
                mAccountKey);
    }

    private void handleEnded() {
        if (!mIsMusic || mTrack == null || !mStartLogged || mCompletedLogged || mSkippedLogged) {
            return;
        }
        long minCompleteMs = mDurationMs > 15_000L
                ? Math.min(15_000L, Math.round(mDurationMs * 0.40d))
                : 0L;
        if (mActiveListenMs < minCompleteMs) {
            return; // Ignore scrub-straight-to-end without genuine listening.
        }
        mCompletedLogged = true;
        int qualifiedDelta = (!mQualifiedLogged && isQualifiedPlay()) ? 1 : 0;
        if (qualifiedDelta > 0) mQualifiedLogged = true;

        JSONObject meta = baseMetadata(mDurationMs > 0 ? mDurationMs : mLastPositionMs);
        try {
            meta.put("listen_ms", mActiveListenMs);
        } catch (JSONException ignored) {
        }
        if (BuildConfig.DEBUG) {
            Log.d(TAG, "completed origin=" + mOrigin + " track=" + mTrack.trackId
                    + " listenMs=" + mActiveListenMs + " uncertain=" + mHasUncertainGap);
        }
        mTracker.recordPlaybackEvent(
                EventType.TRACK_COMPLETED,
                mTrack,
                mSource,
                mSearchQuery,
                mSessionId,
                meta.toString(),
                new TrackDelta(0, qualifiedDelta, 1, 0, 0, 0, 0, 0, 0L),
                true,
                mAccountKey);
        GmieObservability.emit(GmieDiagnosticEvent.Category.PLAYBACK, "PLAYBACK_SIGNAL_RECORDED",
                "PLAYER", mSessionId, "completed track=" + mTrack.trackId, 0L,
                GmieDiagnosticEvent.Outcome.SUCCESS,
                "Track completed: " + (mTrack.title != null ? mTrack.title : mTrack.trackId), null);
    }

    private void emitReplayEvent(@NonNull String reason) {
        if (!mIsMusic || mTrack == null) return;
        long now = SystemClock.elapsedRealtime();
        if (now - mLastReplayRealtimeMs < 1_500L) return;
        mLastReplayRealtimeMs = now;
        JSONObject meta = baseMetadata(0L);
        try {
            meta.put("replay_reason", reason);
            meta.put("total_session_listen_ms", mActiveListenMs);
        } catch (JSONException ignored) {
        }
        mTracker.recordPlaybackEvent(
                EventType.TRACK_REPLAYED,
                mTrack,
                mSource,
                mSearchQuery,
                mSessionId,
                meta.toString(),
                new TrackDelta(0, 0, 0, 0, 0, 0, 0, 1, 0L),
                false,
                mAccountKey);
    }

    private void closeSessionInternal() {
        closeActiveSegment(true);
        resetState();
    }

    private boolean isQualifiedPlay() {
        long threshold = mDurationMs > 0L ? Math.min(30_000L, Math.round(mDurationMs * 0.50d)) : 15_000L;
        return mActiveListenMs >= threshold;
    }

    private void scheduleMilestone() {
        cancelMilestone();
        long delay = !mQualifiedLogged ? 5_000L : PROGRESS_MILESTONE_MS;
        mMainHandler.postDelayed(mMilestoneCheck, delay);
    }

    private void cancelMilestone() {
        mMainHandler.removeCallbacks(mMilestoneCheck);
    }

    private void resetState() {
        cancelMilestone();
        clearPendingSkip();
        mTrack = null;
        mIsMusic = false;
        mSource = Source.UNKNOWN;
        mSearchQuery = null;
        mSearchJourneyId = null;
        mSessionId = "";
        mAccountKey = GmieModels.GUEST_ACCOUNT_KEY;
        mActivelyPlaying = false;
        mSegmentStartRealtimeMs = 0L;
        mSegmentStartPositionMs = 0L;
        mActiveListenMs = 0L;
        mUnreportedListenMs = 0L;
        mDurationMs = 0L;
        mLastPositionMs = 0L;
        mHasUncertainGap = false;
        mStartLogged = false;
        mQualifiedLogged = false;
        mCompletedLogged = false;
        mSkippedLogged = false;
        mLastReplayRealtimeMs = 0L;
    }

    private JSONObject baseMetadata(long positionMs) {
        JSONObject meta = new JSONObject();
        try {
            meta.put("player_origin", mOrigin);
            if (positionMs >= 0L) meta.put("position_ms", positionMs);
            if (mDurationMs > 0L) meta.put("duration_ms", mDurationMs);
            if (mHasUncertainGap) meta.put("uncertain_gap", true);
            if (mSearchJourneyId != null) meta.put("journey_id", mSearchJourneyId);
        } catch (JSONException ignored) {
        }
        return meta;
    }

    private static TrackSnapshot mergeTrack(@Nullable TrackSnapshot base, @NonNull TrackSnapshot newer) {
        if (base == null) return newer;
        String id = newer.trackId != null ? newer.trackId : base.trackId;
        return new TrackSnapshot(
                id,
                newer.title != null ? newer.title : base.title,
                newer.artistId != null ? newer.artistId : base.artistId,
                newer.artistName != null ? newer.artistName : base.artistName,
                newer.albumId != null ? newer.albumId : base.albumId,
                newer.albumName != null ? newer.albumName : base.albumName,
                newer.durationMs > 0 ? newer.durationMs : base.durationMs,
                newer.musicVideoType != null ? newer.musicVideoType : base.musicVideoType,
                newer.artUrl != null ? newer.artUrl : base.artUrl);
    }

    private static final class PendingSkip {
        final String trackId;
        final String direction;

        PendingSkip(String trackId, String direction) {
            this.trackId = trackId;
            this.direction = direction;
        }
    }

    private static final class SessionSnapshot {
        final String trackId;
        final TrackSnapshot track;
        final String source;
        @Nullable final String searchQuery;
        final String sessionId;
        final String accountKey;
        final boolean startLogged;
        final boolean qualifiedLogged;
        final boolean completedLogged;
        final boolean skippedLogged;
        final long activeListenMs;
        final long unreportedListenMs;
        final long durationMs;
        final long savedAtRealtimeMs;

        SessionSnapshot(
                String trackId, TrackSnapshot track, String source, @Nullable String searchQuery,
                String sessionId, String accountKey, boolean startLogged, boolean qualifiedLogged,
                boolean completedLogged, boolean skippedLogged, long activeListenMs,
                long unreportedListenMs, long durationMs, long savedAtRealtimeMs) {
            this.trackId = trackId;
            this.track = track;
            this.source = source;
            this.searchQuery = searchQuery;
            this.sessionId = sessionId;
            this.accountKey = accountKey;
            this.startLogged = startLogged;
            this.qualifiedLogged = qualifiedLogged;
            this.completedLogged = completedLogged;
            this.skippedLogged = skippedLogged;
            this.activeListenMs = activeListenMs;
            this.unreportedListenMs = unreportedListenMs;
            this.durationMs = durationMs;
            this.savedAtRealtimeMs = savedAtRealtimeMs;
        }
    }
}
