package io.github.bags156.hyundailock.core;

/**
 * The outside temperature for the launcher's "Your apps" strip, from the place the climate
 * schedules already use: "43°" over the place's name. Pure, so it's tested without a phone.
 */
public final class WeatherSignal {
    public static final String ID = "weather";
    public static final String TITLE = "Weather";
    /** Older than this, the temperature shows as a dash rather than passing for now. */
    public static final long STALE_MS = 3 * 60 * 60_000L;
    /** Tapping the temperature opens your phone's weather app rather than this one. */
    public static final String OPENS = "weather";

    public final String value;
    public final String caption;
    public final String detail;
    public final String state;

    private WeatherSignal(String value, String caption, String detail, String state) {
        this.value = value;
        this.caption = caption;
        this.detail = detail;
        this.state = state;
    }

    /** Null when no place is set: nothing to show. */
    public static WeatherSignal of(Weather.Place place, Double tempF, long at, long now) {
        if (place == null) {
            return null;
        }
        String name = place.name.isEmpty() ? null : place.name;
        if (tempF == null || at <= 0 || now - at > STALE_MS) {
            return new WeatherSignal("—", name, place.label(), "idle");
        }
        return new WeatherSignal(Math.round(tempF) + "°", name, place.label(), "ok");
    }
}
