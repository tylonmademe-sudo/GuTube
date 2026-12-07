package com.newtube.mobile.gmie;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.newtube.mobile.gmie.GmieDiagnosticEvent.Category;
import com.newtube.mobile.gmie.GmieDiagnosticEvent.Outcome;
import com.newtube.mobile.gmie.GmieDiagnosticsRepository.EngineState;

import java.util.UUID;

/**
 * Facade for GMIE 3.3 persistent ON/OFF lifecycle control and non-blocking event emission.
 */
public final class GmieObservability {
    private static final String PREFS_NAME = "meetune_gmie_prefs";
    private static final String KEY_GMIE_ENABLED = "gmie_enabled";

    private static volatile Boolean sEnabledCache;

    private GmieObservability() {
    }

    public static boolean isEnabled(@Nullable Context context) {
        Boolean cached = sEnabledCache;
        if (cached != null) return cached;
        if (context == null) return true;
        SharedPreferences prefs = context.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        boolean enabled = prefs.getBoolean(KEY_GMIE_ENABLED, true);
        sEnabledCache = enabled;
        return enabled;
    }

    public static void setEnabled(@NonNull Context context, boolean enabled) {
        sEnabledCache = enabled;
        context.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_GMIE_ENABLED, enabled)
                .apply();
        GmieDiagnosticsRepository repo = GmieDiagnosticsRepository.instance();
        if (enabled) {
            repo.setEngineState(EngineState.IDLE, null);
            emit(Category.ENGINE_LIFECYCLE, "ENGINE_STARTED", repo.getActiveSurface(),
                    null, null, 0L, Outcome.SUCCESS, "GMIE enabled by user", null);
        } else {
            repo.setEngineState(EngineState.DISABLED, null);
            emit(Category.ENGINE_LIFECYCLE, "ENGINE_DISABLED", repo.getActiveSurface(),
                    null, null, 0L, Outcome.SUCCESS, "GMIE disabled by user (user data preserved)", null);
        }
    }

    /** Test-only reset for cached enabled state between Robolectric runs. */
    public static void resetForTests(@Nullable Context context) {
        sEnabledCache = null;
        if (context != null) {
            context.getApplicationContext()
                    .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .clear()
                    .commit();
        }
        GmieDiagnosticsRepository.instance().setEngineState(EngineState.IDLE, "HOME");
        GmieDiagnosticsRepository.instance().clearDiagnostics();
    }

    public static void emit(
            @NonNull Category category,
            @NonNull String name,
            @NonNull String surface,
            @Nullable String requestId,
            @Nullable String contextSummary,
            long durationMs,
            @NonNull Outcome outcome,
            @NonNull String explanation,
            @Nullable String errorDetails) {
        GmieDiagnosticsRepository.instance().recordEvent(new GmieDiagnosticEvent(
                UUID.randomUUID().toString(),
                System.currentTimeMillis(),
                category,
                name,
                surface,
                requestId,
                contextSummary,
                durationMs,
                outcome,
                explanation,
                errorDetails));
    }
}
