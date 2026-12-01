package com.google.metaglobalxianesp;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.os.Bundle;
import android.util.Log;

import java.io.File;
import java.io.FileWriter;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.configuration.ClientConfiguration;

public final class PremiumClonerApp extends Application
        implements Thread.UncaughtExceptionHandler {

    private static final String TAG = "PremiumClonerApp";
    private static final String CRASH_DIR = "crash-logs";

    private static PremiumClonerApp singleton;
    private static PremiumClonerApp gApp;
    private Thread.UncaughtExceptionHandler defaultExceptionHandler;

    public static PremiumClonerApp get() {
        return gApp;
    }

    public static PremiumClonerApp getInstance() {
        return singleton;
    }

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(base);
        singleton = this;
        gApp = this;

        defaultExceptionHandler = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(this);

        try {
            BlackBoxCore.get().doAttachBaseContext(base, new ClientConfiguration() {
                @Override
                public String getHostPackageName() {
                    return base.getPackageName();
                }
            });
            Log.i(TAG, "BlackBoxCore attachBaseContext completed");
        } catch (Throwable t) {
            Log.e(TAG, "BlackBoxCore attachBaseContext failed", t);
            writeDiagnostic("BlackBoxCore attachBaseContext failed", t);
            throw t;
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();

        try {
            BlackBoxCore.get().doCreate();
            Log.i(TAG, "BlackBoxCore doCreate completed");
        } catch (Throwable t) {
            Log.e(TAG, "BlackBoxCore doCreate failed", t);
            writeDiagnostic("BlackBoxCore doCreate failed", t);
            throw t;
        }

        registerActivityLifecycleCallbacks(new ActivityLifecycleCallbacks() {
            @Override
            public void onActivityCreated(Activity activity, Bundle state) {
                Log.d(TAG, "Activity created: " + activity.getClass().getName());
            }

            @Override
            public void onActivityStarted(Activity activity) {
                Log.d(TAG, "Activity started: " + activity.getClass().getName());
            }

            @Override
            public void onActivityResumed(Activity activity) {
                Log.d(TAG, "Activity resumed: " + activity.getClass().getName());
                if (activity instanceof MainActivity) {
                    ExitReasonReporter.collect(PremiumClonerApp.this);
                    ExitReasonReporter.showIfPending(activity);
                }
            }

            @Override
            public void onActivityPaused(Activity activity) {
                Log.d(TAG, "Activity paused: " + activity.getClass().getName());
            }

            @Override
            public void onActivityStopped(Activity activity) {
                Log.d(TAG, "Activity stopped: " + activity.getClass().getName());
            }

            @Override
            public void onActivitySaveInstanceState(Activity activity, Bundle state) {
                Log.d(TAG, "Activity state saved: " + activity.getClass().getName());
            }

            @Override
            public void onActivityDestroyed(Activity activity) {
                Log.d(TAG, "Activity destroyed: " + activity.getClass().getName());
            }
        });
    }

    @Override
    public void uncaughtException(Thread thread, Throwable throwable) {
        writeDiagnostic("Uncaught exception on thread " + thread.getName(), throwable);
        if (defaultExceptionHandler != null) {
            defaultExceptionHandler.uncaughtException(thread, throwable);
        } else {
            android.os.Process.killProcess(android.os.Process.myPid());
            System.exit(1);
        }
    }

    private void writeDiagnostic(String heading, Throwable throwable) {
        try {
            File dir = new File(getFilesDir(), CRASH_DIR);
            if (!dir.exists() && !dir.mkdirs()) {
                Log.e(TAG, "Could not create diagnostic directory: " + dir);
                return;
            }

            String stamp = new SimpleDateFormat("yyyy-MM-dd_HH-mm-ss",
                    Locale.getDefault()).format(new Date());
            File file = new File(dir, "diagnostic_" + stamp + ".txt");

            try (PrintWriter writer = new PrintWriter(new FileWriter(file, true))) {
                writer.println("Time: " + stamp);
                writer.println("Package: " + getPackageName());
                writer.println("Android: " + android.os.Build.VERSION.RELEASE
                        + " (API " + android.os.Build.VERSION.SDK_INT + ")");
                writer.println("Device: " + android.os.Build.MANUFACTURER
                        + " " + android.os.Build.MODEL);
                writer.println(heading);
                if (throwable != null) {
                    StringWriter stack = new StringWriter();
                    throwable.printStackTrace(new PrintWriter(stack));
                    writer.println(stack);
                }
            }
        } catch (Throwable loggingError) {
            Log.e(TAG, "Failed to write diagnostic log", loggingError);
        }
    }
}
