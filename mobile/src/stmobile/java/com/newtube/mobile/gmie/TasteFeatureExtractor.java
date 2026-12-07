package com.newtube.mobile.gmie;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.newtube.mobile.gmie.GmieModels.EventType;
import com.newtube.mobile.gmie.GmieModels.MusicEvent;
import com.newtube.mobile.gmie.GmieModels.Source;
import com.newtube.mobile.gmie.UserTasteModel.EntityRef;
import com.newtube.mobile.gmie.UserTasteModel.EntityType;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Extracts reliable Track, Artist, Album, and Style/Mood entities from Phase 1 events.
 *
 * <p>Metadata note: YouTube Music InnerTube track payloads in Phase 1 do not carry an explicit
 * genre field. Style/Mood entities are therefore extracted ONLY when reliable mood, format-type,
 * or explicit style descriptor tokens exist, never fabricated from missing fields.
 */
public final class TasteFeatureExtractor {
    private static final String[] STYLE_TOKENS = new String[]{
            "slowed", "reverb", "mashup", "remix", "sped up", "extended",
            "acoustic", "live", "lofi", "lo-fi", "instrumental", "phonk",
            "house", "techno", "nightcore", "unplugged", "ambient", "classical",
            "jazz", "hip hop", "rap", "rock", "pop", "synthwave"
    };

    private static final Pattern NON_ALNUM = Pattern.compile("[^a-z0-9\\s-]");

    private TasteFeatureExtractor() {
    }

    @NonNull
    public static List<EntityRef> extractEntities(
            @NonNull MusicEvent event,
            @Nullable String trackMusicVideoType,
            boolean isEarlySkip) {
        List<EntityRef> entities = new ArrayList<>(6);
        JSONObject meta = parseMeta(event.eventMetadata);

        if (event.trackId != null) {
            entities.add(new EntityRef(EntityType.TRACK, event.trackId, event.title, 1.00));
        }

        String artistEntityId = resolveArtistId(event.artistId, event.artistName);
        if (artistEntityId != null) {
            // Attenuate a single early skip on artist so one skipped track never destroys artist affinity.
            double artistWeight = (EventType.TRACK_SKIPPED.equals(event.eventType) && isEarlySkip) ? 0.50 : 0.80;
            entities.add(new EntityRef(
                    EntityType.ARTIST,
                    artistEntityId,
                    event.artistName != null ? event.artistName : event.artistId,
                    artistWeight));
        }

        String albumEntityId = resolveAlbumId(event.albumId, event.albumName);
        if (albumEntityId != null) {
            entities.add(new EntityRef(
                    EntityType.ALBUM,
                    albumEntityId,
                    event.albumName != null ? event.albumName : event.albumId,
                    0.70));
        }

        // Style/Mood entities (only when reliable metadata exists).
        Set<String> seenStyles = new LinkedHashSet<>();

        if (Source.MOOD.equals(event.source) && meta != null) {
            String moodLabel = GmieModels.emptyToNull(meta.optString("mood", null));
            if (moodLabel == null) {
                moodLabel = GmieModels.emptyToNull(meta.optString("browse_title", null));
            }
            if (moodLabel != null) {
                String styleId = "mood:" + moodLabel.toLowerCase(Locale.US).trim();
                if (seenStyles.add(styleId)) {
                    entities.add(new EntityRef(EntityType.STYLE, styleId, moodLabel, 0.65));
                }
            }
        }

        String mvType = GmieModels.emptyToNull(trackMusicVideoType);
        if (mvType != null) {
            String formatId = mapVideoTypeStyleId(mvType);
            String formatLabel = mapVideoTypeLabel(mvType);
            if (formatId != null && seenStyles.add(formatId)) {
                entities.add(new EntityRef(EntityType.STYLE, formatId, formatLabel, 0.35));
            }
        }

        extractStyleTokens(event.title, seenStyles, entities);
        extractStyleTokens(event.albumName, seenStyles, entities);
        if (EventType.SEARCH_RESULT_SELECTED.equals(event.eventType)) {
            extractStyleTokens(event.searchQuery, seenStyles, entities);
        }

        return entities;
    }

