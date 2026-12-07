package com.newtube.mobile.gmie;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.newtube.mobile.gmie.GmieModels.EventType;
import com.newtube.mobile.gmie.GmieModels.MusicEvent;
import com.newtube.mobile.gmie.GmieModels.Source;
import com.newtube.mobile.gmie.UserTasteModel.SignalDelta;
import com.newtube.mobile.gmie.UserTasteModel.TastePreference;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * Deterministic, explainable scoring and time-decay engine for GMIE Phase 2.
 */
public final class TasteScoringEngine {
    public static final long SHORT_TERM_HALF_LIFE_MS = 7L * 24L * 60L * 60L * 1000L;
    public static final long LONG_TERM_HALF_LIFE_MS = 45L * 24L * 60L * 60L * 1000L;
    private static final double CONFIDENCE_SCALE = 5.0;

    private TasteScoringEngine() {
    }

    @NonNull
    public static SignalDelta evaluateSignal(@NonNull MusicEvent event, long knownDurationMs) {
        JSONObject meta = TasteFeatureExtractor.parseMeta(event.eventMetadata);
        switch (event.eventType) {
            case EventType.TRACK_LIKED:
                return new SignalDelta(3.0, 0, 0, 1, 0, 0, 0, 0, 0, "like");
            case EventType.TRACK_DISLIKED:
                return new SignalDelta(-3.5, 0, 0, 0, 1, 0, 0, 0, 0, "dislike");
            case EventType.TRACK_SAVED:
                return new SignalDelta(2.5, 0, 0, 0, 0, 1, 0, 0, 0, "save");
            case EventType.TRACK_COMPLETED:
                return new SignalDelta(2.0, 0, 1, 0, 0, 0, 0, 0, 0, "completion");
            case EventType.TRACK_REPLAYED:
                return new SignalDelta(1.5, 0, 0, 0, 0, 0, 0, 1, 0, "replay");
            case EventType.LISTENING_PROGRESS: {
                long listenDeltaMs = meta != null ? Math.max(0L, meta.optLong("listen_delta_ms", 0L)) : 0L;
                long durMs = meta != null ? Math.max(knownDurationMs, meta.optLong("duration_ms", 0L)) : knownDurationMs;
                double weight;
                if (listenDeltaMs <= 0L) {
                    weight = 0.0;
                } else if (durMs > 0L) {
                    double ratio = Math.min(1.0, (double) listenDeltaMs / (double) durMs);
                    weight = Math.max(0.15, Math.min(1.20, ratio * 1.6));
                } else {
                    weight = Math.min(0.80, (listenDeltaMs / 30_000.0) * 0.25);
                }
                return new SignalDelta(weight, 0, 0, 0, 0, 0, 0, 0, 0, "listening_progress");
            }
            case EventType.TRACK_PLAY_STARTED: {
                if (Source.LEGACY_MIGRATION.equals(event.source)) {
                    return new SignalDelta(0.25, 1, 0, 0, 0, 0, 0, 0, 0, "legacy_history");
                }
                double w = Source.SEARCH.equals(event.source) ? 0.35 : 0.15;
                String tag = Source.SEARCH.equals(event.source) ? "search_play" : "play_start";
                return new SignalDelta(w, 1, 0, 0, 0, 0, 0, 0, 0, tag);
            }
            case EventType.TRACK_SKIPPED: {
                boolean early = meta != null && meta.optBoolean("early_skip", false);
                double ratio = meta != null ? meta.optDouble("ratio", -1.0) : -1.0;
                double w;
                String tag;
                if (early || (ratio >= 0.0 && ratio < 0.15)) {
                    w = -0.75;
                    tag = "early_skip";
                } else if (ratio >= 0.40) {
                    w = -0.10;
                    tag = "late_skip";
                } else {
                    w = -0.35;
                    tag = "mid_skip";
                }
                return new SignalDelta(w, 0, 0, 0, 0, 0, 1, 0, 0, tag);
            }
            case EventType.SEARCH_RESULT_SELECTED:
                return new SignalDelta(0.30, 0, 0, 0, 0, 0, 0, 0, 1, "search_select");
            case EventType.ARTIST_OPENED:
            case EventType.ALBUM_OPENED:
            case EventType.PLAYLIST_OPENED:
                return new SignalDelta(0.40, 0, 0, 0, 0, 0, 0, 0, 0, "browse_open");
            case EventType.SEARCH_SUBMITTED:
            default:
                // A standalone search query without selection/playback should not bias taste.
                return new SignalDelta(0.0, 0, 0, 0, 0, 0, 0, 0, 0, "ignored");
        }
    }

    public static double decayValue(double value, long elapsedMs, long halfLifeMs) {
        if (value == 0.0 || elapsedMs <= 0L || halfLifeMs <= 0L) {
            return value;
        }
        return value * Math.pow(0.5, (double) elapsedMs / (double) halfLifeMs);
    }

    public static double computeConfidence(int evidenceCount) {
        if (evidenceCount <= 0) return 0.0;
        return 1.0 - Math.exp(-evidenceCount / CONFIDENCE_SCALE);
    }

    public static double computeAffinity(double shortTermScore, double longTermScore, double confidence) {
        double combined = 0.60 * shortTermScore + 0.40 * longTermScore;
        return combined * confidence;
    }

