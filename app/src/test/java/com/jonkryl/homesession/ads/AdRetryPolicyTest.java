package com.jonkryl.homesession.ads;

import org.junit.Test;
import static org.junit.Assert.assertEquals;

public class AdRetryPolicyTest {
    @Test public void twoRetriesThenStopUntilAnotherVisitAndFiveMinuteCooldown() {
        AdRetryPolicy policy = new AdRetryPolicy();
        assertEquals(1, policy.begin(0));
        policy.failed(2);
        assertEquals(0, policy.begin(30_001));
        assertEquals(2, policy.begin(30_002));
        policy.failed(30_003);
        assertEquals(0, policy.begin(120_002));
        assertEquals(3, policy.begin(120_003));
        policy.failed(120_004);
        assertEquals(-1L, policy.remainingDelay(900_000));
        assertEquals(0, policy.begin(900_000));
    }

    @Test public void repeatedRestartsCannotEraseFailuresOrAdvanceADeadline() {
        AdRetryPolicy policy = new AdRetryPolicy();
        policy.begin(0);
        policy.failed(50);
        for (int i = 1; i < 50; i++) {
            policy.onForeground();
            assertEquals(0, policy.begin(i * 500L));
        }
        assertEquals(2, policy.begin(30_050));
        policy.failed(30_100);
        assertEquals(3, policy.begin(120_100));
        policy.failed(120_110);
        policy.onForeground();
        assertEquals(300_000L, policy.remainingDelay(120_110));
        assertEquals(0, policy.begin(420_109));
        assertEquals(1, policy.begin(420_110));
    }

    @Test public void cancellationAndSuccessfulLoadKeepTheMinimumRequestInterval() {
        AdRetryPolicy policy = new AdRetryPolicy();
        assertEquals(1, policy.begin(20));
        policy.onForeground();
        assertEquals(0, policy.begin(21));
        assertEquals(1, policy.begin(30_020));
        policy.failed(30_100);
        assertEquals(2, policy.begin(60_100));
        policy.succeeded();
        assertEquals(0, policy.begin(60_101));
        assertEquals(1, policy.begin(90_100));
    }

    @Test public void sdkRefreshFailureAfterSuccessfulRetryGetsAFullRecoveryBudget() {
        AdRetryPolicy policy = new AdRetryPolicy();
        policy.begin(0);
        policy.failed(0);
        assertEquals(2, policy.begin(30_000));
        policy.succeeded();
        policy.failed(130_000);
        assertEquals(30_000L, policy.remainingDelay(130_000));
        assertEquals(2, policy.begin(160_000));
    }
}
