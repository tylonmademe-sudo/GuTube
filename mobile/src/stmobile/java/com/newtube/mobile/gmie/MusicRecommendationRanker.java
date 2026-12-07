package com.newtube.mobile.gmie;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.newtube.mobile.gmie.GmieModels.EventType;
import com.newtube.mobile.gmie.GmieModels.MusicEvent;
import com.newtube.mobile.gmie.GmieModels.TrackInteraction;
import com.newtube.mobile.gmie.MusicCandidateGenerator.CandidateItem;
import com.newtube.mobile.gmie.SessionContextProvider.SessionContext;
import com.newtube.mobile.gmie.UserTasteModel.EntityRef;
import com.newtube.mobile.gmie.UserTasteModel.EntityType;
import com.newtube.mobile.gmie.UserTasteModel.TastePreference;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Deterministic, explainable on-device hybrid recommendation ranker for GMIE 3.2.
 *
 * <p>Combines taste relevance, mood relevance, new-track discovery, session context,
 * freshness, and controlled exploration while applying negative-feedback, repetition,
 * and derivative-variant penalties plus multi-axis diversity (artist, album, base-title,
 * and familiarity balance).
 */
public final class MusicRecommendationRanker {
    private static final double MIN_PROFILE_CONFIDENCE = 0.15;
    private static final long RECENT_COOLDOWN_MS = 2L * 60L * 60L * 1000L; // 2 hours
    private static final long DAY_COOLDOWN_MS = 24L * 60L * 60L * 1000L;  // 24 hours

    private MusicRecommendationRanker() {
    }

    public static final class RankedCandidate {
        @NonNull public final CandidateItem item;
        public final double score;
        public final double confidence;
        @NonNull public final String explanationJson;

        public RankedCandidate(
                @NonNull CandidateItem item,
                double score,
                double confidence,
                @NonNull String explanationJson) {
            this.item = item;
            this.score = score;
            this.confidence = confidence;
            this.explanationJson = explanationJson;
        }
    }

    public static final class RankingResult {
        @NonNull public final List<RankedCandidate> ranked;
        public final boolean coldStartFallback;

        public RankingResult(@NonNull List<RankedCandidate> ranked, boolean coldStartFallback) {
            this.ranked = Collections.unmodifiableList(ranked);
            this.coldStartFallback = coldStartFallback;
        }
    }

    @NonNull
    public static RankingResult rank(
            @NonNull List<CandidateItem> candidates,
            @NonNull Map<String, TastePreference> preferences,
            @NonNull Map<String, TrackInteraction> interactions,
            long nowMs) {
        return rank(candidates, preferences, interactions, nowMs, null, null);
    }

    @NonNull
    public static RankingResult rank(
            @NonNull List<CandidateItem> candidates,
            @NonNull Map<String, TastePreference> preferences,
            @NonNull Map<String, TrackInteraction> interactions,
            long nowMs,
            @Nullable SessionContext session,
            @Nullable Map<String, Integer> recentImpressions) {
        RecommendationContext context = RecommendationContext.forHome("", session, 0L, nowMs);
        return rank(candidates, preferences, interactions, context, RankingConfig.forHome(), recentImpressions);
    }

