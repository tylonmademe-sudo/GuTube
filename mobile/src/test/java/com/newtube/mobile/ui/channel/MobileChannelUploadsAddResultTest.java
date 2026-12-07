package com.newtube.mobile.ui.channel;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.robolectric.Shadows.shadowOf;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.Intent;

import androidx.activity.result.ActivityResultLauncher;

import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.ChannelUploadsPresenter;
import com.newtube.mobile.ui.search.MobileSearchActivity;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.ConscryptMode;
import org.robolectric.shadows.ShadowActivity;

import java.lang.reflect.Field;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, application = Application.class)
@ConscryptMode(ConscryptMode.Mode.OFF)
public class MobileChannelUploadsAddResultTest {

    private static final class RecordingPresenter extends ChannelUploadsPresenter {
        int reloadCalls;
        boolean lastKeepContent;
        private final Video mOpener;

        RecordingPresenter(Context context, String playlistId) {
            super(context);
            mOpener = new Video();
            mOpener.playlistId = playlistId;
        }

        @Override
        public Video getChannel() {
            return mOpener;
        }

        @Override
        public boolean reload(boolean keepContentUntilLoaded) {
            reloadCalls++;
            lastKeepContent = keepContentUntilLoaded;
            return true;
        }
    }

    @Test
    public void resultOkWithMatchingPlaylistAndAddedExtraTriggersReloadOnce() throws Exception {
        Application app = RuntimeEnvironment.getApplication();
        ActivityController<MobileChannelUploadsActivity> controller =
                Robolectric.buildActivity(MobileChannelUploadsActivity.class).create().start().resume();
        MobileChannelUploadsActivity activity = controller.get();

        RecordingPresenter presenter = new RecordingPresenter(app, "PL_MATCH");
        setField(activity, "mPresenter", presenter);

        Intent resultData = new Intent();
        resultData.putExtra(MobileSearchActivity.EXTRA_PLAYLIST_ADDED, true);
        resultData.putExtra(MobileSearchActivity.EXTRA_ADD_PLAYLIST_ID, "PL_MATCH");

        launchAndDeliverResult(activity, Activity.RESULT_OK, resultData);

        assertEquals(1, presenter.reloadCalls);
        controller.pause().stop().destroy();
    }

    @Test
    public void resultCanceledDoesNotTriggerReload() throws Exception {
        Application app = RuntimeEnvironment.getApplication();
        ActivityController<MobileChannelUploadsActivity> controller =
                Robolectric.buildActivity(MobileChannelUploadsActivity.class).create().start().resume();
        MobileChannelUploadsActivity activity = controller.get();

        RecordingPresenter presenter = new RecordingPresenter(app, "PL_MATCH");
        setField(activity, "mPresenter", presenter);

        Intent resultData = new Intent();
        resultData.putExtra(MobileSearchActivity.EXTRA_PLAYLIST_ADDED, true);
        resultData.putExtra(MobileSearchActivity.EXTRA_ADD_PLAYLIST_ID, "PL_MATCH");

        launchAndDeliverResult(activity, Activity.RESULT_CANCELED, resultData);

        assertEquals(0, presenter.reloadCalls);
        controller.pause().stop().destroy();
    }

    @Test
    public void mismatchedPlaylistIdDoesNotTriggerReload() throws Exception {
        Application app = RuntimeEnvironment.getApplication();
        ActivityController<MobileChannelUploadsActivity> controller =
                Robolectric.buildActivity(MobileChannelUploadsActivity.class).create().start().resume();
        MobileChannelUploadsActivity activity = controller.get();

        RecordingPresenter presenter = new RecordingPresenter(app, "PL_CURRENT");
        setField(activity, "mPresenter", presenter);

        Intent resultData = new Intent();
        resultData.putExtra(MobileSearchActivity.EXTRA_PLAYLIST_ADDED, true);
        resultData.putExtra(MobileSearchActivity.EXTRA_ADD_PLAYLIST_ID, "PL_OTHER");

        launchAndDeliverResult(activity, Activity.RESULT_OK, resultData);

        assertEquals(0, presenter.reloadCalls);
        controller.pause().stop().destroy();
    }

    @Test
    public void missingResultIntentOrMissingExtrasDoesNotTriggerReload() throws Exception {
        Application app = RuntimeEnvironment.getApplication();
        ActivityController<MobileChannelUploadsActivity> controller =
                Robolectric.buildActivity(MobileChannelUploadsActivity.class).create().start().resume();
        MobileChannelUploadsActivity activity = controller.get();

        RecordingPresenter presenter = new RecordingPresenter(app, "PL_CURRENT");
        setField(activity, "mPresenter", presenter);

        launchAndDeliverResult(activity, Activity.RESULT_OK, null);
        launchAndDeliverResult(activity, Activity.RESULT_OK, new Intent());

        assertEquals(0, presenter.reloadCalls);
        controller.pause().stop().destroy();
    }

    @Test
    public void playlistBusyGuardPreventsReload() throws Exception {
        Application app = RuntimeEnvironment.getApplication();
        ActivityController<MobileChannelUploadsActivity> controller =
                Robolectric.buildActivity(MobileChannelUploadsActivity.class).create().start().resume();
        MobileChannelUploadsActivity activity = controller.get();

        RecordingPresenter presenter = new RecordingPresenter(app, "PL_BUSY");
        setField(activity, "mPresenter", presenter);
        setField(activity, "mQueueingDownloads", true);

        Intent resultData = new Intent();
        resultData.putExtra(MobileSearchActivity.EXTRA_PLAYLIST_ADDED, true);
        resultData.putExtra(MobileSearchActivity.EXTRA_ADD_PLAYLIST_ID, "PL_BUSY");

        launchAndDeliverResult(activity, Activity.RESULT_OK, resultData);

        assertEquals(0, presenter.reloadCalls);
        controller.pause().stop().destroy();
    }

    @SuppressWarnings("unchecked")
    private static void launchAndDeliverResult(
            MobileChannelUploadsActivity activity, int resultCode, Intent resultData) throws Exception {
        ActivityResultLauncher<Intent> launcher =
                (ActivityResultLauncher<Intent>) getField(activity, "mAddVideosLauncher");
        launcher.launch(new Intent(activity, MobileSearchActivity.class));
        ShadowActivity.IntentForResult started = shadowOf(activity).getNextStartedActivityForResult();
        assertNotNull(started);
        shadowOf(activity).receiveResult(started.intent, resultCode, resultData);
    }

    private static Object getField(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
}
