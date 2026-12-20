package io.github.bags156.hyundailock.core;

/**
 * Walk-away lock: when your phone leaves the car's Bluetooth and doesn't come back for a minute
 * and a half, look at Hyundai's saved status and lock only if the car says it's unlocked and the
 * engine is off. Pure, so it's tested without a phone.
 */
public final class WalkAway {
    /** Long enough to ride out a restart or a quick trip back to the car. */
    public static final long DELAY_MS = 90_000;

    public enum Decision {
        LOCK(null),
        ALREADY_LOCKED("the car is already locked"),
        ENGINE_ON("the engine is running"),
        UNKNOWN("Hyundai doesn't say whether it's locked");

        /** Why it didn't lock, for the activity log; null for LOCK. */
        public final String reason;

        Decision(String reason) {
            this.reason = reason;
        }
    }

    private WalkAway() {
    }

    public static Decision decide(VehicleStatus status) {
        if (status == null || status.locked == null) {
            return Decision.UNKNOWN;
        }
        if (Boolean.TRUE.equals(status.engineOn)) {
            return Decision.ENGINE_ON;
        }
        return status.locked ? Decision.ALREADY_LOCKED : Decision.LOCK;
    }
}