    /**
     * Lightweight style-only extraction for candidate ranking without allocating a {@link MusicEvent}.
     */
    @NonNull
    public static List<EntityRef> extractStyleRefs(
            @Nullable String title,
            @Nullable String albumName,
            @Nullable String trackMusicVideoType) {
        List<EntityRef> styles = new ArrayList<>(4);
        Set<String> seenStyles = new LinkedHashSet<>();

        String mvType = GmieModels.emptyToNull(trackMusicVideoType);
        if (mvType != null) {
            String formatId = mapVideoTypeStyleId(mvType);
            String formatLabel = mapVideoTypeLabel(mvType);
            if (formatId != null && seenStyles.add(formatId)) {
                styles.add(new EntityRef(EntityType.STYLE, formatId, formatLabel, 0.35));
            }
        }

        extractStyleTokens(title, seenStyles, styles);
        extractStyleTokens(albumName, seenStyles, styles);
        return styles;
    }

    @Nullable
    public static String resolveArtistId(@Nullable String artistId, @Nullable String artistName) {
        String id = GmieModels.emptyToNull(artistId);
        if (id != null) {
            return id;
        }
        String name = GmieModels.emptyToNull(artistName);
        if (name != null) {
            return "name:" + name.toLowerCase(Locale.US);
        }
        return null;
    }

    @Nullable
    public static String resolveAlbumId(@Nullable String albumId, @Nullable String albumName) {
        String id = GmieModels.emptyToNull(albumId);
        if (id != null) {
            return id;
        }
        String name = GmieModels.emptyToNull(albumName);
        if (name != null) {
            return "name:" + name.toLowerCase(Locale.US);
        }
        return null;
    }

    @Nullable
    public static JSONObject parseMeta(@Nullable String metadataJson) {
        if (metadataJson == null || metadataJson.trim().isEmpty()) {
            return null;
        }
        try {
            return new JSONObject(metadataJson);
        } catch (JSONException ignored) {
            return null;
        }
    }

    private static void extractStyleTokens(
            @Nullable String rawText,
            @NonNull Set<String> seenStyles,
            @NonNull List<EntityRef> out) {
        String text = GmieModels.emptyToNull(rawText);
        if (text == null) {
            return;
        }
        String normalized = " " + NON_ALNUM.matcher(text.toLowerCase(Locale.US)).replaceAll(" ").replaceAll("\\s+", " ").trim() + " ";
        for (String token : STYLE_TOKENS) {
            String canonical = "lo-fi".equals(token) ? "lofi" : token;
            if (normalized.contains(" " + token + " ")) {
                String styleId = "style:" + canonical;
                if (seenStyles.add(styleId)) {
                    out.add(new EntityRef(EntityType.STYLE, styleId, capitalize(canonical), 0.55));
                }
            }
        }
    }

    @Nullable
    private static String mapVideoTypeStyleId(@NonNull String mvType) {
        switch (mvType) {
            case "MUSIC_VIDEO_TYPE_ATV":
                return "format:official_audio";
            case "MUSIC_VIDEO_TYPE_OMV":
                return "format:music_video";
            case "MUSIC_VIDEO_TYPE_UGC":
                return "format:ugc_or_remix";
            default:
                return null;
        }
    }

    @Nullable
    private static String mapVideoTypeLabel(@NonNull String mvType) {
        switch (mvType) {
            case "MUSIC_VIDEO_TYPE_ATV":
                return "Official Audio";
            case "MUSIC_VIDEO_TYPE_OMV":
                return "Music Video";
            case "MUSIC_VIDEO_TYPE_UGC":
                return "UGC / Remix";
            default:
                return null;
        }
    }

    private static String capitalize(@NonNull String s) {
        if (s.isEmpty()) return s;
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }
}
