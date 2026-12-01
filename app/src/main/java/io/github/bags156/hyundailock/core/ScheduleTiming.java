package io.github.bags156.hyundailock.core;

/**
 * What to do when a schedule's alarm goes off. Some phones (OxygenOS among them) deliver
 * "exact" alarms a couple of minutes early, and an alarm can occasionally be delivered twice.
 */
public final class ScheduleTiming {

    private ScheduleTiming() {
    }

    /** Further ahead than this and the alarm is treated as misfired: set it again instead. */
    public static final long EARLY_LIMIT_MS = 10 * 60_000L;

    public enum Action {
        /** Run now (on time or late). */
        RUN,
        /** Arrived early: wait {@link Decision#waitMs}, then run. */
        WAIT,
        /** Much too early: set the alarm again. */
        REARM,
        /** This start already ran (or is waiting to): ignore. */
        DUPLICATE
    }

    public static final class Decision {
        public final Action action;
        public final long waitMs;

        Decision(Action action, long waitMs) {
            this.action = action;
            this.waitMs = waitMs;
        }
    }

    /**
     * @param now        current time
     * @param dueAt      the start this alarm was set for (0 if unknown, e.g. an alarm set by an
     *                   older version of the app)
     * @param lastHandled the latest start already handled for this schedule (0 if none)
     */
    public static Decision decide(long now, long dueAt, long lastHandled) {
        if (dueAt <= 0) {
            return new Decision(Action.RUN, 0);
        }
        if (lastHandled >= dueAt) {
            return new Decision(Action.DUPLICATE, 0);
        }
        long early = dueAt - now;
        if (early > EARLY_LIMIT_MS) {
            return new Decision(Action.REARM, 0);
        }
        if (early > 0) {
            return new Decision(Action.WAIT, early);
        }
        return new Decision(Action.RUN, 0);
    }
}
