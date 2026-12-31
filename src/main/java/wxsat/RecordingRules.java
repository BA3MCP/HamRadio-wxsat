package wxsat;

/** Pure scheduling and key helpers for weather-satellite pass recording and auto-import (offline-testable, no MC imports). */
final class RecordingRules {
    /** Pre-AOS warm-up window start (bounded 0..50 s so pre-heat never consumes the row buffer before signal acquisition). */
    static long preHeatStartEpoch(long riseEpochSec, int preAosSeconds) {
        return riseEpochSec - Math.clamp(preAosSeconds, 0, 50);
    }

    /** Scheduled jobs keep retrying signal acquisition (while holding reservation power) up to rise + graceSeconds. */
    static boolean withinAcquireGrace(long nowEpochSec, long riseEpochSec, int graceSeconds) {
        return nowEpochSec < riseEpochSec + Math.clamp(graceSeconds, 30, 300);
    }

    /** Per-device pending-recording slot key so simultaneous jobs of one player never overwrite each other. */
    static String pendingSlotKey(String ownerUuid, long blockPosPacked, String unitSerial, int unitSlot) {
        return ownerUuid + ":" + blockPosPacked + ":" + unitSerial + ":" + unitSlot;
    }

    private RecordingRules() {}
}
