package com.newtube.mobile.gmie;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Normalizes track titles to their canonical base song identity so near-identical
 * variants (Slowed, Slowed + Reverb, Sped Up, Nightcore, Instrumental, Remix, etc.)
 * can be capped in recommendation windows without losing core title information.
 */
public final class TitleNormalizer {
    private static final Pattern BRACKETED_VARIANT = Pattern.compile(
            "\\s*[\\(\\[\\{][^\\)\\]\\}]*(?:slowed|reverb|sped\\s*up|speed\\s*up|nightcore|instrumental|radio\\s*edit|remix|official\\s*(?:audio|video|lyric|music\\s*video)|lyrics?|visualizer|hd|4k|explicit|clean|remastered?)[^\\)\\]\\}]*[\\)\\]\\}]",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern TRAILING_VARIANT = Pattern.compile(
            "\\s*(?:-|–|\\|)\\s*(?:slowed(?:\\s*\\+?\\s*reverb)?|sped\\s*up|nightcore|instrumental|radio\\s*edit|remix|official\\s*(?:audio|video)|lyrics?)\\s*$",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern BARE_VARIANT_WORDS = Pattern.compile(
            "\\b(?:slowed\\s*\\+?\\s*reverb|slowed\\s+and\\s+reverb|slowed|reverb|sped\\s*up|nightcore|official\\s+audio|official\\s+video)\\b",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern MULTI_SPACE = Pattern.compile("\\s+");

    private TitleNormalizer() {
    }

    /**
     * Returns a normalized canonical base title suitable for variant grouping.
     * Falls back to the trimmed lowercase original title if stripping would empty it.
     */
    @NonNull
    public static String normalizeBaseTitle(@Nullable String title) {
        if (title == null) return "";
        String trimmed = title.trim();
        if (trimmed.isEmpty()) return "";

        String stripped = BRACKETED_VARIANT.matcher(trimmed).replaceAll("");
        stripped = TRAILING_VARIANT.matcher(stripped).replaceAll("");
        stripped = BARE_VARIANT_WORDS.matcher(stripped).replaceAll("");
        stripped = stripped.replaceAll("[\\-–|]+\\s*$", "").trim();
        stripped = MULTI_SPACE.matcher(stripped).replaceAll(" ").trim().toLowerCase(Locale.US);
        if (stripped.isEmpty()) {
            return MULTI_SPACE.matcher(trimmed).replaceAll(" ").trim().toLowerCase(Locale.US);
        }
        return stripped;
    }

    /**
     * Builds a composite base-title + artist key for deduplicating near-identical variants
     * of the same song across distinct {@code videoId}s.
     */
    @NonNull
    public static String baseTrackFamilyKey(@Nullable String title, @Nullable String artistId, @Nullable String artistName) {
        String base = normalizeBaseTitle(title);
        String artist = TasteFeatureExtractor.resolveArtistId(artistId, artistName);
        if (artist == null) {
            return base;
        }
        return base + "::" + artist.trim().toLowerCase(Locale.US);
    }

    /**
     * Returns {@code true} if the title explicitly carries a derivative audio-edit variant marker.
     */
    public static boolean isDerivativeVariant(@Nullable String title) {
        if (title == null || title.trim().isEmpty()) return false;
        String t = title.trim();
        return BRACKETED_VARIANT.matcher(t).find()
                || TRAILING_VARIANT.matcher(t).find()
                || BARE_VARIANT_WORDS.matcher(t).find();
    }
}