    @NonNull
    public static RankingResult rank(
            @NonNull List<CandidateItem> candidates,
            @NonNull Map<String, TastePreference> preferences,
            @NonNull Map<String, TrackInteraction> interactions,
            @NonNull RecommendationContext context,
            @Nullable RankingConfig config,
            @Nullable Map<String, Integer> recentImpressions) {
        if (candidates.isEmpty()) {
            return new RankingResult(Collections.emptyList(), true);
        }

        RankingConfig cfg = config != null ? config : RankingConfig.forSurface(context.surface);
        boolean hasSession = context.sessionContext != null && !context.sessionContext.isEmpty();
        if (!hasSufficientTaste(preferences) && !hasSession) {
            List<RankedCandidate> passthrough = new ArrayList<>(candidates.size());
            for (CandidateItem item : candidates) {
                passthrough.add(new RankedCandidate(item, 0.0, 0.0, "{\"cold_start\":true}"));
            }
            GmieDiagnosticsRepository.instance().recordTraces(Collections.emptyList());
            return new RankingResult(passthrough, true);
        }

        List<RankedCandidate> scored = new ArrayList<>(candidates.size());
        Map<RankedCandidate, GmieRecommendationTrace> traceDrafts = new IdentityHashMap<>(candidates.size());
        for (CandidateItem item : candidates) {
            RankedCandidate rc = scoreCandidate(item, preferences, interactions, context, cfg, recentImpressions, traceDrafts);
            scored.add(rc);
        }

        // Deterministic score descending, stable ID ascending tie-break.
        scored.sort(Comparator
                .comparingDouble((RankedCandidate r) -> r.score).reversed()
                .thenComparing(r -> safeKey(r.item)));

        List<RankedCandidate> diversified = applyUnifiedDiversity(scored, cfg, preferences, interactions);
        List<GmieRecommendationTrace> finalTraces = new ArrayList<>(diversified.size());
        for (int i = 0; i < diversified.size(); i++) {
            GmieRecommendationTrace draft = traceDrafts.get(diversified.get(i));
            if (draft != null) {
                finalTraces.add(new GmieRecommendationTrace(
                        draft.itemId,
                        draft.title,
                        draft.artist,
                        draft.candidateSource,
                        draft.surface,
                        draft.metadataSummary,
                        draft.tasteContribution,
                        draft.moodContribution,
                        draft.contextContribution,
                        draft.discoveryContribution,
                        draft.freshnessContribution,
                        draft.explorationContribution,
                        draft.negativePenalty,
                        draft.repetitionPenalty,
                        draft.variantPenalty,
                        draft.finalScore,
                        draft.confidence,
                        i + 1,
                        draft.selectionReason));
            }
        }
        GmieDiagnosticsRepository.instance().recordTraces(finalTraces);
        return new RankingResult(diversified, false);
    }

    private static boolean hasSufficientTaste(@NonNull Map<String, TastePreference> preferences) {
        if (preferences.isEmpty()) return false;
        for (TastePreference p : preferences.values()) {
            if (p.confidence >= MIN_PROFILE_CONFIDENCE && Math.abs(p.affinityScore) > 0.05) {
                return true;
            }
        }
        return false;
    }

