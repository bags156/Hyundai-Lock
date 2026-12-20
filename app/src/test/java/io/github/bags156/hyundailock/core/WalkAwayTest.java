package io.github.bags156.hyundailock.core;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class WalkAwayTest {
    private static VehicleStatus status(Boolean locked, Boolean engine) {
        return new VehicleStatus(locked, engine, false, false, false, false, null);
    }

    @Test
    public void locksOnlyAnUnlockedCarWithTheEngineOff() {
        assertEquals(WalkAway.Decision.LOCK, WalkAway.decide(status(false, false)));
        assertEquals(WalkAway.Decision.LOCK, WalkAway.decide(status(false, null)));
        assertEquals(WalkAway.Decision.ALREADY_LOCKED, WalkAway.decide(status(true, false)));
        // Someone may be in it.
        assertEquals(WalkAway.Decision.ENGINE_ON, WalkAway.decide(status(false, true)));
        assertEquals(WalkAway.Decision.UNKNOWN, WalkAway.decide(status(null, false)));
        assertEquals(WalkAway.Decision.UNKNOWN, WalkAway.decide(null));
    }
}
