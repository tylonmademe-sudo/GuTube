package com.newtube.mobile.ui.common;

import android.app.ActivityManager;
import android.content.Context;
import android.os.Build;
import android.os.PowerManager;

import androidx.annotation.NonNull;

/**
 * Capability-based adaptive performance policy across Entry (3-4 GB), Budget (4-6 GB),
 * and Flagship (8 GB+, high refresh) Android hardware.
 */
public final class DevicePerformancePolicy {

    public enum Tier {
        ENTRY,
        BUDGET,
        FLAGSHIP
    }

    private static volatile Tier sCachedTier;

    private DevicePerformancePolicy() {
    }

    public static Tier tier(@NonNull Context context) {
        Tier cached = sCachedTier;
        if (cached != null) {
            return cached;
        }
        Context app = context.getApplicationContext();
        ActivityManager am = (ActivityManager) app.getSystemService(Context.ACTIVITY_SERVICE);
        boolean lowRam = am != null && am.isLowRamDevice();
        long totalMem = 0L;
        if (am != null) {
            ActivityManager.MemoryInfo info = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(info);
            totalMem = info.totalMem;
        }
        Tier computed = classify(lowRam, totalMem, Runtime.getRuntime().availableProcessors());
        sCachedTier = computed;
        return computed;
    }

    static Tier classify(boolean lowRam, long totalMemBytes, int cpuCores) {
        if (lowRam || (totalMemBytes > 0L && totalMemBytes <= 4_200_000_000L) || cpuCores < 6) {
            return Tier.ENTRY;
        }
        if (totalMemBytes > 0L && totalMemBytes <= 6_500_000_000L) {
            return Tier.BUDGET;
        }
        return Tier.FLAGSHIP;
    }

    public static boolean isEntry(@NonNull Context context) {
        return tier(context) == Tier.ENTRY;
    }

    public static boolean isThermallyThrottled(@NonNull Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return false;
        }
        PowerManager pm = (PowerManager) context.getApplicationContext().getSystemService(Context.POWER_SERVICE);
        return pm != null && pm.getCurrentThermalStatus() >= PowerManager.THERMAL_STATUS_SEVERE;
    }

    public static boolean allowLiveGlassBlur(@NonNull Context context) {
        return !BatterySaver.lite() && tier(context) != Tier.ENTRY && !isThermallyThrottled(context);
    }

    public static boolean allowAgslShaders(@NonNull Context context) {
        return !BatterySaver.lite() && tier(context) == Tier.FLAGSHIP && !isThermallyThrottled(context);
    }

    public static boolean allowAmbientGlowByDefault(@NonNull Context context) {
        return tier(context) != Tier.ENTRY;
    }

    public static float glideMemoryCacheScreens(@NonNull Context context) {
        switch (tier(context)) {
            case ENTRY:
                return 1.5f;
            case BUDGET:
                return 2.0f;
            case FLAGSHIP:
            default:
                return 3.0f;
        }
    }

    public static int glideSourceThreads(@NonNull Context context) {
        switch (tier(context)) {
            case ENTRY:
                return 2;
            case BUDGET:
                return 3;
            case FLAGSHIP:
            default:
                return 4;
        }
    }

    public static boolean preferRgb565Thumbnails(@NonNull Context context) {
        return tier(context) != Tier.FLAGSHIP;
    }
}
