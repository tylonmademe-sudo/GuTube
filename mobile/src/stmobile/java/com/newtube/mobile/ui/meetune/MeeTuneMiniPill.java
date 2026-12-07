package com.newtube.mobile.ui.meetune;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.graphics.Outline;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.ViewTreeObserver;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.media3.common.Player;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.recyclerview.widget.RecyclerView;

import com.bumptech.glide.Glide;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.tv.R;
import com.newtube.mobile.ui.common.Haptics;
import com.newtube.mobile.ui.common.Motion;
import com.newtube.mobile.ui.common.YouTubeMode;
import com.newtube.mobile.ui.playback.MiniPlayerBridge;

import java.util.Objects;

/**
 * MeeTune's mini player: a song minimized from the music player docks as a glass pill (cover,
 * title, artist) instead of MeeTube's video card. It floats above the bar; scrolling
 * down folds the bar into the open tab's circle and Search's with the pill between them, and
 * scrolling up (or tapping the tab's circle) unfolds it. OG Mode's docked bar never folds.
 */
final class MeeTuneMiniPill {
    private final Activity mActivity;
    private final View mPill;
    private final View mTab;
    private final View mSearch;
    private final View mNavGlass;
    private final BottomNavigationView mNav;
    private final RecyclerView mList;
    private final ImageView mArt;
    private final TextView mTitle;
    private final TextView mArtist;
    @Nullable
    private final ImageView mPlay;
    private final KaraokeChip mKaraoke;
    private final ImageView mTabIcon;
    private final ImageView mSearchIcon;
    private final int mHomeTabId;
    private final Runnable mHomeAction;
    private final Runnable mSearchAction;
    private final int mListPad;
    private final int mDp;
    @Nullable
    private String mBoundVideoId;
    @Nullable
    private String mArtUrl;
    @Nullable
    private android.graphics.Bitmap mBoundBitmap;
    @Nullable
    private Boolean mShownPlaying;
    private float mFold; // 0 bar open, 1 folded
    private float mFoldTo;
    @Nullable
    private ValueAnimator mFolding;
    private int mScrolled;
    private boolean mFlight; // the music player is minimizing onto the pill
    @Nullable
    private ExoPlayer mObservedPlayer;
    private final Player.Listener mPlayerListener = new Player.Listener() {
        @Override
        public void onEvents(Player player, Player.Events events) {
            if (events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION,
                    Player.EVENT_PLAY_WHEN_READY_CHANGED,
                    Player.EVENT_PLAYBACK_STATE_CHANGED,
                    Player.EVENT_TIMELINE_CHANGED)) {
                refresh();
            }
        }
    };
    private final Runnable mSessionListener = this::refresh;

    MeeTuneMiniPill(Activity activity, View navGlass, BottomNavigationView nav, RecyclerView list,
            int homeTabId, Runnable home, Runnable search) {
        mActivity = activity;
        mNavGlass = navGlass;
        mNav = nav;
        mList = list;
        mHomeTabId = homeTabId;
        mHomeAction = home;
        mSearchAction = search;
        mPill = activity.findViewById(R.id.meetune_mini);
        mTab = activity.findViewById(R.id.meetune_mini_tab);
        mSearch = activity.findViewById(R.id.meetune_mini_search);
        mArt = activity.findViewById(R.id.meetune_mini_art);
        mTitle = activity.findViewById(R.id.meetune_mini_title);
        mArtist = activity.findViewById(R.id.meetune_mini_artist);
        mPlay = activity.findViewById(R.id.meetune_mini_play);
        mKaraoke = activity.findViewById(R.id.meetune_mini_karaoke);
        mTabIcon = activity.findViewById(R.id.meetune_mini_tab_icon);
        mSearchIcon = activity.findViewById(R.id.meetune_mini_search_icon);
        mListPad = list.getPaddingBottom();
        mDp = MeeTuneAdapter.dp(activity, 1);
        MeeTuneFonts.applyTree(mPill, R.id.meetune_mini_title);
        mKaraoke.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (mFoldTo > 0f && !chipFitsFolded()) fold(false);
        });
        mArt.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), 8 * mDp);
            }
        });
        mArt.setClipToOutline(true);

        if (mPlay != null) {
            mPlay.setOnClickListener(v -> {
                ExoPlayer player = MiniPlayerBridge.getLivePlayer();
                if (player == null) return;
                Haptics.click(v);
                boolean resume = !player.getPlayWhenReady();
                if (resume) {
                    com.newtube.mobile.ui.browse.HomePreview.muteActivePreview();
                }
                player.setPlayWhenReady(resume);
                syncPlayIcon(resume);
            });
        }
        mPill.setOnClickListener(v -> openFullPlayer());
        final int touchSlop = android.view.ViewConfiguration.get(activity).getScaledTouchSlop();
        mPill.setOnTouchListener(new View.OnTouchListener() {
            private float mDownX;
            private float mDownY;
            private boolean mDragging;

            @Override
            public boolean onTouch(View v, android.view.MotionEvent event) {
                switch (event.getActionMasked()) {
                    case android.view.MotionEvent.ACTION_DOWN:
                        mFlight = false;
                        mPill.animate().cancel();
                        mDownX = event.getRawX();
                        mDownY = event.getRawY();
                        mDragging = false;
                        v.setPressed(true);
                        return true;
                    case android.view.MotionEvent.ACTION_MOVE:
                        float dx = event.getRawX() - mDownX;
                        float dy = event.getRawY() - mDownY;
                        if (!mDragging && Math.abs(dx) > touchSlop && Math.abs(dx) > Math.abs(dy)) {
                            mDragging = true;
                            v.setPressed(false);
                            if (v.getParent() != null) {
                                v.getParent().requestDisallowInterceptTouchEvent(true);
                            }
                        }
                        if (mDragging) {
                            mPill.setTranslationX(dx * 0.65f);
                        }
                        return true;
                    case android.view.MotionEvent.ACTION_UP:
                        v.setPressed(false);
                        if (v.getParent() != null) {
                            v.getParent().requestDisallowInterceptTouchEvent(false);
                        }
                        if (mDragging) {
                            float dxUp = event.getRawX() - mDownX;
                            mPill.animate().translationX(0f).setDuration(180)
                                    .setInterpolator(Motion.EMPHASIZED_DECELERATE).start();
                            if (Math.abs(dxUp) >= Math.max(touchSlop * 2f, v.getWidth() * 0.18f)) {
                                Haptics.click(v);
                                if (dxUp < 0f) {
                                    MiniPlayerBridge.next();
                                } else {
                                    MiniPlayerBridge.previous();
                                }
                            }
                        } else {
                            v.performClick();
                        }
                        mDragging = false;
                        return true;
                    case android.view.MotionEvent.ACTION_CANCEL:
                        v.setPressed(false);
                        if (v.getParent() != null) {
                            v.getParent().requestDisallowInterceptTouchEvent(false);
                        }
                        if (mDragging) {
                            mPill.animate().translationX(0f).setDuration(180)
                                    .setInterpolator(Motion.EMPHASIZED_DECELERATE).start();
                        }
                        mDragging = false;
                        return true;
                    default:
                        return false;
                }
            }
        });
        mTab.setOnClickListener(v -> {
            Haptics.click(v);
            Motion.pop(v);
            boolean onHome = mNav.getSelectedItemId() == mHomeTabId;
            fold(false);
            if (!onHome) mHomeAction.run();
        });
        mSearch.setOnClickListener(v -> {
            Haptics.click(v);
            Motion.pop(v);
            fold(false);
            mSearchAction.run();
        });
        navGlass.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> v.post(this::place));
        list.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(RecyclerView view, int dx, int dy) {
                if (dy == 0) return;
                if (!view.canScrollVertically(-1)) {
                    fold(false);
                    return;
                }
                mScrolled = Integer.signum(dy) == Integer.signum(mScrolled) ? mScrolled + dy : dy;
                if (Math.abs(mScrolled) > 24 * mDp) fold(mScrolled > 0);
            }
        });
    }

    /** Shows the pill while a MeeTune song is the mini session; true when it does. */
    boolean sync() {
        return refresh();
    }

    void startListening() {
        MeeTune.addSessionListener(mSessionListener);
        bindPlayerListener(MiniPlayerBridge.getLivePlayer());
    }

    void stopListening() {
        MeeTune.removeSessionListener(mSessionListener);
        bindPlayerListener(null);
    }

    void release() {
        stopListening();
        if (mFolding != null) {
            mFolding.cancel();
            mFolding = null;
        }
        mPill.animate().cancel();
        MeeTune.setPill(null, null, null, null);
    }

    private final int[] mAtTmp = new int[2];
    private final int[] mNavAtTmp = new int[2];
    private final android.graphics.Rect mPillCoverRect = new android.graphics.Rect();
    private final android.graphics.Rect mPillTextRect = new android.graphics.Rect();
    private final android.graphics.Rect mPillBoundsRect = new android.graphics.Rect();

    private void bindPlayerListener(@Nullable ExoPlayer player) {
        if (mObservedPlayer == player) return;
        if (mObservedPlayer != null) {
            mObservedPlayer.removeListener(mPlayerListener);
        }
        mObservedPlayer = player;
        if (mObservedPlayer != null) {
            mObservedPlayer.addListener(mPlayerListener);
        }
    }

    /** A new page: the bar comes back. */
    void unfold() {
        fold(false);
    }

    /** The minimize handoff: runs {@code onDrawn} once the pill has been drawn (100 ms at most). */
    void whenDrawn(Runnable onDrawn) {
        ViewTreeObserver observer = mPill.getViewTreeObserver();
        class Gate implements ViewTreeObserver.OnDrawListener, Runnable {
            private boolean mDone;

            @Override
            public void onDraw() {
                mPill.post(this);
            }

            @Override
            public void run() {
                if (mDone) return;
                mDone = true;
                if (observer.isAlive()) observer.removeOnDrawListener(this);
                mPill.postOnAnimation(onDrawn);
            }
        }
        Gate gate = new Gate();
        observer.addOnDrawListener(gate);
        mPill.postDelayed(gate, 100);
        mPill.invalidate();
    }

    /**
     * The music player minimizing at {@code f}: the pill comes up after the finger (fades and rises
     * into place), its cover and name hidden while the player's own fly onto them ({@code carried}).
     * 0 ends it: back up, or the handoff done.
     */
    void fly(float f, @Nullable Video video, boolean playing, boolean carried) {
        if (f <= 0f || video == null) {
            land();
            refresh();
            return;
        }
        if (!mFlight) {
            mFlight = true;
            fill(video);
            syncPlayIcon(playing);
            if (mPill.getVisibility() != View.VISIBLE) {
                mPill.setTranslationX(0f);
                mPill.setVisibility(View.VISIBLE);
                place();
                padList();
            }
        }
        float shown = Math.max(0f, Math.min(1f, f));
        // Solidify the mini-pill early (or immediately on f=1f Back dismiss) so there is zero pop-in flicker.
        float handoff = !carried || shown >= 0.99f ? 1f : Math.max(0f, Math.min(1f, shown / 0.14f));
        float scale = !carried ? 1f : (0.94f + 0.06f * handoff);
        float width = mPill.getWidth() > 0 ? mPill.getWidth() : mNavGlass.getWidth();
        float height = mPill.getHeight() > 0 ? mPill.getHeight() : 56 * mDp;
        mPill.setPivotX(width * 0.5f);
        mPill.setPivotY(height * 0.5f);
        mPill.setScaleX(scale);
        mPill.setScaleY(scale);
        mPill.setTranslationY(0f);
        mPill.setAlpha(handoff);
        float own = carried ? MeeTune.handoff(shown) : 1f;
        mArt.setAlpha(own);
        ((View) mTitle.getParent()).setAlpha(own);
    }

    /** The flight is over: the pill's own cover and name take over from the player's. */
    void land() {
        if (!mFlight) return;
        mFlight = false;
        mPill.setAlpha(1f);
        mPill.setScaleX(1f);
        mPill.setScaleY(1f);
        mPill.setTranslationY(0f);
        mArt.setAlpha(1f);
        ((View) mTitle.getParent()).setAlpha(1f);
    }

    private void openFullPlayer() {
        mFlight = false;
        mPill.animate().cancel();
        if (!MiniPlayerBridge.ensureActiveForLiveMusic() && !MeeTune.isMusicSessionActive()) return;
        Haptics.click(mPill);
        Motion.nudge(mPill);
        MiniPlayerBridge.setMiniBounds(null); // the music player fades in, it doesn't grow from the pill
        MiniPlayerBridge.expand(mActivity);
    }

    private void syncPlayIcon(boolean playing) {
        if (mPlay == null) return;
        mPlay.setVisibility(View.VISIBLE);
        mPlay.setAlpha(1f);
        mPlay.setColorFilter(android.graphics.Color.WHITE);
        if (mShownPlaying == null || mShownPlaying != playing) {
            mShownPlaying = playing;
            mPlay.setImageResource(playing ? R.drawable.ic_meetune_pause : R.drawable.ic_meetune_play);
        }
    }

    private void fill(Video video) {
        mTitle.setText(video.title);
        mArtist.setText(video.author);
        android.graphics.Bitmap resolved = MeeTune.getResolvedCover(video.videoId);
        String art = MeeTune.artHighRes(video);
        boolean idChanged = !Objects.equals(video.videoId, mBoundVideoId);
        if (resolved != null && !resolved.isRecycled()) {
            if (idChanged || mBoundBitmap != resolved) {
                mBoundVideoId = video.videoId;
                mArtUrl = art;
                mBoundBitmap = resolved;
                Glide.with(mArt).clear(mArt);
                mArt.setImageBitmap(resolved);
            }
        } else if (idChanged || !Objects.equals(art, mArtUrl) || mBoundBitmap != null) {
            mBoundVideoId = video.videoId;
            mArtUrl = art;
            mBoundBitmap = null;
            Glide.with(mArt).clear(mArt);
            if (video.videoId != null) {
                String fallback = "https://i.ytimg.com/vi/" + video.videoId + "/hqdefault.jpg";
                Glide.with(mArt).load(art).error(Glide.with(mArt).load(fallback)).into(mArt);
            } else {
                Glide.with(mArt).load(art).into(mArt);
            }
        }
    }

    private boolean refresh() {
        if (mFlight) return true; // the player is landing here: fly() keeps the pill up
        ExoPlayer player = MiniPlayerBridge.getLivePlayer();
        Video video = MiniPlayerBridge.getLiveVideo();
        boolean music = video != null && player != null && !MiniPlayerBridge.isClosing()
                && (MeeTune.isMusicSessionActive() || MeeTune.isMusic(video))
                && MeeTune.musicPlayer(mActivity);
        if (!music) {
            bindPlayerListener(null);
            if (mPill.getVisibility() == View.VISIBLE) {
                fold(false);
                mPill.setVisibility(View.GONE);
                padList();
            }
            return false;
        }
        MiniPlayerBridge.ensureActiveForLiveMusic();
        bindPlayerListener(player);
        if (!MeeTune.isMusic(video)) {
            MeeTune.registerSessionTrack(mActivity, video);
        }
        fill(video);
        syncPlayIcon(player.getPlayWhenReady());
        MeeTune.remember(mActivity, video); // History, even when the song changed with the player minimized
        mPill.animate().cancel();
        mPill.setAlpha(1f);
        mPill.setScaleX(1f);
        mPill.setScaleY(1f);
        mPill.setTranslationX(0f);
        mPill.setTranslationY(0f);
        mArt.setAlpha(1f);
        ((View) mTitle.getParent()).setAlpha(1f);
        if (mPill.getVisibility() != View.VISIBLE) {
            mPill.setVisibility(View.VISIBLE); // no fade: the player's cover has just landed right here
            place();
            padList();
        }
        return true;
    }

    private void padList() {
        boolean above = mPill.getVisibility() == View.VISIBLE;
        mList.setPadding(mList.getPaddingLeft(), mList.getPaddingTop(), mList.getPaddingRight(),
                mListPad + (above ? 64 * mDp : 0));
    }

    private void fold(boolean fold) {
        if (fold && (YouTubeMode.isOn(mActivity) || !chipFitsFolded())) return;
        float to = fold ? 1f : 0f;
        if (mFolding != null && mFolding.isRunning()) {
            if (mFoldTo == to) return;
            mFolding.cancel();
        } else if (mFold == to) {
            return;
        }
        mFoldTo = to;
        mScrolled = 0;
        if (fold) {
            mTabIcon.setImageResource(R.drawable.ic_nav_home);
            mTab.setContentDescription(mActivity.getString(R.string.meetune_home));
            mSearchIcon.setImageResource(R.drawable.ic_mobile_search);
            mSearch.setContentDescription(mActivity.getString(R.string.meetune_search));
        }
        mFolding = ValueAnimator.ofFloat(mFold, to);
        mFolding.setDuration(380);
        mFolding.setInterpolator(Motion.STANDARD);
        mFolding.addUpdateListener(a -> {
            mFold = (float) a.getAnimatedValue();
            place();
        });
        mFolding.start();
    }

    private boolean chipFitsFolded() {
        if (mKaraoke.getVisibility() != View.VISIBLE) return true;
        // The folded pill sits between two 56dp circles with 8dp gaps. Its cover and
        // margins use 72dp; the artist can yield its space.
        int available = mNavGlass.getWidth() - 2 * 64 * mDp - MeeTuneAdapter.dp(mActivity, 72);
        return mKaraoke.contentWidth() + MeeTuneAdapter.dp(mActivity, 4) <= available;
    }

    /** Lays the pill, the bar and the two circles out for {@link #mFold}. */
    private void place() {
        View parent = (View) mNavGlass.getParent();
        if (mNavGlass.getHeight() == 0 || parent.getWidth() == 0) return;
        float f = mFold;
        int size = 56 * mDp;
        int gap = 8 * mDp;
        int left = mNavGlass.getLeft();
        int right = parent.getWidth() - mNavGlass.getRight();
        int navBottom = parent.getHeight() - mNavGlass.getBottom();
        int rowBottom = navBottom + (mNavGlass.getHeight() - size) / 2;
        int openBottom = navBottom + mNavGlass.getHeight() + gap;
        int pillMarginLeft = Math.round(left + (size + gap) * f);
        int pillMarginRight = Math.round(right + (size + gap) * f);
        margins(mPill, pillMarginLeft, pillMarginRight, Math.round(openBottom + (rowBottom - openBottom) * f));
        // Where the music player's cover and name land as it minimizes: this pill's, open bar or folded.
        parent.getLocationOnScreen(mAtTmp);
        int pillLeft = mAtTmp[0] + pillMarginLeft;
        int pillTop = mAtTmp[1] + parent.getHeight() - Math.round(openBottom + (rowBottom - openBottom) * f) - size;
        int pillWidth = parent.getWidth() - pillMarginLeft - pillMarginRight;
        int textRight = pillLeft + pillWidth - 14 * mDp;
        if (mPill.getVisibility() == View.VISIBLE) {
            mPillBoundsRect.set(pillLeft, pillTop, pillLeft + pillWidth, pillTop + size);
        } else {
            mNavGlass.getLocationOnScreen(mNavAtTmp);
            int restBottom = mNavAtTmp[1] - gap;
            mPillBoundsRect.set(mNavAtTmp[0], restBottom - size, mNavAtTmp[0] + mNavGlass.getWidth(), restBottom);
        }
        mPillCoverRect.set(pillLeft + 8 * mDp, pillTop + 8 * mDp, pillLeft + 48 * mDp, pillTop + 48 * mDp);
        mPillTextRect.set(pillLeft + 58 * mDp, pillTop, Math.max(pillLeft + 58 * mDp, textRight), pillTop + size);
        MeeTune.setPill(this, mPillCoverRect, mPillTextRect, mPillBoundsRect);

        // The bar splits into its two ends: each half shrinks, still glass, into a circle at its side
        // (the open tab's and Search's), the labels fading off as the icons come in.
        int navWidth = mNavGlass.getWidth();
        int navHeight = mNavGlass.getHeight();
        float open = 1f - f;
        int circleWidth = Math.round(size + (navWidth / 2f - size) * open);
        int circleHeight = Math.round(size + (navHeight - size) * open);
        int circleBottom = navBottom + (navHeight - circleHeight) / 2;
        size(mTab, circleWidth, circleHeight);
        size(mSearch, circleWidth, circleHeight);
        margins(mTab, left, 0, circleBottom);
        margins(mSearch, 0, right, circleBottom);
        float swap = Math.min(1f, f / 0.2f); // the bar hands over to its halves at once
        mNavGlass.setAlpha(1f - swap);
        mNavGlass.setVisibility(swap >= 1f ? View.INVISIBLE : View.VISIBLE);
        float icon = Math.max(0f, Math.min(1f, (f - 0.35f) / 0.5f));
        int dotVis = f > 0f ? View.VISIBLE : View.GONE;
        mTab.setAlpha(swap);
        mTab.setVisibility(dotVis);
        mSearch.setAlpha(swap);
        mSearch.setVisibility(dotVis);
        mTabIcon.setAlpha(icon);
        mSearchIcon.setAlpha(icon);
    }

    private static void size(View view, int width, int height) {
        ViewGroup.LayoutParams lp = view.getLayoutParams();
        if (lp.width != width || lp.height != height) {
            lp.width = width;
            lp.height = height;
            view.setLayoutParams(lp);
        }
    }

    private static void margins(View view, int left, int right, int bottom) {
        ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) view.getLayoutParams();
        if (lp.leftMargin != left || lp.rightMargin != right || lp.bottomMargin != bottom) {
            lp.leftMargin = left;
            lp.rightMargin = right;
            lp.bottomMargin = bottom;
            view.setLayoutParams(lp);
        }
    }
}