    @NonNull
    public static TastePreference applySignal(
            @Nullable TastePreference existing,
            @NonNull String accountKey,
            @NonNull String entityType,
            @NonNull String entityId,
            @Nullable String displayName,
            double entityWeightMultiplier,
            @NonNull SignalDelta signal,
            long eventTimestampMs) {
        double weighted = signal.rawWeight * entityWeightMultiplier;

        double prevShort = existing != null ? existing.shortTermScore : 0.0;
        double prevLong = existing != null ? existing.longTermScore : 0.0;
        double prevPos = existing != null ? existing.positiveWeight : 0.0;
        double prevNeg = existing != null ? existing.negativeWeight : 0.0;
        int evidence = (existing != null ? existing.evidenceCount : 0) + 1;

        long prevDecayedAt = existing != null ? existing.lastDecayedAt : eventTimestampMs;
        long elapsedMs = Math.max(0L, eventTimestampMs - prevDecayedAt);

        double decayedShort = decayValue(prevShort, elapsedMs, SHORT_TERM_HALF_LIFE_MS);
        double decayedLong = decayValue(prevLong, elapsedMs, LONG_TERM_HALF_LIFE_MS);

        double newShort = decayedShort + weighted;
        double newLong = decayedLong + (weighted * 0.65);
        double newPos = prevPos + (weighted > 0.0 ? weighted : 0.0);
        double newNeg = prevNeg + (weighted < 0.0 ? Math.abs(weighted) : 0.0);

        int playSignals = (existing != null ? existing.playSignals : 0) + signal.playDelta;
        int completionSignals = (existing != null ? existing.completionSignals : 0) + signal.completionDelta;
        int likeSignals = (existing != null ? existing.likeSignals : 0) + signal.likeDelta;
        int dislikeSignals = (existing != null ? existing.dislikeSignals : 0) + signal.dislikeDelta;
        int saveSignals = (existing != null ? existing.saveSignals : 0) + signal.saveDelta;
        int skipSignals = (existing != null ? existing.skipSignals : 0) + signal.skipDelta;
        int replaySignals = (existing != null ? existing.replaySignals : 0) + signal.replayDelta;
        int searchSignals = (existing != null ? existing.searchSignals : 0) + signal.searchDelta;

        double confidence = computeConfidence(evidence);
        double affinity = computeAffinity(newShort, newLong, confidence);
        long lastSignalAt = existing != null ? Math.max(existing.lastSignalAt, eventTimestampMs) : eventTimestampMs;
        long lastDecayedAt = Math.max(prevDecayedAt, eventTimestampMs);
        String resolvedName = displayName != null ? displayName : (existing != null ? existing.displayName : null);

        String explanation = buildExplanationJson(
                signal.reasonTag, newShort, newLong, newPos, newNeg,
                evidence, confidence, likeSignals, dislikeSignals,
                saveSignals, completionSignals, skipSignals, replaySignals);

        return new TastePreference(
                accountKey,
                entityType,
                entityId,
                resolvedName,
                newShort,
                newLong,
                newPos,
                newNeg,
                evidence,
                playSignals,
                completionSignals,
                likeSignals,
                dislikeSignals,
                saveSignals,
                skipSignals,
                replaySignals,
                searchSignals,
                confidence,
                affinity,
                lastSignalAt,
                lastDecayedAt,
                explanation);
    }

    @NonNull
    public static TastePreference withTimeDecay(@NonNull TastePreference pref, long nowMs) {
        long elapsedMs = Math.max(0L, nowMs - pref.lastDecayedAt);
        if (elapsedMs <= 0L) {
            return pref;
        }
        double decayedShort = decayValue(pref.shortTermScore, elapsedMs, SHORT_TERM_HALF_LIFE_MS);
        double decayedLong = decayValue(pref.longTermScore, elapsedMs, LONG_TERM_HALF_LIFE_MS);
        double affinity = computeAffinity(decayedShort, decayedLong, pref.confidence);
        return new TastePreference(
                pref.accountKey,
                pref.entityType,
                pref.entityId,
                pref.displayName,
                decayedShort,
                decayedLong,
                pref.positiveWeight,
                pref.negativeWeight,
                pref.evidenceCount,
                pref.playSignals,
                pref.completionSignals,
                pref.likeSignals,
                pref.dislikeSignals,
                pref.saveSignals,
                pref.skipSignals,
                pref.replaySignals,
                pref.searchSignals,
                pref.confidence,
                affinity,
                pref.lastSignalAt,
                nowMs,
                pref.explanationJson);
    }

    private static String buildExplanationJson(
            @NonNull String lastSignal,
            double shortTerm,
            double longTerm,
            double posWeight,
            double negWeight,
            int evidence,
            double confidence,
            int likes,
            int dislikes,
            int saves,
            int completions,
            int skips,
            int replays) {
        JSONObject obj = new JSONObject();
        try {
            obj.put("last_signal", lastSignal);
            obj.put("short_term", round3(shortTerm));
            obj.put("long_term", round3(longTerm));
            obj.put("horizon", Math.abs(shortTerm) >= Math.abs(longTerm) ? "recent" : "long_term");
            obj.put("pos_weight", round3(posWeight));
            obj.put("neg_weight", round3(negWeight));
            obj.put("evidence", evidence);
            obj.put("confidence", round3(confidence));
            if (likes > 0) obj.put("likes", likes);
            if (dislikes > 0) obj.put("dislikes", dislikes);
            if (saves > 0) obj.put("saves", saves);
            if (completions > 0) obj.put("completions", completions);
            if (skips > 0) obj.put("skips", skips);
            if (replays > 0) obj.put("replays", replays);
        } catch (JSONException ignored) {
        }
        return obj.toString();
    }

    private static double round3(double v) {
        return Math.round(v * 1000.0) / 1000.0;
    }
}
