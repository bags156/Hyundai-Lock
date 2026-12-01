package io.github.bags156.hyundailock.core;

import java.util.ArrayList;
import java.util.List;

/**
 * Gets the outside temperature from several sources in turn, retrying each, so one weather
 * service having a bad morning doesn't skip a schedule.
 */
public final class TempLookup {

    public interface Source {
        String name();

        /** Number of tries before moving to the next source. */
        int attempts();

        /** Returns °F, or throws with a readable message. */
        double fetch() throws Exception;
    }

    public interface Sleeper {
        void sleep(long ms) throws InterruptedException;
    }

    public static final class Result {
        /** °F, or null when every source failed. */
        public final Double tempF;
        /** Which source answered, e.g. "Open-Meteo". */
        public final String source;
        /** What went wrong along the way, for the activity log. */
        public final List<String> problems;

        Result(Double tempF, String source, List<String> problems) {
            this.tempF = tempF;
            this.source = source;
            this.problems = problems;
        }

        /** The last problem from each source, e.g. "Open-Meteo: HTTP 503; ...", or null. */
        public String summary() {
            java.util.Map<String, String> lastBySource = new java.util.LinkedHashMap<>();
            for (String problem : problems) {
                int colon = problem.indexOf(": ");
                String source = colon > 0 ? problem.substring(0, colon) : problem;
                lastBySource.put(source, problem);
            }
            return lastBySource.isEmpty() ? null : String.join("; ", lastBySource.values());
        }
    }

    /** Waits between tries of one source: 10 s, then 20 s. */
    static final long[] RETRY_WAITS_MS = {10_000L, 20_000L};

    private final List<Source> sources;
    private final Sleeper sleeper;

    public TempLookup(List<Source> sources, Sleeper sleeper) {
        this.sources = sources;
        this.sleeper = sleeper;
    }

    public Result run() throws InterruptedException {
        List<String> problems = new ArrayList<>();
        for (Source source : sources) {
            int attempts = Math.max(1, source.attempts());
            for (int attempt = 0; attempt < attempts; attempt++) {
                if (attempt > 0) {
                    sleeper.sleep(RETRY_WAITS_MS[Math.min(attempt - 1, RETRY_WAITS_MS.length - 1)]);
                }
                try {
                    return new Result(source.fetch(), source.name(), problems);
                } catch (InterruptedException e) {
                    throw e;
                } catch (Exception e) {
                    String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                    problems.add(source.name() + ": " + message);
                }
            }
        }
        return new Result(null, null, problems);
    }
}
