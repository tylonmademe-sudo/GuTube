package com.newtube.mobile.ui.meetune;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.Menu;
import android.view.View;
import android.view.ViewGroup;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.ImageView;
import android.util.TypedValue;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.bumptech.glide.Glide;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.liskovsoft.smartyoutubetv2.common.app.views.ViewManager;
import com.liskovsoft.smartyoutubetv2.tv.R;
import com.newtube.mobile.ui.browse.GreetingOverlay;
import com.newtube.mobile.ui.common.Glass;
import com.newtube.mobile.ui.common.GlassNavBar;
import com.newtube.mobile.ui.common.Haptics;
import com.newtube.mobile.ui.common.MobileActivity;
import com.newtube.mobile.ui.playback.MiniPlayerBridge;
import com.newtube.mobile.ui.playback.MobileMiniPlayerController;
import com.newtube.mobile.ui.settings.MobileSettingsActivity;
import com.newtube.mobile.ui.settings.SettingsPages;
import com.newtube.mobile.ui.signin.MobileWebSignInActivity;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * MEETUNE: the music screen. Four tabs on MeeTube's glass bar (Home, Explore, Library, Search);
 * a card opens its album, playlist, artist or mood page over the tab, Back steps out again.
 * A song plays in MeeTube's player in its music look ({@link MeeTune#play}); minimized, it docks
 * here as the usual mini card.
 */
public class MeeTuneActivity extends MobileActivity implements MiniPlayerBridge.MiniHost, MeeTuneAdapter.Host {
    private static final int HOME = 0;
    private static final int EXPLORE = 1;
    private static final int LIBRARY = 2;
    private static final int SEARCH = 3;

    private static final int SORT_ADDED = 0;
    private static final int SORT_DEFAULT = 1;
    private static final int SORT_AZ = 2;
    private static final int SORT_ZA = 3;

    /** A page on the stack: what it loads and, once loaded, its rows and scroll. */
    static final class Page {
        final int tab;
        String title;
        String browseId;
        String params;
        /** The page's cover, for the blurred backdrop: the tapped card's, then the head's. */
        String art;
        List<MeeTuneAdapter.Row> rows;
        /** Its list's order (SORT_*) and the find box's words; the head's own queue before either. */
        int sort = SORT_DEFAULT;
        String find = "";
        List<MusicApi.Item> queue;
        android.os.Parcelable scroll;
        int generation;

        Page(int tab) {
            this.tab = tab;
        }
    }

    /** The network request may outlive the tab visit that started it; same-chip visits can adopt it. */
    static final class ChipRequest {
        int generation;
        int index;
        final long sessionGeneration;
        final String accountKey;

        ChipRequest(int generation, int index, long sessionGeneration, String accountKey) {
            this.generation = generation;
            this.index = index;
            this.sessionGeneration = sessionGeneration;
            this.accountKey = accountKey;
        }

        void adopt(int generation, int index) {
            this.generation = generation;
            this.index = index;
        }

        boolean isCurrent(int currentGeneration, int selectedIndex, long currentSessionGeneration,
                          String currentAccountKey) {
            return generation == currentGeneration
                    && index == selectedIndex
                    && sessionGeneration == currentSessionGeneration
                    && accountKey.equals(currentAccountKey);
        }
    }

    static boolean takeCurrentChipRequest(Map<String, ChipRequest> requests, String key,
                                          ChipRequest request, int generation, int selectedIndex,
                                          long sessionGeneration, String accountKey) {
        if (requests.get(key) != request) return false;
        requests.remove(key);
        return request.isCurrent(generation, selectedIndex, sessionGeneration, accountKey);
    }

    private final Page[] mTabs = {new Page(HOME), new Page(EXPLORE), new Page(LIBRARY), new Page(SEARCH)};
    private final Deque<Page> mStack = new ArrayDeque<>();
    private final Map<String, ChipRequest> mInFlightChips = new HashMap<>();
    private int mTab = HOME;
    private int mGeneration;
    private RecyclerView mList;
    private MeeTuneAdapter mAdapter;
    private View mProgress;
    private View mSkeleton;
    private String mActiveChipKey = "__ALL__";
    private String mActiveChipTitle = "All";
    private int mSkeletonShows;
    private View mMessage;
    private TextView mMessageText;
    private TextView mMessageAction;
    private TextView mTitle;
    private View mBack;
    private View mSearchGlass;
    private EditText mSearchField;
    private View mSettings;
    private ImageView mAccountAvatar;
    private View mSort;
    private View mTitleSpace;
    private GlassNavBar mNavBar;
    private BottomNavigationView mNav;
    private MobileMiniPlayerController mMiniPlayer;
    private MeeTuneMiniPill mPill;
    @Nullable
    private MusicHomeAmbientView mHomeAmbient;
    private float mHomeHeroBaseTop = -1f;
    private int mHomeLastScrollY = 0;

