package com.newtube.mobile.ui.meetune;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.Switch;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.liskovsoft.smartyoutubetv2.tv.R;
import com.newtube.mobile.gmie.GmieDatabaseHelper;
import com.newtube.mobile.gmie.GmieDiagnosticEvent;
import com.newtube.mobile.gmie.GmieDiagnosticsRepository;
import com.newtube.mobile.gmie.GmieDiagnosticsRepository.AdaptiveChipSnapshot;
import com.newtube.mobile.gmie.GmieDiagnosticsRepository.ChipDecisionRecord;
import com.newtube.mobile.gmie.GmieDiagnosticsRepository.PerformanceSnapshot;
import com.newtube.mobile.gmie.GmieObservability;
import com.newtube.mobile.gmie.GmieRecommendationTrace;
import com.newtube.mobile.gmie.MusicEventTracker;
import com.newtube.mobile.gmie.SessionContextProvider;
import com.newtube.mobile.gmie.SessionContextProvider.SearchIntentJourney;
import com.newtube.mobile.gmie.SessionContextProvider.SessionContext;
import com.newtube.mobile.gmie.TasteLearningEngine;
import com.newtube.mobile.gmie.TasteProfileRepository;
import com.newtube.mobile.gmie.UserTasteModel.ProfileSummary;
import com.newtube.mobile.gmie.UserTasteModel.TastePreference;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * On-device GMIE 3.3 Intelligence Control Center sheet displaying live engine state,
 * ON/OFF toggle, taste profile & search journeys, adaptive chip decisions, recommendation
 * traces, and diagnostic event stream.
 */
public final class GmieControlCenterSheet {
    private GmieControlCenterSheet() {
    }

