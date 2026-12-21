package io.github.bags156.hyundailock.core;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * The US National Weather Service (api.weather.gov): free, no account or key. The first source:
 * it reports real thermometer readings from the nearest weather stations (usually an airport),
 * roughly hourly. Open-Meteo's estimate is the backup.
 */
public final class Nws {

    private Nws() {
    }

    public static final String HOST = "api.weather.gov";
    /** NWS asks callers to identify themselves. */
    public static final String USER_AGENT = "(Hyundai Lock app, github.com/bags156/Hyundai-Lock)";
    /** Readings older than this are not trusted for a start decision. */
    public static final long MAX_AGE_MS = 2 * 60 * 60_000L;

    public static String pointsUrl(double latitude, double longitude) {
        return String.format(Locale.US, "https://%s/points/%.4f,%.4f", HOST, latitude, longitude);
    }

    public static String latestObservationUrl(String stationId) {
        return "https://" + HOST + "/stations/" + stationId + "/observations/latest";
    }

    /** From /points: the URL listing nearby observation stations, or null. */
    public static String stationsUrl(JSONObject points) {
        JSONObject properties = points == null ? null : points.optJSONObject("properties");
        return Json.str(properties, "observationStations", null);
    }

    /** From the stations list: station ids, nearest first. */
    public static List<String> stationIds(JSONObject stations) {
        List<String> ids = new ArrayList<>();
        JSONArray features = stations == null ? null : stations.optJSONArray("features");
        if (features == null) {
            return ids;
        }
        for (int i = 0; i < features.length(); i++) {
            JSONObject feature = features.optJSONObject(i);
            JSONObject properties = feature == null ? null : feature.optJSONObject("properties");
            String id = Json.str(properties, "stationIdentifier", null);
            if (id != null && !id.isEmpty()) {
                ids.add(id);
            }
        }
        return ids;
    }

    public static final class Observation {
        public final double tempF;
        public final long time;

        Observation(double tempF, long time) {
            this.tempF = tempF;
            this.time = time;
        }
    }

    /** From observations/latest: the reading, or null when the station didn't report one. */
    public static Observation observation(JSONObject latest) {
        JSONObject properties = latest == null ? null : latest.optJSONObject("properties");
        JSONObject temperature = properties == null ? null : properties.optJSONObject("temperature");
        if (temperature == null || !temperature.has("value") || temperature.isNull("value")) {
            return null;
        }
        double value = temperature.optDouble("value", Double.NaN);
        if (Double.isNaN(value)) {
            return null;
        }
        String unit = Json.str(temperature, "unitCode", "wmoUnit:degC");
        double tempF = unit.endsWith("degF") ? value : value * 9 / 5 + 32;
        Long time = parseTime(Json.str(properties, "timestamp", null));
        return new Observation(tempF, time == null ? 0 : time);
    }

    static Long parseTime(String text) {
        if (text == null) {
            return null;
        }
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US);
        format.setLenient(false);
        ParsePosition position = new ParsePosition(0);
        Date date = format.parse(text.trim(), position);
        return date == null ? null : date.getTime();
    }
}
