package com.newtube.mobile.ui.meetune;

import android.content.Context;
import android.text.TextUtils;

import androidx.annotation.Nullable;

import com.liskovsoft.mediaserviceinterfaces.ContentService;
import com.liskovsoft.mediaserviceinterfaces.data.MediaGroup;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItem;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItemMetadata;
import com.liskovsoft.mediaserviceinterfaces.oauth.Account;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.SimpleMediaItem;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.tv.R;
import com.liskovsoft.youtubeapi.service.YouTubeMediaItemService;
import com.liskovsoft.youtubeapi.service.YouTubeServiceManager;
import com.liskovsoft.youtubeapi.service.YouTubeSignInService;
import com.newtube.mobile.ui.signin.WebSignInState;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Unified account bridge letting MeeTune use main GuTube's OAuth2 account whenever no dedicated
 * WEB_REMIX cookie session is present, while keeping Web session priority when signed in there.
 */
final class MeeTuneAccountBridge {
    static final Map<String, Boolean> LIKE_CACHE = new ConcurrentHashMap<>();
    private static final Map<String, Boolean> SUBSCRIBED_CACHE = new ConcurrentHashMap<>();
    private static volatile boolean sSubscriptionsWarm;
    private static volatile String sSubscriptionsWarmAccount = "";

    private MeeTuneAccountBridge() {
    }

    static void clearCache() {
        LIKE_CACHE.clear();
        SUBSCRIBED_CACHE.clear();
        sSubscriptionsWarm = false;
        sSubscriptionsWarmAccount = "";
    }

    static boolean hasOAuthAccount() {
        return YouTubeSignInService.instance().isSigned();
    }

    static boolean isOAuthOnly(Context context) {
        return !MusicApi.hasWebSession(context) && hasOAuthAccount();
    }

    @Nullable
    static String avatarUrl(Context context) {
        if (hasOAuthAccount()) {
            Account account = YouTubeSignInService.instance().getSelectedAccount();
            if (account != null && !TextUtils.isEmpty(account.getAvatarImageUrl())) {
                return account.getAvatarImageUrl();
            }
        }
        return WebSignInState.accountPhoto(context);
    }

    @Nullable
    static String accountName() {
        if (!hasOAuthAccount()) return null;
        Account account = YouTubeSignInService.instance().getSelectedAccount();
        return account != null && !TextUtils.isEmpty(account.getName()) ? account.getName() : null;
    }

    /** Drops cached OAuth2 like status for {@code videoId} (e.g. when rated from Video Player). */
    public static void invalidateLikeCache(@Nullable String videoId) {
        if (videoId == null) return;
        String suffix = "|" + videoId;
        LIKE_CACHE.keySet().removeIf(k -> k.endsWith(suffix));
    }

    static boolean isLiked(Context context, String videoId) throws Exception {
        if (MusicApi.hasWebSession(context)) {
            return MusicApi.liked(context, videoId);
        }
        if (!hasOAuthAccount() || videoId == null) {
            return false;
        }
        String key = MeeTune.account(context) + "|" + videoId;
        Boolean cached = LIKE_CACHE.get(key);
        if (cached != null) return cached;
        MediaItemMetadata meta = YouTubeMediaItemService.instance().getMetadata(videoId);
        boolean liked = meta != null && meta.getLikeStatus() == MediaItemMetadata.LIKE_STATUS_LIKE;
        LIKE_CACHE.put(key, liked);
        return liked;
    }

    static boolean rate(Context context, String videoId, String action) throws Exception {
        if (MusicApi.hasWebSession(context)) {
            return MusicApi.rate(context, videoId, action);
        }
        if (!hasOAuthAccount() || videoId == null) {
            throw new IllegalStateException("Not signed in");
        }
        MediaItem item = simpleVideo(videoId);
        YouTubeMediaItemService service = YouTubeMediaItemService.instance();
        String key = MeeTune.account(context) + "|" + videoId;
        if ("like".equals(action)) {
            service.setLike(item);
            LIKE_CACHE.put(key, true);
        } else if ("dislike".equals(action)) {
            service.setDislike(item);
            LIKE_CACHE.put(key, false);
        } else {
            service.removeLike(item);
            LIKE_CACHE.put(key, false);
        }
        return true;
    }

