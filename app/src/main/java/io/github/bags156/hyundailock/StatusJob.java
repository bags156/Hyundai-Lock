package io.github.bags156.hyundailock;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;

/**
 * About once an hour while you're signed in, asks Hyundai for the car's saved status, so the app,
 * its tile and your launcher's "Your apps" stay current. It never wakes the car: that's slow, uses
 * up the car's limited remote requests and draws on its 12V battery. Android runs it with other
 * background work and only when there's a network, so it costs one small request.
 */
public class StatusJob extends JobService {
    static final int ID = 4100;
    private static final long PERIOD_MS = 60 * 60_000L;
    private static final long FLEX_MS = 15 * 60_000L;

    /**
     * Schedules the hourly check if you're signed in and it isn't already; cancels it if you aren't.
     * Must run as this app: from a content provider call, clear the caller's identity first. It's
     * called from the app's screen and its notification listener, so it never throws: a check that
     * can't be scheduled must not take auto-lock or the app down with it.
     */
    static void ensure(Context context) {
        try {
            schedule(context);
        } catch (RuntimeException e) {
            new AppSettings(context).addLog("Hourly check couldn't be scheduled: " + e.getMessage());
        }
    }

    private static void schedule(Context context) {
        JobScheduler jobs = context.getSystemService(JobScheduler.class);
        if (jobs == null) {
            return;
        }
        if (!new AppSettings(context).ready()) {
            jobs.cancel(ID);
            return;
        }
        if (jobs.getPendingJob(ID) != null) {
            return;
        }
        jobs.schedule(new JobInfo.Builder(ID, new ComponentName(context, StatusJob.class))
                .setPeriodic(PERIOD_MS, FLEX_MS)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true)
                .build());
    }

    static void cancel(Context context) {
        JobScheduler jobs = context.getSystemService(JobScheduler.class);
        if (jobs != null) {
            jobs.cancel(ID);
        }
    }

    @Override
    public boolean onStartJob(JobParameters params) {
        if (!new AppSettings(this).ready()) {
            cancel(this);
            return false;
        }
        CarControl.get(this).refreshInBackground(() -> jobFinished(params, false));
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        // The next hour's check will do.
        return false;
    }
}
