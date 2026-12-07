package com.newtube.mobile.ui.playback;

import static org.junit.Assert.assertEquals;

import android.app.Application;
import android.content.Context;
import android.widget.TextView;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.ConscryptMode;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, application = Application.class)
@ConscryptMode(ConscryptMode.Mode.OFF)
public class ShortsOverlayCounterTest {

    private static final class CountingTextView extends TextView {
        int setTextCalls;

        CountingTextView(Context context) {
            super(context);
        }

        @Override
        public void setText(CharSequence text, BufferType type) {
            setTextCalls++;
            super.setText(text, type);
        }
    }

    @Test
    public void formatsDecimalsAndSkipsUnchangedFrames() {
        CountingTextView view = new CountingTextView(RuntimeEnvironment.getApplication());
        ShortsOverlay.CountUp counter = new ShortsOverlay.CountUp(view);
        view.setTextCalls = 0;

        CharSequence source = "2.7K";
        counter.applyFrame(source, 0, 3, 2.7, 1, '.', ',', false, 0f);
        assertEquals("0.0K", view.getText().toString());
        assertEquals(1, view.setTextCalls);

        // Same formatted result -> should skip setText
        counter.applyFrame(source, 0, 3, 2.7, 1, '.', ',', false, 0.01f);
        assertEquals("0.0K", view.getText().toString());
        assertEquals(1, view.setTextCalls);

        counter.applyFrame(source, 0, 3, 2.7, 1, '.', ',', false, 0.5f);
        assertEquals("1.4K", view.getText().toString());
        assertEquals(2, view.setTextCalls);

        counter.applyFrame(source, 0, 3, 2.7, 1, '.', ',', false, 1f);
        assertEquals("2.7K", view.getText().toString());
        assertEquals(3, view.setTextCalls);

        // Repeated final frame -> should skip setText
        counter.applyFrame(source, 0, 3, 2.7, 1, '.', ',', false, 1f);
        assertEquals(3, view.setTextCalls);
    }

    @Test
    public void formatsGroupingAndCommaDecimalMarkers() {
        CountingTextView view = new CountingTextView(RuntimeEnvironment.getApplication());
        ShortsOverlay.CountUp counter = new ShortsOverlay.CountUp(view);

        counter.applyFrame("1,234 likes", 0, 5, 1234.0, 0, '.', ',', true, 0.5f);
        assertEquals("617 likes", view.getText().toString());

        counter.applyFrame("1,234 likes", 0, 5, 1234.0, 0, '.', ',', true, 0.9f);
        assertEquals("1,111 likes", view.getText().toString());

        counter.applyFrame("2,7M", 0, 3, 2.7, 1, ',', '.', false, 0.5f);
        assertEquals("1,4M", view.getText().toString());
    }

    @Test
    public void subsequentShowForSameVideoUpdatesWithoutRestartingAnimation() {
        CountingTextView view = new CountingTextView(RuntimeEnvironment.getApplication());
        ShortsOverlay.CountUp counter = new ShortsOverlay.CountUp(view);

        counter.show("10", "vid1");
        counter.cancel();
        counter.show("11", "vid1");
        assertEquals("11", view.getText().toString());
    }
}
