package com.newtube.mobile.gmie;

import android.database.sqlite.SQLiteDatabase;

import com.newtube.mobile.gmie.GmieModels.EventType;
import com.newtube.mobile.gmie.GmieModels.MusicEvent;
import com.newtube.mobile.gmie.GmieModels.Source;

/**
 * Test-only helper exposing package-private GMIE seeding utilities to cross-package tests.
 */
public final class GmieTestSeedHelper {
    private GmieTestSeedHelper() {
    }

    public static void ensureProfile(SQLiteDatabase db, String acct, long ts) {
        MusicEventTracker.ensureProfileExists(db, acct, ts);
    }

    public static void seedPositiveArtist(
            SQLiteDatabase db, String acct, String artistId, String artistName, String trackId, String title, long ts) {
        for (int i = 0; i < 3; i++) {
            MusicEventTracker.insertEventIfNew(db, new MusicEvent(
                    "ev_" + acct + "_" + trackId + "_" + i,
                    EventType.TRACK_LIKED,
                    trackId,
                    title,
                    artistId,
                    artistName,
                    null,
                    null,
                    null,
                    Source.PLAYER,
                    "s_" + trackId,
                    acct,
                    ts + i,
                    null));
        }
    }
}
