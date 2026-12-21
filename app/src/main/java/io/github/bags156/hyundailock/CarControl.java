package io.github.bags156.hyundailock;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.service.quicksettings.TileService;

import java.security.GeneralSecurityException;
import java.text.DateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import io.github.bags156.hyundailock.core.ActionState;
import io.github.bags156.hyundailock.core.AutoLockGate;
import io.github.bags156.hyundailock.core.ClimateOptions;
import io.github.bags156.hyundailock.core.Schedule;
import io.github.bags156.hyundailock.core.ScheduleTiming;
import io.github.bags156.hyundailock.core.TempLookup;
import io.github.bags156.hyundailock.core.Weather;
import io.github.bags156.hyundailock.core.Delays;
import io.github.bags156.hyundailock.core.Vehicle;
import io.github.bags156.hyundailock.core.VehicleStatus;
import io.github.bags156.hyundailock.core.WalkAway;

/**
 * Runs every car command, one at a time, on a background thread, and owns the auto-lock
 * schedule. Shared by the screen, the notification listener, notification buttons and the
 * Quick Settings tile.
 */
final class CarControl {

    enum Command {
        LOCK("Lock", "Locked"),
        UNLOCK("Unlock", "Unlocked"),
        REFRESH("Refresh", "Status updated"),
        WAKE_REFRESH("Wake car", "Status updated from the car"),
        CLIMATE_START("Start climate", "Climate started"),
        CLIMATE_STOP("Stop climate", "Climate stopped");

        final String label;
        final String done;

        Command(String label, String done) {
            this.label = label;
            this.done = done;
        }
    }

    /**
     * Where a command came from. APP and SILENT report on screen; the rest as notifications.
     * SILENT is the automatic refresh when the screen opens: it only speaks up on errors.
     */
    enum Source {
        APP,
        SILENT,
        SCHEDULE,
        TILE,
        NOTIFICATION,
        /** The Lock button in your launcher's "Your apps" block. */
        HOME,
        AUTO,
        /** The hourly status check: says nothing either way, failures only go in the log. */
        BACKGROUND,
        /** Walk-away lock: your phone left the car's Bluetooth with the car unlocked. */
        WALK_AWAY
    }

    interface Listener {
        void onCarChanged();
    }

    private static final long CONFIRM_TIMEOUT_MS = 90_000;
    private static final long CONFIRM_POLL_MS = 3_000;
    private static final long AUTO_RETRY_DELAY_MS = 30_000;
    private static final long BACKUP_ALARM_SLACK_MS = 60_000;
    private static final long COMMAND_WAKE_MS = 3 * 60_000;
    /** Weather retries and fallbacks can take a couple of minutes. */
    private static final long SCHEDULE_WAKE_MS = 5 * 60_000;

    private static CarControl instance;

    static synchronized CarControl get(Context context) {
        if (instance == null) {
            instance = new CarControl(context.getApplicationContext());
        }
        return instance;
    }

    private final Context app;
    private final AppSettings settings;
    private final BluelinkClient client = new BluelinkClient();
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor();
    /** Weather lookups shouldn't wait behind a car command that's waiting for the car. */
    private final java.util.concurrent.ExecutorService weatherWorker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private final PowerManager.WakeLock pendingWake;
    private final PowerManager.WakeLock commandWake;
    /** Held from a failed automatic lock until its retry finishes. */
    private final PowerManager.WakeLock retryWake;
    /** Held from a schedule's alarm through any early wait and the weather check. */
    private final PowerManager.WakeLock scheduleWake;

    private ScheduledFuture<?> pendingLock; // guarded by this
    private ScheduledFuture<?> walkAway; // guarded by this
    private PowerManager.WakeLock walkWake;
    private volatile String busy;
    private volatile String message;
    private volatile boolean messageIsError;
    private volatile long messageAt;

