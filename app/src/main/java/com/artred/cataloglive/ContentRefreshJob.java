package com.artred.cataloglive;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import java.util.concurrent.TimeUnit;

public class ContentRefreshJob extends JobService {
    static final int JOB_ID = 24101;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Thread worker;

    static void schedule(Context context, Class<? extends ContentRefreshJob> service) {
        JobScheduler scheduler = context.getSystemService(JobScheduler.class);
        if (scheduler == null || scheduler.getPendingJob(JOB_ID) != null) return;
        JobInfo.Builder job = new JobInfo.Builder(JOB_ID, new ComponentName(context, service))
                .setPersisted(true)
                .setPeriodic(TimeUnit.HOURS.toMillis(24), TimeUnit.HOURS.toMillis(1));
        if (Build.VERSION.SDK_INT >= 28) {
            // A network can reach the website even when Android's connectivity probe is blocked.
            job.setRequiredNetwork(new NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                    .build());
        } else {
            job.setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY);
        }
        if (scheduler.schedule(job.build()) != JobScheduler.RESULT_SUCCESS) {
            Log.w(PublicSite.LOG, "Could not schedule the 24-hour website check");
        }
    }

    CatalogRepository createRepository(Network network) {
        return new CatalogRepository(this, url -> PublicSite.html(url, network), network);
    }

    @Override public boolean onStartJob(JobParameters params) {
        Network network = Build.VERSION.SDK_INT >= 28 ? params.getNetwork() : null;
        worker = new Thread(() -> {
            Thread current = Thread.currentThread();
            try {
                CatalogRepository repository = createRepository(network);
                CatalogRepository.Update catalog = repository.load(CatalogRepository.CATALOG, null);
                CatalogRepository.Update news = current.isInterrupted() ? null : repository.load(CatalogRepository.NEWS, null);
                repository.notifyNewItems(catalog, news);
            } catch (RuntimeException failed) {
                Log.w(PublicSite.LOG, "Background website check failed", failed);
            } finally {
                main.post(() -> {
                    if (worker != current) return;
                    worker = null;
                    jobFinished(params, false);
                });
            }
        }, "artred-website-check");
        worker.start();
        return true;
    }

    @Override public boolean onStopJob(JobParameters params) {
        if (worker != null) worker.interrupt();
        worker = null;
        return false;
    }
}
