package com.newtube.mobile.ui.playback;

import android.annotation.SuppressLint;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.ListAdapter;
import androidx.recyclerview.widget.RecyclerView;

import com.bumptech.glide.Glide;
import com.bumptech.glide.load.DecodeFormat;
import com.bumptech.glide.load.engine.DiskCacheStrategy;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.prefs.MainUIData;
import com.liskovsoft.smartyoutubetv2.common.utils.ClickbaitRemover;
import com.liskovsoft.smartyoutubetv2.tv.R;

/**
 * Compact single-column "up next / related" list adapter for the watch page
 * ({@link MobilePlaybackActivity}). Mirrors {@code VideoCardAdapter}'s thumbnail/badge/progress
 * binding (Glide + {@code ClickbaitRemover} + {@code MainUIData} thumb quality) but with a
 * small horizontal row layout ({@code item_mobile_related_video}) instead of a full-width card.
 *
 * <p>Tapping a row routes the tapped {@link Video} to
 * {@code PlaybackPresenter.onSuggestionItemClicked(Video)} (via the click listener) which both
 * marks queue state and loads/plays the video in the same player.</p>
 */
public class RelatedVideoAdapter extends ListAdapter<Video, RelatedVideoAdapter.RelatedViewHolder> {

    public interface OnRelatedClickListener {
        /**
         * @param thumbnail the row's picture, so the player can show it in the video box at once
         *                  (NEWTUBE(motion)); null when the row has none
         */
        void onRelatedClick(Video video, @androidx.annotation.Nullable ImageView thumbnail);
    }

    /** NEWTUBE(touch-prefetch, experiment): a finger has rested on a row, see PressIntentDetector. */
    public interface OnRelatedPressListener {
        void onRelatedPress(Video video);
    }

    private final OnRelatedClickListener mClickListener;
    @androidx.annotation.Nullable
    private final OnRelatedPressListener mPressListener;
    private final long mPressIntentMs;
    /**
     * Video id to mark as "Now playing", or null for none. Only the queue list sets this - in the
     * Up-next list the playing video isn't present at all.
     */
    private String mCurrentVideoId;
    /** GUTUBE(list layout): full-width cards (item_mobile_related_card) instead of rows. */
    private boolean mCards;

    /** Set before the list binds (Customization > Video layout: Cards). */
    public RelatedVideoAdapter setCards(boolean cards) {
        mCards = cards;
        return this;
    }

    public RelatedVideoAdapter(OnRelatedClickListener clickListener) {
        this(clickListener, null, 0);
    }

    /** {@code pressListener} fires after {@code pressIntentMs} of a still finger; null/0 = off. */
    public RelatedVideoAdapter(OnRelatedClickListener clickListener,
            @androidx.annotation.Nullable OnRelatedPressListener pressListener, long pressIntentMs) {
        super(DIFF_CALLBACK);
        mClickListener = clickListener;
        mPressListener = pressIntentMs > 0 ? pressListener : null;
        mPressIntentMs = pressIntentMs;
    }

    /**
     * Marks one row as the playing one. Rebinds every row rather than diffing: the flag lives
     * outside the {@link Video} objects, so {@link #DIFF_CALLBACK} (identity-based by design)
     * cannot see it change, and both the OLD and the NEW current row need repainting.
     */
    public void setCurrentVideoId(String videoId) {
        if (android.text.TextUtils.equals(mCurrentVideoId, videoId)) {
            return;
        }

        String oldVideoId = mCurrentVideoId;
        mCurrentVideoId = videoId;
        java.util.List<Video> current = getCurrentList();
        for (int i = 0; i < current.size(); i++) {
            Video item = current.get(i);
            if (item != null && (android.text.TextUtils.equals(item.videoId, oldVideoId)
                    || android.text.TextUtils.equals(item.videoId, videoId))) {
                notifyItemChanged(i);
            }
        }
    }

    private static final DiffUtil.ItemCallback<Video> DIFF_CALLBACK = new DiffUtil.ItemCallback<Video>() {
        @Override
        public boolean areItemsTheSame(@NonNull Video oldItem, @NonNull Video newItem) {
            return oldItem.equals(newItem);
        }

        @Override
        @SuppressLint("DiffUtilEquals")
        public boolean areContentsTheSame(@NonNull Video oldItem, @NonNull Video newItem) {
            // Video.equals() is identity-like (IDs only). A new instance with the same ID can
            // carry refreshed metadata and must be rebound; the same instance needs no rebind.
            return oldItem == newItem;
        }
    };

