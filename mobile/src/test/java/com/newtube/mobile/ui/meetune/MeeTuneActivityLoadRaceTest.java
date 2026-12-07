package com.newtube.mobile.ui.meetune;

import android.app.Application;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.ConscryptMode;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, application = Application.class)
@ConscryptMode(ConscryptMode.Mode.OFF)
public class MeeTuneActivityLoadRaceTest {
    @Test
    public void retryAction_retriesTheSamePageOnEveryTap() {
        MeeTuneActivity.Page page = new MeeTuneActivity.Page(1);
        page.browseId = "FEmusic_explore";
        page.title = "Explore";
        AtomicInteger calls = new AtomicInteger();

        Runnable retry = MeeTuneActivity.retryAction(page, retriedPage -> {
            assertSame(page, retriedPage);
            assertEquals("FEmusic_explore", retriedPage.browseId);
            assertEquals("Explore", retriedPage.title);
            calls.incrementAndGet();
        });

        retry.run();
        retry.run();

        assertEquals("Repeated failures must leave Retry usable", 2, calls.get());
    }

    @Test
    public void duplicateChipVisit_adoptsRequestForCurrentGeneration() {
        Map<String, MeeTuneActivity.ChipRequest> requests = new HashMap<>();
        MeeTuneActivity.ChipRequest original = MeeTuneActivity.startOrAdoptChipRequest(
                requests, "acct|HOME|p:relax", 10, 2, 4L, "acct");

        MeeTuneActivity.ChipRequest duplicate = MeeTuneActivity.startOrAdoptChipRequest(
                requests, "acct|HOME|p:relax", 11, 2, 4L, "acct");

        assertNotNull(original);
        assertNull("A duplicate must share the in-flight request", duplicate);
        assertTrue("The original response can now complete the current visit",
                MeeTuneActivity.takeCurrentChipRequest(requests, "acct|HOME|p:relax", original,
                        11, 2, 4L, "acct"));
        assertTrue(requests.isEmpty());
    }

    @Test
    public void staleChipResponse_cannotConsumeReplacementOrOverwriteNewerGeneration() {
        Map<String, MeeTuneActivity.ChipRequest> requests = new HashMap<>();
        MeeTuneActivity.ChipRequest oldRequest = MeeTuneActivity.startOrAdoptChipRequest(
                requests, "acct|HOME|p:relax", 10, 2, 4L, "acct");
        MeeTuneActivity.ChipRequest newSessionRequest = MeeTuneActivity.startOrAdoptChipRequest(
                requests, "acct|HOME|p:relax", 12, 2, 5L, "acct");

        assertNotNull(newSessionRequest);
        assertFalse("An obsolete response must not remove the replacement request",
                MeeTuneActivity.takeCurrentChipRequest(requests, "acct|HOME|p:relax", oldRequest,
                        12, 2, 5L, "acct"));
        assertSame(newSessionRequest, requests.get("acct|HOME|p:relax"));
        assertFalse("A response for an older page generation is stale",
                MeeTuneActivity.takeCurrentChipRequest(requests, "acct|HOME|p:relax", newSessionRequest,
                        13, 2, 5L, "acct"));
        assertTrue(requests.isEmpty());
    }
}