    @NonNull
    private static RankedCandidate scoreCandidate(
            @NonNull CandidateItem item,
            @NonNull Map<String, TastePreference> preferences,
            @NonNull Map<String, TrackInteraction> interactions,
            @NonNull RecommendationContext context,
            @NonNull RankingConfig cfg,
            @Nullable Map<String, Integer> recentImpressions,
            @NonNull Map<RankedCandidate, GmieRecommendationTrace> traceDrafts) {
        long nowMs = context.nowMs;
        SessionContext session = context.sessionContext;

        TastePreference trackPref = item.videoId != null
                ? preferences.get(EntityType.TRACK + ":" + item.videoId) : null;

        String artistKey = TasteFeatureExtractor.resolveArtistId(item.artistId, item.artist);
        TastePreference artistPref = artistKey != null
                ? preferences.get(EntityType.ARTIST + ":" + artistKey) : null;

        String albumKey = TasteFeatureExtractor.resolveAlbumId(item.albumId, item.album);
        TastePreference albumPref = albumKey != null
                ? preferences.get(EntityType.ALBUM + ":" + albumKey) : null;

        // Extract style tokens from candidate metadata without allocating a MusicEvent.
        double styleScore = 0.0;
        double styleConf = 0.0;
        int styleMatches = 0;
        boolean sessionStyleMatch = false;
        for (EntityRef ref : TasteFeatureExtractor.extractStyleRefs(item.title, item.album, item.musicVideoType)) {
            if (session != null && session.recentStyleIds.contains(ref.entityId)) {
                sessionStyleMatch = true;
            }
            TastePreference sp = preferences.get(EntityType.STYLE + ":" + ref.entityId);
            if (sp != null) {
                styleScore += sp.affinityScore * ref.weightMultiplier;
                styleConf = Math.max(styleConf, sp.confidence);
                styleMatches++;
            }
        }
        if (styleMatches > 1) {
            styleScore /= Math.sqrt(styleMatches);
        }

        TrackInteraction ti = item.videoId != null ? interactions.get(item.videoId) : null;
        boolean isFamiliar = (ti != null && (ti.playCount > 0 || ti.likeCount > 0))
                || (trackPref != null && (trackPref.playSignals > 0 || trackPref.likeSignals > 0 || trackPref.completionSignals > 0));

        // Cap positive track contribution so familiar tracks reinforce taste without permanently
        // crushing related new tracks by the same artist/style.
        double rawTrackAffinity = trackPref != null ? trackPref.affinityScore : 0.0;
        double trackContrib = rawTrackAffinity >= 0.0
                ? Math.min(1.20, rawTrackAffinity * 0.55)
                : rawTrackAffinity * 1.20;
        double artistContrib = artistPref != null ? artistPref.affinityScore * 1.00 : 0.0;
        double albumContrib = albumPref != null ? albumPref.affinityScore * 0.70 : 0.0;
        double styleContrib = styleScore * 0.60;

        double tasteRelevance = (trackContrib + artistContrib + albumContrib + styleContrib) * cfg.tasteWeight;

        double moodRelevance = context.moodTitle != null
                ? computeMoodScore(context.moodTitle, item) * cfg.moodWeight
                : 0.0;

        boolean hasNeighborhoodSignal = artistContrib > 0.0 || styleContrib > 0.0 || albumContrib > 0.0
                || "RADIO".equals(item.candidateSource) || "BROWSE".equals(item.candidateSource);
        double discoveryValue = (!isFamiliar && hasNeighborhoodSignal)
                ? 1.15 * cfg.discoveryWeight
                : 0.0;

        double baseSourceBonus = ("RADIO".equals(item.candidateSource) || "BROWSE".equals(item.candidateSource))
                ? 0.20 : ("HOME".equals(item.candidateSource) ? 0.10 : 0.0);
        double sessionBonus = 0.0;
        boolean sessionArtistMatch = false;
        boolean sessionRadioSeed = item.seedReason != null && item.seedReason.startsWith("session_radio:");
        boolean sessionSearchMatch = false;
        if (session != null && !session.isEmpty()
                && (item.videoId == null || !session.recentTrackIds.contains(item.videoId))) {
            if (artistKey != null && session.recentArtistIds.contains(artistKey)) {
                sessionArtistMatch = true;
                double recencyWeight = Math.max(0.25, session.artistRecencyWeight(artistKey));
                sessionBonus += 0.80 * recencyWeight;
            }
            if (sessionStyleMatch) {
                sessionBonus += 0.40;
            }
            if (sessionRadioSeed) {
                sessionBonus += 0.45;
            }
            if (!session.recentSearchQueries.isEmpty() && matchesSessionSearch(item, session)) {
                sessionSearchMatch = true;
                sessionBonus += 0.25;
            }
        }
        double contextRelevance = (baseSourceBonus + sessionBonus) * cfg.contextWeight;

        double freshness = (!isFamiliar && ("HOME".equals(item.candidateSource)
                || "EXPLORE".equals(item.candidateSource)
                || "BROWSE".equals(item.candidateSource)))
                ? 0.35 * cfg.freshnessWeight : 0.0;

        double controlledExploration = (!isFamiliar && artistPref == null
                && (styleContrib > 0.0 || "RADIO".equals(item.candidateSource) || "BROWSE".equals(item.candidateSource)))
                ? 0.55 * cfg.explorationWeight : 0.0;

        double negativeFeedbackPenalty = 0.0;
        if ((ti != null && ti.dislikeCount > 0)
                || (trackPref != null && (trackPref.dislikeSignals > 0 || trackPref.affinityScore < -0.5))) {
            negativeFeedbackPenalty += 8.0;
        }
        if (artistPref != null && (artistPref.dislikeSignals > 0 || artistPref.affinityScore < -0.5)) {
            negativeFeedbackPenalty += 5.0;
        }
        if (ti != null && ti.playCount >= 5 && ti.skipCount > ti.playCount) {
            negativeFeedbackPenalty += 1.5;
        }
        negativeFeedbackPenalty *= cfg.negativePenaltyWeight;

        double repetitionPenalty = 0.0;
        if (ti != null && ti.lastInteractionTimestamp > 0L) {
            long sinceMs = Math.max(0L, nowMs - ti.lastInteractionTimestamp);
            if (sinceMs < RECENT_COOLDOWN_MS) {
                repetitionPenalty += 2.5;
            } else if (sinceMs < DAY_COOLDOWN_MS) {
                repetitionPenalty += 0.75;
            }
            if (ti.playCount >= 3) {
                repetitionPenalty += Math.min(1.5, (ti.playCount - 2) * 0.35);
            }
        }
        if (recentImpressions != null && item.videoId != null) {
            Integer imps = recentImpressions.get(item.videoId);
            if (imps != null && imps >= 2) {
                repetitionPenalty += Math.min(3.0, (imps - 1) * 0.75);
            }
        }
        repetitionPenalty *= cfg.repetitionPenaltyWeight;

        double variantPenalty = (TitleNormalizer.isDerivativeVariant(item.title) && trackPref == null && !sessionStyleMatch)
                ? 0.45 * cfg.variantPenaltyWeight
                : 0.0;

        double totalScore = tasteRelevance
                + moodRelevance
                + discoveryValue
                + contextRelevance
                + freshness
                + controlledExploration
                - negativeFeedbackPenalty
                - repetitionPenalty
                - variantPenalty;

        double maxConf = Math.max(
                trackPref != null ? trackPref.confidence : 0.0,
                Math.max(artistPref != null ? artistPref.confidence : 0.0,
                        Math.max(albumPref != null ? albumPref.confidence : 0.0, styleConf)));

        String explanation = buildExplanation(
                trackContrib, artistContrib, albumContrib, styleContrib,
                contextRelevance + discoveryValue + freshness + controlledExploration,
                -(negativeFeedbackPenalty + repetitionPenalty + variantPenalty),
                totalScore);
        RankedCandidate ranked = new RankedCandidate(item, totalScore, maxConf, explanation);
        String reason = buildSelectionReason(
                tasteRelevance, moodRelevance, sessionArtistMatch, sessionStyleMatch,
                sessionRadioSeed, sessionSearchMatch, discoveryValue, controlledExploration,
                negativeFeedbackPenalty, repetitionPenalty);
        String metaSummary = "source=" + item.candidateSource
                + (item.seedReason != null ? ",seed=" + item.seedReason : "");
        traceDrafts.put(ranked, new GmieRecommendationTrace(
                item.videoId != null ? item.videoId : item.browseId,
                item.title,
                item.artist,
                item.candidateSource,
                context.surface.name(),
                metaSummary,
                round3(tasteRelevance),
                round3(moodRelevance),
                round3(contextRelevance),
                round3(discoveryValue),
                round3(freshness),
                round3(controlledExploration),
                round3(negativeFeedbackPenalty),
                round3(repetitionPenalty),
                round3(variantPenalty),
                round3(totalScore),
                round3(maxConf),
                0,
                reason));
        return ranked;
    }

