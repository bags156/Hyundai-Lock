package io.github.bags156.hyundailock;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;

import javax.net.ssl.HttpsURLConnection;

import io.github.bags156.hyundailock.core.Json;
import io.github.bags156.hyundailock.core.Nws;
import io.github.bags156.hyundailock.core.TempLookup;
import io.github.bags156.hyundailock.core.Weather;

/**
 * Outside temperature for schedules. Open-Meteo first; if it's down, the National Weather
 * Service's nearest station; if both are down, a reading the app fetched in the last hour.
 */
final class WeatherClient {

    private WeatherClient() {
    }

    private static final int TIMEOUT_MS = 15_000;
    /** A saved reading this recent may decide a schedule when both services are down. */
    static final long RECENT_READING_MS = 60 * 60_000L;

    /** Single quick Open-Meteo request, for the number shown on screen. */
    static double currentTemp(Weather.Place place) throws IOException, BluelinkException {
        return openMeteo(place);
    }

    /** Everything a schedule tries before giving up. Blocking; takes up to about two minutes. */
    static TempLookup.Result lookupForSchedule(Weather.Place place, AppSettings settings)
            throws InterruptedException {
        List<TempLookup.Source> sources = new ArrayList<>();
        sources.add(new TempLookup.Source() {
            @Override
            public String name() {
                return "Open-Meteo";
            }

            @Override
            public int attempts() {
                return 3;
            }

            @Override
            public double fetch() throws Exception {
                return openMeteo(place);
            }
        });
        sources.add(new TempLookup.Source() {
            @Override
            public String name() {
                return "National Weather Service";
            }

            @Override
            public int attempts() {
                return 2;
            }

            @Override
            public double fetch() throws Exception {
                return nationalWeatherService(place);
            }
        });
        sources.add(new TempLookup.Source() {
            @Override
            public String name() {
                return "last reading";
            }

            @Override
            public int attempts() {
                return 1;
            }

            @Override
            public double fetch() throws Exception {
                Double saved = settings.weatherTemp();
                long age = System.currentTimeMillis() - settings.weatherAt();
                if (saved == null || settings.weatherAt() <= 0 || age > RECENT_READING_MS) {
                    throw new BluelinkException("none from the last hour");
                }
                return saved;
            }
        });
        return new TempLookup(sources, Thread::sleep).run();
    }

    /** Searches US places first, then anywhere. */
    static List<Weather.Place> search(String query) throws IOException, BluelinkException {
        List<Weather.Place> places = Weather.parsePlaces(get(Weather.searchUrl(query, true), false));
        if (places.isEmpty()) {
            places = Weather.parsePlaces(get(Weather.searchUrl(query, false), false));
        }
        return places;
    }

    private static double openMeteo(Weather.Place place) throws IOException, BluelinkException {
        JSONObject json = get(Weather.currentUrl(place.latitude, place.longitude), false);
        Double temp = Weather.parseCurrentTemp(json);
        if (temp == null) {
            throw new BluelinkException("no temperature in the reply");
        }
        return temp;
    }

    /** The newest reading from the nearest of a few stations that has a recent one. */
    private static double nationalWeatherService(Weather.Place place) throws IOException, BluelinkException {
        String stationsUrl = Nws.stationsUrl(get(Nws.pointsUrl(place.latitude, place.longitude), true));
        if (stationsUrl == null) {
            throw new BluelinkException("no stations for this location (US only)");
        }
        List<String> stations = Nws.stationIds(get(stationsUrl, true));
        long now = System.currentTimeMillis();
        for (int i = 0; i < stations.size() && i < 3; i++) {
            Nws.Observation reading = Nws.observation(get(Nws.latestObservationUrl(stations.get(i)), true));
            if (reading != null && (reading.time <= 0 || now - reading.time <= Nws.MAX_AGE_MS)) {
                return reading.tempF;
            }
        }
        throw new BluelinkException("no recent station readings");
    }

    private static JSONObject get(String url, boolean nws) throws IOException, BluelinkException {
        HttpsURLConnection connection = (HttpsURLConnection) new URL(url).openConnection();
        try {
            connection.setConnectTimeout(TIMEOUT_MS);
            connection.setReadTimeout(TIMEOUT_MS);
            connection.setRequestProperty("accept", nws ? "application/geo+json" : "application/json");
            if (nws) {
                connection.setRequestProperty("user-agent", Nws.USER_AGENT);
            }
            connection.setUseCaches(false);
            int code = connection.getResponseCode();
            InputStream stream = code >= 400 ? connection.getErrorStream() : connection.getInputStream();
            String body = read(stream);
            JSONObject json = Json.objectOrNull(body);
            if (code != 200 || json == null) {
                String reason = json == null ? null
                        : Json.str(json, "reason", Json.str(json, "detail", Json.str(json, "title", null)));
                throw new BluelinkException("HTTP " + code + (reason == null ? "" : ", " + reason.trim()));
            }
            return json;
        } catch (UnknownHostException e) {
            throw new BluelinkException("no internet connection");
        } catch (SocketTimeoutException e) {
            throw new BluelinkException("timed out");
        } finally {
            connection.disconnect();
        }
    }

    private static String read(InputStream stream) throws IOException {
        if (stream == null) {
            return "";
        }
        try (InputStream in = stream) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int count;
            while ((count = in.read(buffer)) != -1) {
                out.write(buffer, 0, count);
                if (out.size() > 2_000_000) {
                    throw new IOException("reply was unexpectedly large");
                }
            }
            return out.toString("UTF-8");
        }
    }
}
