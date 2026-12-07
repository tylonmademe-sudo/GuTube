package com.newtube.mobile.ui.meetune;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.newtube.mobile.gmie.GmieDiagnosticEvent.Category;
import com.newtube.mobile.gmie.GmieDiagnosticEvent.Outcome;
import com.newtube.mobile.gmie.GmieDiagnosticsRepository;
import com.newtube.mobile.gmie.GmieDiagnosticsRepository.AdaptiveChipSnapshot;
import com.newtube.mobile.gmie.GmieDiagnosticsRepository.ChipDecisionRecord;
import com.newtube.mobile.gmie.GmieObservability;
import com.newtube.mobile.gmie.SessionContextProvider.SessionContext;
import com.newtube.mobile.gmie.UserTasteModel.ProfileSummary;
import com.newtube.mobile.gmie.UserTasteModel.TastePreference;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Generates confidence- and evidence-gated adaptive discovery chips from learned
 * GMIE taste preferences without ever modifying or removing core mood chips.
 */
public final class AdaptiveDiscoveryChips {
    public static final String ADAPTIVE_PREFIX = "GMIE_ADAPTIVE:";
    static final double MIN_CONFIDENCE = 0.45;
    static final double MIN_AFFINITY = 1.20;
    static final int MIN_POSITIVE_SIGNALS = 3;
    static final int MAX_ADAPTIVE_CHIPS = 3;

    private AdaptiveDiscoveryChips() {
    }

    public static boolean isAdaptiveChip(@Nullable MusicApi.Item chip) {
        return chip != null && chip.browseId != null && chip.browseId.startsWith(ADAPTIVE_PREFIX);
    }

    public static final class ChipEvaluationResult {
        @NonNull public final List<MusicApi.Item> chips;
        @NonNull public final AdaptiveChipSnapshot snapshot;

        public ChipEvaluationResult(
                @NonNull List<MusicApi.Item> chips,
                @NonNull AdaptiveChipSnapshot snapshot) {
            this.chips = Collections.unmodifiableList(chips);
            this.snapshot = snapshot;
        }
    }

    /**
     * Returns up to {@link #MAX_ADAPTIVE_CHIPS} adaptive discovery chips backed by strong
     * multi-signal positive listening evidence. Search-only signals are never sufficient.
     */
    @NonNull
    public static List<MusicApi.Item> buildAdaptiveChips(
            @Nullable ProfileSummary summary,
            @Nullable List<MusicApi.Item> coreChips) {
        return evaluateChips(summary, null, coreChips).chips;
    }

