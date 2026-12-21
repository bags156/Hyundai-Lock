package io.github.bags156.hyundailock;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;

import io.github.bags156.hyundailock.core.CarSignal;
import io.github.bags156.hyundailock.core.WeatherSignal;

/**
 * Shares the car's lock state with your launcher's "Your apps" block, and lets it lock the car.
 * Only the launcher can read it (see {@link CallerCheck}); there is deliberately no unlock.
 * Contract: https://github.com/bags156/Launcher/blob/main/docs/signals.md
 */
public final class SignalsProvider extends ContentProvider {

    private static final String[] COLUMNS = {"id", "title", "value", "detail", "state", "progress", "action", "updated", "caption", "opens"};

    static Uri uri(Context context) {
        return Uri.parse("content://" + context.getPackageName() + ".signals/signals");
    }

    /** Tells the launcher the car's row changed. */
    static void changed(Context context) {
        try {
            context.getContentResolver().notifyChange(uri(context), null);
        } catch (RuntimeException ignored) {
            // The launcher reads again on its own every 30 seconds while it's visible.
        }
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        MatrixCursor cursor = new MatrixCursor(COLUMNS);
        Context context = getContext();
        if (context == null || !CallerCheck.isLauncher(context, getCallingPackage())) {
            return cursor;
        }
        AppSettings settings = new AppSettings(context);
        CarControl car = CarControl.get(context);
        // After an update the app may not have been opened yet: the launcher's read starts the hourly
        // check. A provider call runs as the launcher, and Android won't let the launcher schedule
        // this app's job, so it runs as this app, and it can never cost the launcher its row.
        long identity = Binder.clearCallingIdentity();
        try {
            StatusJob.ensure(context);
        } catch (RuntimeException e) {
            settings.addLog("Hourly check couldn't be scheduled: " + e.getMessage());
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
        long now = System.currentTimeMillis();
        CarSignal s = CarSignal.of(settings.ready(), car.busy(), settings.status(), settings.statusFetchedAt(),
                settings.pendingDueAt(), now);
        long updated = settings.statusFetchedAt() > 0 ? settings.statusFetchedAt() : now;
        cursor.addRow(new Object[] {CarSignal.ID, CarSignal.TITLE, s.value, s.detail, s.state, null, s.action, updated, s.caption, null});
        // The outside temperature, from the climate schedules' place. Reading it while the launcher
        // is on screen keeps it fresh: at most one small lookup every 15 minutes.
        WeatherSignal w = WeatherSignal.of(settings.weatherPlace(), settings.weatherTemp(), settings.weatherAt(), now);
        if (w != null) {
            car.refreshWeatherIfStale();
            cursor.addRow(new Object[] {WeatherSignal.ID, WeatherSignal.TITLE, w.value, w.detail, w.state, null, null,
                    settings.weatherAt() > 0 ? settings.weatherAt() : now, w.caption, WeatherSignal.OPENS});
        }
        return cursor;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        Bundle reply = new Bundle();
        Context context = getContext();
        if (context == null || !CallerCheck.isLauncher(context, getCallingPackage())) {
            return null;
        }
        if (!"action".equals(method) || !CarSignal.ID.equals(arg)) {
            reply.putBoolean("ok", false);
            reply.putString("message", "Hyundai Lock can't do that");
            return reply;
        }
        AppSettings settings = new AppSettings(context);
        CarControl car = CarControl.get(context);
        if (!settings.ready()) {
            reply.putBoolean("ok", false);
            reply.putString("message", "Sign in to Hyundai Lock first");
        } else if (car.busy() != null) {
            reply.putBoolean("ok", false);
            reply.putString("message", "Hyundai Lock is already " + car.busy().toLowerCase(java.util.Locale.US));
        } else {
            // Same path as the Quick Settings tile: the result comes as a notification.
            car.run(CarControl.Command.LOCK, CarControl.Source.HOME);
            reply.putBoolean("ok", true);
        }
        return reply;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
