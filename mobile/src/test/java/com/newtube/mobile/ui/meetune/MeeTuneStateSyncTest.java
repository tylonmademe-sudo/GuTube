package com.newtube.mobile.ui.meetune;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

public class MeeTuneStateSyncTest {

    @Test
    public void invalidatePageRemovesCompositeKeysOnly() {
        MusicApi.PAGES.clear();
        MusicApi.PAGES.put("VLPL123|null|acctA", new Object[] {System.currentTimeMillis(), new JSONObject()});
        MusicApi.PAGES.put("VLPL123|param|acctB", new Object[] {System.currentTimeMillis(), new JSONObject()});
        MusicApi.PAGES.put("VLPL999|null|acctA", new Object[] {System.currentTimeMillis(), new JSONObject()});

        MusicApi.invalidatePage("VLPL123");

        assertFalse(MusicApi.PAGES.containsKey("VLPL123|null|acctA"));
        assertFalse(MusicApi.PAGES.containsKey("VLPL123|param|acctB"));
        assertTrue(MusicApi.PAGES.containsKey("VLPL999|null|acctA"));
        MusicApi.PAGES.clear();
    }

    @Test
    public void invalidateLikeCacheClearsMatchingVideoAcrossAccounts() {
        MeeTuneAccountBridge.LIKE_CACHE.clear();
        MeeTuneAccountBridge.LIKE_CACHE.put("acctA|vid_abc", Boolean.TRUE);
        MeeTuneAccountBridge.LIKE_CACHE.put("acctB|vid_abc", Boolean.FALSE);
        MeeTuneAccountBridge.LIKE_CACHE.put("acctA|vid_other", Boolean.TRUE);

        MeeTuneAccountBridge.invalidateLikeCache("vid_abc");

        assertFalse(MeeTuneAccountBridge.LIKE_CACHE.containsKey("acctA|vid_abc"));
        assertFalse(MeeTuneAccountBridge.LIKE_CACHE.containsKey("acctB|vid_abc"));
        assertTrue(MeeTuneAccountBridge.LIKE_CACHE.containsKey("acctA|vid_other"));
        MeeTuneAccountBridge.invalidateLikeCache(null);
        MeeTuneAccountBridge.LIKE_CACHE.clear();
    }
}
