package io.github.bags156.hyundailock.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class TimingAndFallbackTest {

    private static final long DUE = 1_800_000_000_000L;
    private static final long MIN = 60_000L;

    @Test
    public void earlyAlarmWaitsForTheSetTime() {
        // What OxygenOS did: delivered the 4:45 alarm at 4:43.
        ScheduleTiming.Decision d = ScheduleTiming.decide(DUE - 2 * MIN, DUE, 0);
        assertEquals(ScheduleTiming.Action.WAIT, d.action);
        assertEquals(2 * MIN, d.waitMs);
    }

    @Test
    public void onTimeOrLateRuns() {
        assertEquals(ScheduleTiming.Action.RUN, ScheduleTiming.decide(DUE, DUE, 0).action);
        assertEquals(ScheduleTiming.Action.RUN, ScheduleTiming.decide(DUE + 3 * MIN, DUE, DUE - 86_400_000L).action);
    }

    @Test
    public void secondDeliveryOfTheSameStartIsIgnored() {
        assertEquals(ScheduleTiming.Action.DUPLICATE, ScheduleTiming.decide(DUE + 3 * MIN, DUE, DUE).action);
        assertEquals(ScheduleTiming.Action.DUPLICATE, ScheduleTiming.decide(DUE - MIN, DUE, DUE).action);
    }

    @Test
    public void wildlyEarlyAlarmIsReArmed() {
        assertEquals(ScheduleTiming.Action.REARM,
                ScheduleTiming.decide(DUE - ScheduleTiming.EARLY_LIMIT_MS - 1, DUE, 0).action);
    }

    @Test
    public void unknownDueTimeRuns() {
        assertEquals(ScheduleTiming.Action.RUN, ScheduleTiming.decide(DUE, 0, DUE).action);
    }

    // ---- temperature fallback ----

    private static TempLookup.Source source(String name, int attempts, List<Object> answers) {
        return new TempLookup.Source() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public int attempts() {
                return attempts;
            }

            @Override
            public double fetch() throws Exception {
                Object next = answers.remove(0);
                if (next instanceof Exception) {
                    throw (Exception) next;
                }
                return (Double) next;
            }
        };
    }

    @Test
    public void retriesThenFallsBack() throws InterruptedException {
        List<Long> waits = new ArrayList<>();
        List<Object> openMeteo = new ArrayList<>(Arrays.asList(
                new Exception("HTTP 503, The service is overloaded"),
                new Exception("HTTP 503, The service is overloaded"),
                new Exception("timed out")));
        List<Object> nws = new ArrayList<>(Arrays.asList(31.2));
        TempLookup.Result result = new TempLookup(Arrays.asList(
                source("Open-Meteo", 3, openMeteo), source("National Weather Service", 2, nws)),
                waits::add).run();
        assertEquals(31.2, result.tempF, 0.001);
        assertEquals("National Weather Service", result.source);
        assertEquals(Arrays.asList(10_000L, 20_000L), waits);
        assertEquals(3, result.problems.size());
    }

    @Test
    public void firstSuccessWins() throws InterruptedException {
        List<Long> waits = new ArrayList<>();
        List<Object> openMeteo = new ArrayList<>(Arrays.asList(new Exception("timed out"), 45.0));
        TempLookup.Result result = new TempLookup(Arrays.asList(
                source("Open-Meteo", 3, openMeteo), source("National Weather Service", 2, new ArrayList<>())),
                waits::add).run();
        assertEquals(45.0, result.tempF, 0.001);
        assertEquals("Open-Meteo", result.source);
        assertEquals(1, waits.size());
    }

    @Test
    public void allFailSummarisesEachSource() throws InterruptedException {
        List<Object> a = new ArrayList<>(Arrays.asList(new Exception("HTTP 503"), new Exception("timed out")));
        List<Object> b = new ArrayList<>(Arrays.asList(new Exception("no internet connection")));
        TempLookup.Result result = new TempLookup(Arrays.asList(
                source("Open-Meteo", 2, a), source("last reading", 1, b)), ms -> { }).run();
        assertNull(result.tempF);
        assertEquals("Open-Meteo: timed out; last reading: no internet connection", result.summary());
    }

    // ---- National Weather Service parsing ----

    @Test
    public void nwsParsing() throws JSONException {
        assertEquals("https://api.weather.gov/points/36.3729,-94.2088", Nws.pointsUrl(36.37285, -94.20882));
        assertEquals("https://api.weather.gov/gridpoints/TSA/68,98/stations", Nws.stationsUrl(new JSONObject(
                "{\"properties\":{\"observationStations\":\"https://api.weather.gov/gridpoints/TSA/68,98/stations\"}}")));
        assertEquals(Arrays.asList("KXNA", "KVBT"), Nws.stationIds(new JSONObject(
                "{\"features\":[{\"properties\":{\"stationIdentifier\":\"KXNA\"}},"
                        + "{\"properties\":{\"stationIdentifier\":\"KVBT\"}},{\"properties\":{}}]}")));
        Nws.Observation reading = Nws.observation(new JSONObject("{\"properties\":{"
                + "\"timestamp\":\"2026-12-01T12:53:00+00:00\","
                + "\"temperature\":{\"unitCode\":\"wmoUnit:degC\",\"value\":-1.0}}}"));
        assertEquals(30.2, reading.tempF, 0.001);
        assertEquals(1_796_129_580_000L, reading.time);
        assertNull(Nws.observation(new JSONObject(
                "{\"properties\":{\"temperature\":{\"unitCode\":\"wmoUnit:degC\",\"value\":null}}}")));
        assertTrue(Nws.stationIds(new JSONObject("{}")).isEmpty());
        assertNull(Nws.stationsUrl(new JSONObject("{\"title\":\"Not Found\"}")));
    }
}
