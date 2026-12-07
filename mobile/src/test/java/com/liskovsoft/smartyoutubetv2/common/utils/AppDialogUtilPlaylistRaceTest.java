package com.liskovsoft.smartyoutubetv2.common.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.Activity;
import android.app.Application;
import android.os.Looper;

import com.liskovsoft.mediaserviceinterfaces.data.PlaylistInfo;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.OptionCategory;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.OptionItem;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.AppDialogPresenter;
import com.liskovsoft.smartyoutubetv2.common.app.views.AppDialogView;
import com.liskovsoft.smartyoutubetv2.common.prefs.GeneralData;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.ConscryptMode;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.subjects.PublishSubject;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, application = Application.class)
@ConscryptMode(ConscryptMode.Mode.OFF)
public class AppDialogUtilPlaylistRaceTest {

    public static final class RecordingDialogActivity extends Activity implements AppDialogView {
        final AtomicInteger showCount = new AtomicInteger();
        final AtomicBoolean shownOnMainThread = new AtomicBoolean(false);
        List<OptionCategory> lastCategories = Collections.emptyList();

        @Override
        public void show(List<OptionCategory> categories, CharSequence title, boolean isExpandable,
                         boolean isTransparent, boolean isOverlay, int id) {
            showCount.incrementAndGet();
            shownOnMainThread.set(Looper.getMainLooper().isCurrentThread());
            lastCategories = categories;
        }

        @Override
        public void goBack() {}

        @Override
        public void clearBackstack() {}

        @Override
        public boolean canGoBack() {
            return false;
        }

        @Override
        public boolean isShown() {
            return showCount.get() > 0;
        }

        @Override
        public boolean isTransparent() {
            return false;
        }

        @Override
        public boolean isOverlay() {
            return false;
        }

        @Override
        public boolean isPaused() {
            return false;
        }

        @Override
        public int getViewId() {
            return 0;
        }
    }

    private static final class FakePlaylistInfo implements PlaylistInfo {
        private final String mTitle;
        private final String mPlaylistId;
        private final boolean mSelected;

        FakePlaylistInfo(String title, String playlistId, boolean selected) {
            mTitle = title;
            mPlaylistId = playlistId;
            mSelected = selected;
        }

        @Override
        public String getTitle() {
            return mTitle;
        }

        @Override
        public String getPlaylistId() {
            return mPlaylistId;
        }

        @Override
        public boolean isSelected() {
            return mSelected;
        }

        @Override
        public int getSize() {
            return 0;
        }

        @Override
        public int getCurrentIndex() {
            return 0;
        }
    }

    private static Video makeVideo(String id) {
        Video v = new Video();
        v.videoId = id;
        v.title = "Sample Video";
        return v;
    }

    @After
    public void tearDown() {
        AppDialogPresenter.instance(null).setView(null);
    }

    @Test
    public void rapidRepeatedInvocationDisposesSupersededRequestAndShowsSingleDialog() {
        ActivityController<RecordingDialogActivity> controller =
                Robolectric.buildActivity(RecordingDialogActivity.class).create().start().resume();
        RecordingDialogActivity activity = controller.get();
        AppDialogPresenter.instance(activity).setView(activity);

        PublishSubject<List<PlaylistInfo>> first = PublishSubject.create();
        PublishSubject<List<PlaylistInfo>> second = PublishSubject.create();

        Disposable d1 = AppDialogUtil.showAddToPlaylistDialog(activity, makeVideo("vid1"), null, first);
        assertTrue(first.hasObservers());
        assertFalse(d1.isDisposed());

        Disposable d2 = AppDialogUtil.showAddToPlaylistDialog(activity, makeVideo("vid1"), null, second);
        assertTrue(d1.isDisposed());
        assertFalse(first.hasObservers());
        assertTrue(second.hasObservers());
        assertFalse(d2.isDisposed());

        List<PlaylistInfo> playlists = Collections.singletonList(new FakePlaylistInfo("Watch later", "WL", false));
        second.onNext(playlists);
        shadowOf(Looper.getMainLooper()).idle();

        assertEquals(1, activity.showCount.get());
        controller.pause().stop().destroy();
    }

