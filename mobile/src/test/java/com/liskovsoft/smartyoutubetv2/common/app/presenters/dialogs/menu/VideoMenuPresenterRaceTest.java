package com.liskovsoft.smartyoutubetv2.common.app.presenters.dialogs.menu;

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
import com.liskovsoft.smartyoutubetv2.common.app.presenters.AppDialogPresenter;
import com.liskovsoft.smartyoutubetv2.common.app.views.AppDialogView;
import com.liskovsoft.smartyoutubetv2.common.prefs.MainUIData;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.ConscryptMode;

import java.lang.reflect.Field;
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
public class VideoMenuPresenterRaceTest {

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
        v.title = "Menu Video";
        return v;
    }

    private static VideoMenuPresenter newMenuPresenter(Activity activity, Video video) throws Exception {
        MainUIData uiData = MainUIData.instance(activity);
        uiData.setMenuItemEnabled(MainUIData.MENU_ITEM_ADD_TO_PLAYLIST);
        uiData.setMenuItemEnabled(MainUIData.MENU_ITEM_RECENT_PLAYLIST);
        uiData.setMenuItemEnabled(MainUIData.MENU_ITEM_ADD_TO_WATCH_LATER);

        VideoMenuPresenter presenter = VideoMenuPresenter.instance(activity);
        Field videoField = VideoMenuPresenter.class.getDeclaredField("mVideo");
        videoField.setAccessible(true);
        videoField.set(presenter, video);
        return presenter;
    }

    @After
    public void tearDown() {
        AppDialogPresenter.instance(null).setView(null);
    }

    @Test
    public void twoRapidInvocationsAcrossSeparatePresentersDisposeSupersededAndShowSingleDialog() throws Exception {
        ActivityController<RecordingDialogActivity> controller =
                Robolectric.buildActivity(RecordingDialogActivity.class).create().start().resume();
        RecordingDialogActivity activity = controller.get();
        AppDialogPresenter.instance(activity).setView(activity);

        Video video = makeVideo("v1");
        VideoMenuPresenter firstPresenter = newMenuPresenter(activity, video);
        VideoMenuPresenter secondPresenter = newMenuPresenter(activity, video);

        PublishSubject<List<PlaylistInfo>> first = PublishSubject.create();
        PublishSubject<List<PlaylistInfo>> second = PublishSubject.create();

        Disposable d1 = firstPresenter.bootstrapPrepareAndShowDialogSigned(first);
        assertTrue(first.hasObservers());
        assertFalse(d1.isDisposed());

        Disposable d2 = secondPresenter.bootstrapPrepareAndShowDialogSigned(second);
        assertTrue(d1.isDisposed());
        assertFalse(first.hasObservers());
        assertTrue(second.hasObservers());
        assertFalse(d2.isDisposed());

        second.onNext(Collections.singletonList(new FakePlaylistInfo("Watch later", "WL", false)));
        shadowOf(Looper.getMainLooper()).idle();

        assertEquals(1, activity.showCount.get());
        controller.pause().stop().destroy();
    }

    @Test
    public void separateActivityOwnersRemainIndependent() throws Exception {
        ActivityController<RecordingDialogActivity> c1 =
                Robolectric.buildActivity(RecordingDialogActivity.class).create().start().resume();
        ActivityController<RecordingDialogActivity> c2 =
                Robolectric.buildActivity(RecordingDialogActivity.class).create().start().resume();

        VideoMenuPresenter p1 = newMenuPresenter(c1.get(), makeVideo("vA"));
        VideoMenuPresenter p2 = newMenuPresenter(c2.get(), makeVideo("vB"));

        PublishSubject<List<PlaylistInfo>> subjectA = PublishSubject.create();
        PublishSubject<List<PlaylistInfo>> subjectB = PublishSubject.create();

        Disposable dA = p1.bootstrapPrepareAndShowDialogSigned(subjectA);
        Disposable dB = p2.bootstrapPrepareAndShowDialogSigned(subjectB);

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
    public void activityDestructionBeforeResponsePreventsDialogDisplay() throws Exception {
        ActivityController<RecordingDialogActivity> controller =
                Robolectric.buildActivity(RecordingDialogActivity.class).create().start().resume();
        RecordingDialogActivity activity = controller.get();
        AppDialogPresenter.instance(activity).setView(activity);

        VideoMenuPresenter presenter = newMenuPresenter(activity, makeVideo("v2"));
        PublishSubject<List<PlaylistInfo>> subject = PublishSubject.create();
        Disposable disposable = presenter.bootstrapPrepareAndShowDialogSigned(subject);
        assertTrue(subject.hasObservers());

        controller.pause().stop().destroy();

        assertTrue(disposable.isDisposed());
        assertFalse(subject.hasObservers());

        subject.onNext(Collections.singletonList(new FakePlaylistInfo("Favorites", "PL_1", false)));
        shadowOf(Looper.getMainLooper()).idle();

        assertEquals(0, activity.showCount.get());
    }

    @Test
    public void backgroundEmissionDisplaysDialogOnMainThread() throws Exception {
        ActivityController<RecordingDialogActivity> controller =
                Robolectric.buildActivity(RecordingDialogActivity.class).create().start().resume();
        RecordingDialogActivity activity = controller.get();
        AppDialogPresenter.instance(activity).setView(activity);

        VideoMenuPresenter presenter = newMenuPresenter(activity, makeVideo("v3"));
        PublishSubject<List<PlaylistInfo>> subject = PublishSubject.create();
        presenter.bootstrapPrepareAndShowDialogSigned(subject);

        CountDownLatch emitted = new CountDownLatch(1);
        Thread bg = new Thread(() -> {
            subject.onNext(Collections.singletonList(new FakePlaylistInfo("Roadtrip", "PL_BG", false)));
            emitted.countDown();
        });
        bg.start();
        assertTrue(emitted.await(5, TimeUnit.SECONDS));

        shadowOf(Looper.getMainLooper()).idle();

        assertEquals(1, activity.showCount.get());
        assertTrue(activity.shownOnMainThread.get());
        assertFalse(activity.lastCategories.isEmpty());
        controller.pause().stop().destroy();
    }

    @Test
    public void supersededEmissionQueuedBeforeReplacementDoesNotShowDialogOrRemoveNewerRequest() throws Exception {
        ActivityController<RecordingDialogActivity> controller =
                Robolectric.buildActivity(RecordingDialogActivity.class).create().start().resume();
        RecordingDialogActivity activity = controller.get();
        AppDialogPresenter.instance(activity).setView(activity);

        Video video = makeVideo("v_stale");
        VideoMenuPresenter firstPresenter = newMenuPresenter(activity, video);
        VideoMenuPresenter secondPresenter = newMenuPresenter(activity, video);

        PublishSubject<List<PlaylistInfo>> first = PublishSubject.create();
        PublishSubject<List<PlaylistInfo>> second = PublishSubject.create();

        Disposable d1 = firstPresenter.bootstrapPrepareAndShowDialogSigned(first);
        // Queue an emission on first before draining the main looper, then immediately replace it.
        first.onNext(Collections.singletonList(new FakePlaylistInfo("Stale", "PL_STALE", false)));
        Disposable d2 = secondPresenter.bootstrapPrepareAndShowDialogSigned(second);
        assertTrue(d1.isDisposed());

        // Drain the queued emission from first: must not show a dialog or cancel/remove second.
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(0, activity.showCount.get());
        assertTrue(second.hasObservers());
        assertFalse(d2.isDisposed());

        second.onNext(Collections.singletonList(new FakePlaylistInfo("Fresh", "PL_FRESH", false)));
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(1, activity.showCount.get());
        controller.pause().stop().destroy();
    }

    @Test
    public void errorEmissionCleansUpPendingRequestAndSkipsInvalidActivity() throws Exception {
        ActivityController<RecordingDialogActivity> controller =
                Robolectric.buildActivity(RecordingDialogActivity.class).create().start().resume();
        RecordingDialogActivity activity = controller.get();
        AppDialogPresenter.instance(activity).setView(activity);

        VideoMenuPresenter presenter = newMenuPresenter(activity, makeVideo("v_err"));
        PublishSubject<List<PlaylistInfo>> subject = PublishSubject.create();
        Disposable disposable = presenter.bootstrapPrepareAndShowDialogSigned(subject);

        subject.onError(new RuntimeException("network failure"));
        shadowOf(Looper.getMainLooper()).idle();

        assertTrue(disposable.isDisposed());
        assertFalse(subject.hasObservers());
        assertEquals(0, activity.showCount.get());

        controller.pause().stop().destroy();
    }

    @Test
    public void publicShowMenuEntryPointWorksForUnsignedDialogPath() {
        ActivityController<RecordingDialogActivity> controller =
                Robolectric.buildActivity(RecordingDialogActivity.class).create().start().resume();
        RecordingDialogActivity activity = controller.get();
        AppDialogPresenter.instance(activity).setView(activity);

        MainUIData uiData = MainUIData.instance(activity);
        uiData.setMenuItemEnabled(MainUIData.MENU_ITEM_OPEN_CHANNEL);

        VideoMenuPresenter presenter = VideoMenuPresenter.instance(activity);
        Video video = makeVideo("v_unsigned");
        video.channelId = "UC_123";
        presenter.showMenu(video);

        assertEquals(1, activity.showCount.get());
        assertFalse(activity.lastCategories.isEmpty());
        controller.pause().stop().destroy();
    }
}
