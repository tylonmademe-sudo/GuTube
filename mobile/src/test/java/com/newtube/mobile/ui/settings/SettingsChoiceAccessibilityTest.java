package com.newtube.mobile.ui.settings;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.Application;
import android.app.Dialog;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.RadioButton;

import androidx.fragment.app.FragmentActivity;

import com.liskovsoft.smartyoutubetv2.tv.R;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.ConscryptMode;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicInteger;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, application = Application.class)
@ConscryptMode(ConscryptMode.Mode.OFF)
public class SettingsChoiceAccessibilityTest {

    @Test
    public void choiceDialogRowsExposeRadioCheckedStateAndPreserveSelection() throws Exception {
        ActivityController<FragmentActivity> controller =
                Robolectric.buildActivity(FragmentActivity.class).create().start().resume();
        FragmentActivity activity = controller.get();
        activity.setTheme(R.style.Theme_NewTube);

        SettingsPageFragment fragment = SettingsPageFragment.newInstance(SettingsPages.ROOT);
        activity.getSupportFragmentManager()
                .beginTransaction()
                .add(android.R.id.content, fragment)
                .commitNow();

        AtomicInteger current = new AtomicInteger(1);
        AtomicInteger picked = new AtomicInteger(-1);
        SettingsRow row = SettingsRow.<Integer>choice("Choice Title")
                .option("Option 0", 0)
                .option("Option 1", 1)
                .option("Option 2", 2)
                .bind(current::get, val -> {
                    picked.set(val);
                    current.set(val);
                });

        Method showChoice = SettingsPageFragment.class.getDeclaredMethod("showChoiceDialog", SettingsRow.class);
        showChoice.setAccessible(true);
        showChoice.invoke(fragment, row);
        shadowOf(Looper.getMainLooper()).idle();

        Field dialogField = SettingsPageFragment.class.getDeclaredField("mDialog");
        dialogField.setAccessible(true);
        Dialog dialog = (Dialog) dialogField.get(fragment);
        assertNotNull(dialog);
        assertTrue(dialog.isShowing());

        ViewGroup list = dialog.findViewById(R.id.speed_sheet_list);
        assertNotNull(list);
        assertEquals(3, list.getChildCount());

        for (int i = 0; i < 3; i++) {
            View item = list.getChildAt(i);
            AccessibilityNodeInfo info = AccessibilityNodeInfo.obtain();
            item.onInitializeAccessibilityNodeInfo(info);
            assertEquals(RadioButton.class.getName(), info.getClassName().toString());
            assertTrue(info.isCheckable());
            assertEquals(i == 1, info.isChecked());
            info.recycle();
        }

        // Click option 2 -> dismisses dialog and persists selection.
        list.getChildAt(2).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(2, picked.get());
        assertFalse(dialog.isShowing());

        controller.pause().stop().destroy();
    }
}
