package com.newtube.mobile.ui.common;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class DevicePerformancePolicyTest {

    @Test
    public void classifiesEntryBudgetAndFlagshipTiers() {
        assertEquals(DevicePerformancePolicy.Tier.ENTRY,
                DevicePerformancePolicy.classify(true, 4_000_000_000L, 8));
        assertEquals(DevicePerformancePolicy.Tier.ENTRY,
                DevicePerformancePolicy.classify(false, 3_800_000_000L, 8));
        assertEquals(DevicePerformancePolicy.Tier.ENTRY,
                DevicePerformancePolicy.classify(false, 8_000_000_000L, 4));
        assertEquals(DevicePerformancePolicy.Tier.BUDGET,
                DevicePerformancePolicy.classify(false, 5_800_000_000L, 8));
        assertEquals(DevicePerformancePolicy.Tier.FLAGSHIP,
                DevicePerformancePolicy.classify(false, 11_400_000_000L, 8));
    }
}
