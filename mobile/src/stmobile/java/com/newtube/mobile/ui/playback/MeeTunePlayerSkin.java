package com.newtube.mobile.ui.playback;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.media.AudioManager;
import android.os.Build;
import android.provider.Settings;
import android.util.AttributeSet;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.exoplayer.ExoPlayer;

import com.bumptech.glide.Glide;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.tv.R;
import com.newtube.mobile.ui.common.Glass;
import com.newtube.mobile.ui.common.GlassView;
import com.newtube.mobile.ui.common.GlowProgressBar;
import com.newtube.mobile.ui.common.Haptics;
import com.newtube.mobile.ui.meetune.MeeTune;

import java.util.List;
import java.util.Locale;

/**
 * MEETUNE: the music look of {@link MobilePlaybackActivity}. The activity keeps owning the player
 * (so a song gets the video path's source planning and 403 recovery); this view only covers the
 * watch page while a MeeTune song plays and drives the player through {@link Controls}.
 */
public final class MeeTunePlayerSkin {
    interface Controls {
        long position();

        long duration();

        boolean playing();

        default boolean buffering() {
            return false;
        }

        /** A live stream (a 24/7 station): its seekable window grows while it plays, so no fixed length. */
        boolean live();

        void playPause();

        void seek(long positionMs);

        void previous();

        void next();

        void minimize();

        void cast();

        /** YouTube's suggestions: the queue page's list until the radio is in. */
        java.util.List<Video> related();

        /** A song tapped on the queue page plays now. */
        void play(Video video);

        void like();

        boolean liked();

        void more();

        @Nullable
        Format audioFormat();

        default void prepareVideoSource(com.liskovsoft.mediaserviceinterfaces.data.MediaItemFormatInfo formatInfo,
                                        java.util.function.Consumer<androidx.media3.exoplayer.source.MediaSource> onMain) {
            onMain.accept(null);
        }
    }

    private static final String TAG = "MeeTunePlayerSkin";
    private static final long TICK_MS = 250; // the sung line keeps up

    private final View mRoot;
    private final Controls mControls;
    private final ImageView mBg;
    @Nullable private final View mVideoGlow;
    @Nullable private final View mStage;
    private final Rect mCardBounds = new Rect();
    private int mLastStageW;
    private int mLastStageH;
    private int mLastArtH;
    private int mLastTopSafe;
    private boolean mVideoMode;
    @Nullable private String mTrackOmvVideoId;
    private int mArtGeneration;
    @Nullable private final GlassView mModePill;
    @Nullable private final View mModeIndicator;
    @Nullable private final TextView mModeSong;
    @Nullable private final TextView mModeVideo;
    @Nullable private AmbientGlow mVideoAmbientGlow;
    private boolean mCanvasFirstFrame;
    private final ImageView mArt;
    private final TextView mTitle;
    private final TextView mArtist;
    @Nullable private final TextView mMeta;
    @Nullable private final MeeTuneSeekState mSeekState;
    private final TextView mElapsed;
    private final TextView mRemaining;
    private final ImageView mPlay;
    private final android.graphics.drawable.GradientDrawable mPlayBg;
    private final ImageView mMute;
    @Nullable private final View mTopActionsPill;
    @Nullable private final View mMore;
    @Nullable private final GlassView mCloseGlass;
    @Nullable private final ImageView mCloseIcon;
    private final AudioManager mAudio;
    private int mSavedVolumeStep = -1;
    private int mLastMuteState = -1;
    private boolean mSeeking;
    private static final int NORMAL = 0;
    private static final int LYRICS = 1; // the lyrics over the controls
    private static final int FULL = 2; // the lyrics, the whole page
    private static final int QUEUE = 3; // what plays now and next, over the bar
    private static final long LEAD_MS = 300; // as LyricsSheet: a line lights as it starts
    private static final long HANDS_OFF_MS = 4_000;
    private int mMode = NORMAL;
    private final View mPage;
    private final View mPlayerPage;
    private final View mBottomStack;
    private final View mControlsColumn;
    @Nullable private final PlayerSpotlightFrame mSpotlightFrame;
    private final View mTitleRow;
    private final ScrollView mLyricsScroll;
    private final LinearLayout mLyricLines;
    private static final Interpolator POWER2_IN_OUT = t ->
            t < 0.5f ? 2f * t * t : 1f - 2f * (1f - t) * (1f - t);
    private static final Interpolator POWER2_OUT = t -> 1f - (1f - t) * (1f - t);
    private static final Interpolator CAPTION_INTERP = new PathInterpolator(0.16f, 1f, 0.3f, 1f);
    private static final Interpolator SEGMENT_INTERP = new PathInterpolator(0.2f, 0f, 0f, 1f);
    private static final Interpolator STAGE_MORPH_INTERP = new PathInterpolator(0.2f, 0f, 0f, 1f);
    private static final Interpolator CLOUD_SWIPE_INTERP = new PathInterpolator(0.22f, 1.0f, 0.36f, 1.0f);
    private static final Interpolator CLOUD_ADVANCE_INTERP = new PathInterpolator(0.37f, 0.0f, 0.63f, 1.0f);

    private final ImageView mHeadLike;
    private final ImageView mHeadMore;
    @Nullable private final ImageView mCardLike;
    @Nullable private final GlassView mSegmentBar;
    @Nullable private final View mSegmentIndicator;
    @Nullable private final View mSegmentDiv0;
    @Nullable private final View mSegmentDiv1;
    @Nullable private final ImageView mSegPlayerIcon;
    @Nullable private final TextView mSegPlayerLabel;
    @Nullable private final ImageView mSegLyricsIcon;
    @Nullable private final TextView mSegLyricsLabel;
    @Nullable private final ImageView mSegQueueIcon;
    @Nullable private final TextView mSegQueueLabel;
    @Nullable private final ImageView mMiniAvatar;
    @Nullable private final TextView mMiniCaption;
    @Nullable private final TextView mCardTitle;
    @Nullable private final TextView mCardArtist;
    @Nullable private final ImageView mQueueHeadArt;
    @Nullable private final TextView mQueueHeadTitle;
    @Nullable private ValueAnimator mPlayIconAnim;
    private boolean mHostActive = true;
    @Nullable private AmbientScrimDrawable mAmbientScrim;
    @Nullable
    private Lyrics mLyrics;
    /** The menu's Lyrics offset, this song's: a positive one lights each line sooner. */
    private long mLyricsOffset;
    private boolean mLyricsAsked;
    private int mSung = -2;
    private long mTouchedAt = -HANDS_OFF_MS;
    @Nullable
    private String mVideoId;
    private boolean mNextArtFetched;
    private int mNextArtGen;
    @Nullable
    private com.bumptech.glide.request.target.Target<Drawable> mNextPreloadTarget;
    @Nullable
    private com.bumptech.glide.request.target.Target<Drawable> mPrevPreloadTarget;
    @Nullable
    private FadeImage.CoverPair mPrevCoverPair;
    @Nullable
    private String mPrevCoverVideoId;
    @Nullable
    private FadeImage.CoverPair mNextCoverPair;
    @Nullable
    private String mNextCoverVideoId;
    @Nullable
    private String mSwitchedFromPreloadId;
    /** The play state the last update saw (null before the first). */
    @Nullable private Boolean mWasPlaying;

    /** Title stays completely locked across Play/Pause toggles (no translation, scale, or bounce). */
    private void popTitle(boolean playing) {
        if (mTitle != null) {
            mTitle.animate().cancel();
            mTitle.setScaleX(1f);
            mTitle.setScaleY(1f);
            mTitle.setTranslationY(0f);
        }
    }
    /** Songs whose maxresdefault/sddefault the next-song fetch found missing. */
    private static final java.util.Set<String> NO_MAXRES = java.util.Collections.synchronizedSet(new java.util.HashSet<>());
    private static final java.util.Set<String> NO_SDRES = java.util.Collections.synchronizedSet(new java.util.HashSet<>());

    private final Runnable mTick = new Runnable() {
        @Override
        public void run() {
            update();
            mRoot.postDelayed(this, TICK_MS);
        }
    };

