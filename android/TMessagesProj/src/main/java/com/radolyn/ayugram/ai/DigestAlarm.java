package com.radolyn.ayugram.ai;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;

/** One application alarm feeds one network-constrained job. No conversation data enters the intent. */
public final class DigestAlarm {
    private static final String WAKE="com.radolyn.ayugram.ai.DIGEST_WAKE";
    private static final int JOB=0x48514447;
    private DigestAlarm() {}

    private static Context context() { return ApplicationLoader.applicationContext; }
    private static PendingIntent alarm(Context c) {
        Intent intent=new Intent(c,Receiver.class).setAction(WAKE);
        return PendingIntent.getBroadcast(c,JOB,intent,PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
    }

    /** The manager supplies the earliest next occurrence across every Telegram account and provider. */
    static void schedule(long epochSeconds) {
        if (epochSeconds<=0) { cancel(); return; }
        Context c=context();
        if (c==null) return;
        AlarmManager alarms=(AlarmManager)c.getSystemService(Context.ALARM_SERVICE);
        if (alarms==null) return;
        if (epochSeconds>Long.MAX_VALUE/1000) return;
        long millis=epochSeconds*1000;
        try { alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,millis,alarm(c)); }
        catch (RuntimeException unavailable) { /* Opening the app is another catch-up opportunity. */ }
    }

    static void cancel() {
        Context c=context();
        if (c==null) return;
        AlarmManager alarms=(AlarmManager)c.getSystemService(Context.ALARM_SERVICE);
        if (alarms!=null) alarms.cancel(alarm(c));
        JobScheduler jobs=(JobScheduler)c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (jobs!=null) jobs.cancel(JOB);
    }

    /** Attempt the expedited quota first, then retain a normal job when the quota is exhausted. */
    static boolean enqueue() {
        Context c=context();
        if (c==null) return false;
        JobScheduler jobs=(JobScheduler)c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (jobs==null) return false;
        if (Build.VERSION.SDK_INT>=24) {
            if (jobs.getPendingJob(JOB)!=null) return true;
        } else {
            var pending=jobs.getAllPendingJobs();
            if (pending!=null) for (JobInfo job:pending) if (job.getId()==JOB) return true;
        }
        if (Build.VERSION.SDK_INT>=31) {
            try {
                if (jobs.schedule(builder(c).setExpedited(true).build())==JobScheduler.RESULT_SUCCESS) return true;
            } catch (RuntimeException unavailable) { }
        }
        try { return jobs.schedule(builder(c).build())==JobScheduler.RESULT_SUCCESS; }
        catch (RuntimeException unavailable) { return false; }
    }

    private static JobInfo.Builder builder(Context c) {
        return new JobInfo.Builder(JOB,new ComponentName(c,Service.class))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY);
    }

    public static final class Receiver extends BroadcastReceiver {
        @Override public void onReceive(Context context,Intent intent) {
            if (intent==null) return;
            String action=intent.getAction();
            if (!WAKE.equals(action) && !Intent.ACTION_BOOT_COMPLETED.equals(action)
                    && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action) && !Intent.ACTION_TIME_CHANGED.equals(action)
                    && !Intent.ACTION_TIMEZONE_CHANGED.equals(action)) return;
            PendingResult pending=goAsync();
            ApplicationLoader.postInitApplication();
            AndroidUtilities.runOnUIThread(()->{
                try {
                    DigestManager.restore();
                } finally { pending.finish(); }
            });
        }
    }

    public static final class Service extends JobService {
        private JobParameters active;
        private int generation;

        @Override public boolean onStartJob(JobParameters params) {
            final int run=++generation;
            active=params;
            ApplicationLoader.postInitApplication();
            AndroidUtilities.runOnUIThread(()->{
                if (active!=params || run!=generation) return;
                DigestManager.wake(()->AndroidUtilities.runOnUIThread(()->{
                    if (active!=params || run!=generation) return;
                    active=null;
                    jobFinished(params,false);
                }));
            });
            return true;
        }

        @Override public boolean onStopJob(JobParameters params) {
            if (active==params) { active=null;++generation; DigestManager.stopped(); }
            // A claimed occurrence is persisted before I/O, so a stopped job cannot create a second issue.
            return true;
        }
    }
}