    public static void show(
            @NonNull Activity activity,
            @Nullable Runnable onToggleChanged) {
        Dialog dialog = new Dialog(activity, android.R.style.Theme_DeviceDefault_NoActionBar_Fullscreen);
        View root = LayoutInflater.from(activity).inflate(R.layout.gmie_control_center, null);
        dialog.setContentView(root);
        if (dialog.getWindow() != null) {
            dialog.getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        }

        TextView statusView = root.findViewById(R.id.gmie_cc_status);
        Switch toggle = root.findViewById(R.id.gmie_cc_toggle);
        Button refreshBtn = root.findViewById(R.id.gmie_cc_refresh);
        Button clearBtn = root.findViewById(R.id.gmie_cc_clear);
        TextView perfView = root.findViewById(R.id.gmie_cc_perf);
        TextView tasteView = root.findViewById(R.id.gmie_cc_taste);
        TextView chipsView = root.findViewById(R.id.gmie_cc_chips);
        TextView tracesView = root.findViewById(R.id.gmie_cc_traces);
        TextView eventsView = root.findViewById(R.id.gmie_cc_events);

        Runnable render = () -> renderSnapshot(
                activity, statusView, toggle, perfView, tasteView, chipsView, tracesView, eventsView);

        toggle.setChecked(GmieObservability.isEnabled(activity));
        toggle.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (!buttonView.isPressed()) return;
            GmieObservability.setEnabled(activity, isChecked);
            if (onToggleChanged != null) {
                onToggleChanged.run();
            }
            render.run();
        });

        refreshBtn.setOnClickListener(v -> render.run());
        clearBtn.setOnClickListener(v -> {
            GmieDiagnosticsRepository.instance().clearDiagnostics();
            render.run();
        });

        render.run();
        dialog.show();
    }

    private static void renderSnapshot(
            @NonNull Activity activity,
            @NonNull TextView statusView,
            @NonNull Switch toggle,
            @NonNull TextView perfView,
            @NonNull TextView tasteView,
            @NonNull TextView chipsView,
            @NonNull TextView tracesView,
            @NonNull TextView eventsView) {
        GmieDiagnosticsRepository repo = GmieDiagnosticsRepository.instance();
        boolean enabled = GmieObservability.isEnabled(activity);
        if (toggle.isChecked() != enabled) {
            toggle.setChecked(enabled);
        }
        long tasteGen = TasteLearningEngine.instance(activity).getTasteGeneration();
        statusView.setText("Enabled: " + (enabled ? "ON" : "OFF")
                + " · State: " + repo.getEngineState().name()
                + " · Surface: " + repo.getActiveSurface()
                + " · TasteGen: " + tasteGen);

        PerformanceSnapshot perf = repo.getPerformanceSnapshot();
        perfView.setText(String.format(Locale.US,
                "Candidate: %d ms | Ranking: %d ms | Total: %d ms\n"
                        + "Cache Hits: %d | Misses: %d | Hit Rate: %.0f%%\n"
                        + "Stale Refreshes: %d | Deduped: %d | Source Failures: %d | Errors: %d",
                perf.lastCandidateDurationMs,
                perf.lastRankingDurationMs,
                perf.lastTotalLatencyMs,
                perf.cacheHits,
                perf.cacheMisses,
                perf.cacheHitRate() * 100.0,
                perf.cacheStaleRefreshes,
                perf.deduplicatedRequests,
                perf.candidateSourceFailures,
                perf.errorCount));

        chipsView.setText(formatChips(repo.getAdaptiveChipSnapshot()));
        tracesView.setText(formatTraces(repo.getRecentTraces()));
        eventsView.setText(formatEvents(repo.getRecentEvents(null)));

        // Load DB-backed taste & session summary asynchronously so UI never blocks.
        tasteView.setText("Loading profile & session context...");
        Context app = activity.getApplicationContext();
        MeeTune.WORKER.execute(() -> {
            String summaryText;
            try {
                String accountKey = MusicEventTracker.resolveAccountKey(app);
                SQLiteDatabase db = GmieDatabaseHelper.instance(app).getReadableDatabase();
                long nowMs = System.currentTimeMillis();
                ProfileSummary summary = TasteProfileRepository.getProfileSummary(db, accountKey, 5, nowMs);
                SessionContext session = SessionContextProvider.getSessionContext(db, accountKey, nowMs);
                summaryText = formatTasteAndSession(accountKey, summary, session);
            } catch (Throwable t) {
                summaryText = "Error loading taste profile: " + t.getMessage();
            }
            String finalText = summaryText;
            activity.runOnUiThread(() -> {
                if (!activity.isFinishing() && !activity.isDestroyed()) {
                    tasteView.setText(finalText);
                }
            });
        });
    }

    @NonNull
    static String formatTasteAndSession(
            @NonNull String accountKey,
            @NonNull ProfileSummary summary,
            @NonNull SessionContext session) {
        StringBuilder sb = new StringBuilder();
        sb.append("Account: ").append(accountKey.isEmpty() ? "guest" : accountKey).append('\n');
        sb.append("Top Artists: ");
        if (summary.topArtists.isEmpty()) {
            sb.append("(none)");
        } else {
            for (int i = 0; i < Math.min(4, summary.topArtists.size()); i++) {
                TastePreference p = summary.topArtists.get(i);
                if (i > 0) sb.append(", ");
                sb.append(p.displayName != null ? p.displayName : p.entityId)
                        .append(" (").append(String.format(Locale.US, "%.2f", p.affinityScore)).append(')');
            }
        }
        sb.append("\nTop Styles: ");
        if (summary.topStyles.isEmpty()) {
            sb.append("(none)");
        } else {
            for (int i = 0; i < Math.min(4, summary.topStyles.size()); i++) {
                TastePreference p = summary.topStyles.get(i);
                if (i > 0) sb.append(", ");
                sb.append(p.displayName != null ? p.displayName : p.entityId)
                        .append(" (").append(String.format(Locale.US, "%.2f", p.affinityScore)).append(')');
            }
        }
        sb.append("\nSession Positive Tracks: ").append(session.orderedPositiveTrackIds.size())
                .append(" | Artists: ").append(session.orderedArtistIds.size())
                .append(" | Search Journeys: ").append(session.searchJourneys.size());
        if (!session.searchJourneys.isEmpty()) {
            sb.append("\nSearch Journeys:");
            for (int i = 0; i < Math.min(3, session.searchJourneys.size()); i++) {
                SearchIntentJourney j = session.searchJourneys.get(i);
                sb.append("\n  • \"").append(j.query).append("\" -> ")
                        .append(j.selectedTrackId != null ? j.selectedTrackId : "unselected")
                        .append(j.meaningfulPlay ? " [played]" : " [browse/search]");
            }
        }
        return sb.toString();
    }

    @NonNull
    static String formatChips(@Nullable AdaptiveChipSnapshot snapshot) {
        if (snapshot == null) {
            return "No adaptive chip evaluation recorded yet.";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("Active: ").append(snapshot.activeAdaptiveChips.isEmpty()
                ? "(none)" : String.join(", ", snapshot.activeAdaptiveChips)).append('\n');
        sb.append("Reason: ").append(snapshot.summaryReason);
        for (ChipDecisionRecord d : snapshot.decisions) {
            sb.append("\n  • ").append(d.label)
                    .append(d.accepted ? " [PASS]" : " [REJECT]")
                    .append(" - ").append(d.reason);
        }
        return sb.toString();
    }

    @NonNull
    static String formatTraces(@NonNull List<GmieRecommendationTrace> traces) {
        if (traces.isEmpty()) {
            return "No recommendation traces recorded yet.";
        }
        StringBuilder sb = new StringBuilder();
        int limit = Math.min(12, traces.size());
        for (int i = 0; i < limit; i++) {
            GmieRecommendationTrace t = traces.get(i);
            if (i > 0) sb.append('\n');
            sb.append('#').append(t.finalRank).append(' ')
                    .append(t.title != null ? t.title : t.itemId)
                    .append(" — ").append(t.artist != null ? t.artist : "")
                    .append(String.format(Locale.US, " [score=%.2f conf=%.2f src=%s reason=%s]",
                            t.finalScore, t.confidence, t.candidateSource, t.selectionReason));
        }
        return sb.toString();
    }

    @NonNull
    static String formatEvents(@NonNull List<GmieDiagnosticEvent> events) {
        if (events.isEmpty()) {
            return "No diagnostic events recorded yet.";
        }
        SimpleDateFormat fmt = new SimpleDateFormat("HH:mm:ss", Locale.US);
        StringBuilder sb = new StringBuilder();
        int start = Math.max(0, events.size() - 20);
        for (int i = events.size() - 1; i >= start; i--) {
            GmieDiagnosticEvent e = events.get(i);
            if (sb.length() > 0) sb.append('\n');
            sb.append(fmt.format(new Date(e.timestampMs)))
                    .append(" [").append(e.outcome.name()).append("] ")
                    .append(e.name)
                    .append(" (").append(e.surface).append(") — ")
                    .append(e.explanation);
            if (e.durationMs > 0) {
                sb.append(" [").append(e.durationMs).append("ms]");
            }
        }
        return sb.toString();
    }
}
