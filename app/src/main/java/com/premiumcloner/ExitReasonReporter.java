package com.google.metaglobalxianesp;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.app.ApplicationExitInfo;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.util.Log;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileWriter;
import java.io.PrintWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Reads Android's record of why this app's processes (host + virtual app processes)
 * last exited, logs it, saves it to a file, and shows it once in a dialog.
 * Needs API 30+; does nothing on older versions.
 */
final class ExitReasonReporter {

    private static final String TAG = "ExitReason";
    private static final String PREFS = "exit_reason_prefs";
    private static final String KEY_LAST_TS = "last_ts";

    private static String pendingReport;

    private ExitReasonReporter() {
    }

    /** Call from the host process only (not from virtual app processes). */
    static void collect(Context ctx) {
        if (Build.VERSION.SDK_INT < 30) {
            return;
        }
        try {
            ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) {
                return;
            }
            List<ApplicationExitInfo> list = am.getHistoricalProcessExitReasons(null, 0, 10);
            if (list == null || list.isEmpty()) {
                return;
            }

            SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            long lastTs = sp.getLong(KEY_LAST_TS, 0L);
            long newest = lastTs;

            SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault());
            StringBuilder sb = new StringBuilder();

            for (ApplicationExitInfo info : list) {
                long ts = info.getTimestamp();
                if (ts <= lastTs) {
                    continue;
                }
                if (ts > newest) {
                    newest = ts;
                }
                sb.append("Time: ").append(fmt.format(new Date(ts))).append('\n')
                        .append("Process: ").append(info.getProcessName()).append('\n')
                        .append("Reason: ").append(reasonName(info.getReason())).append('\n')
                        .append("Status/signal: ").append(info.getStatus()).append('\n')
                        .append("Description: ").append(info.getDescription()).append('\n')
                        .append("PSS(KB): ").append(info.getPss())
                        .append("  RSS(KB): ").append(info.getRss()).append("\n\n");
            }

            if (sb.length() == 0) {
                return;
            }

            sp.edit().putLong(KEY_LAST_TS, newest).apply();

            String report = sb.toString();
            Log.w(TAG, "Previous process exits:\n" + report);
            writeFile(ctx, report);
            pendingReport = report;
        } catch (Throwable t) {
            Log.e(TAG, "collect failed", t);
        }
    }

    /** Show the pending report once, on the first resumed activity. */
    static void showIfPending(final Activity activity) {
        final String report = pendingReport;
        if (report == null) {
            return;
        }
        pendingReport = null;
        try {
            TextView tv = new TextView(activity);
            tv.setText(report);
            tv.setTextIsSelectable(true);
            tv.setTextSize(13f);
            int pad = (int) (16 * activity.getResources().getDisplayMetrics().density);
            tv.setPadding(pad, pad, pad, pad);
            ScrollView sv = new ScrollView(activity);
            sv.addView(tv);

            new AlertDialog.Builder(activity)
                    .setTitle("Why the last process closed")
                    .setView(sv)
                    .setPositiveButton("Copy", (d, w) -> {
                        ClipboardManager cm = (ClipboardManager)
                                activity.getSystemService(Context.CLIPBOARD_SERVICE);
                        if (cm != null) {
                            cm.setPrimaryClip(ClipData.newPlainText("exit reasons", report));
                            Toast.makeText(activity, "Copied", Toast.LENGTH_SHORT).show();
                        }
                    })
                    .setNegativeButton("Close", null)
                    .show();
        } catch (Throwable t) {
            Log.e(TAG, "showIfPending failed", t);
        }
    }

    private static void writeFile(Context ctx, String report) {
        try {
            File dir = new File(ctx.getFilesDir(), "crash-logs");
            if (!dir.exists() && !dir.mkdirs()) {
                return;
            }
            try (PrintWriter w = new PrintWriter(new FileWriter(new File(dir, "exit_reasons.txt"), true))) {
                w.println("---- recorded " + new Date() + " ----");
                w.println(report);
            }
        } catch (Throwable t) {
            Log.e(TAG, "writeFile failed", t);
        }
    }

    private static String reasonName(int r) {
        switch (r) {
            case ApplicationExitInfo.REASON_EXIT_SELF: return "EXIT_SELF (process called exit itself)";
            case ApplicationExitInfo.REASON_SIGNALED: return "SIGNALED (killed by a signal; see status number: 11=SEGV, 6=ABRT, 9=KILL)";
            case ApplicationExitInfo.REASON_LOW_MEMORY: return "LOW_MEMORY (killed by system, out of memory)";
            case ApplicationExitInfo.REASON_CRASH: return "CRASH (Java exception)";
            case ApplicationExitInfo.REASON_CRASH_NATIVE: return "CRASH_NATIVE (native crash)";
            case ApplicationExitInfo.REASON_ANR: return "ANR (not responding)";
            case ApplicationExitInfo.REASON_INITIALIZATION_FAILURE: return "INITIALIZATION_FAILURE";
            case ApplicationExitInfo.REASON_PERMISSION_CHANGE: return "PERMISSION_CHANGE";
            case ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE: return "EXCESSIVE_RESOURCE_USAGE";
            case ApplicationExitInfo.REASON_USER_REQUESTED: return "USER_REQUESTED";
            case ApplicationExitInfo.REASON_USER_STOPPED: return "USER_STOPPED";
            case ApplicationExitInfo.REASON_DEPENDENCY_DIED: return "DEPENDENCY_DIED";
            case ApplicationExitInfo.REASON_OTHER: return "OTHER";
            default: return "UNKNOWN(" + r + ")";
        }
    }
}
