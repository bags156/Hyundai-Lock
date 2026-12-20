package io.github.bags156.hyundailock.core;

/**
 * What the launcher's "Your apps" block shows for the car: one row of the signals contract
 * (title, value, detail, state, action). Pure, so it's tested without a phone.
 */
public final class CarSignal {

    public static final String ID = "car";
    public static final String TITLE = "Car";
    public static final String ACTION_LOCK = "Lock";

    public final String value;
    public final String detail;
    /** "ok", "attention", "busy" or "idle". */
    public final String state;
    /** "Lock", or null when there's nothing to do. */
    public final String action;
    /** A few words for the launcher's strip, like "12m ago" or "Door open"; null for the title. */
    public final String caption;

    private CarSignal(String value, String detail, String state, String action) {
        this(value, detail, state, action, null);
    }

    private CarSignal(String value, String detail, String state, String action, String caption) {
        this.value = value;
        this.detail = detail;
        this.state = state;
        this.action = action;
        this.caption = caption;
    }

    /**
     * @param ready signed in with a car chosen
     * @param busy the command in progress, like "Locking…", or null
     * @param status Hyundai's last saved status, or null
     * @param fetchedAt when that status was fetched (epoch ms), 0 if never
     * @param pendingDueAt when a counting-down auto-lock will run (epoch ms), 0 if none
     */
    public static CarSignal of(boolean ready, String busy, VehicleStatus status, long fetchedAt, long pendingDueAt, long now) {
        if (!ready) {
            return new CarSignal("Sign in", "Open Hyundai Lock", "idle", null);
        }
        if (busy != null) {
            return new CarSignal(busy, null, "busy", null);
        }
        // A counting-down auto-lock means MyHyundai just said the car was unlocked, even if
        // Hyundai's saved status hasn't caught up yet.
        if (pendingDueAt > now) {
            return new CarSignal("Unlocked", "Auto-lock in " + minutes(pendingDueAt - now), "attention", ACTION_LOCK,
                    "Locks in " + shortMinutes(pendingDueAt - now));
        }
        if (status == null || status.locked == null) {
            return new CarSignal("Unknown", "Open to check", "idle", ACTION_LOCK);
        }
        String opening = opening(status);
        // Every status says how old it is, so a stale "Locked" can't pass for a fresh one.
        if (!status.locked) {
            String note = Boolean.TRUE.equals(status.engineOn) ? "Engine on" : opening;
            return new CarSignal("Unlocked", withAge(note, fetchedAt, now), "attention", ACTION_LOCK,
                    note != null ? note : shortAgo(fetchedAt, now));
        }
        if (opening != null) {
            return new CarSignal("Locked", withAge(opening, fetchedAt, now), "attention", null, opening);
        }
        String note = Boolean.TRUE.equals(status.engineOn) ? "Engine on"
                : Boolean.TRUE.equals(status.climateOn) ? "Climate on"
                : null;
        return new CarSignal("Locked", withAge(note, fetchedAt, now), "ok", null,
                note != null ? note : shortAgo(fetchedAt, now));
    }

    /** "just now", "12m ago", "4h ago", "2d ago"; null if never fetched. */
    static String shortAgo(long fetchedAt, long now) {
        if (fetchedAt <= 0) return null;
        long min = Math.max(0, now - fetchedAt) / 60_000;
        if (min < 1) return "just now";
        if (min < 60) return min + "m ago";
        long hours = min / 60;
        if (hours < 24) return hours + "h ago";
        return (hours / 24) + "d ago";
    }

    private static String shortMinutes(long ms) {
        long min = Math.max(1, (ms + 59_999) / 60_000);
        return min + "m";
    }

    /** "Updated 5 min ago", or "Engine on · 5 min ago" with a note. */
    static String withAge(String note, long fetchedAt, long now) {
        String ago = ago(fetchedAt, now);
        if (note == null) return ago == null ? null : "Updated " + ago;
        return ago == null ? note : note + " · " + ago;
    }

    private static String opening(VehicleStatus s) {
        if (Boolean.TRUE.equals(s.anyDoorOpen)) return "Door open";
        if (Boolean.TRUE.equals(s.trunkOpen)) return "Trunk open";
        if (Boolean.TRUE.equals(s.hoodOpen)) return "Hood open";
        return null;
    }

    static String minutes(long ms) {
        long min = (ms + 59_999) / 60_000;
        return min <= 1 ? "1 min" : min + " min";
    }

    /** "just now", "5 min ago", "3 h ago", "2 days ago"; null if never fetched. */
    static String ago(long fetchedAt, long now) {
        if (fetchedAt <= 0) return null;
        long min = Math.max(0, now - fetchedAt) / 60_000;
        if (min < 1) return "just now";
        if (min < 60) return min + " min ago";
        long hours = min / 60;
        if (hours < 24) return hours + " h ago";
        long days = hours / 24;
        return days + (days == 1 ? " day ago" : " days ago");
    }
}
