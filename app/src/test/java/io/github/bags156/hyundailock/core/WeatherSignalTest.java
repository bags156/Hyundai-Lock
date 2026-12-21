package io.github.bags156.hyundailock.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class WeatherSignalTest {
    private static final long NOW = 1_800_000_000_000L;
    private static final long MIN = 60_000L;
    private static final Weather.Place ROGERS = new Weather.Place("Rogers", "Arkansas", 36.33, -94.12);

    @Test
    public void temperatureOverThePlace() {
        WeatherSignal s = WeatherSignal.of(ROGERS, 42.6, NOW - 20 * MIN, NOW);
        assertEquals("43°", s.value);
        assertEquals("Rogers", s.caption);
        assertEquals("Rogers, Arkansas", s.detail);
        assertEquals("ok", s.state);
        assertEquals("-4°", WeatherSignal.of(ROGERS, -3.7, NOW, NOW).value);
        // a tap on the temperature opens the phone's weather app
        assertEquals("weather", WeatherSignal.OPENS);
    }

    @Test
    public void staleOrMissingShowsADash() {
        WeatherSignal stale = WeatherSignal.of(ROGERS, 50.0, NOW - 4 * 60 * MIN, NOW);
        assertEquals("—", stale.value);
        assertEquals("idle", stale.state);
        assertEquals("—", WeatherSignal.of(ROGERS, null, 0, NOW).value);
    }

    @Test
    public void noPlaceNoRow() {
        assertNull(WeatherSignal.of(null, 50.0, NOW, NOW));
    }
}
