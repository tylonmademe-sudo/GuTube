package com.newtube.mobile.gmie;

import androidx.annotation.NonNull;

import com.newtube.mobile.gmie.UserTasteModel.ProfileSummary;
import com.newtube.mobile.gmie.UserTasteModel.TastePreference;

import java.util.List;
import java.util.Locale;

/**
 * Privacy-conscious diagnostics & explainability formatter for GMIE Phase 2.
 */
public final class TasteModelDiagnostics {
    private TasteModelDiagnostics() {
    }

    @NonNull
    public static String formatOneLineSummary(@NonNull ProfileSummary s) {
        return String.format(
                Locale.US,
                "acct=%s learned=%d entities(T=%d,A=%d,Al=%d,S=%d) neg=%d",
                redactAccount(s.accountKey),
                s.totalEventsLearned,
                s.trackCount,
                s.artistCount,
                s.albumCount,
                s.styleCount,
                s.negativePreferences.size());
    }

    @NonNull
    public static String formatDetailedReport(@NonNull ProfileSummary s) {
        StringBuilder sb = new StringBuilder();
        sb.append("GMIE Taste Profile [").append(redactAccount(s.accountKey)).append("]\n");
        sb.append("Events learned: ").append(s.totalEventsLearned)
                .append(" | Tracks=").append(s.trackCount)
                .append(", Artists=").append(s.artistCount)
                .append(", Albums=").append(s.albumCount)
                .append(", Styles=").append(s.styleCount).append('\n');

        appendSection(sb, "Top Artists", s.topArtists);
        appendSection(sb, "Top Styles", s.topStyles);
        appendSection(sb, "Top Albums", s.topAlbums);
        appendSection(sb, "Top Tracks", s.topTracks);
        appendSection(sb, "Negative Signals", s.negativePreferences);
        return sb.toString();
    }

    private static void appendSection(
            @NonNull StringBuilder sb,
            @NonNull String title,
            @NonNull List<TastePreference> items) {
        if (items.isEmpty()) return;
        sb.append(title).append(":\n");
        for (TastePreference p : items) {
            String label = p.displayName != null ? p.displayName : p.entityId;
            sb.append("  - ").append(label)
                    .append(" [aff=").append(round2(p.affinityScore))
                    .append(", conf=").append(round2(p.confidence))
                    .append(", ev=").append(p.evidenceCount)
                    .append(", horizon=").append(p.isRecentDominant() ? "recent" : "long_term")
                    .append("]\n");
        }
    }

    @NonNull
    private static String redactAccount(@NonNull String accountKey) {
        if (GmieModels.GUEST_ACCOUNT_KEY.equals(accountKey) || accountKey.length() <= 10) {
            return accountKey;
        }
        return accountKey.substring(0, 10) + "...";
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}
