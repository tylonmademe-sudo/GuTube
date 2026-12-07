package com.newtube.mobile.ui.meetune;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;

import androidx.annotation.Nullable;

import org.json.JSONArray;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Isolated local search history strictly for GuTube Music (MeeTune).
 * Never reads from or writes to main GuTube's SearchHistory / SearchServiceGates / LocalFeedManager.
 */
final class MeeTuneSearchHistory {
    private static final String PREFS = "meetune_search_history_prefs";
    private static final String KEY_RECENT = "music_recent_queries";
    private static final int MAX_ITEMS = 25;

    private static final java.util.concurrent.ExecutorService IO =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> new Thread(r, "meetune-search-history"));
    @Nullable private static List<String> sCached;

    private MeeTuneSearchHistory() {
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static synchronized List<String> getAll(Context context) {
        if (sCached != null) {
            return new ArrayList<>(sCached);
        }
        List<String> out = new ArrayList<>();
        String raw = prefs(context).getString(KEY_RECENT, null);
        if (TextUtils.isEmpty(raw)) {
            sCached = new ArrayList<>();
            return out;
        }
        try {
            JSONArray array = new JSONArray(raw);
            Set<String> seen = new HashSet<>();
            for (int i = 0; i < array.length() && out.size() < MAX_ITEMS; i++) {
                String value = array.optString(i, null);
                if (value == null) continue;
                String trimmed = value.trim();
                if (trimmed.isEmpty()) continue;
                String key = trimmed.toLowerCase(Locale.ROOT);
                if (seen.add(key)) {
                    out.add(trimmed);
                }
            }
        } catch (Exception ignored) {
        }
        sCached = new ArrayList<>(out);
        return out;
    }

    private static synchronized void saveAll(Context context, List<String> queries) {
        final List<String> snapshot = new ArrayList<>(queries);
        sCached = snapshot;
        final Context app = context.getApplicationContext();
        IO.execute(() -> {
            JSONArray array = new JSONArray();
            int count = Math.min(snapshot.size(), MAX_ITEMS);
            for (int i = 0; i < count; i++) {
                array.put(snapshot.get(i));
            }
            prefs(app).edit().putString(KEY_RECENT, array.toString()).apply();
        });
    }

    static synchronized void add(Context context, @Nullable String query) {
        if (query == null) return;
        String trimmed = query.trim();
        if (trimmed.isEmpty()) return;
        String target = trimmed.toLowerCase(Locale.ROOT);
        List<String> list = getAll(context);
        List<String> updated = new ArrayList<>(Math.min(list.size() + 1, MAX_ITEMS));
        updated.add(trimmed);
        for (String existing : list) {
            if (!existing.toLowerCase(Locale.ROOT).equals(target)) {
                updated.add(existing);
                if (updated.size() >= MAX_ITEMS) break;
            }
        }
        saveAll(context, updated);
    }

    static synchronized void remove(Context context, @Nullable String query) {
        if (query == null) return;
        String target = query.trim().toLowerCase(Locale.ROOT);
        if (target.isEmpty()) return;
        List<String> list = getAll(context);
        List<String> updated = new ArrayList<>(list.size());
        for (String existing : list) {
            if (!existing.toLowerCase(Locale.ROOT).equals(target)) {
                updated.add(existing);
            }
        }
        saveAll(context, updated);
    }

    static synchronized void clear(Context context) {
        prefs(context).edit().remove(KEY_RECENT).apply();
    }

    static boolean contains(Context context, @Nullable String query) {
        if (query == null) return false;
        String target = query.trim().toLowerCase(Locale.ROOT);
        if (target.isEmpty()) return false;
        for (String item : getAll(context)) {
            if (item.toLowerCase(Locale.ROOT).equals(target)) {
                return true;
            }
        }
        return false;
    }

    /**
     * When {@code query} is empty, returns ONLY local GuTube Music recent searches (newest first).
     * When typing, puts matching local music recent queries first, then live remote autocomplete
     * queries (which have already had remote historySuggestionRenderer entries stripped).
     */
    static List<String> merge(Context context, @Nullable List<String> remoteWords, @Nullable String query) {
        String q = query != null ? query.trim().toLowerCase(Locale.ROOT) : "";
        List<String> local = getAll(context);
        if (q.isEmpty()) {
            return local;
        }
        List<String> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String item : local) {
            String lower = item.toLowerCase(Locale.ROOT);
            if (lower.startsWith(q) && seen.add(lower)) {
                out.add(item);
            }
        }
        for (String item : local) {
            String lower = item.toLowerCase(Locale.ROOT);
            if (lower.contains(q) && seen.add(lower)) {
                out.add(item);
            }
        }
        if (remoteWords != null) {
            for (String word : remoteWords) {
                if (word == null) continue;
                String trimmed = word.trim();
                if (trimmed.isEmpty()) continue;
                String lower = trimmed.toLowerCase(Locale.ROOT);
                if (seen.add(lower)) {
                    out.add(trimmed);
                }
            }
        }
        return out;
    }
}
