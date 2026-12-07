package com.newtube.mobile.ui.search;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.Activity;
import android.app.Application;
import android.content.Intent;
import android.os.Bundle;
import android.widget.EditText;

import com.liskovsoft.smartyoutubetv2.common.app.presenters.SearchPresenter;
import com.liskovsoft.smartyoutubetv2.tv.R;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.ConscryptMode;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.disposables.Disposable;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, application = Application.class)
@ConscryptMode(ConscryptMode.Mode.OFF)
public class MobileSearchPlaylistStateTest {

    @Test
    public void playlistAddStateIsInstanceScopedAndDoesNotLeakToNormalSearch() throws Exception {
        Application app = RuntimeEnvironment.getApplication();
        Intent addIntent = new Intent(app, MobileSearchActivity.class);
        addIntent.putExtra(MobileSearchActivity.EXTRA_ADD_PLAYLIST_ID, "PL_123");
        addIntent.putExtra(MobileSearchActivity.EXTRA_ADD_PLAYLIST_TITLE, "Favorites");

        ActivityController<MobileSearchActivity> addController =
                Robolectric.buildActivity(MobileSearchActivity.class, addIntent).create().start().resume();
        MobileSearchActivity addActivity = addController.get();

        EditText addInput = addActivity.findViewById(R.id.mobile_search_input);
        assertNotNull(addInput);
        assertEquals(addActivity.getString(R.string.mobile_playlist_add_hint, "Favorites"),
                addInput.getHint().toString());
        assertEquals("PL_123", getField(addActivity, "mAddPlaylistId"));

        // Pause without finishing (e.g., user switches tasks or opens another search).
        addController.pause();

        ActivityController<MobileSearchActivity> normalController =
                Robolectric.buildActivity(MobileSearchActivity.class, new Intent(app, MobileSearchActivity.class))
                        .create().start().resume();
        MobileSearchActivity normalActivity = normalController.get();

        EditText normalInput = normalActivity.findViewById(R.id.mobile_search_input);
        assertNotNull(normalInput);
        assertNull(getField(normalActivity, "mAddPlaylistId"));
        assertNull(getField(normalActivity, "mAddPlaylistTitle"));
        assertEquals(normalActivity.getString(R.string.mobile_search_hint),
                normalInput.getHint().toString());

        normalController.pause().stop().destroy();
        addController.stop().destroy();
    }

    @Test
    public void savedInstanceStateRestoresPlaylistAddStateAndResultAcrossRecreation() throws Exception {
        Application app = RuntimeEnvironment.getApplication();
        Intent addIntent = new Intent(app, MobileSearchActivity.class);
        addIntent.putExtra(MobileSearchActivity.EXTRA_ADD_PLAYLIST_ID, "PL_SAVE");
        addIntent.putExtra(MobileSearchActivity.EXTRA_ADD_PLAYLIST_TITLE, "Roadtrip");

        ActivityController<MobileSearchActivity> controller =
                Robolectric.buildActivity(MobileSearchActivity.class, addIntent).create().start().resume();
        MobileSearchActivity activity = controller.get();

        setField(activity, "mPlaylistAdded", true);
        Method setResultMethod = MobileSearchActivity.class.getDeclaredMethod("setPlaylistAddedResult");
        setResultMethod.setAccessible(true);
        setResultMethod.invoke(activity);

        Bundle savedState = new Bundle();
        controller.saveInstanceState(savedState);
        controller.pause().stop().destroy();

        // Recreate with a plain Intent + savedState to confirm restoration comes from savedInstanceState.
        ActivityController<MobileSearchActivity> recreatedController =
                Robolectric.buildActivity(MobileSearchActivity.class, new Intent(app, MobileSearchActivity.class))
                        .create(savedState).start().resume();
        MobileSearchActivity recreated = recreatedController.get();

        assertEquals("PL_SAVE", getField(recreated, "mAddPlaylistId"));
        assertEquals("Roadtrip", getField(recreated, "mAddPlaylistTitle"));
        assertEquals(Boolean.TRUE, getField(recreated, "mPlaylistAdded"));

        EditText recreatedInput = recreated.findViewById(R.id.mobile_search_input);
        assertNotNull(recreatedInput);
        assertEquals(recreated.getString(R.string.mobile_playlist_add_hint, "Roadtrip"),
                recreatedInput.getHint().toString());
        assertEquals(Activity.RESULT_OK, shadowOf(recreated).getResultCode());
        Intent resultData = shadowOf(recreated).getResultIntent();
        assertNotNull(resultData);
        assertTrue(resultData.getBooleanExtra(MobileSearchActivity.EXTRA_PLAYLIST_ADDED, false));
        assertEquals("PL_SAVE", resultData.getStringExtra(MobileSearchActivity.EXTRA_ADD_PLAYLIST_ID));

        // New singleTop normal-search Intent must clear playlist-add mode.
        recreatedController.newIntent(new Intent(app, MobileSearchActivity.class));
        assertNull(getField(recreated, "mAddPlaylistId"));
        assertNull(getField(recreated, "mAddPlaylistTitle"));
        assertEquals(Boolean.FALSE, getField(recreated, "mPlaylistAdded"));
        assertEquals(recreated.getString(R.string.mobile_search_hint),
                recreatedInput.getHint().toString());

        recreatedController.pause().stop().destroy();
    }