    private final ActivityResultLauncher<Intent> mSignIn = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(), result -> {
                AdaptiveSkeletonEngine.clearPageCache();
                resetHomeChipSelection();
                for (Page page : mTabs) page.rows = null;
                show(current(), true);
            });

    @Override
    protected void onCreate(@Nullable Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.activity_meetune);
        com.newtube.mobile.ui.common.Motion.frostIn(findViewById(android.R.id.content)); // comes in out of MeeTube's blur
        // The mini card reorders its last host through ViewManager; Back from here is MeeTube.
        ViewManager.instance(this).register(MeeTuneActivity.class, MeeTuneActivity.class,
                com.newtube.mobile.ui.browse.MobileBrowseActivity.class);
        registerBackHandler(this::back);

        mList = findViewById(R.id.meetune_list);
        mProgress = findViewById(R.id.meetune_progress);
        mSkeleton = findViewById(R.id.meetune_skeleton);
        mMessage = findViewById(R.id.meetune_message);
        mMessageText = findViewById(R.id.meetune_message_text);
        mMessageAction = findViewById(R.id.meetune_message_action);
        mTitle = findViewById(R.id.meetune_title);
        mBack = findViewById(R.id.meetune_back);
        mSearchGlass = findViewById(R.id.meetune_search_glass);
        mSearchField = findViewById(R.id.meetune_search_field);
        mSettings = findViewById(R.id.meetune_settings);
        mAccountAvatar = findViewById(R.id.meetune_account_avatar);
        mSort = findViewById(R.id.meetune_sort);
        mTitleSpace = findViewById(R.id.meetune_title_space);
        mNav = findViewById(R.id.meetune_nav);

        View source = findViewById(R.id.meetune_blur);
        mTopFrost = findViewById(R.id.meetune_top_frost);
        mTopChips = findViewById(R.id.meetune_top_chips);
        mChipBar = new com.newtube.mobile.ui.browse.ChipBar(mTopChips, findViewById(R.id.meetune_chip_expand));
        mYouTubeBar = com.newtube.mobile.ui.common.YouTubeMode.isOn(this);
        if (mYouTubeBar) setUpYouTubeTopBar(); // before the glass gets its source
        // Match GuTube's Liquid Glass setup on the bottom navigation bar and mini-pill pieces.
        View navGlass = findViewById(R.id.meetune_nav_glass);
        Glass.blur(navGlass, source);
        if (navGlass != null) {
            navGlass.bringToFront();
            if (mNav != null) {
                mNav.bringToFront();
            }
        }
        for (int id : new int[] {R.id.meetune_mini, R.id.meetune_mini_tab, R.id.meetune_mini_search}) {
            Glass.blur(findViewById(id), source);
        }
        for (int id : new int[] {R.id.meetune_back, R.id.meetune_search_glass, R.id.meetune_library_search,
                R.id.meetune_sort, R.id.meetune_gmie_pill}) {
            Glass.blur(findViewById(id), source);
        }
        View gmiePill = findViewById(R.id.meetune_gmie_pill);
        if (gmiePill != null) {
            gmiePill.setOnClickListener(v -> GmieControlCenterSheet.show(this, this::onGmieToggleChanged));
        }
        syncGmiePill();
        com.newtube.mobile.ui.common.GlassView topFrost = mTopFrost;
        topFrost.setBlur(24f);
        if (!mYouTubeBar) {
            topFrost.setTint(Glass.barTint(this)); // a dark (light theme: white) frost, not washed out
            Glass.blur(topFrost, source);
        } else {
            topFrost.setPlain();
        }

        mAdapter = new MeeTuneAdapter(this);
        mHomeAmbient = findViewById(R.id.meetune_home_ambient);
        mAdapter.setHeroAmbientListener((currentReflection, neighborReflection, blend, shiftPx, animateTransition) -> {
            if (mHomeAmbient == null) return;
            mHomeAmbient.setAmbientUpdate(currentReflection, neighborReflection, blend, shiftPx, animateTransition);
            if (canShowHomeAmbient()) {
                updateHomeAmbientGeometry();
                syncHomeAmbientScroll();
            }
        });
        mList.setLayoutManager(new LinearLayoutManager(this));
        mList.setAdapter(mAdapter);
        mList.addItemDecoration(mAdapter.dividers(this));
        mList.addOnChildAttachStateChangeListener(new RecyclerView.OnChildAttachStateChangeListener() {
            @Override
            public void onChildViewAttachedToWindow(View view) {
                if (view instanceof FlexCarouselView) {
                    view.post(() -> {
                        updateHomeAmbientGeometry();
                        syncHomeAmbientScroll();
                    });
                }
            }

            @Override
            public void onChildViewDetachedFromWindow(View view) {
            }
        });
        // Home's pull to refresh: a new Home from YouTube Music, spinner under the search bar.
        mSwipe = findViewById(R.id.meetune_swipe);
        blendIntoStatusBar(topFrost);
        mSwipe.setOnRefreshListener(() -> {
            com.newtube.mobile.ui.common.RefreshFeedback.play(mSwipe);
            if (current() == mTabs[HOME] && mHomeChip != 0) { // a picked chip (Romance...) refreshes itself, not All
                pickHomeChip(mHomeChip, true);
            } else if (current() == mTabs[HOME]) show(mTabs[HOME], true);
            else mSwipe.setRefreshing(false);
        });
        mList.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(RecyclerView view, int dx, int dy) {
                followBackdrop();
                syncTopFrost();
                syncHomeAmbientScroll();
                mChipBar.onScrolled(dy, !view.canScrollVertically(-1));
            }
        });
        // As MeeTube Home's: chips slide away on scroll down, and the frost's bottom follows them up.
        View topRow = findViewById(R.id.meetune_top);
        topFrost.getViewTreeObserver().addOnPreDrawListener(() -> {
            float bottom = topRow.getBottom();
            if (mTopChips.getVisibility() == View.VISIBLE) {
                bottom = Math.max(bottom, mTopChips.getTop() + mTopChips.getTranslationY()
                        + mTopChips.getHeight() * mTopChips.getAlpha());
            }
            // Only YouTube mode's flat bar follows them; the progressive frost stays put, as Search's
            // (sliding up, its dark top went under the status bar and the row kept only the faint tail).
            float slide = mYouTubeBar ? Math.min(0f, bottom - topFrost.getBottom()) : 0f;
            if (topFrost.getTranslationY() != slide) topFrost.setTranslationY(slide);
            return true;
        });
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            float blur = MeeTuneAdapter.dp(this, 40);
            findViewById(R.id.meetune_backdrop).setRenderEffect(
                    android.graphics.RenderEffect.createBlurEffect(blur, blur, android.graphics.Shader.TileMode.CLAMP));
        }

        mBack.setOnClickListener(v -> {
            Haptics.click(v);
            com.newtube.mobile.ui.common.Motion.pop(v);
            back();
        });
        View brand = findViewById(R.id.meetune_brand);
        ImageView brandMark = findViewById(R.id.meetune_brand_mark);
        com.newtube.mobile.ui.common.AppIcon.show(brandMark, true);
        brandMark.setImageTintList(null);
        ViewGroup.MarginLayoutParams brandMarkLp = (ViewGroup.MarginLayoutParams) brandMark.getLayoutParams();
        brandMarkLp.width = MeeTuneAdapter.dp(this, 29);
        brandMarkLp.height = MeeTuneAdapter.dp(this, 20);
        brandMarkLp.setMarginEnd(MeeTuneAdapter.dp(this, 5));
        brandMark.setLayoutParams(brandMarkLp);
        TextView brandName = findViewById(R.id.meetune_brand_name);
        brandName.setText(R.string.meetune_name);
        brandName.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        brandName.setTypeface(android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.BOLD));
        brandName.setLetterSpacing(-0.04f);
        brandName.setIncludeFontPadding(false);
        brandName.setTextColor(0xFFFFFFFF);
        brand.setOnClickListener(v -> { // Home's brand logo: back to GuTube
            Haptics.click(v);
            com.newtube.mobile.ui.common.Motion.nudge(v);
            MeeTune.leave(this);
        });
        // MEETUNE(greeting): holding the brand opens the music greeting, as on MeeTube.
        GreetingOverlay greeting = new GreetingOverlay(this, findViewById(R.id.mobile_greet_overlay),
                source, true, null);
        brand.setOnLongClickListener(v -> {
            greeting.show();
            return true;
        });
        mSort.setOnClickListener(v -> {
            Haptics.click(v);
            com.newtube.mobile.ui.common.Motion.pop(v);
            showSortMenu();
        });
        if (mSettings != null) {
            mSettings.setOnClickListener(null);
            mSettings.setClickable(false);
            mSettings.setFocusable(false);
            mSettings.setVisibility(View.GONE);
        }
        syncAccountAvatar();
        View clear = findViewById(R.id.meetune_search_clear);
        clear.setOnClickListener(v -> { // clear the query, keep typing, as MeeTube's Search
            mSearchField.setText(null);
            typeSearch();
        });
        mSuggestions = findViewById(R.id.meetune_suggestions);
        mTagAdapter = new com.newtube.mobile.ui.search.SearchTagAdapter(tag -> {
            mSearchField.setText(tag.tag);
            search(tag.tag);
        }, tag -> {
            MeeTuneSearchHistory.remove(this, tag.tag);
            mTagAdapter.removeTag(tag);
            if (mTagAdapter.getItemCount() == 0 && mSuggestSongs.getItemCount() == 0) {
                mSuggestions.setVisibility(View.GONE);
            }
            return true;
        }, tag -> { // the NW arrow: into the field to refine, as MeeTube's Search
            mSearchField.setText(tag.tag);
            mSearchField.setSelection(tag.tag.length());
        });
        mTagAdapter.setHistoryPredicate(tag -> MeeTuneSearchHistory.contains(this, tag));
        mSuggestSongs = new MeeTuneAdapter(this); // the songs, albums and artists YouTube Music suggests, under the words
        mSuggestions.setAdapter(new androidx.recyclerview.widget.ConcatAdapter(mTagAdapter, mSuggestSongs));
        // Tapping back into the field brings the suggestions back for its text (MeeTube's Search).
        mSearchField.setOnFocusChangeListener((v, focused) -> {
            if (focused) loadSuggestions();
        });
        mSearchField.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(android.text.Editable s) {
                clear.setVisibility(s.length() > 0 ? View.VISIBLE : View.GONE);
                // One suggest call per burst of keys; an emptied field shows recent searches at once.
                mSearchField.removeCallbacks(mSuggestReload);
                if (s.length() == 0) {
                    clearResults();
                    loadSuggestions();
                } else mSearchField.postDelayed(mSuggestReload, 200);
            }
        });
        mSearchField.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                search(v.getText().toString().trim());
                return true;
            }
            return false;
        });

        Menu menu = mNav.getMenu();
        menu.add(Menu.NONE, HOME, 0, R.string.meetune_home).setIcon(R.drawable.ic_nav_home);
        menu.add(Menu.NONE, EXPLORE, 1, R.string.meetune_explore).setIcon(R.drawable.ic_meetune_explore);
        menu.add(Menu.NONE, LIBRARY, 2, R.string.meetune_library).setIcon(R.drawable.ic_meetune_library);
        menu.add(Menu.NONE, SEARCH, 3, R.string.meetune_search).setIcon(R.drawable.ic_mobile_search);
        mNavBar = new GlassNavBar(this, findViewById(R.id.meetune_nav_glass), mNav,
                findViewById(R.id.meetune_nav_lens), new GlassNavBar.Listener() {
                    @Override
                    public void onChosen(int itemId) {
                        switchTab(itemId);
                    }

                    @Override
                    public void onReselected(int itemId) {
                        if (!mStack.isEmpty()) {
                            mStack.clear();
                            show(current(), false);
                        } else {
                            mList.smoothScrollToPosition(0);
                        }
                    }
                });
        // Match GuTube's bottom bar cleanly: disable Material's long-press tooltip popups and active indicator pill.
        mNav.setItemActiveIndicatorEnabled(false);
        mNav.post(() -> {
            for (int i = 0; i < mNav.getMenu().size(); i++) {
                View itemView = mNav.findViewById(mNav.getMenu().getItem(i).getItemId());
                if (itemView != null) {
                    androidx.appcompat.widget.TooltipCompat.setTooltipText(itemView, null);
                    itemView.setOnLongClickListener(v -> true);
                }
            }
            MeeTuneFonts.applyTree(mNav);
        });

        mMiniPlayer = new MobileMiniPlayerController(this);
        mPill = new MeeTuneMiniPill(this, findViewById(R.id.meetune_nav_glass), mNav, mList,
                HOME, () -> mNav.setSelectedItemId(HOME), () -> {
                    if (mTab == SEARCH && mStack.isEmpty()) {
                        mList.smoothScrollToPosition(0);
                        typeSearch();
                    } else {
                        mNav.setSelectedItemId(SEARCH);
                    }
                });
        MeeTuneFonts.applyTree(findViewById(android.R.id.content),
                R.id.meetune_brand_name, R.id.meetune_title, R.id.meetune_mini_title, R.id.meetune_shelf_title);
        // The card floats over the bar, not under it.
        View nav = findViewById(R.id.meetune_nav_glass);
        nav.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> placeMiniCard());

        show(current(), false);
        MeeTune.sHistoryChanged = mHistoryChanged;
        MeeTune.sHomeMore = mHomeMore;
        MeeTuneLibrary.sChanged = mLibraryChanged;
        MeeTune.addAccountListener(mAccountChanged);
        com.newtube.mobile.gmie.TasteLearningEngine tasteEngine =
                com.newtube.mobile.gmie.TasteLearningEngine.instance(this);
        mLastHandledTasteGen = tasteEngine.getTasteGeneration();
        tasteEngine.addTasteGenerationListener(mTasteChanged);
        refreshAdaptiveDiscoveryChipsAsync();
        sOpen = new java.lang.ref.WeakReference<>(this);
    }

    /** MeeTune's screen while it is open, so Convert to video can close it (Back then lands in MeeTube). */
    @Nullable
    private static java.lang.ref.WeakReference<MeeTuneActivity> sOpen;

    /** Closes MeeTune's screen under the player: the video converted to is MeeTube's now, and so is Back. */
    static void closeUnderPlayer() {
        MeeTuneActivity open = sOpen != null ? sOpen.get() : null;
        if (open == null || open.isFinishing() || open.isDestroyed()) return;
        // After the player is up, so MeeTube never flashes between them.
        open.getWindow().getDecorView().postDelayed(() -> {
            if (!open.isFinishing()) open.finish();
        }, 700);
    }

    private void placeMiniCard() {
        View card = findViewById(R.id.mobile_mini_player);
        if (card == null) return;
        ViewGroup.MarginLayoutParams params = (ViewGroup.MarginLayoutParams) card.getLayoutParams();
        int bottom = getMiniCardBottomOffsetPx();
        if (params.bottomMargin != bottom) {
            params.bottomMargin = bottom;
            card.setLayoutParams(params);
        }
    }

    /** A song's download was deleted: the Downloads page, when it shows, lists the rest. */
    /** A song just went into History: an open History page shows it, the Library's card counts it. */
    private final Runnable mHistoryChanged = () -> {
        Page page = current();
        if (page == null || isFinishing()) return;
        if (MeeTune.HISTORY.equals(page.browseId)) {
            load(page, true);
        } else if (page.tab == LIBRARY && mStack.isEmpty() && page.rows != null) {
            countLocalCards(page);
            mAdapter.notifyDataSetChanged();
        }
    };

    /** The phone library changed: an open phone playlist shows it, and the Library's row when it is on screen. */
    private final Runnable mLibraryChanged = () -> {
        Page page = current();
        if (page == null || isFinishing()) return;
        if (MeeTuneLibrary.isPlaylist(page.browseId) || (page.tab == LIBRARY && mStack.isEmpty())) load(page, true);
        else mTabs[LIBRARY].rows = null; // shown fresh next time
    };

    private final com.newtube.mobile.gmie.TasteLearningEngine.TasteGenerationListener mTasteChanged =
            this::handleTasteGenerationChanged;

    private void handleTasteGenerationChanged(long currentGen) {
        if (currentGen <= mLastHandledTasteGen) return;
        mLastHandledTasteGen = currentGen;
        AdaptiveSkeletonEngine.markAllStale();
        MeeTune.invalidateHomeCache();
        refreshAdaptiveDiscoveryChipsAsync();
        mTabs[HOME].rows = null;
        mTabs[EXPLORE].rows = null;
        if (isFinishing() || isDestroyed() || !mStack.isEmpty()) return;
        if (mTab == HOME) {
            if (mHomeChip == 0) {
                if (mSwipe == null || !mSwipe.isRefreshing()) {
                    show(mTabs[HOME], false);
                }
            } else {
                pickHomeChip(mHomeChip, true);
            }
        } else if (mTab == EXPLORE) {
            show(mTabs[EXPLORE], false);
        } else if (mTab == SEARCH && mSuggestions != null && mSuggestions.getVisibility() == View.VISIBLE) {
            loadSuggestions();
        }
    }

    private void syncGmiePill() {
        View gmiePill = findViewById(R.id.meetune_gmie_pill);
        View dot = findViewById(R.id.meetune_gmie_dot);
        boolean enabled = com.newtube.mobile.gmie.GmieObservability.isEnabled(this);
        if (dot != null) {
            android.graphics.drawable.GradientDrawable circle = new android.graphics.drawable.GradientDrawable();
            circle.setShape(android.graphics.drawable.GradientDrawable.OVAL);
            circle.setColor(enabled ? 0xFF4CAF50 : 0xFF7A818E);
            dot.setBackground(circle);
        }
        if (gmiePill != null) {
            gmiePill.setAlpha(enabled ? 1.0f : 0.6f);
        }
    }

    private void onGmieToggleChanged() {
        syncGmiePill();
        AdaptiveSkeletonEngine.clearPageCache();
        MeeTune.invalidateHomeCache();
        com.newtube.mobile.gmie.PersonalizedFeedRepository.instance(this).invalidateCache();
        refreshAdaptiveDiscoveryChipsAsync();
        Page cur = current();
        if (cur != null && mStack.isEmpty()) {
            show(cur, true);
        }
    }

    private void refreshAdaptiveDiscoveryChipsAsync() {
        android.content.Context app = getApplicationContext();
        if (!com.newtube.mobile.gmie.GmieObservability.isEnabled(app)) {
            if (!mCachedAdaptiveChips.isEmpty()) {
                mCachedAdaptiveChips.clear();
                if (mStack.isEmpty() && mTab == HOME && mHomeChipRow != null) {
                    homeChipRow();
                    syncTopChips();
                }
            }
            return;
        }
        MeeTune.WORKER.execute(() -> {
            try {
                com.newtube.mobile.gmie.TasteLearningEngine.instance(app).awaitPendingLearn(200L);
                String accountKey = com.newtube.mobile.gmie.MusicEventTracker.resolveAccountKey(app);
                android.database.sqlite.SQLiteDatabase db =
                        com.newtube.mobile.gmie.GmieDatabaseHelper.instance(app).getReadableDatabase();
                long nowMs = System.currentTimeMillis();
                com.newtube.mobile.gmie.UserTasteModel.ProfileSummary summary =
                        com.newtube.mobile.gmie.TasteProfileRepository.getProfileSummary(db, accountKey, 6, nowMs);
                com.newtube.mobile.gmie.SessionContextProvider.SessionContext session =
                        com.newtube.mobile.gmie.SessionContextProvider.getSessionContext(db, accountKey, nowMs);
                AdaptiveDiscoveryChips.ChipEvaluationResult eval =
                        AdaptiveDiscoveryChips.evaluateChips(summary, session, MeeTune.sHomeChips);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    boolean changed = mCachedAdaptiveChips.size() != eval.chips.size();
                    if (!changed) {
                        for (int i = 0; i < eval.chips.size(); i++) {
                            String a = mCachedAdaptiveChips.get(i).title;
                            String b = eval.chips.get(i).title;
                            if (!java.util.Objects.equals(a, b)) {
                                changed = true;
                                break;
                            }
                        }
                    }
                    mCachedAdaptiveChips.clear();
                    mCachedAdaptiveChips.addAll(eval.chips);
                    if (changed && mStack.isEmpty() && mTab == HOME && mHomeChipRow != null) {
                        homeChipRow();
                        syncTopChips();
                    }
                });
            } catch (Throwable ignored) {
            }
        });
    }

    private final Runnable mAccountChanged = this::onAccountChangedMain;

    private void onAccountChangedMain() {
        if (isFinishing() || isDestroyed()) return;
        AdaptiveSkeletonEngine.clearPageCache();
        mCachedAdaptiveChips.clear();
        mInFlightChips.clear();
        resetHomeChipSelection();
        for (Page tabPage : mTabs) tabPage.rows = null;
        syncAccountAvatar();
        refreshAdaptiveDiscoveryChipsAsync();
        Page cur = current();
        if (cur != null && mStack.isEmpty() && (cur.tab == HOME || cur.tab == LIBRARY)) {
            show(cur, true);
        }
    }

    private void syncAccountAvatar() {
        if (mSettings != null) {
            mSettings.setVisibility(View.GONE);
        }
        if (mAccountAvatar != null) {
            com.bumptech.glide.Glide.with(this).clear(mAccountAvatar);
            mAccountAvatar.setVisibility(View.GONE);
        }
    }

    /** A download moved on: an open Downloads page shows each song's progress and speed as it comes. */
    private final com.newtube.mobile.downloads.DownloadRegistry.Listener mDownloadProgress = () -> {
        Page page = current();
        if (page == null || page.rows == null || isFinishing() || !MeeTune.DOWNLOADS.equals(page.browseId)) return;
        for (MeeTuneAdapter.Row row : page.rows) {
            if (row.item == null || row.item.videoId == null) continue;
            com.newtube.mobile.downloads.DownloadItem download = MeeTune.songDownload(this, row.item.videoId);
            if (download != null) MeeTune.fillDownload(this, row.item, download);
        }
        mAdapter.notifyItemRangeChanged(0, mAdapter.getItemCount(), MeeTuneAdapter.PROGRESS);
    };

    void downloadsChanged() {
        Page page = current();
        if (page != null && MeeTune.DOWNLOADS.equals(page.browseId)) load(page, true);
    }

    private Page current() {
        return mStack.isEmpty() ? mTabs[mTab] : mStack.peek();
    }

    private void switchTab(int tab) {
        saveScroll();
        mStack.clear();
        boolean opening = tab == SEARCH && mTab != SEARCH;
        if (opening) {
            com.newtube.mobile.ui.search.SiriGlow.play(this); // MeeTube's Search glow, as its Search opens
        }
        mTab = tab;
        show(current(), false);
        if (opening) typeSearch(); // straight to typing: the keyboard and the suggestions come up
    }

    /** The search field focused with the keyboard up; its focus brings up the suggestions. */
    private void typeSearch() {
        mSearchField.requestFocus();
        mSearchField.post(() -> { // once the field shows (it was gone off Search)
            InputMethodManager input = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (input != null) input.showSoftInput(mSearchField, InputMethodManager.SHOW_IMPLICIT);
        });
    }

    private com.newtube.mobile.ui.common.HapticSwipeRefreshLayout mSwipe;
    private RecyclerView mSuggestions;
    private com.newtube.mobile.ui.search.SearchTagAdapter mTagAdapter;
    private MeeTuneAdapter mSuggestSongs;
    /** Suggestions arrive out of order on a slow network: only the newest request's show. */
    private int mSuggestGeneration;
    private final Runnable mSuggestReload = this::loadSuggestions;

    private void loadSuggestions() {
        String query = mSearchField.getText().toString().trim();
        int generation = ++mSuggestGeneration;
        MeeTune.run(this, () -> {
            MusicApi.Suggestions remote = null;
            if (!query.isEmpty()) {
                try {
                    remote = MusicApi.suggestions(this, query);
                } catch (Exception ignored) {
                }
            }
            List<String> remoteWords = remote != null ? remote.words : null;
            List<String> merged = MeeTuneSearchHistory.merge(this, remoteWords, query);
            MusicApi.Suggestions out = new MusicApi.Suggestions();
            out.words.addAll(merged);
            if (remote != null) {
                for (MusicApi.Item item : remote.songs.items) {
                    if (!MusicApi.isNonMusicItem(item)) {
                        out.songs.items.add(item);
                    }
                }
            }
            MeeTunePersonalization.personalizeSearchSuggestions(this, query, out);
            return out;
        }, (found, error) -> {
            if (generation != mSuggestGeneration) return;
            List<com.liskovsoft.smartyoutubetv2.common.app.models.search.vineyard.Tag> tags = new ArrayList<>();
            List<MusicApi.Shelf> songs = new ArrayList<>();
            if (found != null) {
                for (String text : found.words) tags.add(new com.liskovsoft.smartyoutubetv2.common.app.models.search.vineyard.Tag(text));
                if (!found.songs.items.isEmpty()) {
                    if (found.songs.title == null || found.songs.title.isEmpty()) {
                        found.songs.title = getString(R.string.meetune_suggestions_title);
                    }
                    songs.add(found.songs);
                }
            }
            mTagAdapter.setHistoryMode(query.isEmpty());
            mTagAdapter.setTags(tags);
            mSuggestSongs.setRows(MeeTuneAdapter.searchRows(songs));
            // Only while the field is typed in: a late answer never covers results searched since.
            boolean show = (!tags.isEmpty() || mSuggestSongs.getItemCount() > 0)
                    && mSearchField.hasFocus() && mSearchGlass.getVisibility() == View.VISIBLE;
            mSuggestions.setVisibility(show ? View.VISIBLE : View.GONE);
        });
    }

    /** The suggestions and the keyboard away: a search ran, Back, or another page. */
    private void closeSuggestions() {
        mSearchField.removeCallbacks(mSuggestReload);
        mSuggestGeneration++; // an answer on its way is moot now
        mSuggestions.setVisibility(View.GONE);
        hideKeyboard();
        mSearchField.clearFocus();
    }

    private void push(Page page) {
        saveScroll();
        mStack.push(page);
        show(page, false);
    }

    private void back() {
        if (mSuggestions.getVisibility() == View.VISIBLE) { // first Back puts the suggestions away
            closeSuggestions();
        } else if (!mStack.isEmpty()) {
            mStack.pop();
            show(current(), false);
        } else if (mTab != HOME) {
            mNavBar.select(HOME);
            switchTab(HOME);
        } else {
            // Back out of Home leaves the app with the song playing; only the brand pill goes to MeeTube.
            moveTaskToBack(true);
        }
    }

    private void saveScroll() {
        Page page = current();
        if (mList.getLayoutManager() != null) page.scroll = mList.getLayoutManager().onSaveInstanceState();
    }

    // ----------------------------------------------------------------------------- pages

    private void show(Page page, boolean reload) {
        if (mPill != null) mPill.unfold(); // a new page: the bar comes back
        boolean pushed = !mStack.isEmpty();
        mSwipe.setEnabled(!pushed && page.tab == HOME); // only Home pulls to refresh
        if (!reload) mSwipe.setRefreshing(false);
        boolean search = !pushed && page.tab == SEARCH;
        mBack.setVisibility(pushed ? View.VISIBLE : View.GONE);
        mSearchGlass.setVisibility(search ? View.VISIBLE : View.GONE);
        boolean brand = !pushed && page.tab == HOME;
        findViewById(R.id.meetune_brand).setVisibility(brand ? View.VISIBLE : View.GONE);
        if (brand) showBrand();
        syncMeeTubeHint(brand);
        mTitle.setVisibility(search || brand ? View.GONE : View.VISIBLE);
        boolean library = !pushed && page.tab == LIBRARY;
        View librarySearch = librarySearch();
        if (!library && librarySearch.hasFocus()) hideKeyboard(librarySearch);
        librarySearch.setVisibility(library ? View.VISIBLE : View.GONE);
        mTitleSpace.setVisibility(search || library ? View.GONE : View.VISIBLE);
        View gmiePill = findViewById(R.id.meetune_gmie_pill);
        if (gmiePill != null) {
            gmiePill.setVisibility(search ? View.GONE : View.VISIBLE);
        }
        mTitle.setText(pushed ? (page.title != null ? page.title : "") : getString(tabTitle(page.tab)));
        if (mSettings != null) {
            mSettings.setVisibility(View.GONE);
        }
        mSort.setVisibility(View.GONE); // until a list that sorts has loaded
        if (!search) closeSuggestions();
        showBackdrop(pushed ? page.art : null); // up while the page loads too
        if (mHomeAmbient != null && (pushed || page.tab != HOME || !isHomeAmbientAllowed())) {
            mHomeAmbient.cancelFadeAnimation();
            mHomeAmbient.setVisibility(View.GONE);
        }
        syncTopChips();

        if (!pushed && page.tab == HOME && mHomeChip > 0 && (reload || mLoadedHomeChip != mHomeChip || !hasContentRows(page.rows))) {
            page.rows = null;
            pickHomeChip(mHomeChip, reload);
            return;
        }

        if (MeeTune.HISTORY.equals(page.browseId)) reload = true; // the songs played since it was last open
        if (page.rows != null && !reload && page.tab == LIBRARY && !pushed) countLocalCards(page);
        if (page.rows != null && !reload) {
            render(page);
            return;
        }
        if (search) {
            if (page.rows == null) {
                mAdapter.setRows(new ArrayList<>());
                message(getString(R.string.meetune_search_empty), null, null);
            } else {
                render(page);
            }
            return;
        }
        load(page, reload);
    }

    private static int tabTitle(int tab) {
        switch (tab) {
            case EXPLORE: return R.string.meetune_explore;
            case LIBRARY: return R.string.meetune_library;
            case SEARCH: return R.string.meetune_search;
            default: return R.string.meetune_name;
        }
    }

    private void load(Page page, boolean force) {
        int generation = ++mGeneration;
        page.generation = generation;
        mAdapter.setRows(new ArrayList<>());
        mMessage.setVisibility(View.GONE);
        boolean pushed = !mStack.isEmpty();
        int tab = page.tab;
        MeeTune.Result<List<MeeTuneAdapter.Row>> done = (rows, error) -> {
            if (generation != mGeneration) return; // the page was left before it loaded
            setLoadingVisible(false);
            mSwipe.setRefreshing(false);
            if (rows == null) {
                message(getString(R.string.meetune_error), getString(R.string.meetune_retry),
                        retryAction(page, this::showRetryPage));
                return;
            }
            page.rows = rows;
            MeeTuneAdapter.Row head = head(rows);
            if (head != null && head.item != null && !MeeTune.signedIn(this)) {
                head.item.saved = MeeTuneLibrary.isSaved(this, page.browseId); // its Add is the phone's
            }
            render(page);
        };
        if (!pushed && tab == HOME) { // usually loaded before MeeTune opened: no spinner at all
            resetHomeChipSelection();
            mActiveChipKey = "__ALL__";
            mActiveChipTitle = getString(R.string.meetune_filter_all);
            mAdapter.setSchemaChipKey(mActiveChipKey);
            boolean[] landed = {false};
            MeeTune.home(this, force, rows -> {
                landed[0] = true;
                if (generation != mGeneration || mHomeChip != 0) return;
                mLoadedHomeChip = 0;
                if (rows != null && !rows.isEmpty()) AdaptiveSkeletonEngine.putCachedPage("__ALL__", rows);
                done.done(withChips(rows), null);
            });
            if (!landed[0] && !mSwipe.isRefreshing()) {
                showAdaptiveSkeleton(mActiveChipKey, mActiveChipTitle);
            }
            return;
        }
        mAdapter.setSchemaChipKey(null);
        showAdaptiveSkeleton(page.browseId != null ? page.browseId : ("TAB_" + tab), page.title);
        MeeTune.run(this, () -> {
            if (pushed && MeeTune.HISTORY.equals(page.browseId)) {
                return MeeTuneAdapter.rows(MeeTuneAccountBridge.mergedHistory(this), true, false);
            }
            if (pushed && MeeTune.DOWNLOADS.equals(page.browseId)) {
                return MeeTuneAdapter.rows(MeeTune.downloads(this), true, false);
            }
            if (pushed && MeeTuneLibrary.isPlaylist(page.browseId)) {
                return MeeTuneAdapter.rows(MeeTuneLibrary.songs(this, page.browseId), true, false);
            }
            if (pushed && MeeTune.CACHED.equals(page.browseId)) {
                return MeeTuneAdapter.rows(MeeTuneSongCache.songs(this), true, false);
            }
            if (pushed) {
                return MeeTuneAdapter.rows(MeeTuneAccountBridge.browseFallback(this, page.browseId, page.params), true, false);
            }
            if (tab == EXPLORE) {
                List<MusicApi.Shelf> shelves = MusicApi.browse(this, "FEmusic_explore", null);
                MeeTunePersonalization.personalizeExploreShelves(this, shelves);
                return MeeTuneAdapter.rows(shelves, false, false);
            }
            return grid(MeeTuneAdapter.rows(library(), false, false));
        }, done);
    }

    static Runnable retryAction(Page page, Consumer<Page> retry) {
        return () -> retry.accept(page);
    }

    private void showRetryPage(Page page) {
        show(page, true);
    }

    /** The Library's card rows as grids: every card on screen, three a row. */
    private static List<MeeTuneAdapter.Row> grid(List<MeeTuneAdapter.Row> rows) {
        for (MeeTuneAdapter.Row row : rows) {
            if (row.type == MeeTuneAdapter.CAROUSEL && row.style == MeeTuneAdapter.TILE) row.style = MeeTuneAdapter.GRID;
        }
        return rows;
    }

    /** The Library from memory: its Downloads and History cards still count what is on the phone now. */
    private void countLocalCards(Page page) {
        for (MeeTuneAdapter.Row row : page.rows) {
            if (row.shelf == null) continue;
            for (MusicApi.Item item : row.shelf.items) {
                if (MeeTune.HISTORY.equals(item.browseId)) {
                    List<MusicApi.Shelf> played = MeeTune.history(this);
                    int n = played.isEmpty() ? 0 : played.get(0).items.size();
                    item.subtitle = getResources().getQuantityString(R.plurals.meetune_history_count, n, n);
                } else if (MeeTune.DOWNLOADS.equals(item.browseId)) {
                    List<MusicApi.Shelf> saved = MeeTune.downloads(this);
                    int n = saved.isEmpty() ? 0 : saved.get(0).items.size();
                    item.subtitle = getResources().getQuantityString(R.plurals.meetune_download_count, n, n);
                } else if (MeeTune.CACHED.equals(item.browseId)) {
                    item.subtitle = getString(R.string.meetune_cached_summary);
                }
            }
        }
    }

    private List<MusicApi.Shelf> library() throws Exception {
        List<MusicApi.Shelf> shelves = new ArrayList<>();
        boolean account = MeeTune.signedIn(this);
        try {
            if (MusicApi.hasWebSession(this)) {
                shelves = MusicApi.browse(this, "FEmusic_library_landing", null);
            } else if (account) {
                shelves = MeeTuneAccountBridge.libraryShelves(this);
            }
        } catch (Exception e) { // a weak spot: the cards on this phone still show, Cached songs among them
            shelves = new ArrayList<>();
        }
        MusicApi.Shelf phone = MeeTuneLibrary.shelf(this); // no account needed
        MusicApi.Shelf top = new MusicApi.Shelf();
        MusicApi.Item downloads = new MusicApi.Item(); // the songs downloaded from MeeTune, on this phone
        downloads.kind = MusicApi.CARD;
        downloads.title = getString(R.string.meetune_downloads);
        downloads.browseId = MeeTune.DOWNLOADS;
        downloads.icon = R.drawable.ic_watch_download;
        List<MusicApi.Shelf> saved = MeeTune.downloads(this);
        int count = saved.isEmpty() ? 0 : saved.get(0).items.size();
        downloads.subtitle = getResources().getQuantityString(R.plurals.meetune_download_count, count, count);
        MusicApi.Item history = new MusicApi.Item(); // the songs played in MeeTune, never MeeTube's History
        history.kind = MusicApi.CARD;
        history.title = getString(R.string.meetune_history);
        history.browseId = MeeTune.HISTORY;
        history.icon = R.drawable.ic_mobile_history;
        List<MusicApi.Shelf> played = MeeTune.history(this);
        int plays = played.isEmpty() ? 0 : played.get(0).items.size();
        history.subtitle = getResources().getQuantityString(R.plurals.meetune_history_count, plays, plays);
        MusicApi.Item cached = new MusicApi.Item(); // the songs whole in the cache: they play with no network
        cached.kind = MusicApi.CARD;
        cached.title = getString(R.string.meetune_cached);
        cached.browseId = MeeTune.CACHED;
        cached.icon = R.drawable.ic_settings_storage;
        cached.subtitle = getString(R.string.meetune_cached_summary);
        MusicApi.Shelf liked = null; // YouTube Music lists its own Liked Music now: no second one
        for (MusicApi.Shelf shelf : shelves) {
            for (MusicApi.Item item : shelf.items) if ("VLLM".equals(item.browseId)) liked = shelf;
        }
        if (liked != null) { // Downloads and History first in Liked Music's row, cards like it
            liked.items.add(0, cached);
            liked.items.add(0, history);
            liked.items.add(0, downloads);
            shelves.add(shelves.indexOf(liked) + 1, phone);
            return shelves;
        }
        top.items.add(downloads);
        top.items.add(history);
        top.items.add(cached);
        if (account) {
            MusicApi.Item item = new MusicApi.Item();
            item.kind = MusicApi.CARD;
            item.title = getString(R.string.meetune_liked);
            item.browseId = "VLLM";
            top.items.add(item);
        }
        shelves.add(0, phone);
        shelves.add(0, top);
        return shelves;
    }

    private void search(String query) {
        if (query.isEmpty()) return;
        mQuery = query;
        mFilter = 0;
        if (mFilters != null) mFilters.setSelected(0);
        runSearch(query);
    }

    /** An emptied field: the old results go (and a search on its way with them), Search is blank again. */
    private void clearResults() {
        if (mQuery == null) return;
        mQuery = null;
        mGeneration++;
        Page page = mTabs[SEARCH];
        page.rows = null;
        page.scroll = null;
        if (current() == page) {
            setLoadingVisible(false);
            show(page, false);
        }
    }

    @Nullable
    private String mQuery;
    /** Search's chip: an index of {@link MusicApi#FILTERS}. */
    private int mFilter;
    @Nullable
    private com.newtube.mobile.ui.common.GlassChipTrack mFilters;
    @Nullable
    private View mFilterRow;

    /** Home's picked top chip: 0 is All (YouTube Music's own Home), then {@link MeeTune#sHomeChips} + 1. */
    private int mHomeChip;
    private int mLoadedHomeChip = -1;
    @Nullable
    private com.newtube.mobile.ui.common.UnifiedPillNavView mHomeChips;
    @Nullable
    private View mHomeChipRow;

    private void resetHomeChipSelection() {
        mHomeChip = 0;
        mLoadedHomeChip = -1;
        if (mHomeChips != null) {
            mHomeChips.setSelectedIndex(0, true);
        }
    }

    /** Issue #304: Home's rows under its chips (All, Podcasts, Relax, Feel good...), when it has any. */
    @Nullable
    private List<MeeTuneAdapter.Row> withChips(@Nullable List<MeeTuneAdapter.Row> rows) {
        if (rows == null) return null;
        if (rows.isEmpty()) return new ArrayList<>();
        if (MeeTune.sHomeChips.isEmpty()) return new ArrayList<>(rows);
        List<MeeTuneAdapter.Row> out = new ArrayList<>();
        out.add(chipSpace());
        out.addAll(rows);
        return out;
    }

    private static boolean hasContentRows(@Nullable List<MeeTuneAdapter.Row> rows) {
        if (rows == null || rows.isEmpty()) return false;
        for (MeeTuneAdapter.Row row : rows) {
            if (row.type != MeeTuneAdapter.VIEW) return true;
        }
        return false;
    }

    /** The chips' height: 4dp over them, 44dp of chips, 8dp under. */
    private static final int CHIPS_DP = 56;

    /**
     * The chips stay pinned under the top row (syncTopChips); the list opens with their height of space,
     * so the first shelf starts under them. Labelling them here keeps them in step with the rows.
     */
    private MeeTuneAdapter.Row chipSpace() {
        homeChipRow();
        syncTopChips();
        View space = new View(this);
        space.setLayoutParams(new android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                MeeTuneAdapter.dp(this, CHIPS_DP)));
        return MeeTuneAdapter.viewRow(space);
    }

    private final List<MusicApi.Item> mEffectiveHomeChips = new ArrayList<>();
    private final List<MusicApi.Item> mCachedAdaptiveChips = new ArrayList<>();

    /** Returns null when an existing request was adopted by this page visit. */
    @Nullable
    static ChipRequest startOrAdoptChipRequest(Map<String, ChipRequest> requests, String key,
                                                int generation, int index,
                                                long sessionGeneration, String accountKey) {
        ChipRequest existing = requests.get(key);
        if (existing != null && existing.sessionGeneration == sessionGeneration
                && existing.accountKey.equals(accountKey)) {
            existing.adopt(generation, index);
            return null;
        }
        ChipRequest request = new ChipRequest(generation, index, sessionGeneration, accountKey);
        requests.put(key, request);
        return request;
    }

    private boolean finishChipRequest(String key, ChipRequest request,
                                      com.newtube.mobile.ui.signin.UniversalSessionManager sessionManager) {
        return takeCurrentChipRequest(mInFlightChips, key, request, mGeneration, mHomeChip,
                sessionManager.getSessionGeneration(), accountKey());
    }

    private View homeChipRow() {
        mEffectiveHomeChips.clear();
        mEffectiveHomeChips.addAll(MeeTune.sHomeChips);
        if (!mCachedAdaptiveChips.isEmpty()) {
            mEffectiveHomeChips.addAll(mCachedAdaptiveChips);
        }
        List<String> labels = new ArrayList<>();
        labels.add(getString(R.string.meetune_filter_all));
        for (MusicApi.Item chip : mEffectiveHomeChips) labels.add(chip.title);
        if (mHomeChipRow == null) {
            android.widget.HorizontalScrollView scroll = new android.widget.HorizontalScrollView(this);
            scroll.setHorizontalScrollBarEnabled(false);
            scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
            scroll.setClipToPadding(false);
            scroll.setClipChildren(false);
            scroll.setPadding(MeeTuneAdapter.dp(this, 14), MeeTuneAdapter.dp(this, 4), MeeTuneAdapter.dp(this, 14),
                    MeeTuneAdapter.dp(this, 8));
            mHomeChips = new com.newtube.mobile.ui.common.UnifiedPillNavView(this);
            mHomeChips.setFixedMode(false);
            mHomeChips.setTypeface(MeeTuneFonts.sansMedium(this));
            mHomeChips.setHorizontalScrollView(scroll);
            mHomeChips.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                @Override
                public void onViewAttachedToWindow(View v) {
                    if (mHomeChips != null) {
                        mHomeChips.setSelectedIndex(mHomeChip, true);
                    }
                }

                @Override
                public void onViewDetachedFromWindow(View v) {
                }
            });
            mHomeChips.setOnTabSelectedListener((index, reselected) -> {
                if (!reselected) pickHomeChip(index);
            });
            scroll.addView(mHomeChips, new android.widget.FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, MeeTuneAdapter.dp(this, 44)));
            mHomeChipRow = scroll;
            mTopChips.addView(scroll, new android.widget.FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        mHomeChips.setLabels(labels, mHomeChip);
        mHomeChips.setSelectedIndex(mHomeChip, true);
        return mHomeChipRow;
    }

    private void pickHomeChip(int index) {
        pickHomeChip(index, mSwipe != null && mSwipe.isRefreshing());
    }

    private void pickHomeChip(int index, boolean forceRefresh) {
        if (index < 0 || index > mEffectiveHomeChips.size()) return;
        if (!forceRefresh && index == mHomeChip && mLoadedHomeChip == index && hasContentRows(mTabs[HOME].rows)) return;
        Haptics.click(mHomeChips);
        mHomeChip = index;
        if (mHomeChips != null && mHomeChips.getSelectedIndex() != index) {
            mHomeChips.setSelectedIndex(index, true);
        }
        Page page = mTabs[HOME];
        int generation = ++mGeneration;
        page.generation = generation;
        page.scroll = null;

        MusicApi.Item chip = (index > 0 && index - 1 < mEffectiveHomeChips.size())
                ? mEffectiveHomeChips.get(index - 1) : null;
        mActiveChipKey = AdaptiveSkeletonEngine.keyForChip(chip);
        mActiveChipTitle = chip != null && chip.title != null
                ? chip.title : getString(R.string.meetune_filter_all);
        mAdapter.setSchemaChipKey(mActiveChipKey);

        if (com.liskovsoft.smartyoutubetv2.tv.BuildConfig.DEBUG) {
            android.util.Log.d("MeeTune_Mood", "pickHomeChip index=" + index
                    + " key=" + mActiveChipKey + " force=" + forceRefresh);
        }

        final com.newtube.mobile.ui.signin.UniversalSessionManager sessionManager =
                com.newtube.mobile.ui.signin.UniversalSessionManager.instance(this);
        final long reqSessionGen = sessionManager.getSessionGeneration();
        final String accountKey = accountKey();
        long currentTasteGen = com.newtube.mobile.gmie.TasteLearningEngine.instance(this).getTasteGeneration();
        AdaptiveSkeletonEngine.CacheEntry entry =
                AdaptiveSkeletonEngine.getCachedEntry(accountKey, "HOME", mActiveChipKey, "");
        List<MeeTuneAdapter.Row> cached = entry != null ? entry.rows : null;
        if ((cached == null || cached.isEmpty()) && index == 0) {
            List<MeeTuneAdapter.Row> home = MeeTune.peekHome();
            if (home != null && !home.isEmpty()) {
                AdaptiveSkeletonEngine.putCachedEntry(accountKey, "HOME", mActiveChipKey, "", home, currentTasteGen);
                cached = home;
            }
        }

        // Stale-while-revalidate: render usable cached rows immediately without showing a grey skeleton.
        if (cached != null && !cached.isEmpty()) {
            mLoadedHomeChip = index;
            mMessage.setVisibility(View.GONE);
            setLoadingVisible(false);
            if (mSwipe != null) mSwipe.setRefreshing(false);
            page.rows = withChips(cached);
            if (current() == page) render(page);
            boolean fresh = AdaptiveSkeletonEngine.isEntryFresh(entry, currentTasteGen, 180_000L);
            if (!forceRefresh && fresh) {
                return;
            }
            String inFlightKey = accountKey + "|HOME|" + mActiveChipKey;
            ChipRequest request = startOrAdoptChipRequest(
                    mInFlightChips, inFlightKey, generation, index, reqSessionGen, accountKey);
            if (request == null) return;
            String refreshKey = mActiveChipKey;
            if (index == 0) {
                MeeTune.home(this, true, freshRows -> {
                    if (!finishChipRequest(inFlightKey, request, sessionManager)) return;
                    if (freshRows != null && !freshRows.isEmpty()) {
                        long genAfter = com.newtube.mobile.gmie.TasteLearningEngine.instance(this).getTasteGeneration();
                        AdaptiveSkeletonEngine.putCachedEntry(accountKey, "HOME", refreshKey, "", freshRows, genAfter);
                    }
                    if (request.generation != mGeneration || mHomeChip != request.index
                            || freshRows == null || freshRows.isEmpty()) return;
                    mLoadedHomeChip = request.index;
                    page.rows = withChips(freshRows);
                    if (current() == page) render(page);
                });
            } else if (chip != null && chip.params != null) {
                String params = chip.params;
                String chipTitle = chip.title;
                boolean isAdaptive = AdaptiveDiscoveryChips.isAdaptiveChip(chip);
                MeeTune.run(this, () -> isAdaptive
                        ? MeeTune.adaptiveChip(this, chipTitle, params)
                        : MeeTune.homeChip(this, chipTitle, params), (freshRows, err) -> {
                    if (!finishChipRequest(inFlightKey, request, sessionManager)) return;
                    if (freshRows != null && !freshRows.isEmpty()) {
                        long genAfter = com.newtube.mobile.gmie.TasteLearningEngine.instance(this).getTasteGeneration();
                        AdaptiveSkeletonEngine.putCachedEntry(accountKey, "HOME", refreshKey, "", freshRows, genAfter);
                    }
                    if (request.generation != mGeneration || mHomeChip != request.index
                            || freshRows == null || freshRows.isEmpty()) return;
                    mLoadedHomeChip = request.index;
                    page.rows = withChips(freshRows);
                    if (current() == page) render(page);
                });
            }
            return;
        }

        // Prevent stale rows from the prior chip/All from appearing if user leaves and returns.
        page.rows = null;
        mLoadedHomeChip = -1;

        if (index == 0) { // All: YouTube Music's own Home again, as loaded
            load(page, forceRefresh);
            return;
        }
        String inFlightKey = accountKey + "|HOME|" + mActiveChipKey;
        List<MeeTuneAdapter.Row> waiting = new ArrayList<>();
        waiting.add(chipSpace()); // the chips stay while it loads
        mAdapter.setRows(waiting);
        mMessage.setVisibility(View.GONE);
        showAdaptiveSkeleton(mActiveChipKey, mActiveChipTitle);
        String fetchKey = mActiveChipKey;
        String params = chip != null ? chip.params : null;
        String chipTitle = chip != null ? chip.title : null;
        boolean isAdaptive = AdaptiveDiscoveryChips.isAdaptiveChip(chip);
        ChipRequest request = startOrAdoptChipRequest(
                mInFlightChips, inFlightKey, generation, index, reqSessionGen, accountKey);
        if (request == null) return;
        MeeTune.run(this, () -> isAdaptive
                ? MeeTune.adaptiveChip(this, chipTitle, params)
                : MeeTune.homeChip(this, chipTitle, params), (rows, error) -> {
            if (!finishChipRequest(inFlightKey, request, sessionManager)) return;
            if (rows != null && !rows.isEmpty()) {
                long genAfter = com.newtube.mobile.gmie.TasteLearningEngine.instance(this).getTasteGeneration();
                AdaptiveSkeletonEngine.putCachedEntry(accountKey, "HOME", fetchKey, "", rows, genAfter);
            }
            if (request.generation != mGeneration || mHomeChip != request.index) return;
            setLoadingVisible(false);
            if (mSwipe != null) mSwipe.setRefreshing(false);
            if (rows == null) {
                hideHomeAmbientForSkeleton();
                message(getString(R.string.meetune_error), getString(R.string.meetune_retry),
                        () -> pickHomeChip(request.index, true));
                return;
            }
            mLoadedHomeChip = request.index;
            page.rows = withChips(rows);
            if (current() == page) render(page);
        });
    }

    /** Home's later shelves, as they land: under the ones shown, while Home shows All. */
    private final java.util.function.Consumer<List<MeeTuneAdapter.Row>> mHomeMore = rows -> {
        Page page = mTabs[HOME];
        if (mHomeChip != 0 || page.rows == null) return;
        page.rows.addAll(rows);
        AdaptiveSkeletonEngine.putCachedPage("__ALL__", MeeTune.peekHome());
        if (current() == page) mAdapter.append(rows);
    };

    private static final int[] SEARCH_CHIP_FILTERS = {0, 1, 3, 4, 5};

    /** All, Songs, Albums, Artists, Playlists: music-only search chips (Videos excluded). */
    private View filterRow() {
        if (mFilterRow == null) {
            android.widget.FrameLayout frame = new android.widget.FrameLayout(this);
            frame.setPadding(MeeTuneAdapter.dp(this, 14), MeeTuneAdapter.dp(this, 4), MeeTuneAdapter.dp(this, 14),
                    MeeTuneAdapter.dp(this, 8));
            frame.setClipToPadding(false); // the track swells as the pill runs: never cut flat
            mFilters = new com.newtube.mobile.ui.common.GlassChipTrack(this);
            mFilters.setGlassSource(null);
            mFilters.setChips(java.util.Arrays.asList(getString(R.string.meetune_filter_all),
                    getString(R.string.meetune_filter_songs),
                    getString(R.string.meetune_filter_albums), getString(R.string.meetune_filter_artists),
                    getString(R.string.meetune_filter_playlists)));
            mFilters.setSelected(mFilter);
            // Re-sync selected pill cleanly if re-attached without resetting selection to -1.
            mFilters.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                @Override
                public void onViewAttachedToWindow(View v) {
                    if (mFilters.getSelectedIndex() != mFilter) {
                        mFilters.setSelected(mFilter);
                    }
                }

                @Override
                public void onViewDetachedFromWindow(View v) {
                }
            });
            mFilters.setOnPicked(index -> {
                if (index == mFilter || mQuery == null) return;
                Haptics.click(mFilters);
                mFilter = index;
                runSearch(mQuery);
            });
            frame.addView(mFilters, new android.widget.FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, MeeTuneAdapter.dp(this, 44)));
            mFilterRow = frame;
        }
        return mFilterRow;
    }

    private void runSearch(String query) {
        String trimmed = query != null ? query.trim() : "";
        if (!trimmed.isEmpty()) {
            MeeTuneSearchHistory.add(this, trimmed);
            if (com.liskovsoft.smartyoutubetv2.tv.BuildConfig.DEBUG) {
                android.util.Log.d("MeeTune_Search", "runSearch filter=" + mFilter
                        + " label=" + searchFilterLabel(mFilter));
            }
            com.newtube.mobile.gmie.MusicEventTracker.instance(this)
                    .recordSearchSubmitted(trimmed, mFilter, searchFilterLabel(mFilter));
        }
        closeSuggestions();
        Page page = mTabs[SEARCH];
        int generation = ++mGeneration;
        View filter = filterRow();
        List<MeeTuneAdapter.Row> waiting = new ArrayList<>();
        waiting.add(MeeTuneAdapter.viewRow(filter)); // the chips stay while it loads
        if (mAdapter.hasHeadView(filter)) {
            mAdapter.setTail(waiting);
        } else {
            mAdapter.setRows(waiting);
        }
        mMessage.setVisibility(View.GONE);
        if (mSkeleton instanceof ViewGroup) ((ViewGroup) mSkeleton).removeAllViews();
        if (mSkeleton != null) {
            mSkeleton.animate().cancel();
            mSkeleton.setVisibility(View.GONE);
        }
        mProgress.setVisibility(View.VISIBLE);
        int filterIndex = (mFilter >= 0 && mFilter < SEARCH_CHIP_FILTERS.length) ? SEARCH_CHIP_FILTERS[mFilter] : 0;
        String filterParam = MusicApi.FILTERS[filterIndex];
        MeeTune.run(this, () -> {
            List<MusicApi.Shelf> shelves = MusicApi.search(this, query, filterParam);
            MeeTunePersonalization.personalizeSearchShelves(this, query, shelves);
            return MeeTuneAdapter.searchRows(shelves);
        }, (rows, error) -> {
            if (generation != mGeneration) return;
            setLoadingVisible(false);
            if (rows == null) {
                message(getString(R.string.meetune_error), getString(R.string.meetune_retry), () -> runSearch(query));
                return;
            }
            if (!rows.isEmpty()) com.newtube.mobile.ui.common.Haptics.loaded(mList);
            rows.add(0, MeeTuneAdapter.viewRow(filter));
            page.rows = rows;
            page.scroll = null;
            if (current() == page) renderSearchResults(page, filter);
        });
    }

    private void renderSearchResults(Page page, View filter) {
        if (mAdapter.hasHeadView(filter)) {
            mAdapter.setTail(shown(page));
            setLoadingVisible(false);
            mSort.setVisibility(View.GONE);
            if (page.rows.isEmpty()) {
                message(getString(R.string.meetune_empty), null, null);
            } else {
                mMessage.setVisibility(View.GONE);
            }
            mList.scrollToPosition(0);
            if (mFilters != null && mFilters.getSelectedIndex() != mFilter) {
                mFilters.setSelected(mFilter);
            }
            return;
        }
        render(page);
    }

    private void showBackdrop(@Nullable String art) {
        ImageView backdrop = findViewById(R.id.meetune_backdrop);
        if (art == null) {
            backdrop.setVisibility(View.GONE);
            Glide.with(backdrop).clear(backdrop);
            return;
        }
        backdrop.setVisibility(View.VISIBLE);
        backdrop.setTranslationY(0f);
        // A small copy scaled up is already soft; Android 12+ blurs it properly on top.
        Glide.with(backdrop).load(art).override(120).into(backdrop);
    }

    /** The backdrop rides with the page's head; gone once the head scrolls away. */
    private void followBackdrop() {
        View backdrop = findViewById(R.id.meetune_backdrop);
        if (backdrop.getVisibility() != View.VISIBLE) return;
        View first = mList.getLayoutManager() != null ? mList.getLayoutManager().findViewByPosition(0) : null;
        backdrop.setTranslationY(first != null ? first.getTop() - mList.getPaddingTop() : -backdrop.getHeight());
    }

    private boolean isHomeAmbientAllowed() {
        return mHomeAmbient != null
                && mTab == HOME
                && mStack.isEmpty()
                && !com.newtube.mobile.ui.common.ThemeMode.isLight(this)
                && !com.newtube.mobile.ui.common.BatterySaver.lite();
    }

    private boolean canShowHomeAmbient() {
        return isHomeAmbientAllowed() && mAdapter != null && mAdapter.hasHeroCarousel();
    }

    @Nullable
    private FlexCarouselView findVisibleHeroCarousel() {
        if (mList == null) return null;
        for (int i = 0; i < mList.getChildCount(); i++) {
            View child = mList.getChildAt(i);
            if (child instanceof FlexCarouselView) {
                return (FlexCarouselView) child;
            }
        }
        return null;
    }

    private int computeHomeScrollY() {
        RecyclerView.LayoutManager lm = mList != null ? mList.getLayoutManager() : null;
        if (lm == null) return 0;
        View v0 = lm.findViewByPosition(0);
        if (v0 != null) {
            mHomeLastScrollY = Math.max(0, mList.getPaddingTop() - v0.getTop());
            return mHomeLastScrollY;
        }
        FlexCarouselView hero = findVisibleHeroCarousel();
        if (hero != null) {
            if (mHomeHeroBaseTop >= 0f) {
                mHomeLastScrollY = Math.max(0, Math.round(mHomeHeroBaseTop - hero.getTop()));
            } else {
                mHomeLastScrollY = Math.max(0, mList.computeVerticalScrollOffset());
            }
            return mHomeLastScrollY;
        }
        int pastFade = MeeTuneAdapter.dp(this, 300);
        mHomeLastScrollY = Math.max(mHomeLastScrollY, pastFade);
        return mHomeLastScrollY;
    }

    private void updateHomeAmbientGeometry() {
        if (mHomeAmbient == null) return;
        FlexCarouselView hero = findVisibleHeroCarousel();
        if (hero != null && hero.getHeight() > 0) {
            int scrollY = computeHomeScrollY();
            float baseHeroTop = mHomeHeroBaseTop >= 0f ? mHomeHeroBaseTop : (hero.getTop() + scrollY);
            if (mList != null && mList.getLayoutManager() != null
                    && mList.getLayoutManager().findViewByPosition(0) != null) {
                baseHeroTop = hero.getTop() + scrollY;
                mHomeHeroBaseTop = baseHeroTop;
            }
            float cardCenterY = baseHeroTop + hero.getCardCenterOffsetY();
            float cardHeight = hero.getCardHeightPx();
            float fadeEndY = baseHeroTop + hero.getCaptionBottomOffsetY() + MeeTuneAdapter.dp(this, 18);
            int bottomMargin = hero.getLayoutParams() instanceof ViewGroup.MarginLayoutParams
                    ? ((ViewGroup.MarginLayoutParams) hero.getLayoutParams()).bottomMargin : 0;
            float nextShelfTop = baseHeroTop + hero.getHeight() + bottomMargin;
            float maxNextShelfFade = nextShelfTop + MeeTuneAdapter.dp(this, 20);
            if (maxNextShelfFade > cardCenterY + cardHeight * 0.5f + MeeTuneAdapter.dp(this, 24)) {
                fadeEndY = Math.min(fadeEndY, maxNextShelfFade);
            }
            mHomeAmbient.setHeroBounds(cardCenterY, cardHeight, fadeEndY);
        } else {
            int chips = (mStack.isEmpty() && mTab == HOME && !MeeTune.sHomeChips.isEmpty() && mHomeChipRow != null)
                    ? MeeTuneAdapter.dp(this, CHIPS_DP) : 0;
            int screenW = getResources().getDisplayMetrics().widthPixels;
            int stageH = Math.min(
                    Math.round(screenW * FlexCarouselView.STAGE_WIDTH_RATIO),
                    MeeTuneAdapter.dp(this, FlexCarouselView.STAGE_MAX_HEIGHT_DP));
            float topBase = mListBase + mStatusTop + chips + MeeTuneAdapter.dp(this, 60) - Math.round(stageH * 0.13f);
            float cardHeight = stageH * FlexCarouselView.CARD_HEIGHT_FRAC;
            float cardCenterY = topBase + stageH * FlexCarouselView.HOME_Y_FRAC;
            float fadeEndY = cardCenterY + cardHeight * 0.5f + MeeTuneAdapter.dp(this, 56);
            mHomeAmbient.setHeroBounds(cardCenterY, cardHeight, fadeEndY);
        }
    }

    private void syncHomeAmbientScroll() {
        if (mHomeAmbient == null) return;
        if (!canShowHomeAmbient()) {
            if (!isHomeAmbientAllowed() && mHomeAmbient.getVisibility() != View.GONE) {
                mHomeAmbient.cancelFadeAnimation();
                mHomeAmbient.setVisibility(View.GONE);
            }
            return;
        }
        int scrollY = computeHomeScrollY();
        float parallax = -scrollY * 0.55f;
        if (mHomeAmbient.getTranslationY() != parallax) {
            mHomeAmbient.setTranslationY(parallax);
        }
        float fadeDist = Math.max(1f, (float) MeeTuneAdapter.dp(this, 260));
        float scrollAlpha = Math.max(0f, Math.min(1f, 1f - scrollY / fadeDist));
        mHomeAmbient.setScrollAlpha(scrollAlpha);
        if (scrollAlpha <= 0.004f) {
            if (mHomeAmbient.getVisibility() == View.VISIBLE) {
                mHomeAmbient.setVisibility(View.INVISIBLE);
            }
        } else {
            if (mHomeAmbient.getVisibility() != View.VISIBLE) {
                mHomeAmbient.setVisibility(View.VISIBLE);
            }
        }
    }

    private void syncHomeAmbientAfterRender() {
        if (mHomeAmbient == null) return;
        if (!isHomeAmbientAllowed()) {
            mHomeAmbient.cancelFadeAnimation();
            mHomeAmbient.setVisibility(View.GONE);
            return;
        }
        if (mAdapter != null && mAdapter.hasHeroCarousel()) {
            mHomeAmbient.cancelFadeAnimation();
            mHomeAmbient.setChipAlpha(1f);
            updateHomeAmbientGeometry();
            syncHomeAmbientScroll();
            mList.post(() -> {
                updateHomeAmbientGeometry();
                syncHomeAmbientScroll();
            });
        } else {
            mHomeAmbient.fadeOutAndHide(250L, null);
        }
    }

    private void render(Page page) {
        setLoadingVisible(false);
        if (mList != null) {
            com.newtube.mobile.ui.common.Motion.frostIn(mList); // pages come in out of blur, as MeeTube's
        }
        for (MeeTuneAdapter.Row row : page.rows) { // the head's cover is the big one
            if (row.type == MeeTuneAdapter.HEADER && row.item.art != null && !row.item.art.equals(page.art)) {
                page.art = row.item.art;
                showBackdrop(page.art);
                break;
            }
        }
        mAdapter.setSchemaChipKey(mTab == HOME && mStack.isEmpty() ? mActiveChipKey : null);
        mAdapter.setRows(shown(page));
        mHomeHeroBaseTop = -1f;
        mHomeLastScrollY = 0;
        boolean list = trackRun(page.rows)[1] - trackRun(page.rows)[0] > 1 && head(page.rows) != null;
        mSort.setVisibility(list ? View.VISIBLE : View.GONE);
        if (!hasContentRows(page.rows)) {
            if (mTab == HOME && mStack.isEmpty() && mHomeChip > 0) {
                int retryChip = mHomeChip;
                message(getString(R.string.meetune_empty), getString(R.string.meetune_retry),
                        () -> pickHomeChip(retryChip, true));
            } else {
                message(getString(R.string.meetune_empty), null, null);
            }
        } else {
            mMessage.setVisibility(View.GONE);
        }
        if (page.scroll != null && mList.getLayoutManager() != null) {
            mList.getLayoutManager().onRestoreInstanceState(page.scroll);
        } else {
            mList.scrollToPosition(0);
        }
        mList.post(this::followBackdrop); // a page come back to mid-scroll
        syncHomeAmbientAfterRender();
    }

    // ----------------------------------------------------------------------------- a list's order

    @Nullable
    private static MeeTuneAdapter.Row head(List<MeeTuneAdapter.Row> rows) {
        return !rows.isEmpty() && rows.get(0).type == MeeTuneAdapter.HEADER ? rows.get(0) : null;
    }

    /** The page's track list: its first run of song rows, [start, end). */
    private static int[] trackRun(List<MeeTuneAdapter.Row> rows) {
        int start = -1;
        int end = -1;
        for (int i = 0; i < rows.size(); i++) {
            if (rows.get(i).type == MeeTuneAdapter.SONG) {
                if (start < 0) start = i;
                end = i + 1;
            } else if (start >= 0) {
                break;
            }
        }
        return new int[] {start, end};
    }

    private View mLibrarySearch;

    /** The Library's search field, beside its heading in the top row: typing narrows the cards (find). */
    private View librarySearch() {
        if (mLibrarySearch == null) {
            mLibrarySearch = findViewById(R.id.meetune_library_search);
            android.widget.EditText field = mLibrarySearch.findViewById(R.id.meetune_library_search_field);
            field.setOnEditorActionListener((v, action, event) -> {
                hideKeyboard(v); // Search on the keyboard: the cards are already narrowed
                return true;
            });
            field.addTextChangedListener(new android.text.TextWatcher() {
                @Override
                public void beforeTextChanged(CharSequence s, int start, int count, int after) {
                }

                @Override
                public void onTextChanged(CharSequence s, int start, int before, int count) {
                }

                @Override
                public void afterTextChanged(android.text.Editable s) {
                    if (current() == mTabs[LIBRARY]) find(s.toString());
                }
            });
        }
        return mLibrarySearch;
    }

    /** The Library as shown: with words in its search, only the cards whose name has them, and their titles. */
    private static List<MeeTuneAdapter.Row> libraryShown(Page page) {
        String find = page.find.trim().toLowerCase(java.util.Locale.ROOT);
        if (find.isEmpty()) return page.rows;
        List<MeeTuneAdapter.Row> out = new ArrayList<>();
        MeeTuneAdapter.Row title = null;
        for (MeeTuneAdapter.Row row : page.rows) {
            if (row.type == MeeTuneAdapter.TITLE) {
                title = row; // shown only if its cards have a match
            } else if (row.type == MeeTuneAdapter.CAROUSEL && row.shelf != null) {
                MusicApi.Shelf hits = new MusicApi.Shelf();
                hits.title = row.shelf.title;
                for (MusicApi.Item item : row.shelf.items) {
                    if (MeeTuneLibrary.NEW.equals(item.browseId) || !has(item.title, find)) continue;
                    hits.items.add(item);
                }
                if (hits.items.isEmpty()) continue;
                if (title != null && title.shelf == row.shelf) out.add(title);
                MeeTuneAdapter.Row cards = new MeeTuneAdapter.Row(MeeTuneAdapter.CAROUSEL);
                cards.shelf = hits;
                cards.style = row.style;
                cards.siblings = row.siblings;
                out.add(cards);
            } else {
                out.add(row);
            }
        }
        return out;
    }

    /** The page as shown: its track list in the chosen order, cut to what the find box matches. */
    private static List<MeeTuneAdapter.Row> shown(Page page) {
        if (page.tab == LIBRARY && page.browseId == null) return libraryShown(page);
        List<MeeTuneAdapter.Row> rows = page.rows;
        MeeTuneAdapter.Row head = head(rows);
        int[] run = trackRun(rows);
        if (head == null || run[0] < 0) return rows;
        if (page.queue == null) page.queue = head.siblings;
        String find = page.find.trim().toLowerCase(java.util.Locale.ROOT);
        if (page.sort == SORT_DEFAULT && find.isEmpty()) {
            head.siblings = page.queue;
            return rows;
        }
        List<MusicApi.Item> songs = new ArrayList<>();
        for (int i = run[0]; i < run[1]; i++) {
            MusicApi.Item item = rows.get(i).item;
            if (find.isEmpty() || has(item.title, find) || has(item.subtitle, find)) songs.add(item);
        }
        java.util.Comparator<MusicApi.Item> byTitle = (a, b) -> String.CASE_INSENSITIVE_ORDER.compare(a.title, b.title);
        if (page.sort == SORT_ADDED) {
            // ponytail: the newest first is the list backwards (YouTube Music keeps adds at the end);
            // read each item's added date if a list ever comes in another order.
            java.util.Collections.reverse(songs);
        } else if (page.sort == SORT_AZ) {
            songs.sort(byTitle);
        } else if (page.sort == SORT_ZA) {
            songs.sort(byTitle.reversed());
        }
        List<MeeTuneAdapter.Row> out = new ArrayList<>(rows.subList(0, run[0]));
        for (MusicApi.Item item : songs) {
            MeeTuneAdapter.Row row = new MeeTuneAdapter.Row(MeeTuneAdapter.SONG);
            row.item = item;
            row.siblings = songs;
            out.add(row);
        }
        out.addAll(rows.subList(run[1], rows.size()));
        head.siblings = songs.isEmpty() ? page.queue : songs; // Play and Shuffle go by what shows
        return out;
    }

    private static boolean has(@Nullable String text, String find) {
        return text != null && text.toLowerCase(java.util.Locale.ROOT).contains(find);
    }

    private void showSortMenu() {
        Page page = current();
        if (page.rows == null) return;
        android.widget.LinearLayout content = new android.widget.LinearLayout(this);
        android.widget.PopupWindow popup = glassPopup(content, 250);
        int[] labels = {R.string.meetune_sort_added, R.string.meetune_sort_default, R.string.meetune_sort_az,
                R.string.meetune_sort_za};
        for (int sort = 0; sort < labels.length; sort++) {
            int chosen = sort;
            popupRow(content, getString(labels[sort]), page.sort == sort, () -> {
                popup.dismiss();
                if (page.sort == chosen) return;
                page.sort = chosen;
                mAdapter.setTail(shown(page));
            });
        }
        popup.showAsDropDown(mSort, 0, MeeTuneAdapter.dp(this, 8), android.view.Gravity.END);
    }

    @Override
    public void find(String query) {
        Page page = current();
        if (page.rows == null || query.equals(page.find)) return;
        page.find = query;
        if (page == mTabs[LIBRARY]) {
            mAdapter.setRows(shown(page)); // its first row can go too: no head to keep
        } else {
            mAdapter.setTail(shown(page));
        }
    }

    private void hideKeyboard(View view) {
        view.clearFocus();
        android.view.inputmethod.InputMethodManager input =
                (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (input != null) input.hideSoftInputFromWindow(view.getWindowToken(), 0);
    }

    @Override
    public void save(MusicApi.Item head, @Nullable ImageView icon) {
        if (head.saveId == null) return;
        String currentSource = gmieSource(current());
        if (!MeeTune.signedIn(this)) { // no account: the page is saved on the phone instead
            String browseId = current().browseId;
            head.saved = !MeeTuneLibrary.isSaved(this, browseId);
            MeeTuneLibrary.setSaved(this, browseId, head, head.saved, currentSource);
            if (icon != null) {
                icon.setImageResource(head.saved ? R.drawable.ic_mobile_check : R.drawable.ic_mobile_add);
            }
            com.newtube.mobile.ui.common.MobileSnackbar.show(this,
                    head.saved ? R.string.meetune_saved_phone : R.string.meetune_unsaved_phone);
            return;
        }
        boolean save = !head.saved;
        head.saved = save; // at once; put back if YouTube Music says no
        if (icon != null) {
            icon.setImageResource(save ? R.drawable.ic_mobile_check : R.drawable.ic_mobile_add);
        }
        String id = head.saveId;
        MeeTune.run(this, () -> MeeTuneAccountBridge.savePlaylist(this, id, save), (done, error) -> {
            if (done != null) {
                if (save) {
                    com.newtube.mobile.gmie.MusicEventTracker.instance(this).recordCollectionSaved(
                            current().browseId != null ? current().browseId : id,
                            head.title,
                            head.artist != null ? head.artist : head.subtitle,
                            currentSource);
                }
                return;
            }
            head.saved = !save;
            if (icon != null) {
                icon.setImageResource(head.saved ? R.drawable.ic_mobile_check : R.drawable.ic_mobile_add);
            }
            com.newtube.mobile.ui.common.MobileSnackbar.show(this, R.string.meetune_save_failed);
        });
    }

    private final Map<String, Integer> mSubscribeGen = new java.util.HashMap<>();

    @Override
    public void toggleSubscribe(MusicApi.Item head, View button, TextView label) {
        if (head.browseId == null || !MeeTune.signedIn(this)) return;
        String channelId = head.browseId;
        final int gen = mSubscribeGen.merge(channelId, 1, Integer::sum);
        boolean subscribe = !head.subscribed;
        head.subscribed = subscribe;
        label.setText(subscribe ? R.string.mobile_watch_subscribed : R.string.mobile_watch_subscribe);
        button.setAlpha(subscribe ? 0.72f : 1f);
        MeeTune.runSerialized(this, () -> MeeTuneAccountBridge.setSubscribed(this, channelId, subscribe), (done, error) -> {
            Integer latest = mSubscribeGen.get(channelId);
            boolean isLatest = latest != null && latest == gen;
            if (error == null && done != null) {
                if (isLatest) {
                    com.newtube.mobile.ui.common.MobileSnackbar.show(this,
                            subscribe ? R.string.mobile_subscribed : R.string.mobile_unsubscribed);
                }
                return;
            }
            if (isLatest) {
                head.subscribed = !subscribe;
                label.setText(head.subscribed ? R.string.mobile_watch_subscribed : R.string.mobile_watch_subscribe);
                button.setAlpha(head.subscribed ? 0.72f : 1f);
                com.newtube.mobile.ui.common.MobileSnackbar.show(this,
                        subscribe ? R.string.subscribe_failed : R.string.unsubscribe_failed);
            }
        });
    }

    @Override
    public void pageMenu(View anchor, MusicApi.Item head) {
        android.widget.LinearLayout content = new android.widget.LinearLayout(this);
        android.widget.PopupWindow popup = glassPopup(content, 250);
        Page page = current();
        popupRow(content, getString(R.string.mobile_watch_share), false, () -> {
            popup.dismiss();
            String link = head.saveId != null ? MusicApi.ORIGIN + "/playlist?list=" + head.saveId
                    : MusicApi.ORIGIN + "/browse/" + page.browseId;
            startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, link), null));
        });
        if (head.saveId != null) {
            popupRow(content, getString(head.saved ? R.string.meetune_unsave : R.string.meetune_save), false, () -> {
                popup.dismiss();
                View row = mList.getLayoutManager() != null ? mList.getLayoutManager().findViewByPosition(0) : null;
                ImageView icon = row != null ? row.findViewById(R.id.meetune_add_icon) : null;
                save(head, icon);
            });
        }
        if (page.browseId != null && !MeeTuneLibrary.isPlaylist(page.browseId) && MeeTune.signedIn(this)) {
            boolean kept = MeeTuneLibrary.isSaved(this, page.browseId); // signed out, Save above already is the phone's
            popupRow(content, getString(kept ? R.string.meetune_unsave_phone : R.string.meetune_save_phone), false, () -> {
                popup.dismiss();
                MeeTuneLibrary.setSaved(this, page.browseId, head, !kept);
                com.newtube.mobile.ui.common.MobileSnackbar.show(this,
                        kept ? R.string.meetune_unsaved_phone : R.string.meetune_saved_phone);
            });
        }
        popup.showAsDropDown(anchor, 0, MeeTuneAdapter.dp(this, 8), android.view.Gravity.END);
    }

    /** A frosted popup like MeeTube's: the page copied as it opens, blurred inside 28dp corners. */
    private android.widget.PopupWindow glassPopup(android.widget.LinearLayout content, int widthDp) {
        return glassPopup(content, widthDp, 28);
    }

    private android.widget.PopupWindow glassPopup(android.widget.LinearLayout content, int widthDp, int cornerDp) {
        return MeeTuneSongMenu.glassPopup(this, content, widthDp, cornerDp);
    }

    private void popupRow(ViewGroup parent, String label, boolean checked, Runnable onClick) {
        TextView row = new TextView(this);
        row.setText(label);
        row.setTextSize(16);
        row.setTypeface(com.newtube.mobile.ui.common.AppFonts.medium(this));
        row.setTextColor(getColor(R.color.mobile_color_on_surface));
        int h = MeeTuneAdapter.dp(this, 20);
        int v = MeeTuneAdapter.dp(this, 14);
        row.setPadding(h, v, h, v);
        android.util.TypedValue ripple = new android.util.TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true);
        row.setBackgroundResource(ripple.resourceId);
        if (checked) {
            android.graphics.drawable.Drawable tick = getDrawable(R.drawable.ic_mobile_check).mutate();
            tick.setTint(getColor(R.color.mobile_color_on_surface));
            row.setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, tick, null);
        }
        row.setOnClickListener(x -> {
            Haptics.click(x);
            onClick.run();
        });
        parent.addView(row, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private void hideHomeAmbientForSkeleton() {
        if (mHomeAmbient != null) {
            mHomeAmbient.cancelFadeAnimation();
            mHomeAmbient.setChipAlpha(0f);
            mHomeAmbient.setVisibility(View.GONE);
        }
    }

    private void showAdaptiveSkeleton(String chipKey, @Nullable String chipTitle) {
        if (mSwipe != null && mSwipe.isRefreshing()) return;
        if (mSkeleton instanceof ViewGroup) {
            AdaptiveSkeletonEngine.buildInto((ViewGroup) mSkeleton, chipKey, chipTitle);
        }
        if (mList != null) {
            mList.setVisibility(View.INVISIBLE);
        }
        hideHomeAmbientForSkeleton();
        setLoadingVisible(true);
    }

    private void setLoadingVisible(boolean visible) {
        mProgress.setVisibility(View.GONE);
        if (mSkeleton == null) return;
        if (visible) {
            if (mSwipe != null && mSwipe.isRefreshing()) return;
            mSkeletonShows++;
            mSkeleton.animate().cancel();
            mSkeleton.setAlpha(1f);
            mSkeleton.setVisibility(View.VISIBLE);
            return;
        }
        mSkeleton.animate().cancel();
        mSkeleton.setVisibility(View.GONE);
        mSkeleton.setAlpha(1f);
        if (mList != null) {
            mList.setAlpha(1f);
            mList.setVisibility(View.VISIBLE);
        }
    }

    private void message(String text, @Nullable String action, @Nullable Runnable onAction) {
        mProgress.setVisibility(View.GONE);
        if (mSkeleton != null) {
            mSkeleton.animate().cancel();
            mSkeleton.setVisibility(View.GONE);
            mSkeleton.setAlpha(1f);
        }
        if (mList != null) {
            mList.setAlpha(1f);
            mList.setVisibility(View.VISIBLE);
        }
        mMessage.setVisibility(View.VISIBLE);
        mMessageText.setText(text);
        mMessageAction.setVisibility(action != null ? View.VISIBLE : View.GONE);
        mMessageAction.setText(action);
        mMessageAction.setOnClickListener(onAction != null ? v -> {
            Haptics.click(v);
            com.newtube.mobile.ui.common.Motion.pop(v);
            onAction.run();
        } : null);
    }

    private void hideKeyboard() {
        InputMethodManager input = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (input != null) input.hideSoftInputFromWindow(mSearchField.getWindowToken(), 0);
    }

    // ----------------------------------------------------------------------------- account

    /** "Tap the icon to switch to MeeTube" under Home's brand pill, until its X or the first switch back. */
    private void syncMeeTubeHint(boolean home) {
        View hint = findViewById(R.id.meetune_meetube_hint);
        if (!home || !MeeTune.meeTubeHint(this)) {
            hint.setVisibility(View.GONE);
            return;
        }
        MeeTune.showSwitchHint(this, hint, findViewById(R.id.meetune_brand), findViewById(R.id.meetune_blur),
                R.id.meetune_meetube_hint_close, () -> MeeTune.leave(this), () -> MeeTune.closeMeeTubeHint(this));
    }

    /** Home's brand: exact GuTube mark + "GuTube Music" matching BrowseTopBar coordinates & typography. */
    private void showBrand() {
        boolean name = com.newtube.mobile.ui.browse.NavTabs.showBrandName(this);
        TextView label = findViewById(R.id.meetune_brand_name);
        label.setText(R.string.meetune_name);
        label.setVisibility(name ? View.VISIBLE : View.GONE);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        label.setTypeface(android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.BOLD));
        label.setLetterSpacing(-0.04f);
        label.setIncludeFontPadding(false);
        label.setTextColor(0xFFFFFFFF);
        android.widget.LinearLayout row = (android.widget.LinearLayout) label.getParent();
        ImageView mark = findViewById(R.id.meetune_brand_mark);
        com.newtube.mobile.ui.common.AppIcon.show(mark, true);
        mark.setImageTintList(null);
        ViewGroup.MarginLayoutParams markLp = (ViewGroup.MarginLayoutParams) mark.getLayoutParams();
        markLp.width = MeeTuneAdapter.dp(this, 29);
        markLp.height = MeeTuneAdapter.dp(this, 20);
        markLp.setMarginEnd(name ? MeeTuneAdapter.dp(this, 5) : 0);
        mark.setLayoutParams(markLp);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        row.setPaddingRelative(0, 0, MeeTuneAdapter.dp(this, 8), 0);
        row.getLayoutParams().width = ViewGroup.LayoutParams.WRAP_CONTENT;
        View brand = findViewById(R.id.meetune_brand);
        brand.getLayoutParams().width = ViewGroup.LayoutParams.WRAP_CONTENT;
        brand.requestLayout();
    }

    // ----------------------------------------------------------------------------- MeeTuneAdapter.Host

    @Override
    public void open(MusicApi.Item item, List<MusicApi.Item> siblings) {
        openInternal(item, siblings, false, null);
    }

    @Override
    public void open(MusicApi.Item item, List<MusicApi.Item> siblings, boolean isTopResult) {
        openInternal(item, siblings, isTopResult, null);
    }

    private void openInternal(MusicApi.Item item, List<MusicApi.Item> siblings,
                              boolean isTopResult, @Nullable String explicitSource) {
        Haptics.click(mList);
        if (item != null && item.gmieRecId != null) {
            com.newtube.mobile.gmie.RecommendationHistoryRepository.instance(this)
                    .recordClickAsync(item.gmieRecId);
        }
        boolean fromSuggestions = explicitSource == null && mSuggestions != null && mSuggestions.getVisibility() == View.VISIBLE;
        String typedQuery = fromSuggestions && mSearchField != null && mSearchField.getText() != null
                ? mSearchField.getText().toString().trim() : mQuery;
        Page here = current();
        boolean fromSearch = explicitSource == null && (fromSuggestions || (mStack.isEmpty() && here.tab == SEARCH));
        String source = explicitSource != null
                ? explicitSource
                : (fromSearch ? com.newtube.mobile.gmie.GmieModels.Source.SEARCH : gmieSource(here));
        int effectiveFilter = fromSuggestions ? -1 : mFilter;
        com.newtube.mobile.gmie.MusicEventTracker tracker = com.newtube.mobile.gmie.MusicEventTracker.instance(this);

        if (mSuggestions != null && mSuggestions.getVisibility() == View.VISIBLE) closeSuggestions(); // a suggested song or artist picked
        if (item.playable()) {
            if (fromSearch) {
                if (com.liskovsoft.smartyoutubetv2.tv.BuildConfig.DEBUG) {
                    android.util.Log.d("MeeTune_Search", "search_select track=" + item.videoId
                            + " top=" + isTopResult + " filter=" + effectiveFilter);
                }
                tracker.recordSearchResultSelected(
                        MeeTune.trackSnapshot(item, null), typedQuery, effectiveFilter, isTopResult, null, item.title);
            }
            tracker.noteProvenance(item.videoId, source, fromSearch ? typedQuery : null, here.browseId);
            MeeTune.play(this, item);
            if (MeeTune.CACHED.equals(here.browseId) && here.rows != null) { // the cached songs after it play on
                boolean after = false;
                for (MeeTuneAdapter.Row row : here.rows) {
                    if (row.shelf == null) continue;
                    for (MusicApi.Item song : row.shelf.items) {
                        if (after && song.playable()) MeeTune.queue(this, song, false);
                        if (song == item) after = true;
                    }
                }
            }
            return;
        }
        if (item.browseId == null) return;
        if (MeeTuneLibrary.NEW.equals(item.browseId)) {
            MeeTuneLibrary.askName(this, null, name -> MeeTuneLibrary.create(this, name));
            return;
        }
        if (fromSearch) {
            if (com.liskovsoft.smartyoutubetv2.tv.BuildConfig.DEBUG) {
                android.util.Log.d("MeeTune_Search", "search_select browse=" + item.browseId
                        + " top=" + isTopResult + " filter=" + effectiveFilter);
            }
            tracker.recordSearchResultSelected(
                    MeeTune.trackSnapshot(item, null), typedQuery, effectiveFilter, isTopResult, item.browseId, item.title);
        }
        String browseEvent = classifyBrowseEvent(item);
        if (browseEvent != null) {
            tracker.recordBrowseOpened(
                    browseEvent,
                    item.browseId,
                    item.title,
                    item.artist != null ? item.artist : MeeTune.artist(item.subtitle),
                    source);
        }
        Page page = new Page(mTab);
        page.browseId = item.browseId;
        page.params = item.params;
        page.title = item.kind == MusicApi.MOOD || MeeTune.DOWNLOADS.equals(item.browseId)
                || MeeTune.CACHED.equals(item.browseId) || MeeTuneLibrary.isPlaylist(item.browseId)
                || MeeTune.HISTORY.equals(item.browseId) ? item.title : null;
        page.art = item.kind == MusicApi.MOOD ? null : item.art;
        push(page);
    }

    String gmieSourceForCurrentPage() {
        return gmieSource(current());
    }

    private static String searchFilterLabel(int filterIndex) {
        switch (filterIndex) {
            case 1: return "Songs";
            case 2: return "Albums";
            case 3: return "Artists";
            case 4: return "Playlists";
            default: return "All";
        }
    }

    private String gmieSource(@Nullable Page page) {
        if (page == null) return com.newtube.mobile.gmie.GmieModels.Source.UNKNOWN;
        if (mStack.isEmpty()) {
            switch (page.tab) {
                case EXPLORE: return com.newtube.mobile.gmie.GmieModels.Source.EXPLORE;
                case LIBRARY: return com.newtube.mobile.gmie.GmieModels.Source.LIBRARY;
                case SEARCH: return com.newtube.mobile.gmie.GmieModels.Source.SEARCH;
                default: return mHomeChip > 0
                        ? com.newtube.mobile.gmie.GmieModels.Source.MOOD
                        : com.newtube.mobile.gmie.GmieModels.Source.HOME;
            }
        }
        String id = page.browseId != null ? page.browseId : "";
        if (MeeTune.HISTORY.equals(id)) return com.newtube.mobile.gmie.GmieModels.Source.HISTORY;
        if (MeeTune.DOWNLOADS.equals(id)) return com.newtube.mobile.gmie.GmieModels.Source.DOWNLOADS;
        if (MeeTune.CACHED.equals(id)) return com.newtube.mobile.gmie.GmieModels.Source.CACHED;
        if (MeeTuneLibrary.isPlaylist(id) || id.startsWith("VL") || id.startsWith("PL") || id.startsWith("RD")) {
            return com.newtube.mobile.gmie.GmieModels.Source.PLAYLIST;
        }
        if (id.startsWith("MPRE") || id.startsWith("OLAK")) {
            return com.newtube.mobile.gmie.GmieModels.Source.ALBUM;
        }
        if (id.startsWith("UC") || id.startsWith("MPLA")) {
            return com.newtube.mobile.gmie.GmieModels.Source.ARTIST;
        }
        if (id.startsWith("FEmusic_")) {
            return com.newtube.mobile.gmie.GmieModels.Source.MOOD;
        }
        return com.newtube.mobile.gmie.GmieModels.Source.HOME;
    }

    @Nullable
    private static String classifyBrowseEvent(MusicApi.Item item) {
        if (item.browseId == null) return null;
        String pt = item.pageType != null ? item.pageType : "";
        String id = item.browseId;
        if (pt.contains("ARTIST") || pt.contains("USER_CHANNEL") || id.startsWith("UC") || id.startsWith("MPLA")) {
            return com.newtube.mobile.gmie.GmieModels.EventType.ARTIST_OPENED;
        }
        if (pt.contains("ALBUM") || id.startsWith("MPRE") || id.startsWith("OLAK")) {
            return com.newtube.mobile.gmie.GmieModels.EventType.ALBUM_OPENED;
        }
        if (pt.contains("PLAYLIST") || MeeTuneLibrary.isPlaylist(id)
                || id.startsWith("VL") || id.startsWith("PL") || id.startsWith("RD")) {
            return com.newtube.mobile.gmie.GmieModels.EventType.PLAYLIST_OPENED;
        }
        return null;
    }

    @Override
    public void playAll(List<MusicApi.Item> songs) {
        boolean first = true;
        for (MusicApi.Item song : songs) {
            if (!song.playable()) continue;
            if (first) open(song, songs); else MeeTune.queue(this, song, false);
            first = false;
        }
    }

    @Override
    public void addToPlaylist(MusicApi.Item item) {
        MeeTuneLibrary.addSheet(this, item);
    }

    @Override
    public void cardMenu(View anchor, MusicApi.Item card) {
        if (MeeTuneLibrary.isPlaylist(card.browseId) || MeeTuneLibrary.isSaved(this, card.browseId)) {
            MeeTuneLibrary.cardMenu(this, anchor, card);
        } else if (current() == mTabs[LIBRARY]) {
            accountPlaylistMenu(anchor, card); // only in the Library: Home's playlists are not the account's
        }
    }

    /** A YouTube Music playlist in the Library: Rename (one the account made) and Delete. */
    private void accountPlaylistMenu(View anchor, MusicApi.Item card) {
        String playlistId = card.browseId.substring(2); // VLPL... -> PL...
        android.widget.LinearLayout content = new android.widget.LinearLayout(this);
        android.widget.PopupWindow popup = MeeTuneSongMenu.glassPopup(this, content, 250, 28);
        MeeTuneSongMenu.row(content, R.drawable.ic_menu_edit, getString(R.string.meetune_rename), null, () -> {
            popup.dismiss();
            MeeTuneLibrary.askName(this, card.title, name -> accountPlaylistAction(() -> {
                MusicApi.renamePlaylist(this, playlistId, name);
                return R.string.meetune_playlist_renamed;
            }));
        });
        MeeTuneSongMenu.row(content, R.drawable.ic_menu_delete, getString(R.string.meetune_delete_playlist), null, () -> {
            popup.dismiss();
            Haptics.watch(new com.google.android.material.dialog.MaterialAlertDialogBuilder(this, R.style.MobileAlertDialog)
                    .setTitle(R.string.meetune_delete_playlist)
                    .setMessage(getString(R.string.meetune_delete_playlist_ask, card.title))
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.meetune_delete, (d, w) -> accountPlaylistAction(() -> {
                        try {
                            MusicApi.deletePlaylist(this, playlistId);
                            return R.string.meetune_playlist_deleted;
                        } catch (Exception notOwn) { // someone else's: it can only leave the library
                            MeeTuneAccountBridge.savePlaylist(this, playlistId, false);
                            return R.string.meetune_playlist_removed;
                        }
                    }))
                    .show());
        });
        MeeTuneSongMenu.place(this, popup, anchor, false);
    }

    /** Runs a playlist change off the main thread (it returns its done text), says how it went, and loads the Library again. */
    private void accountPlaylistAction(MeeTune.Task<Integer> task) {
        MeeTune.run(this, task, (doneText, error) -> {
            if (error != null || doneText == null) {
                com.newtube.mobile.ui.common.MobileSnackbar.show(this, R.string.meetune_playlist_refused);
                return;
            }
            com.newtube.mobile.ui.common.MobileSnackbar.show(this, doneText);
            Page library = mTabs[LIBRARY];
            if (current() == library) load(library, true);
            else library.rows = null; // shown fresh next time
        });
    }

    @Override
    public void showAll(MusicApi.Shelf shelf) {
        Page page = new Page(mTab);
        page.browseId = shelf.moreBrowseId;
        page.params = shelf.moreParams;
        page.title = shelf.title;
        push(page);
    }

    @Override
    public void songMenu(View anchor, MusicApi.Item item) {
        Page page = current();
        String menuSource = gmieSource(page);
        MeeTuneSongMenu.BrowseOpener opener = (browseId, title, artist) ->
                openBrowseWithSource(browseId, title, artist, menuSource);
        if (page != null && MeeTuneLibrary.isPlaylist(page.browseId) && item.videoId != null) {
            String list = page.browseId;
            MeeTuneSongMenu.show(this, anchor, item, opener, new MeeTuneSongMenu.Row(R.drawable.ic_menu_delete,
                    R.string.meetune_remove_from_playlist, () -> MeeTuneLibrary.remove(this, list, item.videoId)));
        } else {
            MeeTuneSongMenu.show(this, anchor, item, opener);
        }
    }

    /** Open album, Open artist: their page, pushed with accurate provenance without triggering Search result events. */
    private void openBrowseWithSource(String browseId, @Nullable String title,
                                      @Nullable String artist, @Nullable String explicitSource) {
        MusicApi.Item page = new MusicApi.Item();
        page.browseId = browseId;
        page.title = title;
        page.artist = artist;
        page.kind = MusicApi.CARD;
        openInternal(page, new ArrayList<>(), false, explicitSource);
    }

    // ----------------------------------------------------------------------------- the bar

    @Override
    public boolean dispatchTouchEvent(android.view.MotionEvent event) {
        return (mNavBar != null && mNavBar.onTouch(event)) || super.dispatchTouchEvent(event);
    }

    /** MEETUNE(status bar): the page runs up under the status bar, frosted there as MeeTube's Settings. */
    @Override
    protected androidx.core.graphics.Insets contentInsets(androidx.core.view.WindowInsetsCompat windowInsets) {
        androidx.core.graphics.Insets bars = super.contentInsets(windowInsets);
        return androidx.core.graphics.Insets.of(bars.left, 0, bars.right, bars.bottom);
    }

    /** The top row, its frost, the lists and the refresh spinner move down by the status bar themselves. */
    private void blendIntoStatusBar(View topFrost) {
        View row = findViewById(R.id.meetune_top);
        View suggestions = findViewById(R.id.meetune_suggestions);
        int listBase = mList.getPaddingTop();
        mListBase = listBase;
        int rowHeight = MeeTuneAdapter.dp(this, 60); // 8dp + 44dp + 8dp, matches mobile_top_glass
        ViewCompat.setOnApplyWindowInsetsListener(row, (v, insets) -> {
            int top = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout()).top;
            mStatusTop = top;
            ((ViewGroup.MarginLayoutParams) row.getLayoutParams()).topMargin = top;
            row.requestLayout();
            ((ViewGroup.MarginLayoutParams) mTopChips.getLayoutParams()).topMargin = top + rowHeight;
            mTopChips.requestLayout();
            mList.setPadding(mList.getPaddingLeft(), listBase + top, mList.getPaddingRight(), mList.getPaddingBottom());
            if (mSkeleton != null) {
                mSkeleton.setPadding(mSkeleton.getPaddingLeft(), listBase + top, mSkeleton.getPaddingRight(),
                        mSkeleton.getPaddingBottom());
            }
            suggestions.setPadding(suggestions.getPaddingLeft(), listBase + top, suggestions.getPaddingRight(),
                    suggestions.getPaddingBottom());
            syncTopChips();
            return insets;
        });
        ViewCompat.requestApplyInsets(row);
    }

    private com.newtube.mobile.ui.common.GlassView mTopFrost;
    private android.widget.FrameLayout mTopChips;
    private com.newtube.mobile.ui.browse.ChipBar mChipBar;
    /** The frost runs 40dp past the row (or the chips) so its fade ends below them. */
    private static final int FADE_DP = 40;
    /** MEETUBE(youtube mode): MeeTube Home's top bar, one flat frost with the brand and avatar on it. */
    private boolean mYouTubeBar;
    private int mStatusTop;
    private int mListBase;

    /** Home's chips pinned under the top row while Home has them; the frost and the spinner go below them. */
    private void syncTopChips() {
        boolean chips = mStack.isEmpty() && mTab == HOME && !MeeTune.sHomeChips.isEmpty() && mHomeChipRow != null;
        mChipBar.setActive(chips);
        int chipsHeight = chips ? MeeTuneAdapter.dp(this, CHIPS_DP) : 0;
        int frost = mStatusTop + MeeTuneAdapter.dp(this, 60) + chipsHeight + (mYouTubeBar ? 0 : MeeTuneAdapter.dp(this, FADE_DP));
        // Progressive: full under the status bar, then thinning out over the row (and chips) to nothing.
        if (!mYouTubeBar) mTopFrost.setFadeBottom(frost - mStatusTop); // progressive: full at the status bar, thinning out to nothing
        if (mTopFrost.getLayoutParams().height != frost) {
            mTopFrost.getLayoutParams().height = frost;
            mTopFrost.requestLayout();
        }
        int base = mListBase + mStatusTop + chipsHeight;
        if (mSkeleton != null) {
            mSkeleton.setPadding(mSkeleton.getPaddingLeft(), base, mSkeleton.getPaddingRight(),
                    mSkeleton.getPaddingBottom());
        }
        int spinner = MeeTuneAdapter.dp(this, 40);
        mSwipe.setProgressViewOffset(false, base - spinner, base + spinner / 2);
        if (mHomeAmbient != null) {
            mHomeAmbient.setTopScrimHeight(mStatusTop + MeeTuneAdapter.dp(this, 60));
            if (canShowHomeAmbient()) {
                updateHomeAmbientGeometry();
            }
        }
        syncTopFrost();
    }

    /**
     * The top bar frosts in over the first 48dp of scroll; at the top of a page it's clear. In YouTube
     * mode a tab's bar is always frosted, as MeeTube Home's; a pushed page keeps its cover clear.
     */
    private void syncTopFrost() {
        float alpha = mYouTubeBar && mStack.isEmpty() ? 1f
                : Math.min(1f, mList.computeVerticalScrollOffset() / (float) MeeTuneAdapter.dp(this, 48));
        if (mTopFrost.getAlpha() != alpha) mTopFrost.setAlpha(alpha);
    }

    /** MEETUBE(youtube mode): top bar matches GuTube's flat frosted bar cleanly. */
    private void setUpYouTubeTopBar() {
        mTopFrost.setFadeBottom(0);
        TypedValue tint = new TypedValue();
        getTheme().resolveAttribute(R.attr.gutubeNavTint, tint, true);
        mTopFrost.setTint(tint.data);
    }

    @Override
    protected boolean shouldInsetContentForNavigationBar() {
        return !com.newtube.mobile.ui.common.YouTubeMode.isOn(this); // OG Mode: the bar docks to the edge
    }

    // ----------------------------------------------------------------------------- mini card

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        placeMiniCard();
        syncMini();
        mPill.startListening();
    }

    @Override
    protected void onResume() {
        super.onResume();
        MiniPlayerBridge.registerMiniHost(this);
        placeMiniCard();
        syncMini();
        mPill.startListening();
        showBrand();
        FlexCarouselView hero = findVisibleHeroCarousel();
        if (hero != null) {
            hero.ensureArtLoaded();
        }
        syncHomeAmbientAfterRender();
        mNavBar.syncLabels(); // MeeTube's Settings > Tabs may have changed while away
        String account = accountKey();
        int gen = MeeTune.accountGeneration();
        if (!account.equals(mAccount) || gen != mAccountGen) { // signed in, switched, or signed out on GuTube's You tab meanwhile
            boolean first = mAccount == null;
            mAccount = account;
            mAccountGen = gen;
            if (!first) {
                AdaptiveSkeletonEngine.clearPageCache();
                resetHomeChipSelection();
                for (Page page : mTabs) page.rows = null; // the music is the new account's
                mStack.clear();
                show(current(), true);
            }
        } else {
            long currentTasteGen = com.newtube.mobile.gmie.TasteLearningEngine.instance(this).getTasteGeneration();
            if (currentTasteGen > mLastHandledTasteGen) {
                handleTasteGenerationChanged(currentTasteGen);
            } else if (mTabs[HOME].rows != null && mHomeChip == 0 && MeeTune.isHomeTasteStale(this)) {
                AdaptiveSkeletonEngine.clearPageCache();
                mTabs[HOME].rows = null;
                mTabs[EXPLORE].rows = null;
                if (current() == mTabs[HOME] && mStack.isEmpty() && (mSwipe == null || !mSwipe.isRefreshing())) {
                    show(mTabs[HOME], false);
                }
            }
        }
        String browse = MeeTune.takeOpenOnReturn(); // the music player's Open album or Open artist
        String browseTitle = MeeTune.takeOpenOnReturnTitle();
        String browseArtist = MeeTune.takeOpenOnReturnArtist();
        if (MeeTune.EQUALIZER.equals(browse)) {
            startActivity(MobileSettingsActivity.intent(this, SettingsPages.MUSIC_EQUALIZER));
        } else if (browse != null) {
            openBrowseWithSource(browse, browseTitle, browseArtist,
                    com.newtube.mobile.gmie.GmieModels.Source.PLAYER);
        }
    }

    @Nullable
    private String mAccount;
    private int mAccountGen = -1;
    private long mLastHandledTasteGen = -1L;

    private String accountKey() {
        return MeeTune.account(this);
    }

    @Override
    protected void onPause() {
        mPill.stopListening();
        if (mMiniPlayer != null) mMiniPlayer.onHostPause();
        super.onPause();
    }

    @Override
    protected void onStart() {
        super.onStart();
        com.newtube.mobile.downloads.DownloadRegistry.instance(this).addListener(mDownloadProgress);
    }

    @Override
    protected void onStop() {
        com.newtube.mobile.downloads.DownloadRegistry.instance(this).removeListener(mDownloadProgress);
        com.newtube.mobile.gmie.MusicEventTracker.instance(this).flushAsync();
        super.onStop();
        if (mMiniPlayer != null) mMiniPlayer.onHostStop();
    }

    @Override
    protected void onDestroy() {
        MiniPlayerBridge.unregisterMiniHost(this);
        if (MeeTune.sHistoryChanged == mHistoryChanged) MeeTune.sHistoryChanged = null;
        if (MeeTune.sHomeMore == mHomeMore) MeeTune.sHomeMore = null;
        if (MeeTuneLibrary.sChanged == mLibraryChanged) MeeTuneLibrary.sChanged = null;
        MeeTune.removeAccountListener(mAccountChanged);
        com.newtube.mobile.gmie.TasteLearningEngine.instance(this).removeTasteGenerationListener(mTasteChanged);
        mPill.release();
        super.onDestroy();
    }

    @Override
    public boolean prepareMiniPlayerForHandoff(Runnable onDrawn) {
        mMiniPlayer.hide(); // MeeTube's video card never shows here
        if (!mPill.sync()) return false;
        mPill.whenDrawn(onDrawn);
        return true;
    }

    /**
     * MeeTune's own song docks as the pill. A MeeTube video is MeeTube's: it pauses and the song it
     * replaced comes back paused (MiniPlayerBridge.claim); the video waits for MeeTube the same way.
     */
    private void syncMini() {
        mPill.land(); // MeeTune is on top again: a song that just landed shows its own cover
        MiniPlayerBridge.claim(true);
        mPill.sync();
        mMiniPlayer.hide();
    }

    @Override
    public Class<?> getMiniHostViewClass() {
        return MeeTuneActivity.class;
    }

    @Override
    public int getMiniCardBottomOffsetPx() {
        View nav = findViewById(R.id.meetune_nav_glass);
        int navSpace = nav != null && nav.getHeight() > 0 ? nav.getHeight() : MeeTuneAdapter.dp(this, 70);
        return navSpace + MeeTuneAdapter.dp(this, 20);
    }
}