    private static boolean matchesSessionSearch(
            @NonNull CandidateItem item,
            @NonNull SessionContext session) {
        if (item.seedReason != null && item.seedReason.startsWith("session_search:")) {
            return true;
        }
        String hay = ((item.title != null ? item.title : "") + " "
                + (item.artist != null ? item.artist : "") + " "
                + (item.subtitle != null ? item.subtitle : "")).toLowerCase(Locale.US);
        for (String q : session.recentSearchQueries) {
            if (q != null) {
                String norm = q.trim().toLowerCase(Locale.US);
                if (norm.length() >= 3 && hay.contains(norm)) {
                    return true;
                }
            }
        }
        return false;
    }

    @NonNull
    private static String buildSelectionReason(
            double tasteRelevance,
            double moodRelevance,
            boolean sessionArtistMatch,
            boolean sessionStyleMatch,
            boolean sessionRadioSeed,
            boolean sessionSearchMatch,
            double discoveryValue,
            double controlledExploration,
            double negativePenalty,
            double repetitionPenalty) {
        List<String> parts = new ArrayList<>();
        if (tasteRelevance > 0.3) parts.add("taste_affinity");
        if (moodRelevance > 0.3) parts.add("mood_match");
        if (sessionRadioSeed) parts.add("session_radio");
        if (sessionArtistMatch) parts.add("session_artist");
        if (sessionStyleMatch) parts.add("session_style");
        if (sessionSearchMatch) parts.add("search_intent");
        if (discoveryValue > 0.0) parts.add("discovery");
        if (controlledExploration > 0.0) parts.add("exploration");
        if (negativePenalty > 0.0) parts.add("neg_penalty");
        if (repetitionPenalty > 0.0) parts.add("rep_penalty");
        if (parts.isEmpty()) return "baseline";
        return String.join("+", parts);
    }

