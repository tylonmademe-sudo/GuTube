package com.newtube.mobile.ui.playback;

import com.airbnb.lottie.LottieAnimationView;

import android.animation.AnimatorSet;
import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Outline;
import android.graphics.drawable.Drawable;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.TextureView;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.SeekBar;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.bumptech.glide.Glide;
import com.bumptech.glide.RequestBuilder;
import com.bumptech.glide.load.DecodeFormat;
import com.bumptech.glide.load.engine.DiskCacheStrategy;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItemFormatInfo;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Playlist;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.BrowsePresenter;
import com.liskovsoft.smartyoutubetv2.tv.R;
import com.newtube.mobile.player.Media3PlayerController;
import com.newtube.mobile.player.ShortsPeekPlayer;
import com.newtube.mobile.ui.common.GlassDrawable;
import com.newtube.mobile.ui.common.ShortsSeen;

import java.util.List;
import java.util.Locale;

/**
 * GUTUBE(shorts): the TikTok/YouTube-style vertical player, layered on the ordinary one. A video
 * from the Shorts tab ({@link Video#belongsToShorts()}) switches the watch screen into shorts mode:
 * the video fills the screen (the host resizes it), this overlay shows the channel row, title and
 * actions like YouTube's Shorts, and a vertical drag pages to the next / previous short. Tap
 * pauses, double tap likes (with a heart), hold is the player's own 2x. Looping and preloading
 * the next one come from the shared playback controllers.
 *
 * <p>Paging follows the finger 1:1 with the neighbour's portrait thumbnail (oar2, preloaded into
 * Glide's memory cache a moment after each short opens) sliding in behind it, as YouTube's pager
 * does; the thumbnail then covers the screen until the new short is bound, and the host's loading
 * still (same image, same cache key - {@link #portrait}) holds it until the first frame. With no
 * neighbour queued yet the drag only rubber-bands.</p>
 */
final class ShortsOverlay {
    interface Host {
        void onShortsModeChanged(boolean on);

        void playNextShort();

        void playPreviousShort();

        /** Hold (or drop) the playing short's last frame over the video while the next one opens. */
        void freezeShortFrame(boolean freeze);

        void openShortsComments();

        void openShortsMore();

        void openShortsDescription();

        void seekShortTo(long positionMs);

        void exitShorts();

        /** Mutes the shorts (or unmutes them); true when they are now muted. */
        boolean toggleShortsMute();

        void openShortsSearch();
    }

    /** The watch page's views the overlay mirrors and forwards to. */
    static final class Watch {
        View like;
        View dislike;
        View share;
        View save;
        View download;
        View subscribe;
        View channel;
        TextView likeCount;
        TextView commentsCount;
        TextView meta;
        TextView subscribeLabel;
        ImageView avatar;
    }

    private static final long OUT_MS = 220;
    private static final long IN_MS = 240;
    private static final float FLING_PX_PER_S = 1200f;
    /** No neighbour to page to: the drag gives a quarter of the finger's travel. */
    private static final float RUBBER_BAND = 0.25f;
    /**
     * GUTUBE(shorts): at once - a swipe inside the old 1.2 s found no neighbour warmed. The
     * thumbnails are small next to the short's first media chunks.
     */
    private static final long NEIGHBOUR_PRELOAD_DELAY_MS = 0;
    /** GUTUBE(shorts-rest): this long in Shorts without a break, and the next swipe gets a nudge. */
    private static final long REST_NUDGE_MS = 30 * 60 * 1000;
    /** The peek stays over a paged-to short until it is bound, or this long at most. */
    private static final long PEEK_COVER_MAX_MS = 2500;
    private static final int PORTRAIT_W = 720;
    private static final int PORTRAIT_H = 1280;
    /** Shorts left in the queue when the next page is asked for. */
    private static final int QUEUE_LOW = 8;
    private static final int LIKED_HEART_TINT = 0xFFFF2D55;

    private final View mOverlay;
    private final View mVideo;
    private final TextView mChannel;
    private final TextView mTitle;
    private final TextView mMeta;
    private final TextView mLikes;
    private final TextView mComments;
    private final TextView mSubscribe;
    private final TextView mSeekTime;
    private final ImageView mLikeIcon;
    private final ImageView mSaveIcon;
    private final TextView mSaveLabel;
    private final CountUp mLikesCountUp;
    private final CountUp mCommentsCountUp;
    private final CountUp mMetaCountUp;
    private final List<Runnable> mDetachCleanups = new java.util.ArrayList<>();
    private final ImageView mAvatar;
    private final ImageView mFlash;
    private final LottieAnimationView mHeart;
    private boolean mLiked;
    private boolean mMuted;
    private final ImageView mPeek;
    /** GUTUBE(shorts peek): the next short's real first frame, over its thumbnail (ShortsPeekPlayer). */
    private final TextureView mPeekFrame;
    private final ShortsPeekPlayer mPeekPlayer;
    /** The paged-to short whose first frame the peek still shows, until the player's own lands. */
    @Nullable
    private String mPeekCoverId;
    private final Runnable mUncover = this::uncover;
    /** Where the peek's frame waits while unused: far off screen, but laid out and drawn. */
    private static final float PARKED = 100_000f;
    private final SeekBar mProgress;
    private final Watch mWatch;
    private final Host mHost;
    private final TextView mHeader;
    private final View mDownload;
    private final View mMute;
    @Nullable
    private final ImageView mVolumeOn;
    @Nullable
    private final ImageView mVolumeOff;
    @Nullable
    private AnimatorSet mMuteOutAnim;
    @Nullable
    private AnimatorSet mMuteInAnim;
    @Nullable
    private ObjectAnimator mMuteShakeAnim;
    private final View mSearch;
    private final View mBack;
    private boolean mIsPlaying = true;
    private boolean mAvatarKnown;
    private Drawable mAvatarOrb;
    private boolean mInPip;
    private final Runnable mPreloadNeighbours = this::preloadNeighbours;
    private final Runnable mHidePeek = this::hidePeek;
    @Nullable
    private Video mCurrent;
    /** The queue's last short when the next page was asked for. */
    @Nullable
    private Video mPagedFrom;
    @Nullable
    private Video mPeekVideo;
    private int mPeekDir;
    private boolean mActive;
    /** GUTUBE(shorts-rest): when this run of Shorts began (or the last nudge). */
    private long mShortsSince;
    private boolean mCommentsOpen;
    private boolean mScrubbing;
    private long mDurationMs;
    /** A swipe committed: the old short slides away while the new one already opens under it. */
    private boolean mPaging;
    private boolean mPagingNext;
    private boolean mPagedOpen;
    private final Runnable mOpenPaged = this::openPaged;
    /** When in the slide the paged-to short opens (share of the slide's duration). */
    private static final float OPEN_AT_SLIDE = 0.4f;
    /** The new short's bind, held until the old one has slid away (its text slides with it). */
    @Nullable
    private Video mPendingBind;