    static boolean savePlaylist(Context context, String playlistId, boolean save) throws Exception {
        if (MusicApi.hasWebSession(context)) {
            return MusicApi.save(context, playlistId, save);
        }
        if (!hasOAuthAccount() || playlistId == null) {
            throw new IllegalStateException("Not signed in");
        }
        if (save) {
            YouTubeMediaItemService.instance().savePlaylistObserve(playlistId).ignoreElements().blockingAwait();
        } else {
            YouTubeMediaItemService.instance().removePlaylistObserve(playlistId).ignoreElements().blockingAwait();
        }
        return save;
    }

    static boolean isSubscribed(Context context, String channelId) {
        if (!hasOAuthAccount() || channelId == null) return false;
        String acct = MeeTune.account(context);
        if (!acct.equals(sSubscriptionsWarmAccount)) {
            sSubscriptionsWarm = false;
        }
        String key = acct + "|" + channelId;
        Boolean cached = SUBSCRIBED_CACHE.get(key);
        if (cached != null) return cached;
        if (!sSubscriptionsWarm) {
            warmSubscriptions(acct);
            cached = SUBSCRIBED_CACHE.get(key);
            if (cached != null) return cached;
        }
        return false;
    }

    static boolean setSubscribed(Context context, String channelId, boolean subscribe) throws Exception {
        if (!hasOAuthAccount() || channelId == null) {
            throw new IllegalStateException("Not signed in");
        }
        YouTubeMediaItemService service = YouTubeMediaItemService.instance();
        if (subscribe) {
            service.subscribe(channelId);
        } else {
            service.unsubscribe(channelId);
        }
        SUBSCRIBED_CACHE.put(MeeTune.account(context) + "|" + channelId, subscribe);
        return subscribe;
    }

    private static void warmSubscriptions(String accountKey) {
        try {
            ContentService content = YouTubeServiceManager.instance().getContentService();
            MediaGroup subs = content.getSubscribedChannels();
            if (subs != null && subs.getMediaItems() != null) {
                for (MediaItem item : subs.getMediaItems()) {
                    if (item != null && item.getChannelId() != null) {
                        SUBSCRIBED_CACHE.put(accountKey + "|" + item.getChannelId(), true);
                    }
                }
            }
            sSubscriptionsWarmAccount = accountKey;
            sSubscriptionsWarm = true;
        } catch (Exception ignored) {
        }
    }