    @Test
    public void onDestroyDisposesInFlightPlaylistAddSubscription() throws Exception {
        Application app = RuntimeEnvironment.getApplication();
        Intent addIntent = new Intent(app, MobileSearchActivity.class);
        addIntent.putExtra(MobileSearchActivity.EXTRA_ADD_PLAYLIST_ID, "PL_RX");
        addIntent.putExtra(MobileSearchActivity.EXTRA_ADD_PLAYLIST_TITLE, "Chill");

        ActivityController<MobileSearchActivity> controller =
                Robolectric.buildActivity(MobileSearchActivity.class, addIntent).create().start().resume();
        MobileSearchActivity activity = controller.get();

        Disposable inFlight = new CompositeDisposable();
        assertFalse(inFlight.isDisposed());
        setField(activity, "mAddToPlaylistAction", inFlight);

        controller.pause().stop().destroy();
        assertTrue(inFlight.isDisposed());
        assertNull(getField(activity, "mAddToPlaylistAction"));
    }

    @Test
    public void playlistAddLaunchResetsStaleSearchPresenterState() throws Exception {
        Application app = RuntimeEnvironment.getApplication();
        SearchPresenter presenter = SearchPresenter.instance(app);
        // Simulate stale state left on singleton SearchPresenter from an un-finished search.
        setField(presenter, "mSearchText", "stale_query");
        setField(presenter, "mIsVoice", true);
        setField(presenter, "mStartPlay", true);

        Intent addIntent = new Intent(app, MobileSearchActivity.class);
        addIntent.putExtra(MobileSearchActivity.EXTRA_ADD_PLAYLIST_ID, "PL_FRESH");
        addIntent.putExtra(MobileSearchActivity.EXTRA_ADD_PLAYLIST_TITLE, "Watch later");

        ActivityController<MobileSearchActivity> controller =
                Robolectric.buildActivity(MobileSearchActivity.class, addIntent).create().start().resume();
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();

        MobileSearchActivity activity = controller.get();
        EditText input = activity.findViewById(R.id.mobile_search_input);
        assertNotNull(input);
        assertEquals("", input.getText().toString());
        assertNull(getField(presenter, "mSearchText"));
        assertEquals(Boolean.FALSE, getField(presenter, "mIsVoice"));
        assertEquals(Boolean.FALSE, getField(presenter, "mStartPlay"));

        controller.pause().stop().destroy();
    }

    @Test
    public void staticPlaylistStateFieldsAreRemoved() {
        for (Field field : MobileSearchActivity.class.getDeclaredFields()) {
            String name = field.getName();
            assertFalse("Static field must be removed: " + name,
                    "sAddPlaylistId".equals(name) || "sAddPlaylistTitle".equals(name) || "sAddedTo".equals(name));
        }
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