    private CarControl(Context app) {
        this.app = app;
        this.settings = new AppSettings(app);
        PowerManager power = app.getSystemService(PowerManager.class);
        pendingWake = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "HyundaiLock:pendingLock");
        walkWake = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "HyundaiLock:walkAway");
        walkWake.setReferenceCounted(false);
        pendingWake.setReferenceCounted(false);
        commandWake = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "HyundaiLock:command");
        commandWake.setReferenceCounted(false);
        retryWake = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "HyundaiLock:retry");
        retryWake.setReferenceCounted(false);
        scheduleWake = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "HyundaiLock:schedule");
        scheduleWake.setReferenceCounted(false);
    }

    // ---- state for the screen ----

    void addListener(Listener listener) {
        listeners.add(listener);
    }

    void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    /** The command in progress, e.g. "Locking…", or null. */
    String busy() {
        return busy;
    }

    /** The latest result or error from a command started on the screen. */
    String message() {
        return message;
    }

    boolean messageIsError() {
        return messageIsError;
    }

    /** When {@link #message()} was set, so the screen can let old confirmations fade. */
    long messageAt() {
        return messageAt;
    }

    private void say(String text, boolean error) {
        message = text;
        messageIsError = error;
        messageAt = System.currentTimeMillis();
    }

    private boolean onScreen(Source source) {
        return source == Source.APP || source == Source.SILENT;
    }

    private void changed() {
        SignalsProvider.changed(app);
        main.post(() -> {
            for (Listener listener : listeners) {
                listener.onCarChanged();
            }
        });
        try {
            TileService.requestListeningState(app, new ComponentName(app, LockTileService.class));
        } catch (RuntimeException ignored) {
            // The tile refreshes itself the next time the panel opens.
        }
    }

    // ---- account ----

    void signIn(String email, String password, String pin, Consumer<List<Vehicle>> onVehicles) {
        worker.execute(() -> {
            busy = "Signing in…";
            say(null, false);
            changed();
            try {
                BluelinkClient.Credentials credentials =
                        new BluelinkClient.Credentials(email.trim(), password, pin.trim());
                List<Vehicle> vehicles = client.signIn(credentials);
                settings.saveAccount(credentials.email, Secrets.encrypt(password),
                        Secrets.encrypt(credentials.pin));
                if (vehicles.size() == 1) {
                    settings.setVehicle(vehicles.get(0));
                }
                Scheduler.rescheduleAll(app);
                settings.addLog("Signed in as " + credentials.email);
                say(vehicles.size() == 1
                        ? "Signed in. Using " + vehicles.get(0).displayName() + "."
                        : "Signed in. Choose which car to control.", false);
                main.post(() -> onVehicles.accept(vehicles));
            } catch (GeneralSecurityException e) {
                say("Couldn't store your login securely on this phone: " + e.getMessage(), true);
            } catch (Exception e) {
                say(describe(e), true);
            } finally {
                busy = null;
                changed();
            }
        });
    }

    /** Lists the cars again, for switching between them. */
    void listVehicles(Consumer<List<Vehicle>> onVehicles) {
        worker.execute(() -> {
            busy = "Loading cars…";
            changed();
            try {
                List<Vehicle> vehicles = client.signIn(credentials());
                main.post(() -> onVehicles.accept(vehicles));
            } catch (Exception e) {
                say(describe(e), true);
            } finally {
                busy = null;
                changed();
            }
        });
    }

    void chooseVehicle(Vehicle vehicle) {
        settings.setVehicle(vehicle);
        Scheduler.rescheduleAll(app);
        StatusJob.ensure(app);
        say("Using " + vehicle.displayName() + ".", false);
        changed();
        run(Command.REFRESH, Source.SILENT);
    }

    void signOut() {
        cancelPendingLock(null);
        cancelWalkAway();
        client.forget();
        settings.clearAccount();
        Scheduler.rescheduleAll(app); // Signed out: cancels every schedule's alarm.
        StatusJob.cancel(app);
        Secrets.destroy();
        settings.addLog("Signed out");
        say("Signed out. Your login was removed from this phone.", false);
        changed();
    }

    private BluelinkClient.Credentials credentials() throws BluelinkException {
        String email = settings.email();
        String passwordEnc = settings.passwordEnc();
        String pinEnc = settings.pinEnc();
        if (email == null || passwordEnc == null || pinEnc == null) {
            throw new BluelinkException("Sign in first.");
        }
        try {
            return new BluelinkClient.Credentials(email, Secrets.decrypt(passwordEnc),
                    Secrets.decrypt(pinEnc));
        } catch (GeneralSecurityException e) {
            throw new BluelinkException("Your saved login can't be read on this phone any more. "
                    + "Sign out and sign in again.");
        }
    }

    private Vehicle vehicle() throws BluelinkException {
        Vehicle vehicle = settings.vehicle();
        if (vehicle == null) {
            throw new BluelinkException("Choose a car first.");
        }
        return vehicle;
    }

    // ---- commands ----

    /** One command to carry out, with what's needed to report it. */
    private static final class Job {
        final Command command;
        final Source source;
        final int attempt;
        /** For CLIMATE_START: settings to use instead of the screen's. */
        final ClimateOptions climate;
        /** For SCHEDULE: the schedule's name and why it ran ("28°F outside"). */
        final String title;
        final String reason;

        Job(Command command, Source source, int attempt, ClimateOptions climate, String title,
                String reason) {
            this.command = command;
            this.source = source;
            this.attempt = attempt;
            this.climate = climate;
            this.title = title;
            this.reason = reason;
        }

        Job(Command command, Source source) {
            this(command, source, 0, null, null, null);
        }

        Job retry() {
            return new Job(command, source, attempt + 1, climate, title, reason);
        }
    }

    void run(Command command, Source source) {
        if (!onScreen(source)) {
            commandWake.acquire(COMMAND_WAKE_MS);
        }
        worker.execute(() -> execute(new Job(command, source)));
    }

    /**
     * The hourly check ({@link StatusJob}): Hyundai's saved status and the outside temperature,
     * quietly. Calls {@code done} when finished.
     */
    void refreshInBackground(Runnable done) {
        worker.execute(() -> {
            try {
                execute(new Job(Command.REFRESH, Source.BACKGROUND));
                Weather.Place place = settings.weatherPlace();
                if (place != null && System.currentTimeMillis() - settings.weatherAt() > 15 * 60_000L) {
                    try {
                        settings.saveWeather(WeatherClient.currentTemp(place), System.currentTimeMillis());
                        changed();
                    } catch (Exception e) {
                        // Shown as missing or older; the next check tries again.
                    }
                }
            } finally {
                done.run();
            }
        });
    }

    private void execute(Job job) {
        Command command = job.command;
        // The hourly check doesn't flash "Refreshing…" on your home screen.
        busy = job.source == Source.BACKGROUND ? null : progressLabel(command);
        if (job.source == Source.APP) {
            say(null, false);
        }
        changed();
        try {
            BluelinkClient.Credentials credentials = credentials();
            Vehicle vehicle = vehicle();
            String transactionId;
            switch (command) {
                case REFRESH:
                case WAKE_REFRESH:
                    VehicleStatus status = client.status(credentials, vehicle,
                            command == Command.WAKE_REFRESH);
                    settings.saveStatus(status, System.currentTimeMillis());
                    succeed(job, command.done);
                    return;
                case LOCK:
                    transactionId = client.lock(credentials, vehicle, true);
                    break;
                case UNLOCK:
                    // Set first: the official app's own "unlocked" alert can arrive within seconds.
                    settings.setLastManualUnlockAt(System.currentTimeMillis());
                    cancelPendingLock("you unlocked from this app");
                    transactionId = client.lock(credentials, vehicle, false);
                    break;
                case CLIMATE_START:
                    transactionId = client.startClimate(credentials, vehicle,
                            job.climate != null ? job.climate : settings.climate());
                    break;
                case CLIMATE_STOP:
                    transactionId = client.stopClimate(credentials, vehicle);
                    break;
                default:
                    throw new IllegalStateException(command.name());
            }
            confirm(credentials, vehicle, job, transactionId);
        } catch (Exception e) {
            failed(job, describe(e));
        } finally {
            busy = null;
            changed();
            if (!onScreen(job.source) && commandWake.isHeld()) {
                commandWake.release();
            }
            if (job.attempt > 0 && retryWake.isHeld()) {
                retryWake.release();
            }
        }
    }

    /** Waits for the car to report that it carried out the command. */
    private void confirm(BluelinkClient.Credentials credentials, Vehicle vehicle, Job job,
            String transactionId) throws Exception {
        Command command = job.command;
        if (transactionId == null) {
            succeed(job, command.done + " (sent; Hyundai gave no way to confirm it)");
            return;
        }
        busy = "Waiting for the car…";
        changed();
        long deadline = System.currentTimeMillis() + CONFIRM_TIMEOUT_MS;
        while (System.currentTimeMillis() < deadline) {
            Thread.sleep(CONFIRM_POLL_MS);
            ActionState state = client.actionState(credentials, vehicle, transactionId);
            if (state == ActionState.SUCCESS) {
                rememberLockState(command);
                succeed(job, command.done);
                return;
            }
            if (state == ActionState.FAILED) {
                failed(job, "The car reported that " + command.label.toLowerCase(Locale.ROOT)
                        + " didn't work." + (command == Command.CLIMATE_START
                                ? " Remote start needs the car off and locked, with the hood closed." : ""));
                return;
            }
        }
        succeed(job, "Sent, but the car hasn't confirmed yet. Refresh in a minute to check.");
    }

    private void rememberLockState(Command command) {
        if (command != Command.LOCK && command != Command.UNLOCK) {
            return;
        }
        VehicleStatus status = settings.status();
        if (status != null) {
            settings.saveStatus(status.withLocked(command == Command.LOCK), settings.statusFetchedAt());
        }
    }

    private void succeed(Job job, String text) {
        Command command = job.command;
        Source source = job.source;
        boolean refresh = command == Command.REFRESH || command == Command.WAKE_REFRESH;
        if (!refresh) {
            // Shown as the Quick Settings tile's subtitle.
            settings.setLastResult(text + " · " + time(System.currentTimeMillis()));
            settings.addLog(sourceLabel(job) + text);
        }
        if (source == Source.BACKGROUND) {
            return;
        }
        if (onScreen(source)) {
            // A refresh speaks through the updated status and timestamp, not a message.
            if (!refresh) {
                say(text, false);
            }
        } else if (source == Source.SCHEDULE) {
            Notifications.schedule(app, job.title + ": climate started",
                    (job.reason == null ? "" : capitalize(job.reason) + ". ")
                            + (job.climate == null ? "" : "Set to " + job.climate.tempF + "°F for "
                                    + job.climate.minutes + " min.")
                            + (text.equals(command.done) ? "" : " " + text), false);
        } else if (command == Command.LOCK) {
            String title = source == Source.AUTO ? "Car locked automatically"
                    : source == Source.WALK_AWAY ? "Car locked after you walked away" : "Car locked";
            Notifications.result(app, title, text.equals(command.done) ? "Confirmed by the car." : text, false, false);
        } else {
            Notifications.result(app, text, null, false, false);
        }
    }

    private void failed(Job job, String reason) {
        Command command = job.command;
        Source source = job.source;
        if (command != Command.REFRESH && command != Command.WAKE_REFRESH) {
            settings.setLastResult(command.label + " failed · " + time(System.currentTimeMillis()));
        }
        settings.addLog(sourceLabel(job) + command.label + " failed: " + reason);
        if (source == Source.BACKGROUND) {
            return;
        }
        if (onScreen(source)) {
            say(command.label + " failed: " + reason, true);
            return;
        }
        if (source == Source.SCHEDULE) {
            Notifications.schedule(app, job.title + ": couldn't start climate", reason, false);
            return;
        }
        if (source == Source.AUTO && command == Command.LOCK && job.attempt == 0) {
            Notifications.result(app, "Couldn't lock yet, trying again in 30 seconds", reason, false, false);
            retryWake.acquire(COMMAND_WAKE_MS + AUTO_RETRY_DELAY_MS);
            worker.schedule(() -> execute(job.retry()), AUTO_RETRY_DELAY_MS, TimeUnit.MILLISECONDS);
            return;
        }
        Notifications.result(app, "Couldn't " + command.label.toLowerCase(Locale.ROOT) + " the car", reason,
                command == Command.LOCK, false);
    }

    private static String capitalize(String text) {
        return text.isEmpty() ? text : Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }

    // ---- schedules and weather ----

    /**
     * Called by a schedule's alarm. {@code dueAt} is the start it was set for (0 from alarms set
     * by v0.2.0). Early deliveries wait for the set time; repeat deliveries are ignored.
     */
    void runSchedule(long id, long dueAt) {
        Schedule schedule = settings.schedule(id);
        long now = System.currentTimeMillis();
        if (dueAt <= 0 && schedule != null) {
            long near = schedule.nextRun(now - ScheduleTiming.EARLY_LIMIT_MS, TimeZone.getDefault());
            if (near > 0 && Math.abs(near - now) <= ScheduleTiming.EARLY_LIMIT_MS) {
                dueAt = near;
            }
        }
        ScheduleTiming.Decision decision = ScheduleTiming.decide(now, dueAt, settings.scheduleHandled(id));
        if (decision.action == ScheduleTiming.Action.DUPLICATE
                || decision.action == ScheduleTiming.Action.REARM) {
            Scheduler.rescheduleAll(app);
            return;
        }
        // Mark it handled before waiting, then arm the following start.
        settings.setScheduleHandled(id, dueAt > 0 ? dueAt : now);
        Scheduler.rescheduleAll(app);
        scheduleWake.acquire(decision.waitMs + SCHEDULE_WAKE_MS);
        worker.schedule(() -> weatherWorker.execute(() -> prepareSchedule(id)), decision.waitMs,
                TimeUnit.MILLISECONDS);
    }

    /** Checks the weather (off the command thread, since retries take time), then starts. */
    private void prepareSchedule(long id) {
        boolean handedOff = false;
        try {
            Schedule schedule = settings.schedule(id);
            if (schedule == null || !schedule.enabled || !settings.ready()) {
                return;
            }
            String title = schedule.kindLabel() + " at " + clock(schedule.hour, schedule.minute);
            Double outside = null;
            String source = null;
            String problem = null;
            if (schedule.needsWeather()) {
                Weather.Place place = settings.weatherPlace();
                if (place == null) {
                    skipSchedule(title, "no weather location is set");
                    return;
                }
                TempLookup.Result result = WeatherClient.lookupForSchedule(place, settings);
                for (String issue : result.problems) {
                    settings.addLog("Schedule: weather problem, " + issue);
                }
                outside = result.tempF;
                source = result.source;
                problem = result.summary();
                if (outside != null && !"last reading".equals(source)) {
                    settings.saveWeather(outside, System.currentTimeMillis());
                }
            }
            Schedule.Check check = schedule.check(outside);
            String reason = check.reason;
            if (outside != null && source != null && !"National Weather Service".equals(source)) {
                reason += " (from " + source + ")";
            }
            if (outside == null && problem != null) {
                reason += " (" + problem + ")";
            }
            if (!check.run) {
                skipSchedule(title, reason);
                return;
            }
            settings.addLog("Schedule: " + title + " starting, " + reason);
            handedOff = true;
            commandWake.acquire(COMMAND_WAKE_MS);
            Job job = new Job(Command.CLIMATE_START, Source.SCHEDULE, 0, schedule.climate, title, reason);
            worker.execute(() -> execute(job));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            if (!handedOff && commandWake.isHeld()) {
                commandWake.release();
            }
            if (scheduleWake.isHeld()) {
                scheduleWake.release();
            }
            changed();
        }
    }

    private void skipSchedule(String title, String reason) {
        settings.addLog("Schedule: " + title + " skipped, " + reason);
        Notifications.schedule(app, title + ": skipped", capitalize(reason) + ".", true);
    }

    private String clock(int hour, int minute) {
        java.util.Calendar c = java.util.Calendar.getInstance();
        c.set(java.util.Calendar.HOUR_OF_DAY, hour);
        c.set(java.util.Calendar.MINUTE, minute);
        return android.text.format.DateFormat.getTimeFormat(app).format(c.getTime());
    }

    /** Updates the outside temperature shown on screen if it's more than 15 minutes old. */
    void refreshWeatherIfStale() {
        Weather.Place place = settings.weatherPlace();
        if (place == null || System.currentTimeMillis() - settings.weatherAt() < 15 * 60_000L) {
            return;
        }
        weatherWorker.execute(() -> {
            try {
                settings.saveWeather(WeatherClient.currentTemp(place), System.currentTimeMillis());
            } catch (Exception e) {
                // Shown as missing; the schedule run reports its own weather problems.
            }
            changed();
        });
    }

    void searchPlaces(String query, Consumer<List<Weather.Place>> onResult, Consumer<String> onError) {
        weatherWorker.execute(() -> {
            try {
                List<Weather.Place> places = WeatherClient.search(query);
                main.post(() -> onResult.accept(places));
            } catch (Exception e) {
                String message = describe(e);
                main.post(() -> onError.accept(message));
            }
        });
    }

    void setWeatherPlace(Weather.Place place) {
        settings.setWeatherPlace(place);
        settings.addLog("Weather location set to " + place.label());
        refreshWeatherIfStale();
        changed();
    }

    private static String progressLabel(Command command) {
        switch (command) {
            case LOCK:
                return "Locking…";
            case UNLOCK:
                return "Unlocking…";
            case REFRESH:
                return "Getting status…";
            case WAKE_REFRESH:
                return "Waking the car (can take a minute)…";
            case CLIMATE_START:
                return "Starting climate…";
            case CLIMATE_STOP:
                return "Stopping climate…";
            default:
                return "Working…";
        }
    }

    private static String sourceLabel(Job job) {
        switch (job.source) {
            case SCHEDULE:
                return "Schedule: " + (job.title == null ? "" : job.title + " ");
            case AUTO:
                return "Auto-lock: ";
            case TILE:
                return "Tile: ";
            case HOME:
                return "Home screen: ";
            case NOTIFICATION:
                return "Notification: ";
            case BACKGROUND:
                return "Hourly check: ";
            case WALK_AWAY:
                return "Walk-away: ";
            default:
                return "";
        }
    }

    static String describe(Exception e) {
        if (e instanceof BluelinkException) {
            return e.getMessage();
        }
        if (e instanceof javax.net.ssl.SSLException) {
            return "Secure connection to Hyundai failed: " + e.getMessage();
        }
        if (e instanceof java.io.IOException) {
            return "Network problem: " + e.getMessage();
        }
        if (e instanceof InterruptedException) {
            Thread.currentThread().interrupt();
            return "Interrupted.";
        }
        return e.getClass().getSimpleName() + ": " + e.getMessage();
    }

    private String time(long millis) {
        return DateFormat.getTimeInstance(DateFormat.SHORT).format(new Date(millis));
    }

    // ---- auto-lock ----

    /** Called for every notification posted by a watched app. */
    void onWatchedNotification(String text, String matchedTrigger) {
        if (matchedTrigger == null) {
            settings.addLog("Alert ignored (no trigger phrase): \u201C" + text + "\u201D");
            changed();
            return;
        }
        AutoLockGate.Inputs in = new AutoLockGate.Inputs();
        synchronized (this) {
            in.enabled = settings.autoLockEnabled();
            in.ready = settings.ready();
            in.now = System.currentTimeMillis();
            in.pausedUntil = settings.pausedUntil();
            in.lastAutoLockAt = settings.lastAutoLockAt();
            in.lastManualUnlockAt = settings.lastManualUnlockAt();
            in.pendingDueAt = settings.pendingDueAt();
            AutoLockGate.Decision decision = AutoLockGate.decide(in);
            if (decision != AutoLockGate.Decision.SCHEDULE) {
                settings.addLog("Unlocked alert, not locking because " + decision.reason
                        + ": \u201C" + text + "\u201D");
                changed();
                return;
            }
            long delay = settings.delayMs();
            long dueAt = in.now + delay;
            settings.addLog("Unlocked alert, locking in " + Delays.label(delay) + ": \u201C"
                    + text + "\u201D");
            schedule(dueAt, text);
        }
    }

    /** Schedules the automatic lock. Caller holds the lock on this. */
    private void schedule(long dueAt, String alert) {
        settings.setPending(dueAt, alert);
        long delay = Math.max(0, dueAt - System.currentTimeMillis());
        if (pendingLock != null) {
            pendingLock.cancel(false);
        }
        // Keep the CPU awake through the countdown so the timer and network aren't held back by
        // the phone sleeping.
        pendingWake.acquire(delay + COMMAND_WAKE_MS);
        pendingLock = worker.schedule(() -> fireAutoLock(true), delay, TimeUnit.MILLISECONDS);
        setBackupAlarm(dueAt + BACKUP_ALARM_SLACK_MS);
        Notifications.countdown(app, dueAt, alert);
        changed();
    }

    /** "Lock now" or "Lock anyway" from a notification. */
    void lockNow(boolean checkEngine) {
        synchronized (this) {
            if (pendingLock != null) {
                pendingLock.cancel(false);
                pendingLock = null;
            }
        }
        commandWake.acquire(COMMAND_WAKE_MS);
        worker.execute(() -> fireAutoLock(checkEngine));
    }

    /** Runs on the worker when the countdown ends. */
    private void fireAutoLock(boolean checkEngine) {
        synchronized (this) {
            pendingLock = null;
            settings.clearPending();
            // Recorded before sending, so the car's own "locked" chatter can't start a loop.
            settings.setLastAutoLockAt(System.currentTimeMillis());
        }
        cancelBackupAlarm();
        Notifications.cancel(app, Notifications.ID_COUNTDOWN);
        try {
            if (checkEngine && engineReportedOn()) {
                settings.addLog("Auto-lock: skipped, Hyundai reports the engine is running");
                settings.setLastResult("Auto-lock skipped (engine on) · " + time(System.currentTimeMillis()));
                Notifications.result(app, "Didn't lock: the engine is running",
                        "Someone may be using the car. Tap Lock anyway if that's wrong.", false, true);
                changed();
                return;
            }
            commandWake.acquire(COMMAND_WAKE_MS);
            execute(new Job(Command.LOCK, Source.AUTO));
        } finally {
            if (pendingWake.isHeld()) {
                pendingWake.release();
            }
            if (commandWake.isHeld()) {
                commandWake.release();
            }
        }
    }

    // ---- walk-away lock ----

    /**
     * Your phone joined or left the car's Bluetooth. Leaving starts a minute-and-a-half wait;
     * coming back within it calls the lock off.
     */
    void onCarBluetooth(boolean connected) {
        synchronized (this) {
            if (connected) {
                if (walkAway != null) {
                    walkAway.cancel(false);
                    walkAway = null;
                    settings.addLog("Walk-away: back with the car, not locking");
                    walkWake.release();
                    changed();
                }
                return;
            }
            if (!settings.walkAwayEnabled() || !settings.ready()) {
                return;
            }
            if (settings.pausedUntil() > System.currentTimeMillis()) {
                settings.addLog("Walk-away: left the car while auto-lock is paused, not locking");
                changed();
                return;
            }
            if (walkAway != null) {
                walkAway.cancel(false);
            }
            settings.addLog("Walk-away: left the car's Bluetooth, checking it in "
                    + (WalkAway.DELAY_MS / 1000) + " seconds");
            // Keep the CPU awake through the wait so the check isn't held back by the phone sleeping.
            walkWake.acquire(WalkAway.DELAY_MS + COMMAND_WAKE_MS);
            walkAway = worker.schedule(this::fireWalkAway, WalkAway.DELAY_MS, TimeUnit.MILLISECONDS);
        }
        changed();
    }

    /** Runs on the worker when the wait ends: locks only if Hyundai says the car is unlocked. */
    private void fireWalkAway() {
        synchronized (this) {
            walkAway = null;
        }
        try {
            VehicleStatus status;
            try {
                status = client.status(credentials(), vehicle(), false);
                settings.saveStatus(status, System.currentTimeMillis());
            } catch (Exception e) {
                settings.addLog("Walk-away: couldn't check the car (" + describe(e) + "), not locking");
                Notifications.result(app, "Couldn't check the car after you walked away", describe(e), false, true);
                changed();
                return;
            }
            WalkAway.Decision decision = WalkAway.decide(status);
            if (decision != WalkAway.Decision.LOCK) {
                settings.addLog("Walk-away: not locking because " + decision.reason);
                if (decision == WalkAway.Decision.ENGINE_ON) {
                    Notifications.result(app, "Didn't lock: the engine is running",
                            "Someone may be using the car. Tap Lock anyway if that's wrong.", false, true);
                }
                changed();
                return;
            }
            // Recorded before sending, so the car's own "locked" chatter can't start a loop.
            settings.setLastAutoLockAt(System.currentTimeMillis());
            commandWake.acquire(COMMAND_WAKE_MS);
            execute(new Job(Command.LOCK, Source.WALK_AWAY));
        } finally {
            walkWake.release();
            if (commandWake.isHeld()) {
                commandWake.release();
            }
        }
    }

    /** Turning walk-away off or signing out. */
    void cancelWalkAway() {
        synchronized (this) {
            if (walkAway != null) {
                walkAway.cancel(false);
                walkAway = null;
            }
        }
        walkWake.release();
    }

    /** Uses Hyundai's saved status (not waking the car). Unknown counts as not running. */
    private boolean engineReportedOn() {
        try {
            VehicleStatus status = client.status(credentials(), vehicle(), false);
            settings.saveStatus(status, System.currentTimeMillis());
            return Boolean.TRUE.equals(status.engineOn);
        } catch (Exception e) {
            settings.addLog("Auto-lock: couldn't check engine first (" + describe(e) + "), locking anyway");
            return false;
        }
    }

    /** "Don't lock", sign-out, or turning auto-lock off. {@code why} goes in the log when given. */
    void cancelPendingLock(String why) {
        boolean hadPending;
        synchronized (this) {
            hadPending = pendingLock != null || settings.pendingDueAt() > 0;
            if (pendingLock != null) {
                pendingLock.cancel(false);
                pendingLock = null;
            }
            settings.clearPending();
        }
        cancelBackupAlarm();
        Notifications.cancel(app, Notifications.ID_COUNTDOWN);
        if (pendingWake.isHeld()) {
            pendingWake.release();
        }
        if (hadPending && why != null) {
            settings.addLog("Auto-lock cancelled: " + why);
        }
        changed();
    }

    boolean hasPendingLock() {
        return settings.pendingDueAt() > 0;
    }

    /**
     * Picks up a lock that was scheduled before the app's process stopped. Called when the
     * notification listener connects, when the screen opens and by the backup alarm.
     */
    void resumeOverdue() {
        synchronized (this) {
            long dueAt = settings.pendingDueAt();
            switch (AutoLockGate.overdue(System.currentTimeMillis(), dueAt)) {
                case WAIT:
                    if (pendingLock == null) {
                        schedule(dueAt, settings.pendingAlert());
                    }
                    return;
                case RUN:
                    if (pendingLock == null || pendingLock.isDone()) {
                        pendingLock = null;
                        settings.addLog("Auto-lock: running a lock that was due at " + time(dueAt));
                        commandWake.acquire(COMMAND_WAKE_MS);
                        worker.execute(() -> fireAutoLock(true));
                    }
                    return;
                case EXPIRED:
                    settings.clearPending();
                    settings.addLog("Auto-lock: dropped a lock that was due at " + time(dueAt)
                            + " (more than 15 minutes late)");
                    Notifications.cancel(app, Notifications.ID_COUNTDOWN);
                    changed();
                    return;
                case NONE:
                default:
            }
        }
    }

    private PendingIntent backupAlarmIntent() {
        return ActionReceiver.pending(app, ActionReceiver.ACTION_OVERDUE_CHECK);
    }

    /** In case Android stops the app during the countdown; inexact, so no special permission. */
    private void setBackupAlarm(long at) {
        AlarmManager alarms = app.getSystemService(AlarmManager.class);
        if (alarms != null) {
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, backupAlarmIntent());
        }
    }

    private void cancelBackupAlarm() {
        AlarmManager alarms = app.getSystemService(AlarmManager.class);
        if (alarms != null) {
            alarms.cancel(backupAlarmIntent());
        }
    }
}
