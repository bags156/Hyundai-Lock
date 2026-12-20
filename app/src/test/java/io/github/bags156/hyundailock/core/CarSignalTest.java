package io.github.bags156.hyundailock.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class CarSignalTest {

    private static final long NOW = 1_800_000_000_000L;
    private static final long MIN = 60_000L;

    private static VehicleStatus status(Boolean locked, Boolean engine, Boolean door) {
        return new VehicleStatus(locked, engine, false, door, false, false, null);
    }

    @Test
    public void lockedCarIsCalmAndSaysHowOld() {
        CarSignal s = CarSignal.of(true, null, status(true, false, false), NOW - 5 * MIN, 0, NOW);
        assertEquals("Locked", s.value);
        assertEquals("Updated 5 min ago", s.detail);
        assertEquals("ok", s.state);
        assertNull(s.action);
        assertEquals("Updated 3 h ago", CarSignal.of(true, null, status(true, false, false), NOW - 190 * MIN, 0, NOW).detail);
        assertEquals("Updated 2 days ago", CarSignal.of(true, null, status(true, false, false), NOW - 49 * 60 * MIN, 0, NOW).detail);
        // Never fetched: nothing to say.
        assertNull(CarSignal.of(true, null, status(true, false, false), 0, 0, NOW).detail);
    }

    @Test
    public void unlockedCarNeedsYouAndOffersLock() {
        CarSignal s = CarSignal.of(true, null, status(false, false, false), NOW - MIN / 2, 0, NOW);
        assertEquals("Unlocked", s.value);
        assertEquals("attention", s.state);
        assertEquals("Lock", s.action);
        assertEquals("Updated just now", s.detail);
        assertEquals("Engine on · just now", CarSignal.of(true, null, status(false, true, false), NOW, 0, NOW).detail);
        assertEquals("Door open · 12 min ago", CarSignal.of(true, null, status(false, false, true), NOW - 12 * MIN, 0, NOW).detail);
    }

    @Test
    public void aCountdownWinsOverAStaleLockedStatus() {
        CarSignal s = CarSignal.of(true, null, status(true, false, false), NOW - 60 * MIN, NOW + 90_000, NOW);
        assertEquals("Unlocked", s.value);
        assertEquals("Auto-lock in 2 min", s.detail);
        assertEquals("Lock", s.action);
        assertEquals("Auto-lock in 1 min", CarSignal.of(true, null, null, 0, NOW + 20_000, NOW).detail);
    }

    @Test
    public void busySignedOutAndUnknown() {
        CarSignal busy = CarSignal.of(true, "Locking…", status(false, false, false), NOW, 0, NOW);
        assertEquals("Locking…", busy.value);
        assertEquals("busy", busy.state);
        assertNull(busy.action);
        CarSignal out = CarSignal.of(false, null, null, 0, 0, NOW);
        assertEquals("Sign in", out.value);
        assertNull(out.action);
        CarSignal unknown = CarSignal.of(true, null, null, 0, 0, NOW);
        assertEquals("Unknown", unknown.value);
        assertEquals("Lock", unknown.action);
        assertEquals("idle", unknown.state);
    }

    @Test
    public void lockedWithSomethingOpenStillNeedsYou() {
        CarSignal s = CarSignal.of(true, null, new VehicleStatus(true, false, false, false, true, false, null), NOW, 0, NOW);
        assertEquals("Locked", s.value);
        assertEquals("Trunk open · just now", s.detail);
        assertEquals("attention", s.state);
        assertNull(s.action);
    }

    @Test
    public void captionSaysHowFreshOrWhatsOpen() {
        assertEquals("12m ago", CarSignal.of(true, null, status(true, false, false), NOW - 12 * MIN, 0, NOW).caption);
        assertEquals("4h ago", CarSignal.of(true, null, status(true, false, false), NOW - 250 * MIN, 0, NOW).caption);
        assertEquals("2d ago", CarSignal.of(true, null, status(true, false, false), NOW - 49 * 60 * MIN, 0, NOW).caption);
        assertEquals("just now", CarSignal.of(true, null, status(false, false, false), NOW, 0, NOW).caption);
        assertEquals("Door open", CarSignal.of(true, null, status(true, false, true), NOW - 12 * MIN, 0, NOW).caption);
        assertEquals("Engine on", CarSignal.of(true, null, status(false, true, false), NOW, 0, NOW).caption);
        assertEquals("Locks in 3m", CarSignal.of(true, null, status(true, false, false), NOW, NOW + 150_000, NOW).caption);
        assertNull(CarSignal.of(true, "Locking…", status(true, false, false), NOW, 0, NOW).caption);
        assertNull(CarSignal.of(false, null, null, 0, 0, NOW).caption);
    }
}
