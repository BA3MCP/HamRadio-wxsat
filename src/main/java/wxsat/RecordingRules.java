package wxsat;

/** Pure scheduling and key helpers for weather-satellite pass recording and auto-import (offline-testable, no MC imports). */
final class RecordingRules {
    /** Minimum sampled rows required to auto-decode and write into the gallery (partial or complete). */
    static final int MIN_ROWS = 4;
    /** Row SNR used when a row was sampled while the link had a hard failure (broken path, overload, detune). */
    static final double HARD_FAIL_ROW_SNR = -40.0;

    private RecordingRules() {}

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

    /** Only >= MIN_ROWS scans are decoded/saved; 0..3-row fragments are discarded cleanly with an updated status. */
    static boolean canSave(int rows) { return rows >= MIN_ROWS; }

    /** Brief hardware/power/path hiccups get a short observation window before a recording is aborted; signal fades never abort. */
    static long hardAbortGraceMs() { return 4_000L; }

    /** Hard link outage freezes the scan row clock: rows are not advanced during outage and skipped wall time is not caught up. */
    static boolean advanceRowsDuringOutage(long failSinceMs) { return failSinceMs < 0; }
    static long outagePauseShiftMs(long failSinceMs, long nowMs) { return failSinceMs < 0 ? 0 : Math.max(0, nowMs - failSinceMs); }

    /**
     * SNR fed into per-row decoding: healthy or faded signals use their real SNR so per-row FEC/APT sync models the fade;
     * rows sampled during a hard link outage use a very low bounded SNR so they render as dropped/corrupted lines.
     */
    static double rowSnr(boolean linkOk, boolean signalFade, double snr) {
        if (!linkOk && !signalFade) return HARD_FAIL_ROW_SNR;
        if (!Double.isFinite(snr)) return HARD_FAIL_ROW_SNR;
        return Math.max(HARD_FAIL_ROW_SNR, snr);
    }

    static int pageSize() { return Images.LIMIT; }

    static int pageCount(long total, int pageSize) {
        long ps = Math.max(1, pageSize);
        return (int) Math.max(1, (total + ps - 1) / ps);
    }

    static int clampPage(long requested, long total, int pageSize) {
        int pages = pageCount(total, pageSize);
        if (requested < 0) return 0;
        return (int) Math.min(requested, pages - 1);
    }

    /** Only the newest save for a device slot may update the slot's status, and never over an active recording. */
    static boolean mayUpdateStatus(boolean isLatestSave, boolean recordingNow) {
        return isLatestSave && !recordingNow;
    }
}
