package com.jonkryl.homesession.ads;

/** Main-thread clock shared across activity recreation. Never holds views or user data. */
final class AdRetryPolicy {
    private static final long[] DELAYS_MS = {30_000L, 90_000L, 300_000L};
    private int failures;
    private long notBefore;

    /** A fresh visit can reopen an exhausted budget, but never override the deadline. */
    void onForeground() {
        if (failures == DELAYS_MS.length) failures = 0;
    }

    /** -1 means no more automatic requests this visit. Times use elapsedRealtime. */
    long remainingDelay(long now) {
        return failures == DELAYS_MS.length ? -1L : Math.max(0, notBefore - now);
    }

    /** Returns the attempt number, or zero when the caller must not issue a request. */
    int begin(long now) {
        if (remainingDelay(now) != 0) return 0;
        // A stop or rotation before any callback still counts as a request.
        notBefore = now + DELAYS_MS[0];
        return failures + 1;
    }

    void failed(long now) {
        if (failures < DELAYS_MS.length) notBefore = now + DELAYS_MS[failures++];
    }

    void succeeded() { failures = 0; }
}