    public static double computeMoodScore(@Nullable String moodTitle, @NonNull CandidateItem item) {
        if (moodTitle == null || moodTitle.trim().isEmpty()) return 0.0;
        String mood = moodTitle.trim().toLowerCase(Locale.US);
        StringBuilder haystack = new StringBuilder();
        if (item.title != null) haystack.append(item.title.toLowerCase(Locale.US)).append(' ');
        if (item.subtitle != null) haystack.append(item.subtitle.toLowerCase(Locale.US)).append(' ');
        if (item.album != null) haystack.append(item.album.toLowerCase(Locale.US)).append(' ');
        if (item.artist != null) haystack.append(item.artist.toLowerCase(Locale.US)).append(' ');
        if ("MOOD".equals(item.candidateSource)) haystack.append("mood_catalog ");
        String text = haystack.toString();

        double bonus = "MOOD".equals(item.candidateSource) ? 0.55 : 0.0;
        String[] keywords = moodKeywordsFor(mood);
        int matches = 0;
        for (String kw : keywords) {
            if (!kw.isEmpty() && text.contains(kw)) matches++;
        }
        if (matches > 0) {
            bonus += Math.min(2.4, matches * 0.9);
        }
        if ((mood.contains("sleep") || mood.contains("relax") || mood.contains("sad") || mood.contains("focus"))
                && (text.contains("workout") || text.contains("gym") || text.contains("cardio") || text.contains("party"))) {
            bonus -= 1.2;
        } else if ((mood.contains("workout") || mood.contains("energize") || mood.contains("party") || mood.contains("commute"))
                && (text.contains("sleep") || text.contains("lullaby") || text.contains("meditation"))) {
            bonus -= 1.2;
        }
        return bonus;
    }

    @NonNull
    private static String[] moodKeywordsFor(@NonNull String mood) {
        if (mood.contains("relax") || mood.contains("chill")) {
            return new String[] {"relax", "chill", "calm", "acoustic", "lofi", "lo-fi", "ambient", "mellow", "soft", "breeze"};
        }
        if (mood.contains("workout") || mood.contains("gym")) {
            return new String[] {"workout", "gym", "cardio", "pump", "hype", "power", "run", "beast", "bass", "energy"};
        }
        if (mood.contains("energize") || mood.contains("party") || mood.contains("feel good")) {
            return new String[] {"energize", "energy", "upbeat", "dance", "party", "happy", "groove", "pop", "rock", "edm"};
        }
        if (mood.contains("commute") || mood.contains("drive")) {
            return new String[] {"commute", "drive", "night", "road", "cruise", "groove", "vibe", "highway", "flow"};
        }
        if (mood.contains("sad")) {
            return new String[] {"sad", "heartbreak", "lonely", "cry", "tears", "slowed", "ballad", "pain", "miss", "blue"};
        }
        if (mood.contains("focus") || mood.contains("study")) {
            return new String[] {"focus", "study", "instrumental", "ambient", "lofi", "lo-fi", "piano", "classical", "deep"};
        }
        if (mood.contains("sleep")) {
            return new String[] {"sleep", "rain", "ambient", "lullaby", "meditation", "calm", "night", "piano", "dream"};
        }
        if (mood.contains("romance") || mood.contains("love")) {
            return new String[] {"romance", "romantic", "love", "heart", "soul", "r&b", "kiss", "forever", "darling"};
        }
        return mood.split("\\s+");
    }