    @Test
    public void separateActivityOwnersDoNotCancelEachOther() {
        ActivityController<Activity> c1 = Robolectric.buildActivity(Activity.class).create().start().resume();
        ActivityController<Activity> c2 = Robolectric.buildActivity(Activity.class).create().start().resume();

        PublishSubject<List<PlaylistInfo>> subjectA = PublishSubject.create();
        PublishSubject<List<PlaylistInfo>> subjectB = PublishSubject.create();

        Disposable dA = AppDialogUtil.showAddToPlaylistDialog(c1.get(), makeVideo("vA"), null, subjectA);
        Disposable dB = AppDialogUtil.showAddToPlaylistDialog(c2.get(), makeVideo("vB"), null, subjectB);

        assertFalse(dA.isDisposed());
        assertFalse(dB.isDisposed());
        assertTrue(subjectA.hasObservers());
        assertTrue(subjectB.hasObservers());

        c1.pause().stop().destroy();
        assertTrue(dA.isDisposed());
        assertFalse(dB.isDisposed());
        assertTrue(subjectB.hasObservers());

        c2.pause().stop().destroy();
        assertTrue(dB.isDisposed());
    }

    @Test
    public void lateResponseAfterActivityDestructionDoesNotDisplayDialog() {
        ActivityController<RecordingDialogActivity> controller =
                Robolectric.buildActivity(RecordingDialogActivity.class).create().start().resume();
        RecordingDialogActivity activity = controller.get();
        AppDialogPresenter.instance(activity).setView(activity);

        PublishSubject<List<PlaylistInfo>> subject = PublishSubject.create();
        Disposable disposable = AppDialogUtil.showAddToPlaylistDialog(activity, makeVideo("vid2"), null, subject);
        assertTrue(subject.hasObservers());

        controller.pause().stop().destroy();

        assertTrue(disposable.isDisposed());
        assertFalse(subject.hasObservers());

        subject.onNext(Collections.singletonList(new FakePlaylistInfo("Favorites", "PL_1", false)));
        shadowOf(Looper.getMainLooper()).idle();

        assertEquals(0, activity.showCount.get());
    }

    @Test
    public void backgroundEmissionCreatesDialogOnMainThread() throws Exception {
        ActivityController<RecordingDialogActivity> controller =
                Robolectric.buildActivity(RecordingDialogActivity.class).create().start().resume();
        RecordingDialogActivity activity = controller.get();
        AppDialogPresenter.instance(activity).setView(activity);

        PublishSubject<List<PlaylistInfo>> subject = PublishSubject.create();
        AppDialogUtil.showAddToPlaylistDialog(activity, makeVideo("vid3"), null, subject);

        CountDownLatch emitted = new CountDownLatch(1);
        Thread bg = new Thread(() -> {
            subject.onNext(Collections.singletonList(new FakePlaylistInfo("Mix", "PL_BG", false)));
            emitted.countDown();
        });
        bg.start();
        assertTrue(emitted.await(5, TimeUnit.SECONDS));

        shadowOf(Looper.getMainLooper()).idle();

        assertEquals(1, activity.showCount.get());
        assertTrue(activity.shownOnMainThread.get());
        controller.pause().stop().destroy();
    }

    @Test
    public void successfulPlaylistSelectionPreservesAddBehaviorAndLastPlaylistPrefs() {
        ActivityController<RecordingDialogActivity> controller =
                Robolectric.buildActivity(RecordingDialogActivity.class).create().start().resume();
        RecordingDialogActivity activity = controller.get();
        AppDialogPresenter.instance(activity).setView(activity);

        PublishSubject<List<PlaylistInfo>> subject = PublishSubject.create();
        AppDialogUtil.showAddToPlaylistDialog(activity, makeVideo("vid4"), null, subject);

        subject.onNext(Collections.singletonList(new FakePlaylistInfo("Roadtrip", "PL_ROAD", false)));
        shadowOf(Looper.getMainLooper()).idle();

        assertEquals(1, activity.showCount.get());
        OptionItem playlistOption = null;
        for (OptionCategory category : activity.lastCategories) {
            if (category.options == null) {
                continue;
            }
            for (OptionItem item : category.options) {
                if ("Roadtrip".equals(item.getTitle())) {
                    playlistOption = item;
                    break;
                }
            }
        }
        assertTrue(playlistOption != null);
        playlistOption.onSelect(true);

        assertEquals("PL_ROAD", GeneralData.instance(activity).getLastPlaylistId());
        assertEquals("Roadtrip", GeneralData.instance(activity).getLastPlaylistTitle());
        controller.pause().stop().destroy();
    }
}