    static List<MusicApi.Shelf> homePersonalShelves(Context context) {
        List<MusicApi.Shelf> out = new ArrayList<>();
        if (!hasOAuthAccount()) return out;
        ContentService content = YouTubeServiceManager.instance().getContentService();
        try {
            List<MusicApi.Shelf> musicHistory = MeeTune.history(context);
            if (!musicHistory.isEmpty() && !musicHistory.get(0).items.isEmpty()) {
                MusicApi.Shelf recentShelf = new MusicApi.Shelf();
                recentShelf.title = context.getString(R.string.meetune_history);
                recentShelf.moreBrowseId = MeeTune.HISTORY;
                List<MusicApi.Item> items = musicHistory.get(0).items;
                for (int i = 0; i < items.size() && recentShelf.items.size() < 15; i++) {
                    recentShelf.items.add(items.get(i));
                }
                if (!recentShelf.items.isEmpty()) out.add(recentShelf);
            }
        } catch (Exception ignored) {
        }
        try {
            MediaGroup liked = content.getLikedMusic();
            MusicApi.Shelf likedShelf = toSongShelf(
                    context.getString(R.string.meetune_liked), liked, "LM", "VLLM", 15);
            if (likedShelf != null) out.add(likedShelf);
        } catch (Exception ignored) {
        }
        try {
            MediaGroup playlists = content.getPlaylistsObserve().firstElement().blockingGet();
            if (playlists != null && playlists.getMediaItems() != null && !playlists.getMediaItems().isEmpty()) {
                MusicApi.Shelf shelf = new MusicApi.Shelf();
                shelf.title = !TextUtils.isEmpty(playlists.getTitle())
                        ? playlists.getTitle() : context.getString(R.string.meetune_filter_playlists);
                for (MediaItem item : playlists.getMediaItems()) {
                    MusicApi.Item card = toPlaylistCard(context, item);
                    if (card != null && !"VLLM".equals(card.browseId)
                            && !MusicApi.isWatchLaterOrLikedVideos(card)) {
                        shelf.items.add(card);
                    }
                    if (shelf.items.size() >= 12) break;
                }
                if (!shelf.items.isEmpty()) out.add(shelf);
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    static List<MusicApi.Shelf> libraryShelves(Context context) {
        List<MusicApi.Shelf> shelves = new ArrayList<>();
        if (!hasOAuthAccount()) return shelves;
        ContentService content = YouTubeServiceManager.instance().getContentService();

        MusicApi.Shelf mainShelf = new MusicApi.Shelf();
        mainShelf.title = context.getString(R.string.meetune_liked);
        MusicApi.Item likedCard = new MusicApi.Item();
        likedCard.kind = MusicApi.CARD;
        likedCard.title = context.getString(R.string.meetune_liked);
        likedCard.browseId = "VLLM";
        try {
            MediaGroup liked = content.getLikedMusic();
            if (liked != null && liked.getMediaItems() != null && !liked.getMediaItems().isEmpty()) {
                MediaItem first = liked.getMediaItems().get(0);
                if (first != null && first.getCardImageUrl() != null) {
                    likedCard.art = MusicApi.sized(first.getCardImageUrl(), 544);
                }
                int count = liked.getMediaItems().size();
                likedCard.subtitle = accountName() != null ? accountName() : context.getString(R.string.meetune_liked);
            }
        } catch (Exception ignored) {
        }
        mainShelf.items.add(likedCard);
        shelves.add(mainShelf);

        try {
            MediaGroup playlists = content.getPlaylistsObserve().firstElement().blockingGet();
            if (playlists != null && playlists.getMediaItems() != null && !playlists.getMediaItems().isEmpty()) {
                MusicApi.Shelf plShelf = new MusicApi.Shelf();
                plShelf.title = context.getString(R.string.meetune_filter_playlists);
                for (MediaItem item : playlists.getMediaItems()) {
                    MusicApi.Item card = toPlaylistCard(context, item);
                    if (card != null && !"VLLM".equals(card.browseId)
                            && !MusicApi.isWatchLaterOrLikedVideos(card)) {
                        plShelf.items.add(card);
                    }
                }
                if (!plShelf.items.isEmpty()) shelves.add(plShelf);
            }
        } catch (Exception ignored) {
        }

        try {
            String acct = MeeTune.account(context);
            MediaGroup subs = content.getSubscribedChannels();
            if (subs != null && subs.getMediaItems() != null && !subs.getMediaItems().isEmpty()) {
                MusicApi.Shelf artShelf = new MusicApi.Shelf();
                artShelf.title = context.getString(R.string.meetune_filter_artists);
                for (MediaItem item : subs.getMediaItems()) {
                    if (item == null || TextUtils.isEmpty(item.getChannelId())) continue;
                    SUBSCRIBED_CACHE.put(acct + "|" + item.getChannelId(), true);
                    MusicApi.Item card = new MusicApi.Item();
                    card.kind = MusicApi.CARD;
                    card.round = true;
                    card.title = item.getTitle();
                    card.browseId = item.getChannelId();
                    card.params = item.getParams();
                    if (item.getCardImageUrl() != null) {
                        card.art = MusicApi.sized(item.getCardImageUrl(), 544);
                    }
                    artShelf.items.add(card);
                }
                sSubscriptionsWarmAccount = acct;
                sSubscriptionsWarm = true;
                if (!artShelf.items.isEmpty()) shelves.add(artShelf);
            }
        } catch (Exception ignored) {
        }
        return shelves;
    }

    static List<MusicApi.Shelf> mergedHistory(Context context) {
        List<MusicApi.Shelf> localShelves = MeeTune.history(context);
        if (!MeeTune.syncingHistory(context)) return localShelves;
        if (MusicApi.hasWebSession(context)) {
            try {
                List<MusicApi.Shelf> web = MusicApi.browse(context, "FEmusic_history", null);
                if (!web.isEmpty()) return mergeHistoryShelves(localShelves, web);
            } catch (Exception ignored) {
            }
            return localShelves;
        }
        if (!hasOAuthAccount()) return localShelves;
        try {
            MediaGroup remote = YouTubeServiceManager.instance().getContentService().getHistory();
            MusicApi.Shelf remoteShelf = toSongShelf(context.getString(R.string.meetune_history), remote, null, null, 100);
            if (remoteShelf != null) {
                List<MusicApi.Shelf> remoteList = new ArrayList<>();
                remoteList.add(remoteShelf);
                return mergeHistoryShelves(localShelves, remoteList);
            }
        } catch (Exception ignored) {
        }
        return localShelves;
    }

    @Nullable
    static List<MusicApi.Shelf> browseAccountPage(Context context, String browseId, @Nullable String params) {
        if (!isOAuthOnly(context) || browseId == null) return null;
        if ("VLLM".equals(browseId) || "FEmusic_liked_videos".equals(browseId)) {
            try {
                MediaGroup liked = YouTubeServiceManager.instance().getContentService().getLikedMusic();
                MusicApi.Shelf tracks = toSongShelf(null, liked, "LM", null, 200);
                if (tracks != null) {
                    List<MusicApi.Shelf> out = new ArrayList<>();
                    out.add(buildSimpleHeader(context.getString(R.string.meetune_liked),
                            accountName(), tracks.items.get(0).art, null));
                    out.add(tracks);
                    return out;
                }
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    static List<MusicApi.Shelf> browseFallback(Context context, String browseId, @Nullable String params) throws Exception {
        List<MusicApi.Shelf> direct = browseAccountPage(context, browseId, params);
        if (direct != null) return direct;
        List<MusicApi.Shelf> shelves;
        try {
            shelves = MusicApi.browse(context, browseId, params);
        } catch (Exception primaryError) {
            if (!isOAuthOnly(context)) throw primaryError;
            shelves = browseOAuthPlaylistOrChannel(context, browseId);
            if (shelves.isEmpty()) throw primaryError;
            return shelves;
        }
        if (isOAuthOnly(context) && browseId != null && browseId.startsWith("VL") && hasNoTracks(shelves)) {
            List<MusicApi.Shelf> oauth = browseOAuthPlaylistOrChannel(context, browseId);
            if (!oauth.isEmpty()) return oauth;
        }
        enrichArtistHeader(context, shelves, browseId);
        return shelves;
    }

    private static boolean hasNoTracks(List<MusicApi.Shelf> shelves) {
        for (MusicApi.Shelf shelf : shelves) {
            if (!shelf.header && !shelf.items.isEmpty()) return false;
        }
        return true;
    }

    private static void enrichArtistHeader(Context context, List<MusicApi.Shelf> shelves, @Nullable String browseId) {
        if (browseId == null || !browseId.startsWith("UC")) return;
        for (MusicApi.Shelf shelf : shelves) {
            if (shelf.header && !shelf.items.isEmpty()) {
                MusicApi.Item head = shelf.items.get(0);
                head.browseId = browseId;
                head.round = true;
                head.subscribed = isSubscribed(context, browseId);
                return;
            }
        }
    }

    private static List<MusicApi.Shelf> browseOAuthPlaylistOrChannel(Context context, String browseId) {
        List<MusicApi.Shelf> out = new ArrayList<>();
        ContentService content = YouTubeServiceManager.instance().getContentService();
        String key = browseId.startsWith("VL") ? browseId.substring(2) : browseId;
        try {
            MediaGroup group = content.getGroup(key);
            if (group == null || group.getMediaItems() == null || group.getMediaItems().isEmpty()) {
                List<MediaGroup> groups = content.getChannelObserve(key).firstElement().blockingGet();
                if (groups != null && !groups.isEmpty()) {
                    group = groups.get(0);
                }
            }
            if (group != null && group.getMediaItems() != null && !group.getMediaItems().isEmpty()) {
                MusicApi.Shelf tracks = toSongShelf(null, group, key, null, 200);
                if (tracks != null) {
                    String title = !TextUtils.isEmpty(group.getTitle())
                            ? group.getTitle() : context.getString(R.string.meetune_playlist);
                    out.add(buildSimpleHeader(title, accountName(), tracks.items.get(0).art, key));
                    out.add(tracks);
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private static List<MusicApi.Shelf> mergeHistoryShelves(List<MusicApi.Shelf> local, List<MusicApi.Shelf> remote) {
        Set<String> seen = new HashSet<>();
        MusicApi.Shelf merged = new MusicApi.Shelf();
        for (MusicApi.Shelf shelf : local) {
            for (MusicApi.Item item : shelf.items) {
                if (item.videoId != null && seen.add(item.videoId)) {
                    merged.items.add(item);
                }
            }
        }
        for (MusicApi.Shelf shelf : remote) {
            for (MusicApi.Item item : shelf.items) {
                if (item.videoId != null && seen.add(item.videoId)) {
                    merged.items.add(item);
                }
            }
        }
        List<MusicApi.Shelf> out = new ArrayList<>();
        if (!merged.items.isEmpty()) out.add(merged);
        return out;
    }

    private static MusicApi.Shelf buildSimpleHeader(String title, @Nullable String artist,
                                                    @Nullable String art, @Nullable String saveId) {
        MusicApi.Item head = new MusicApi.Item();
        head.kind = MusicApi.CARD;
        head.title = title;
        head.artist = artist;
        head.subtitle = artist;
        head.art = art;
        head.saveId = saveId;
        MusicApi.Shelf shelf = new MusicApi.Shelf();
        shelf.header = true;
        shelf.items.add(head);
        return shelf;
    }

    @Nullable
    private static MusicApi.Shelf toSongShelf(@Nullable String title, @Nullable MediaGroup group,
                                              @Nullable String playlistId, @Nullable String moreBrowseId, int limit) {
        if (group == null || group.getMediaItems() == null || group.getMediaItems().isEmpty()) return null;
        MusicApi.Shelf shelf = new MusicApi.Shelf();
        shelf.title = title;
        shelf.moreBrowseId = moreBrowseId;
        for (MediaItem media : group.getMediaItems()) {
            MusicApi.Item item = toSongItem(media, playlistId);
            if (item != null) {
                shelf.items.add(item);
                if (shelf.items.size() >= limit) break;
            }
        }
        return shelf.items.isEmpty() ? null : shelf;
    }

    @Nullable
    private static MusicApi.Item toSongItem(@Nullable MediaItem media, @Nullable String fallbackPlaylistId) {
        if (media == null || TextUtils.isEmpty(media.getVideoId())) return null;
        MusicApi.Item item = new MusicApi.Item();
        item.kind = MusicApi.SONG;
        item.videoId = media.getVideoId();
        item.playlistId = !TextUtils.isEmpty(media.getPlaylistId()) ? media.getPlaylistId() : fallbackPlaylistId;
        item.title = media.getTitle();
        String author = media.getAuthor();
        CharSequence second = media.getSecondTitle();
        item.artist = !TextUtils.isEmpty(author) ? author : (second != null ? second.toString() : null);
        item.subtitle = second != null && second.length() > 0 ? second.toString() : item.artist;
        item.artistId = media.getChannelId();
        if (!TextUtils.isEmpty(media.getCardImageUrl())) {
            item.art = MusicApi.sized(media.getCardImageUrl(), 544);
        }
        long ms = media.getDurationMs();
        if (ms > 0) {
            long s = ms / 1000;
            item.duration = (s / 60) + ":" + String.format(Locale.US, "%02d", s % 60);
        }
        return item;
    }

    @Nullable
    private static MusicApi.Item toPlaylistCard(Context context, @Nullable MediaItem media) {
        if (media == null || TextUtils.isEmpty(media.getTitle())) return null;
        MusicApi.Item card = new MusicApi.Item();
        card.kind = MusicApi.CARD;
        card.title = media.getTitle();
        card.subtitle = context.getString(R.string.meetune_playlist);
        String plId = media.getPlaylistId();
        if (!TextUtils.isEmpty(plId)) {
            card.browseId = plId.startsWith("VL") ? plId : "VL" + plId;
        } else if (!TextUtils.isEmpty(media.getChannelId())) {
            card.browseId = media.getChannelId();
            card.params = media.getParams();
        } else {
            return null;
        }
        if (!TextUtils.isEmpty(media.getCardImageUrl())) {
            card.art = MusicApi.sized(media.getCardImageUrl(), 544);
        }
        return card;
    }

    private static MediaItem simpleVideo(String videoId) {
        Video v = new Video();
        v.videoId = videoId;
        return SimpleMediaItem.from(v);
    }
}