    /**
     * Multi-axis diversity pass: caps per-artist repetition, per-album repetition,
     * near-identical base-title variants (Slowed/Reverb/Sped Up), and excessive
     * familiar-track concentration in the top recommendation window.
     */
    @NonNull
    private static List<RankedCandidate> applyUnifiedDiversity(
            @NonNull List<RankedCandidate> sorted,
            @NonNull RankingConfig cfg,
            @NonNull Map<String, TastePreference> preferences,
            @NonNull Map<String, TrackInteraction> interactions) {
        List<RankedCandidate> result = new ArrayList<>(sorted.size());
        List<RankedCandidate> deferred = new ArrayList<>();
        Map<String, Integer> artistCounts = new HashMap<>();
        Map<String, Integer> albumCounts = new HashMap<>();
        Map<String, Integer> baseTitleCounts = new HashMap<>();
        int familiarInTop = 0;

        for (RankedCandidate rc : sorted) {
            boolean inTop = result.size() < cfg.topDiversityWindow;
            String artistKey = TasteFeatureExtractor.resolveArtistId(rc.item.artistId, rc.item.artist);
            String normArtist = artistKey != null ? artistKey.toLowerCase(Locale.US) : null;
            String albumKey = TasteFeatureExtractor.resolveAlbumId(rc.item.albumId, rc.item.album);
            String normAlbum = albumKey != null ? albumKey.toLowerCase(Locale.US) : null;
            String familyKey = TitleNormalizer.baseTrackFamilyKey(rc.item.title, rc.item.artistId, rc.item.artist);

            TrackInteraction ti = rc.item.videoId != null ? interactions.get(rc.item.videoId) : null;
            TastePreference tp = rc.item.videoId != null ? preferences.get(EntityType.TRACK + ":" + rc.item.videoId) : null;
            boolean isFamiliar = (ti != null && (ti.playCount > 0 || ti.likeCount > 0))
                    || (tp != null && (tp.playSignals > 0 || tp.likeSignals > 0 || tp.completionSignals > 0));

            int artistCount = normArtist != null ? artistCounts.getOrDefault(normArtist, 0) : 0;
            int artistCap = inTop ? cfg.maxPerArtistTopWindow : cfg.maxPerArtistOverall;
            int albumCount = normAlbum != null ? albumCounts.getOrDefault(normAlbum, 0) : 0;
            int baseCount = !familyKey.isEmpty() ? baseTitleCounts.getOrDefault(familyKey, 0) : 0;

            boolean artistBlocked = normArtist != null && artistCount >= artistCap;
            boolean albumBlocked = inTop && normAlbum != null && albumCount >= cfg.maxPerAlbumTopWindow;
            boolean variantBlocked = inTop && !familyKey.isEmpty() && baseCount >= cfg.maxPerBaseTitleWindow;
            boolean familiarBlocked = inTop && isFamiliar && familiarInTop >= cfg.maxFamiliarInTopWindow;

            if (!artistBlocked && !albumBlocked && !variantBlocked && !familiarBlocked) {
                if (normArtist != null) artistCounts.put(normArtist, artistCount + 1);
                if (normAlbum != null) albumCounts.put(normAlbum, albumCount + 1);
                if (!familyKey.isEmpty()) baseTitleCounts.put(familyKey, baseCount + 1);
                if (inTop && isFamiliar) familiarInTop++;
                result.add(rc);
            } else {
                deferred.add(rc);
            }
        }
        result.addAll(deferred);
        return result;
    }

    @NonNull
    private static String safeKey(@NonNull CandidateItem item) {
        String key = item.stableKey();
        return key != null ? key : "";
    }

    @NonNull
    private static String buildExplanation(
            double trackContrib,
            double artistContrib,
            double albumContrib,
            double styleContrib,
            double sourceBonus,
            double penalty,
            double total) {
        JSONObject obj = new JSONObject();
        try {
            obj.put("total", round3(total));
            if (trackContrib != 0.0) obj.put("track", round3(trackContrib));
            if (artistContrib != 0.0) obj.put("artist", round3(artistContrib));
            if (albumContrib != 0.0) obj.put("album", round3(albumContrib));
            if (styleContrib != 0.0) obj.put("style", round3(styleContrib));
            if (sourceBonus != 0.0) obj.put("source", round3(sourceBonus));
            if (penalty != 0.0) obj.put("penalty", round3(penalty));
        } catch (JSONException ignored) {
        }
        return obj.toString();
    }

    private static double round3(double v) {
        return Math.round(v * 1000.0) / 1000.0;
    }
}
