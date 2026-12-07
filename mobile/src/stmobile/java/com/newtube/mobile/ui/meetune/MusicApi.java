package com.newtube.mobile.ui.meetune;

import android.content.Context;
import android.util.Log;

import androidx.annotation.Nullable;

import com.liskovsoft.googlecommon.common.locale.LocaleManager;
import com.liskovsoft.youtubeapi.web.CookieStore;
import com.liskovsoft.youtubeapi.web.WebSession;
import com.liskovsoft.smartyoutubetv2.tv.BuildConfig;
import com.newtube.mobile.ui.signin.WebSignInState;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.TimeUnit;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * MEETUNE: YouTube Music's own InnerTube (client WEB_REMIX at music.youtube.com). Signed out it
 * answers as a visitor; with MeeTube's web sign-in it sends the same .youtube.com cookies with the
 * music origin's SAPISIDHASH, so Home, Library and the mixes are the account's. Blocking: call from
 * a worker ({@link MeeTune#run}).
 */
final class MusicApi {
    static final String ORIGIN = "https://music.youtube.com";
    private static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";
    private static final MediaType JSON = MediaType.parse("application/json; charset=utf-8");
    // Its own client: the shared one's interceptors add the TV account to youtube.com calls.
    private static final OkHttpClient CLIENT = new OkHttpClient.Builder()
            .callTimeout(20, TimeUnit.SECONDS).build();

    static final int SONG = 0;
    static final int CARD = 1;
    static final int MOOD = 2;

    /** Search's filters, as YouTube Music's chips: All, Songs, Videos, Albums, Artists, Playlists. */
    static final String[] FILTERS = {null, "EgWKAQIIAWoMEA4QChADEAQQCRAF", "EgWKAQIQAWoMEA4QChADEAQQCRAF",
            "EgWKAQIYAWoMEA4QChADEAQQCRAF", "EgWKAQIgAWoMEA4QChADEAQQCRAF", "EgWKAQIoAWoMEA4QChADEAQQCRAF"};

    static final class Item {
        String title;
        /** Marked explicit (the E before its name). */
        boolean explicit;
        String subtitle;
        String art;
        String videoId;
        String playlistId;
        String browseId;
        String params;
        int kind;
        int color;
        boolean round;
        /** A drawable drawn on its own cover when it has no art (MeeTune's Downloads); 0 for none. */
        int icon;
        /** A song's length ("2:28"); numeric length in ms (0 when unavailable); track number (0: none). */
        String duration;
        long durationMs;
        int number;
        /** A page head's artist line, its "Album • 2026 • 17 songs • 37 minutes", and what saves it. */
        String artist;
        String meta;
        String saveId;
        boolean saved;
        boolean subscribed;
        /** The album and artist links (primary artistId kept for compatibility; artistIds holds all linked artists). */
        String album;
        String albumId;
        String artistId;
        final List<String> artistIds = new ArrayList<>();
        final List<String> artistNames = new ArrayList<>();
        /** YouTube Music type e.g. MUSIC_VIDEO_TYPE_ATV, MUSIC_VIDEO_TYPE_OMV, MUSIC_VIDEO_TYPE_UGC. */
        String musicVideoType;
        /** Browse page type e.g. MUSIC_PAGE_TYPE_ALBUM, MUSIC_PAGE_TYPE_PODCAST_SHOW_DETAIL_PAGE. */
        String pageType;
        /** A download still coming (MeeTune's Downloads): how far, 0..100, and how fast; -1 for none. */
        int downloadPercent = -1;
        String downloadSpeed;
        /** Transient GMIE attribution metadata for genuinely presented recommendations. */
        @Nullable String gmieRecId;
        @Nullable String gmieRecSource;
        @Nullable String gmieShelfTitle;
        int gmieRank;
        double gmieScore;

        boolean playable() {
            return videoId != null;
        }
    }

    static final class Shelf {
        String title;
        final List<Item> items = new ArrayList<>();
        String moreBrowseId;
        String moreParams;
        /** Album/playlist/artist header: one big item over the tracks. */
        boolean header;
        /** Search's top result: its first item big, with Play and Playlist. */
        boolean top;
        /** Home's "Listen again" (its header carries the listener's name above the title). */
        boolean dial;
        /** Explicit song-based Hero Music Carousel shelf (placed directly under mood chips). */
        boolean hero;

        boolean allSongs() {
            for (Item item : items) {
                if (item.kind != SONG) return false;
            }
            return !items.isEmpty();
        }

        boolean allMoods() {
            for (Item item : items) {
                if (item.kind != MOOD) return false;
            }
            return !items.isEmpty();
        }
    }

    private MusicApi() {
    }

    /** Pages fetched in the last few minutes (albums, artists, playlists, Explore), opened again at once. */
    static final java.util.Map<String, Object[]> PAGES = new java.util.concurrent.ConcurrentHashMap<>();
    private static final long PAGE_TTL_MS = 10 * 60_000;

    /** Releases cached browse JSON responses under memory pressure. */
    public static void trimMemory() {
        PAGES.clear();
    }

    /** Clears any cached browse responses for {@code browseId} across params and accounts. */
    static void invalidatePage(@Nullable String browseId) {
        if (browseId == null || browseId.isEmpty()) return;
        String prefix = browseId + "|";
        PAGES.keySet().removeIf(k -> k.startsWith(prefix));
    }

    /** The account's own pages change with every like or save: never from memory. */
    private static boolean keep(String browseId) {
        return !browseId.startsWith("FEmusic_library") && !browseId.startsWith("FEmusic_liked")
                && !browseId.startsWith("FEmusic_history") && !"VLLM".equals(browseId) && !"FEmusic_home".equals(browseId);
    }

    static List<Shelf> browse(Context context, String browseId, @Nullable String params) throws Exception {
        JSONObject body = new JSONObject().put("browseId", browseId);
        if (params != null) body.put("params", params);
        String key = browseId + "|" + params + "|" + MeeTune.account(context);
        Object[] kept = keep(browseId) ? PAGES.get(key) : null;
        JSONObject response;
        if (kept != null && System.currentTimeMillis() - (Long) kept[0] < PAGE_TTL_MS) {
            response = (JSONObject) kept[1];
        } else {
            response = post(context, "browse", body);
            if (browseId.startsWith("VL")) restOfPlaylist(context, response);
            if (keep(browseId)) PAGES.put(key, new Object[] {System.currentTimeMillis(), response});
        }
        List<Shelf> shelves = new ArrayList<>();
        Shelf header = header(response);
        if (header != null) {
            Item head = header.items.get(0);
            if (head.saveId == null && browseId.startsWith("VL") && !"VLLM".equals(browseId)) {
                head.saveId = browseId.substring(2);
            }
            shelves.add(header);
        }
        walk(response.opt("contents"), shelves);
        return shelves;
    }

    /**
     * A playlist comes 100 tracks at a time, the last row a continuation (issue #308): fetches the rest into the
     * first page's shelf, so the list, its search and Play all see every track.
     */
    private static void restOfPlaylist(Context context, JSONObject response) throws Exception {
        JSONObject shelf = find(response.opt("contents"), "musicPlaylistShelfRenderer");
        JSONArray tracks = shelf != null ? shelf.optJSONArray("contents") : null;
        for (int page = 0; tracks != null && page < 50; page++) { // ponytail: 5000-track cap, page lazily if that bites
            JSONObject last = tracks.length() > 0 ? tracks.optJSONObject(tracks.length() - 1) : null;
            JSONObject command = obj(last, "continuationItemRenderer", "continuationEndpoint", "continuationCommand");
            String token = command != null ? command.optString("token", null) : null;
            if (token == null) return;
            tracks.remove(tracks.length() - 1);
            JSONObject more = find(post(context, "browse", new JSONObject().put("continuation", token))
                    .opt("onResponseReceivedActions"), "appendContinuationItemsAction");
            JSONArray items = more != null ? more.optJSONArray("continuationItems") : null;
            for (int i = 0; items != null && i < items.length(); i++) tracks.put(items.opt(i));
            if (items == null) return;
        }
    }

    /** One page of YouTube Music's Home: it sends a few shelves at a time, then more on scroll (issue #304). */
    static final class HomePage {
        final List<Shelf> shelves = new ArrayList<>();
        /** The top chips (Podcasts, Relax, Feel good...): a title and the Home {@code params} it filters by. */
        final List<Item> chips = new ArrayList<>();
        @Nullable
        String next;
    }

    /** Home's first page ({@code token} null; {@code params}: a chip's filter), or the page after {@code token}. */
    static HomePage home(Context context, @Nullable String params, @Nullable String token) throws Exception {
        return home(context, params, token, params != null);
    }

    static HomePage home(Context context, @Nullable String params, @Nullable String token, boolean moodMode) throws Exception {
        JSONObject response;
        if (token == null) {
            JSONObject body = new JSONObject().put("browseId", "FEmusic_home");
            if (params != null) body.put("params", params);
            response = post(context, "browse", body);
        } else {
            String t = java.net.URLEncoder.encode(token, "UTF-8");
            response = post(context, "browse?ctoken=" + t + "&continuation=" + t + "&type=next", new JSONObject());
        }
        HomePage page = new HomePage();
        walk(response.opt(token == null ? "contents" : "continuationContents"), page.shelves);
        JSONObject list = find(response, "sectionListRenderer", "sectionListContinuation");
        JSONArray more = list != null ? list.optJSONArray("continuations") : null;
        JSONObject next = obj(more != null ? more.optJSONObject(0) : null, "nextContinuationData");
        page.next = next != null ? next.optString("continuation", null) : null;
        JSONObject cloud = token == null ? find(response.optJSONObject("contents"), "chipCloudRenderer") : null;
        JSONArray chips = cloud != null ? cloud.optJSONArray("chips") : null;
        for (int i = 0; chips != null && i < chips.length(); i++) {
            JSONObject chip = obj(chips.optJSONObject(i), "chipCloudChipRenderer");
            JSONObject browse = obj(chip, "navigationEndpoint", "browseEndpoint");
            Item item = new Item();
            item.title = text(chip != null ? chip.opt("text") : null);
            item.params = browse != null ? browse.optString("params", null) : null;
            if (item.title != null && item.params != null) page.chips.add(item);
        }
        if (!moodMode) {
            filterMusicOnlyShelves(page.shelves, true);
        } else {
            stripDisallowedPlaylistsOnly(page.shelves);
        }
        if (BuildConfig.DEBUG) {
            Log.d("MeeTune_Mood", "home mood=" + moodMode + " token=" + (token != null)
                    + " shelves=" + page.shelves.size() + " next=" + (page.next != null));
        }
        return page;
    }

    /** The first object under {@code node} held by one of {@code keys}, at any depth. */
    @Nullable
    private static JSONObject find(@Nullable Object node, String... keys) {
        if (node instanceof JSONArray) {
            for (int i = 0; i < ((JSONArray) node).length(); i++) {
                JSONObject hit = find(((JSONArray) node).opt(i), keys);
                if (hit != null) return hit;
            }
        } else if (node instanceof JSONObject) {
            JSONObject o = (JSONObject) node;
            for (String key : keys) {
                if (o.optJSONObject(key) != null) return o.optJSONObject(key);
            }
            Iterator<String> it = o.keys();
            while (it.hasNext()) {
                JSONObject hit = find(o.opt(it.next()), keys);
                if (hit != null) return hit;
            }
        }
        return null;
    }

    static List<Shelf> search(Context context, String query, @Nullable String filter) throws Exception {
        List<Shelf> shelves = new ArrayList<>();
        JSONObject body = new JSONObject().put("query", query);
        if (filter != null) body.put("params", filter);
        walk(post(context, "search", body).opt("contents"), shelves);
        filterMusicOnlyShelves(shelves, true);
        return shelves;
    }

    /** What music.youtube.com suggests as {@code input} is typed: words to search, then songs, albums and artists. */
    static final class Suggestions {
        final List<String> words = new ArrayList<>();
        final Shelf songs = new Shelf();
    }

    /** Live autocomplete query suggestions & music items; remote account history rows are stripped. */
    static Suggestions suggestions(Context context, String input) throws Exception {
        Suggestions out = new Suggestions();
        JSONArray sections = post(context, "music/get_search_suggestions", new JSONObject().put("input", input))
                .optJSONArray("contents");
        for (int i = 0; sections != null && i < sections.length(); i++) {
            Object rows = path(sections.optJSONObject(i), "searchSuggestionsSectionRenderer", "contents");
            for (int j = 0; rows instanceof JSONArray && j < ((JSONArray) rows).length(); j++) {
                JSONObject wrapper = ((JSONArray) rows).optJSONObject(j);
                if (wrapper != null && wrapper.has("historySuggestionRenderer")) continue;
                JSONObject row = wrapper != null ? wrapper.optJSONObject("searchSuggestionRenderer") : null;
                String text = row != null ? text(row.opt("suggestion")) : null;
                if (text != null && !text.isEmpty()) out.words.add(text);
                Item item = row == null ? item(wrapper) : null;
                if (item != null && !isNonMusicItem(item)) out.songs.items.add(item);
            }
        }
        return out;
    }

    static boolean isDisallowedPlaylistOrBrowseId(@Nullable String id) {
        if (id == null) return false;
        String u = id.trim().toUpperCase(Locale.ROOT);
        return "WL".equals(u) || "VLWL".equals(u) || "LL".equals(u) || "VLLL".equals(u)
                || u.contains("PODCAST") || u.startsWith("MPSP");
    }

    static boolean isWatchLaterOrLikedVideos(@Nullable Item item) {
        if (item == null) return false;
        if (isDisallowedPlaylistOrBrowseId(item.browseId)
                || isDisallowedPlaylistOrBrowseId(item.playlistId)
                || isDisallowedPlaylistOrBrowseId(item.saveId)) {
            return true;
        }
        String t = item.title != null ? item.title.trim().toLowerCase(Locale.ROOT) : "";
        return "watch later".equals(t) || "liked videos".equals(t);
    }

    static boolean isNonMusicItem(@Nullable Item item) {
        if (item == null) return true;
        if (isWatchLaterOrLikedVideos(item)) return true;
        if (item.pageType != null && (item.pageType.contains("PODCAST") || item.pageType.contains("NON_MUSIC"))) {
            return true;
        }
        if (item.musicVideoType != null) {
            if ("MUSIC_VIDEO_TYPE_UGC".equals(item.musicVideoType)
                    || "MUSIC_VIDEO_TYPE_PODCAST_EPISODE".equals(item.musicVideoType)) {
                return true;
            }
            if ("MUSIC_VIDEO_TYPE_ATV".equals(item.musicVideoType)
                    || "MUSIC_VIDEO_TYPE_OMV".equals(item.musicVideoType)
                    || "MUSIC_VIDEO_TYPE_PRIVATELY_OWNED_TRACK".equals(item.musicVideoType)) {
                return false;
            }
        }
        if (item.playable() && item.subtitle != null) {
            String sub = item.subtitle.trim().toLowerCase(Locale.ROOT);
            if ("video".equals(sub) || sub.startsWith("video •")
                    || sub.startsWith("episode •") || sub.startsWith("podcast •")) {
                return true;
            }
        }
        return false;
    }

    static boolean isDisallowedShelf(@Nullable Shelf shelf, boolean stripVideosShelf) {
        if (shelf == null) return true;
        if (isDisallowedPlaylistOrBrowseId(shelf.moreBrowseId)) return true;
        String t = shelf.title != null ? shelf.title.trim().toLowerCase(Locale.ROOT) : "";
        if ("watch later".equals(t) || "liked videos".equals(t)
                || "podcasts".equals(t) || "episodes".equals(t)) {
            return true;
        }
        return stripVideosShelf && "videos".equals(t);
    }

    static void filterMusicOnlyShelves(@Nullable List<Shelf> shelves, boolean stripVideosShelf) {
        if (shelves == null) return;
        for (Iterator<Shelf> it = shelves.iterator(); it.hasNext(); ) {
            Shelf shelf = it.next();
            if (isDisallowedShelf(shelf, stripVideosShelf)) {
                it.remove();
                continue;
            }
            for (Iterator<Item> itemIt = shelf.items.iterator(); itemIt.hasNext(); ) {
                if (isNonMusicItem(itemIt.next())) {
                    itemIt.remove();
                }
            }
            if (shelf.items.isEmpty()) {
                it.remove();
            }
        }
    }

    private static void stripDisallowedPlaylistsOnly(@Nullable List<Shelf> shelves) {
        if (shelves == null) return;
        for (Iterator<Shelf> it = shelves.iterator(); it.hasNext(); ) {
            Shelf shelf = it.next();
            for (Iterator<Item> itemIt = shelf.items.iterator(); itemIt.hasNext(); ) {
                if (isWatchLaterOrLikedVideos(itemIt.next())) {
                    itemIt.remove();
                }
            }
            if (shelf.items.isEmpty()) {
                it.remove();
            }
        }
    }

    static boolean hasWebSession(Context context) {
        return WebSignInState.isSignedIn(context) && WebSession.getCookieStore() != null;
    }

    static boolean signedIn(Context context) {
        return MeeTune.signedIn(context);
    }

    /** Saves a playlist or album to the library (a like), or takes it out. */
    static boolean save(Context context, String playlistId, boolean save) throws Exception {
        post(context, save ? "like/like" : "like/removelike",
                new JSONObject().put("target", new JSONObject().put("playlistId", playlistId)));
        invalidatePage(playlistId);
        if (!playlistId.startsWith("VL")) invalidatePage("VL" + playlistId);
        return save;
    }

    /** Deletes a playlist the account made. Someone else's playlist is refused (an HTTP error throws). */
    static void deletePlaylist(Context context, String playlistId) throws Exception {
        post(context, "playlist/delete", new JSONObject().put("playlistId", playlistId));
        invalidatePage("VL" + playlistId);
        invalidatePage(playlistId);
    }

    /** Renames a playlist the account made; throws when YouTube Music refuses it. */
    static void renamePlaylist(Context context, String playlistId, String name) throws Exception {
        JSONObject result = post(context, "browse/edit_playlist", new JSONObject().put("playlistId", playlistId)
                .put("actions", new JSONArray().put(new JSONObject()
                        .put("action", "ACTION_SET_PLAYLIST_NAME").put("playlistName", name))));
        String status = result.optString("status", "STATUS_SUCCEEDED");
        if (!"STATUS_SUCCEEDED".equals(status)) throw new IOException("YouTube Music: " + status);
        invalidatePage("VL" + playlistId);
        invalidatePage(playlistId);
    }

    /**
     * The queue YouTube Music builds around a song, the song first: each with its square art, title,
     * artist and album links. {@code playlistId} (a radio's RDAMVM..., an album's) gives that queue.
     */
    static List<Item> radio(Context context, String videoId, @Nullable String playlistId) throws Exception {
        JSONObject body = new JSONObject().put("videoId", videoId).put("isAudioOnly", true);
        if (playlistId != null) body.put("playlistId", playlistId);
        List<JSONObject> panels = new java.util.ArrayList<>();
        panels(post(context, "next", body), panels, 0);
        List<Item> out = new java.util.ArrayList<>();
        for (JSONObject renderer : panels) {
            Item item = new Item();
            item.videoId = renderer.optString("videoId", null);
            item.title = text(renderer.opt("title"));
            item.subtitle = text(renderer.opt("longBylineText"));
            item.art = thumb(renderer);
            item.playlistId = playlistId;
            item.duration = text(renderer.opt("lengthText"));
            item.durationMs = parseDurationMs(item.duration != null ? item.duration : lastTime(item.subtitle));
            Object mvt = path(renderer, "navigationEndpoint", "watchEndpoint",
                    "watchEndpointMusicSupportedConfigs", "watchEndpointMusicConfig", "musicVideoType");
            if (mvt instanceof String) {
                item.musicVideoType = (String) mvt;
            }
            links(item, renderer.opt("longBylineText"));
            if (item.artistId != null) item.artist = artists(renderer.opt("longBylineText"));
            if (item.videoId != null && item.title != null) out.add(item);
        }
        return out;
    }

    /** Whether the signed-in account likes the song: its like button in YouTube Music's player page. */
    static boolean liked(Context context, String videoId) throws Exception {
        String raw = post(context, "next", new JSONObject().put("videoId", videoId).put("isAudioOnly", true)).toString();
        String key = "\"likeButtonRenderer\"";
        for (int at = raw.indexOf(key); at >= 0; at = raw.indexOf(key, at + 1)) {
            String near = raw.substring(at, Math.min(raw.length(), at + 800));
            if (near.contains("\"videoId\":\"" + videoId + "\"")) return near.contains("\"likeStatus\":\"LIKE\"");
        }
        return false;
    }

    /**
     * The song's official music video (itself when it is one), from its twins in YouTube Music's player
     * page; null when it has none. Only what YouTube Music calls official (MUSIC_VIDEO_TYPE_OMV): a
     * user upload or a live stage take paired with the song is no canvas.
     */
    @Nullable
    static String musicVideo(Context context, String videoId) throws Exception {
        JSONObject next = post(context, "next", new JSONObject().put("videoId", videoId).put("isAudioOnly", true));
        List<JSONObject> found = new ArrayList<>();
        collect(next, "playlistPanelVideoWrapperRenderer", found, 0);
        for (JSONObject twins : found) {
            List<JSONObject> both = new ArrayList<>();
            JSONObject song = obj(twins, "primaryRenderer", "playlistPanelVideoRenderer");
            if (song != null) both.add(song);
            JSONArray counterparts = twins.optJSONArray("counterpart");
            for (int i = 0; counterparts != null && i < counterparts.length(); i++) {
                JSONObject twin = obj(counterparts.optJSONObject(i), "counterpartRenderer", "playlistPanelVideoRenderer");
                if (twin != null) both.add(twin);
            }
            boolean ours = false;
            for (JSONObject r : both) ours |= videoId.equals(r.optString("videoId"));
            if (!ours) continue;
            for (JSONObject r : both) if (official(r)) return r.optString("videoId", null);
            return null;
        }
        found.clear();
        collect(next, "playlistPanelVideoRenderer", found, 0); // no twin: the song itself may be the video
        for (JSONObject r : found) if (videoId.equals(r.optString("videoId")) && official(r)) return videoId;
        return null;
    }

    /**
     * The YouTube Music song that is this track (an import's): the same title, one of its artists, and
     * within 5 s of its length when both are known; null when no result is sure. Spotify's "Song - Remastered
     * 2011" is matched as "Song".
     */
    @Nullable
    static Item findSong(Context context, String title, List<String> artists, long durationMs) throws Exception {
        String plain = title.replaceFirst("\\s+-\\s+.*$", "");
        String wantTitle = MeeTuneCanvas.normal(plain);
        for (Shelf shelf : search(context, plain + " " + (artists.isEmpty() ? "" : artists.get(0)), FILTERS[1])) {
            for (Item item : shelf.items) {
                if (item.kind != SONG || item.videoId == null) continue;
                if (!MeeTuneCanvas.sameTitle(wantTitle, MeeTuneCanvas.normal(item.title))) continue;
                String by = MeeTuneCanvas.normal(item.artist != null ? item.artist : item.subtitle);
                boolean artistOk = artists.isEmpty();
                for (String a : artists) {
                    String name = MeeTuneCanvas.normal(a);
                    artistOk |= !name.isEmpty() && MeeTuneCanvas.words(by, name);
                }
                if (!artistOk) continue;
                long ms = MeeTuneCanvas.durationMs(item.duration != null ? item.duration : lastTime(item.subtitle));
                if (durationMs > 0 && ms > 0 && Math.abs(ms - durationMs) > 5000) continue;
                return item;
            }
        }
        return null;
    }

    /** "Artist • Album • 3:45" -> "3:45". */
    @Nullable
    private static String lastTime(@Nullable String subtitle) {
        if (subtitle == null) return null;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d+(:\\d{2}){1,2})\\s*$").matcher(subtitle);
        return m.find() ? m.group(1) : null;
    }

    static long parseDurationMs(@Nullable String text) {
        if (text == null || text.trim().isEmpty()) return 0L;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("^(\\d+):(\\d{2})(?::(\\d{2}))?$").matcher(text.trim());
        if (!m.find()) return 0L;
        try {
            long first = Long.parseLong(m.group(1));
            long second = Long.parseLong(m.group(2));
            String third = m.group(3);
            if (third != null) {
                return ((first * 3600L) + (second * 60L) + Long.parseLong(third)) * 1000L;
            }
            return ((first * 60L) + second) * 1000L;
        } catch (NumberFormatException ignored) {
            return 0L;
        }
    }

    private static boolean official(JSONObject renderer) {
        return "MUSIC_VIDEO_TYPE_OMV".equals(path(renderer, "navigationEndpoint", "watchEndpoint",
                "watchEndpointMusicSupportedConfigs", "watchEndpointMusicConfig", "musicVideoType"));
    }

    private static void collect(@Nullable Object node, String key, List<JSONObject> out, int depth) {
        if (depth > 40) return;
        if (node instanceof JSONObject) {
            JSONObject o = (JSONObject) node;
            JSONObject hit = o.optJSONObject(key);
            if (hit != null) {
                out.add(hit);
                return;
            }
            for (java.util.Iterator<String> keys = o.keys(); keys.hasNext(); ) collect(o.opt(keys.next()), key, out, depth + 1);
        } else if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            for (int i = 0; i < a.length(); i++) collect(a.opt(i), key, out, depth + 1);
        }
    }

    /**
     * Every song in a queue panel, in order. A song with a music video comes as twins (the song and its
     * video, two ids); the video's twin is added as a copy of the song under the video's id, so it
     * shows the song's square art whichever of the two plays.
     */
    private static void panels(@Nullable Object node, List<JSONObject> out, int depth) {
        if (depth > 40) return;
        if (node instanceof JSONObject) {
            JSONObject o = (JSONObject) node;
            JSONObject panel = o.optJSONObject("playlistPanelVideoRenderer");
            if (panel != null) {
                out.add(panel);
                return;
            }
            JSONObject twins = o.optJSONObject("playlistPanelVideoWrapperRenderer");
            if (twins != null) {
                JSONObject song = obj(twins, "primaryRenderer", "playlistPanelVideoRenderer");
                if (song == null) return;
                out.add(song);
                JSONArray counterparts = twins.optJSONArray("counterpart");
                for (int i = 0; counterparts != null && i < counterparts.length(); i++) {
                    JSONObject twin = obj(counterparts.optJSONObject(i), "counterpartRenderer", "playlistPanelVideoRenderer");
                    String id = twin != null ? twin.optString("videoId", null) : null;
                    if (id == null) continue;
                    try {
                        out.add(new JSONObject(song.toString()).put("videoId", id));
                    } catch (org.json.JSONException ignored) {
                    }
                }
                return;
            }
            for (java.util.Iterator<String> keys = o.keys(); keys.hasNext(); ) {
                panels(o.opt(keys.next()), out, depth + 1);
            }
        } else if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            for (int i = 0; i < a.length(); i++) {
                panels(a.opt(i), out, depth + 1);
            }
        }
    }

    /** A song's thumbs: {@code like/like}, {@code like/dislike} or {@code like/removelike}. */
    static boolean rate(Context context, String videoId, String action) throws Exception {
        post(context, "like/" + action, new JSONObject().put("target", new JSONObject().put("videoId", videoId)));
        return true;
    }

    private static JSONObject post(Context context, String endpoint, JSONObject body) throws Exception {
        SimpleDateFormat day = new SimpleDateFormat("yyyyMMdd", Locale.US);
        day.setTimeZone(TimeZone.getTimeZone("UTC"));
        String version = "1." + day.format(new Date()) + ".01.00"; // as music.youtube.com sends today
        LocaleManager locale = LocaleManager.instance();
        JSONObject client = new JSONObject().put("clientName", "WEB_REMIX").put("clientVersion", version)
                .put("hl", locale.getLanguage());
        // YouTube Music answers HTTP 400 to a gl it does not serve: no country (plain "Arabic"), a test
        // locale (XA, XB), or a country without YouTube Music (issue #335: CN; also IR, KP, CU, SY, MO).
        // youtube.com takes them, so only MeeTune failed. Left out, the IP decides.
        String country = locale.getCountry();
        if (country != null && country.matches("[A-Z]{2}") && !country.equals(sRejectedGl)) {
            client.put("gl", country);
        }
        body.put("context", new JSONObject().put("client", client));
        try {
            return signed(context, request(endpoint, body, version));
        } catch (HttpError e) {
            if (e.code != 400 || !client.has("gl")) throw e;
            sRejectedGl = country; // ponytail: one remembered country; a locale switch mid-session costs one 400
            client.remove("gl");
            return signed(context, request(endpoint, body, version));
        }
    }

    private static Request.Builder request(String endpoint, JSONObject body, String version) {
        return new Request.Builder()
                .url(ORIGIN + "/youtubei/v1/" + endpoint + (endpoint.contains("?") ? "&" : "?") + "prettyPrint=false")
                .post(RequestBody.create(body.toString(), JSON))
                .header("Origin", ORIGIN).header("X-Origin", ORIGIN).header("Referer", ORIGIN + "/")
                .header("User-Agent", UA).header("X-Youtube-Client-Name", "67")
                .header("X-Youtube-Client-Version", version);
    }

    /** The country YouTube Music refused this session, so later calls skip it without a 400 first. */
    private static volatile String sRejectedGl;

    static final class HttpError extends IOException {
        final int code;

        HttpError(int code) {
            super("YouTube Music returned HTTP " + code);
            this.code = code;
        }
    }

    /**
     * Issue #305: puts a song in the account's YouTube Music History, as music.youtube.com does when
     * a song starts: its /player answer's playback stats URL, pinged as the account.
     */
    static void addToHistory(Context context, String videoId) throws Exception {
        // Without the player script's timestamp YouTube answers as for a bot: no playback stats URL.
        JSONObject body = new JSONObject().put("videoId", videoId).put("racyCheckOk", true).put("contentCheckOk", true);
        String sts = com.liskovsoft.youtubeapi.app.AppService.instance().getSignatureTimestamp();
        if (sts != null) {
            body.put("playbackContext", new JSONObject().put("contentPlaybackContext",
                    new JSONObject().put("signatureTimestamp", Long.parseLong(sts))));
        }
        JSONObject player = post(context, "player", body);
        Object url = path(player, "playbackTracking", "videostatsPlaybackUrl", "baseUrl");
        if (!(url instanceof String)) {
            JSONObject status = player.optJSONObject("playabilityStatus");
            throw new IOException("No playback stats URL (sts=" + sts + ", "
                    + (status != null ? status.optString("status") + ": " + status.optString("reason") : "no status") + ")");
        }
        String cpnChars = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-_";
        StringBuilder cpn = new StringBuilder();
        java.util.Random random = new java.util.Random();
        for (int i = 0; i < 16; i++) cpn.append(cpnChars.charAt(random.nextInt(64)));
        Request.Builder request = new Request.Builder()
                .url(url + "&ver=2&c=WEB_REMIX&cpn=" + cpn)
                .header("Origin", ORIGIN).header("Referer", ORIGIN + "/").header("User-Agent", UA);
        signed(context, request); // a 204: nothing to read
    }

    /** {@code request} sent as the signed-in account (its cookies and SAPISIDHASH), or as no one. */
    private static JSONObject signed(Context context, Request.Builder request) throws IOException {
        CookieStore store = hasWebSession(context) ? WebSession.getCookieStore() : null;
        if (store == null) {
            return execute(request.build(), null);
        }
        // Same lock as WebSession: sign-out cannot race a rotated cookie back in.
        synchronized (store) {
            String cookies = store.get(ORIGIN + "/");
            String auth = WebSession.authorization(cookies, System.currentTimeMillis() / 1000, ORIGIN);
            if (auth != null) {
                request.header("Cookie", cookies).header("Authorization", auth)
                        .header("X-Goog-AuthUser", String.valueOf(WebSession.getAuthUser()));
            }
            return execute(request.build(), auth != null ? store : null);
        }
    }

    private static JSONObject execute(Request request, @Nullable CookieStore store) throws IOException {
        try (Response response = CLIENT.newCall(request).execute()) {
            if (store != null) {
                for (String cookie : response.headers("Set-Cookie")) store.put(ORIGIN + "/", cookie);
            }
            if (!response.isSuccessful()) {
                throw new HttpError(response.code());
            }
            try {
                String text = response.body() != null ? response.body().string() : "";
                return new JSONObject(text.isEmpty() ? "{}" : text);
            } catch (org.json.JSONException e) {
                throw new IOException("Unreadable YouTube Music response");
            }
        }
    }

    // ----------------------------------------------------------------------------- parsing
    // A walk, not fixed paths: YouTube moves the wrappers around (tabs, twoColumn, sectionList)
    // far more often than it renames the shelves and items themselves.

    private static void walk(@Nullable Object node, List<Shelf> out) {
        if (node instanceof JSONArray) {
            JSONArray array = (JSONArray) node;
            for (int i = 0; i < array.length(); i++) walk(array.opt(i), out);
            return;
        }
        if (!(node instanceof JSONObject)) return;
        JSONObject o = (JSONObject) node;
        JSONObject carousel = first(o, "musicCarouselShelfRenderer", "musicImmersiveCarouselShelfRenderer");
        if (carousel != null) {
            JSONObject header = first(carousel.optJSONObject("header"),
                    "musicCarouselShelfBasicHeaderRenderer", "musicImmersiveCarouselShelfBasicHeaderRenderer");
            Shelf shelf = new Shelf();
            if (header != null) {
                shelf.title = text(header.opt("title"));
                shelf.dial = header.has("strapline") && header.has("thumbnail")
                        || "listen again".equalsIgnoreCase(shelf.title) || "speed dial".equalsIgnoreCase(shelf.title);
                JSONObject more = obj(header, "moreContentButton", "buttonRenderer", "navigationEndpoint", "browseEndpoint");
                if (more != null) {
                    shelf.moreBrowseId = more.optString("browseId", null);
                    shelf.moreParams = more.optString("params", null);
                }
            }
            items(carousel.optJSONArray("contents"), shelf);
            add(out, shelf);
            return;
        }
        JSONObject list = first(o, "musicShelfRenderer", "musicPlaylistShelfRenderer");
        if (list != null) {
            Shelf shelf = new Shelf();
            shelf.title = text(list.opt("title"));
            items(list.optJSONArray("contents"), shelf);
            add(out, shelf);
            return;
        }
        // Search now sends each result in its own untitled section: a run of them is one list.
        JSONObject section = o.optJSONObject("itemSectionRenderer");
        JSONArray sectionItems = section != null ? section.optJSONArray("contents") : null;
        if (sectionItems != null && item(sectionItems.optJSONObject(0)) != null) {
            Shelf last = out.isEmpty() ? null : out.get(out.size() - 1);
            Shelf shelf = last != null && last.title == null && !last.top ? last : new Shelf();
            items(sectionItems, shelf);
            if (shelf != last) add(out, shelf);
            return;
        }
        JSONObject grid = o.optJSONObject("gridRenderer");
        if (grid != null) {
            Shelf shelf = new Shelf();
            shelf.title = text(path(grid, "header", "gridHeaderRenderer", "title"));
            items(grid.optJSONArray("items"), shelf);
            add(out, shelf);
            return;
        }
        JSONObject card = o.optJSONObject("musicCardShelfRenderer"); // search's top result
        if (card != null) {
            Item item = new Item();
            item.title = text(card.opt("title"));
            item.subtitle = text(card.opt("subtitle"));
            item.art = thumb(obj(card, "thumbnail", "musicThumbnailRenderer"));
            endpoint(item, card.optJSONObject("onTap"));
            endpoint(item, firstRunEndpoint(card.opt("title")));
            item.kind = item.videoId != null ? SONG : CARD;
            item.artist = artists(card.opt("subtitle"));
            links(item, card.opt("subtitle"));
            item.explicit = explicit(card.optJSONArray("subtitleBadges"));
            Shelf shelf = new Shelf();
            shelf.top = true;
            shelf.title = text(path(card, "header", "musicCardShelfHeaderBasicRenderer", "title"));
            if (item.title != null && (item.videoId != null || item.browseId != null)) shelf.items.add(item);
            items(card.optJSONArray("contents"), shelf);
            add(out, shelf);
            return;
        }
        Iterator<String> keys = o.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            if (!key.endsWith("HeaderRenderer") && !"header".equals(key)) walk(o.opt(key), out);
        }
    }

    private static void add(List<Shelf> out, Shelf shelf) {
        if (!shelf.items.isEmpty()) out.add(shelf);
    }

    private static void items(@Nullable JSONArray contents, Shelf shelf) {
        if (contents == null) return;
        for (int i = 0; i < contents.length(); i++) {
            Item item = item(contents.optJSONObject(i));
            if (item != null) shelf.items.add(item);
        }
    }

    @Nullable
    private static Item item(@Nullable JSONObject wrapper) {
        if (wrapper == null) return null;
        Item item = new Item();
        JSONObject r;
        if ((r = wrapper.optJSONObject("musicTwoRowItemRenderer")) != null) {
            item.kind = CARD;
            item.title = text(r.opt("title"));
            item.subtitle = text(r.opt("subtitle"));
            item.art = thumb(obj(r, "thumbnailRenderer", "musicThumbnailRenderer"));
            links(item, r.opt("subtitle"));
            endpoint(item, r.optJSONObject("navigationEndpoint"));
            if (item.videoId == null && item.browseId == null) {
                endpoint(item, obj(r, "thumbnailOverlay", "musicItemThumbnailOverlayRenderer",
                        "content", "musicPlayButtonRenderer", "playNavigationEndpoint"));
            }
            item.durationMs = parseDurationMs(lastTime(item.subtitle));
        } else if ((r = wrapper.optJSONObject("musicResponsiveListItemRenderer")) != null) {
            JSONArray columns = r.optJSONArray("flexColumns");
            StringBuilder subtitle = new StringBuilder();
            for (int c = 0; columns != null && c < columns.length(); c++) {
                Object text = path(columns.optJSONObject(c), "musicResponsiveListItemFlexColumnRenderer", "text");
                String value = text(text);
                if (c == 0) {
                    item.title = value;
                    endpoint(item, firstRunEndpoint(text));
                } else if (value != null && !value.isEmpty()) {
                    links(item, text);
                    if (item.artist == null) item.artist = artists(text);
                    if (subtitle.length() > 0) subtitle.append(" • ");
                    subtitle.append(value);
                }
            }
            item.subtitle = subtitle.toString();
            JSONArray fixed = r.optJSONArray("fixedColumns");
            if (fixed != null && fixed.length() > 0) {
                item.duration = text(path(fixed.optJSONObject(0), "musicResponsiveListItemFixedColumnRenderer", "text"));
            }
            item.durationMs = parseDurationMs(item.duration != null ? item.duration : lastTime(item.subtitle));
            item.art = thumb(obj(r, "thumbnail", "musicThumbnailRenderer"));
            item.explicit = explicit(r.optJSONArray("badges"));
            JSONObject data = r.optJSONObject("playlistItemData");
            if (data != null && item.videoId == null) item.videoId = data.optString("videoId", null);
            endpoint(item, obj(r, "overlay", "musicItemThumbnailOverlayRenderer", "content",
                    "musicPlayButtonRenderer", "playNavigationEndpoint"));
            endpoint(item, r.optJSONObject("navigationEndpoint"));
            item.kind = item.videoId != null ? SONG : CARD;
        } else if ((r = wrapper.optJSONObject("musicNavigationButtonRenderer")) != null) {
            item.kind = MOOD;
            item.title = text(r.opt("buttonText"));
            JSONObject solid = r.optJSONObject("solid");
            item.color = solid != null ? (int) solid.optLong("leftStripeColor") : 0;
            endpoint(item, r.optJSONObject("clickCommand"));
        } else if ((r = wrapper.optJSONObject("musicMultiRowListItemRenderer")) != null) {
            item.kind = SONG;
            item.title = text(r.opt("title"));
            item.subtitle = text(r.opt("subtitle"));
            item.art = thumb(obj(r, "thumbnail", "musicThumbnailRenderer"));
            links(item, r.opt("subtitle"));
            if (item.artist == null) item.artist = artists(r.opt("subtitle"));
            endpoint(item, r.optJSONObject("onTap"));
            item.durationMs = parseDurationMs(lastTime(item.subtitle));
            if (item.videoId == null) item.kind = CARD;
        } else {
            return null;
        }
        return item.title != null && (item.videoId != null || item.browseId != null) ? item : null;
    }

    /** The artists in a "Song • A, B • 3:30" line, from their links on: in any language. */
    @Nullable
    private static void links(Item item, @Nullable Object text) {
        JSONArray runs = text instanceof JSONObject ? ((JSONObject) text).optJSONArray("runs") : null;
        for (int i = 0; runs != null && i < runs.length(); i++) {
            JSONObject run = runs.optJSONObject(i);
            JSONObject browse = obj(run, "navigationEndpoint", "browseEndpoint");
            if (browse == null) continue;
            String page = String.valueOf(path(browse, "browseEndpointContextSupportedConfigs",
                    "browseEndpointContextMusicConfig", "pageType"));
            String id = browse.optString("browseId", null);
            if (page.contains("ALBUM") && item.albumId == null) {
                item.albumId = id;
                item.album = run.optString("text");
            } else if (page.contains("ARTIST") || page.contains("USER_CHANNEL")) {
                if (item.artistId == null) item.artistId = id;
                if (id != null && !item.artistIds.contains(id)) {
                    item.artistIds.add(id);
                    String name = run.optString("text", "").trim();
                    if (!name.isEmpty()) item.artistNames.add(name);
                }
            }
        }
    }

    private static String artists(@Nullable Object text) {
        if (!(text instanceof JSONObject)) return null;
        JSONArray runs = ((JSONObject) text).optJSONArray("runs");
        StringBuilder out = new StringBuilder();
        boolean in = false;
        for (int i = 0; runs != null && i < runs.length(); i++) {
            JSONObject run = runs.optJSONObject(i);
            if (run == null) continue;
            String page = String.valueOf(path(run, "navigationEndpoint", "browseEndpoint",
                    "browseEndpointContextSupportedConfigs", "browseEndpointContextMusicConfig", "pageType"));
            if (page.contains("ARTIST") || page.contains("USER_CHANNEL")) in = true;
            if (!in) continue;
            String part = run.optString("text");
            if (part.contains("•")) break;
            out.append(part);
        }
        return out.length() > 0 ? out.toString().trim() : null;
    }

    private static boolean explicit(@Nullable JSONArray badges) {
        for (int i = 0; badges != null && i < badges.length(); i++) {
            Object icon = path(badges.optJSONObject(i), "musicInlineBadgeRenderer", "icon", "iconType");
            if ("MUSIC_EXPLICIT_BADGE".equals(icon)) return true;
        }
        return false;
    }

    /** First endpoint wins: an item's own link is read before its play overlay's. */
    private static void endpoint(Item item, @Nullable JSONObject endpoint) {
        if (endpoint == null) return;
        JSONObject watch = endpoint.optJSONObject("watchEndpoint");
        if (watch != null && item.videoId == null && item.browseId == null) {
            item.videoId = watch.optString("videoId", null);
            item.playlistId = watch.optString("playlistId", null);
            Object mvt = path(watch, "watchEndpointMusicSupportedConfigs", "watchEndpointMusicConfig", "musicVideoType");
            if (mvt instanceof String) {
                item.musicVideoType = (String) mvt;
            }
            return;
        }
        JSONObject watchPlaylist = endpoint.optJSONObject("watchPlaylistEndpoint");
        if (watchPlaylist != null && item.browseId == null && item.videoId == null) {
            String plId = watchPlaylist.optString("playlistId", null);
            if (plId != null && !plId.trim().isEmpty()) {
                item.playlistId = plId;
                item.params = watchPlaylist.optString("params", null);
                item.browseId = plId.startsWith("VL") ? plId : "VL" + plId;
            }
            return;
        }
        JSONObject browse = endpoint.optJSONObject("browseEndpoint");
        if (browse != null && item.browseId == null && item.videoId == null) {
            item.browseId = browse.optString("browseId", null);
            item.params = browse.optString("params", null);
            String page = String.valueOf(path(browse, "browseEndpointContextSupportedConfigs",
                    "browseEndpointContextMusicConfig", "pageType"));
            if (!"null".equals(page)) {
                item.pageType = page;
            }
            item.round = page.contains("ARTIST") || page.contains("USER_CHANNEL");
        }
    }

    @Nullable
    private static JSONObject firstRunEndpoint(@Nullable Object text) {
        if (!(text instanceof JSONObject)) return null;
        JSONArray runs = ((JSONObject) text).optJSONArray("runs");
        JSONObject run = runs != null ? runs.optJSONObject(0) : null;
        return run != null ? run.optJSONObject("navigationEndpoint") : null;
    }

    /** An album, playlist, artist or mood page's head: title, subtitle and big art. */
    @Nullable
    private static Shelf header(JSONObject response) {
        JSONObject found = findHeader(response, 0);
        if (found == null) return null;
        Item item = new Item();
        item.kind = CARD;
        item.title = text(found.opt("title"));
        String sub = text(found.opt("straplineTextOne"));
        String sub2 = text(found.opt("subtitle"));
        item.subtitle = sub != null && sub2 != null ? sub + " • " + sub2 : sub != null ? sub : sub2;
        item.artist = sub;
        links(item, found.opt("straplineTextOne"));
        String sub3 = text(found.opt("secondSubtitle"));
        item.meta = sub2 != null && sub3 != null ? sub2 + " • " + sub3 : sub2 != null ? sub2 : sub3;
        // Its save (like) button: what it saves and whether it already is.
        String raw = response.toString();
        int like = raw.indexOf("\"likeButtonRenderer\"");
        if (like >= 0) {
            String near = raw.substring(like, Math.min(raw.length(), like + 1200));
            java.util.regex.Matcher id = java.util.regex.Pattern.compile("\"playlistId\":\"([^\"]+)\"").matcher(near);
            if (id.find()) item.saveId = id.group(1);
            item.saved = near.contains("\"likeStatus\":\"LIKE\"");
        }
        Object thumbnail = path(found, "thumbnail", "musicThumbnailRenderer");
        if (thumbnail == null) thumbnail = path(found, "thumbnail", "croppedSquareThumbnailRenderer");
        item.art = thumbnail instanceof JSONObject ? thumb((JSONObject) thumbnail) : null;
        if (item.title == null) return null;
        Shelf shelf = new Shelf();
        shelf.header = true;
        shelf.items.add(item);
        return shelf;
    }

    @Nullable
    private static JSONObject findHeader(Object node, int depth) {
        if (depth > 12) return null;
        if (node instanceof JSONArray) {
            JSONArray array = (JSONArray) node;
            for (int i = 0; i < array.length(); i++) {
                JSONObject found = findHeader(array.opt(i), depth + 1);
                if (found != null) return found;
            }
        } else if (node instanceof JSONObject) {
            JSONObject o = (JSONObject) node;
            Iterator<String> keys = o.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                Object value = o.opt(key);
                if (key.endsWith("HeaderRenderer") && key.startsWith("music") && value instanceof JSONObject
                        && ((JSONObject) value).has("title")) {
                    return (JSONObject) value;
                }
                if (!key.endsWith("ShelfRenderer")) {
                    JSONObject found = findHeader(value, depth + 1);
                    if (found != null) return found;
                }
            }
        }
        return null;
    }

    @Nullable
    private static String thumb(@Nullable JSONObject renderer) {
        Object nested = path(renderer, "thumbnail", "thumbnails");
        JSONArray thumbs = nested instanceof JSONArray ? (JSONArray) nested : null;
        if (thumbs == null && renderer != null) thumbs = renderer.optJSONArray("thumbnails");
        if (thumbs == null || thumbs.length() == 0) return null;
        String url = thumbs.optJSONObject(thumbs.length() - 1).optString("url", null);
        return url != null ? sized(url, 544) : null;
    }

    /** googleusercontent art is any size asked for: =w120-h120 becomes =w544-h544. */
    static String sized(String url, int px) {
        return url.replaceFirst("=w\\d+-h\\d+", "=w" + px + "-h" + px);
    }

    @Nullable
    private static String text(@Nullable Object value) {
        if (!(value instanceof JSONObject)) return null;
        JSONObject o = (JSONObject) value;
        if (o.has("simpleText")) return o.optString("simpleText");
        JSONArray runs = o.optJSONArray("runs");
        if (runs == null) return null;
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < runs.length(); i++) text.append(runs.optJSONObject(i).optString("text"));
        return text.toString();
    }

    @Nullable
    private static JSONObject first(@Nullable JSONObject o, String... keys) {
        if (o == null) return null;
        for (String key : keys) {
            JSONObject value = o.optJSONObject(key);
            if (value != null) return value;
        }
        return null;
    }

    @Nullable
    private static JSONObject obj(@Nullable JSONObject o, String... keys) {
        Object node = path(o, keys);
        return node instanceof JSONObject ? (JSONObject) node : null;
    }

    @Nullable
    private static Object path(@Nullable JSONObject o, String... keys) {
        Object node = o;
        for (String key : keys) {
            if (!(node instanceof JSONObject)) return null;
            node = ((JSONObject) node).opt(key);
        }
        return node;
    }
}