    MeeTunePlayerSkin(ViewGroup parent, Controls controls) {
        mControls = controls;
        Context context = parent.getContext();
        mRoot = LayoutInflater.from(context).inflate(R.layout.meetune_player, parent, false);
        parent.addView(mRoot);
        mRoot.setElevation(100f); // over the watch page and its controls
        androidx.compose.ui.platform.ComposeView ambientView = mRoot.findViewById(R.id.meetune_player_ambient);
        if (ambientView != null) {
            ambientView.setVisibility(View.GONE);
        }
        mBg = mRoot.findViewById(R.id.meetune_player_bg);
        mVideoGlow = mRoot.findViewById(R.id.meetune_player_video_glow);
        mStage = mRoot.findViewById(R.id.meetune_player_stage);
        mModePill = mRoot.findViewById(R.id.meetune_player_mode_pill);
        mModeIndicator = mRoot.findViewById(R.id.meetune_player_mode_indicator);
        mModeSong = mRoot.findViewById(R.id.meetune_player_mode_song);
        mModeVideo = mRoot.findViewById(R.id.meetune_player_mode_video);
        mArt = mRoot.findViewById(R.id.meetune_player_art);
        mTitle = mRoot.findViewById(R.id.meetune_player_title);
        mArtist = mRoot.findViewById(R.id.meetune_player_artist);
        mMeta = mRoot.findViewById(R.id.meetune_player_meta);
        androidx.compose.ui.platform.ComposeView seekView = mRoot.findViewById(R.id.meetune_player_seek);
        mSeekState = seekView != null ? new MeeTuneSeekState() : null;
        mElapsed = mRoot.findViewById(R.id.meetune_player_elapsed);
        mRemaining = mRoot.findViewById(R.id.meetune_player_remaining);
        mPlay = mRoot.findViewById(R.id.meetune_player_play);
        mTopActionsPill = mRoot.findViewById(R.id.meetune_player_top_actions_pill);
        mMute = mRoot.findViewById(R.id.meetune_player_mute);
        mMore = mRoot.findViewById(R.id.meetune_player_more);
        mCloseGlass = mRoot.findViewById(R.id.meetune_player_close_glass);
        mCloseIcon = mRoot.findViewById(R.id.meetune_player_close);
        mAudio = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        mPage = mRoot.findViewById(R.id.meetune_player_lyrics_page);
        mPlayerPage = mRoot.findViewById(R.id.meetune_player_player_page);
        mBottomStack = mRoot.findViewById(R.id.meetune_player_bottom_stack);
        mControlsColumn = mRoot.findViewById(R.id.meetune_player_controls);
        mSpotlightFrame = mRoot.findViewById(R.id.meetune_player_spotlight);
        mTitleRow = mRoot.findViewById(R.id.meetune_player_title_row);
        mLyricsScroll = mRoot.findViewById(R.id.meetune_player_lyrics_scroll);
        mLyricLines = mRoot.findViewById(R.id.meetune_player_lyrics_lines);
        mHeadLike = mRoot.findViewById(R.id.meetune_player_head_like);
        mHeadMore = mRoot.findViewById(R.id.meetune_player_head_more);
        mCardLike = mRoot.findViewById(R.id.meetune_player_like);
        mSegmentBar = mRoot.findViewById(R.id.meetune_player_segment_bar);
        mSegmentIndicator = mRoot.findViewById(R.id.meetune_player_segment_indicator);
        mSegmentDiv0 = mRoot.findViewById(R.id.meetune_player_segment_div_0);
        mSegmentDiv1 = mRoot.findViewById(R.id.meetune_player_segment_div_1);
        mSegPlayerIcon = mRoot.findViewById(R.id.meetune_player_seg_player_icon);
        mSegPlayerLabel = mRoot.findViewById(R.id.meetune_player_seg_player_label);
        mSegLyricsIcon = mRoot.findViewById(R.id.meetune_player_seg_lyrics_icon);
        mSegLyricsLabel = mRoot.findViewById(R.id.meetune_player_seg_lyrics_label);
        mSegQueueIcon = mRoot.findViewById(R.id.meetune_player_seg_queue_icon);
        mSegQueueLabel = mRoot.findViewById(R.id.meetune_player_seg_queue_label);
        mMiniAvatar = mRoot.findViewById(R.id.meetune_player_mini_avatar);
        mMiniCaption = null;
        mCardTitle = mRoot.findViewById(R.id.meetune_player_card_title);
        mCardArtist = mRoot.findViewById(R.id.meetune_player_card_artist);
        mQueueHeadArt = mRoot.findViewById(R.id.meetune_player_queue_head_art);
        mQueueHeadTitle = mRoot.findViewById(R.id.meetune_player_queue_head_title);
        mQueuePage = mRoot.findViewById(R.id.meetune_player_queue_page);
        mQueueClose = mRoot.findViewById(R.id.meetune_player_queue_close);
        mQueueSearch = mRoot.findViewById(R.id.meetune_player_queue_search);
        mQueueList = mRoot.findViewById(R.id.meetune_player_queue_list);
        mQueueList.setLayoutManager(new androidx.recyclerview.widget.LinearLayoutManager(context));
        mQueueList.setAdapter(mQueue);
        mQueueList.setItemAnimator(null); // the dragged row moves by itself; a refresh never cross-fades
        mQueueDrag.attachToRecyclerView(mQueueList);
        if (mQueueClose != null) {
            mQueueClose.setOnClickListener(v -> {
                Haptics.click(v);
                com.newtube.mobile.ui.common.Motion.pop(v);
                setMode(NORMAL);
            });
        }
        mQueueSearch.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }

            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }

            @Override public void afterTextChanged(android.text.Editable s) {
                refreshQueue();
            }
        });

        float dp = context.getResources().getDisplayMetrics().density;
        mBaseArtCorner = 24f * dp;
        mArtCorner = mBaseArtCorner;
        if (mBg != null) {
            mBg.setImageDrawable(null);
            mBg.setVisibility(View.GONE);
        }
        mRoot.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override
            public void getOutline(View view, android.graphics.Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), mRootCorner);
            }
        });
        View source = mRoot.findViewById(R.id.meetune_player_source);
        if (source instanceof com.newtube.mobile.ui.common.GlassSource) {
            ((com.newtube.mobile.ui.common.GlassSource) source).setSampling(false);
        }

        // Clean static smoked-glass chrome (zero live RenderEffect backdrop re-blur across 120fps frames).
        if (mControlsColumn instanceof GlassView) {
            GlassView card = (GlassView) mControlsColumn;
            card.setCornerRadiusDp(28f);
            card.setSmokedGlassMode(0xB8141416, 0xB8141416, 0x26FFFFFF, 1f, true);
            card.setSource(null);
        } else {
            com.newtube.mobile.ui.common.Glass.blur(mControlsColumn, source);
        }
        if (mSpotlightFrame != null) {
            mSpotlightFrame.setCornerRadiusDp(28f);
            mSpotlightFrame.setBorderGlowEnabled(false);
        }
        if (mSegmentBar != null) {
            mSegmentBar.setCornerRadiusDp(999f);
            mSegmentBar.setSmokedGlassMode(0xCC141416, 0xCC141416, 0x22FFFFFF, 1f, false);
            mSegmentBar.setSource(null);
        }
        for (GlassView topGlass : new GlassView[] {mCloseGlass, mModePill}) {
            if (topGlass != null) {
                topGlass.setCornerRadiusDp(999f);
                topGlass.setSmokedGlassMode(0x99141416, 0x99141416, 0x26FFFFFF, 1f, false);
                topGlass.setSource(null);
            }
        }
        for (View subGlass : new View[] {
                mHeadLike != null ? (View) mHeadLike.getParent() : null,
                mHeadMore != null ? (View) mHeadMore.getParent() : null,
                mRoot.findViewById(R.id.meetune_player_queue_search_glass)}) {
            if (subGlass instanceof GlassView) {
                GlassView gv = (GlassView) subGlass;
                gv.setSmokedGlassMode(0x99141416, 0x99141416, 0x26FFFFFF, 1f, false);
                gv.setSource(null);
            }
        }
        if (mModeIndicator != null) {
            android.graphics.drawable.GradientDrawable pillInd = new android.graphics.drawable.GradientDrawable();
            pillInd.setShape(android.graphics.drawable.GradientDrawable.RECTANGLE);
            pillInd.setCornerRadius(999f * dp);
            pillInd.setColor(0x2EFFFFFF);
            mModeIndicator.setBackground(pillInd);
        }
        if (mModeSong != null) staticTap(mModeSong, () -> switchMediaMode(false));
        if (mModeVideo != null) staticTap(mModeVideo, () -> switchMediaMode(true));
        if (mModePill != null) {
            mModePill.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
                if ((r - l) != (or - ol)) updateModePillUi(false);
            });
        }

        mPlayBg = new android.graphics.drawable.GradientDrawable();
        mPlayBg.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        mPlayBg.setColor(0xFFFFFFFF);
        mPlay.setBackground(mPlayBg);
        mPlay.setColorFilter(0xFF0A0A0A);

        for (int btnId : new int[] {R.id.meetune_player_previous, R.id.meetune_player_next}) {
            View btn = mRoot.findViewById(btnId);
            if (btn != null) {
                android.graphics.drawable.GradientDrawable circle = new android.graphics.drawable.GradientDrawable();
                circle.setShape(android.graphics.drawable.GradientDrawable.OVAL);
                circle.setColor(0x18FFFFFF);
                btn.setBackground(circle);
            }
        }
        if (mMiniAvatar != null) {
            final float miniRadiusPx = 14f * dp;
            mMiniAvatar.setOutlineProvider(new android.view.ViewOutlineProvider() {
                @Override
                public void getOutline(View view, android.graphics.Outline outline) {
                    outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), miniRadiusPx);
                }
            });
            mMiniAvatar.setClipToOutline(true);
        }
        View miniRing = mRoot.findViewById(R.id.meetune_player_mini_avatar_ring);
        if (miniRing != null) {
            android.graphics.drawable.GradientDrawable ring = new android.graphics.drawable.GradientDrawable();
            ring.setShape(android.graphics.drawable.GradientDrawable.RECTANGLE);
            ring.setCornerRadius(14f * dp);
            ring.setStroke(Math.max(1, Math.round(1f * dp)), 0x1FFFFFFF);
            miniRing.setBackground(null);
            miniRing.setForeground(ring);
        }
        if (mSegmentIndicator != null) {
            android.graphics.drawable.GradientDrawable pill = new android.graphics.drawable.GradientDrawable();
            pill.setShape(android.graphics.drawable.GradientDrawable.RECTANGLE);
            pill.setCornerRadius(999f * dp);
            pill.setColor(0xFFFFFFFF);
            mSegmentIndicator.setBackground(pill);
        }

        View scrimView = mRoot.findViewById(R.id.meetune_player_scrim);
        if (scrimView != null) {
            mAmbientScrim = new AmbientScrimDrawable();
            scrimView.setBackground(mAmbientScrim);
            scrimView.setVisibility(View.VISIBLE);
        }

        mArt.setOutlineProvider(null);
        mArt.setClipToOutline(false);
        mArt.setElevation(0f);
        mArt.setTranslationX(0f);
        mArt.setTranslationY(0f);
        mArt.setScaleX(1f);
        mArt.setScaleY(1f);
        ((FadeImage) mArt).setFeather(false);
        mTitle.setSingleLine(true);
        mTitle.setMaxLines(1);
        mTitle.setSelected(true);
        frostButtons(mRoot.findViewById(R.id.meetune_player_controls_inner), source);

        int baseBottomPadding = mBottomStack.getPaddingBottom();
        ViewCompat.setOnApplyWindowInsetsListener(mRoot, (v, insets) -> {
            int cutoutTop = insets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.displayCutout()).top;
            int statusTop = insets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.statusBars()).top;
            int safeTop = Math.max(cutoutTop, statusTop);
            if (safeTop > 0) {
                mTopSafe = Math.max(mTopSafe, safeTop);
                sCachedTopSafe = Math.max(sCachedTopSafe, safeTop);
            }
            Insets navBars = insets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.navigationBars());
            Insets visNav = insets.getInsets(WindowInsetsCompat.Type.navigationBars());
            int navBottom = Math.max(navBars.bottom, visNav.bottom);
            int targetBottom = baseBottomPadding + navBottom;
            if (mBottomStack.getPaddingBottom() != targetBottom) {
                mBottomStack.setPadding(mBottomStack.getPaddingLeft(), mBottomStack.getPaddingTop(),
                        mBottomStack.getPaddingRight(), targetBottom);
            }
            updateTopChromeInsets(insets);
            mArt.post(this::fitArt);
            return insets;
        });
        updateTopChromeInsets(null);
        mRoot.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            updateTopChromeInsets(null);
            mArt.post(this::fitArt);
        });
        if (mSegmentBar != null) {
            mSegmentBar.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
                if ((r - l) != (or - ol)) {
                    updateSegmentBar(false);
                }
            });
        }
        com.newtube.mobile.ui.meetune.MeeTuneFonts.applyTree(mRoot,
                R.id.meetune_player_title, R.id.meetune_player_head_title, R.id.meetune_player_queue_head_title);
        mArtist.setTypeface(com.newtube.mobile.ui.meetune.MeeTuneFonts.sansMedium(context));
        if (mCardTitle != null) {
            mCardTitle.setTypeface(com.newtube.mobile.ui.meetune.MeeTuneFonts.sansSemiBold(context));
        }
        if (mCardArtist != null) {
            mCardArtist.setTypeface(com.newtube.mobile.ui.meetune.MeeTuneFonts.sansRegular(context));
        }

        mRoot.setOnTouchListener((v, event) -> {
            if (mSpotlightFrame != null && mMode != FULL) {
                mSpotlightFrame.onScreenPointer(event.getRawX(), event.getRawY(), event.getActionMasked(), false);
            }
            return false;
        });
        setupArtSwipe();
        staticTap(mPlay, () -> {
            mControls.playPause();
            mPlay.postDelayed(this::update, 100);
        });
        staticTap(mRoot.findViewById(R.id.meetune_player_previous), () -> {
            mDir = -1; // the songs move back (Previous only restarting the song: forward again soon)
            mRoot.postDelayed(() -> mDir = 1, 3000);
            FadeImage.CoverPair prevPair = validPrevCoverPair();
            if (prevPair != null) {
                String beforeId = mVideoId;
                mSwitchedFromPreloadId = prevPair.videoId;
                FadeImage artView = (FadeImage) mArt;
                artView.startAdvanceCloudFade(prevPair, -1f);
                mRoot.postDelayed(() -> {
                    if (beforeId != null && beforeId.equals(mVideoId) && artView.isMorphingOrDragging()) {
                        mSwitchedFromPreloadId = null;
                        artView.settleSwipe(false, Math.max(300L, Math.round(artView.getProgress() * 460L)));
                    }
                }, 450);
            } else {
                mSwitchedFromPreloadId = null;
            }
            mControls.previous();
        });
        staticTap(mRoot.findViewById(R.id.meetune_player_next), () -> {
            mDir = 1;
            FadeImage.CoverPair nextPair = validNextCoverPair();
            if (nextPair != null) {
                mSwitchedFromPreloadId = nextPair.videoId;
                ((FadeImage) mArt).startAdvanceCloudFade(nextPair, 1f);
            } else {
                mSwitchedFromPreloadId = null;
            }
            mControls.next();
        });
        if (mCloseIcon != null) {
            staticTap(mCloseIcon, () -> {
                if (!closeSubPage()) {
                    mControls.minimize();
                }
            });
        }
        staticTap(mRoot.findViewById(R.id.meetune_player_more), mControls::more);
        View segPlayer = mRoot.findViewById(R.id.meetune_player_seg_player);
        View segLyrics = mRoot.findViewById(R.id.meetune_player_seg_lyrics);
        View segQueue = mRoot.findViewById(R.id.meetune_player_seg_queue);
        if (segPlayer != null) segPlayer.setOnClickListener(v -> { Haptics.click(v); setMode(NORMAL); });
        if (segLyrics != null) segLyrics.setOnClickListener(v -> { Haptics.click(v); setMode(LYRICS); });
        if (segQueue != null) segQueue.setOnClickListener(v -> { Haptics.click(v); setMode(QUEUE); });
        View head = mRoot.findViewById(R.id.meetune_player_head);
        if (head != null) {
            head.setOnClickListener(v -> {
                if (mMode == LYRICS || mMode == FULL) {
                    Haptics.click(v);
                    setMode(NORMAL);
                }
            });
        }
        if (mCardLike != null) {
            staticTap(mCardLike, this::like);
        }
        if (mHeadLike != null) staticTap(mHeadLike, this::like);
        if (mHeadMore != null) {
            staticTap(mHeadMore, () -> {
                if (mMode == FULL) {
                    share();
                } else {
                    mControls.more();
                }
            });
        }
        mLyricsScroll.setOnTouchListener((v, event) -> {
            mTouchedAt = android.os.SystemClock.uptimeMillis(); // reading ahead: the sung line waits
            if (mSpotlightFrame != null && mMode == LYRICS) {
                mSpotlightFrame.onScreenPointer(event.getRawX(), event.getRawY(), event.getActionMasked(), false);
            }
            return false;
        });
        if (mMute != null) {
            staticTap(mMute, this::toggleMute);
            syncMuteIcon();
        }
        updateSegmentBar(false);

        mRemaining.setOnClickListener(v -> { // the song's whole length for 10 s; a tap while it shows: the countdown
            Haptics.click(v);
            long now = android.os.SystemClock.uptimeMillis();
            mShowTotalUntil = now < mShowTotalUntil ? 0 : now + 10_000;
            showTimes(mControls.position(), mControls.duration());
        });
        if (seekView != null && mSeekState != null) {
            MeeTuneWavySeekBinder.bind(seekView, mSeekState, new MeeTuneSeekCallbacks() {
                @Override
                public void onScrubStart(float fraction) {
                    mSeeking = true;
                    long duration = mControls.duration();
                    showTimes(Math.round(fraction * (double) duration), duration);
                }

                @Override
                public void onScrubPreview(float fraction) {
                    long duration = mControls.duration();
                    showTimes(Math.round(fraction * (double) duration), duration);
                }

                @Override
                public void onSeekTo(float fraction) {
                    mSeeking = false;
                    mSeekState.snapProgress(fraction);
                    long duration = mControls.duration();
                    if (duration > 0) {
                        long target = Math.round(fraction * (double) duration);
                        showTimes(target, duration);
                        mControls.seek(target);
                    }
                }

                @Override
                public void onScrubCancel() {
                    mSeeking = false;
                }
            });
        }
        initCanvas();
    }

    // ----------------------------------------------------------------------------- moving cover

    private View mCanvas;
    private androidx.media3.ui.PlayerView mCanvasVideo;
    @Nullable private androidx.media3.exoplayer.ExoPlayer mCanvasPlayer;
    @Nullable private com.newtube.mobile.ui.meetune.MeeTuneCanvas.Clip mCanvasClip;
    private float mCanvasLevel;
    private int mVideoRequestGen;
    @Nullable private ValueAnimator mCanvasFadeAnim;

    private void initCanvas() {
        mCanvas = mRoot.findViewById(R.id.meetune_player_canvas);
        mCanvasVideo = mRoot.findViewById(R.id.meetune_player_canvas_video);
        if (mCanvas instanceof FadeFrame) {
            ((FadeFrame) mCanvas).setEdgeFeatherDp(16f);
        }
        mCanvas.setOutlineProvider(null);
        mCanvas.setClipToOutline(false);
        mCanvas.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                detachVideoAmbientGlow();
                if (mCanvasPlayer != null) {
                    mCanvasVideo.setPlayer(null);
                    mCanvasPlayer.release();
                    mCanvasPlayer = null;
                }
            }
        });
    }

    private void followArt() {
        layoutCardStage(false);
    }

    private static void setStageChildBounds(@Nullable View child, int w, int h, int topMargin) {
        if (child == null) return;
        ViewGroup.LayoutParams raw = child.getLayoutParams();
        if (raw instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) raw;
            if (lp.width != w || lp.height != h || lp.topMargin != topMargin
                    || lp.leftMargin != 0 || lp.rightMargin != 0) {
                lp.width = w;
                lp.height = h;
                lp.topMargin = topMargin;
                lp.leftMargin = 0;
                lp.rightMargin = 0;
                child.setLayoutParams(lp);
            }
        }
    }

    private void layoutCardStage(boolean animate) {
        if (mStage == null) return;
        int stageW = mStage.getWidth();
        int stageH = mStage.getHeight();
        if (stageW <= 0 || stageH <= 0) return;

        int topSafe = resolveTopInset();
        int artH;
        if (mBottomStack != null && mBottomStack.getTop() > 0) {
            int segOffset = mSegmentBar != null ? mSegmentBar.getTop() : 0;
            artH = Math.max(Math.round(stageH * 0.45f), mBottomStack.getTop() + segOffset);
        } else {
            artH = Math.round(stageH * 0.65f);
        }
        if (stageW == mLastStageW && stageH == mLastStageH
                && artH == mLastArtH && topSafe == mLastTopSafe) {
            return;
        }
        mLastStageW = stageW;
        mLastStageH = stageH;
        mLastArtH = artH;
        mLastTopSafe = topSafe;

        // Single-pass song stage: full width from y = 0 down to top of @id/meetune_player_segment_bar.
        setStageChildBounds(mArt, stageW, artH, 0);
        if (mAmbientScrim != null) {
            mAmbientScrim.setStageBottom(artH);
        }

        // Video stage: full-width 16:9 centered cleanly over the upper visual stage, maintaining >= dp(8)
        // clearance below the top chrome row (targetTop + dp(40)) without shifting bottom stack.
        float dp = mRoot.getResources().getDisplayMetrics().density;
        int targetTop = topSafe > 0 ? topSafe + Math.round(6f * dp) : Math.round(16f * dp);
        int minVideoTop = targetTop + Math.round(48f * dp);
        int stageCenterY = Math.round(artH * 0.45f);
        int videoH = Math.round(stageW * 9f / 16f);
        int maxVideoTop = Math.max(0, artH - videoH);
        int videoTop = Math.max(Math.min(minVideoTop, maxVideoTop), Math.min(maxVideoTop, stageCenterY - videoH / 2));
        setStageChildBounds(mCanvas, stageW, videoH, videoTop);
        mCardBounds.set(0, videoTop, stageW, videoTop + videoH);
    }

    private void updateModePillUi(boolean animate) {
        if (mModePill == null || mModeSong == null || mModeVideo == null || mModeIndicator == null) return;
        View activeView = mVideoMode ? mModeVideo : mModeSong;
        int w = activeView.getWidth();
        float targetX = activeView.getLeft();
        if (w > 0) {
            ViewGroup.LayoutParams lp = mModeIndicator.getLayoutParams();
            if (lp.width != w) {
                lp.width = w;
                mModeIndicator.setLayoutParams(lp);
            }
        }
        mModeIndicator.animate().cancel();
        if (animate && !isReducedMotion(mRoot.getContext())) {
            mModeIndicator.animate().translationX(targetX).setDuration(220L).setInterpolator(STAGE_MORPH_INTERP).start();
        } else {
            mModeIndicator.setTranslationX(targetX);
        }
        mModeSong.setTextColor(mVideoMode ? 0x99FFFFFF : 0xFFFFFFFF);
        mModeSong.setTypeface(mVideoMode
                ? com.newtube.mobile.ui.meetune.MeeTuneFonts.sansRegular(mModeSong.getContext())
                : com.newtube.mobile.ui.meetune.MeeTuneFonts.sansBold(mModeSong.getContext()));
        mModeVideo.setTextColor(mVideoMode ? 0xFFFFFFFF : 0x99FFFFFF);
        mModeVideo.setTypeface(mVideoMode
                ? com.newtube.mobile.ui.meetune.MeeTuneFonts.sansBold(mModeVideo.getContext())
                : com.newtube.mobile.ui.meetune.MeeTuneFonts.sansRegular(mModeVideo.getContext()));
    }

    private void switchMediaMode(boolean videoMode) {
        if (videoMode && (mTrackOmvVideoId == null || mTrackOmvVideoId.isEmpty())) return;
        if (mVideoMode == videoMode) return;
        mVideoMode = videoMode;
        updateModePillUi(true);
        layoutCardStage(true);
        if (videoMode) {
            startVideoMode(mTrackOmvVideoId);
        } else {
            stopVideoMode(true);
        }
    }

    @Nullable
    private static android.view.TextureView findTextureView(@Nullable View root) {
        if (root instanceof android.view.TextureView) return (android.view.TextureView) root;
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                android.view.TextureView found = findTextureView(group.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    private void attachVideoAmbientGlow() {
        // Single-pass FadeImage stays visible behind 16:9 video for top/bottom thumbnail reflected blur.
        detachVideoAmbientGlow();
    }

    private void detachVideoAmbientGlow() {
        if (mVideoAmbientGlow != null) {
            mVideoAmbientGlow.stop();
            mVideoAmbientGlow = null;
        }
        if (mVideoGlow != null) {
            mVideoGlow.animate().cancel();
            mVideoGlow.setBackground(null);
            mVideoGlow.setAlpha(0f);
            mVideoGlow.setVisibility(View.GONE);
        }
    }

    private void startVideoMode(String omvId) {
        final int gen = ++mVideoRequestGen;
        mCanvasFirstFrame = false;
        mCanvasLevel = 0f;
        mArt.animate().cancel();
        mArt.setAlpha(1f);
        mArt.setVisibility(View.VISIBLE);
        if (mCanvas != null) {
            mCanvas.setAlpha(0f);
            mCanvas.setVisibility(View.VISIBLE);
        }
        Context context = mRoot.getContext().getApplicationContext();
        ensureCanvasPlayer(context);
        com.newtube.mobile.ui.meetune.MeeTuneCanvas.fetchVideoFormatInfo(omvId, formatInfo -> {
            if (gen != mVideoRequestGen || !mVideoMode || !omvId.equals(mTrackOmvVideoId) || formatInfo == null) {
                return;
            }
            mControls.prepareVideoSource(formatInfo, source -> {
                if (gen != mVideoRequestGen || !mVideoMode || !omvId.equals(mTrackOmvVideoId)) {
                    return;
                }
                ExoPlayer player = ensureCanvasPlayer(context);
                if (source != null) {
                    player.setMediaSource(source);
                } else {
                    String directUrl = com.newtube.mobile.ui.meetune.MeeTuneCanvas.pickDirectVideoUrl(formatInfo, 1080);
                    if (directUrl == null) {
                        directUrl = com.newtube.mobile.ui.meetune.MeeTuneCanvas.pickDirectVideoUrl(formatInfo, 720);
                    }
                    if (directUrl == null) return;
                    player.setMediaItem(new androidx.media3.common.MediaItem.Builder().setUri(directUrl).build());
                }
                long pos = Math.max(0L, mControls.position());
                player.seekTo(pos);
                player.setPlayWhenReady(mControls.playing());
                player.prepare();
            });
        });
    }

    private androidx.media3.exoplayer.ExoPlayer ensureCanvasPlayer(Context appContext) {
        if (mCanvasPlayer == null) {
            androidx.media3.exoplayer.trackselection.DefaultTrackSelector selector =
                    new androidx.media3.exoplayer.trackselection.DefaultTrackSelector(appContext);
            selector.setParameters(selector.buildUponParameters()
                    .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_AUDIO, true)
                    .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_TEXT, true)
                    .setMaxVideoSize(1920, 1080)
                    .build());
            androidx.media3.datasource.DataSource.Factory http =
                    new androidx.media3.datasource.DefaultHttpDataSource.Factory()
                            .setUserAgent(com.newtube.mobile.player.Media3SourceFactory.MEDIA_USER_AGENT);
            androidx.media3.datasource.cache.Cache cache = com.newtube.mobile.player.Media3PlayerCache.get(appContext);
            androidx.media3.datasource.DataSource.Factory data = new androidx.media3.datasource.DefaultDataSource.Factory(appContext,
                    cache == null ? http : new androidx.media3.datasource.cache.CacheDataSource.Factory()
                            .setCache(cache)
                            .setUpstreamDataSourceFactory(http)
                            .setFlags(androidx.media3.datasource.cache.CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR));
            mCanvasPlayer = new androidx.media3.exoplayer.ExoPlayer.Builder(appContext)
                    .setTrackSelector(selector)
                    .setMediaSourceFactory(new androidx.media3.exoplayer.source.DefaultMediaSourceFactory(data))
                    .build();
            mCanvasPlayer.setVolume(0f);
            mCanvasPlayer.setRepeatMode(androidx.media3.common.Player.REPEAT_MODE_OFF);
            mCanvasPlayer.addListener(new androidx.media3.common.Player.Listener() {
                @Override
                public void onRenderedFirstFrame() {
                    if (!mVideoMode || mCanvasFirstFrame) return;
                    mCanvasFirstFrame = true;
                    fadeCanvas(1f, 220L);
                    attachVideoAmbientGlow();
                }

                @Override
                public void onPlayerError(@androidx.annotation.NonNull androidx.media3.common.PlaybackException error) {
                    if (mVideoMode) {
                        switchMediaMode(false);
                    }
                }
            });
            mCanvasVideo.setPlayer(mCanvasPlayer);
        }
        return mCanvasPlayer;
    }

    private void stopVideoMode(boolean fadeArtIn) {
        mVideoRequestGen++;
        mCanvasFirstFrame = false;
        detachVideoAmbientGlow();
        stopCanvas();
        if (mArt != null) {
            mArt.animate().cancel();
            mArt.setVisibility(View.VISIBLE);
            if (fadeArtIn && !isReducedMotion(mRoot.getContext()) && mArt.getAlpha() < 0.99f) {
                mArt.animate()
                        .alpha(1f)
                        .setDuration(220L)
                        .setInterpolator(SEGMENT_INTERP)
                        .start();
            } else {
                mArt.setAlpha(1f);
            }
        }
    }

    private int resolveTopInset() {
        return resolveTopInset(null);
    }

    private int resolveTopInset(@Nullable WindowInsetsCompat providedInsets) {
        int safe = Math.max(mTopSafe, sCachedTopSafe);
        WindowInsetsCompat compat = providedInsets != null ? providedInsets : ViewCompat.getRootWindowInsets(mRoot);
        if (compat == null && mRoot.getContext() instanceof android.app.Activity) {
            View decor = ((android.app.Activity) mRoot.getContext()).getWindow().getDecorView();
            compat = ViewCompat.getRootWindowInsets(decor);
        }
        if (compat != null) {
            int cutoutTop = compat.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.displayCutout()).top;
            int statusTop = compat.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.statusBars()).top;
            int barsTop = Math.max(cutoutTop, statusTop);
            if (barsTop > safe) safe = barsTop;
        }
        if (safe <= 0) {
            int resId = mRoot.getResources().getIdentifier("status_bar_height", "dimen", "android");
            if (resId > 0) {
                safe = mRoot.getResources().getDimensionPixelSize(resId);
            }
        }
        if (safe > 0) {
            sCachedTopSafe = safe;
        }
        return safe;
    }

    private void updateTopChromeInsets() {
        updateTopChromeInsets(null);
    }

    private void updateTopChromeInsets(@Nullable WindowInsetsCompat insets) {
        int safeTop = resolveTopInset(insets);
        mTopSafe = Math.max(mTopSafe, safeTop);
        float dp = mRoot.getResources().getDisplayMetrics().density;
        int targetTop = safeTop > 0 ? safeTop + Math.round(6f * dp) : Math.round(16f * dp);
        applyTopMargin(mCloseGlass, targetTop);
        applyTopMargin(mModePill, targetTop);
        applyTopMargin(mTopActionsPill, targetTop);
        applyTopMargin(mQueueClose, targetTop);
        int pageTop = targetTop + Math.round(48f * dp);
        if (mPage.getPaddingTop() != pageTop) {
            mPage.setPadding(0, pageTop, 0, mPage.getPaddingBottom());
        }
        if (mQueuePage != null && mQueuePage.getPaddingTop() != pageTop) {
            mQueuePage.setPadding(0, pageTop, 0, mQueuePage.getPaddingBottom());
        }
        layoutCardStage(false);
    }

    private void setStatusBarVisible(boolean visible) {
        if (!(mRoot.getContext() instanceof android.app.Activity)) return;
        android.view.Window window = ((android.app.Activity) mRoot.getContext()).getWindow();
        if (window == null) return;
        androidx.core.view.WindowInsetsControllerCompat controller =
                androidx.core.view.WindowCompat.getInsetsController(window, mRoot);
        if (controller == null) return;
        if (visible) {
            controller.show(WindowInsetsCompat.Type.statusBars());
        } else {
            controller.setSystemBarsBehavior(
                    androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            controller.hide(WindowInsetsCompat.Type.statusBars());
        }
    }

    private static void applyTopMargin(@Nullable View view, int targetTopMargin) {
        if (view == null) return;
        view.setTranslationY(0f);
        ViewGroup.LayoutParams raw = view.getLayoutParams();
        if (raw instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) raw;
            if (lp.topMargin != targetTopMargin) {
                lp.topMargin = targetTopMargin;
                view.setLayoutParams(lp);
            }
        }
    }

    boolean canvasIsLoop() {
        return mVideoMode;
    }

    /** Refreshes OMV video toggle state if Canvas settings changed. */
    void reloadCanvas(Video video) {
        if (video == null || video.videoId == null) return;
        String forId = video.videoId;
        com.newtube.mobile.ui.meetune.MeeTuneCanvas.resolveVideoId(mRoot.getContext(), forId, omvId -> {
            if (!forId.equals(mVideoId)) return;
            mTrackOmvVideoId = omvId;
            if (mModePill != null) {
                boolean hasOmv = omvId != null && !omvId.isEmpty();
                if (hasOmv) {
                    if (mModePill.getVisibility() != View.VISIBLE) {
                        mModePill.setAlpha(0f);
                        mModePill.setVisibility(View.VISIBLE);
                        mModePill.animate().alpha(1f).setDuration(200L).start();
                    }
                    updateModePillUi(false);
                } else {
                    mModePill.animate().cancel();
                    mModePill.setVisibility(View.GONE);
                }
            }
        });
    }

    /** Back to the still cover. */
    private void stopCanvas() {
        mCanvasClip = null;
        if (mCanvasFadeAnim != null) {
            mCanvasFadeAnim.cancel();
            mCanvasFadeAnim = null;
        }
        if (mCanvasPlayer != null) mCanvasPlayer.stop();
        mCanvasLevel = 0f;
        if (mCanvas != null) {
            mCanvas.setAlpha(0f);
            mCanvas.setVisibility(View.GONE);
        }
    }

    private void fadeCanvas(float to, long ms) {
        if (mCanvasFadeAnim != null) {
            mCanvasFadeAnim.cancel();
        }
        if (mArt != null && mArt.getVisibility() != View.VISIBLE && pageIndex(mMode) == 0) {
            mArt.setVisibility(View.VISIBLE);
            mArt.setAlpha(1f);
        }
        android.animation.ValueAnimator fade = android.animation.ValueAnimator.ofFloat(mCanvasLevel, to).setDuration(ms);
        mCanvasFadeAnim = fade;
        fade.setInterpolator(SEGMENT_INTERP);
        fade.addUpdateListener(a -> {
            mCanvasLevel = (float) a.getAnimatedValue();
            if (mCanvas != null) {
                mCanvas.setAlpha(mCanvasLevel);
            }
        });
        fade.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (mCanvasFadeAnim == fade) mCanvasFadeAnim = null;
            }
        });
        fade.start();
    }

    /**
     * The cover's own colour for the pill's bars and glass: the hue that covers the most of it (each
     * coloured pixel of a 24x24 copy votes for one of 12 hues, by saturation weighted by brightness),
     * averaged and lifted bright enough to glow on the dark glass. A small vivid detail on a grey
     * cover (red lettering on a black poster) no longer wins: a cover with little colour gets soft
     * white bars.
     */
    private static final class AccentScratch {
        final android.graphics.Bitmap bitmap = android.graphics.Bitmap.createBitmap(24, 24, android.graphics.Bitmap.Config.ARGB_8888);
        final android.graphics.Canvas canvas = new android.graphics.Canvas(bitmap);
        final int[] pixels = new int[24 * 24];
        final float[] weight = new float[12];
        final float[] sat = new float[12];
        final float[] val = new float[12];
        final float[] x = new float[12];
        final float[] y = new float[12];
        final float[] hsv = new float[3];
    }

    private static final ThreadLocal<AccentScratch> ACCENT_SCRATCH = new ThreadLocal<AccentScratch>() {
        @Override
        protected AccentScratch initialValue() {
            return new AccentScratch();
        }
    };

    public static int accent(android.graphics.drawable.Drawable art) {
        AccentScratch s = ACCENT_SCRATCH.get();
        s.bitmap.eraseColor(0);
        android.graphics.Rect bounds = art.copyBounds();
        art.setBounds(0, 0, 24, 24);
        art.draw(s.canvas);
        art.setBounds(bounds);
        s.bitmap.getPixels(s.pixels, 0, 24, 0, 0, 24, 24);
        return accent(s.pixels);
    }

    /** {@link #accent(android.graphics.drawable.Drawable)} on a cover's pixels. */
    static int accent(int[] pixels) {
        AccentScratch s = ACCENT_SCRATCH.get();
        java.util.Arrays.fill(s.weight, 0f);
        java.util.Arrays.fill(s.sat, 0f);
        java.util.Arrays.fill(s.val, 0f);
        java.util.Arrays.fill(s.x, 0f);
        java.util.Arrays.fill(s.y, 0f);
        float[] weight = s.weight, sat = s.sat, val = s.val, x = s.x, y = s.y, hsv = s.hsv;
        for (int pixel : pixels) {
            android.graphics.Color.colorToHSV(pixel, hsv);
            float score = hsv[1] * (0.3f + hsv[2]);
            if (score < 0.12f) continue; // grey, black or white: no vote
            int b = Math.min(11, (int) (hsv[0] / 30f));
            weight[b] += score;
            sat[b] += hsv[1] * score;
            val[b] += hsv[2] * score;
            x[b] += (float) Math.cos(Math.toRadians(hsv[0])) * score;
            y[b] += (float) Math.sin(Math.toRadians(hsv[0])) * score;
        }
        int best = 0;
        for (int b = 1; b < 12; b++) if (weight[b] > weight[best]) best = b;
        if (weight[best] < pixels.length * MIN_COLOUR_SHARE) return 0xFFF2F2F2;
        float hue = (float) Math.toDegrees(Math.atan2(y[best], x[best]));
        s.hsv[0] = hue < 0 ? hue + 360 : hue;
        s.hsv[1] = Math.min(sat[best] / weight[best], 0.75f); // vivid, never neon
        s.hsv[2] = Math.max(val[best] / weight[best], 0.95f); // bright enough to glow
        return android.graphics.Color.HSVToColor(s.hsv);
    }

    /** How much of a cover one hue must colour (in votes per pixel) to be its accent. */
    static final float MIN_COLOUR_SHARE = 0.06f;

    /** Five bars glowing in the cover's colour, dancing while the song plays, resting low while it is paused. */
    public static final class EqBars extends View {
        private static final float[] SPEED = {6.3f, 8.9f, 7.4f, 9.7f, 5.8f};
        private static final float[] PHASE = {0.4f, 1.9f, 0f, 2.7f, 1.2f};
        private static final float[] REST = {0.3f, 0.55f, 0.8f, 0.55f, 0.3f};
        private final Paint mBar = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.RectF mRect = new android.graphics.RectF();
        private boolean mPlaying;
        private float mMotion; // 0 resting .. 1 dancing, eased between
        @Nullable private ValueAnimator mColorAnim;

        public EqBars(Context context, AttributeSet attrs) {
            super(context, attrs);
            mBar.setColor(0xFF5BE38A);
            mBar.setShadowLayer(6 * getResources().getDisplayMetrics().density, 0, 0, 0xCC5BE38A); // the glow
            if (android.os.Build.VERSION.SDK_INT < 28) {
                setLayerType(LAYER_TYPE_SOFTWARE, null); // a shadow on shapes needs it before Android 9
            }
        }

        /** The bars and their glow take {@code color}, easing over from the old one. */
        void setColor(int color) {
            int from = mBar.getColor();
            if (from == color) return;
            if (!isAttachedToWindow()) { // not shown yet: nothing to ease from
                mBar.setColor(color);
                mBar.setShadowLayer(6 * getResources().getDisplayMetrics().density, 0, 0, (color & 0x00FFFFFF) | 0xCC000000);
                return;
            }
            if (mColorAnim != null) {
                mColorAnim.cancel();
            }
            ValueAnimator shift = ValueAnimator.ofArgb(from, color).setDuration(600);
            shift.addUpdateListener(a -> {
                int c = (int) a.getAnimatedValue();
                mBar.setColor(c);
                mBar.setShadowLayer(6 * getResources().getDisplayMetrics().density, 0, 0, (c & 0x00FFFFFF) | 0xCC000000);
                invalidate();
            });
            mColorAnim = shift;
            shift.start();
        }

        @Override
        protected void onDetachedFromWindow() {
            super.onDetachedFromWindow();
            if (mColorAnim != null) {
                mColorAnim.cancel();
                mColorAnim = null;
            }
        }

        void setPlaying(boolean playing) {
            if (playing == mPlaying) return;
            mPlaying = playing;
            invalidate();
        }

        private long mLastEqNanos = 0L;

        @Override
        protected void onDraw(android.graphics.Canvas canvas) {
            boolean animOn = !com.newtube.mobile.ui.common.BatterySaver.lite() && ValueAnimator.areAnimatorsEnabled();
            long nowNs = android.os.SystemClock.elapsedRealtimeNanos();
            float frames60 = mLastEqNanos == 0L ? 1f : Math.min(3f, Math.max(0.25f, (nowNs - mLastEqNanos) / 16_666_667f));
            mLastEqNanos = nowNs;
            if (!animOn) {
                mMotion = mPlaying ? 1f : 0f;
            } else {
                mMotion = Math.max(0f, Math.min(1f, mMotion + (mPlaying ? 0.08f : -0.06f) * frames60));
            }
            // MEETUNE: drawn inside the padding, which holds the glow; at the edge it was cut square.
            canvas.save();
            canvas.translate(getPaddingLeft(), getPaddingTop());
            float w = getWidth() - getPaddingLeft() - getPaddingRight(), h = getHeight() - getPaddingTop() - getPaddingBottom();
            float bar = w / 9f, gap = (w - 5 * bar) / 4f;
            float t = android.os.SystemClock.uptimeMillis() / 1000f;
            for (int i = 0; i < 5; i++) {
                float dance = 0.2f + 0.8f * Math.abs((float) Math.sin(t * SPEED[i] / 2 + PHASE[i]));
                float level = REST[i] + (dance - REST[i]) * mMotion;
                float tall = Math.max(bar, h * 0.8f * level);
                float left = i * (bar + gap);
                mRect.set(left, (h - tall) / 2, left + bar, (h + tall) / 2);
                canvas.drawRoundRect(mRect, bar / 2, bar / 2, mBar);
            }
            canvas.restore();
            if (animOn && (mPlaying || mMotion > 0f) && isAttachedToWindow() && isShown()) postInvalidateOnAnimation();
            else mLastEqNanos = 0L;
        }
    }

    /** The output media plays on, if it is not the phone's own speaker; null for the phone. */
    @Nullable
    private android.media.AudioDeviceInfo output() {
        if (mAudio == null) return null;
        java.util.List<android.media.AudioDeviceInfo> routed = null;
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            routed = mAudio.getAudioDevicesForAttributes(new android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC).build());
        }
        if (routed == null || routed.isEmpty()) { // older Android: the likeliest route, as it picks
            routed = java.util.Arrays.asList(mAudio.getDevices(AudioManager.GET_DEVICES_OUTPUTS));
        }
        int[] order = {android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, 26 /* BLE_HEADSET */, 27 /* BLE_SPEAKER */,
                android.media.AudioDeviceInfo.TYPE_USB_HEADSET, android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET, android.media.AudioDeviceInfo.TYPE_USB_DEVICE};
        for (int type : order) {
            for (android.media.AudioDeviceInfo device : routed) {
                if (device.getType() == type) return device;
            }
        }
        return null;
    }

    /** The volume bar's positions per volume step, so a drag glides instead of jumping step to step. */
    private void toggleMute() {
        if (mAudio == null) return;
        int currentStep = mAudio.getStreamVolume(AudioManager.STREAM_MUSIC);
        if (currentStep > 0) {
            mSavedVolumeStep = currentStep;
            mAudio.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0);
        } else {
            int max = Math.max(1, mAudio.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
            int target = mSavedVolumeStep > 0 ? Math.min(mSavedVolumeStep, max) : Math.max(1, Math.round(max * 0.5f));
            mAudio.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0);
        }
        syncMuteIcon();
    }

    private void syncMuteIcon() {
        if (mAudio == null || mMute == null) return;
        int muted = mAudio.getStreamVolume(AudioManager.STREAM_MUSIC) == 0 ? 1 : 0;
        if (muted == mLastMuteState) return;
        mLastMuteState = muted;
        mMute.setImageResource(muted == 1 ? R.drawable.ic_player_volume_off : R.drawable.ic_player_volume_up);
        mMute.setContentDescription(mRoot.getContext().getString(
                muted == 1 ? R.string.mobile_shorts_unmute : R.string.mobile_shorts_mute));
    }

    /**
     * Clean flat translucent circle/pill buttons without Liquid Glass refraction.
     * Nothing in the controls clips, so the glow reaches past its cell.
     */
    private static void frostButtons(View view, View source) {
        if (view instanceof GlassView) {
            GlassView gv = (GlassView) view;
            int tint = gv.getTint();
            gv.setPlain();
            gv.setTint(tint != 0 ? tint : 0x1FFFFFFF);
            view.setElevation(0f);
            view.setOutlineProvider(new android.view.ViewOutlineProvider() {
                @Override
                public void getOutline(View v, android.graphics.Outline outline) {
                    outline.setRoundRect(0, 0, v.getWidth(), v.getHeight(), v.getHeight() / 2f); // round, or a pill
                }
            });
            view.setClipToOutline(true);
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            group.setClipChildren(false);
            group.setClipToPadding(false);
            for (int i = 0; i < group.getChildCount(); i++) {
                frostButtons(group.getChildAt(i), source);
            }
        }
    }

    @Nullable
    private Video mVideo;
    private int mDir = 1;
    private boolean mSwitchingArt;
    @Nullable private com.bumptech.glide.request.target.Target<Drawable> mCoverTarget;

    /** The showing art's height over its width (1: square). */
    private float mArtShape = 1f;
    private float mArtAspect = 1f;
    private static int sCachedTopSafe;
    private int mTopSafe;
    private float mBaseArtCorner;
    private float mArtPlayScale = 1f;
    @Nullable private Boolean mArtScalePlaying;
    private boolean mMinimizing;

    private void fitArt() {
        layoutCardStage(false);
    }

    /**
     * Smooth 350ms crossfade drawable for @id/meetune_player_bg (1x pre-blurred backdrop).
     * Zero per-frame loops while resting idle.
     */
    private static final class CrossfadeBgDrawable extends android.graphics.drawable.Drawable {
        private final Paint mPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final RectF mDst = new RectF();
        @Nullable private Bitmap mCur;
        @Nullable private Bitmap mPrev;
        private float mMix = 1f;
        @Nullable private ValueAnimator mAnim;

        void setBackdrop(@Nullable Bitmap bmp, boolean animate) {
            if (bmp == null || bmp.isRecycled()) return;
            if (bmp == mCur) return;
            if (mAnim != null) {
                mAnim.cancel();
                mAnim = null;
            }
            if (!animate || mCur == null || mCur.isRecycled()) {
                mPrev = null;
                mCur = bmp;
                mMix = 1f;
                invalidateSelf();
                return;
            }
            mPrev = mCur;
            mCur = bmp;
            mMix = 0f;
            ValueAnimator a = ValueAnimator.ofFloat(0f, 1f);
            mAnim = a;
            a.setDuration(350L);
            a.setInterpolator(SEGMENT_INTERP);
            a.addUpdateListener(val -> {
                mMix = (float) val.getAnimatedValue();
                invalidateSelf();
            });
            a.addListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(Animator animation) {
                    if (mAnim == a) mAnim = null;
                    mPrev = null;
                    mMix = 1f;
                    invalidateSelf();
                }
            });
            a.start();
        }

        private void drawCenterCrop(Canvas canvas, Bitmap bmp, int alpha) {
            if (alpha <= 0 || bmp.isRecycled()) return;
            Rect b = getBounds();
            int bw = bmp.getWidth();
            int bh = bmp.getHeight();
            if (bw <= 0 || bh <= 0 || b.isEmpty()) return;
            float vw = b.width();
            float vh = b.height();
            float scale = Math.max(vw / bw, vh / bh);
            float dw = bw * scale;
            float dh = bh * scale;
            float left = b.left + (vw - dw) * 0.5f;
            float top = b.top + (vh - dh) * 0.5f;
            mDst.set(left, top, left + dw, top + dh);
            mPaint.setAlpha(alpha);
            canvas.drawBitmap(bmp, null, mDst, mPaint);
        }

        @Override
        public void draw(@androidx.annotation.NonNull Canvas canvas) {
            if (mCur == null) {
                canvas.drawColor(0xFF0A0A0D);
                return;
            }
            if (mPrev != null && mMix < 1f) {
                drawCenterCrop(canvas, mPrev, 255);
            }
            drawCenterCrop(canvas, mCur, mMix >= 1f ? 255 : Math.round(255f * mMix));
        }

        @Override public void setAlpha(int alpha) { }
        @Override public void setColorFilter(@Nullable android.graphics.ColorFilter colorFilter) { }
        @Override public int getOpacity() { return android.graphics.PixelFormat.OPAQUE; }
    }

    /** Background-only: builds ~160px working copy -> 3-pass creamy blur (r=20) + 1.28f saturation + 2% dither. */
    private static final java.util.WeakHashMap<Bitmap, Bitmap> BACKDROP_CACHE = new java.util.WeakHashMap<>();

    @Nullable
    private static Bitmap getOrBuildBackdrop(Bitmap src) {
        if (src == null || src.isRecycled()) return null;
        synchronized (BACKDROP_CACHE) {
            Bitmap cached = BACKDROP_CACHE.get(src);
            if (cached != null && !cached.isRecycled()) return cached;
        }
        int sw = src.getWidth();
        int sh = src.getHeight();
        if (sw <= 0 || sh <= 0) return null;
        final int target = 160;
        float s = Math.min(1f, target / (float) Math.max(sw, sh));
        int w = Math.max(32, Math.round(sw * s));
        int h = Math.max(32, Math.round(sh * s));

        Bitmap work = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(work);
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
        android.graphics.ColorMatrix cm = new android.graphics.ColorMatrix();
        cm.setSaturation(1.28f);
        p.setColorFilter(new android.graphics.ColorMatrixColorFilter(cm));
        c.drawBitmap(src, null, new Rect(0, 0, w, h), p);

        int[] px = new int[w * h];
        int[] tmp = new int[w * h];
        work.getPixels(px, 0, w, 0, 0, w, h);
        // Three-pass separable box blur at ~160px width matches ultra-creamy ~70dp optical blur.
        final int r = 20;
        for (int pass = 0; pass < 3; pass++) {
            boxBlurFast(px, tmp, w, h, true, r);
            boxBlurFast(tmp, px, w, h, false, r);
        }
        // Subtle 2% deterministic spatial dither to eliminate AMOLED gradient banding.
        for (int i = 0; i < px.length; i++) {
            int col = px[i];
            int hash = ((i * 73856093) ^ ((i / w) * 19349663)) & 0xFF;
            int d = ((hash & 7) - 3);
            int rr = Math.max(0, Math.min(255, ((col >> 16) & 0xFF) + d));
            int gg = Math.max(0, Math.min(255, ((col >> 8) & 0xFF) + d));
            int bb = Math.max(0, Math.min(255, (col & 0xFF) + d));
            px[i] = 0xFF000000 | (rr << 16) | (gg << 8) | bb;
        }
        work.setPixels(px, 0, w, 0, 0, w, h);
        synchronized (BACKDROP_CACHE) {
            BACKDROP_CACHE.put(src, work);
        }
        return work;
    }

    private static void boxBlurFast(int[] src, int[] dst, int w, int h, boolean horiz, int radius) {
        if (horiz) {
            for (int y = 0; y < h; y++) {
                int row = y * w;
                int rSum = 0, gSum = 0, bSum = 0;
                int span = Math.min(radius, w - 1) + 1;
                for (int x = 0; x <= Math.min(radius, w - 1); x++) {
                    int c = src[row + x];
                    rSum += (c >> 16) & 0xFF;
                    gSum += (c >> 8) & 0xFF;
                    bSum += c & 0xFF;
                }
                for (int x = 0; x < w; x++) {
                    int add = x + radius;
                    if (add < w && x > 0) {
                        int c = src[row + add];
                        rSum += (c >> 16) & 0xFF;
                        gSum += (c >> 8) & 0xFF;
                        bSum += c & 0xFF;
                        span++;
                    }
                    int rem = x - radius - 1;
                    if (rem >= 0) {
                        int c = src[row + rem];
                        rSum -= (c >> 16) & 0xFF;
                        gSum -= (c >> 8) & 0xFF;
                        bSum -= c & 0xFF;
                        span--;
                    }
                    dst[row + x] = 0xFF000000 | ((rSum / span) << 16) | ((gSum / span) << 8) | (bSum / span);
                }
            }
        } else {
            for (int x = 0; x < w; x++) {
                int rSum = 0, gSum = 0, bSum = 0;
                int span = Math.min(radius, h - 1) + 1;
                for (int y = 0; y <= Math.min(radius, h - 1); y++) {
                    int c = src[y * w + x];
                    rSum += (c >> 16) & 0xFF;
                    gSum += (c >> 8) & 0xFF;
                    bSum += c & 0xFF;
                }
                for (int y = 0; y < h; y++) {
                    int add = y + radius;
                    if (add < h && y > 0) {
                        int c = src[add * w + x];
                        rSum += (c >> 16) & 0xFF;
                        gSum += (c >> 8) & 0xFF;
                        bSum += c & 0xFF;
                        span++;
                    }
                    int rem = y - radius - 1;
                    if (rem >= 0) {
                        int c = src[rem * w + x];
                        rSum -= (c >> 16) & 0xFF;
                        gSum -= (c >> 8) & 0xFF;
                        bSum -= c & 0xFF;
                        span--;
                    }
                    dst[y * w + x] = 0xFF000000 | ((rSum / span) << 16) | ((gSum / span) << 8) | (bSum / span);
                }
            }
        }
    }

    private static int[] extractCoverColors(Bitmap bmp) {
        Bitmap small = Bitmap.createScaledBitmap(bmp, 24, 24, true);
        int[] pixels = new int[24 * 24];
        small.getPixels(pixels, 0, 24, 0, 0, 24, 24);
        if (small != bmp && !small.isRecycled()) small.recycle();
        return new int[] { accent(pixels), extractDeepAmbientColor(pixels) };
    }

    private void applyCoverAtmosphereUi() {
        View scrim = mRoot.findViewById(R.id.meetune_player_scrim);
        if (scrim != null) {
            if (mAmbientScrim == null) {
                mAmbientScrim = new AmbientScrimDrawable();
            }
            if (scrim.getBackground() != mAmbientScrim) {
                scrim.setBackground(mAmbientScrim);
            }
            if (scrim.getVisibility() != View.VISIBLE) {
                scrim.setVisibility(View.VISIBLE);
            }
        }
        View ambient = mRoot.findViewById(R.id.meetune_player_ambient);
        if (ambient != null && ambient.getVisibility() != View.GONE) {
            ambient.setVisibility(View.GONE);
        }
        if (mBg != null && mBg.getVisibility() != View.GONE) {
            mBg.setImageDrawable(null);
            mBg.setVisibility(View.GONE);
        }
    }

    private static int extractDeepAmbientColor(int[] pixels) {
        float[] weight = new float[12], sat = new float[12], x = new float[12], y = new float[12];
        float[] hsv = new float[3];
        for (int pixel : pixels) {
            Color.colorToHSV(pixel, hsv);
            float score = hsv[1] * (0.25f + hsv[2]);
            if (score < 0.08f) continue;
            int b = Math.min(11, (int) (hsv[0] / 30f));
            weight[b] += score;
            sat[b] += hsv[1] * score;
            x[b] += (float) Math.cos(Math.toRadians(hsv[0])) * score;
            y[b] += (float) Math.sin(Math.toRadians(hsv[0])) * score;
        }
        int best = 0;
        for (int b = 1; b < 12; b++) {
            if (weight[b] > weight[best]) best = b;
        }
        if (weight[best] < pixels.length * 0.03f) {
            return 0x0D1518;
        }
        float hue = (float) Math.toDegrees(Math.atan2(y[best], x[best]));
        if (hue < 0f) hue += 360f;
        float avgSat = Math.max(0.32f, Math.min(0.72f, sat[best] / weight[best]));
        float deepVal = 0.15f;
        return Color.HSVToColor(new float[] {hue, avgSat, deepVal}) & 0x00FFFFFF;
    }

    private static int pastelAccent(int accentColor) {
        int r = Math.min(255, Math.round(Color.red(accentColor) * 0.45f + 255f * 0.55f));
        int g = Math.min(255, Math.round(Color.green(accentColor) * 0.45f + 255f * 0.55f));
        int b = Math.min(255, Math.round(Color.blue(accentColor) * 0.45f + 255f * 0.55f));
        return Color.rgb(r, g, b);
    }

    private static final class AmbientScrimDrawable extends android.graphics.drawable.Drawable {
        private final Paint mBlackPaint = new Paint();
        private int mStageBottom;
        private int mWidth;
        private int mHeight;

        AmbientScrimDrawable() {
            mBlackPaint.setColor(0xFF000000);
            mBlackPaint.setStyle(Paint.Style.FILL);
        }

        void setStageBottom(int stageBottomPx) {
            int clamped = Math.max(0, stageBottomPx);
            if (mStageBottom != clamped) {
                mStageBottom = clamped;
                invalidateSelf();
            }
        }

        @Override
        protected void onBoundsChange(@androidx.annotation.NonNull Rect bounds) {
            super.onBoundsChange(bounds);
            mWidth = bounds.width();
            mHeight = bounds.height();
        }

        @Override
        public void draw(@androidx.annotation.NonNull Canvas canvas) {
            if (mWidth <= 0 || mHeight <= 0 || mStageBottom >= mHeight) return;
            canvas.drawRect(0f, (float) mStageBottom, (float) mWidth, (float) mHeight, mBlackPaint);
        }

        @Override public void setAlpha(int alpha) { }
        @Override public void setColorFilter(@Nullable android.graphics.ColorFilter colorFilter) { }
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    private static boolean isPointInView(@Nullable View view, float rawX, float rawY) {
        if (view == null || view.getVisibility() != View.VISIBLE || view.getWidth() == 0 || view.getHeight() == 0) {
            return false;
        }
        int[] loc = new int[2];
        view.getLocationOnScreen(loc);
        return rawX >= loc[0] && rawX <= loc[0] + view.getWidth()
                && rawY >= loc[1] && rawY <= loc[1] + view.getHeight();
    }

    private void setupArtSwipe() {
        FadeImage artView = (FadeImage) mArt;
        View touchTarget = mStage != null ? mStage : mArt;
        float touchSlop = ViewConfiguration.get(mRoot.getContext()).getScaledTouchSlop();
        float dp = mRoot.getResources().getDisplayMetrics().density;
        float velocityThresholdPx = 420f * dp;
        touchTarget.setOnTouchListener(new View.OnTouchListener() {
            private float mDownRawX;
            private float mDownRawY;
            private boolean mLockedHoriz;
            private boolean mRejectedVert;
            private float mLastDx;
            @Nullable private VelocityTracker mVelocity;

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                if (mMode != NORMAL || mVideoMode) return false;
                int action = event.getActionMasked();
                if (mSpotlightFrame != null) {
                    mSpotlightFrame.onScreenPointer(event.getRawX(), event.getRawY(), action, false);
                }
                switch (action) {
                    case MotionEvent.ACTION_DOWN:
                        if (isPointInView(mControlsColumn, event.getRawX(), event.getRawY())
                                || isPointInView(mSegmentBar, event.getRawX(), event.getRawY())
                                || isPointInView(mCloseGlass, event.getRawX(), event.getRawY())
                                || isPointInView(mModePill, event.getRawX(), event.getRawY())
                                || isPointInView(mTopActionsPill, event.getRawX(), event.getRawY())) {
                            return false;
                        }
                        mDownRawX = event.getRawX();
                        mDownRawY = event.getRawY();
                        mLockedHoriz = false;
                        mRejectedVert = false;
                        mLastDx = 0f;
                        recycleVelocity();
                        mVelocity = VelocityTracker.obtain();
                        mVelocity.addMovement(event);
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        if (mRejectedVert) return false;
                        if (mVelocity != null) mVelocity.addMovement(event);
                        float dx = event.getRawX() - mDownRawX;
                        float dy = event.getRawY() - mDownRawY;
                        if (!mLockedHoriz) {
                            if (Math.abs(dy) > touchSlop && Math.abs(dy) > Math.abs(dx)) {
                                mRejectedVert = true;
                                return false;
                            }
                            if (Math.abs(dx) > touchSlop && Math.abs(dx) > Math.abs(dy) * 1.15f) {
                                mLockedHoriz = true;
                                if (v.getParent() != null) {
                                    v.getParent().requestDisallowInterceptTouchEvent(true);
                                }
                                if (validNextCoverPair() == null || validPrevCoverPair() == null) {
                                    fetchNextArt();
                                }
                                artView.beginSwipe();
                            }
                        }
                        if (mLockedHoriz) {
                            mLastDx = dx;
                            float dir = dx < 0f ? 1f : -1f;
                            FadeImage.CoverPair preview = dir > 0f ? validNextCoverPair() : validPrevCoverPair();
                            float width = Math.max(1f, artView.getWidth() > 0 ? artView.getWidth() : v.getWidth());
                            float rawP = Math.min(Math.abs(dx) / Math.max(width * 0.92f, 1f), 1f);
                            artView.updateSwipe(rawP, dir, preview);
                            return true;
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        if (v.getParent() != null) {
                            v.getParent().requestDisallowInterceptTouchEvent(false);
                        }
                        float vxPxPerSec = 0f;
                        if (mVelocity != null) {
                            mVelocity.addMovement(event);
                            mVelocity.computeCurrentVelocity(1000);
                            vxPxPerSec = mVelocity.getXVelocity();
                            recycleVelocity();
                        }
                        if (mLockedHoriz) {
                            float dxUp = action == MotionEvent.ACTION_UP ? (event.getRawX() - mDownRawX) : mLastDx;
                            float width = Math.max(1f, artView.getWidth() > 0 ? artView.getWidth() : v.getWidth());
                            float rawP = Math.min(Math.abs(dxUp) / Math.max(width * 0.92f, 1f), 1f);
                            float dirUp = dxUp < 0f ? 1f : -1f;
                            boolean commit = action == MotionEvent.ACTION_UP
                                    && (rawP >= 0.22f || (Math.abs(vxPxPerSec) >= velocityThresholdPx
                                            && Math.signum(-vxPxPerSec) == dirUp));
                            if (commit) {
                                Haptics.click(v);
                                boolean commitNext = dirUp > 0f;
                                mDir = commitNext ? 1 : -1;
                                if (!commitNext) {
                                    mRoot.postDelayed(() -> mDir = 1, 3000);
                                }
                                FadeImage.CoverPair committedPreview = commitNext ? validNextCoverPair() : validPrevCoverPair();
                                mSwitchedFromPreloadId = committedPreview != null ? committedPreview.videoId : null;
                                String beforeId = mVideoId;
                                long dur = Math.max(380L, Math.round((1f - rawP) * 540L));
                                artView.settleSwipe(true, dur);
                                if (commitNext) {
                                    mControls.next();
                                } else {
                                    mControls.previous();
                                    mRoot.postDelayed(() -> {
                                        if (beforeId != null && beforeId.equals(mVideoId)) {
                                            artView.settleSwipe(false, Math.max(300L, Math.round(artView.getProgress() * 460L)));
                                        }
                                    }, 450);
                                }
                            } else {
                                long dur = Math.max(300L, Math.round(rawP * 460L));
                                artView.settleSwipe(false, dur);
                            }
                        }
                        return true;
                }
                return false;
            }

            private void recycleVelocity() {
                if (mVelocity != null) {
                    mVelocity.recycle();
                    mVelocity = null;
                }
            }
        });
    }

    private void syncAmbientMotion() {
        if (mVideoAmbientGlow != null) {
            mVideoAmbientGlow.setPlaying(isShown() && mHostActive && mMode == NORMAL && mVideoMode && mControls.playing());
        }
    }

    public void setHostActive(boolean active) {
        if (mHostActive == active) return;
        mHostActive = active;
        syncAmbientMotion();
    }

    private void syncArtPlayScale(boolean playing, boolean animate) {
        if (mMinimizing) return;
        mArtPlayScale = 1.0f;
        mArtScalePlaying = playing;
        mArt.animate().cancel();
        if (mArt.getScaleX() != 1f || mArt.getScaleY() != 1f) {
            mArt.setScaleX(1f);
            mArt.setScaleY(1f);
            followArt();
        }
    }

    private static boolean isReducedMotion(Context context) {
        return Settings.Global.getFloat(context.getContentResolver(),
                Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f;
    }

    /** Offloads cover bitmap ownership, letterbox trimming, 192x192 blur companion, and palette off UI thread. */
    private void showArtOffThread(@Nullable android.graphics.drawable.Drawable art, int gen, boolean failed) {
        FadeImage artView = (FadeImage) mArt;
        final String targetVideoId = mVideoId;
        if (failed || art == null) {
            FadeImage.CoverPair distinctPlaceholder = artView.createDistinctPlaceholderPair();
            applyResolvedArt(distinctPlaceholder, Color.WHITE, gen);
            return;
        }
        // Snapshot immutable bitmap/draw synchronously ONLY for tiny vector drawables; Glide BitmapDrawable stays valid across worker read.
        final Bitmap glideBitmap = (art instanceof BitmapDrawable) ? ((BitmapDrawable) art).getBitmap() : null;
        final android.graphics.drawable.Drawable nonBitmapDrawable = glideBitmap == null ? art : null;
        Lyrics.POOL.execute(() -> {
            Bitmap owned;
            if (glideBitmap != null && !glideBitmap.isRecycled()) {
                owned = FadeImage.toOwnedBitmapFromBitmap(glideBitmap);
            } else if (nonBitmapDrawable != null) {
                owned = FadeImage.toOwnedBitmap(nonBitmapDrawable);
            } else {
                owned = null;
            }
            if (owned == null) {
                FadeImage.CoverPair distinctPlaceholder = artView.createDistinctPlaceholderPair();
                mRoot.post(() -> applyResolvedArt(distinctPlaceholder, Color.WHITE, gen));
                return;
            }
            FadeImage.CoverPair pair = FadeImage.buildCoverPair(targetVideoId, owned);
            int[] colors = extractCoverColors(owned);
            final int accent = colors[0];
            mRoot.post(() -> applyResolvedArt(pair, accent, gen));
        });
    }

    private void applyResolvedArt(FadeImage.CoverPair pair, int accent, int gen) {
        if (gen != mArtGeneration) return;
        if (pair.videoId != null && mVideoId != null && !pair.videoId.equals(mVideoId)) return;
        FadeImage artView = (FadeImage) mArt;
        Bitmap owned = pair.sharp;
        int w = owned.getWidth();
        int h = owned.getHeight();
        mArtShape = w > 0 && h > 0 ? Math.min(1f, h / (float) w) : 1f;
        mArtAspect = w > 0 && h > 0 ? (w / (float) h) : 1f;

        boolean wasSwitching = mSwitchingArt;
        boolean alreadyPreloaded = mVideoId != null && mVideoId.equals(mSwitchedFromPreloadId);
        boolean shouldAnimate = artView.hasActiveSwipeOrMorph()
                || (wasSwitching && artView.hasCurrentBitmap() && !alreadyPreloaded);
        if (alreadyPreloaded) {
            mSwitchedFromPreloadId = null;
        }
        mSwitchingArt = false;
        artView.setCoverPair(pair, shouldAnimate, mDir);
        if (owned != null && !owned.isRecycled()) {
            if (mMiniAvatar != null) {
                images().clear(mMiniAvatar);
                mMiniAvatar.setImageBitmap(owned);
            }
            if (mVideoId != null) {
                String fallbackUrl = mVideo != null ? MeeTune.art(mVideo) : null;
                MeeTune.syncMiniArt(mVideoId, owned, fallbackUrl);
            }
        }
        applyCoverAtmosphereUi();
        mAccent = accent;
        if (mMiniCaption != null) mMiniCaption.setTextColor(pastelAccent(accent));
        if (mQueueBars != null) mQueueBars.setColor(accent);
    }

    /**
     * The app's image loader, not the player activity's: the activity holds its images while a song
     * opens until the first video frame, and a song shows none, so the cover waited for the hold's
     * 6 s timeout on every switch.
     */
    private com.bumptech.glide.RequestManager images() {
        return Glide.with(mArt.getContext().getApplicationContext());
    }

    void bind(@Nullable Video video) {
        if (video == null) return;
        mVideo = video;
        boolean switching = mVideoId != null && video.videoId != null && !video.videoId.equals(mVideoId);
        View smoothHint = mRoot.findViewById(R.id.meetune_player_smooth_hint);
        smoothHint.setVisibility(MeeTune.showSmoothHint(mRoot.getContext()) ? View.VISIBLE : View.GONE);
        mRoot.findViewById(R.id.meetune_player_smooth_hint_close).setOnClickListener(v -> {
            MeeTune.closeSmoothHint(v.getContext());
            smoothHint.setVisibility(View.GONE);
        });
        Runnable names = () -> {
            mTitle.setText(video.getTitle());
            mTitle.setSelected(true);
            mArtist.setText(video.getAuthor());
            if (mMeta != null) {
                mMeta.setVisibility(View.GONE);
            }
            if (mCardTitle != null) mCardTitle.setText(video.getTitle());
            if (mCardArtist != null) mCardArtist.setText(video.getAuthor());
            ((TextView) mRoot.findViewById(R.id.meetune_player_head_title)).setText(video.getTitle());
            ((TextView) mRoot.findViewById(R.id.meetune_player_head_artist)).setText(video.getAuthor());
            if (mQueueHeadTitle != null) mQueueHeadTitle.setText(video.getTitle());
            syncMiniCaption();
        };
        View nameBlock = (View) mTitle.getParent();
        Object oldCaptionBlur = nameBlock.getTag(R.id.meetune_player_title_row);
        if (oldCaptionBlur instanceof ValueAnimator) {
            ((ValueAnimator) oldCaptionBlur).cancel();
        }
        nameBlock.animate().cancel();
        if (switching) {
            mSwitchingArt = true;
            names.run();
            if (isReducedMotion(mRoot.getContext())) {
                nameBlock.setTranslationY(0f);
                nameBlock.setAlpha(1f);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    nameBlock.setRenderEffect(null);
                }
            } else {
                float dp = mRoot.getResources().getDisplayMetrics().density;
                nameBlock.setTranslationY(12f * dp);
                nameBlock.setAlpha(0f);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    float maxBlur = 6f * dp;
                    nameBlock.setRenderEffect(RenderEffect.createBlurEffect(maxBlur, maxBlur, Shader.TileMode.CLAMP));
                    ValueAnimator blur = ValueAnimator.ofFloat(maxBlur, 0f);
                    blur.setDuration(720);
                    blur.setInterpolator(CAPTION_INTERP);
                    blur.addUpdateListener(anim -> {
                        float r = (float) anim.getAnimatedValue();
                        nameBlock.setRenderEffect(r > 0.25f
                                ? RenderEffect.createBlurEffect(r, r, Shader.TileMode.CLAMP)
                                : null);
                    });
                    blur.addListener(new AnimatorListenerAdapter() {
                        @Override
                        public void onAnimationEnd(Animator animation) {
                            nameBlock.setRenderEffect(null);
                        }
                    });
                    nameBlock.setTag(R.id.meetune_player_title_row, blur);
                    blur.start();
                }
                nameBlock.animate().alpha(1f).translationY(0f).setDuration(720)
                        .setInterpolator(CAPTION_INTERP)
                        .withEndAction(() -> {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                nameBlock.setRenderEffect(null);
                            }
                        }).start();
            }
        } else {
            nameBlock.setTranslationY(0f);
            nameBlock.setAlpha(1f);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                nameBlock.setRenderEffect(null);
            }
            names.run();
        }
        if (video.videoId != null && !video.videoId.equals(mVideoId)) {
            FadeImage artView = (FadeImage) mArt;
            FadeImage.CoverPair leavingPair = artView.getCurrentPair();
            FadeImage.CoverPair preloaded = null;
            if (video.videoId.equals(mNextCoverVideoId)
                    && mNextCoverPair != null
                    && video.videoId.equals(mNextCoverPair.videoId)
                    && !mNextCoverPair.sharp.isRecycled()) {
                preloaded = mNextCoverPair;
            } else if (video.videoId.equals(mPrevCoverVideoId)
                    && mPrevCoverPair != null
                    && video.videoId.equals(mPrevCoverPair.videoId)
                    && !mPrevCoverPair.sharp.isRecycled()) {
                preloaded = mPrevCoverPair;
            }
            // Cancel any in-flight preloads from earlier tracks so stale bitmaps can never overwrite slots.
            invalidatePreloadTargets();
            if (mDir >= 0 && mVideoId != null && leavingPair != null && mVideoId.equals(leavingPair.videoId)) {
                mPrevCoverPair = leavingPair;
                mPrevCoverVideoId = mVideoId;
            } else {
                mPrevCoverPair = null;
                mPrevCoverVideoId = null;
            }
            mNextCoverPair = null;
            mNextCoverVideoId = null;
            if (mSwitchedFromPreloadId != null && !mSwitchedFromPreloadId.equals(video.videoId)) {
                mSwitchedFromPreloadId = null;
            }
            if (preloaded != null && !artView.hasActiveSwipeOrMorph() && artView.hasCurrentBitmap()) {
                mSwitchedFromPreloadId = video.videoId;
                artView.startAdvanceCloudFade(preloaded, mDir >= 0 ? 1f : -1f);
            }
            mVideoId = video.videoId;
            mTrackOmvVideoId = null;
            if (mVideoMode) {
                mVideoMode = false;
                stopVideoMode(false);
                layoutCardStage(true);
                updateModePillUi(false);
            }
            if (mModePill != null) {
                mModePill.animate().cancel();
                mModePill.setVisibility(View.GONE);
            }
            mNextArtFetched = false;
            String highResArt = MeeTune.artHighRes(video);
            com.bumptech.glide.RequestManager images = images();
            images.load(highResArt).into((ImageView) mRoot.findViewById(R.id.meetune_player_head_art));
            if (mQueueHeadArt != null) {
                images.load(highResArt).into(mQueueHeadArt);
            }
            if (mMiniAvatar != null) {
                images.clear(mMiniAvatar);
                buildCoverRequest(images, mRoot.getContext(), video.videoId, video, highResArt).into(mMiniAvatar);
            }
            MeeTune.syncMiniArt(video.videoId, null, highResArt);
            fetchLyrics(video);
            reloadCanvas(video);
            if (mRoot.getContext() instanceof android.app.Activity) {
                MeeTune.learn((android.app.Activity) mRoot.getContext(), video); // the menu's Open album, Open artist
                MeeTune.checkLike((android.app.Activity) mRoot.getContext(), video.videoId, this::update); // the heart
                MeeTune.remember(mRoot.getContext(), video); // MeeTune's own History
            }
            final int gen = ++mArtGeneration;
            String id = video.videoId;
            if (mCoverTarget != null) {
                images.clear(mCoverTarget);
                mCoverTarget = null;
            }
            com.bumptech.glide.RequestBuilder<android.graphics.drawable.Drawable> cover =
                    buildCoverRequest(images, mRoot.getContext(), id, video, highResArt);
            int targetPx = coverTargetPx(mRoot.getContext());
            mCoverTarget = cover.into(new com.bumptech.glide.request.target.CustomTarget<android.graphics.drawable.Drawable>(targetPx, targetPx) {
                @Override
                public void onLoadCleared(@Nullable android.graphics.drawable.Drawable placeholder) {
                }

                @Override
                public void onLoadFailed(@Nullable android.graphics.drawable.Drawable error) {
                    if (gen == mArtGeneration) {
                        showArtOffThread(null, gen, true);
                    }
                }

                @Override
                public void onResourceReady(@androidx.annotation.NonNull android.graphics.drawable.Drawable art,
                                            @Nullable com.bumptech.glide.request.transition.Transition<? super android.graphics.drawable.Drawable> t) {
                    if (gen == mArtGeneration) {
                        showArtOffThread(art, gen, false);
                    }
                }
            });
            mRoot.post(this::fetchNextArt);
        }
    }

    private static int coverTargetPx(Context context) {
        int screenW = context.getResources().getDisplayMetrics().widthPixels;
        return Math.min(1600, Math.max(screenW, 1440));
    }

    private static com.bumptech.glide.request.RequestOptions coverDecodeOptions(Context context) {
        int targetPx = coverTargetPx(context);
        return new com.bumptech.glide.request.RequestOptions()
                .override(targetPx, targetPx)
                .format(com.bumptech.glide.load.DecodeFormat.PREFER_ARGB_8888)
                .downsample(com.bumptech.glide.load.resource.bitmap.DownsampleStrategy.CENTER_OUTSIDE);
    }

    private static com.bumptech.glide.RequestBuilder<android.graphics.drawable.Drawable> buildCoverRequest(
            com.bumptech.glide.RequestManager images, Context context, String id, @Nullable Video video, String artUrl) {
        com.bumptech.glide.request.RequestOptions opts = coverDecodeOptions(context);
        String maxRes = "https://i.ytimg.com/vi/" + id + "/maxresdefault.jpg";
        String sd = "https://i.ytimg.com/vi/" + id + "/sddefault.jpg";
        String hq = "https://i.ytimg.com/vi/" + id + "/hqdefault.jpg";
        com.bumptech.glide.RequestBuilder<android.graphics.drawable.Drawable> hqReq =
                images.load(hq).apply(opts);
        com.bumptech.glide.RequestBuilder<android.graphics.drawable.Drawable> sdReq =
                images.load(sd).apply(opts)
                        .listener(new com.bumptech.glide.request.RequestListener<android.graphics.drawable.Drawable>() {
                            @Override
                            public boolean onLoadFailed(@Nullable com.bumptech.glide.load.engine.GlideException e, Object model,
                                                        @androidx.annotation.NonNull com.bumptech.glide.request.target.Target<android.graphics.drawable.Drawable> target, boolean first) {
                                NO_SDRES.add(id);
                                return false;
                            }

                            @Override
                            public boolean onResourceReady(@androidx.annotation.NonNull android.graphics.drawable.Drawable resource,
                                                           @androidx.annotation.NonNull Object model,
                                                           com.bumptech.glide.request.target.Target<android.graphics.drawable.Drawable> target,
                                                           @androidx.annotation.NonNull com.bumptech.glide.load.DataSource dataSource, boolean first) {
                                return false;
                            }
                        }).error(hqReq);
        com.bumptech.glide.RequestBuilder<android.graphics.drawable.Drawable> ytChain;
        if (NO_MAXRES.contains(id) && NO_SDRES.contains(id)) {
            ytChain = hqReq;
        } else if (NO_MAXRES.contains(id)) {
            ytChain = sdReq;
        } else {
            com.bumptech.glide.RequestBuilder<android.graphics.drawable.Drawable> afterMax =
                    NO_SDRES.contains(id) ? hqReq : sdReq;
            ytChain = images.load(maxRes).apply(opts)
                    .listener(new com.bumptech.glide.request.RequestListener<android.graphics.drawable.Drawable>() {
                        @Override
                        public boolean onLoadFailed(@Nullable com.bumptech.glide.load.engine.GlideException e, Object model,
                                                    @androidx.annotation.NonNull com.bumptech.glide.request.target.Target<android.graphics.drawable.Drawable> target, boolean first) {
                            NO_MAXRES.add(id);
                            return false;
                        }

                        @Override
                        public boolean onResourceReady(@androidx.annotation.NonNull android.graphics.drawable.Drawable resource,
                                                       @androidx.annotation.NonNull Object model,
                                                       com.bumptech.glide.request.target.Target<android.graphics.drawable.Drawable> target,
                                                       @androidx.annotation.NonNull com.bumptech.glide.load.DataSource dataSource, boolean first) {
                            return false;
                        }
                    }).error(afterMax);
        }

        if (!MeeTune.isGoogleArtUrl(artUrl)) {
            return ytChain;
        }
        com.bumptech.glide.RequestBuilder<android.graphics.drawable.Drawable> fallbackReq = ytChain;
        String rawOrig = MeeTune.artOriginal(video);
        if (rawOrig != null && !rawOrig.isEmpty() && !rawOrig.equals(artUrl)) {
            fallbackReq = images.load(rawOrig).apply(opts).error(fallbackReq);
        }
        String alt1080 = MeeTune.artHighResFallback(video);
        if (!alt1080.isEmpty() && !alt1080.equals(artUrl) && !alt1080.equals(rawOrig)) {
            fallbackReq = images.load(alt1080).apply(opts).error(fallbackReq);
        }
        return images.load(artUrl).apply(opts).error(fallbackReq);
    }

    // ----------------------------------------------------------------------------- lyrics

    private void fetchLyrics(Video video) {
        String id = video.videoId;
        mLyricsHeld = true;
        mLyricsHeldAt = android.os.SystemClock.uptimeMillis();
        mLyrics = null;
        mLyricsAsked = false;
        mLyricsOffset = 0;
        Lyrics kept = keptLyrics(mRoot.getContext(), video);
        if (kept != null) { // saved with the song's download: no internet needed
            mLyricsAsked = true;
            mLyrics = kept;
            showLyrics();
            return;
        }
        showLyrics();
        Lyrics.fetch(id, video.getTitle() != null ? video.getTitle() : "",
                video.getAuthor() != null ? video.getAuthor() : "", song -> {
                    if (!id.equals(mVideoId)) return; // an answer for the song before
                    mLyricsAsked = true;
                    mLyrics = song != null ? song.lyrics(song.shown) : null;
                    showLyrics();
                });
    }

    private static java.io.File lyricsFile(Context context, String videoId) {
        return new java.io.File(context.getFilesDir(), "meetune_lyrics/" + videoId + ".lrc");
    }

    /**
     * Saves a downloaded song's lyrics on the phone, for the player to show offline. The file's first
     * line is T (timed) or U, then the source; the rest is LRC or plain lines.
     */
    public static void keepLyrics(Context context, Video video) {
        if (video == null || video.videoId == null) return;
        java.io.File file = lyricsFile(context.getApplicationContext(), video.videoId);
        Lyrics.fetch(video.videoId, video.getTitle() != null ? video.getTitle() : "",
                video.getAuthor() != null ? video.getAuthor() : "", song -> {
                    Lyrics lyrics = song != null ? song.lyrics(song.shown) : null;
                    if (lyrics == null || lyrics.lines.isEmpty()) return;
                    StringBuilder out = new StringBuilder(lyrics.times != null ? "T" : "U")
                            .append(lyrics.source != null ? lyrics.source : "").append('\n');
                    for (int i = 0; i < lyrics.lines.size(); i++) {
                        if (lyrics.times != null) {
                            long t = lyrics.times[i];
                            out.append(String.format(Locale.ROOT, "[%02d:%02d.%03d]", t / 60_000, t / 1000 % 60, t % 1000));
                        }
                        out.append(lyrics.lines.get(i).replace('\n', ' ')).append('\n');
                    }
                    Lyrics.POOL.execute(() -> {
                        file.getParentFile().mkdirs();
                        try (java.io.FileOutputStream stream = new java.io.FileOutputStream(file)) {
                            stream.write(out.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                        } catch (java.io.IOException ignored) {
                            // no space: the player asks online as before
                        }
                    });
                });
    }

    /** Drops a song's saved lyrics with its download. */
    public static void forgetLyrics(Context context, String videoId) {
        //noinspection ResultOfMethodCallIgnored
        lyricsFile(context.getApplicationContext(), videoId).delete();
    }

    @Nullable
    private static Lyrics keptLyrics(Context context, Video video) {
        java.io.File file = lyricsFile(context, video.videoId);
        if (!file.isFile()) return null;
        try (java.util.Scanner in = new java.util.Scanner(file, "UTF-8")) {
            String text = in.useDelimiter("\\A").hasNext() ? in.next() : "";
            int cut = text.indexOf('\n');
            if (cut < 1) return null;
            String source = text.substring(1, cut);
            String body = text.substring(cut + 1);
            String title = video.getTitle() != null ? video.getTitle() : "";
            String artist = video.getAuthor() != null ? video.getAuthor() : "";
            return text.charAt(0) == 'T' ? Lyrics.parseLrc(body, title, artist, source)
                    : new Lyrics(title, artist, java.util.Arrays.asList(body.split("\n")), null, source);
        } catch (Exception e) {
            return null;
        }
    }

    /** The lines into the lyrics page; the line over the bar shows only for timed lyrics. */
    private void showLyrics() {
        Context context = mRoot.getContext();
        float density = context.getResources().getDisplayMetrics().density;
        mLyricLines.removeAllViews();
        mSung = -2;
        if (mLyrics == null || mLyrics.lines.isEmpty()) {
            mLyricLines.addView(lyricLine(context.getString(mLyricsAsked
                    ? R.string.meetune_lyrics_none : R.string.meetune_lyrics_finding), 22, 0x99FFFFFF));
        } else if (mLyrics.times == null) {
            TextView text = lyricLine(String.join("\n", mLyrics.lines), 22, 0xE6FFFFFF);
            text.setLineSpacing(0, 1.25f);
            mLyricLines.addView(text);
        } else {
            for (String words : mLyrics.lines) {
                TextView line = lyricLine(words, 30, 0x59FFFFFF);
                line.setPadding(0, 0, 0, Math.round(20 * density));
                mLyricLines.addView(line);
            }
        }
        if (mLyrics != null && mLyrics.source != null && !mLyrics.source.isEmpty()) {
            TextView source = lyricLine(context.getString(R.string.mobile_lyrics_source, mLyrics.source), 14, 0x99FFFFFF);
            source.setTypeface(com.newtube.mobile.ui.meetune.MeeTuneFonts.sansRegular(source.getContext()));
            source.setPadding(0, Math.round(12 * density), 0, 0);
            mLyricLines.addView(source);
        }
        followLyrics(mControls.position());
    }

    private TextView lyricLine(CharSequence text, int sp, int color) {
        TextView line = new TextView(mRoot.getContext());
        line.setText(text);
        line.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, sp);
        line.setTextColor(color);
        line.setTypeface(com.newtube.mobile.ui.meetune.MeeTuneFonts.sansBold(line.getContext()));
        return line;
    }

    public long lyricsOffset() {
        return mLyricsOffset;
    }

    public void setLyricsOffset(long offsetMs) {
        mLyricsOffset = offsetMs;
    }

    private boolean timed() {
        return mLyrics != null && mLyrics.times != null && !mLyrics.lines.isEmpty();
    }

    /** Lights the sung line, keeps it a third of the way down, and puts it over the bar. */
    private boolean mLyricsHeld;
    private long mLyricsHeldAt;

    private void followLyrics(long position) {
        if (!timed()) return;
        if (mLyricsHeld) { // the new song's start (or 4 s, for a song resumed midway) lets them follow
            if (position >= 1500 && android.os.SystemClock.uptimeMillis() - mLyricsHeldAt < 4000) return;
            mLyricsHeld = false;
        }
        long[] times = mLyrics.times;
        long at = position + LEAD_MS + mLyricsOffset;
        int sung = -1;
        while (sung + 1 < times.length && times[sung + 1] <= at) sung++;
        if (sung == mSung) return;
        if (mSung >= 0 && mSung < mLyricLines.getChildCount()) {
            ((TextView) mLyricLines.getChildAt(mSung)).setTextColor(0x59FFFFFF);
        }
        mSung = sung;
        if (sung < 0 || sung >= mLyricLines.getChildCount()) return;
        View line = mLyricLines.getChildAt(sung);
        ((TextView) line).setTextColor(0xFFFFFFFF);
        syncMiniCaption();
        if ((mMode == LYRICS || mMode == FULL) && android.os.SystemClock.uptimeMillis() - mTouchedAt > HANDS_OFF_MS) {
            mLyricsScroll.post(() -> mLyricsScroll.smoothScrollTo(0,
                    Math.max(0, mLyricLines.getTop() + line.getTop() - ((LyricsScroll) mLyricsScroll).room() / 3)));
        }
    }

    private void syncMiniCaption() {
        if (mMiniCaption == null) return;
        String text = null;
        if (timed() && mSung >= 0 && mSung < mLyrics.lines.size()) {
            text = mLyrics.lines.get(mSung);
        }
        if (android.text.TextUtils.isEmpty(text)) {
            text = MeeTune.albumName(mVideo);
        }
        if (android.text.TextUtils.isEmpty(text)) {
            text = mRoot.getContext().getString(R.string.meetune_now_playing);
        }
        if (!android.text.TextUtils.equals(mMiniCaption.getText(), text)) {
            mMiniCaption.setText(text);
        }
    }

    void toggleLyrics() {
        setMode(mMode == LYRICS || mMode == FULL ? NORMAL : LYRICS);
    }

    boolean isLyricsOpen() {
        return mMode == LYRICS || mMode == FULL;
    }

    boolean isSubPageOpen() {
        return mMode != NORMAL;
    }

    boolean closeSubPage() {
        if (mMode != NORMAL) {
            setMode(NORMAL);
            return true;
        }
        return false;
    }

    /**
     * NORMAL: the big art and the song over the controls. LYRICS: the song moves up small with its
     * star and More, the lines between it and the controls. FULL: the lines take the whole page
     * (the controls go), and More becomes Share.
     */
    private static int pageIndex(int mode) {
        return mode == QUEUE ? 2 : (mode == LYRICS || mode == FULL) ? 1 : 0;
    }

    private View pageView(int index) {
        if (index == 2) return mQueuePage;
        if (index == 1) return mPage;
        return mPlayerPage;
    }

    private void updateSegmentBar(boolean animate) {
        if (mSegmentBar == null || mSegmentIndicator == null) return;
        View parent = (View) mSegmentIndicator.getParent();
        int width = parent != null ? parent.getWidth() : 0;
        if (width <= 0) return;
        int idx = pageIndex(mMode);
        float segW = width / 3f;
        ViewGroup.LayoutParams lp = mSegmentIndicator.getLayoutParams();
        int targetW = Math.max(1, Math.round(segW));
        if (lp.width != targetW) {
            lp.width = targetW;
            mSegmentIndicator.setLayoutParams(lp);
        }
        float dp = mSegmentBar.getResources().getDisplayMetrics().density;
        float targetX = idx * segW;
        mSegmentIndicator.animate().cancel();
        if (animate && !isReducedMotion(mRoot.getContext())) {
            mSegmentIndicator.animate().translationX(targetX).setDuration(260L)
                    .setInterpolator(SEGMENT_INTERP).start();
        } else {
            mSegmentIndicator.setTranslationX(targetX);
        }
        if (mSegmentDiv0 != null) {
            mSegmentDiv0.setTranslationX(segW - 0.5f * dp);
            float div0Alpha = idx == 2 ? 1f : 0f;
            if (animate) mSegmentDiv0.animate().alpha(div0Alpha).setDuration(180L).start();
            else {
                mSegmentDiv0.animate().cancel();
                mSegmentDiv0.setAlpha(div0Alpha);
            }
        }
        if (mSegmentDiv1 != null) {
            mSegmentDiv1.setTranslationX(segW * 2f - 0.5f * dp);
            float div1Alpha = idx == 0 ? 1f : 0f;
            if (animate) mSegmentDiv1.animate().alpha(div1Alpha).setDuration(180L).start();
            else {
                mSegmentDiv1.animate().cancel();
                mSegmentDiv1.setAlpha(div1Alpha);
            }
        }
        styleSegment(mSegPlayerIcon, mSegPlayerLabel, idx == 0);
        styleSegment(mSegLyricsIcon, mSegLyricsLabel, idx == 1);
        styleSegment(mSegQueueIcon, mSegQueueLabel, idx == 2);
    }

    private void styleSegment(@Nullable ImageView icon, @Nullable TextView label, boolean active) {
        int color = active ? 0xFF141414 : 0xCCFFFFFF;
        if (icon != null) icon.setColorFilter(color);
        if (label != null) {
            label.setTextColor(color);
            label.setTypeface(active
                    ? com.newtube.mobile.ui.meetune.MeeTuneFonts.sansBold(label.getContext())
                    : com.newtube.mobile.ui.meetune.MeeTuneFonts.sansRegular(label.getContext()));
        }
    }

    private void setMode(int mode) {
        if (mode == FULL) mode = LYRICS;
        if (mode == mMode) return;
        int from = mMode;
        int fromIdx = pageIndex(from);
        int toIdx = pageIndex(mode);
        boolean queue = mode == QUEUE;
        boolean toPlayer = toIdx == 0;
        boolean wasPlayer = fromIdx == 0;
        mMode = mode;

        if (toPlayer != wasPlayer) {
            fade(mStage != null ? mStage : mArt, toPlayer);
            if (mVideoGlow != null && mVideoMode) {
                fade(mVideoGlow, toPlayer);
            }
            syncAmbientMotion();
        }

        View[] allPages = {mPlayerPage, mPage, mQueuePage};
        for (View p : allPages) {
            if (p != null) {
                p.animate().cancel();
                p.setLayerType(View.LAYER_TYPE_NONE, null);
            }
        }
        View fromPage = pageView(fromIdx);
        View toPage = pageView(toIdx);
        for (int i = 0; i < allPages.length; i++) {
            View p = allPages[i];
            if (p != null && i != fromIdx && i != toIdx) {
                p.setVisibility(View.GONE);
                p.setTranslationX(0f);
                p.setAlpha(1f);
            }
        }

        if (fromPage != toPage) {
            boolean reduced = isReducedMotion(mRoot.getContext());
            if (reduced) {
                if (fromPage != null) {
                    fromPage.setVisibility(View.GONE);
                    fromPage.setTranslationX(0f);
                    fromPage.setAlpha(1f);
                }
                if (toPage != null) {
                    toPage.setVisibility(View.VISIBLE);
                    toPage.setTranslationX(0f);
                    toPage.setAlpha(1f);
                }
            } else {
                float slidePx = 32f * mRoot.getResources().getDisplayMetrics().density;
                int dir = toIdx >= fromIdx ? 1 : -1;
                if (fromPage != null) {
                    fromPage.setLayerType(View.LAYER_TYPE_HARDWARE, null);
                    fromPage.animate()
                            .translationX(-dir * slidePx)
                            .alpha(0f)
                            .setDuration(260L)
                            .setInterpolator(SEGMENT_INTERP)
                            .withEndAction(() -> {
                                fromPage.setLayerType(View.LAYER_TYPE_NONE, null);
                                if (pageIndex(mMode) != fromIdx) {
                                    fromPage.setVisibility(View.GONE);
                                }
                                fromPage.setTranslationX(0f);
                                fromPage.setAlpha(1f);
                            })
                            .start();
                }
                if (toPage != null) {
                    toPage.setVisibility(View.VISIBLE);
                    toPage.setTranslationX(dir * slidePx);
                    toPage.setAlpha(0f);
                    toPage.setLayerType(View.LAYER_TYPE_HARDWARE, null);
                    toPage.animate()
                            .translationX(0f)
                            .alpha(1f)
                            .setDuration(260L)
                            .setInterpolator(SEGMENT_INTERP)
                            .withEndAction(() -> {
                                toPage.setLayerType(View.LAYER_TYPE_NONE, null);
                                toPage.setTranslationX(0f);
                                toPage.setAlpha(1f);
                            })
                            .start();
                }
            }
        }

        mTitleRow.setVisibility(View.VISIBLE);
        if (mTopActionsPill != null) {
            mTopActionsPill.setVisibility(View.VISIBLE);
        }
        updateSegmentBar(true);

        if (queue) {
            mQueueKey = null;
            refreshQueue();
            mQueueList.scrollToPosition(0);
        } else if (mQueueSearch.length() > 0 || mQueueSearch.hasFocus()) {
            mQueueSearch.setText(null);
            mQueueSearch.clearFocus();
            android.view.inputmethod.InputMethodManager keyboard = (android.view.inputmethod.InputMethodManager)
                    mRoot.getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
            if (keyboard != null) keyboard.hideSoftInputFromWindow(mQueueSearch.getWindowToken(), 0);
        }

        // Keep Bottom Fixed Dock 100% locked across Player, Lyrics, and Up next.
        mBottomStack.setVisibility(View.VISIBLE);
        mBottomStack.setAlpha(1f);
        mBottomStack.setScaleX(1f);
        mBottomStack.setScaleY(1f);
        mBottomStack.setTranslationY(0f);
        mControlsColumn.setClickable(mode != NORMAL);

        mSung = -2;
        mTouchedAt = -HANDS_OFF_MS;
        mRoot.post(() -> followLyrics(mControls.position()));
    }

    // ----------------------------------------------------------------------------- queue

    private static final int ROW_LABEL = 0;
    private static final int ROW_AUTOPLAY = 1; // AutoPlay's own header, its icon and a line under it
    private static final int ROW_NOW = 2;
    private static final int ROW_QUEUED = 3; // the listener's Play next / Add to queue
    private static final int ROW_RADIO = 4; // AutoPlay: the YouTube Music radio's songs
    private static final int ROW_SUGGESTED = 5; // YouTube's suggestions, until the radio is in: not editable

    private static final class QueueRow {
        final int kind;
        @Nullable final Video video;
        final int label;

        QueueRow(int kind, @Nullable Video video, int label) {
            this.kind = kind;
            this.video = video;
            this.label = label;
        }
    }

    private final View mQueuePage;
    private final View mQueueClose;
    private final android.widget.EditText mQueueSearch;
    private final androidx.recyclerview.widget.RecyclerView mQueueList;
    private final List<QueueRow> mQueueRows = new java.util.ArrayList<>();
    /** What the list shows (kinds, ids, the search): a tick that finds the same rebinds nothing. */
    @Nullable private String mQueueKey;
    private boolean mQueueDragging;
    @Nullable private EqBars mQueueBars;
    /** The cover's accent, for the queue's bars too. */
    private int mAccent = Color.WHITE;

    private void refreshQueue() {
        if (mVideo == null || mVideo.videoId == null) return;
        String query = mQueueSearch.getText().toString().trim().toLowerCase(Locale.ROOT);
        List<QueueRow> rows = new java.util.ArrayList<>();
        rows.add(new QueueRow(ROW_LABEL, null, R.string.mobile_watch_queue_now_playing));
        rows.add(new QueueRow(ROW_NOW, mVideo, 0));
        List<QueueRow> queued = new java.util.ArrayList<>();
        List<Video> after = com.liskovsoft.smartyoutubetv2.common.app.models.data.Playlist.instance().getAllAfterCurrent();
        if (after != null) {
            for (Video video : after) {
                if (video.fromQueue && !mVideo.videoId.equals(video.videoId) && matches(video, query)) {
                    queued.add(new QueueRow(ROW_QUEUED, video, 0));
                }
            }
        }
        if (!queued.isEmpty()) {
            rows.add(new QueueRow(ROW_LABEL, null, R.string.meetune_queue_playing_next));
            rows.addAll(queued);
        }
        List<Video> next = MeeTune.upNext(mVideo);
        int kind = ROW_RADIO;
        if (next.isEmpty()) {
            next = mControls.related();
            kind = ROW_SUGGESTED;
        }
        List<QueueRow> radio = new java.util.ArrayList<>();
        for (Video video : next) {
            if (video.videoId != null && !mVideo.videoId.equals(video.videoId) && matches(video, query)) {
                radio.add(new QueueRow(kind, video, 0));
            }
        }
        if (!radio.isEmpty() || query.isEmpty()) {
            rows.add(new QueueRow(ROW_AUTOPLAY, null, 0));
            rows.addAll(radio);
        }
        StringBuilder key = new StringBuilder(query);
        for (QueueRow row : rows) key.append('|').append(row.kind).append(row.video != null ? row.video.videoId : "");
        if (key.toString().equals(mQueueKey)) return;
        mQueueKey = key.toString();
        mQueueRows.clear();
        mQueueRows.addAll(rows);
        mQueue.notifyDataSetChanged();
        mRoot.post(this::fetchNextArt);
    }

    private static boolean matches(Video video, String query) {
        if (query.isEmpty()) return true;
        String title = video.getTitle(), artist = video.getAuthor();
        return (title != null && title.toLowerCase(Locale.ROOT).contains(query))
                || (artist != null && artist.toLowerCase(Locale.ROOT).contains(query));
    }

    /** The X: the playing song skips, a queued one leaves the queue, an AutoPlay one leaves the radio. */
    private void removeFromQueue(QueueRow row) {
        if (row.video == null) return;
        if (row.kind == ROW_NOW) {
            mControls.next();
            return;
        }
        if (row.kind == ROW_QUEUED) {
            com.liskovsoft.smartyoutubetv2.common.app.models.data.Playlist.instance().remove(row.video);
        } else if (row.kind == ROW_RADIO) {
            MeeTune.dropUpNext(row.video.videoId);
        }
        refreshQueue();
    }

    /** A dropped row: its section's new order goes to the playlist (queued) or the radio (AutoPlay). */
    private void commitQueueOrder(int kind) {
        List<Video> order = new java.util.ArrayList<>();
        for (QueueRow row : mQueueRows) if (row.kind == kind) order.add(row.video);
        if (kind == ROW_QUEUED) { // each in turn to just after the playing song, last first
            com.liskovsoft.smartyoutubetv2.common.app.models.data.Playlist playlist =
                    com.liskovsoft.smartyoutubetv2.common.app.models.data.Playlist.instance();
            for (int i = order.size() - 1; i >= 0; i--) playlist.next(order.get(i));
        } else if (kind == ROW_RADIO) {
            List<String> ids = new java.util.ArrayList<>();
            for (Video video : order) ids.add(video.videoId);
            MeeTune.reorderUpNext(ids);
        }
        mQueueKey = null;
        refreshQueue();
    }

    private static boolean editable(int kind) {
        return kind == ROW_QUEUED || kind == ROW_RADIO;
    }

    private final androidx.recyclerview.widget.ItemTouchHelper mQueueDrag = new androidx.recyclerview.widget.ItemTouchHelper(
            new androidx.recyclerview.widget.ItemTouchHelper.Callback() {
                private int mDragged = -1;

                @Override
                public int getMovementFlags(@androidx.annotation.NonNull androidx.recyclerview.widget.RecyclerView list,
                                            @androidx.annotation.NonNull androidx.recyclerview.widget.RecyclerView.ViewHolder holder) {
                    int at = holder.getBindingAdapterPosition();
                    boolean drags = at >= 0 && at < mQueueRows.size() && editable(mQueueRows.get(at).kind)
                            && mQueueSearch.length() == 0; // a filtered list has no places to move between
                    return drags ? makeMovementFlags(androidx.recyclerview.widget.ItemTouchHelper.UP
                            | androidx.recyclerview.widget.ItemTouchHelper.DOWN, 0) : 0;
                }

                @Override
                public boolean onMove(@androidx.annotation.NonNull androidx.recyclerview.widget.RecyclerView list,
                                      @androidx.annotation.NonNull androidx.recyclerview.widget.RecyclerView.ViewHolder holder,
                                      @androidx.annotation.NonNull androidx.recyclerview.widget.RecyclerView.ViewHolder target) {
                    int from = holder.getBindingAdapterPosition(), to = target.getBindingAdapterPosition();
                    if (from < 0 || to < 0 || mQueueRows.get(from).kind != mQueueRows.get(to).kind) return false; // within its section
                    java.util.Collections.swap(mQueueRows, from, to);
                    mQueue.notifyItemMoved(from, to);
                    mDragged = mQueueRows.get(to).kind;
                    return true;
                }

                @Override
                public void onSwiped(@androidx.annotation.NonNull androidx.recyclerview.widget.RecyclerView.ViewHolder holder, int direction) {
                }

                @Override
                public void onSelectedChanged(@Nullable androidx.recyclerview.widget.RecyclerView.ViewHolder holder, int state) {
                    super.onSelectedChanged(holder, state);
                    if (state == androidx.recyclerview.widget.ItemTouchHelper.ACTION_STATE_DRAG) {
                        mQueueDragging = true;
                        if (holder != null) holder.itemView.setBackgroundColor(0x26FFFFFF);
                    }
                }

                @Override
                public void clearView(@androidx.annotation.NonNull androidx.recyclerview.widget.RecyclerView list,
                                      @androidx.annotation.NonNull androidx.recyclerview.widget.RecyclerView.ViewHolder holder) {
                    super.clearView(list, holder);
                    holder.itemView.setBackground(rowBackground(holder.itemView.getContext()));
                    mQueueDragging = false;
                    if (mDragged >= 0) commitQueueOrder(mDragged);
                    mDragged = -1;
                }
            });

    private static android.graphics.drawable.Drawable rowBackground(Context context) {
        android.util.TypedValue value = new android.util.TypedValue();
        context.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, value, true);
        return androidx.core.content.ContextCompat.getDrawable(context, value.resourceId);
    }

    private final androidx.recyclerview.widget.RecyclerView.Adapter<androidx.recyclerview.widget.RecyclerView.ViewHolder> mQueue =
            new androidx.recyclerview.widget.RecyclerView.Adapter<androidx.recyclerview.widget.RecyclerView.ViewHolder>() {
                @Override
                public int getItemCount() {
                    return mQueueRows.size();
                }

                @Override
                public int getItemViewType(int position) {
                    int kind = mQueueRows.get(position).kind;
                    return kind == ROW_LABEL || kind == ROW_AUTOPLAY ? kind : ROW_NOW; // every song shares one row
                }

                @androidx.annotation.NonNull
                @Override
                public androidx.recyclerview.widget.RecyclerView.ViewHolder onCreateViewHolder(
                        @androidx.annotation.NonNull ViewGroup parent, int type) {
                    Context context = parent.getContext();
                    float density = context.getResources().getDisplayMetrics().density;
                    View view;
                    if (type == ROW_LABEL) {
                        TextView label = new TextView(context);
                        label.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 19);
                        label.setTextColor(0xB3FFFFFF);
                        label.setTypeface(com.newtube.mobile.ui.meetune.MeeTuneFonts.sansBold(context));
                        label.setPadding(Math.round(22 * density), Math.round(20 * density), Math.round(22 * density), Math.round(6 * density));
                        view = label;
                    } else if (type == ROW_AUTOPLAY) {
                        LinearLayout header = new LinearLayout(context);
                        header.setGravity(android.view.Gravity.CENTER_VERTICAL);
                        header.setPadding(Math.round(22 * density), Math.round(18 * density), Math.round(22 * density), Math.round(8 * density));
                        ImageView icon = new ImageView(context);
                        icon.setImageResource(R.drawable.ic_meetune_autoplay);
                        header.addView(icon, new LinearLayout.LayoutParams(Math.round(26 * density), Math.round(26 * density)));
                        LinearLayout names = new LinearLayout(context);
                        names.setOrientation(LinearLayout.VERTICAL);
                        names.setPaddingRelative(Math.round(14 * density), 0, 0, 0);
                        TextView title = new TextView(context);
                        title.setText(R.string.meetune_queue_autoplay);
                        title.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 18);
                        title.setTextColor(Color.WHITE);
                        title.setTypeface(com.newtube.mobile.ui.meetune.MeeTuneFonts.sansBold(context));
                        TextView summary = new TextView(context);
                        summary.setText(R.string.meetune_queue_autoplay_summary);
                        summary.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14);
                        summary.setTextColor(0xB3FFFFFF);
                        summary.setTypeface(com.newtube.mobile.ui.meetune.MeeTuneFonts.sansRegular(context));
                        names.addView(title);
                        names.addView(summary);
                        header.addView(names);
                        view = header;
                    } else {
                        view = LayoutInflater.from(context).inflate(R.layout.meetune_queue_row, parent, false);
                        com.newtube.mobile.ui.meetune.MeeTuneFonts.applyTree(view);
                    }
                    if (view.getLayoutParams() == null) {
                        view.setLayoutParams(new androidx.recyclerview.widget.RecyclerView.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                    }
                    androidx.recyclerview.widget.RecyclerView.ViewHolder holder =
                            new androidx.recyclerview.widget.RecyclerView.ViewHolder(view) { };
                    if (type == ROW_NOW) {
                        view.findViewById(R.id.meetune_queue_grip).setOnTouchListener((v, event) -> {
                            if (event.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) mQueueDrag.startDrag(holder);
                            return false;
                        });
                    }
                    return holder;
                }

                @Override
                public void onBindViewHolder(@androidx.annotation.NonNull androidx.recyclerview.widget.RecyclerView.ViewHolder holder,
                                             int position) {
                    QueueRow row = mQueueRows.get(position);
                    View view = holder.itemView;
                    if (row.kind == ROW_LABEL) {
                        ((TextView) view).setText(row.label);
                        return;
                    }
                    if (row.video == null) return; // AutoPlay's header: nothing of its own
                    boolean now = row.kind == ROW_NOW;
                    ((TextView) view.findViewById(R.id.meetune_queue_title)).setText(row.video.getTitle());
                    ((TextView) view.findViewById(R.id.meetune_queue_artist)).setText(row.video.getAuthor());
                    images().load(MeeTune.art(row.video)).into((ImageView) view.findViewById(R.id.meetune_queue_art));
                    view.findViewById(R.id.meetune_queue_grip).setVisibility(editable(row.kind) ? View.VISIBLE : now ? View.GONE : View.INVISIBLE);
                    view.findViewById(R.id.meetune_queue_remove).setVisibility(now || editable(row.kind) ? View.VISIBLE : View.GONE);
                    view.findViewById(R.id.meetune_queue_remove).setOnClickListener(v -> removeFromQueue(row));
                    EqBars bars = view.findViewById(R.id.meetune_queue_bars);
                    bars.setVisibility(now ? View.VISIBLE : View.GONE);
                    if (now) {
                        mQueueBars = bars;
                        bars.setColor(mAccent); // the cover's colour, as the pill's bars
                        bars.setPlaying(mControls.playing());
                    } else if (mQueueBars == bars) {
                        mQueueBars = null;
                    }
                    view.setOnClickListener(now ? null : v -> mControls.play(row.video));
                    view.setClickable(!now);
                }
            };

    private static void fade(View view, boolean in) {
        if (view == null) return;
        view.animate().cancel();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            view.setRenderEffect(null);
        }
        view.setScaleX(1f);
        view.setScaleY(1f);
        if (in) {
            if (view.getVisibility() == View.VISIBLE && view.getAlpha() >= 0.99f) return;
            view.setVisibility(View.VISIBLE);
            view.animate().alpha(1f).setDuration(260L)
                    .setInterpolator(SEGMENT_INTERP)
                    .start();
        } else {
            if (view.getVisibility() != View.VISIBLE) return;
            view.animate().alpha(0f).setDuration(260L)
                    .setInterpolator(SEGMENT_INTERP)
                    .withEndAction(() -> {
                        if (view.getAlpha() <= 0.01f) {
                            view.setVisibility(View.INVISIBLE);
                        }
                    }).start();
        }
    }

    private void share() {
        if (mVideoId == null) return;
        android.content.Intent send = new android.content.Intent(android.content.Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(android.content.Intent.EXTRA_TEXT, "https://music.youtube.com/watch?v=" + mVideoId);
        mRoot.getContext().startActivity(android.content.Intent.createChooser(send, null));
    }

    private static void staticTap(@Nullable View button, Runnable action) {
        if (button == null) return;
        button.setOnClickListener(v -> {
            Haptics.click(v);
            action.run();
        });
    }

    // ----------------------------------------------------------------------------- minimize

    private float mArtCorner;
    private float mRootCorner;

    /**
     * Static alpha-only minimize/expand transition: locks mRoot at translation=(0,0), scale=1,
     * cornerRadius=0 with zero downward drop or RenderEffect blur.
     */
    void follow(float f) {
        float clamped = Math.max(0f, Math.min(1f, f));
        if (clamped <= 0f) {
            land();
            return;
        }
        if (clamped > 0.15f) {
            setStatusBarVisible(true);
        }
        mMinimizing = true;
        syncAmbientMotion();
        MeeTune.flyToPill(clamped, mVideo, mControls.playing(), false);
        mRoot.setScaleX(1f);
        mRoot.setScaleY(1f);
        mRoot.setTranslationX(0f);
        mRoot.setTranslationY(0f);
        mRootCorner = 0f;
        mRoot.setClipToOutline(false);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            mRoot.setRenderEffect(null);
        }
        mRoot.setAlpha(1f - Math.min(1f, clamped));
    }

    /** Pure static alpha fade dismiss on Back (1f -> 0f over 140ms; zero scale, drop, or blur). */
    void animateStaticDismiss(long durationMs, Runnable onEnd) {
        mMinimizing = true;
        setStatusBarVisible(true);
        syncAmbientMotion();
        mRoot.animate().cancel();
        mRoot.setScaleX(1f);
        mRoot.setScaleY(1f);
        mRoot.setTranslationX(0f);
        mRoot.setTranslationY(0f);
        mRootCorner = 0f;
        mRoot.setClipToOutline(false);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            mRoot.setRenderEffect(null);
        }
        mRoot.animate()
                .alpha(0f)
                .setDuration(durationMs)
                .setInterpolator(com.newtube.mobile.ui.common.Motion.EMPHASIZED_DECELERATE)
                .withEndAction(() -> {
                    if (onEnd != null) onEnd.run();
                })
                .start();
    }

    /** Everything back where it rests. */
    private void land() {
        mMinimizing = false;
        MeeTune.flyToPill(0f, mVideo, mControls.playing(), false);
        mRoot.animate().cancel();
        mRoot.setScaleX(1f);
        mRoot.setScaleY(1f);
        mRoot.setTranslationX(0f);
        mRoot.setTranslationY(0f);
        mRoot.setAlpha(1f);
        mRootCorner = 0f;
        mRoot.setClipToOutline(false);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            mRoot.setRenderEffect(null);
        }
        if (mRoot.getBackground() != null) {
            mRoot.getBackground().mutate().setAlpha(255);
        }
        Object oldCardBlur = mBottomStack.getTag(R.id.meetune_player_bottom_stack);
        if (oldCardBlur instanceof android.animation.ValueAnimator) {
            ((android.animation.ValueAnimator) oldCardBlur).cancel();
        }
        mBottomStack.animate().cancel();
        mBottomStack.setAlpha(1f);
        mBottomStack.setScaleX(1f);
        mBottomStack.setScaleY(1f);
        mBottomStack.setTranslationY(0f);
        mControlsColumn.animate().cancel();
        mControlsColumn.setAlpha(1f);
        mControlsColumn.setScaleX(1f);
        mControlsColumn.setScaleY(1f);
        mControlsColumn.setTranslationY(0f);
        if (mSpotlightFrame != null) {
            mSpotlightFrame.reset();
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            mBottomStack.setRenderEffect(null);
            mControlsColumn.setRenderEffect(null);
            mArt.setRenderEffect(null);
            mPage.setRenderEffect(null);
        }
        View controlsInner = mRoot.findViewById(R.id.meetune_player_controls_inner);
        ViewGroup column = controlsInner instanceof ViewGroup ? (ViewGroup) controlsInner : (ViewGroup) mControlsColumn;
        for (int i = 0; i < column.getChildCount(); i++) {
            View child = column.getChildAt(i);
            child.setAlpha(1f);
            child.setTranslationY(0f);
        }
        for (int i = 0; i < ((ViewGroup) mTitleRow).getChildCount(); i++) {
            ((ViewGroup) mTitleRow).getChildAt(i).setAlpha(1f);
        }
        mArt.animate().cancel();
        mArt.setTranslationX(0f);
        mArt.setTranslationY(0f);
        mArt.setScaleX(1f);
        mArt.setScaleY(1f);
        mArtCorner = mBaseArtCorner;
        ((FadeImage) mArt).setFade(1f);
        int activeIdx = pageIndex(mMode);
        if (mStage != null) {
            mStage.animate().cancel();
            mStage.setVisibility(activeIdx == 0 ? View.VISIBLE : View.INVISIBLE);
            mStage.setAlpha(activeIdx == 0 ? 1f : 0f);
        }
        mArt.setVisibility(activeIdx == 0 ? View.VISIBLE : View.INVISIBLE);
        mArt.setAlpha(1f);
        if (mVideoGlow != null) {
            mVideoGlow.setVisibility(activeIdx == 0 && mVideoMode && mCanvasFirstFrame ? View.VISIBLE : View.GONE);
            mVideoGlow.setAlpha(activeIdx == 0 && mVideoMode && mCanvasFirstFrame ? 1f : 0f);
        }
        syncArtPlayScale(mControls.playing(), false);
        for (int i = 0; i < 3; i++) {
            View p = pageView(i);
            if (p != null) {
                p.animate().cancel();
                p.setLayerType(View.LAYER_TYPE_NONE, null);
                p.setTranslationX(0f);
                p.setAlpha(1f);
                p.setVisibility(i == activeIdx ? View.VISIBLE : View.GONE);
            }
        }
        if (mTopActionsPill != null) {
            mTopActionsPill.setVisibility(View.VISIBLE);
        }
        updateSegmentBar(false);
        setStatusBarVisible(false);
        View text = (View) mTitle.getParent();
        Object oldCaptionBlur = text.getTag(R.id.meetune_player_title_row);
        if (oldCaptionBlur instanceof ValueAnimator) {
            ((ValueAnimator) oldCaptionBlur).cancel();
        }
        text.animate().cancel();
        text.setAlpha(1f);
        text.setScaleX(1f);
        text.setScaleY(1f);
        text.setTranslationX(0f);
        text.setTranslationY(0f);
        text.setClipBounds(null);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            text.setRenderEffect(null);
        }
        mTitle.setScaleX(1f);
        mTitle.setScaleY(1f);
        mTitle.setTranslationY(0f);
        mTitle.setSingleLine(true);
        mTitle.setMaxLines(1);
        mTitle.setSelected(true);
        syncMiniCaption();
        fitArt();
        syncAmbientMotion();
    }

    /** Where a view rests on screen, whatever its own scale and translation are just now. */
    private static void screenRect(View view, android.graphics.Rect out) {
        int[] at = new int[2];
        ((View) view.getParent()).getLocationOnScreen(at);
        int x = at[0] + view.getLeft();
        int y = at[1] + view.getTop();
        out.set(x, y, x + view.getWidth(), y + view.getHeight());
    }

    boolean isShown() {
        return mRoot.getVisibility() == View.VISIBLE;
    }

    @Nullable
    View moreAnchor() {
        return mTopActionsPill != null && mTopActionsPill.getVisibility() == View.VISIBLE && mMore != null
                ? mMore
                : (View) mHeadMore.getParent();
    }

    /** The queue scrolled down: a swipe down scrolls it back, it doesn't minimize the player. */
    boolean holdsSwipeDown() {
        return mMode == QUEUE && mQueueList.canScrollVertically(-1);
    }

    void show() {
        land();
        setStatusBarVisible(false);
        updateTopChromeInsets();
        mRoot.post(this::fitArt);
        if (isShown()) {
            return;
        }
        mRoot.animate().cancel();
        mRoot.setTranslationX(0f);
        mRoot.setTranslationY(0f);
        mRoot.setAlpha(1f);
        if (android.os.Build.VERSION.SDK_INT >= 31) mRoot.setRenderEffect(null);
        mRoot.setVisibility(View.VISIBLE);
        mRoot.removeCallbacks(mTick);
        if (mCanvasClip != null) mCanvasClip = null;
        if (mVideoMode && mTrackOmvVideoId != null && !mTrackOmvVideoId.isEmpty()) {
            startVideoMode(mTrackOmvVideoId);
        }
        mRoot.post(mTick);
        syncAmbientMotion();
    }

    void hide() {
        mRoot.removeCallbacks(mTick);
        if (mPlayIconAnim != null) {
            mPlayIconAnim.cancel();
            mPlayIconAnim = null;
        }
        setStatusBarVisible(true);
        detachVideoAmbientGlow();
        if (mSpotlightFrame != null) {
            mSpotlightFrame.reset();
        }
        if (mCanvasPlayer != null) {
            stopCanvas();
        }
        mCanvasFirstFrame = false;
        mWasPlaying = null; // shown again: no title pop for the state it comes back in
        mRoot.setVisibility(View.GONE);
    }

    /** Back from the pill: the page that slid away comes back out of blur (any other resume: nothing). */
    void restore() {
        land();
        setStatusBarVisible(false);
        mRoot.post(this::fitArt);
        if (!isShown() || (mRoot.getTranslationY() == 0f && mRoot.getTranslationX() == 0f)) return;
        mRoot.animate().cancel();
        mRoot.setTranslationX(0f);
        mRoot.setTranslationY(0f);
        mRoot.setAlpha(1f);
        if (android.os.Build.VERSION.SDK_INT >= 31) mRoot.setRenderEffect(null);
    }

    /** The heart is YouTube Music's like (MeeTube's video like never takes for a song). */
    private void like() {
        if (mVideo != null && mRoot.getContext() instanceof android.app.Activity) {
            com.newtube.mobile.ui.meetune.MeeTune.toggleLike((android.app.Activity) mRoot.getContext(), mVideo.videoId, this::update);
        }
    }

    private boolean liked() {
        return mVideo != null && com.newtube.mobile.ui.meetune.MeeTune.liked(mVideo.videoId);
    }

    private void syncPlayButtonShape(boolean playing, boolean animate) {
        if (mPlayIconAnim != null) {
            mPlayIconAnim.cancel();
            mPlayIconAnim = null;
        }
        mPlay.setScaleX(1f);
        mPlay.setScaleY(1f);
        if (!animate || isReducedMotion(mRoot.getContext())) {
            mPlay.setImageAlpha(255);
            return;
        }
        ValueAnimator anim = ValueAnimator.ofInt(140, 255);
        mPlayIconAnim = anim;
        anim.setDuration(80L);
        anim.setInterpolator(SEGMENT_INTERP);
        anim.addUpdateListener(a -> mPlay.setImageAlpha((int) a.getAnimatedValue()));
        anim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                mPlay.setImageAlpha(255);
                if (mPlayIconAnim == anim) mPlayIconAnim = null;
            }
        });
        anim.start();
    }

    private void update() {
        long duration = mControls.duration();
        long position = mControls.position();
        boolean live = mControls.live();
        boolean playing = mControls.playing();
        boolean buffering = mControls.buffering();
        if (mSeekState != null && !mSeeking) {
            mSeekState.update(position, duration, playing, buffering, live);
        }
        if (live) { // its window grows 5 s at a time: a bar against it would keep jumping back
            if (mElapsed != null && mElapsed.getVisibility() == View.VISIBLE) {
                mElapsed.setText(R.string.mobile_player_live);
            }
            if (mRemaining != null) mRemaining.setText("");
        } else if (!mSeeking) {
            showTimes(position, duration);
        }
        mPlay.setImageResource(playing ? R.drawable.ic_player_pause : R.drawable.ic_player_play);
        mPlay.setColorFilter(0xFF0A0A0A);
        if (mWasPlaying != null && mWasPlaying != playing) {
            syncArtPlayScale(playing, false);
            syncPlayButtonShape(playing, true);
        } else if (mArtScalePlaying == null) {
            syncArtPlayScale(playing, false);
            syncPlayButtonShape(playing, false);
        }
        mWasPlaying = playing;
        if (mVideoMode && mCanvasPlayer != null) {
            if (mCanvasPlayer.getPlayWhenReady() != playing) {
                mCanvasPlayer.setPlayWhenReady(playing);
            }
            if (mCanvasFirstFrame && duration > 0 && Math.abs(mCanvasPlayer.getCurrentPosition() - position) > 550L) {
                mCanvasPlayer.seekTo(Math.max(0L, position));
            }
        }
        boolean isLiked = liked();
        int star = isLiked ? R.drawable.ic_meetune_heart_filled : R.drawable.ic_meetune_heart;
        if (mHeadLike != null) mHeadLike.setImageResource(star);
        if (mCardLike != null) {
            mCardLike.setImageResource(star);
            mCardLike.setColorFilter(isLiked ? 0xFFFF2D55 : Color.WHITE);
        }
        followLyrics(position);
        syncMiniCaption();
        syncMuteIcon();
        syncAmbientMotion();
        if (mMode == QUEUE) {
            if (!mQueueDragging) refreshQueue(); // the radio came in, a song moved on: the list follows
            if (mQueueBars != null) mQueueBars.setPlaying(playing);
        }
        if ((!mNextArtFetched || mNextCoverPair == null) && position > 1500) { // retry preload once radio/suggestions arrive
            mNextArtFetched = true;
            fetchNextArt();
        }
        if (position > 3000 && mControls.playing() && mVideo != null && mVideo.localUri == null) {
            androidx.media3.common.Format heard = mControls.audioFormat(); // Library's Cached songs lists it once whole
            com.newtube.mobile.ui.meetune.MeeTuneSongCache.remember(mRoot.getContext(), mVideoId, heard != null ? heard.id : null);
        }
        if (position > 8000 && mControls.playing()) { // the next song, whole, into the disk cache (once per song)
            com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers.SuggestionsController suggestions =
                    com.liskovsoft.smartyoutubetv2.common.app.presenters.PlaybackPresenter.instance(mRoot.getContext())
                            .getController(com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers.SuggestionsController.class);
            Video next = suggestions != null ? suggestions.getNext() : null;
            androidx.media3.common.Format format = mControls.audioFormat();
            if (next != null && next.videoId != null && !next.videoId.equals(mVideoId)) {
                com.newtube.mobile.ui.meetune.MeeTuneSongCache.fetch(mRoot.getContext(), next.videoId, format != null ? format.id : null);
            }
        }
    }

    private void invalidatePreloadTargets() {
        mNextArtGen++;
        com.bumptech.glide.RequestManager appImages = Glide.with(mRoot.getContext().getApplicationContext());
        if (mNextPreloadTarget != null) {
            appImages.clear(mNextPreloadTarget);
            mNextPreloadTarget = null;
        }
        if (mPrevPreloadTarget != null) {
            appImages.clear(mPrevPreloadTarget);
            mPrevPreloadTarget = null;
        }
    }

    @Nullable
    private Video resolveNextVideo() {
        android.content.Context context = mRoot.getContext().getApplicationContext();
        com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers.SuggestionsController suggestions =
                com.liskovsoft.smartyoutubetv2.common.app.presenters.PlaybackPresenter.instance(context).getController(
                        com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers.SuggestionsController.class);
        Video next = suggestions != null ? suggestions.getNext() : null;
        if (next == null && mVideo != null) {
            List<Video> up = MeeTune.upNext(mVideo);
            if (!up.isEmpty()) next = up.get(0);
        }
        return next;
    }

    @Nullable
    private Video resolvePrevVideo() {
        return com.liskovsoft.smartyoutubetv2.common.app.models.data.Playlist.instance().getPrevious();
    }

    @Nullable
    private String expectedNextVideoId() {
        Video next = resolveNextVideo();
        return next != null && next.videoId != null && !next.videoId.equals(mVideoId) ? next.videoId : null;
    }

    @Nullable
    private String expectedPrevVideoId() {
        Video prev = resolvePrevVideo();
        return prev != null && prev.videoId != null && !prev.videoId.equals(mVideoId) ? prev.videoId : null;
    }

    @Nullable
    private FadeImage.CoverPair validNextCoverPair() {
        String expected = expectedNextVideoId();
        FadeImage.CoverPair pair = mNextCoverPair;
        if (pair != null && expected != null && expected.equals(pair.videoId)
                && expected.equals(mNextCoverVideoId) && !pair.sharp.isRecycled()) {
            return pair;
        }
        if (pair != null && (expected == null || !expected.equals(pair.videoId) || pair.sharp.isRecycled())) {
            mNextCoverPair = null;
            mNextCoverVideoId = null;
        }
        return null;
    }

    @Nullable
    private FadeImage.CoverPair validPrevCoverPair() {
        String expected = expectedPrevVideoId();
        FadeImage.CoverPair pair = mPrevCoverPair;
        if (pair != null && expected != null && expected.equals(pair.videoId)
                && expected.equals(mPrevCoverVideoId) && !pair.sharp.isRecycled()) {
            return pair;
        }
        if (pair != null && (expected == null || !expected.equals(pair.videoId) || pair.sharp.isRecycled())) {
            mPrevCoverPair = null;
            mPrevCoverVideoId = null;
        }
        return null;
    }

    /** The next/prev songs' covers go to Glide's disk cache and off-thread owned Bitmap cache so swipes are instant. */
    private void fetchNextArt() {
        android.content.Context context = mRoot.getContext().getApplicationContext();
        int targetPx = coverTargetPx(context);
        Video next = resolveNextVideo();
        Video prev = resolvePrevVideo();
        String expectedNextId = next != null && next.videoId != null && !next.videoId.equals(mVideoId) ? next.videoId : null;
        String expectedPrevId = prev != null && prev.videoId != null && !prev.videoId.equals(mVideoId) ? prev.videoId : null;
        boolean needNext = expectedNextId != null && validNextCoverPair() == null;
        boolean needPrev = expectedPrevId != null && validPrevCoverPair() == null;
        if (!needNext && !needPrev) return;

        final int preloadGen = mNextArtGen;
        if (needNext) {
            String art = MeeTune.artHighRes(next);
            String id = expectedNextId;
            String sd = "https://i.ytimg.com/vi/" + id + "/sddefault.jpg";
            String hq = "https://i.ytimg.com/vi/" + id + "/hqdefault.jpg";
            Glide.with(context).downloadOnly().load(art).listener(new com.bumptech.glide.request.RequestListener<java.io.File>() {
                @Override
                public boolean onLoadFailed(@Nullable com.bumptech.glide.load.engine.GlideException e, Object model,
                                            @androidx.annotation.NonNull com.bumptech.glide.request.target.Target<java.io.File> target, boolean first) {
                    if (art.endsWith("/maxresdefault.jpg")) NO_MAXRES.add(id);
                    return false;
                }

                @Override
                public boolean onResourceReady(@androidx.annotation.NonNull java.io.File file, @androidx.annotation.NonNull Object model,
                                               com.bumptech.glide.request.target.Target<java.io.File> target,
                                               @androidx.annotation.NonNull com.bumptech.glide.load.DataSource source, boolean first) {
                    return false;
                }
            }).preload();
            if (art.startsWith("https://i.ytimg.com/")) {
                Glide.with(context).downloadOnly().load(sd).preload();
                Glide.with(context).downloadOnly().load(hq).preload();
            }
            if (mNextPreloadTarget != null) {
                Glide.with(context).clear(mNextPreloadTarget);
                mNextPreloadTarget = null;
            }
            mNextPreloadTarget = buildCoverRequest(Glide.with(context), context, id, next, art)
                    .into(new com.bumptech.glide.request.target.CustomTarget<Drawable>(targetPx, targetPx) {
                        @Override
                        public void onResourceReady(@androidx.annotation.NonNull Drawable resource,
                                                    @Nullable com.bumptech.glide.request.transition.Transition<? super Drawable> transition) {
                            if (preloadGen != mNextArtGen) return;
                            Lyrics.POOL.execute(() -> {
                                if (preloadGen != mNextArtGen) return;
                                Bitmap owned = FadeImage.toOwnedBitmap(resource);
                                if (owned == null) return;
                                FadeImage.CoverPair pair = FadeImage.buildCoverPair(id, owned);
                                mRoot.post(() -> {
                                    if (preloadGen != mNextArtGen || !id.equals(expectedNextVideoId())) return;
                                    mNextCoverVideoId = id;
                                    mNextCoverPair = pair;
                                    if (((FadeImage) mArt).isDraggingOrSettlingForDir(1f)) {
                                        ((FadeImage) mArt).updateSwipePreview(1f, pair);
                                        if (mSwitchedFromPreloadId == null && mControls != null) {
                                            mSwitchedFromPreloadId = id;
                                        }
                                    }
                                });
                            });
                        }

                        @Override
                        public void onLoadCleared(@Nullable Drawable placeholder) {
                        }
                    });
        }
        if (needPrev) {
            String prevId = expectedPrevId;
            String prevArt = MeeTune.artHighRes(prev);
            if (mPrevPreloadTarget != null) {
                Glide.with(context).clear(mPrevPreloadTarget);
                mPrevPreloadTarget = null;
            }
            mPrevPreloadTarget = buildCoverRequest(Glide.with(context), context, prevId, prev, prevArt)
                    .into(new com.bumptech.glide.request.target.CustomTarget<Drawable>(targetPx, targetPx) {
                        @Override
                        public void onResourceReady(@androidx.annotation.NonNull Drawable resource,
                                                    @Nullable com.bumptech.glide.request.transition.Transition<? super Drawable> transition) {
                            if (preloadGen != mNextArtGen) return;
                            Lyrics.POOL.execute(() -> {
                                if (preloadGen != mNextArtGen) return;
                                Bitmap owned = FadeImage.toOwnedBitmap(resource);
                                if (owned == null) return;
                                FadeImage.CoverPair pair = FadeImage.buildCoverPair(prevId, owned);
                                mRoot.post(() -> {
                                    if (preloadGen != mNextArtGen || !prevId.equals(expectedPrevVideoId())) return;
                                    mPrevCoverVideoId = prevId;
                                    mPrevCoverPair = pair;
                                    if (((FadeImage) mArt).isDraggingOrSettlingForDir(-1f)) {
                                        ((FadeImage) mArt).updateSwipePreview(-1f, pair);
                                    }
                                });
                            });
                        }

                        @Override
                        public void onLoadCleared(@Nullable Drawable placeholder) {
                        }
                    });
        }
    }

    private long mShowTotalUntil;
    private boolean mTotalShown;
    private boolean mTotalSwapping;

    private void showTimes(long position, long duration) {
        if (mElapsed != null && mElapsed.getVisibility() == View.VISIBLE) {
            mElapsed.setText(time(Math.max(0, position)));
        }
        if (mRemaining == null) return;
        boolean total = android.os.SystemClock.uptimeMillis() < mShowTotalUntil;
        String text = duration <= 0 ? "" : total ? time(duration) : "-" + time(Math.max(0, duration - position));
        if (total != mTotalShown) { // countdown <-> whole length: the old one rolls up and out, the new one in
            mTotalShown = total;
            mTotalSwapping = true;
            float rise = 8 * mRemaining.getResources().getDisplayMetrics().density;
            mRemaining.animate().cancel();
            mRemaining.animate().alpha(0f).translationY(-rise).setDuration(110)
                    .setInterpolator(new android.view.animation.AccelerateInterpolator())
                    .withEndAction(() -> {
                        mTotalSwapping = false;
                        showTimes(mControls.position(), mControls.duration());
                        mRemaining.setTranslationY(rise);
                        mRemaining.animate().alpha(1f).translationY(0f).setDuration(200)
                                .setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
                    }).start();
            return;
        }
        if (!mTotalSwapping) mRemaining.setText(text);
    }

    private static String time(long ms) {
        long seconds = ms / 1000;
        return seconds >= 3600
                ? String.format(Locale.US, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
                : String.format(Locale.US, "%d:%02d", seconds / 60, seconds % 60);
    }

    /** 16:9 Video card frame with subtle 16dp vertical top/bottom alpha edge feather over FadeImage. */
    public static final class FadeFrame extends android.widget.FrameLayout {
        private final Paint mMask = new Paint();
        private float mEdgeFeatherDp = 16f;

        public FadeFrame(Context context, AttributeSet attrs) {
            super(context, attrs);
            mMask.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
        }

        void setEdgeFeatherDp(float dp) {
            mEdgeFeatherDp = Math.max(0f, dp);
            rebuildShader(getHeight());
            invalidate();
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            rebuildShader(h);
        }

        private void rebuildShader(int h) {
            if (h <= 0 || mEdgeFeatherDp <= 0f) {
                mMask.setShader(null);
                return;
            }
            float edgePx = Math.min(h * 0.25f, mEdgeFeatherDp * getResources().getDisplayMetrics().density);
            float stop = Math.max(0.01f, edgePx / h);
            mMask.setShader(new LinearGradient(
                    0f, 0f, 0f, h,
                    new int[] {0x00000000, 0xFF000000, 0xFF000000, 0x00000000},
                    new float[] {0f, stop, 1f - stop, 1f},
                    Shader.TileMode.CLAMP));
        }

        @Override
        protected void dispatchDraw(android.graphics.Canvas canvas) {
            if (mMask.getShader() == null) {
                super.dispatchDraw(canvas);
                return;
            }
            int save = canvas.saveLayer(0, 0, getWidth(), getHeight(), null);
            super.dispatchDraw(canvas);
            canvas.drawRect(0, 0, getWidth(), getHeight(), mMask);
            canvas.restoreToCount(save);
        }
    }

    /**
     * The lyrics run on under the controls, faded out at their top edge ({@link #setFoot}), so as the
     * controls slide down the lines below are already there and come into view.
     */
    public static final class LyricsScroll extends ScrollView {
        private final Paint mMask = new Paint();
        private int mFoot = -1; // y in this view where the lines end; -1: the whole view

        public LyricsScroll(Context context, AttributeSet attrs) {
            super(context, attrs);
            mMask.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
        }

        void setFoot(int foot) {
            if (foot >= getHeight()) foot = -1;
            if (foot == mFoot) return;
            mFoot = foot;
            if (foot >= 0) {
                float fade = 64 * getResources().getDisplayMetrics().density;
                mMask.setShader(new LinearGradient(0, foot - fade, 0, foot, 0xFF000000, 0, Shader.TileMode.CLAMP));
            }
            invalidate();
        }

        /** The height the lines show in. */
        int room() {
            return mFoot >= 0 ? mFoot : getHeight();
        }

        @Override
        public void draw(Canvas canvas) {
            if (mFoot < 0) {
                super.draw(canvas);
                return;
            }
            int y = getScrollY();
            int layer = canvas.saveLayer(0, y, getWidth(), y + getHeight(), null);
            super.draw(canvas);
            canvas.translate(0, y);
            canvas.drawRect(0, 0, getWidth(), getHeight(), mMask);
            canvas.restoreToCount(layer);
        }
    }

    /** The queue's list, faded out at the controls' top as the lyrics are (LyricsScroll). */
    public static final class QueueList extends androidx.recyclerview.widget.RecyclerView {
        private final Paint mMask = new Paint();
        private int mFoot = -1;

        public QueueList(Context context, AttributeSet attrs) {
            super(context, attrs);
            mMask.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
        }

        void setFoot(int foot) {
            if (foot >= getHeight()) foot = -1;
            if (foot == mFoot) return;
            mFoot = foot;
            if (foot >= 0) {
                float fade = 64 * getResources().getDisplayMetrics().density;
                mMask.setShader(new LinearGradient(0, foot - fade, 0, foot, 0xFF000000, 0, Shader.TileMode.CLAMP));
            }
            invalidate();
        }

        @Override
        public void draw(Canvas canvas) {
            if (mFoot < 0) {
                super.draw(canvas);
                return;
            }
            int layer = canvas.saveLayer(0, 0, getWidth(), getHeight(), null);
            super.draw(canvas);
            canvas.drawRect(0, 0, getWidth(), getHeight(), mMask);
            canvas.restoreToCount(layer);
        }
    }

    /**
     * Full-bleed edge-to-edge cover stage running CLOUD_FADE_AGSL (API 33+) with off-thread 3-pass
     * separable blur and velocity-clamped glide / cloud-dissolve swipe physics.
     */
    public static final class FadeImage extends ImageView {
        static final class CoverPair {
            @Nullable final String videoId;
            final Bitmap sharp;
            final Bitmap blurred;

            CoverPair(@Nullable String videoId, Bitmap sharp, Bitmap blurred) {
                this.videoId = videoId;
                this.sharp = sharp;
                this.blurred = blurred;
            }
        }

        private static final int BLUR_SIZE_PX = 192;
        private static final int BLUR_RADIUS_PX = 13;
        private static final String CLOUD_FADE_AGSL =
                "uniform shader tCurrent;\n"
                + "uniform shader tCurrentBlur;\n"
                + "uniform shader tNext;\n"
                + "uniform shader tNextBlur;\n"
                + "uniform float2 uRes;\n"
                + "uniform float2 uCurSize;\n"
                + "uniform float2 uCurBlurSize;\n"
                + "uniform float2 uNextSize;\n"
                + "uniform float2 uNextBlurSize;\n"
                + "uniform float uProgress;\n"
                + "uniform float uDir;\n"
                + "\n"
                + "const float PI = 3.14159265359;\n"
                + "\n"
                + "float hash21(float2 p) {\n"
                + "  float3 p3 = fract(float3(p.xyx) * 0.1031);\n"
                + "  p3 += dot(p3, p3.yzx + 33.33);\n"
                + "  return fract((p3.x + p3.y) * p3.z);\n"
                + "}\n"
                + "\n"
                + "float2 coverUV(float2 uv, float2 res, float2 img) {\n"
                + "  float rA = res.x / max(res.y, 1.0);\n"
                + "  float iA = img.x / max(img.y, 1.0);\n"
                + "  float2 s = float2(1.0);\n"
                + "  float ratio = rA / max(iA, 0.0001);\n"
                + "  if (ratio > 1.0) {\n"
                + "    s.y = 1.0 / ratio;\n"
                + "  } else {\n"
                + "    s.x = ratio;\n"
                + "  }\n"
                + "  return (uv - float2(0.5, 0.45)) * s + float2(0.5, 0.45);\n"
                + "}\n"
                + "\n"
                + "float3 evalClamped(shader tex, float2 uv, float2 sz) {\n"
                + "  float2 px = clamp(uv, float2(0.002), float2(0.998)) * sz;\n"
                + "  return float3(tex.eval(px).rgb);\n"
                + "}\n"
                + "\n"
                + "float3 sampleMotionBlur(shader sharpTex, shader blurTex, float2 sharpSz, float2 blurSz,\n"
                + "                        float2 baseUv, float blurMix, float mbAmount, float dir) {\n"
                + "  if (mbAmount <= 0.0004) {\n"
                + "    float3 sCol = evalClamped(sharpTex, baseUv, sharpSz);\n"
                + "    if (blurMix <= 0.001) return sCol;\n"
                + "    float3 bCol = evalClamped(blurTex, baseUv, blurSz);\n"
                + "    return mix(sCol, bCol, blurMix);\n"
                + "  }\n"
                + "\n"
                + "  float2 stepUv = float2(dir * mbAmount, 0.0);\n"
                + "  float3 sSum =\n"
                + "      evalClamped(sharpTex, baseUv - stepUv,        sharpSz) * 0.12 +\n"
                + "      evalClamped(sharpTex, baseUv - stepUv * 0.5,  sharpSz) * 0.22 +\n"
                + "      evalClamped(sharpTex, baseUv,                 sharpSz) * 0.32 +\n"
                + "      evalClamped(sharpTex, baseUv + stepUv * 0.5,  sharpSz) * 0.22 +\n"
                + "      evalClamped(sharpTex, baseUv + stepUv,        sharpSz) * 0.12;\n"
                + "\n"
                + "  if (blurMix <= 0.001) return sSum;\n"
                + "\n"
                + "  float3 bSum =\n"
                + "      evalClamped(blurTex, baseUv - stepUv * 0.7, blurSz) * 0.25 +\n"
                + "      evalClamped(blurTex, baseUv,                blurSz) * 0.50 +\n"
                + "      evalClamped(blurTex, baseUv + stepUv * 0.7, blurSz) * 0.25;\n"
                + "\n"
                + "  return mix(sSum, bSum, blurMix);\n"
                + "}\n"
                + "\n"
                + "half4 main(float2 fragCoord) {\n"
                + "  float2 uv = fragCoord / max(uRes, float2(1.0));\n"
                + "  float p = clamp(uProgress, 0.0, 1.0);\n"
                + "  float env = sin(p * PI);\n"
                + "\n"
                + "  float topBlur = (1.0 - smoothstep(0.0, 0.14, uv.y)) * 0.28;\n"
                + "  float botBlur = smoothstep(0.50, 0.84, uv.y);\n"
                + "  float staticBlur = clamp(max(topBlur, botBlur), 0.0, 1.0);\n"
                + "\n"
                + "  float swipeCloudBlur = env * 0.40;\n"
                + "  float totalBlur = clamp(max(staticBlur, swipeCloudBlur), 0.0, 1.0);\n"
                + "  float mbAmount = env * 0.024;\n"
                + "\n"
                + "  float2 uvC = uv + float2(uDir * p * 0.055, 0.0);\n"
                + "  float2 sC = coverUV(uvC, uRes, uCurSize);\n"
                + "  float3 col = sampleMotionBlur(tCurrent, tCurrentBlur, uCurSize, uCurBlurSize,\n"
                + "                                sC, totalBlur, mbAmount, uDir);\n"
                + "\n"
                + "  if (p > 0.0005) {\n"
                + "    float2 uvN = uv - float2(uDir * (1.0 - p) * 0.055, 0.0);\n"
                + "    float2 sN = coverUV(uvN, uRes, uNextSize);\n"
                + "    float3 colN = sampleMotionBlur(tNext, tNextBlur, uNextSize, uNextBlurSize,\n"
                + "                                   sN, totalBlur, mbAmount, uDir);\n"
                + "\n"
                + "    float sweepCoord = (uDir > 0.0) ? (1.0 - uv.x) : uv.x;\n"
                + "    float cloudCurve = 0.12 * sin(uv.y * PI) - 0.06;\n"
                + "    float front = mix(-0.65, 1.65, p);\n"
                + "    float dirCloud = 1.0 - smoothstep(front - 0.55, front + 0.55, sweepCoord + cloudCurve);\n"
                + "\n"
                + "    float cloudMix = clamp(mix(p, dirCloud, 0.65), 0.0, 1.0);\n"
                + "    col = mix(col, colN, cloudMix);\n"
                + "  }\n"
                + "\n"
                + "  float blackT = smoothstep(0.58, 0.96, uv.y);\n"
                + "  float blackCurve = pow(blackT, 1.48);\n"
                + "  col = mix(col, float3(0.0), blackCurve);\n"
                + "\n"
                + "  if (blackT < 0.995) {\n"
                + "    float dither = (hash21(fragCoord) - 0.5) / 255.0;\n"
                + "    col = max(col + dither, float3(0.0));\n"
                + "  }\n"
                + "\n"
                + "  return half4(half3(col), 1.0);\n"
                + "}\n";

        private final Paint mShaderPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Paint mFallbackPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Paint mBlackFadePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Matrix mFallbackMatrix = new Matrix();
        private int mBlackFadeHeight = -1;
        @Nullable private Shader mBlackFadeShader;

        @Nullable private RuntimeShader mCloudShader;
        private boolean mShaderFailed;

        @Nullable private CoverPair mCurrentPair;
        @Nullable private CoverPair mNextPair;
        @Nullable private BitmapShader mCurrentShader;
        @Nullable private BitmapShader mCurrentBlurShader;
        @Nullable private BitmapShader mNextShader;
        @Nullable private BitmapShader mNextBlurShader;

        private float mProgress;
        private float mDir = 1f;
        @Nullable private CoverPair mDarkPlaceholderPair;
        @Nullable private BitmapShader mDarkPlaceholderShader;

        private boolean mDragging;
        private boolean mSettlingCommit;
        @Nullable private ValueAnimator mMorphAnim;

        public FadeImage(Context context, AttributeSet attrs) {
            super(context, attrs);
        }

        void setFade(float fade) {
        }

        void setFeather(boolean feather) {
        }

        /** Worker-thread only: builds 192x192 three-pass separable blur companion (radius=13px). */
        static CoverPair buildCoverPair(@Nullable String videoId, @androidx.annotation.NonNull Bitmap sharp) {
            Bitmap blurred = buildBlurredCompanion(sharp);
            return new CoverPair(videoId, sharp, blurred);
        }

        private static Bitmap buildBlurredCompanion(@androidx.annotation.NonNull Bitmap sharp) {
            Bitmap work = Bitmap.createBitmap(BLUR_SIZE_PX, BLUR_SIZE_PX, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(work);
            Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
            c.drawBitmap(sharp, null, new Rect(0, 0, BLUR_SIZE_PX, BLUR_SIZE_PX), p);
            int[] px = new int[BLUR_SIZE_PX * BLUR_SIZE_PX];
            int[] tmp = new int[BLUR_SIZE_PX * BLUR_SIZE_PX];
            work.getPixels(px, 0, BLUR_SIZE_PX, 0, 0, BLUR_SIZE_PX, BLUR_SIZE_PX);
            for (int pass = 0; pass < 3; pass++) {
                boxBlurFast(px, tmp, BLUR_SIZE_PX, BLUR_SIZE_PX, true, BLUR_RADIUS_PX);
                boxBlurFast(tmp, px, BLUR_SIZE_PX, BLUR_SIZE_PX, false, BLUR_RADIUS_PX);
            }
            for (int i = 0; i < px.length; i++) {
                int col = px[i];
                int hash = ((i * 73856093) ^ ((i / BLUR_SIZE_PX) * 19349663)) & 0xFF;
                int d = ((hash & 3) - 1);
                int rr = Math.max(0, Math.min(255, ((col >> 16) & 0xFF) + d));
                int gg = Math.max(0, Math.min(255, ((col >> 8) & 0xFF) + d));
                int bb = Math.max(0, Math.min(255, (col & 0xFF) + d));
                px[i] = 0xFF000000 | (rr << 16) | (gg << 8) | bb;
            }
            work.setPixels(px, 0, BLUR_SIZE_PX, 0, 0, BLUR_SIZE_PX, BLUR_SIZE_PX);
            return work;
        }

        /** Fresh distinct neutral dark pair for onLoadFailed (never copies prior track's drawable). */
        CoverPair createDistinctPlaceholderPair() {
            Bitmap b = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888);
            b.eraseColor(0xFF141418);
            return new CoverPair(null, b, b);
        }

        /** Background-safe bitmap conversion from an already-decoded Bitmap (max 1600px, trims 4:3 letterbox bars). */
        @Nullable
        static Bitmap toOwnedBitmapFromBitmap(@Nullable Bitmap src) {
            if (src == null || src.isRecycled()) return null;
            int w = src.getWidth();
            int h = src.getHeight();
            if (w <= 0 || h <= 0) return null;
            float s = Math.min(1f, 1600f / Math.max(w, h));
            int tw = Math.max(1, Math.round(w * s));
            int th = Math.max(1, Math.round(h * s));
            Bitmap copy = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(copy);
            Paint filterPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
            canvas.drawBitmap(src, null, new Rect(0, 0, tw, th), filterPaint);
            return trimLetterbox(copy);
        }

        /** Converts any incoming Drawable to an owned ARGB_8888 Bitmap (max 1600px, trimming 4:3 letterbox bars). */
        @Nullable
        static Bitmap toOwnedBitmap(@Nullable Drawable d) {
            if (d == null) return null;
            if (d instanceof BitmapDrawable && ((BitmapDrawable) d).getBitmap() != null) {
                return toOwnedBitmapFromBitmap(((BitmapDrawable) d).getBitmap());
            }
            int w = d.getIntrinsicWidth();
            int h = d.getIntrinsicHeight();
            if (w <= 0 || h <= 0) return null;
            float s = Math.min(1f, 1600f / Math.max(w, h));
            int tw = Math.max(1, Math.round(w * s));
            int th = Math.max(1, Math.round(h * s));
            Bitmap copy = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(copy);
            Rect bounds = d.copyBounds();
            d.setBounds(0, 0, tw, th);
            d.draw(canvas);
            d.setBounds(bounds);
            return trimLetterbox(copy);
        }

        /** Auto-crops symmetrical near-black top/bottom letterbox strips from ~4:3 YouTube thumbnails. */
        private static Bitmap trimLetterbox(Bitmap bmp) {
            int w = bmp.getWidth();
            int h = bmp.getHeight();
            if (w <= 0 || h <= 0) return bmp;
            float aspect = w / (float) h;
            if (aspect < 1.22f || aspect > 1.48f) return bmp;

            int stripMax = Math.round(h * 0.145f);
            int cols = 12;
            int[] xs = new int[cols];
            for (int c = 0; c < cols; c++) {
                xs[c] = Math.min(w - 1, Math.max(0, Math.round(w * (0.10f + 0.80f * c / (cols - 1f)))));
            }

            int topCut = 0;
            for (int y = 0; y < stripMax; y++) {
                if (isBlackRow(bmp, y, xs)) topCut = y + 1;
                else break;
            }
            int botCut = 0;
            for (int i = 0; i < stripMax; i++) {
                int y = h - 1 - i;
                if (isBlackRow(bmp, y, xs)) botCut = i + 1;
                else break;
            }

            int minBar = Math.round(h * 0.065f);
            int newH = h - topCut - botCut;
            if (topCut >= minBar && botCut >= minBar && newH > w * 0.45f) {
                Bitmap cropped = Bitmap.createBitmap(bmp, 0, topCut, w, newH);
                if (cropped != bmp) bmp.recycle();
                return cropped;
            }
            return bmp;
        }

        private static boolean isBlackRow(Bitmap bmp, int y, int[] xs) {
            int dark = 0;
            for (int x : xs) {
                int p = bmp.getPixel(x, y);
                int r = (p >> 16) & 0xFF;
                int g = (p >> 8) & 0xFF;
                int b = p & 0xFF;
                if (r < 16 && g < 16 && b < 16) dark++;
            }
            return dark >= xs.length - 1;
        }

        boolean hasCurrentBitmap() {
            return mCurrentPair != null;
        }

        @Nullable
        CoverPair getCurrentPair() {
            return mCurrentPair;
        }

        float getProgress() {
            return mProgress;
        }

        boolean isMorphingOrDragging() {
            return mDragging || mSettlingCommit || (mMorphAnim != null && mMorphAnim.isRunning());
        }

        boolean hasActiveSwipeOrMorph() {
            return mDragging || mSettlingCommit || (mMorphAnim != null && mMorphAnim.isRunning());
        }

        boolean isDraggingOrSettlingForDir(float dir) {
            return (mDragging || mSettlingCommit) && Math.signum(mDir) == Math.signum(dir);
        }

        private CoverPair getDarkPlaceholderPair() {
            if (mDarkPlaceholderPair == null
                    || mDarkPlaceholderPair.sharp.isRecycled()
                    || mDarkPlaceholderPair.blurred.isRecycled()) {
                Bitmap b = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888);
                b.eraseColor(0xFF141418);
                mDarkPlaceholderPair = new CoverPair(null, b, b);
                mDarkPlaceholderShader = createCoverShader(b);
            }
            return mDarkPlaceholderPair;
        }

        private BitmapShader getDarkPlaceholderShader() {
            getDarkPlaceholderPair();
            if (mDarkPlaceholderShader == null) {
                mDarkPlaceholderShader = createCoverShader(mDarkPlaceholderPair.sharp);
            }
            return mDarkPlaceholderShader;
        }

        private static BitmapShader createCoverShader(Bitmap bmp) {
            BitmapShader shader = new BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                shader.setFilterMode(BitmapShader.FILTER_MODE_LINEAR);
            }
            return shader;
        }

        private void pinStaticTransforms() {
            if (getTranslationX() != 0f) setTranslationX(0f);
            if (getTranslationY() != 0f) setTranslationY(0f);
            if (getScaleX() != 1f) setScaleX(1f);
            if (getScaleY() != 1f) setScaleY(1f);
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            pinStaticTransforms();
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            pinStaticTransforms();
        }

        void setImmediateCover(CoverPair pair) {
            cancelMorphAnim();
            mDragging = false;
            mSettlingCommit = false;
            mCurrentPair = pair;
            mCurrentShader = createCoverShader(pair.sharp);
            mCurrentBlurShader = pair.blurred == pair.sharp ? mCurrentShader : createCoverShader(pair.blurred);
            mNextPair = pair;
            mNextShader = mCurrentShader;
            mNextBlurShader = mCurrentBlurShader;
            mProgress = 0f;
            mDir = 1f;
            pinStaticTransforms();
            invalidate();
        }

        /**
         * Anti-breakage bind() handshake:
         * - If a swipe commit settle is already animating toward 1.0f, swap tNext in-place without
         *   resetting uProgress or cancelling mMorphAnim.
         * - If idle and animate == true, run the 580ms cloud fade from current -> incoming.
         */
        void setCoverPair(@Nullable CoverPair incoming, boolean animate, float dir) {
            if (incoming == null) return;
            if (!animate || mCurrentPair == null) {
                setImmediateCover(incoming);
                return;
            }
            if (mSettlingCommit && mMorphAnim != null && mMorphAnim.isRunning()) {
                mNextPair = incoming;
                mNextShader = createCoverShader(incoming.sharp);
                mNextBlurShader = incoming.blurred == incoming.sharp ? mNextShader : createCoverShader(incoming.blurred);
                invalidate();
                return;
            }
            if (mDragging) {
                mNextPair = incoming;
                mNextShader = createCoverShader(incoming.sharp);
                mNextBlurShader = incoming.blurred == incoming.sharp ? mNextShader : createCoverShader(incoming.blurred);
                invalidate();
                return;
            }
            if (mMorphAnim != null && mMorphAnim.isRunning()) {
                commitImmediate();
            }
            if (incoming == mCurrentPair) {
                return;
            }
            startAdvanceCloudFade(incoming, dir);
        }

        /** 580ms cloud fade for Next / Prev button taps and auto-advance. */
        void startAdvanceCloudFade(CoverPair incoming, float dir) {
            if (mCurrentPair == null) {
                setImmediateCover(incoming);
                return;
            }
            if (mMorphAnim != null && mMorphAnim.isRunning()) {
                commitImmediate();
            }
            cancelMorphAnim();
            mDragging = false;
            mSettlingCommit = true;
            mNextPair = incoming;
            mNextShader = createCoverShader(incoming.sharp);
            mNextBlurShader = incoming.blurred == incoming.sharp ? mNextShader : createCoverShader(incoming.blurred);
            mDir = dir >= 0f ? 1f : -1f;
            mProgress = 0f;

            long duration = isReducedMotion(getContext()) ? 240L : 580L;
            ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
            mMorphAnim = anim;
            anim.setDuration(duration);
            anim.setInterpolator(CLOUD_ADVANCE_INTERP);
            anim.addUpdateListener(a -> {
                mProgress = (float) a.getAnimatedValue();
                invalidate();
            });
            anim.addListener(new AnimatorListenerAdapter() {
                private boolean mCancelled;

                @Override
                public void onAnimationCancel(Animator animation) {
                    mCancelled = true;
                }

                @Override
                public void onAnimationEnd(Animator animation) {
                    if (mMorphAnim == anim) {
                        mMorphAnim = null;
                    }
                    if (!mCancelled) {
                        commitNext();
                    }
                    mSettlingCommit = false;
                }
            });
            anim.start();
            invalidate();
        }

        void beginSwipe() {
            if (mMorphAnim != null && mMorphAnim.isRunning()) {
                commitImmediate();
            }
            cancelMorphAnim();
            mDragging = true;
            mSettlingCommit = false;
            CoverPair placeholder = getDarkPlaceholderPair();
            mNextPair = placeholder;
            mNextShader = getDarkPlaceholderShader();
            mNextBlurShader = mNextShader;
            mProgress = 0f;
            pinStaticTransforms();
            invalidate();
        }

        void updateSwipePreview(float dir, @Nullable CoverPair previewPair) {
            if (previewPair == null) return;
            if ((mDragging || mSettlingCommit) && Math.signum(mDir) == Math.signum(dir) && previewPair != mNextPair) {
                mNextPair = previewPair;
                mNextShader = createCoverShader(previewPair.sharp);
                mNextBlurShader = previewPair.blurred == previewPair.sharp ? mNextShader : createCoverShader(previewPair.blurred);
                invalidate();
            }
        }

        void updateSwipe(float progress, float dir, @Nullable CoverPair previewPair) {
            mDir = dir;
            mProgress = Math.max(0f, Math.min(1f, progress));
            if (previewPair != null && previewPair != mNextPair) {
                mNextPair = previewPair;
                mNextShader = createCoverShader(previewPair.sharp);
                mNextBlurShader = previewPair.blurred == previewPair.sharp ? mNextShader : createCoverShader(previewPair.blurred);
            } else if (previewPair == null && (mNextPair == null || mNextPair == mCurrentPair)) {
                mNextPair = getDarkPlaceholderPair();
                mNextShader = getDarkPlaceholderShader();
                mNextBlurShader = mNextShader;
            }
            invalidate();
        }

        void settleSwipe(boolean commit, long durationMs) {
            cancelMorphAnim();
            mDragging = false;
            mSettlingCommit = commit;
            float target = commit ? 1f : 0f;
            ValueAnimator anim = ValueAnimator.ofFloat(mProgress, target);
            mMorphAnim = anim;
            anim.setDuration(Math.max(160L, durationMs));
            anim.setInterpolator(CLOUD_SWIPE_INTERP);
            anim.addUpdateListener(a -> {
                mProgress = (float) a.getAnimatedValue();
                invalidate();
            });
            anim.addListener(new AnimatorListenerAdapter() {
                private boolean mCancelled;

                @Override
                public void onAnimationCancel(Animator animation) {
                    mCancelled = true;
                }

                @Override
                public void onAnimationEnd(Animator animation) {
                    if (mMorphAnim == anim) {
                        mMorphAnim = null;
                    }
                    if (!mCancelled) {
                        if (commit) {
                            commitNext();
                        } else {
                            mProgress = 0f;
                            if (mCurrentPair != null) {
                                mNextPair = mCurrentPair;
                                mNextShader = mCurrentShader;
                                mNextBlurShader = mCurrentBlurShader;
                            }
                            invalidate();
                        }
                    }
                    mSettlingCommit = false;
                }
            });
            anim.start();
            invalidate();
        }

        private void commitImmediate() {
            boolean wasCommit = mSettlingCommit || mProgress >= 0.5f;
            cancelMorphAnim();
            mSettlingCommit = false;
            if (wasCommit && mNextPair != null && mNextPair != mDarkPlaceholderPair) {
                commitNext();
            } else {
                mProgress = 0f;
                if (mCurrentPair != null) {
                    mNextPair = mCurrentPair;
                    mNextShader = mCurrentShader;
                    mNextBlurShader = mCurrentBlurShader;
                }
                invalidate();
            }
        }

        private void commitNext() {
            if (mNextPair != null) {
                mCurrentPair = mNextPair;
                mCurrentShader = mNextShader != null ? mNextShader : createCoverShader(mNextPair.sharp);
                mCurrentBlurShader = mNextBlurShader != null
                        ? mNextBlurShader
                        : (mNextPair.blurred == mNextPair.sharp ? mCurrentShader : createCoverShader(mNextPair.blurred));
                mNextShader = mCurrentShader;
                mNextBlurShader = mCurrentBlurShader;
            }
            mProgress = 0f;
            mSettlingCommit = false;
            invalidate();
        }

        private void cancelMorphAnim() {
            if (mMorphAnim != null) {
                mMorphAnim.cancel();
                mMorphAnim = null;
            }
        }

        @Override
        protected void onDetachedFromWindow() {
            cancelMorphAnim();
            mDragging = false;
            mSettlingCommit = false;
            super.onDetachedFromWindow();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !mShaderFailed && mCurrentPair != null) {
                if (drawAgsl(canvas, w, h)) {
                    return;
                }
            }

            if (mCurrentPair != null) {
                drawFallbackCover(canvas, w, h);
            } else {
                super.onDraw(canvas);
            }
        }

        private boolean drawAgsl(Canvas canvas, int w, int h) {
            try {
                if (mCloudShader == null) {
                    mCloudShader = new RuntimeShader(CLOUD_FADE_AGSL);
                }
                CoverPair cur = mCurrentPair;
                CoverPair next = mNextPair != null ? mNextPair : cur;
                BitmapShader curShader = mCurrentShader;
                BitmapShader curBlurShader = mCurrentBlurShader != null ? mCurrentBlurShader : curShader;
                BitmapShader nextShader = mNextShader != null ? mNextShader : curShader;
                BitmapShader nextBlurShader = mNextBlurShader != null ? mNextBlurShader : nextShader;
                if (cur == null || next == null || curShader == null || curBlurShader == null
                        || nextShader == null || nextBlurShader == null) {
                    return false;
                }
                mCloudShader.setInputShader("tCurrent", curShader);
                mCloudShader.setInputShader("tCurrentBlur", curBlurShader);
                mCloudShader.setInputShader("tNext", nextShader);
                mCloudShader.setInputShader("tNextBlur", nextBlurShader);
                mCloudShader.setFloatUniform("uRes", (float) w, (float) h);
                mCloudShader.setFloatUniform("uCurSize", (float) cur.sharp.getWidth(), (float) cur.sharp.getHeight());
                mCloudShader.setFloatUniform("uCurBlurSize", (float) cur.blurred.getWidth(), (float) cur.blurred.getHeight());
                mCloudShader.setFloatUniform("uNextSize", (float) next.sharp.getWidth(), (float) next.sharp.getHeight());
                mCloudShader.setFloatUniform("uNextBlurSize", (float) next.blurred.getWidth(), (float) next.blurred.getHeight());
                mCloudShader.setFloatUniform("uProgress", Math.max(0f, Math.min(1f, mProgress)));
                mCloudShader.setFloatUniform("uDir", mDir >= 0f ? 1f : -1f);
                mShaderPaint.setShader(mCloudShader);
                canvas.drawRect(0f, 0f, (float) w, (float) h, mShaderPaint);
                return true;
            } catch (RuntimeException e) {
                android.util.Log.e(TAG, "CloudFade RuntimeShader failed; falling back to Canvas crossfade", e);
                mShaderFailed = true;
                mCloudShader = null;
                return false;
            }
        }

        private void drawFallbackCover(Canvas canvas, int w, int h) {
            canvas.drawColor(Color.BLACK);
            float p = Math.max(0f, Math.min(1f, mProgress));
            float dir = mDir >= 0f ? 1f : -1f;
            float parallaxCur = dir * p * 0.055f * w;
            float parallaxNext = -dir * (1f - p) * 0.055f * w;

            boolean transitioning = mNextPair != null && mNextPair != mCurrentPair && p > 0.0005f;
            if (mCurrentPair != null) {
                int alpha = transitioning ? Math.round(255f * (1f - p)) : 255;
                drawStageCoverPair(canvas, mCurrentPair, w, h, parallaxCur, alpha);
            }
            if (transitioning) {
                int alpha = Math.round(255f * p);
                drawStageCoverPair(canvas, mNextPair, w, h, parallaxNext, alpha);
            }
            applyBlackBottomFade(canvas, w, h);
        }

        private void drawStageCoverPair(Canvas canvas, CoverPair pair, int w, int h,
                                        float offsetX, int alpha) {
            if (alpha <= 0) return;
            mFallbackPaint.setAlpha(alpha);
            mFallbackPaint.setShader(null);
            drawCenterCropRect(canvas, pair.blurred, offsetX, 0f, (float) w, (float) h);
            drawCenterCropRect(canvas, pair.sharp, offsetX, 0f, (float) w, (float) h);
        }

        private void applyBlackBottomFade(Canvas canvas, int w, int h) {
            if (h <= 0) return;
            if (mBlackFadeHeight != h || mBlackFadeShader == null) {
                mBlackFadeHeight = h;
                mBlackFadeShader = new LinearGradient(
                        0f, 0f, 0f, (float) h,
                        new int[] {0x00000000, 0x00000000, 0xFF000000, 0xFF000000},
                        new float[] {0f, 0.58f, 0.96f, 1f},
                        Shader.TileMode.CLAMP);
                mBlackFadePaint.setShader(mBlackFadeShader);
            }
            canvas.drawRect(0f, 0f, (float) w, (float) h, mBlackFadePaint);
        }

        private void drawCenterCropRect(Canvas canvas, Bitmap bmp, float offsetX, float offsetY, float rw, float rh) {
            int bw = bmp.getWidth();
            int bh = bmp.getHeight();
            if (bw <= 0 || bh <= 0 || rw <= 0f || rh <= 0f) return;
            float scale = Math.max(rw / bw, rh / bh);
            float dx = offsetX + (rw - bw * scale) * 0.5f;
            float dy = offsetY + (rh - bh * scale) * 0.45f;
            mFallbackMatrix.reset();
            mFallbackMatrix.setScale(scale, scale);
            mFallbackMatrix.postTranslate(dx, dy);
            canvas.drawBitmap(bmp, mFallbackMatrix, mFallbackPaint);
        }
    }

    /** Back, play and next: a bare icon with the bar's head glow behind it, soft white (off with the bar's glow). */
    public static final class GlowIcon extends ImageView {
        private final GlowProgressBar.Head mHead = new GlowProgressBar.Head();

        public GlowIcon(Context context, AttributeSet attrs) {
            super(context, attrs);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float cx = getWidth() / 2f;
            float cy = getHeight() / 2f;
            int save = canvas.save();
            canvas.scale(1f, 1f / 0.6f, cx, cy); // the head's glow is flattened for a line: round again
            mHead.draw(getContext(), canvas, cx, cy, Math.min(cx, cy), 0x66FFFFFF);
            canvas.restoreToCount(save);
            super.onDraw(canvas);
        }
    }
}