    @NonNull
    public static ChipEvaluationResult evaluateChips(
            @Nullable ProfileSummary summary,
            @Nullable SessionContext session,
            @Nullable List<MusicApi.Item> coreChips) {
        List<MusicApi.Item> out = new ArrayList<>();
        List<ChipDecisionRecord> decisions = new ArrayList<>();
        List<String> coreNames = new ArrayList<>();
        Set<String> existingLabels = new HashSet<>();
        if (coreChips != null) {
            for (MusicApi.Item c : coreChips) {
                if (c != null && c.title != null) {
                    coreNames.add(c.title);
                    existingLabels.add(c.title.trim().toLowerCase(Locale.US));
                }
            }
        }

        if (summary != null) {
            for (TastePreference style : summary.topStyles) {
                if (!style.entityId.startsWith("style:") && !style.entityId.startsWith("mood:")) continue;
                String raw = style.displayName != null
                        ? style.displayName.trim()
                        : style.entityId.substring(style.entityId.indexOf(':') + 1).trim();
                if (raw.isEmpty()) continue;
                String label = "More " + capitalizeWords(raw);
                int posSignals = style.playSignals + style.completionSignals + style.likeSignals + style.saveSignals;
                if (out.size() >= MAX_ADAPTIVE_CHIPS) {
                    decisions.add(new ChipDecisionRecord(label, false,
                            style.confidence, style.affinityScore, posSignals, "Max adaptive chips reached"));
                    continue;
                }
                if (!passesThresholds(style)) {
                    decisions.add(new ChipDecisionRecord(label, false,
                            style.confidence, style.affinityScore, posSignals,
                            "Below thresholds (conf=" + round2(style.confidence) + ",aff=" + round2(style.affinityScore)
                                    + ",signals=" + posSignals + ")"));
                    continue;
                }
                if (existingLabels.add(label.toLowerCase(Locale.US))) {
                    out.add(createChip(label, raw));
                    decisions.add(new ChipDecisionRecord(label, true,
                            style.confidence, style.affinityScore, posSignals, "Qualified by profile style"));
                }
            }

            for (TastePreference artist : summary.topArtists) {
                if (artist.displayName == null) continue;
                String artistName = artist.displayName.trim();
                if (artistName.isEmpty()) continue;
                String label = "Similar to " + artistName;
                int posSignals = artist.playSignals + artist.completionSignals + artist.likeSignals + artist.saveSignals;
                if (out.size() >= MAX_ADAPTIVE_CHIPS) {
                    decisions.add(new ChipDecisionRecord(label, false,
                            artist.confidence, artist.affinityScore, posSignals, "Max adaptive chips reached"));
                    continue;
                }
                if (!passesThresholds(artist)) {
                    decisions.add(new ChipDecisionRecord(label, false,
                            artist.confidence, artist.affinityScore, posSignals,
                            "Below thresholds (conf=" + round2(artist.confidence) + ",aff=" + round2(artist.affinityScore)
                                    + ",signals=" + posSignals + ")"));
                    continue;
                }
                if (existingLabels.add(label.toLowerCase(Locale.US))) {
                    out.add(createChip(label, artistName + " mix"));
                    decisions.add(new ChipDecisionRecord(label, true,
                            artist.confidence, artist.affinityScore, posSignals, "Qualified by profile artist"));
                }
            }
        }

        // Session-backed chips: require >= 2 distinct positive tracks (never search-only or single-track repeats).
        if (session != null && out.size() < MAX_ADAPTIVE_CHIPS) {
            for (String artistId : session.orderedArtistIds) {
                if (out.size() >= MAX_ADAPTIVE_CHIPS) break;
                Set<String> tracks = session.positiveTracksByArtist.get(artistId);
                int distinctTracks = tracks != null ? tracks.size() : 0;
                String displayName = session.recentArtistNames.get(artistId);
                if (displayName == null || displayName.trim().isEmpty()) continue;
                String label = "Similar to " + displayName.trim();
                if (distinctTracks < 2) {
                    decisions.add(new ChipDecisionRecord(label, false,
                            0.0, 0.0, distinctTracks,
                            "Needs >=2 distinct positive tracks in session (has " + distinctTracks + ")"));
                    continue;
                }
                if (existingLabels.add(label.toLowerCase(Locale.US))) {
                    out.add(createChip(label, displayName.trim() + " mix"));
                    decisions.add(new ChipDecisionRecord(label, true,
                            0.60, 1.50, distinctTracks, "Unlocked by " + distinctTracks + " positive session tracks"));
                }
            }
            for (Map.Entry<String, Set<String>> entry : session.positiveTracksByStyle.entrySet()) {
                if (out.size() >= MAX_ADAPTIVE_CHIPS) break;
                String styleId = entry.getKey();
                if (!styleId.startsWith("style:") && !styleId.startsWith("mood:")) continue;
                int distinctTracks = entry.getValue() != null ? entry.getValue().size() : 0;
                String displayName = session.styleDisplayNames.get(styleId);
                String raw = displayName != null ? displayName.trim()
                        : styleId.substring(styleId.indexOf(':') + 1).trim();
                if (raw.isEmpty()) continue;
                String label = "More " + capitalizeWords(raw);
                if (distinctTracks < 2) {
                    decisions.add(new ChipDecisionRecord(label, false,
                            0.0, 0.0, distinctTracks,
                            "Needs >=2 distinct positive tracks for style (has " + distinctTracks + ")"));
                    continue;
                }
                if (existingLabels.add(label.toLowerCase(Locale.US))) {
                    out.add(createChip(label, raw));
                    decisions.add(new ChipDecisionRecord(label, true,
                            0.60, 1.40, distinctTracks, "Unlocked by " + distinctTracks + " positive style tracks"));
                }
            }
        }

        List<String> activeLabels = new ArrayList<>(out.size());
        for (MusicApi.Item c : out) {
            if (c.title != null) activeLabels.add(c.title);
        }
        AdaptiveChipSnapshot prev = GmieDiagnosticsRepository.instance().getAdaptiveChipSnapshot();
        boolean changed = prev == null || !prev.activeAdaptiveChips.equals(activeLabels);
        String summaryReason = out.isEmpty()
                ? "No adaptive chips met confidence/session thresholds"
                : "Active adaptive chips: " + String.join(", ", activeLabels);
        AdaptiveChipSnapshot snapshot = new AdaptiveChipSnapshot(
                coreNames, activeLabels, decisions, changed, summaryReason, System.currentTimeMillis());
        GmieDiagnosticsRepository.instance().setAdaptiveChipSnapshot(snapshot);
        GmieObservability.emit(Category.ADAPTIVE_CHIPS,
                changed ? "ADAPTIVE_CHIPS_UPDATED" : "ADAPTIVE_CHIPS_UNCHANGED",
                "HOME", null, "count=" + activeLabels.size() + ",decisions=" + decisions.size(),
                0L, Outcome.SUCCESS, summaryReason, null);
        return new ChipEvaluationResult(out, snapshot);
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    static boolean passesThresholds(@Nullable TastePreference pref) {
        if (pref == null) return false;
        if (pref.confidence < MIN_CONFIDENCE || pref.affinityScore < MIN_AFFINITY) return false;
        int positivePlaybackSignals = pref.playSignals + pref.completionSignals + pref.likeSignals + pref.saveSignals;
        return positivePlaybackSignals >= MIN_POSITIVE_SIGNALS;
    }

    @NonNull
    private static MusicApi.Item createChip(@NonNull String title, @NonNull String query) {
        MusicApi.Item item = new MusicApi.Item();
        item.kind = MusicApi.MOOD;
        item.title = title;
        item.browseId = ADAPTIVE_PREFIX + query;
        item.params = query;
        return item;
    }

    @NonNull
    private static String capitalizeWords(@NonNull String input) {
        String[] parts = input.trim().split("\\s+");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (parts[i].isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(Character.toUpperCase(parts[i].charAt(0)));
            if (parts[i].length() > 1) {
                sb.append(parts[i].substring(1));
            }
        }
        return sb.toString();
    }
}