    @NonNull
    @Override
    public RelatedViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext())
                .inflate(mCards ? R.layout.item_mobile_related_card : R.layout.item_mobile_related_video, parent, false);
        return new RelatedViewHolder(view, mClickListener, mPressListener, mPressIntentMs);
    }

    @Override
    public void onBindViewHolder(@NonNull RelatedViewHolder holder, int position) {
        Video video = getItem(position);
        boolean isCurrent = mCurrentVideoId != null && video != null
                && mCurrentVideoId.equals(video.videoId);
        holder.bind(video, isCurrent);
    }

    @Override
    public void onViewRecycled(@NonNull RelatedViewHolder holder) {
        super.onViewRecycled(holder);
        holder.unbind();
    }

    static class RelatedViewHolder extends RecyclerView.ViewHolder {
        private final ImageView mThumbnail;
        private final TextView mBadge;
        private final ProgressBar mWatchProgress;
        private final TextView mTitle;
        private final TextView mSubtitle;
        private Video mVideo;

        @SuppressLint("ClickableViewAccessibility") // observes only; the row's click still runs
        RelatedViewHolder(@NonNull View itemView, OnRelatedClickListener clickListener,
                @androidx.annotation.Nullable OnRelatedPressListener pressListener, long pressIntentMs) {
            super(itemView);

            mThumbnail = itemView.findViewById(R.id.related_thumbnail);
            mBadge = itemView.findViewById(R.id.related_badge);
            // GUTUBE(glass): the duration pill frosts the thumbnail, as on the Home cards.
            com.newtube.mobile.ui.common.GlassDrawable.apply(mBadge, itemView.findViewById(R.id.related_thumbnail_glass), 0);
            mWatchProgress = itemView.findViewById(R.id.related_watch_progress);
            mTitle = itemView.findViewById(R.id.related_title);
            mSubtitle = itemView.findViewById(R.id.related_subtitle);

            itemView.setOnClickListener(v -> {
                if (mVideo != null && clickListener != null) {
                    clickListener.onRelatedClick(mVideo, mThumbnail);
                }
            });
            // GUTUBE(issue #66): a hold opens the video's menu, the feeds' (queue, playlist, share...).
            itemView.setOnLongClickListener(v -> {
                if (mVideo == null) {
                    return false;
                }
                com.liskovsoft.smartyoutubetv2.common.app.presenters.dialogs.menu.VideoMenuPresenter
                        .instance(v.getContext()).showMenu(mVideo);
                return true;
            });
            // Issue #131: the list rows' overflow button; the card layout has none.
            View overflow = itemView.findViewById(R.id.related_overflow);
            if (overflow != null) {
                overflow.setOnClickListener(v -> {
                    if (mVideo != null) {
                        com.liskovsoft.smartyoutubetv2.common.app.presenters.dialogs.menu.VideoMenuPresenter
                                .instance(v.getContext()).showMenu(mVideo);
                    }
                });
            }

            if (pressListener != null) {
                PressIntentDetector detector = new PressIntentDetector(
                        android.view.ViewConfiguration.get(itemView.getContext()).getScaledTouchSlop(),
                        pressIntentMs,
                        new PressIntentDetector.Scheduler() {
                            @Override
                            public void postDelayed(Runnable task, long delayMs) {
                                itemView.postDelayed(task, delayMs);
                            }

                            @Override
                            public void remove(Runnable task) {
                                itemView.removeCallbacks(task);
                            }
                        },
                        () -> {
                            if (mVideo != null) {
                                pressListener.onRelatedPress(mVideo);
                            }
                        });
                itemView.setOnTouchListener((v, event) -> detector.onTouch(event));
            }
        }

        void bind(Video video, boolean isCurrent) {
            mVideo = video;
            Context context = itemView.getContext();

            mTitle.setText(video.getTitle());

            // Single subtitle line = "Channel • views • date" (Video.getSecondTitle()). Previously the
            // channel showed twice - once as its own byline (getAuthor(), which is just the channel token
            // extracted from the very same secondTitle) and again at the head of this metadata line, so
            // the two lines were identical whenever views/date were absent. Fall back to the bare channel
            // name when no secondTitle is available.
            CharSequence subtitle = video.getSecondTitle();
            if (subtitle == null || subtitle.length() == 0) {
                subtitle = video.getAuthor();
            }
            if (subtitle != null && subtitle.length() > 0) {
                mSubtitle.setText(subtitle);
                mSubtitle.setVisibility(View.VISIBLE);
            } else {
                mSubtitle.setVisibility(View.GONE);
            }

            bindBadge(video, isCurrent);
            bindProgress(video);
            bindThumbnail(context, video);
        }

        private void bindBadge(Video video, boolean isCurrent) {
            // The playing row takes over the badge slot: in a queue the duration matters far less
            // than knowing where you are, and this needs no extra view in the row layout.
            if (isCurrent) {
                mBadge.setText(R.string.mobile_watch_queue_now_playing);
                com.newtube.mobile.ui.browse.VideoCardAdapter.VideoViewHolder.badgeIcon(mBadge, null);
                mBadge.setVisibility(View.VISIBLE);
                return;
            }

            String badgeText;
            if (video.isLive) {
                badgeText = itemView.getContext().getString(R.string.badge_live);
            } else {
                badgeText = video.badge;
            }

            if (badgeText == null || badgeText.isEmpty()) {
                mBadge.setVisibility(View.GONE);
            } else {
                mBadge.setText(badgeText);
                com.newtube.mobile.ui.browse.VideoCardAdapter.VideoViewHolder.badgeIcon(mBadge, badgeText.equals(video.badge) ? video : null);
                mBadge.setVisibility(View.VISIBLE);
            }
        }

        private void bindProgress(Video video) {
            int progress = video.percentWatched > 0 && video.percentWatched < 1 ? 1 : Math.round(video.percentWatched);

            if (progress > 0 && progress <= 100 && com.newtube.mobile.ui.common.WatchedBar.isShown(itemView.getContext())) {
                mWatchProgress.setProgress(progress);
                mWatchProgress.setVisibility(View.VISIBLE);
            } else {
                mWatchProgress.setVisibility(View.GONE);
            }
        }

        private void bindThumbnail(Context context, Video video) {
            int thumbQuality = MainUIData.instance(context).getThumbQuality();
            String thumbnailUrl;
            if (video.altCardImageUrl != null) {
                thumbnailUrl = video.altCardImageUrl;
            } else if (thumbQuality != ClickbaitRemover.THUMB_QUALITY_DEFAULT) {
                thumbnailUrl = ClickbaitRemover.updateThumbnail(video, thumbQuality);
            } else if (!video.isLive && video.videoId != null && !video.videoId.isEmpty()) {
                thumbnailUrl = "https://i.ytimg.com/vi_webp/" + video.videoId + "/hq720.webp";
            } else if (video.bgImageUrl != null && !video.bgImageUrl.isEmpty()) {
                thumbnailUrl = video.bgImageUrl;
            } else if (video.videoId != null && !video.videoId.isEmpty()) {
                thumbnailUrl = "https://i.ytimg.com/vi/" + video.videoId + "/hq720.jpg";
            } else {
                thumbnailUrl = video.getCardImageUrl();
            }

            int w = relatedThumbWidthPx(context);
            int h = Math.round(w * 9f / 16f);

            com.bumptech.glide.RequestBuilder<android.graphics.drawable.Drawable> request = Glide.with(context)
                    .load(thumbnailUrl)
                    .diskCacheStrategy(DiskCacheStrategy.ALL)
                    .format(DecodeFormat.PREFER_ARGB_8888)
                    .override(w, h)
                    .centerCrop()
                    // Fade network loads in over the placeholder; cache hits skip the transition.
                    .transition(com.bumptech.glide.load.resource.drawable.DrawableTransitionOptions.withCrossFade(150));

            String lastFallbackUrl = video.bgImageUrl != null && !video.bgImageUrl.isEmpty()
                    ? video.bgImageUrl
                    : video.getCardImageUrl();
            if (lastFallbackUrl == null && video.videoId != null) {
                lastFallbackUrl = "https://i.ytimg.com/vi/" + video.videoId + "/hqdefault.jpg";
            }

            com.bumptech.glide.RequestBuilder<android.graphics.drawable.Drawable> lastFallback = null;
            if (lastFallbackUrl != null && !lastFallbackUrl.equals(thumbnailUrl)) {
                lastFallback = Glide.with(context)
                        .load(lastFallbackUrl)
                        .diskCacheStrategy(DiskCacheStrategy.ALL)
                        .format(DecodeFormat.PREFER_ARGB_8888)
                        .override(w, h)
                        .centerCrop();
            }

            String jpg720Url = video.videoId != null && !video.videoId.isEmpty()
                    ? "https://i.ytimg.com/vi/" + video.videoId + "/hq720.jpg"
                    : null;
            if (jpg720Url != null && !jpg720Url.equals(thumbnailUrl)) {
                com.bumptech.glide.RequestBuilder<android.graphics.drawable.Drawable> jpgFallback = Glide.with(context)
                        .load(jpg720Url)
                        .diskCacheStrategy(DiskCacheStrategy.ALL)
                        .format(DecodeFormat.PREFER_ARGB_8888)
                        .override(w, h)
                        .centerCrop();
                if (lastFallback != null && !lastFallbackUrl.equals(jpg720Url)) {
                    jpgFallback = jpgFallback.error(lastFallback);
                }
                request = request.error(jpgFallback);
            } else if (lastFallback != null) {
                request = request.error(lastFallback);
            }

            request.into(mThumbnail);
        }

        /** Row thumb width in real pixels, so the CDN rendition is chosen for THIS screen's density. */
        private int relatedThumbWidthPx(Context context) {
            return context.getResources().getDimensionPixelSize(
                    R.dimen.mobile_watch_related_thumb_width);
        }

        void unbind() {
            mVideo = null;
            Glide.with(itemView.getContext().getApplicationContext()).clear(mThumbnail);
        }
    }
}