    ShortsOverlay(@NonNull View root, @NonNull View video, @NonNull Host host, @NonNull Watch watch) {
        mOverlay = root.findViewById(R.id.mobile_shorts_overlay);
        mVideo = video;
        mHost = host;
        mWatch = watch;
        mChannel = root.findViewById(R.id.mobile_shorts_channel);
        mTitle = root.findViewById(R.id.mobile_shorts_title);
        mMeta = root.findViewById(R.id.mobile_shorts_meta);
        mLikes = root.findViewById(R.id.mobile_shorts_like_count);
        mComments = root.findViewById(R.id.mobile_shorts_comments_count);
        mSubscribe = root.findViewById(R.id.mobile_shorts_subscribe);
        mSeekTime = root.findViewById(R.id.mobile_shorts_seek_time);
        mLikeIcon = root.findViewById(R.id.mobile_shorts_like);
        mSaveIcon = root.findViewById(R.id.mobile_shorts_save);
        mSaveLabel = root.findViewById(R.id.mobile_shorts_save_label);
        mAvatar = root.findViewById(R.id.mobile_shorts_avatar);
        mFlash = root.findViewById(R.id.mobile_shorts_flash);
        mHeart = root.findViewById(R.id.mobile_shorts_heart);
        if (mHeart != null) {
            mHeart.setAnimation(R.raw.liked);
            mHeart.setRepeatCount(0);
        }
        mPeek = root.findViewById(R.id.mobile_shorts_peek);
        mPeekFrame = root.findViewById(R.id.mobile_shorts_peek_video);
        mPeekFrame.setTranslationY(PARKED);
        mPeekPlayer = new ShortsPeekPlayer(root.getContext(), mPeekFrame, this::onPeekFrame);
        mProgress = root.findViewById(R.id.mobile_shorts_progress);
        ShortsSeen.load(root.getContext());

        forward(R.id.mobile_shorts_like_group, watch.like);
        forward(R.id.mobile_shorts_share_group, watch.share);
        forward(R.id.mobile_shorts_save_group, watch.save);
        forward(R.id.mobile_shorts_download, watch.download);
        forward(R.id.mobile_shorts_subscribe, watch.subscribe);
        // The avatar and the name open the channel (#12: with no click of their own the tap fell
        // through to the video, where a double tap likes).
        forward(R.id.mobile_shorts_avatar, watch.channel);
        forward(R.id.mobile_shorts_channel, watch.channel);
        mHeader = mOverlay.findViewById(R.id.mobile_shorts_header);
        mDownload = mOverlay.findViewById(R.id.mobile_shorts_download);
        mMute = mOverlay.findViewById(R.id.mobile_shorts_mute);
        mVolumeOn = mMute != null ? mMute.findViewById(R.id.mobile_shorts_volume_on) : null;
        mVolumeOff = mMute != null ? mMute.findViewById(R.id.mobile_shorts_volume_off) : null;
        mSearch = mOverlay.findViewById(R.id.mobile_shorts_search);
        mBack = mOverlay.findViewById(R.id.mobile_shorts_back);

        mOverlay.findViewById(R.id.mobile_shorts_comments_group).setOnClickListener(v -> mHost.openShortsComments());
        mOverlay.findViewById(R.id.mobile_shorts_more_group).setOnClickListener(v -> mHost.openShortsMore());
        mOverlay.findViewById(R.id.mobile_shorts_back).setOnClickListener(v -> mHost.exitShorts());
        mOverlay.findViewById(R.id.mobile_shorts_search).setOnClickListener(v -> mHost.openShortsSearch());
        if (mMute != null) {
            mMute.setOnClickListener(v -> showMuted(mHost.toggleShortsMute(), true));
        }
        showMuted(false, false);

        // GUTUBE(shorts header): no pill; the word itself is glass, frosted white that thins toward
        // its foot (a vertical gradient over one line), with a soft shadow to read over any short.
        if (mHeader != null) {
            float line = mHeader.getLineHeight();
            mHeader.getPaint().setShader(new android.graphics.LinearGradient(0, 0, 0, line,
                    new int[] {0xFFFFFFFF, 0xE6FFFFFF, 0x80FFFFFF}, new float[] {0f, 0.45f, 1f},
                    android.graphics.Shader.TileMode.CLAMP));
            mHeader.setShadowLayer(6 * root.getResources().getDisplayMetrics().density, 0, 1, 0x66000000);
        }
        // GUTUBE(shorts description, issue #33): the title opens the Description panel, as YouTube's.
        mTitle.setOnClickListener(v -> mHost.openShortsDescription());

        round(mAvatar);
        mProgress.getThumb().mutate().setAlpha(0);
        applyProgressColor();
        mProgress.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (fromUser) {
                    mSeekTime.setText(time(progress * mDurationMs / 1000) + " / " + time(mDurationMs));
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {
                mScrubbing = true;
                bar.getThumb().setAlpha(255);
                mSeekTime.setVisibility(View.VISIBLE);
                showChrome(false); // YouTube clears the text while you scrub
            }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
                mScrubbing = false;
                bar.getThumb().setAlpha(0);
                mSeekTime.setVisibility(View.GONE);
                showChrome(true);
                if (mDurationMs > 0) {
                    mHost.seekShortTo(bar.getProgress() * mDurationMs / 1000);
                }
            }
        });

        mLikesCountUp = new CountUp(mLikes);
        mCommentsCountUp = new CountUp(mComments);
        mMetaCountUp = new CountUp(mMeta);
        mirror(watch.likeCount, text -> syncLikeCount(text));
        mirror(watch.commentsCount, text -> syncCommentsCount(text));
        mirror(watch.meta, text -> mMetaCountUp.show(text, currentId()));
        mirror(watch.subscribeLabel, mSubscribe::setText);
        mOverlay.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(@NonNull View v) {
            }

            @Override
            public void onViewDetachedFromWindow(@NonNull View v) {
                cancelHeart();
                mLikesCountUp.cancel();
                mCommentsCountUp.cancel();
                mMetaCountUp.cancel();
                if (mMuteOutAnim != null) {
                    mMuteOutAnim.cancel();
                    mMuteOutAnim = null;
                }
                if (mMuteInAnim != null) {
                    mMuteInAnim.cancel();
                    mMuteInAnim = null;
                }
                if (mMuteShakeAnim != null) {
                    mMuteShakeAnim.cancel();
                    mMuteShakeAnim = null;
                }
                if (mMute != null) mMute.animate().cancel();
                if (mVolumeOn != null) mVolumeOn.animate().cancel();
                if (mVolumeOff != null) mVolumeOff.animate().cancel();
                mOverlay.removeCallbacks(mOpenPaged);
                mOverlay.removeCallbacks(mUncover);
                mOverlay.removeCallbacks(mHidePeek);
                mOverlay.removeCallbacks(mPreloadNeighbours);
                for (Runnable cleanup : mDetachCleanups) {
                    cleanup.run();
                }
                mDetachCleanups.clear();
            }
        });
    }

    /** The portrait still of a short - one request shape for the peek, its preload and the host's still. */
    static RequestBuilder<Drawable> portrait(@NonNull Context context, @NonNull String videoId) {
        // fitCenter, not centerCrop: oar2 is the short's own aspect, and the views showing it crop
        // it into the video's box as the player crops the video - cropped twice, it jumped when
        // the video replaced it.
        return Glide.with(context.getApplicationContext())
                .load("https://i.ytimg.com/vi/" + videoId + "/oar2.jpg")
                .diskCacheStrategy(DiskCacheStrategy.ALL)
                .format(DecodeFormat.PREFER_RGB_565)
                .override(PORTRAIT_W, PORTRAIT_H)
                .fitCenter();
    }

    /**
     * A short fills a phone's screen (zoomed, YouTube's way), cropping a little off a 9:16 short's
     * sides. A tablet's screen is shaped too unlike a short for that: there a short follows the
     * zoom setting, so Default shows all of it - zoomed, a 4:5 short lost a fifth of its width (#25).
     * So does a phone held sideways, where filling would leave a band of the short's middle (#57).
     */
    static boolean fillsScreen(@NonNull Context context) {
        return context.getApplicationContext().getResources().getConfiguration().smallestScreenWidthDp < 600
                && context.getResources().getConfiguration().orientation != Configuration.ORIENTATION_LANDSCAPE;
    }

    /**
     * The peek takes the video's own box (between the system bars), so the still a swipe lands on
     * is framed exactly like the video that replaces it (both crop to fill where shorts play
     * zoomed, {@link #fillsScreen}).
     */
    void alignPeek(int top, int bottom) {
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) mPeek.getLayoutParams();
        if (lp.topMargin != top || lp.bottomMargin != bottom) {
            lp.topMargin = top;
            lp.bottomMargin = bottom;
            mPeek.setLayoutParams(lp);
            FrameLayout.LayoutParams frame = (FrameLayout.LayoutParams) mPeekFrame.getLayoutParams();
            frame.topMargin = top;
            frame.bottomMargin = bottom;
            mPeekFrame.setLayoutParams(frame);
        }
    }

    /** GUTUBE(shorts peek): decode the next short's first frame into the peek, ahead of the swipe. */
    void preparePeek(@NonNull MediaItemFormatInfo formatInfo, @NonNull Media3PlayerController controller) {
        if (mActive) {
            uncover();
            mPeekPlayer.prepare(formatInfo, controller);
        }
    }

    /**
     * The player's own first frame of {@code videoId} is on screen: the peek's stand-in goes.
     * True when it stood in (the caller drops its thumbnail at once, not in a fade over the video).
     */
    boolean onPictureVisible(@Nullable String videoId) {
        cancelHeart();
        if (mPeekCoverId != null && mPeekCoverId.equals(videoId)) {
            uncover();
            return true;
        }
        return false;
    }

    /** Frees the peek's decoder (the app left, or Shorts did). */
    void releasePeek() {
        uncover();
        mPeekPlayer.release();
    }

    boolean isActive() {
        return mActive;
    }

    /** GUTUBE(tv): one of the short's buttons has the remote's focus (Up and Down then move between them). */
    boolean holdsFocus() {
        View focus = mOverlay.findFocus();
        return focus != null && focus != mOverlay;
    }

    /** Shorts mode with the video filling the screen (not shrunk above the comments). */
    boolean isFullscreen() {
        return mActive && !mCommentsOpen;
    }

    boolean isCommentsOpen() {
        return mActive && mCommentsOpen;
    }

    /** The comments sheet takes the lower part of the screen; the short shrinks above it. */
    void setCommentsOpen(boolean open) {
        cancelHeart();
        mCommentsOpen = open;
        mOverlay.setVisibility(mActive && !open && !mInPip ? View.VISIBLE : View.GONE);
    }

    /** GUTUBE(shorts-pip): the PiP window shows only the short; the buttons come back on expand. */
    void setInPip(boolean pip) {
        cancelHeart();
        mInPip = pip;
        uncover();
        hidePeek();
        mOverlay.setVisibility(mActive && !mCommentsOpen && !pip ? View.VISIBLE : View.GONE);
    }

    /** Every setVideo: shorts mode follows the video that is playing now. */
    void bind(@Nullable Video item) {
        cancelHeart();
        boolean on = item != null && item.belongsToShorts();
        if (on && mPaging && !item.equals(mCurrent)) {
            mPendingBind = item;
            return;
        }
        if (!on) {
            // Left Shorts mid-slide: nothing to open or bind.
            mPagedOpen = true;
            mPendingBind = null;
            endPaging();
        }
        if (on) {
            boolean fresh = mCurrent == null || !mCurrent.equals(item);
            mCurrent = item;
            ShortsSeen.add(item.videoId);
            mChannel.setText(item.getAuthor());
            mTitle.setText(item.getTitle());
            if (fresh) {
                resetLikeScale();
                setLiked(false);
                setDisliked(false);
                setSaved(false);
                showMuted(mMuted, false);
                syncWatchCounts();
                com.newtube.mobile.ui.common.UsageStats.videoOpened();
                mTitle.setMaxLines(2);
                com.bumptech.glide.Glide.with(mAvatar).clear(mAvatar);
                mAvatarOrb = com.newtube.mobile.ui.common.ChannelAvatars.placeholder(item.getAuthor());
                mAvatar.setImageDrawable(mAvatarOrb); // the Home cards' breathing orb until it lands
                mAvatarKnown = false;
                showKnownAvatar(item);
                maybeNudgeRest();
                mOverlay.removeCallbacks(mPreloadNeighbours);
                mOverlay.postDelayed(mPreloadNeighbours, NEIGHBOUR_PRELOAD_DELAY_MS);
                pageQueueIfLow();
                if (mPeek.getVisibility() == View.VISIBLE && mPeekDir == 0) {
                    mOverlay.removeCallbacks(mHidePeek);
                    mOverlay.postDelayed(mHidePeek, 60); // the host's still has drawn by then
                }
            }
            // The watch page loads the channel avatar on its own schedule: copy it as it lands
            // (not at once for a new short - the watch page still shows the last one's then).
            if (!fresh) {
                copyAvatar();
            }
            mAvatar.postDelayed(this::copyAvatar, 400);
            mAvatar.postDelayed(this::copyAvatar, 1200);
            mAvatar.postDelayed(this::copyAvatar, 2500);
        }
        if (on != mActive) {
            mActive = on;
            mShortsSince = android.os.SystemClock.elapsedRealtime();
            mCommentsOpen = false;
            mOverlay.setVisibility(on && !mInPip ? View.VISIBLE : View.GONE);
            if (!on) {
                mCurrent = null;
                releasePeek();
                hidePeek();
                mVideo.setTranslationY(0f);
                mVideo.setAlpha(1f);
            }
            mHost.onShortsModeChanged(on);
        }
        if (on) {
            applyPlayingState(mIsPlaying, false);
        }
    }

    // ponytail: counts from entering Shorts, app in the background included; track resumed time if that nags.
    private void maybeNudgeRest() {
        long now = android.os.SystemClock.elapsedRealtime();
        if (!mActive || now - mShortsSince < REST_NUDGE_MS) {
            return;
        }
        mShortsSince = now; // once per half hour
        com.newtube.mobile.ui.common.Haptics.watch(new com.google.android.material.dialog.MaterialAlertDialogBuilder(
                mOverlay.getContext(), R.style.MobileAlertDialog)
                .setTitle(R.string.mobile_shorts_rest_title)
                .setMessage(R.string.mobile_shorts_rest_message)
                .setPositiveButton(R.string.mobile_shorts_rest_ok, null)
                .show());
    }

    void setLiked(boolean liked) {
        mLiked = liked;
        if (mLikeIcon != null) {
            mLikeIcon.setSelected(liked);
            mLikeIcon.setImageResource(liked
                    ? R.drawable.ic_shorts_like_filled_rounded
                    : R.drawable.ic_shorts_like_outline_rounded);
            mLikeIcon.setImageTintList(android.content.res.ColorStateList.valueOf(
                    liked ? LIKED_HEART_TINT : android.graphics.Color.WHITE));
            if (!liked) {
                resetLikeScale();
            }
        }
    }

    void popLikeIcon() {
        if (mLikeIcon == null) {
            return;
        }
        mLikeIcon.animate().cancel();
        mLikeIcon.setScaleX(1f);
        mLikeIcon.setScaleY(1f);
        mLikeIcon.animate()
                .scaleX(1.18f)
                .scaleY(1.18f)
                .setDuration(110)
                .setInterpolator(new DecelerateInterpolator())
                .withEndAction(() -> {
                    if (mLikeIcon != null && mLiked) {
                        mLikeIcon.animate()
                                .scaleX(1f)
                                .scaleY(1f)
                                .setDuration(170)
                                .setInterpolator(new OvershootInterpolator(2.0f))
                                .start();
                    } else {
                        resetLikeScale();
                    }
                })
                .start();
    }

    private void resetLikeScale() {
        if (mLikeIcon != null) {
            mLikeIcon.animate().cancel();
            mLikeIcon.setScaleX(1f);
            mLikeIcon.setScaleY(1f);
        }
    }

    void setDisliked(boolean disliked) {
        if (disliked && mLikeIcon != null) {
            mLiked = false;
            mLikeIcon.setSelected(false);
            mLikeIcon.setImageResource(R.drawable.ic_shorts_like_outline_rounded);
            mLikeIcon.setImageTintList(android.content.res.ColorStateList.valueOf(android.graphics.Color.WHITE));
            resetLikeScale();
        }
    }

    void setSaved(boolean saved) {
        if (mSaveIcon != null) {
            mSaveIcon.setSelected(saved);
            mSaveIcon.setImageResource(saved
                    ? R.drawable.ic_shorts_save_rounded
                    : R.drawable.ic_shorts_save_outline_rounded);
        }
        if (mSaveLabel != null) {
            mSaveLabel.setText(saved ? R.string.mobile_watch_saved : R.string.mobile_watch_save);
        }
    }

    void setSubscribed(boolean subscribed) {
        mSubscribe.setSelected(subscribed);
        mSubscribe.setText(subscribed ? R.string.mobile_watch_subscribed : R.string.mobile_watch_subscribe);
    }

    void cancelHeart() {
        if (mHeart != null) {
            mHeart.animate().cancel();
            mHeart.removeAllAnimatorListeners();
            mHeart.cancelAnimation();
            mHeart.setProgress(0f);
            mHeart.setAlpha(0f);
            mHeart.setVisibility(View.GONE);
        }
    }

    void setPlaying(boolean playing) {
        if (mIsPlaying == playing) {
            return;
        }
        mIsPlaying = playing;
        applyPlayingState(playing, true);
    }

    private void applyPlayingState(boolean playing, boolean animate) {
        if (!mActive) {
            return;
        }
        View[] dynamicViews = new View[] {mHeader, mDownload, mMute};
        if (playing) {
            // While Playing (Clean Immersive Mode):
            // Smoothly fade out (200ms) Shorts title, Mute button, and Download button
            for (View v : dynamicViews) {
                if (v == null) continue;
                v.animate().cancel();
                if (animate && v.getVisibility() == View.VISIBLE) {
                    v.animate().alpha(0f).setDuration(200).withEndAction(() -> {
                        v.setVisibility(View.GONE);
                    }).start();
                } else {
                    v.setAlpha(0f);
                    v.setVisibility(View.GONE);
                }
            }
        } else {
            // When Paused (Full Controls Mode):
            // Smoothly fade in (220ms) full top bar
            for (View v : dynamicViews) {
                if (v == null) continue;
                v.animate().cancel();
                v.setVisibility(View.VISIBLE);
                if (animate) {
                    v.animate().alpha(1f).setDuration(220).start();
                } else {
                    v.setAlpha(1f);
                }
            }
        }
        // Minimal borderless top icons visible: Back on top-left, Search on top-right
        if (mBack != null) {
            mBack.setVisibility(View.VISIBLE);
            mBack.setAlpha(1f);
        }
        if (mSearch != null) {
            mSearch.setVisibility(View.VISIBLE);
            mSearch.setAlpha(1f);
        }
    }

    /** GUTUBE(burst): where a like or a subscribe made in Shorts splashes. */
    View likeIcon() {
        return mLikeIcon;
    }

    @Nullable
    View dislikeIcon() {
        return null;
    }

    View subscribeButton() {
        return mSubscribe;
    }

    void setProgress(long positionMs, long durationMs) {
        if (mActive && !mScrubbing && !mPaging) {
            mDurationMs = durationMs;
            mProgress.setProgress(durationMs > 0 ? (int) (positionMs * 1000 / durationMs) : 0);
        }
    }

    /** The tap's answer: a circular play or pause glyph that pops up in the middle and fades. */
    void flashPlayState(boolean playing) {
        mFlash.setImageResource(playing ? R.drawable.ic_player_play : R.drawable.ic_player_pause);
        mFlash.animate().cancel();
        mFlash.setVisibility(View.VISIBLE);
        mFlash.setAlpha(1f);
        mFlash.setScaleX(0.85f);
        mFlash.setScaleY(0.85f);
        mFlash.animate().scaleX(1f).scaleY(1f).setStartDelay(0).setDuration(90).withEndAction(() ->
                mFlash.animate().alpha(0f).setStartDelay(220).setDuration(140).withEndAction(() -> {
                    mFlash.setVisibility(View.GONE);
                }).start()).start();
    }

    /**
     * Double tap: YouTube-style adaptive Lottie like animation at touch coordinates
     * with natural dynamic angle/tilt and edge clamping to prevent clipping.
     */
    void popHeart(float posX, float posY) {
        if (mHeart == null) return;

        cancelHeart();

        float width = mOverlay.getWidth() > 0 ? mOverlay.getWidth() : 1080f;
        float height = mOverlay.getHeight() > 0 ? mOverlay.getHeight() : 1920f;
        float density = mOverlay.getResources().getDisplayMetrics().density;

        // Heart bounds: 190dp x 190dp
        float halfSize = 95f * density;

        // Screen boundaries safety margin to prevent clipping off screen edges:
        float minX = halfSize + 12f * density;
        float maxX = Math.max(minX, width - halfSize - 12f * density);
        float minY = halfSize + 48f * density;
        float maxY = Math.max(minY, height - halfSize - 80f * density);

        float clampedX = (posX >= 0) ? Math.max(minX, Math.min(maxX, posX)) : (width / 2f);
        float clampedY = (posY >= 0) ? Math.max(minY, Math.min(maxY, posY)) : (height / 2f);

        // Position centered on touch coordinates (relative to center layout gravity)
        mHeart.setTranslationX(clampedX - width / 2f);
        mHeart.setTranslationY(clampedY - height / 2f);

        // YouTube-style natural adaptive tilt angle based on tap location:
        // Left side taps tilt counter-clockwise (-12° to -18°), right side taps tilt clockwise (+12° to +18°),
        // with subtle vertical modulation matching hand/thumb ergonomics.
        float normX = (clampedX - width / 2f) / (width / 2f); // -1.0 (left) to 1.0 (right)
        float normY = (clampedY - height / 2f) / (height / 2f); // -1.0 (top) to 1.0 (bottom)
        float baseTilt = normX * 18f;
        float verticalMod = -normY * 4f * Math.signum(normX);
        float angle = Math.max(-22f, Math.min(22f, baseTilt + verticalMod));
        mHeart.setRotation(angle);

        // Initial pop-in scale & state
        mHeart.setVisibility(View.VISIBLE);
        mHeart.setAlpha(1f);
        mHeart.setScaleX(0.5f);
        mHeart.setScaleY(0.5f);

        // Start Lottie burst animation
        mHeart.setRepeatCount(0);
        mHeart.setFrame(0);
        mHeart.setSpeed(1.35f);
        mHeart.playAnimation();

        // Spring entrance scale
        mHeart.animate()
                .scaleX(1.0f)
                .scaleY(1.0f)
                .setDuration(280)
                .setInterpolator(new OvershootInterpolator(2.0f))
                .start();

        // Fade out and hide when Lottie animation finishes
        mHeart.addAnimatorListener(new android.animation.AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(android.animation.Animator animation) {
                mHeart.animate()
                        .alpha(0f)
                        .scaleX(0.85f)
                        .scaleY(0.85f)
                        .setDuration(160)
                        .withEndAction(() -> {
                            mHeart.setVisibility(View.GONE);
                            mHeart.setAlpha(0f);
                            mHeart.setProgress(0f);
                        })
                        .start();
            }
        });
    }

    void popHeart() {
        popHeart(-1f, -1f);
    }

    /** The short follows the finger; the neighbour's thumbnail comes in behind it. */
    void drag(float dy) {
        cancelHeart();
        int dir = dy < 0 ? 1 : dy > 0 ? -1 : 0; // finger up: the next short comes up from below
        if (mPaging) {
            mVideo.animate().cancel(); // a new swipe inside the slide: land the last one first
            endPaging();
        }
        if (dir != mPeekDir) {
            showPeek(dir);
        }
        mVideo.animate().cancel();
        mVideo.setTranslationY(mPeekVideo != null ? dy : dy * RUBBER_BAND);
    }

    void release(float dy, float yVelocity) {
        cancelHeart();
        float height = Math.max(1, mVideo.getHeight());
        boolean far = Math.abs(dy) > height * 0.18f;
        boolean fling = Math.abs(yVelocity) > FLING_PX_PER_S && Math.signum(yVelocity) == Math.signum(dy);
        if (dy == 0 || mPeekVideo == null || !(far || fling)) {
            mVideo.animate().translationY(0f).setDuration(IN_MS).setInterpolator(new DecelerateInterpolator())
                    .withEndAction(this::hidePeek).start();
            return;
        }
        boolean next = dy < 0;
        float left = 1f - Math.min(1f, Math.abs(mVideo.getTranslationY()) / height);
        long duration = Math.max(90, (long) (OUT_MS * left));
        // The next short opens while the old one is still sliding away (it used to start only once
        // the slide was over, so every swipe waited the slide plus the open). Not at the very lift:
        // the open's main-thread work would stutter the slide where it moves fastest. At 40% of the
        // slide (~65% of its travel) the rest is the slow tail, where a dropped frame does not show.
        mPaging = true;
        mPagingNext = next;
        mPagedOpen = false;
        mOverlay.postDelayed(mOpenPaged, (long) (duration * OPEN_AT_SLIDE));
        mVideo.animate().translationY(next ? -height : height).setDuration(duration)
                .setInterpolator(new DecelerateInterpolator())
                .withEndAction(this::endPaging).start();
    }

    /**
     * GUTUBE(issue #134): the short ended with Loop shorts off - the next one slides up as if
     * swiped (it opens from the slide). False with no next short queued: the caller opens it.
     */
    boolean pageNext() {
        cancelHeart();
        if (mPaging) {
            return true;
        }
        showPeek(1);
        if (mPeekVideo == null) {
            return false;
        }
        release(-Math.max(1, mVideo.getHeight()), 0);
        return true;
    }

    /** The paged-to short opens, under the paged-away one's frozen last frame. */
    private void openPaged() {
        cancelHeart();
        if (!mPaging || mPagedOpen) {
            return;
        }
        mPagedOpen = true;
        mHost.freezeShortFrame(true);
        if (mPagingNext) {
            mHost.playNextShort();
        } else {
            mHost.playPreviousShort();
        }
    }

    /** GUTUBE(progress colour): the scrub line and its thumb in the Shorts colour, white by default. */
    private void applyProgressColor() {
        android.content.res.ColorStateList tint = com.newtube.mobile.ui.common.ProgressColor.shorts(mProgress.getContext()) == com.newtube.mobile.ui.common.ProgressColor.DEFAULT
                ? null : android.content.res.ColorStateList.valueOf(com.newtube.mobile.ui.common.ProgressColor.shortsColors(mProgress.getContext())[0]);
        mProgress.setProgressTintList(tint);
        mProgress.setThumbTintList(tint);
    }

    /** The slide is over (or cut short): the new short takes the screen. */
    private void endPaging() {
        cancelHeart();
        if (!mPaging) {
            return;
        }
        mOverlay.removeCallbacks(mOpenPaged);
        openPaged(); // a slide cut short before its open: open now
        mPaging = false;
        resetLikeScale();
        mProgress.setProgress(0);
        applyProgressColor();
        // The thumbnail now fills the screen: it stays there, over the new short's opening video,
        // until the new one is bound (bind hides it) - by now usually already playing under it.
        mPeekDir = 0;
        mPeek.setTranslationY(0f);
        // GUTUBE(shorts peek): a real frame that came in with the swipe stays over the paged-to
        // short until the player's own first frame of it (onPictureVisible). A frame still standing
        // in for the LAST paged-to short (a swipe inside its open) is not this one: park it.
        boolean frame = mPeekCoverId == null && mPeekVideo != null && mPeekFrame.getTranslationY() != PARKED;
        mOverlay.removeCallbacks(mUncover);
        mPeekCoverId = frame ? mPeekVideo.videoId : null;
        mPeekFrame.setTranslationY(frame ? 0f : PARKED);
        if (frame) {
            mOverlay.postDelayed(mUncover, PEEK_COVER_MAX_MS);
        }
        mVideo.setTranslationY(0f);
        mOverlay.removeCallbacks(mHidePeek);
        mOverlay.postDelayed(mHidePeek, PEEK_COVER_MAX_MS);
        mHost.freezeShortFrame(false);
        Video pending = mPendingBind;
        mPendingBind = null;
        if (pending != null) {
            bind(pending);
            // Its still (or already its video) has been under the frozen frame since the open.
            hidePeek();
        }
    }

    /** GUTUBE(shorts): a held short shows only itself - every button and line fades until the finger lifts. */
    void setClean(boolean clean) {
        if (clean) {
            cancelHeart();
        }
        mOverlay.animate().cancel();
        mOverlay.animate().alpha(clean ? 0f : 1f).setDuration(150).start();
    }

    private void showChrome(boolean show) {
        for (int id : new int[] {R.id.mobile_shorts_info, R.id.mobile_shorts_actions}) {
            mOverlay.findViewById(id).animate().alpha(show ? 1f : 0f).setDuration(150).start();
        }
    }

    private void showPeek(int dir) {
        mPeekDir = dir;
        mPeekVideo = dir != 0 ? neighbour(dir) : null;
        if (mPeekVideo == null || mPeekVideo.videoId == null) {
            mPeekVideo = null;
            mPeek.setVisibility(View.GONE);
            syncPeekFrame();
            return;
        }
        mOverlay.removeCallbacks(mHidePeek);
        // Whole where the video is whole (#25), and the phone can turn under a short (#57).
        boolean fill = fillsScreen(mPeek.getContext());
        mPeek.setScaleType(fill ? ImageView.ScaleType.CENTER_CROP : ImageView.ScaleType.FIT_CENTER);
        mPeekPlayer.setCrop(fill);
        float height = mVideo.getHeight();
        mPeek.setTranslationY(dir > 0 ? height : -height);
        mPeek.setVisibility(View.VISIBLE);
        portrait(mPeek.getContext(), mPeekVideo.videoId).into(mPeek);
        syncPeekFrame();
    }

    /** The neighbour's real frame rides in over its thumbnail when the peek player holds it. */
    private void syncPeekFrame() {
        if (mPeekCoverId != null) {
            return; // still standing in for the short on screen (the same picture as under it)
        }
        boolean show = mPeekVideo != null && mPeekPlayer.hasFrame(mPeekVideo.videoId);
        mPeekFrame.setTranslationY(show ? mPeek.getTranslationY() : PARKED);
    }

    /** A frame landed mid-swipe: it takes over from the thumbnail at once. */
    private void onPeekFrame(@NonNull String videoId) {
        if (mPeekDir != 0 && mPeekVideo != null && videoId.equals(mPeekVideo.videoId)) {
            syncPeekFrame();
        }
    }

    private void uncover() {
        mOverlay.removeCallbacks(mUncover);
        if (mPeekCoverId != null) {
            mPeekCoverId = null;
            syncPeekFrame();
        }
    }

    private void hidePeek() {
        cancelHeart();
        mOverlay.removeCallbacks(mHidePeek);
        mPeekDir = 0;
        mPeekVideo = null;
        mPeek.setVisibility(View.GONE);
        syncPeekFrame(); // parks the frame, unless it stands in for the paged-to short
    }

    /** The short {@code step} places from this one in the queue the Shorts tab built, or null. */
    @Nullable
    private Video neighbour(int step) {
        List<Video> queue = Playlist.instance().getAll();
        int at = mCurrent != null ? queue.indexOf(mCurrent) : -1;
        int to = at + step;
        return at >= 0 && to >= 0 && to < queue.size() ? queue.get(to) : null;
    }

    /**
     * GUTUBE(shorts feed): this close to the queue's end, the Shorts tab fetches its next page, which
     * joins the queue (MobileBrowseActivity.extendShortsQueue) well before the swipe gets there.
     * Before, the queue only grew while the hidden grid behind the player was short of cards.
     */
    private void pageQueueIfLow() {
        List<Video> queue = Playlist.instance().getAll();
        Video last = queue.isEmpty() ? null : queue.get(queue.size() - 1);
        if (last == null || !last.belongsToShorts() || neighbour(QUEUE_LOW) != null) {
            return;
        }
        // GUTUBE(issue #227): a Home shelf's queue grows from the Shorts feed; Home itself has no page for it.
        if (!com.newtube.mobile.ui.common.ShortsFeedTail.extend() && last != mPagedFrom) {
            mPagedFrom = last; // one request per page
            BrowsePresenter.instance(mOverlay.getContext().getApplicationContext()).onScrollEnd(last);
        }
    }

    /** Warm Glide's memory cache with the shorts a swipe can reach, so the peek is there at once. */
    private void preloadNeighbours() {
        if (!mActive) {
            return;
        }
        for (int step : new int[] {1, -1, 2, 3}) {
            Video video = neighbour(step);
            if (video != null && video.videoId != null) {
                portrait(mOverlay.getContext(), video.videoId).preload();
            }
        }
    }

    /** GUTUBE(card avatars): the channel's avatar at once, from ChannelAvatars, not the watch page. */
    private void showKnownAvatar(Video item) {
        android.content.Context context = mAvatar.getContext();
        String url = com.newtube.mobile.ui.common.ChannelAvatars.get(context, item.channelId, item.getAuthor());
        if (url != null) {
            loadAvatar(url);
        } else {
            com.newtube.mobile.ui.common.ChannelAvatars.fetch(context, item.channelId, item.getAuthor(),
                    () -> item.equals(mCurrent), found -> {
                // GUTUBE(issue #172): the lookup can return after the player is destroyed.
                if (item.equals(mCurrent) && mAvatar.isAttachedToWindow()) {
                    loadAvatar(found);
                }
            }, true);
        }
    }

    private void loadAvatar(String url) {
        mAvatarKnown = true;
        com.bumptech.glide.Glide.with(mAvatar).load(url).circleCrop().placeholder(mAvatarOrb)
                .error(mAvatarOrb).transition(com.newtube.mobile.ui.common.ChannelAvatars.FADE).into(mAvatar);
    }

    private void copyAvatar() {
        if (mAvatarKnown) {
            return; // already the channel's own picture
        }
        Drawable avatar = mWatch.avatar != null ? mWatch.avatar.getDrawable() : null;
        if (avatar != null && avatar.getConstantState() != null) {
            mAvatar.setImageDrawable(avatar.getConstantState().newDrawable().mutate());
        }
    }

    private static void round(View view) {
        view.setClipToOutline(true);
        view.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline outline) {
                outline.setOval(0, 0, v.getWidth(), v.getHeight());
            }
        });
    }

    private static String time(long ms) {
        long s = Math.max(0, ms / 1000);
        return String.format(Locale.US, "%d:%02d", s / 60, s % 60);
    }

    private void syncLikeCount(@Nullable CharSequence text) {
        if (mLikes == null) {
            return;
        }
        mLikesCountUp.show(isCount(text) ? text
                : mLikes.getContext().getString(R.string.mobile_watch_like), currentId());
    }

    private void syncCommentsCount(@Nullable CharSequence text) {
        if (mComments == null) {
            return;
        }
        mCommentsCountUp.show(isCount(text) ? text
                : mComments.getContext().getString(R.string.mobile_comments_title), currentId());
    }

    private void syncWatchCounts() {
        if (mWatch.likeCount != null) {
            syncLikeCount(mWatch.likeCount.getText());
        }
        if (mWatch.commentsCount != null) {
            syncCommentsCount(mWatch.commentsCount.getText());
        }
        if (mWatch.meta != null) {
            mMetaCountUp.show(mWatch.meta.getText(), currentId());
        }
    }

    /** A count has digits; the placeholder and "N/A" (counts hidden by the channel) don't. */
    private static boolean isCount(@Nullable CharSequence text) {
        return text != null && text.toString().matches(".*\\d.*");
    }

    private interface OnText {
        void set(CharSequence text);
    }

    @Nullable
    private String currentId() {
        return mCurrent != null ? mCurrent.videoId : null;
    }

    /**
     * GUTUBE(shorts counts): a short's count runs up from 0 to itself (fast, easing out) the first
     * time it shows for that short, "2.7K" as 0.0K..2.7K; later changes (a like) just change.
     */
    static final class CountUp {
        private static final long DURATION_MS = 600;
        private static final java.util.regex.Pattern NUMBER = java.util.regex.Pattern.compile("\\d+(?:[.,]\\d+)*");

        private final TextView mView;
        private final StringBuilder mBuf = new StringBuilder(24);
        private final StringBuilder mLastShown = new StringBuilder(24);
        private final char[] mDigits = new char[32];
        @Nullable
        private String mShownFor;
        @Nullable
        private ValueAnimator mRun;
        @Nullable
        private CharSequence mTarget;

        CountUp(TextView view) {
            mView = view;
        }

        void cancel() {
            if (mRun != null) {
                mRun.cancel();
                mRun = null;
            }
        }

        void show(@Nullable CharSequence text, @Nullable String videoId) {
            // the player re-sets the like count with the same text (bind, metadata, rating): keep counting
            if (mRun != null && mRun.isRunning() && TextUtils.equals(text, mTarget)) {
                return;
            }
            mTarget = text;
            if (mRun != null) {
                mRun.cancel();
                mRun = null;
            }
            java.util.regex.Matcher m = text != null ? NUMBER.matcher(text) : null;
            if (m == null || !m.find() || videoId == null || videoId.equals(mShownFor)) {
                mLastShown.setLength(0);
                if (text != null) {
                    mLastShown.append(text);
                }
                mView.setText(text);
                return;
            }
            mShownFor = videoId;
            String num = m.group();
            // the last separator is a decimal mark unless three digits follow it ("1,234" vs "2,7")
            int sep = Math.max(num.lastIndexOf('.'), num.lastIndexOf(','));
            int decimals = sep >= 0 && num.length() - sep - 1 != 3 ? num.length() - sep - 1 : 0;
            char point = decimals > 0 ? num.charAt(sep) : '.';
            char group = decimals == 0 && sep >= 0 ? num.charAt(sep) : point == '.' ? ',' : '.';
            double target = Double.parseDouble(num.replace(String.valueOf(group), "").replace(point, '.'));
            boolean hasGrouping = num.indexOf(group) >= 0;
            int matchStart = m.start();
            int matchEnd = m.end();
            mLastShown.setLength(0);
            mRun = ValueAnimator.ofFloat(0f, 1f).setDuration(DURATION_MS);
            mRun.setInterpolator(new DecelerateInterpolator(2f));
            mRun.addUpdateListener(a -> applyFrame(text, matchStart, matchEnd, target, decimals, point, group, hasGrouping, a.getAnimatedFraction()));
            mRun.start();
        }

        void applyFrame(
                CharSequence text,
                int matchStart,
                int matchEnd,
                double target,
                int decimals,
                char point,
                char group,
                boolean hasGrouping,
                float fraction) {
            if (fraction >= 1f) {
                if (!TextUtils.equals(mLastShown, text)) {
                    mLastShown.setLength(0);
                    mLastShown.append(text);
                    mView.setText(text); // exactly the source's text at the end
                }
                return;
            }
            mBuf.setLength(0);
            if (matchStart > 0) {
                mBuf.append(text, 0, matchStart);
            }
            appendFormattedNumber(mBuf, target * Math.max(0f, fraction), decimals, point, group, hasGrouping, mDigits);
            if (matchEnd < text.length()) {
                mBuf.append(text, matchEnd, text.length());
            }
            if (TextUtils.equals(mBuf, mLastShown)) {
                return;
            }
            mLastShown.setLength(0);
            mLastShown.append(mBuf);
            mView.setText(mBuf.toString());
        }

        private static void appendFormattedNumber(
                StringBuilder out,
                double value,
                int decimals,
                char point,
                char group,
                boolean hasGrouping,
                char[] scratch) {
            int clampedDecimals = Math.min(decimals, 9);
            long scale = 1L;
            for (int i = 0; i < clampedDecimals; i++) {
                scale *= 10L;
            }
            long scaled = Math.round(value * scale);
            long intPart = scaled / scale;
            long fracPart = scaled % scale;

            int len = 0;
            int groupDigits = 0;
            if (intPart == 0L) {
                scratch[len++] = '0';
            } else {
                while (intPart > 0L && len < scratch.length) {
                    if (hasGrouping && groupDigits == 3) {
                        scratch[len++] = group;
                        groupDigits = 0;
                    }
                    scratch[len++] = (char) ('0' + (intPart % 10L));
                    intPart /= 10L;
                    groupDigits++;
                }
            }
            for (int i = len - 1; i >= 0; i--) {
                out.append(scratch[i]);
            }
            if (clampedDecimals > 0) {
                out.append(point);
                long divisor = scale / 10L;
                while (divisor > 0L) {
                    out.append((char) ('0' + ((fracPart / divisor) % 10L)));
                    divisor /= 10L;
                }
            }
        }
    }

    private void mirror(@Nullable TextView source, OnText target) {
        if (source == null) {
            return;
        }
        target.set(source.getText());
        TextWatcher watcher = new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                target.set(s);
            }
        };
        source.addTextChangedListener(watcher);
        mDetachCleanups.add(() -> source.removeTextChangedListener(watcher));
    }

    /** The mute button's look: dual-layer morph between volume_on and no_sound (~340ms when toggled). */
    void showMuted(boolean muted) {
        showMuted(muted, false);
    }

    private void showMuted(boolean muted, boolean animate) {
        mMuted = muted;
        if (mMute == null) {
            return;
        }
        mMute.setContentDescription(mMute.getContext().getString(
                muted ? R.string.mobile_shorts_unmute : R.string.mobile_shorts_mute));
        if (mMuteOutAnim != null) {
            mMuteOutAnim.cancel();
            mMuteOutAnim = null;
        }
        if (mMuteInAnim != null) {
            mMuteInAnim.cancel();
            mMuteInAnim = null;
        }
        if (mMuteShakeAnim != null) {
            mMuteShakeAnim.cancel();
            mMuteShakeAnim = null;
        }
        mMute.animate().cancel();
        mMute.setTranslationX(0f);
        if (mVolumeOn == null || mVolumeOff == null) {
            return;
        }
        mVolumeOn.animate().cancel();
        mVolumeOff.animate().cancel();

        ImageView in = muted ? mVolumeOff : mVolumeOn;
        ImageView out = muted ? mVolumeOn : mVolumeOff;
        if (!animate) {
            in.setAlpha(1f);
            in.setScaleX(1f);
            in.setScaleY(1f);
            in.setRotation(0f);
            out.setAlpha(0f);
            out.setScaleX(0.45f);
            out.setScaleY(0.45f);
            out.setRotation(0f);
            return;
        }

        float outRot = muted ? -24f : 24f;
        float inStartRot = muted ? 24f : -24f;

        mMuteOutAnim = new AnimatorSet();
        mMuteOutAnim.playTogether(
                ObjectAnimator.ofFloat(out, View.SCALE_X, out.getScaleX(), 0.45f),
                ObjectAnimator.ofFloat(out, View.SCALE_Y, out.getScaleY(), 0.45f),
                ObjectAnimator.ofFloat(out, View.ROTATION, out.getRotation(), outRot),
                ObjectAnimator.ofFloat(out, View.ALPHA, out.getAlpha(), 0f)
        );
        mMuteOutAnim.setDuration(220);
        mMuteOutAnim.setInterpolator(new PathInterpolator(0.4f, 0f, 0.2f, 1f));
        mMuteOutAnim.start();

        in.setAlpha(0f);
        in.setScaleX(0.45f);
        in.setScaleY(0.45f);
        in.setRotation(inStartRot);

        ObjectAnimator fadeIn = ObjectAnimator.ofFloat(in, View.ALPHA, 0f, 1f);
        fadeIn.setInterpolator(new DecelerateInterpolator());
        ObjectAnimator scaleX = ObjectAnimator.ofFloat(in, View.SCALE_X, 0.45f, 1f);
        ObjectAnimator scaleY = ObjectAnimator.ofFloat(in, View.SCALE_Y, 0.45f, 1f);
        ObjectAnimator rotateIn = ObjectAnimator.ofFloat(in, View.ROTATION, inStartRot, 0f);
        OvershootInterpolator spring = new OvershootInterpolator(1.45f);
        scaleX.setInterpolator(spring);
        scaleY.setInterpolator(spring);
        rotateIn.setInterpolator(spring);

        mMuteInAnim = new AnimatorSet();
        mMuteInAnim.playTogether(fadeIn, scaleX, scaleY, rotateIn);
        mMuteInAnim.setStartDelay(40);
        mMuteInAnim.setDuration(300);
        mMuteInAnim.start();

        if (muted) {
            float dp = mMute.getResources().getDisplayMetrics().density;
            mMuteShakeAnim = ObjectAnimator.ofFloat(mMute, View.TRANSLATION_X,
                    0f, -3f * dp, 3f * dp, -1.8f * dp, 1.2f * dp, 0f);
            mMuteShakeAnim.setStartDelay(40);
            mMuteShakeAnim.setDuration(280);
            mMuteShakeAnim.setInterpolator(new DecelerateInterpolator());
            mMuteShakeAnim.start();
        }
    }

    private void forward(int id, @Nullable View target) {
        View button = mOverlay.findViewById(id);
        if (button == null) {
            return;
        }
        if (target == null) {
            button.setVisibility(View.GONE);
        } else {
            button.setOnClickListener(v -> target.performClick());
        }
    }
}
