package com.newtube.mobile.ui.meetune;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.newtube.mobile.gmie.MusicCandidateGenerator.CandidateItem;
import com.newtube.mobile.gmie.MusicCandidateGenerator.CatalogGateway;

import java.util.ArrayList;
import java.util.List;

/**
 * Production {@link CatalogGateway} bridging {@link MusicApi}, {@link MeeTune}, and
 * {@link MeeTuneLibrary} to {@link com.newtube.mobile.gmie.MusicCandidateGenerator}.
 */
public final class MeeTuneCatalogGateway implements CatalogGateway {
    private final Context mAppContext;

    public MeeTuneCatalogGateway(@NonNull Context context) {
        mAppContext = context.getApplicationContext();
    }

    @NonNull
    @Override
    public List<CandidateItem> fetchHomeCandidates() throws Exception {
        MusicApi.HomePage page = MusicApi.home(mAppContext, null, null);
        return fromShelves(page.shelves, "HOME", null);
    }

    @NonNull
    @Override
    public List<CandidateItem> fetchBrowseCandidates(@NonNull String browseId) throws Exception {
        List<MusicApi.Shelf> shelves = MusicApi.browse(mAppContext, browseId, null);
        return fromShelves(shelves, "BROWSE", browseId);
    }

    @NonNull
    @Override
    public List<CandidateItem> fetchRadioCandidates(@NonNull String videoId) throws Exception {
        List<MusicApi.Item> items = MusicApi.radio(mAppContext, videoId, null);
        List<CandidateItem> out = new ArrayList<>(items.size());
        for (MusicApi.Item item : items) {
            CandidateItem c = toCandidate(item, "RADIO", videoId);
            if (c != null) out.add(c);
        }
        return out;
    }

    @NonNull
    @Override
    public List<CandidateItem> fetchSearchCandidates(@NonNull String query) throws Exception {
        List<MusicApi.Shelf> shelves = MusicApi.search(mAppContext, query, MusicApi.FILTERS[1]);
        return fromShelves(shelves, "SEARCH", query);
    }

    @NonNull
    @Override
    public List<CandidateItem> fetchLocalHistoryAndLibrary() {
        List<CandidateItem> out = new ArrayList<>();
        for (MusicApi.Shelf shelf : MeeTune.history(mAppContext)) {
            for (MusicApi.Item item : shelf.items) {
                CandidateItem c = toCandidate(item, "HISTORY", null);
                if (c != null) out.add(c);
            }
        }
        MusicApi.Shelf lib = MeeTuneLibrary.shelf(mAppContext);
        for (MusicApi.Item card : lib.items) {
            if (!MeeTuneLibrary.isPlaylist(card.browseId)) continue;
            for (MusicApi.Shelf s : MeeTuneLibrary.songs(mAppContext, card.browseId)) {
                for (MusicApi.Item item : s.items) {
                    CandidateItem c = toCandidate(item, "LIBRARY", card.browseId);
                    if (c != null) out.add(c);
                }
            }
        }
        return out;
    }

    @NonNull
    private static List<CandidateItem> fromShelves(
            @Nullable List<MusicApi.Shelf> shelves,
            @NonNull String source,
            @Nullable String seedReason) {
        List<CandidateItem> out = new ArrayList<>();
        if (shelves == null) return out;
        for (MusicApi.Shelf shelf : shelves) {
            if (shelf == null || shelf.header) continue;
            for (MusicApi.Item item : shelf.items) {
                CandidateItem c = toCandidate(item, source, seedReason);
                if (c != null) out.add(c);
            }
        }
        return out;
    }

    @Nullable
    private static CandidateItem toCandidate(
            @Nullable MusicApi.Item item,
            @NonNull String source,
            @Nullable String seedReason) {
        if (item == null || MusicApi.isNonMusicItem(item)) return null;
        int kind = item.kind == MusicApi.SONG ? 0 : 1;
        return new CandidateItem(
                item.videoId,
                item.playlistId,
                item.browseId,
                item.params,
                kind,
                item.title,
                item.subtitle,
                item.artist != null ? item.artist : MeeTune.artist(item.subtitle),
                item.artistId,
                item.album,
                item.albumId,
                item.art,
                item.duration,
                item.durationMs,
                item.musicVideoType,
                source,
                seedReason);
    }
}
