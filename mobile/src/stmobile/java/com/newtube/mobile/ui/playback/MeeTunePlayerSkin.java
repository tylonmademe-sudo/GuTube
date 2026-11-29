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
    }

    private static final long TICK_MS = 250; // the sung line keeps up

    private final View mRoot;
    private final Controls mControls;
    private final ImageView mBg;
    private final ImageView mArt;
    private final TextView mTitle;
    private final TextView mArtist;
    private final SeekBar mSeek;
    private final TextView mElapsed;
    private final TextView mRemaining;
    private final ImageView mPlay;
    private final ImageView mMute;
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
    private final View mControlsColumn;
    @Nullable private final PlayerSpotlightFrame mSpotlightFrame;
    private final View mTitleRow;
    private final ScrollView mLyricsScroll;
    private final LinearLayout mLyricLines;
    private static final Interpolator POWER2_IN_OUT = t ->
            t < 0.5f ? 2f * t * t : 1f - 2f * (1f - t) * (1f - t);
    private static final Interpolator POWER2_OUT = t -> 1f - (1f - t) * (1f - t);
    private static final Interpolator CAPTION_INTERP = new PathInterpolator(0.16f, 1f, 0.3f, 1f);

    private final ImageView mHeadLike;
    private final ImageView mHeadMore;
    private final View mMoreGlass;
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
    @Nullable
    private Bitmap mPrevCoverBitmap;
    @Nullable
    private String mPrevCoverVideoId;
    @Nullable
    private Bitmap mNextCoverBitmap;
    @Nullable
    private String mNextCoverVideoId;
    /** The play state the last update saw (null before the first): a change pops the title. */
    @Nullable private Boolean mWasPlaying;

    /**
     * Play: the title swells a little and springs back with a soft bounce. Pause: it dips a little and
     * settles the same way. Scaled from its left edge, where the text starts, so it never shifts.
     */
    private void popTitle(boolean playing) {
        mTitle.setPivotX(mTitle.getWidth() / 2f);
        mTitle.setPivotY(mTitle.getHeight() / 2f);
        float to = playing ? 1.08f : 0.94f;
        mTitle.animate().cancel();
        mTitle.animate().scaleX(to).scaleY(to).setDuration(140)
                .setInterpolator(new android.view.animation.DecelerateInterpolator())
                .withEndAction(() -> mTitle.animate().scaleX(1f).scaleY(1f).setDuration(420)
                        .setInterpolator(new android.view.animation.OvershootInterpolator(2.6f)).start())
                .start();
    }
    /** Songs whose maxresdefault the next-song fetch found missing (a failed load isn't cached). */
    private static final java.util.Set<String> NO_MAXRES = java.util.Collections.synchronizedSet(new java.util.HashSet<>());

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
        mBg = mRoot.findViewById(R.id.meetune_player_bg);
        mArt = mRoot.findViewById(R.id.meetune_player_art);
        mTitle = mRoot.findViewById(R.id.meetune_player_title);
        mArtist = mRoot.findViewById(R.id.meetune_player_artist);
        mSeek = mRoot.findViewById(R.id.meetune_player_seek);
        mElapsed = mRoot.findViewById(R.id.meetune_player_elapsed);
        mRemaining = mRoot.findViewById(R.id.meetune_player_remaining);
        mPlay = mRoot.findViewById(R.id.meetune_player_play);
        mMute = mRoot.findViewById(R.id.meetune_player_mute);
        mAudio = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        mPage = mRoot.findViewById(R.id.meetune_player_lyrics_page);
        mControlsColumn = mRoot.findViewById(R.id.meetune_player_controls);
        mSpotlightFrame = mRoot.findViewById(R.id.meetune_player_spotlight);
        mTitleRow = mRoot.findViewById(R.id.meetune_player_title_row);
        mLyricsScroll = mRoot.findViewById(R.id.meetune_player_lyrics_scroll);
        mLyricLines = mRoot.findViewById(R.id.meetune_player_lyrics_lines);
        mHeadLike = mRoot.findViewById(R.id.meetune_player_head_like);
        mHeadMore = mRoot.findViewById(R.id.meetune_player_head_more);
        mMoreGlass = mRoot.findViewById(R.id.meetune_player_more_glass);
        mQueuePage = mRoot.findViewById(R.id.meetune_player_queue_page);
        mQueueClose = mRoot.findViewById(R.id.meetune_player_queue_close);
        mQueueSearch = mRoot.findViewById(R.id.meetune_player_queue_search);
        mQueueList = mRoot.findViewById(R.id.meetune_player_queue_list);
        mQueueList.setLayoutManager(new androidx.recyclerview.widget.LinearLayoutManager(context));
        mQueueList.setAdapter(mQueue);
        mQueueList.setItemAnimator(null); // the dragged row moves by itself; a refresh never cross-fades
        mQueueDrag.attachToRecyclerView(mQueueList);
        mQueueClose.setOnClickListener(v -> {
            Haptics.click(v);
            com.newtube.mobile.ui.common.Motion.pop(v);
            setMode(NORMAL);
        });
        mQueueSearch.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }

            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }

            @Override public void afterTextChanged(android.text.Editable s) {
                refreshQueue();
            }
        });

        android.graphics.ColorMatrix sat = new android.graphics.ColorMatrix();
        sat.setSaturation(1.18f);
        android.graphics.ColorMatrix dim = new android.graphics.ColorMatrix();
        dim.setScale(0.72f, 0.72f, 0.72f, 1f);
        sat.postConcat(dim);
        android.graphics.ColorMatrixColorFilter depthFilter = new android.graphics.ColorMatrixColorFilter(sat);
        if (Build.VERSION.SDK_INT >= 31) {
            mBg.setRenderEffect(RenderEffect.createChainEffect(
                    RenderEffect.createBlurEffect(40f, 40f, Shader.TileMode.CLAMP),
                    RenderEffect.createColorFilterEffect(depthFilter)));
            mBg.setScaleX(1.12f);
            mBg.setScaleY(1.12f);
        } else {
            mBg.setColorFilter(depthFilter);
            mBg.setAlpha(0.45f);
        }
        mRoot.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override
            public void getOutline(View view, android.graphics.Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), mRootCorner);
            }
        });
        float dp = context.getResources().getDisplayMetrics().density;
        View source = mRoot.findViewById(R.id.meetune_player_source);
        com.newtube.mobile.ui.common.Glass.blur(mControlsColumn, source);
        android.graphics.drawable.GradientDrawable playBg = new android.graphics.drawable.GradientDrawable();
        playBg.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        playBg.setColor(0x29FFFFFF);
        mPlay.setBackground(playBg);
        mArt.setOutlineProvider(new android.view.ViewOutlineProvider() { // round as it lands on the pill
            @Override
            public void getOutline(View view, android.graphics.Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), mArtCorner);
            }
        });
        mArt.setClipToOutline(true);
        ((FadeImage) mArt).setFeather(true);
        // The art at the top, full width, as tall as its own shape: a square cover square, a wide
        // video still whole (never cropped to its middle).
        mArt.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> fitArt());
        mRoot.findViewById(R.id.meetune_player_controls).addOnLayoutChangeListener(
                (v, l, t, r, b, ol, ot, or, ob) -> { if (t != ot) mArt.post(this::fitArt); }); // a wide cover's middle
        frostButtons(mRoot.findViewById(R.id.meetune_player_controls_inner), source);
        com.newtube.mobile.ui.common.Glass.blur(mMoreGlass, source);
        com.newtube.mobile.ui.common.Glass.blur((View) mHeadLike.getParent(), source);
        com.newtube.mobile.ui.common.Glass.blur((View) mHeadMore.getParent(), source);
        com.newtube.mobile.ui.common.Glass.blur(mRoot.findViewById(R.id.meetune_player_queue_search_glass), source);
        // The name's box clips again: unclipped, the scrolling title ran out past its left edge.
        ((ViewGroup) mTitle.getParent()).setClipChildren(true);
        View controlsColumn = mRoot.findViewById(R.id.meetune_player_controls);
        int baseBottomMargin = ((ViewGroup.MarginLayoutParams) controlsColumn.getLayoutParams()).bottomMargin;
        ViewCompat.setOnApplyWindowInsetsListener(mRoot, (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) controlsColumn.getLayoutParams();
            int target = baseBottomMargin + bars.bottom;
            if (lp.bottomMargin != target) {
                lp.bottomMargin = target;
                controlsColumn.setLayoutParams(lp);
            }
            return insets;
        });
        // Top floating button and queue chevron sit cleanly below any camera cutout or visible status bar.
        mRoot.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            android.view.WindowInsets window = mRoot.getRootWindowInsets();
            WindowInsetsCompat compat = window == null ? null : WindowInsetsCompat.toWindowInsetsCompat(window);
            int cutoutTop = compat == null ? 0 : compat.getInsets(WindowInsetsCompat.Type.displayCutout()).top;
            int statusTop = compat == null ? 0 : compat.getInsets(WindowInsetsCompat.Type.statusBars()).top;
            int topSafe = Math.max(cutoutTop, statusTop);
            int[] at = new int[2];
            mRoot.getLocationOnScreen(at);
            int below = Math.max(0, topSafe - (at[1] - Math.round(mRoot.getTranslationY())));
            mMoreGlass.setTranslationY(below);
            mQueueClose.setTranslationY(below);
            int pageTop = below + Math.round(66 * context.getResources().getDisplayMetrics().density);
            if (mPage.getPaddingTop() != pageTop) {
                mPage.setPadding(0, pageTop, 0, mPage.getPaddingBottom());
            }
            mArt.post(this::fitArt);
        });
        mControlsColumn.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> padPage());
        mRoot.getViewTreeObserver().addOnPreDrawListener(() -> {
            footLyrics();
            return true;
        });

        mRoot.setOnTouchListener((v, event) -> {
            if (mSpotlightFrame != null && mMode != FULL) {
                mSpotlightFrame.onScreenPointer(event.getRawX(), event.getRawY(), event.getActionMasked(), false);
            }
            return false;
        });
        setupArtSwipe();
        bounce(mPlay, () -> {
            mControls.playPause();
            mPlay.postDelayed(() -> {
                update();
                syncArtDrift();
            }, 100);
        });
        bounce(mRoot.findViewById(R.id.meetune_player_previous), () -> {
            mDir = -1; // the songs move back (Previous only restarting the song: forward again soon)
            mRoot.postDelayed(() -> mDir = 1, 3000);
            mControls.previous();
        });
        bounce(mRoot.findViewById(R.id.meetune_player_next), () -> {
            mDir = 1;
            mControls.next();
        });
        bounce(mRoot.findViewById(R.id.meetune_player_more), mControls::more);
        View head = mRoot.findViewById(R.id.meetune_player_head);
        if (head != null) {
            head.setOnClickListener(v -> {
                if (mMode == LYRICS || mMode == FULL) {
                    Haptics.click(v);
                    setMode(NORMAL);
                }
            });
        }
        bounce(mHeadLike, this::like);
        bounce(mHeadMore, () -> {
            if (mMode == FULL) {
                share();
            } else {
                mControls.more();
            }
        });
        mLyricLines.setOnClickListener(v -> {
            Haptics.click(v);
            setMode(mMode == FULL ? LYRICS : FULL);
        }); // a tap: the whole page, and back
        mLyricsScroll.setOnTouchListener((v, event) -> {
            mTouchedAt = android.os.SystemClock.uptimeMillis(); // reading ahead: the sung line waits
            if (mSpotlightFrame != null && mMode == LYRICS) {
                mSpotlightFrame.onScreenPointer(event.getRawX(), event.getRawY(), event.getActionMasked(), false);
            }
            return false;
        });
        bounce(mMute, this::toggleMute);
        syncMuteIcon();
        android.widget.ImageView mode = mRoot.findViewById(R.id.meetune_player_mode);
        showPlayMode(mode, com.newtube.mobile.ui.meetune.MeeTune.playMode(mRoot.getContext()));
        bounce(mode, () -> {
            int next = com.newtube.mobile.ui.meetune.MeeTune.nextPlayMode(mode.getContext());
            // No message: the old icon spins away and the new one springs in, turning on the way.
            mode.animate().cancel();
            mode.animate().scaleX(0f).scaleY(0f).rotation(-120f).setDuration(140)
                    .setInterpolator(new android.view.animation.AccelerateInterpolator())
                    .withEndAction(() -> {
                        showPlayMode(mode, next);
                        mode.announceForAccessibility(mode.getContentDescription());
                        mode.setRotation(120f);
                        mode.animate().scaleX(1f).scaleY(1f).rotation(0f).setDuration(420)
                                .setInterpolator(new android.view.animation.OvershootInterpolator(2.5f))
                                .withEndAction(null).start();
                    }).start();
        });

        mRemaining.setOnClickListener(v -> { // the song's whole length for 10 s; a tap while it shows: the countdown
            Haptics.click(v);
            long now = android.os.SystemClock.uptimeMillis();
            mShowTotalUntil = now < mShowTotalUntil ? 0 : now + 10_000;
            showTimes(mControls.position(), mControls.duration());
        });
        mSeek.setMax(1000);
        mSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (fromUser) showTimes(progress * mControls.duration() / 1000, mControls.duration());
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {
                mSeeking = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
                mSeeking = false;
                long duration = mControls.duration();
                if (duration > 0) mControls.seek(bar.getProgress() * duration / 1000);
            }
        });
        initCanvas();
    }

    // ----------------------------------------------------------------------------- moving cover

    private View mCanvas;
    private androidx.media3.ui.PlayerView mCanvasVideo;
    @Nullable private androidx.media3.exoplayer.ExoPlayer mCanvasPlayer;
    /** The song's clip, kept while the player is hidden so it plays again when shown. */
    @Nullable private com.newtube.mobile.ui.meetune.MeeTuneCanvas.Clip mCanvasClip;
    /** 0: hidden, 1: shown (times the still cover's own alpha, which it follows). */
    private float mCanvasLevel;

    private void initCanvas() {
        mCanvas = mRoot.findViewById(R.id.meetune_player_canvas);
        mCanvasVideo = mRoot.findViewById(R.id.meetune_player_canvas_video);
        mCanvas.setOutlineProvider(mArt.getOutlineProvider());
        mCanvas.setClipToOutline(true);
        // The clip rides on the still cover: its place, size, swing and fade, every frame.
        mArt.getViewTreeObserver().addOnPreDrawListener(() -> {
            followArt();
            return true;
        });
        mCanvas.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                if (mCanvasPlayer != null) {
                    mCanvasVideo.setPlayer(null);
                    mCanvasPlayer.release();
                    mCanvasPlayer = null;
                }
            }
        });
    }

    private void followArt() {
        if (mCanvas.getVisibility() != View.VISIBLE) return;
        View source = (View) mArt.getParent();
        ViewGroup.LayoutParams params = mCanvas.getLayoutParams();
        if (params.width != mArt.getWidth() || params.height != mArt.getHeight()) {
            params.width = mArt.getWidth();
            params.height = mArt.getHeight();
            mCanvas.setLayoutParams(params);
        }
        mCanvas.setTranslationX(source.getLeft() + source.getTranslationX() + mArt.getLeft() + mArt.getTranslationX());
        mCanvas.setTranslationY(source.getTop() + source.getTranslationY() + mArt.getTop() + mArt.getTranslationY());
        mCanvas.setPivotX(mArt.getPivotX());
        mCanvas.setPivotY(mArt.getPivotY());
        mCanvas.setScaleX(mArt.getScaleX());
        mCanvas.setScaleY(mArt.getScaleY());
        mCanvas.setRotation(mArt.getRotation());
        mCanvas.setRotationY(mArt.getRotationY());
        mCanvas.setCameraDistance(mArt.getCameraDistance());
        // Landing on the pill (its corners rounding) or during a cover morph/swipe, the still cover goes alone.
        boolean resting = mArtCorner == 0f && mArt.getVisibility() == View.VISIBLE
                && !((FadeImage) mArt).isMorphingOrDragging();
        mCanvas.setAlpha(resting ? mArt.getAlpha() * mCanvasLevel : 0f);
    }

    /** Play {@code clip} muted and looping over the cover; it fades in with its first frame. */
    private void startCanvas(com.newtube.mobile.ui.meetune.MeeTuneCanvas.Clip clip) {
        mCanvasClip = clip;
        // Battery saver, a hot phone or Reduce motion: the still cover (asked again with the next song or show).
        if (!com.newtube.mobile.ui.meetune.MeeTuneCanvas.mayMove(mRoot.getContext())) return;
        if (mCanvasPlayer == null) {
            Context context = mRoot.getContext().getApplicationContext();
            // A plain HTTP stack (not the InnerTube client), the clip kept in the media cache so a loop or replay is free;
            // a music-video loop is a file already on the phone.
            androidx.media3.datasource.DataSource.Factory http = new androidx.media3.datasource.DefaultHttpDataSource.Factory();
            androidx.media3.datasource.cache.Cache cache = com.newtube.mobile.player.Media3PlayerCache.get(context);
            androidx.media3.datasource.DataSource.Factory data = new androidx.media3.datasource.DefaultDataSource.Factory(context,
                    cache == null ? http : new androidx.media3.datasource.cache.CacheDataSource.Factory().setCache(cache)
                    .setUpstreamDataSourceFactory(http)
                    .setFlags(androidx.media3.datasource.cache.CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR));
            mCanvasPlayer = new androidx.media3.exoplayer.ExoPlayer.Builder(context)
                    .setMediaSourceFactory(new androidx.media3.exoplayer.source.DefaultMediaSourceFactory(data))
                    .build();
            mCanvasPlayer.setVolume(0f);
            mCanvasPlayer.setTrackSelectionParameters(mCanvasPlayer.getTrackSelectionParameters().buildUpon()
                    .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_AUDIO, true).build());
            mCanvasPlayer.setRepeatMode(androidx.media3.common.Player.REPEAT_MODE_ONE);
            mCanvasPlayer.addListener(new androidx.media3.common.Player.Listener() {
                @Override
                public void onRenderedFirstFrame() {
                    fadeCanvas(1f, 500);
                }

                @Override
                public void onPlayerError(@androidx.annotation.NonNull androidx.media3.common.PlaybackException error) {
                    stopCanvas(); // no clip: the still cover, as for most songs
                }
            });
            mCanvasVideo.setPlayer(mCanvasPlayer);
        }
        androidx.media3.common.MediaItem.Builder item = new androidx.media3.common.MediaItem.Builder().setUri(clip.uri);
        if (clip.endMs > 0) { // a loop cut from a music video: just its seconds, round and round
            item.setClippingConfiguration(new androidx.media3.common.MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(clip.startMs).setEndPositionMs(clip.endMs).build());
        }
        mCanvasPlayer.setMediaItem(item.build());
        mCanvasPlayer.prepare();
        mCanvasPlayer.setPlayWhenReady(mControls.playing());
        mCanvas.setVisibility(View.VISIBLE);
        followArt();
    }

    /** A music-video loop shows now (not a cover, not Spotify's canvas). */
    boolean canvasIsLoop() {
        return mCanvasClip != null && mCanvasClip.endMs > 0;
    }

    /** The song's canvas asked for again (a new song, or the menu's Canvas changed what it shows). */
    void reloadCanvas(Video video) {
        stopCanvas();
        String canvasFor = video.videoId;
        com.newtube.mobile.ui.meetune.MeeTuneCanvas.find(mRoot.getContext(), video, clip -> {
            if (clip != null && canvasFor.equals(mVideoId)) startCanvas(clip);
        });
    }

    /** Back to the still cover (a new song, or a clip that would not play). */
    private void stopCanvas() {
        mCanvasClip = null;
        if (mCanvasPlayer != null) mCanvasPlayer.stop();
        mCanvasLevel = 0f;
        mCanvas.setAlpha(0f);
        mCanvas.setVisibility(View.GONE);
    }

    private void fadeCanvas(float to, long ms) {
        android.animation.ValueAnimator fade = android.animation.ValueAnimator.ofFloat(mCanvasLevel, to).setDuration(ms);
        fade.addUpdateListener(a -> {
            mCanvasLevel = (float) a.getAnimatedValue();
            followArt();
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
    public static int accent(android.graphics.drawable.Drawable art) {
        android.graphics.Bitmap small = android.graphics.Bitmap.createBitmap(24, 24, android.graphics.Bitmap.Config.ARGB_8888);
        android.graphics.Canvas canvas = new android.graphics.Canvas(small);
        android.graphics.Rect bounds = art.copyBounds();
        art.setBounds(0, 0, 24, 24);
        art.draw(canvas);
        art.setBounds(bounds);
        int[] pixels = new int[24 * 24];
        small.getPixels(pixels, 0, 24, 0, 0, 24, 24);
        small.recycle();
        return accent(pixels);
    }

    /** {@link #accent(android.graphics.drawable.Drawable)} on a cover's pixels. */
    static int accent(int[] pixels) {
        float[] weight = new float[12], sat = new float[12], val = new float[12];
        float[] x = new float[12], y = new float[12]; // hue as a vector, so 355 and 5 average to 0
        float[] hsv = new float[3];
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
        float[] out = {hue < 0 ? hue + 360 : hue,
                Math.min(sat[best] / weight[best], 0.75f), // vivid, never neon
                Math.max(val[best] / weight[best], 0.95f)}; // bright enough to glow
        return android.graphics.Color.HSVToColor(out);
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

        public EqBars(Context context, AttributeSet attrs) {
            super(context, attrs);
            mBar.setColor(0xFF5BE38A);
            mBar.setShadowLayer(6 * getResources().getDisplayMetrics().density, 0, 0, 0xCC5BE38A); // the glow
            setLayerType(LAYER_TYPE_SOFTWARE, null); // a shadow on shapes needs it before Android 9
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
            android.animation.ValueAnimator shift = android.animation.ValueAnimator.ofArgb(from, color).setDuration(600);
            shift.addUpdateListener(a -> {
                int c = (int) a.getAnimatedValue();
                mBar.setColor(c);
                mBar.setShadowLayer(6 * getResources().getDisplayMetrics().density, 0, 0, (c & 0x00FFFFFF) | 0xCC000000);
                invalidate();
            });
            shift.start();
        }

        void setPlaying(boolean playing) {
            if (playing == mPlaying) return;
            mPlaying = playing;
            invalidate();
        }

        @Override
        protected void onDraw(android.graphics.Canvas canvas) {
            mMotion = Math.max(0f, Math.min(1f, mMotion + (mPlaying ? 0.08f : -0.06f)));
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
            if (mPlaying || mMotion > 0f) postInvalidateOnAnimation();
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

    /** The view's picture drawn into a bitmap Glide doesn't own (at most 512px a side), or null. */
    @Nullable
    private static android.graphics.drawable.Drawable ownCopy(ImageView view) {
        android.graphics.drawable.Drawable d = view.getDrawable();
        int w = d == null ? 0 : d.getIntrinsicWidth(), h = d == null ? 0 : d.getIntrinsicHeight();
        if (w <= 0 || h <= 0) return d; // no bitmap behind it (a colour, a drawn cover): nothing to lose
        float s = Math.min(1f, 512f / Math.max(w, h));
        android.graphics.Bitmap copy = android.graphics.Bitmap.createBitmap(
                Math.max(1, Math.round(w * s)), Math.max(1, Math.round(h * s)), android.graphics.Bitmap.Config.ARGB_8888);
        android.graphics.Canvas canvas = new android.graphics.Canvas(copy);
        android.graphics.Rect bounds = d.copyBounds();
        d.setBounds(0, 0, copy.getWidth(), copy.getHeight());
        d.draw(canvas);
        d.setBounds(bounds);
        return new android.graphics.drawable.BitmapDrawable(view.getResources(), copy);
    }

    /** The showing art's height over its width (1: square). */
    private float mArtShape = 1f;

    private void fitArt() {
        View source = (View) mArt.getParent();
        int totalWidth = source.getWidth();
        int rootHeight = mRoot.getHeight();
        if (totalWidth == 0 || rootHeight == 0) return;
        float dp = mArt.getResources().getDisplayMetrics().density;
        View controls = mRoot.findViewById(R.id.meetune_player_controls);
        float targetRatio = 1.15f;
        int controlsTop = controls.getTop() > 0 ? controls.getTop() : Math.round(rootHeight * 0.72f);
        int desiredHeight = Math.round(totalWidth * targetRatio);
        int maxHeight = Math.round(rootHeight * 0.68f);
        int artHeight = Math.min(desiredHeight, maxHeight);
        int topMargin = Math.max(Math.round(rootHeight * 0.09f), controlsTop + Math.round(28 * dp) - artHeight);
        topMargin = Math.min(topMargin, Math.round(rootHeight * 0.16f));
        ViewGroup.MarginLayoutParams params = (ViewGroup.MarginLayoutParams) mArt.getLayoutParams();
        if (params.width != totalWidth || params.height != artHeight
                || params.topMargin != topMargin || params.leftMargin != 0 || params.rightMargin != 0) {
            params.width = totalWidth;
            params.height = artHeight;
            params.leftMargin = 0;
            params.rightMargin = 0;
            params.topMargin = topMargin;
            mArt.setLayoutParams(params);
        }
    }

    /** Sample the cover once (24x24): returns vibrant accent and updates top/bottom adaptive scrim. */
    private int applyCoverAtmosphere(android.graphics.drawable.Drawable art) {
        android.graphics.Bitmap small = android.graphics.Bitmap.createBitmap(24, 24, android.graphics.Bitmap.Config.ARGB_8888);
        android.graphics.Rect bounds = art.copyBounds();
        art.setBounds(0, 0, 24, 24);
        art.draw(new android.graphics.Canvas(small));
        art.setBounds(bounds);
        int[] pixels = new int[24 * 24];
        small.getPixels(pixels, 0, 24, 0, 0, 24, 24);
        small.recycle();
        dimForCover(pixels);
        return accent(pixels);
    }

    /**
     * Samples the top 5 and bottom 5 pixel rows of the 24x24 cover bitmap to build a high-contrast
     * per-edge adaptive gradient scrim (leaving 0.28..0.64 100% clear over the hero artwork).
     */
    private void dimForCover(int[] pixels) {
        float sumLum = 0f;
        float topR = 0f, topG = 0f, topB = 0f;
        float botR = 0f, botG = 0f, botB = 0f;
        int topCount = 5 * 24;
        int botStart = 19 * 24;
        for (int i = 0; i < pixels.length; i++) {
            int p = pixels[i];
            int r = Color.red(p);
            int g = Color.green(p);
            int b = Color.blue(p);
            sumLum += (0.2126f * r + 0.7152f * g + 0.0722f * b) / 255f;
            if (i < topCount) {
                topR += r;
                topG += g;
                topB += b;
            } else if (i >= botStart) {
                botR += r;
                botG += g;
                botB += b;
            }
        }
        float lum = sumLum / pixels.length;
        int topColor = deepenEdgeColor(topR / topCount, topG / topCount, topB / topCount, 0.22f, 0.14f);
        int bottomColor = deepenEdgeColor(botR / topCount, botG / topCount, botB / topCount, 0.20f, 0.12f);

        int topMidAlpha = lum > 0.65f ? Math.round((0.32f + 0.18f) * 255f) : 0x52;
        int botMidAlpha = lum > 0.65f ? Math.round((0.55f + 0.18f) * 255f) : 0x8C;

        final int[] colors = {
                (0xE0 << 24) | topColor,
                (topMidAlpha << 24) | topColor,
                0x00000000,
                0x00000000,
                (botMidAlpha << 24) | bottomColor,
                (0xF0 << 24) | bottomColor
        };
        final float[] stops = {0.00f, 0.16f, 0.28f, 0.64f, 0.78f, 1.00f};

        android.graphics.drawable.ShapeDrawable scrimDrawable =
                new android.graphics.drawable.ShapeDrawable(new android.graphics.drawable.shapes.RectShape());
        scrimDrawable.setShaderFactory(new android.graphics.drawable.ShapeDrawable.ShaderFactory() {
            @Override
            public Shader resize(int width, int height) {
                return new LinearGradient(0f, 0f, 0f, Math.max(1, height), colors, stops, Shader.TileMode.CLAMP);
            }
        });

        View scrim = mRoot.findViewById(R.id.meetune_player_scrim);
        scrim.setAlpha(1f);
        android.graphics.drawable.Drawable prev = scrim.getBackground();
        if (prev instanceof android.graphics.drawable.TransitionDrawable) {
            android.graphics.drawable.TransitionDrawable tdPrev = (android.graphics.drawable.TransitionDrawable) prev;
            prev = tdPrev.getNumberOfLayers() > 1 ? tdPrev.getDrawable(1) : tdPrev.getDrawable(0);
        }
        if (prev != null) {
            android.graphics.drawable.TransitionDrawable cross = new android.graphics.drawable.TransitionDrawable(
                    new android.graphics.drawable.Drawable[] {prev, scrimDrawable});
            cross.setCrossFadeEnabled(true);
            scrim.setBackground(cross);
            cross.startTransition(450);
        } else {
            scrim.setBackground(scrimDrawable);
        }
    }

    private static int deepenEdgeColor(float r, float g, float b, float valScale, float valMax) {
        float[] hsv = new float[3];
        Color.RGBToHSV(Math.round(r), Math.round(g), Math.round(b), hsv);
        hsv[1] = Math.min(hsv[1] * 1.15f, 0.85f);
        hsv[2] = Math.min(hsv[2] * valScale, valMax);
        return Color.HSVToColor(hsv) & 0x00FFFFFF;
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
        float touchSlop = ViewConfiguration.get(mRoot.getContext()).getScaledTouchSlop();
        float dp = mRoot.getResources().getDisplayMetrics().density;
        float flingThresholdPx = 700f * dp;
        mArt.setOnTouchListener(new View.OnTouchListener() {
            private float mDownRawX;
            private float mDownRawY;
            private boolean mLockedHoriz;
            private boolean mRejectedVert;
            private float mLastDx;
            @Nullable private VelocityTracker mVelocity;

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                if (mMode != NORMAL) return false;
                int action = event.getActionMasked();
                if (mSpotlightFrame != null) {
                    mSpotlightFrame.onScreenPointer(event.getRawX(), event.getRawY(), action, false);
                }
                switch (action) {
                    case MotionEvent.ACTION_DOWN:
                        if (isPointInView(mControlsColumn, event.getRawX(), event.getRawY())
                                || isPointInView(mMoreGlass, event.getRawX(), event.getRawY())) {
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
                                artView.beginSwipe();
                                syncArtDrift();
                            }
                        }
                        if (mLockedHoriz) {
                            mLastDx = dx;
                            float dir = dx < 0f ? 1f : -1f;
                            Bitmap preview = dir > 0f ? mNextCoverBitmap : mPrevCoverBitmap;
                            float progress = Math.min(Math.abs(dx) / Math.max(1f, v.getWidth()), 1f);
                            float px = v.getWidth() > 0 ? Math.max(0f, Math.min(1f, event.getX() / v.getWidth())) : 0.5f;
                            float py = v.getHeight() > 0 ? Math.max(0f, Math.min(1f, event.getY() / v.getHeight())) : 0.5f;
                            artView.updateSwipe(progress, dir, px, py, preview);
                            return true;
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        if (v.getParent() != null) {
                            v.getParent().requestDisallowInterceptTouchEvent(false);
                        }
                        float vx = 0f;
                        if (mVelocity != null) {
                            mVelocity.addMovement(event);
                            mVelocity.computeCurrentVelocity(1000);
                            vx = mVelocity.getXVelocity();
                            recycleVelocity();
                        }
                        if (mLockedHoriz) {
                            float dxUp = action == MotionEvent.ACTION_UP ? (event.getRawX() - mDownRawX) : mLastDx;
                            float progress = Math.min(Math.abs(dxUp) / Math.max(1f, v.getWidth()), 1f);
                            boolean commitNext = action == MotionEvent.ACTION_UP && dxUp < 0f
                                    && (progress > 0.40f || vx < -flingThresholdPx);
                            boolean commitPrev = action == MotionEvent.ACTION_UP && dxUp > 0f
                                    && (progress > 0.40f || vx > flingThresholdPx);
                            if (commitNext || commitPrev) {
                                Haptics.click(v);
                                mDir = commitNext ? 1 : -1;
                                if (commitPrev) {
                                    mRoot.postDelayed(() -> mDir = 1, 3000);
                                }
                                String beforeId = mVideoId;
                                artView.settleSwipe(true, MeeTunePlayerSkin.this::syncArtDrift);
                                if (commitNext) {
                                    mControls.next();
                                } else {
                                    mControls.previous();
                                    mRoot.postDelayed(() -> {
                                        if (beforeId != null && beforeId.equals(mVideoId)) {
                                            artView.settleSwipe(false, MeeTunePlayerSkin.this::syncArtDrift);
                                        }
                                    }, 450);
                                }
                            } else {
                                artView.settleSwipe(false, MeeTunePlayerSkin.this::syncArtDrift);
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

    private void syncArtDrift() {
        FadeImage artView = (FadeImage) mArt;
        boolean canDrift = isShown() && mMode == NORMAL
                && (mControls.playing() || artView.isMorphingOrDragging())
                && !isReducedMotion(mRoot.getContext());
        artView.setDriftActive(canDrift);
    }

    private static boolean isReducedMotion(Context context) {
        return Settings.Global.getFloat(context.getContentResolver(),
                Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f;
    }

    /** The new cover is here: runs the 1:1 AGSL MorphSlider transition on song switch (or binds cleanly). */
    private void showArt(@Nullable android.graphics.drawable.Drawable art) {
        if (art == null) return;
        int w = art.getIntrinsicWidth(), h = art.getIntrinsicHeight();
        mArtShape = w > 0 && h > 0 ? Math.min(1f, h / (float) w) : 1f;
        mArt.setScaleType(ImageView.ScaleType.CENTER_CROP);
        FadeImage artView = (FadeImage) mArt;
        Bitmap owned = FadeImage.toOwnedBitmap(art);
        if (owned != null) {
            if (!artView.consumeSwipePending(owned)) {
                if (mSwitchingArt && artView.hasCurrentBitmap()) {
                    mSwitchingArt = false;
                    artView.morphTo(owned, mDir, this::syncArtDrift);
                } else {
                    mSwitchingArt = false;
                    artView.setImmediateCover(owned);
                }
            } else {
                mSwitchingArt = false;
            }
            mArt.setImageDrawable(new BitmapDrawable(mArt.getResources(), owned));
        } else {
            mSwitchingArt = false;
            mArt.setImageDrawable(art);
        }
        fitArt();
        int accent = applyCoverAtmosphere(art);
        mAccent = accent;
        if (mQueueBars != null) mQueueBars.setColor(accent);
        syncArtDrift();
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
            mTitle.setSelected(true); // marquee
            mArtist.setText(video.getAuthor());
            ((TextView) mRoot.findViewById(R.id.meetune_player_head_title)).setText(video.getTitle());
            ((TextView) mRoot.findViewById(R.id.meetune_player_head_artist)).setText(video.getAuthor());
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
            Bitmap leavingBitmap = ((FadeImage) mArt).getCurrentBitmap();
            if (mVideoId != null && leavingBitmap != null) {
                if (mDir >= 0) {
                    mPrevCoverBitmap = leavingBitmap;
                    mPrevCoverVideoId = mVideoId;
                } else if (mPrevCoverVideoId != null && mPrevCoverVideoId.equals(video.videoId)) {
                    mPrevCoverBitmap = null;
                    mPrevCoverVideoId = null;
                }
            }
            if (mNextCoverVideoId != null && !mNextCoverVideoId.equals(video.videoId)) {
                mNextCoverBitmap = null;
                mNextCoverVideoId = null;
            }
            mVideoId = video.videoId;
            mNextArtFetched = false;
            images().load(MeeTune.art(video)).into((ImageView) mRoot.findViewById(R.id.meetune_player_head_art));
            fetchLyrics(video);
            reloadCanvas(video);
            if (mRoot.getContext() instanceof android.app.Activity) {
                MeeTune.learn((android.app.Activity) mRoot.getContext(), video); // the menu's Open album, Open artist
                MeeTune.checkLike((android.app.Activity) mRoot.getContext(), video.videoId, this::update); // the heart
                MeeTune.remember(mRoot.getContext(), video); // MeeTune's own History
            }
            // A new load hands the old song's bitmaps back to Glide, which may recycle them while the
            // old cover crossfades and the backdrop fades from it: keep our own copies.
            mArt.setImageDrawable(ownCopy(mArt));
            android.graphics.drawable.Drawable bgCopy = ownCopy(mBg);
            mBg.setImageDrawable(bgCopy);
            String art = NO_MAXRES.contains(video.videoId) // known missing: straight to the fallback
                    ? "https://i.ytimg.com/vi/" + video.videoId + "/hqdefault.jpg" : MeeTune.art(video);
            String fallback = "https://i.ytimg.com/vi/" + video.videoId + "/hqdefault.jpg";
            com.bumptech.glide.RequestManager images = images();
            com.bumptech.glide.RequestBuilder<android.graphics.drawable.Drawable> cover = images.load(art)
                    .error(images.load(fallback));
            if (art.startsWith("https://i.ytimg.com/")) { // a video's big thumbnail: its small one first, quick
                cover = cover.thumbnail(images.load("https://i.ytimg.com/vi/" + video.videoId + "/mqdefault.jpg"));
            }
            cover.into(new com.bumptech.glide.request.target.CustomViewTarget<ImageView, android.graphics.drawable.Drawable>(mArt) {
                @Override
                protected void onResourceCleared(@Nullable android.graphics.drawable.Drawable placeholder) {
                }

                @Override
                public void onLoadFailed(@Nullable android.graphics.drawable.Drawable error) {
                    showArt(mArt.getDrawable());
                }

                @Override
                public void onResourceReady(@androidx.annotation.NonNull android.graphics.drawable.Drawable art,
                                            @Nullable com.bumptech.glide.request.transition.Transition<? super android.graphics.drawable.Drawable> t) {
                    showArt(art);
                }
            });
            // The ambient behind it melts from the old song's colours to the new one's.
            images.load(art).error(images.load(fallback)).placeholder(mBg.getDrawable())
                    .transition(com.bumptech.glide.load.resource.drawable.DrawableTransitionOptions.withCrossFade(350))
                    .into(mBg);
        }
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
            source.setTypeface(com.newtube.mobile.ui.common.AppFont.regular(source.getContext()));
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
        line.setTypeface(com.newtube.mobile.ui.common.AppFont.bold(line.getContext()));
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
        if ((mMode == LYRICS || mMode == FULL) && android.os.SystemClock.uptimeMillis() - mTouchedAt > HANDS_OFF_MS) {
            mLyricsScroll.post(() -> mLyricsScroll.smoothScrollTo(0,
                    Math.max(0, mLyricLines.getTop() + line.getTop() - ((LyricsScroll) mLyricsScroll).room() / 3)));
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
    private void setMode(int mode) {
        if (mode == mMode) return;
        int from = mMode;
        boolean queue = mode == QUEUE;
        mMode = mode;
        boolean lyrics = mode != NORMAL; // the small song at the top: lyrics or queue under it
        if (lyrics != (from != NORMAL)) {
            View controlsInner = mRoot.findViewById(R.id.meetune_player_controls_inner);
            if (mode != FULL && from != FULL) {
                android.transition.TransitionSet set = new android.transition.TransitionSet()
                        .setOrdering(android.transition.TransitionSet.ORDERING_TOGETHER)
                        .addTransition(new android.transition.ChangeBounds()
                                .addTarget(mControlsColumn)
                                .addTarget(mSpotlightFrame)
                                .addTarget(controlsInner)
                                .setDuration(320)
                                .setInterpolator(com.newtube.mobile.ui.common.Motion.STANDARD))
                        .addTransition(new android.transition.Fade(android.transition.Fade.OUT)
                                .addTarget(mTitleRow)
                                .setDuration(180)
                                .setInterpolator(com.newtube.mobile.ui.common.Motion.STANDARD))
                        .addTransition(new android.transition.Fade(android.transition.Fade.IN)
                                .addTarget(mTitleRow)
                                .setStartDelay(80)
                                .setDuration(220)
                                .setInterpolator(com.newtube.mobile.ui.common.Motion.STANDARD));
                android.transition.TransitionManager.beginDelayedTransition((ViewGroup) mRoot, set);
            }
            fade(mArt, !lyrics);
            fade(mPage, lyrics);
            mTitleRow.setVisibility(lyrics ? View.GONE : View.VISIBLE);
            mRoot.findViewById(R.id.meetune_player_format_space).setVisibility(lyrics ? View.GONE : View.INVISIBLE);
        }
        mMoreGlass.setVisibility(mode == NORMAL ? View.VISIBLE : View.GONE);
        syncArtDrift();
        if (queue != (from == QUEUE) || from == NORMAL) {
            // The queue page: the list in the lyrics' place, the controls under it as on Lyrics.
            mLyricsScroll.setVisibility(queue ? View.GONE : View.VISIBLE);
            mQueuePage.setVisibility(queue ? View.VISIBLE : View.GONE);
            mQueueClose.setVisibility(queue ? View.VISIBLE : View.GONE);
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
            if (lyrics && from != NORMAL) com.newtube.mobile.ui.common.Motion.frostIn(queue ? mQueuePage : mLyricsScroll);
            mRoot.requestLayout(); // the page's top makes room for the queue's chevron
        }
        boolean full = mode == FULL;
        mHeadMore.setImageResource(full ? R.drawable.ic_watch_share : R.drawable.ic_mobile_more_vert);
        mHeadMore.setContentDescription(mRoot.getContext().getString(full ? R.string.meetune_share : R.string.meetune_more));
        Object oldCardBlur = mControlsColumn.getTag(R.id.meetune_player_controls);
        if (oldCardBlur instanceof android.animation.ValueAnimator) {
            ((android.animation.ValueAnimator) oldCardBlur).cancel();
        }
        mControlsColumn.animate().cancel();
        mControlsColumn.setClickable(lyrics); // the lines run under it now: a tap between buttons is not a tap on them
        float slidePx = 72 * mRoot.getResources().getDisplayMetrics().density;
        if (full) {
            mControlsColumn.setPivotX(mControlsColumn.getWidth() * 0.5f);
            mControlsColumn.setPivotY(mControlsColumn.getHeight() * 0.5f);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                android.animation.ValueAnimator blur = android.animation.ValueAnimator.ofFloat(0f, 18f);
                blur.setDuration(260);
                blur.setInterpolator(com.newtube.mobile.ui.common.Motion.EMPHASIZED_ACCELERATE);
                blur.addUpdateListener(anim -> {
                    float r = (float) anim.getAnimatedValue();
                    mControlsColumn.setRenderEffect(r > 0.25f
                            ? RenderEffect.createBlurEffect(r, r, Shader.TileMode.CLAMP)
                            : null);
                });
                mControlsColumn.setTag(R.id.meetune_player_controls, blur);
                blur.start();
            }
            mControlsColumn.animate().alpha(0f).translationY(slidePx).scaleX(0.94f).scaleY(0.94f)
                    .setDuration(260).setInterpolator(com.newtube.mobile.ui.common.Motion.EMPHASIZED_ACCELERATE)
                    .withEndAction(() -> {
                        mControlsColumn.setVisibility(View.INVISIBLE);
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            mControlsColumn.setRenderEffect(null);
                        }
                    }).start();
        } else if (from == FULL || mControlsColumn.getVisibility() != View.VISIBLE || mControlsColumn.getAlpha() < 0.99f) {
            mControlsColumn.setVisibility(View.VISIBLE);
            mControlsColumn.setPivotX(mControlsColumn.getWidth() * 0.5f);
            mControlsColumn.setPivotY(mControlsColumn.getHeight() * 0.5f);
            mControlsColumn.setTranslationY(slidePx);
            mControlsColumn.setScaleX(0.94f);
            mControlsColumn.setScaleY(0.94f);
            mControlsColumn.setAlpha(0f);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                mControlsColumn.setRenderEffect(RenderEffect.createBlurEffect(18f, 18f, Shader.TileMode.CLAMP));
                android.animation.ValueAnimator blur = android.animation.ValueAnimator.ofFloat(18f, 0f);
                blur.setDuration(340);
                blur.setInterpolator(com.newtube.mobile.ui.common.Motion.EMPHASIZED_DECELERATE);
                blur.addUpdateListener(anim -> {
                    float r = (float) anim.getAnimatedValue();
                    mControlsColumn.setRenderEffect(r > 0.25f
                            ? RenderEffect.createBlurEffect(r, r, Shader.TileMode.CLAMP)
                            : null);
                });
                blur.addListener(new android.animation.AnimatorListenerAdapter() {
                    @Override
                    public void onAnimationEnd(android.animation.Animator animation) {
                        mControlsColumn.setRenderEffect(null);
                    }
                });
                mControlsColumn.setTag(R.id.meetune_player_controls, blur);
                blur.start();
            }
            mControlsColumn.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f).setDuration(340)
                    .setInterpolator(com.newtube.mobile.ui.common.Motion.EMPHASIZED_DECELERATE)
                    .withEndAction(() -> {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            mControlsColumn.setRenderEffect(null);
                        }
                    }).start();
        } else {
            mControlsColumn.setVisibility(View.VISIBLE);
            mControlsColumn.setAlpha(1f);
            mControlsColumn.setScaleX(1f);
            mControlsColumn.setScaleY(1f);
            mControlsColumn.setTranslationY(0f);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                mControlsColumn.setRenderEffect(null);
            }
        }
        padPage();
        mSung = -2; // scroll to the sung line in the new room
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
                        label.setTypeface(com.newtube.mobile.ui.common.AppFont.bold(context));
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
                        title.setTypeface(com.newtube.mobile.ui.common.AppFont.bold(context));
                        TextView summary = new TextView(context);
                        summary.setText(R.string.meetune_queue_autoplay_summary);
                        summary.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14);
                        summary.setTextColor(0xB3FFFFFF);
                        names.addView(title);
                        names.addView(summary);
                        header.addView(names);
                        view = header;
                    } else {
                        view = LayoutInflater.from(context).inflate(R.layout.meetune_queue_row, parent, false);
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

    /**
     * The lines run down to the page's foot, under the controls (faded out at their top, footLyrics),
     * and can scroll up clear of them.
     */
    private void padPage() {
        int bottom = ((ViewGroup.MarginLayoutParams) mControlsColumn.getLayoutParams()).bottomMargin;
        int under = mMode == FULL ? 0 : mControlsColumn.getHeight() + bottom;
        int lines = Math.round(28 * mRoot.getResources().getDisplayMetrics().density) + under;
        mPage.post(() -> {
            if (mPage.getPaddingBottom() != bottom) mPage.setPadding(0, mPage.getPaddingTop(), 0, bottom);
            if (mQueueList.getPaddingBottom() != lines) { // the list runs under the controls too, faded at their top
                mQueueList.setPadding(0, mQueueList.getPaddingTop(), 0, lines);
            }
            if (mLyricLines.getPaddingBottom() != lines) {
                mLyricLines.setPadding(mLyricLines.getPaddingLeft(), mLyricLines.getPaddingTop(), mLyricLines.getPaddingRight(), lines);
            }
        });
    }

    /** Every frame: the lines fade out where the controls' top is now, even mid-slide. */
    private void footLyrics() {
        if (mPage.getVisibility() != View.VISIBLE) return;
        int foot = mMode == FULL ? -1 : mControlsColumn.getTop() + Math.round(mControlsColumn.getTranslationY())
                - mPage.getTop() - mLyricsScroll.getTop();
        ((LyricsScroll) mLyricsScroll).setFoot(foot);
        ((QueueList) mQueueList).setFoot(mMode == FULL ? -1 : mControlsColumn.getTop() + Math.round(mControlsColumn.getTranslationY())
                - mPage.getTop() - mQueuePage.getTop() - mQueueList.getTop());
    }

    private static void fade(View view, boolean in) {
        Object oldBlur = view.getTag(R.id.meetune_player_source);
        if (oldBlur instanceof android.animation.ValueAnimator) {
            ((android.animation.ValueAnimator) oldBlur).cancel();
        }
        view.animate().cancel();
        if (view.getWidth() > 0 && view.getHeight() > 0) {
            view.setPivotX(view.getWidth() * 0.5f);
            view.setPivotY(view.getHeight() * 0.45f);
        }
        if (in) {
            view.setVisibility(View.VISIBLE);
            view.setAlpha(0f);
            view.setScaleX(0.96f);
            view.setScaleY(0.96f);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                view.setRenderEffect(RenderEffect.createBlurEffect(14f, 14f, Shader.TileMode.CLAMP));
                android.animation.ValueAnimator blur = android.animation.ValueAnimator.ofFloat(14f, 0f);
                blur.setDuration(320);
                blur.setInterpolator(com.newtube.mobile.ui.common.Motion.EMPHASIZED_DECELERATE);
                blur.addUpdateListener(anim -> {
                    float r = (float) anim.getAnimatedValue();
                    view.setRenderEffect(r > 0.25f
                            ? RenderEffect.createBlurEffect(r, r, Shader.TileMode.CLAMP)
                            : null);
                });
                blur.addListener(new android.animation.AnimatorListenerAdapter() {
                    @Override
                    public void onAnimationEnd(android.animation.Animator animation) {
                        view.setRenderEffect(null);
                    }
                });
                view.setTag(R.id.meetune_player_source, blur);
                blur.start();
            }
            view.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(320)
                    .setInterpolator(com.newtube.mobile.ui.common.Motion.EMPHASIZED_DECELERATE)
                    .withEndAction(() -> {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            view.setRenderEffect(null);
                        }
                    }).start();
        } else {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                view.setRenderEffect(null);
            }
            view.animate().alpha(0f).scaleX(0.97f).scaleY(0.97f).setDuration(320)
                    .setInterpolator(com.newtube.mobile.ui.common.Motion.STANDARD)
                    .withEndAction(() -> {
                        view.setVisibility(View.INVISIBLE);
                        view.setScaleX(1f);
                        view.setScaleY(1f);
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            view.setRenderEffect(null);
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

    /** MEETUNE(play mode): the button's icon for {@code mode}; stopping after the song dims Autoplay's. */
    private static void showPlayMode(android.widget.ImageView button, int mode) {
        int icon = R.drawable.ic_meetune_autoplay;
        int label = R.string.meetune_mode_autoplay;
        if (mode == com.liskovsoft.smartyoutubetv2.common.app.models.playback.manager.PlayerConstants.PLAYBACK_MODE_SHUFFLE) {
            icon = R.drawable.ic_player_shuffle;
            label = R.string.meetune_mode_shuffle;
        } else if (mode == com.liskovsoft.smartyoutubetv2.common.app.models.playback.manager.PlayerConstants.PLAYBACK_MODE_ONE) {
            icon = R.drawable.ic_meetune_repeat_one;
            label = R.string.meetune_mode_repeat_one;
        } else if (mode == com.liskovsoft.smartyoutubetv2.common.app.models.playback.manager.PlayerConstants.PLAYBACK_MODE_PAUSE) {
            label = R.string.meetune_mode_off;
        }
        button.setImageResource(icon);
        button.setImageAlpha(label == R.string.meetune_mode_off ? 0x66 : 0xFF);
        button.setContentDescription(button.getContext().getString(label));
    }

    private static void bounce(View button, Runnable action) {
        com.newtube.mobile.ui.common.SpotlightHelper.attach(button);
        button.setOnClickListener(v -> {
            Haptics.click(v);
            com.newtube.mobile.ui.common.Motion.pop(v.getParent() instanceof GlassView ? (View) v.getParent() : v);
            action.run();
        });
    }

    // ----------------------------------------------------------------------------- minimize

    private float mArtCorner;
    private float mRootCorner;

    /**
     * Unified sheet minimize/back transition: smoothly scales, rounds, translates, motion-blurs,
     * and fades mRoot directly into the bottom Liquid Glass mini-pill card.
     */
    void follow(float f) {
        float clamped = Math.max(0f, Math.min(1f, f));
        if (clamped <= 0f) {
            land();
            return;
        }
        MeeTune.flyToPill(clamped, mVideo, mControls.playing(), false);
        Rect target = MeeTune.pillBounds();
        float ease = clamped * clamped * (3f - 2f * clamped);
        float dp = mRoot.getResources().getDisplayMetrics().density;
        int width = mRoot.getWidth();
        int height = mRoot.getHeight();
        if (target != null && width > 0 && height > 0) {
            float targetScaleX = Math.max(0.25f, (float) target.width() / width);
            float targetScaleY = Math.max(0.08f, (float) target.height() / height);
            float scaleX = 1f + (targetScaleX - 1f) * ease;
            float scaleY = 1f + (targetScaleY - 1f) * ease;
            float rootCenterX;
            float rootCenterY;
            if (mRoot.getParent() instanceof View) {
                int[] parentLoc = new int[2];
                ((View) mRoot.getParent()).getLocationOnScreen(parentLoc);
                rootCenterX = parentLoc[0] + mRoot.getLeft() + width * 0.5f;
                rootCenterY = parentLoc[1] + mRoot.getTop() + height * 0.5f;
            } else {
                rootCenterX = width * 0.5f;
                rootCenterY = height * 0.5f;
            }
            mRoot.setPivotX(width * 0.5f);
            mRoot.setPivotY(height * 0.5f);
            mRoot.setScaleX(scaleX);
            mRoot.setScaleY(scaleY);
            mRoot.setTranslationX((target.centerX() - rootCenterX) * ease);
            mRoot.setTranslationY((target.centerY() - rootCenterY) * ease);
            float minScale = Math.max(0.08f, Math.min(scaleX, scaleY));
            float maxCorner = Math.min(width, height) * 0.5f;
            mRootCorner = Math.min(maxCorner, (28f * dp * ease) / minScale);
        } else {
            float scale = 1f - 0.12f * ease;
            mRoot.setPivotX(width * 0.5f);
            mRoot.setPivotY(height * 0.5f);
            mRoot.setScaleX(scale);
            mRoot.setScaleY(scale);
            mRoot.setTranslationX(0f);
            mRoot.setTranslationY(ease * height * 0.32f);
            mRootCorner = 28f * dp * ease;
        }
        mRoot.setClipToOutline(clamped > 0.005f);
        if (clamped > 0.005f) {
            mRoot.invalidateOutline();
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            float blur = (float) Math.sin(clamped * Math.PI) * 14f;
            mRoot.setRenderEffect(blur > 0.25f
                    ? RenderEffect.createBlurEffect(blur, blur, Shader.TileMode.CLAMP)
                    : null);
        }
        float fadeOut = Math.max(0f, Math.min(1f, (clamped - 0.62f) / 0.38f));
        mRoot.setAlpha(1f - fadeOut);
    }

    /** Everything back where it rests. */
    private void land() {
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
        Object oldCardBlur = mControlsColumn.getTag(R.id.meetune_player_controls);
        if (oldCardBlur instanceof android.animation.ValueAnimator) {
            ((android.animation.ValueAnimator) oldCardBlur).cancel();
        }
        mControlsColumn.animate().cancel();
        mControlsColumn.setAlpha(1f);
        mControlsColumn.setScaleX(1f);
        mControlsColumn.setScaleY(1f);
        mControlsColumn.setTranslationY(0f);
        if (mSpotlightFrame != null) {
            mSpotlightFrame.reset();
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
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
        mArt.setScaleX(1f);
        mArt.setScaleY(1f);
        mArt.setTranslationX(0f);
        mArt.setTranslationY(0f);
        mArtCorner = 0f;
        mArt.invalidateOutline();
        ((FadeImage) mArt).setFade(1f);
        mArt.setAlpha(1f);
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
        mTitle.setSelected(true);
        fitArt();
        syncArtDrift();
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
        return mMoreGlass != null && mMoreGlass.getVisibility() == View.VISIBLE
                ? mMoreGlass
                : (View) mHeadMore.getParent();
    }

    /** The queue scrolled down: a swipe down scrolls it back, it doesn't minimize the player. */
    boolean holdsSwipeDown() {
        return mMode == QUEUE && mQueueList.canScrollVertically(-1);
    }

    void show() {
        land();
        mRoot.post(this::fitArt);
        if (isShown()) {
            syncArtDrift();
            return;
        }
        mRoot.animate().cancel();
        mRoot.setTranslationX(0f);
        mRoot.setTranslationY(0f);
        mRoot.setAlpha(1f);
        if (android.os.Build.VERSION.SDK_INT >= 31) mRoot.setRenderEffect(null);
        mRoot.setVisibility(View.VISIBLE);
        mRoot.removeCallbacks(mTick);
        mRoot.post(mTick);
        if (mCanvasClip != null) startCanvas(mCanvasClip);
        syncArtDrift();
    }

    void hide() {
        mRoot.removeCallbacks(mTick);
        ((FadeImage) mArt).setDriftActive(false);
        if (mSpotlightFrame != null) {
            mSpotlightFrame.reset();
        }
        // Unseen: the clip lets its video decoder go (phones have few; MeeTube's player may need one).
        if (mCanvasPlayer != null && mCanvas.getVisibility() == View.VISIBLE) {
            com.newtube.mobile.ui.meetune.MeeTuneCanvas.Clip clip = mCanvasClip;
            stopCanvas();
            mCanvasClip = clip; // back on screen: it plays again
        }
        mWasPlaying = null; // shown again: no title pop for the state it comes back in
        mRoot.setVisibility(View.GONE);
    }

    /** Back from the pill: the page that slid away comes back out of blur (any other resume: nothing). */
    void restore() {
        land();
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

    private void update() {
        long duration = mControls.duration();
        long position = mControls.position();
        boolean live = mControls.live();
        mSeek.setEnabled(!live);
        if (live) { // its window grows 5 s at a time: a bar against it would keep jumping back
            mSeek.setProgress(1000);
            mElapsed.setText(R.string.mobile_player_live);
            mRemaining.setText("");
        } else if (!mSeeking) {
            mSeek.setProgress(duration > 0 ? (int) (position * 1000 / duration) : 0);
            showTimes(position, duration);
        }
        boolean playing = mControls.playing();
        mPlay.setImageResource(playing ? R.drawable.ic_player_pause : R.drawable.ic_player_play);
        if (mWasPlaying != null && mWasPlaying != playing) popTitle(playing);
        mWasPlaying = playing;
        if (mCanvasPlayer != null && mCanvasPlayer.getPlayWhenReady() != playing) {
            mCanvasPlayer.setPlayWhenReady(playing); // the moving cover rests while the song does
        }
        int star = liked() ? R.drawable.ic_meetune_heart_filled : R.drawable.ic_meetune_heart;
        mHeadLike.setImageResource(star);
        followLyrics(position);
        syncMuteIcon();
        syncArtDrift();
        if (mMode == QUEUE) {
            if (!mQueueDragging) refreshQueue(); // the radio came in, a song moved on: the list follows
            if (mQueueBars != null) mQueueBars.setPlaying(playing);
        }
        if (!mNextArtFetched && position > 1500) { // the next song is known by now (queue or suggestions)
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

    /** The next song's cover goes to Glide's disk cache and owned Bitmap cache so swipes and transitions are instant. */
    private void fetchNextArt() {
        android.content.Context context = mRoot.getContext().getApplicationContext();
        com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers.SuggestionsController suggestions =
                com.liskovsoft.smartyoutubetv2.common.app.presenters.PlaybackPresenter.instance(context).getController(
                        com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers.SuggestionsController.class);
        Video next = suggestions != null ? suggestions.getNext() : null;
        if (next != null && next.videoId != null) {
            String art = MeeTune.art(next);
            String id = next.videoId;
            String fallback = "https://i.ytimg.com/vi/" + id + "/hqdefault.jpg";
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
            // The fallback too: many songs have no maxresdefault, and a failed load isn't cached, so
            // without it every switch to such a song waited for the 404 and then for hqdefault.
            Glide.with(context).downloadOnly().load(fallback).preload();
            if (art.startsWith("https://i.ytimg.com/")) { // the quick small one the cover shows first
                Glide.with(context).downloadOnly().load("https://i.ytimg.com/vi/" + id + "/mqdefault.jpg").preload();
            }
            if (!id.equals(mNextCoverVideoId) || mNextCoverBitmap == null) {
                String loadUrl = NO_MAXRES.contains(id) ? fallback : art;
                Glide.with(context).asDrawable().load(loadUrl).error(Glide.with(context).asDrawable().load(fallback))
                        .into(new com.bumptech.glide.request.target.CustomTarget<Drawable>() {
                            @Override
                            public void onResourceReady(@androidx.annotation.NonNull Drawable resource,
                                                        @Nullable com.bumptech.glide.request.transition.Transition<? super Drawable> transition) {
                                mNextCoverVideoId = id;
                                mNextCoverBitmap = FadeImage.toOwnedBitmap(resource);
                            }

                            @Override
                            public void onLoadCleared(@Nullable Drawable placeholder) {
                            }
                        });
            }
        }
        if (mPrevCoverBitmap == null) {
            Video prev = com.liskovsoft.smartyoutubetv2.common.app.models.data.Playlist.instance().getPrevious();
            if (prev != null && prev.videoId != null && !prev.videoId.equals(mVideoId)) {
                String prevId = prev.videoId;
                String prevArt = NO_MAXRES.contains(prevId)
                        ? "https://i.ytimg.com/vi/" + prevId + "/hqdefault.jpg" : MeeTune.art(prev);
                String prevFallback = "https://i.ytimg.com/vi/" + prevId + "/hqdefault.jpg";
                Glide.with(context).asDrawable().load(prevArt).error(Glide.with(context).asDrawable().load(prevFallback))
                        .into(new com.bumptech.glide.request.target.CustomTarget<Drawable>() {
                            @Override
                            public void onResourceReady(@androidx.annotation.NonNull Drawable resource,
                                                        @Nullable com.bumptech.glide.request.transition.Transition<? super Drawable> transition) {
                                if (mPrevCoverBitmap == null) {
                                    mPrevCoverVideoId = prevId;
                                    mPrevCoverBitmap = FadeImage.toOwnedBitmap(resource);
                                }
                            }

                            @Override
                            public void onLoadCleared(@Nullable Drawable placeholder) {
                            }
                        });
            }
        }
    }

    private long mShowTotalUntil;
    private boolean mTotalShown;
    private boolean mTotalSwapping;

    private void showTimes(long position, long duration) {
        mElapsed.setText(time(Math.max(0, position)));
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

    /** The art with its lower 45% fading to transparent (an alpha mask, not a dark overlay). */
    /** The moving cover's frame: its foot fades out like {@link FadeImage}'s, into the blur under the controls. */
    public static final class FadeFrame extends android.widget.FrameLayout {
        private final Paint mMask = new Paint();

        public FadeFrame(Context context, AttributeSet attrs) {
            super(context, attrs);
            mMask.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            if (h == 0) return;
            mMask.setShader(new LinearGradient(0, h * 0.55f, 0, h, new int[] {0xFF000000, 0xB3000000, 0x40000000, 0},
                    new float[] {0f, 0.35f, 0.75f, 1f}, Shader.TileMode.CLAMP));
        }

        @Override
        protected void dispatchDraw(android.graphics.Canvas canvas) {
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
        protected float getBottomFadingEdgeStrength() {
            return 0f; // the foot's mask fades the bottom; the edge fade stays at the top, under the search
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
     * Edge-to-edge artwork with 1:1 React Bits <MorphSlider/> AGSL GPU morphing (API 33+),
     * ColorOS top/bottom smoothstep dissolve, owned ARGB_8888 bitmaps, and clean crossfade fallback.
     */
    public static final class FadeImage extends ImageView {
        private static final int[] SMOOTH_ALPHAS = {0x00, 0x0A, 0x29, 0x5C, 0x9E, 0xD6, 0xF5, 0xFF};
        private static final float[] SMOOTH_STOPS = {0f, 0.14f, 0.28f, 0.43f, 0.57f, 0.72f, 0.86f, 1f};
        private static final String MORPH_AGSL =
                "uniform shader tCurrent;\n"
                + "uniform shader tNext;\n"
                + "uniform float2 uResolution;\n"
                + "uniform float2 uCurrentSize;\n"
                + "uniform float2 uNextSize;\n"
                + "uniform float uProgress;\n"
                + "uniform float uDir;\n"
                + "uniform int uMode;\n"
                + "uniform float uIntensity;\n"
                + "uniform float uScale;\n"
                + "uniform float uAberration;\n"
                + "uniform float uDrift;\n"
                + "uniform float uTime;\n"
                + "uniform float uReduce;\n"
                + "uniform float2 uPointer;\n"
                + "uniform float3 uOverlay;\n"
                + "uniform float uFade;\n"
                + "\n"
                + "const float PI = 3.14159265359;\n"
                + "\n"
                + "float hash11(float p) {\n"
                + "    p = fract(p * 0.1031);\n"
                + "    p *= p + 33.33;\n"
                + "    p *= p + p;\n"
                + "    return fract(p);\n"
                + "}\n"
                + "\n"
                + "float hash21(float2 p) {\n"
                + "    float3 p3 = fract(float3(p.xyx) * 0.1031);\n"
                + "    p3 += dot(p3, p3.yzx + 33.33);\n"
                + "    return fract((p3.x + p3.y) * p3.z);\n"
                + "}\n"
                + "\n"
                + "float noise(float2 p) {\n"
                + "    float2 i = floor(p);\n"
                + "    float2 f = fract(p);\n"
                + "    float2 u = f * f * (3.0 - 2.0 * f);\n"
                + "    float a = hash21(i);\n"
                + "    float b = hash21(i + float2(1.0, 0.0));\n"
                + "    float c = hash21(i + float2(0.0, 1.0));\n"
                + "    float d = hash21(i + float2(1.0, 1.0));\n"
                + "    return mix(mix(a, b, u.x), mix(c, d, u.x), u.y);\n"
                + "}\n"
                + "\n"
                + "float fbm(float2 p) {\n"
                + "    float v = 0.0;\n"
                + "    float a = 0.5;\n"
                + "    for (int i = 0; i < 5; i++) {\n"
                + "        v += a * noise(p);\n"
                + "        p *= 2.0;\n"
                + "        a *= 0.5;\n"
                + "    }\n"
                + "    return v;\n"
                + "}\n"
                + "\n"
                + "float2 rot(float2 c, float a) {\n"
                + "    float s = sin(a);\n"
                + "    float cs = cos(a);\n"
                + "    return float2(cs * c.x - s * c.y, s * c.x + cs * c.y);\n"
                + "}\n"
                + "\n"
                + "float2 coverUV(float2 uv, float2 res, float2 img) {\n"
                + "    float rA = res.x / max(res.y, 1.0);\n"
                + "    float iA = img.x / max(img.y, 1.0);\n"
                + "    float2 s = float2(1.0);\n"
                + "    float ratio = rA / max(iA, 0.0001);\n"
                + "    if (ratio > 1.0) {\n"
                + "        s.y = 1.0 / ratio;\n"
                + "    } else {\n"
                + "        s.x = ratio;\n"
                + "    }\n"
                + "    return (uv - 0.5) * s + 0.5;\n"
                + "}\n"
                + "\n"
                + "half4 main(float2 fragCoord) {\n"
                + "    float2 vUv = fragCoord / max(uResolution, float2(1.0));\n"
                + "    float p = clamp(uProgress, 0.0, 1.0);\n"
                + "    float env = sin(p * PI);\n"
                + "\n"
                + "    float2 uv = vUv;\n"
                + "    uv += float2(sin(uTime * 0.25 + uv.y * 4.0), cos(uTime * 0.22 + uv.x * 4.0)) * uDrift * 0.008;\n"
                + "    uv = (uv - 0.5) * (1.0 - uDrift * 0.02 * sin(uTime * 0.4)) + 0.5;\n"
                + "\n"
                + "    float2 uvC = uv;\n"
                + "    float2 uvN = uv;\n"
                + "    float m = smoothstep(0.0, 1.0, p);\n"
                + "\n"
                + "    if (uReduce < 0.5) {\n"
                + "        if (uMode == 3) {\n"
                + "            float2 c = uv - 0.5;\n"
                + "            float r = length(c);\n"
                + "            float ang = env * uIntensity * 3.5 * (1.0 - r);\n"
                + "            uvC = rot(c, ang) + 0.5;\n"
                + "            uvN = rot(c, -ang) + 0.5;\n"
                + "            m = smoothstep(0.0, 1.0, p);\n"
                + "        } else if (uMode == 1) {\n"
                + "            float d = distance(uv, uPointer);\n"
                + "            float ring = p * 1.6;\n"
                + "            float wave = sin((d - ring) * 30.0) * env;\n"
                + "            float2 dir = normalize(uv - uPointer + 1e-4);\n"
                + "            float2 disp = dir * wave * uIntensity * 0.25;\n"
                + "            uvC = uv + disp;\n"
                + "            uvN = uv + disp * 0.6;\n"
                + "            m = 1.0 - smoothstep(ring - 0.03, ring + 0.03, d);\n"
                + "        } else if (uMode == 2) {\n"
                + "            float slices = 14.0;\n"
                + "            float row = floor(uv.y * slices);\n"
                + "            float rnd = hash11(row);\n"
                + "            float2 disp = float2((rnd - 0.5) * env * uIntensity * 0.6, 0.0);\n"
                + "            uvC = uv + disp;\n"
                + "            uvN = uv + disp;\n"
                + "            float localX = uDir > 0.0 ? uv.x : 1.0 - uv.x;\n"
                + "            float th = p * 1.5 - 0.25 + (rnd - 0.5) * 0.25;\n"
                + "            m = 1.0 - smoothstep(th - 0.06, th + 0.06, localX);\n"
                + "        } else {\n"
                + "            float nn = fbm(uv * uScale + uTime * 0.03);\n"
                + "            float warp = fbm(uv * uScale * 1.7 - uTime * 0.02);\n"
                + "            float2 g = float2(nn, warp) - 0.5;\n"
                + "            uvC = uv + g * uIntensity * 0.5 * p;\n"
                + "            uvN = uv - g * uIntensity * 0.5 * (1.0 - p);\n"
                + "            m = smoothstep(nn - 0.15, nn + 0.15, p);\n"
                + "        }\n"
                + "    }\n"
                + "\n"
                + "    float2 sC = coverUV(uvC, uResolution, uCurrentSize);\n"
                + "    float2 sN = coverUV(uvN, uResolution, uNextSize);\n"
                + "\n"
                + "    float ca = uReduce < 0.5 ? uAberration * env * 0.03 : 0.0;\n"
                + "\n"
                + "    float2 cR = clamp(sC + float2(ca, 0.0), float2(0.0), float2(1.0)) * uCurrentSize;\n"
                + "    float2 cG = clamp(sC, float2(0.0), float2(1.0)) * uCurrentSize;\n"
                + "    float2 cB = clamp(sC - float2(ca, 0.0), float2(0.0), float2(1.0)) * uCurrentSize;\n"
                + "    float3 colC = float3(tCurrent.eval(cR).r, tCurrent.eval(cG).g, tCurrent.eval(cB).b);\n"
                + "\n"
                + "    float2 nR = clamp(sN + float2(ca, 0.0), float2(0.0), float2(1.0)) * uNextSize;\n"
                + "    float2 nG = clamp(sN, float2(0.0), float2(1.0)) * uNextSize;\n"
                + "    float2 nB = clamp(sN - float2(ca, 0.0), float2(0.0), float2(1.0)) * uNextSize;\n"
                + "    float3 colN = float3(tNext.eval(nR).r, tNext.eval(nG).g, tNext.eval(nB).b);\n"
                + "\n"
                + "    float3 col = mix(colC, colN, m);\n"
                + "\n"
                + "    float vig = smoothstep(1.25, 0.25, length(uv - 0.5));\n"
                + "    col = mix(col, uOverlay, (1.0 - vig) * 0.14);\n"
                + "\n"
                + "    float topMask = smoothstep(0.0, 0.15, vUv.y);\n"
                + "    float botMask = smoothstep(0.0, 0.20, 1.0 - vUv.y);\n"
                + "    float edgeAlpha = mix(1.0, topMask * botMask, clamp(uFade, 0.0, 1.0));\n"
                + "    return half4(col * edgeAlpha, edgeAlpha);\n"
                + "}\n";

        private final Paint mMask = new Paint();
        private final Paint mShaderPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final Paint mFallbackPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final Matrix mFallbackMatrix = new Matrix();

        @Nullable private RuntimeShader mMorphShader;
        private boolean mShaderFailed;

        @Nullable private Bitmap mCurrentBitmap;
        @Nullable private Bitmap mNextBitmap;
        @Nullable private BitmapShader mCurrentShader;
        @Nullable private BitmapShader mNextShader;

        private float mProgress;
        private float mDir = 1f;
        private final int mMode = 0;
        private final float mIntensity = 0.55f;
        private final float mScale = 2.4f;
        private final float mAberration = 0.35f;
        private final float mDrift = 0.4f;
        private float mShaderTime;
        private long mLastDriftNs;
        private boolean mHostDriftActive;
        private float mPointerX = 0.5f;
        private float mPointerY = 0.5f;

        private boolean mDragging;
        private boolean mSwipeSettling;
        private boolean mSwipeCommitPending;
        private boolean mHasDistinctPreview;
        @Nullable private ValueAnimator mMorphAnim;

        public FadeImage(Context context, AttributeSet attrs) {
            super(context, attrs);
            mMask.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
        }

        /** Converts any incoming Drawable to an owned ARGB_8888 Bitmap (max 1024px longest side). */
        @Nullable
        static Bitmap toOwnedBitmap(@Nullable Drawable d) {
            if (d == null) return null;
            int w = d.getIntrinsicWidth();
            int h = d.getIntrinsicHeight();
            if (w <= 0 || h <= 0) return null;
            float s = Math.min(1f, 1024f / Math.max(w, h));
            int tw = Math.max(1, Math.round(w * s));
            int th = Math.max(1, Math.round(h * s));
            Bitmap copy = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(copy);
            Rect bounds = d.copyBounds();
            d.setBounds(0, 0, tw, th);
            d.draw(canvas);
            d.setBounds(bounds);
            return copy;
        }

        boolean hasCurrentBitmap() {
            return mCurrentBitmap != null;
        }

        @Nullable
        Bitmap getCurrentBitmap() {
            return mCurrentBitmap;
        }

        boolean isMorphingOrDragging() {
            return mDragging || mSwipeSettling || (mMorphAnim != null && mMorphAnim.isRunning());
        }

        void setDriftActive(boolean active) {
            if (mHostDriftActive == active) return;
            mHostDriftActive = active;
            if (!active && !isMorphingOrDragging()) {
                mLastDriftNs = 0L;
            } else if (isAttachedToWindow()) {
                postInvalidateOnAnimation();
            }
        }

        void setImmediateCover(Bitmap bmp) {
            cancelMorphAnim();
            mDragging = false;
            mSwipeSettling = false;
            mSwipeCommitPending = false;
            mHasDistinctPreview = false;
            mCurrentBitmap = bmp;
            mCurrentShader = new BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            mNextBitmap = bmp;
            mNextShader = mCurrentShader;
            mProgress = 0f;
            mDir = 1f;
            invalidate();
        }

        void morphTo(Bitmap nextBmp, float dir, @Nullable Runnable onEnd) {
            if (mCurrentBitmap == null) {
                setImmediateCover(nextBmp);
                if (onEnd != null) onEnd.run();
                return;
            }
            if (mMorphAnim != null && mMorphAnim.isRunning() && mNextBitmap != null && mProgress > 0.35f) {
                mCurrentBitmap = mNextBitmap;
                mCurrentShader = mNextShader;
            }
            cancelMorphAnim();
            mDragging = false;
            mSwipeSettling = false;
            mSwipeCommitPending = false;
            mHasDistinctPreview = false;
            mNextBitmap = nextBmp;
            mNextShader = new BitmapShader(nextBmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            mDir = dir;
            mPointerX = 0.5f;
            mPointerY = 0.5f;
            mProgress = 0f;

            boolean reduced = isReducedMotion(getContext());
            long duration = reduced ? 400L : 1100L;
            ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
            mMorphAnim = anim;
            anim.setDuration(duration);
            anim.setInterpolator(POWER2_IN_OUT);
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
                        if (onEnd != null) onEnd.run();
                    }
                }
            });
            anim.start();
            invalidate();
        }

        void beginSwipe() {
            if (mMorphAnim != null && mMorphAnim.isRunning() && mNextBitmap != null && mProgress > 0.35f) {
                commitNext();
            }
            cancelMorphAnim();
            mDragging = true;
            mSwipeSettling = false;
            mSwipeCommitPending = false;
            mHasDistinctPreview = false;
        }

        void updateSwipe(float progress, float dir, float px, float py, @Nullable Bitmap previewBmp) {
            mDir = dir;
            mPointerX = px;
            mPointerY = py;
            mProgress = Math.max(0f, Math.min(1f, progress));
            if (previewBmp != null && previewBmp != mNextBitmap) {
                mNextBitmap = previewBmp;
                mNextShader = new BitmapShader(previewBmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                mHasDistinctPreview = previewBmp != mCurrentBitmap;
            } else if (previewBmp == null && mCurrentBitmap != null && mNextBitmap != mCurrentBitmap) {
                mNextBitmap = mCurrentBitmap;
                mNextShader = mCurrentShader;
                mHasDistinctPreview = false;
            }
            invalidate();
        }

        void settleSwipe(boolean commit, @Nullable Runnable onEnd) {
            cancelMorphAnim();
            mDragging = false;
            mSwipeSettling = true;
            mSwipeCommitPending = commit;
            float target = commit ? 1f : 0f;
            ValueAnimator anim = ValueAnimator.ofFloat(mProgress, target);
            mMorphAnim = anim;
            anim.setDuration(500L);
            anim.setInterpolator(POWER2_OUT);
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
                    mSwipeSettling = false;
                    if (!mCancelled) {
                        if (commit) {
                            commitNext();
                        } else {
                            mProgress = 0f;
                            if (mCurrentBitmap != null) {
                                mNextBitmap = mCurrentBitmap;
                                mNextShader = mCurrentShader;
                            }
                            invalidate();
                        }
                        if (onEnd != null) onEnd.run();
                    }
                }
            });
            anim.start();
            invalidate();
        }

        boolean consumeSwipePending(Bitmap arrivingBmp) {
            if (!mSwipeCommitPending) return false;
            mSwipeCommitPending = false;
            if (mSwipeSettling) {
                mNextBitmap = arrivingBmp;
                mNextShader = new BitmapShader(arrivingBmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                mHasDistinctPreview = true;
                invalidate();
                return true;
            }
            if (!mHasDistinctPreview) {
                morphTo(arrivingBmp, mDir, null);
                return true;
            }
            setImmediateCover(arrivingBmp);
            return true;
        }

        private void commitNext() {
            if (mNextBitmap != null) {
                mCurrentBitmap = mNextBitmap;
                mCurrentShader = mNextShader != null ? mNextShader
                        : new BitmapShader(mNextBitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                mNextShader = mCurrentShader;
            }
            mProgress = 0f;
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
            mHostDriftActive = false;
            mDragging = false;
            mSwipeSettling = false;
            mLastDriftNs = 0L;
            super.onDetachedFromWindow();
        }

        private float mFade = 1f;

        /** 1: the foot fades out; 0: none (the cover landing on the pill as a plain tile). */
        void setFade(float fade) {
            if (fade == mFade) return;
            mFade = fade;
            mEdgedFade = -1f;
            shade(getWidth(), getHeight());
            invalidate();
        }

        @Override
        public void setImageDrawable(@Nullable android.graphics.drawable.Drawable drawable) {
            mEdgedFade = -1f;
            super.setImageDrawable(drawable);
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            mEdgedFade = -1f;
            shade(w, h);
        }

        private void shade(int w, int h) {
            if (h == 0) return;
            int[] alphas = {0xFF, 0xB3, 0x40, 0x00};
            int[] colors = new int[4];
            for (int i = 0; i < 4; i++) {
                colors[i] = Math.round(0xFF - (0xFF - alphas[i]) * mFade) << 24;
            }
            mMask.setShader(new LinearGradient(0, h * 0.55f, 0, h, colors,
                    new float[] {0f, 0.35f, 0.75f, 1f}, Shader.TileMode.CLAMP));
        }

        private boolean mFeather;
        private final Paint mEdge = new Paint();
        private final android.graphics.RectF mDrawn = new android.graphics.RectF();
        private final android.graphics.RectF mEdged = new android.graphics.RectF();
        private float mEdgedFade = -1f;
        private final Shader[] mEdges = new Shader[2];

        /** The music player's cover: top and bottom melt smoothly into the ambient backdrop. */
        void setFeather(boolean feather) {
            mFeather = feather;
            mEdge.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;

            boolean reduced = isReducedMotion(getContext());
            boolean shouldDrift = (mHostDriftActive || isMorphingOrDragging()) && !reduced && isShown();
            if (shouldDrift) {
                long now = System.nanoTime();
                if (mLastDriftNs != 0L) {
                    mShaderTime += Math.min(0.05f, Math.max(0f, (now - mLastDriftNs) / 1_000_000_000f));
                }
                mLastDriftNs = now;
            } else {
                mLastDriftNs = 0L;
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !mShaderFailed && mCurrentBitmap != null) {
                if (drawAgsl(canvas, w, h, reduced)) {
                    if (shouldDrift) postInvalidateOnAnimation();
                    return;
                }
            }

            int layer = canvas.saveLayer(0, 0, w, h, null);
            if (mCurrentBitmap != null) {
                drawFallbackCover(canvas, w, h);
            } else {
                super.onDraw(canvas);
            }
            if (mFeather && getDrawable() != null && mFade > 0f) feather(canvas);
            else canvas.drawRect(0, 0, w, h, mMask);
            canvas.restoreToCount(layer);

            if (shouldDrift) postInvalidateOnAnimation();
        }

        private boolean drawAgsl(Canvas canvas, int w, int h, boolean reduced) {
            try {
                if (mMorphShader == null) {
                    mMorphShader = new RuntimeShader(MORPH_AGSL);
                }
                Bitmap curBmp = mCurrentBitmap;
                Bitmap nextBmp = mNextBitmap != null ? mNextBitmap : curBmp;
                BitmapShader curShader = mCurrentShader;
                BitmapShader nextShader = mNextShader != null ? mNextShader : curShader;
                if (curBmp == null || curShader == null || nextBmp == null || nextShader == null) {
                    return false;
                }
                mMorphShader.setInputShader("tCurrent", curShader);
                mMorphShader.setInputShader("tNext", nextShader);
                mMorphShader.setFloatUniform("uResolution", (float) w, (float) h);
                mMorphShader.setFloatUniform("uCurrentSize", (float) curBmp.getWidth(), (float) curBmp.getHeight());
                mMorphShader.setFloatUniform("uNextSize", (float) nextBmp.getWidth(), (float) nextBmp.getHeight());
                mMorphShader.setFloatUniform("uProgress", mProgress);
                mMorphShader.setFloatUniform("uDir", mDir);
                mMorphShader.setIntUniform("uMode", mMode);
                mMorphShader.setFloatUniform("uIntensity", mIntensity);
                mMorphShader.setFloatUniform("uScale", mScale);
                mMorphShader.setFloatUniform("uAberration", mAberration);
                mMorphShader.setFloatUniform("uDrift", reduced ? 0f : mDrift);
                mMorphShader.setFloatUniform("uTime", mShaderTime);
                mMorphShader.setFloatUniform("uReduce", reduced ? 1f : 0f);
                mMorphShader.setFloatUniform("uPointer", mPointerX, mPointerY);
                mMorphShader.setFloatUniform("uOverlay", 0f, 0f, 0f);
                mMorphShader.setFloatUniform("uFade", mFeather ? mFade : 0f);
                mShaderPaint.setShader(mMorphShader);
                canvas.drawRect(0f, 0f, (float) w, (float) h, mShaderPaint);
                return true;
            } catch (RuntimeException e) {
                mShaderFailed = true;
                mMorphShader = null;
                return false;
            }
        }

        private void drawFallbackCover(Canvas canvas, int w, int h) {
            if (mCurrentBitmap != null) {
                drawCenterCropBitmap(canvas, mCurrentBitmap, w, h, 255);
            }
            if (mNextBitmap != null && mNextBitmap != mCurrentBitmap && mProgress > 0f) {
                float p = Math.max(0f, Math.min(1f, mProgress));
                float smooth = p * p * (3f - 2f * p);
                drawCenterCropBitmap(canvas, mNextBitmap, w, h, Math.round(255f * smooth));
            }
        }

        private void drawCenterCropBitmap(Canvas canvas, Bitmap bmp, int w, int h, int alpha) {
            int bw = bmp.getWidth();
            int bh = bmp.getHeight();
            if (bw <= 0 || bh <= 0 || alpha <= 0) return;
            float scale = Math.max((float) w / bw, (float) h / bh);
            float dx = (w - bw * scale) * 0.5f;
            float dy = (h - bh * scale) * 0.5f;
            mFallbackMatrix.reset();
            mFallbackMatrix.setScale(scale, scale);
            mFallbackMatrix.postTranslate(dx, dy);
            mFallbackPaint.setAlpha(alpha);
            canvas.drawBitmap(bmp, mFallbackMatrix, mFallbackPaint);
        }

        /** 8-stop cubic smoothstep dissolve over top 15% and bottom 20% (zero horizontal seam). */
        private void feather(Canvas canvas) {
            android.graphics.drawable.Drawable art = getDrawable();
            if (art == null) return;
            int iw = art.getIntrinsicWidth();
            int ih = art.getIntrinsicHeight();
            if (iw <= 0 || ih <= 0) {
                mDrawn.set(0, 0, getWidth(), getHeight());
            } else {
                mDrawn.set(0, 0, iw, ih);
                getImageMatrix().mapRect(mDrawn);
                mDrawn.offset(getPaddingLeft(), getPaddingTop());
                if (!mDrawn.intersect(0, 0, getWidth(), getHeight())) return;
            }
            if (!mDrawn.equals(mEdged) || mEdgedFade != mFade) {
                mEdged.set(mDrawn);
                mEdgedFade = mFade;
                int[] in = new int[SMOOTH_ALPHAS.length];
                for (int i = 0; i < SMOOTH_ALPHAS.length; i++) {
                    int a = Math.round(0xFF - (0xFF - SMOOTH_ALPHAS[i]) * mFade);
                    in[i] = a << 24;
                }
                float topFade = mDrawn.height() * 0.15f;
                float botFade = mDrawn.height() * 0.20f;
                mEdges[0] = new LinearGradient(0, mDrawn.top, 0, mDrawn.top + topFade, in, SMOOTH_STOPS, Shader.TileMode.CLAMP);
                mEdges[1] = new LinearGradient(0, mDrawn.bottom, 0, mDrawn.bottom - botFade, in, SMOOTH_STOPS, Shader.TileMode.CLAMP);
            }
            for (Shader edge : mEdges) {
                mEdge.setShader(edge);
                canvas.drawRect(0, 0, getWidth(), getHeight(), mEdge);
            }
        }
    }

    /**
     * The song's bar, glowing: a soft light along the played part (API 28+, where the blur draws
     * on the GPU) and MeeTube's progress glow at its head. Settings > Customization > Progress glow
     * turns both off, as it does every other bar's.
     */
    public static final class GlowSeek extends SeekBar {
        private final GlowProgressBar.Head mHead = new GlowProgressBar.Head();
        private final Paint mHalo = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mFill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float mDensity;
        public GlowSeek(Context context, AttributeSet attrs) {
            super(context, attrs);
            mDensity = getResources().getDisplayMetrics().density;
            mFill.setColor(0xF2FFFFFF);
            mHalo.setColor(0x73FFFFFF);
            mHalo.setMaskFilter(new BlurMaskFilter(7 * mDensity, BlurMaskFilter.Blur.NORMAL));
        }

        /** 0 at rest, 1 held: the played part swells and its glow grows under the finger, springing in. */
        private float mPop;
        @Nullable private android.animation.ValueAnimator mPopAnim;

        @Override
        public boolean onTouchEvent(android.view.MotionEvent event) {
            int action = event.getActionMasked();
            if (action == android.view.MotionEvent.ACTION_DOWN) {
                pop(1f, 420, new android.view.animation.OvershootInterpolator(3f));
                performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
            } else if (action == android.view.MotionEvent.ACTION_UP || action == android.view.MotionEvent.ACTION_CANCEL) {
                pop(0f, 320, com.newtube.mobile.ui.common.Motion.STANDARD);
            }
            return super.onTouchEvent(event);
        }

        private void pop(float to, long ms, android.animation.TimeInterpolator interpolator) {
            if (mPopAnim != null) mPopAnim.cancel();
            mPopAnim = android.animation.ValueAnimator.ofFloat(mPop, to).setDuration(ms);
            mPopAnim.setInterpolator(interpolator);
            mPopAnim.addUpdateListener(a -> {
                mPop = (float) a.getAnimatedValue();
                invalidate();
            });
            mPopAnim.start();
        }

        @Override
        protected synchronized void onDraw(Canvas canvas) {
            int range = getMax();
            int progress = getProgress();
            float half = 4 * mDensity * (1f + 0.6f * mPop); // the 8dp line (meetune_seek), fatter while held
            if (range > 0 && progress > 0 && GlowProgressBar.enabled(getContext())) {
                int left = getPaddingLeft();
                float x = left + (getWidth() - left - getPaddingRight()) * (float) progress / range;
                float cy = getHeight() / 2f;
                if (Build.VERSION.SDK_INT >= 28) {
                    canvas.drawRoundRect(left, cy - half, x, cy + half, half, half, mHalo);
                }
                if (progress < range) {
                    mHead.draw(getContext(), canvas, x, cy, 20 * mDensity * (1f + 0.5f * mPop), 0xFFFFFFFF);
                }
            }
            super.onDraw(canvas);
            if (range > 0 && progress > 0) {
                // The played part as a pill, round from the first second (meetune_seek leaves it clear).
                int left = getPaddingLeft();
                float x = left + (getWidth() - left - getPaddingRight()) * (float) progress / range;
                float cy = getHeight() / 2f;
                canvas.drawRoundRect(left, cy - half, Math.max(x, left + 2 * half), cy + half, half, half, mFill);
            }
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
