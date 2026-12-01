package top.niunaijun.blackbox.crash;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.util.Log;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.atomic.AtomicBoolean;

import top.niunaijun.blackbox.BuildConfig;

/**
 * Reads the native crash log written by CrashLogger (bcore_crash.txt) and pushes
 * every new native crash block to a GitHub repository as an issue, tagged with the
 * device model, so crashes from different testers can be grouped and fixed online.
 */
public final class CrashReporter {

    private static final String TAG = "BcoreCrashReporter";
    private static final String PREFS = "bcore_crash_reporter";
    private static final String KEY_HASHES = "uploaded_hashes";
    private static final int MAX_ISSUES_PER_RUN = 6;
    private static final int MAX_BODY_CHARS = 60000;
    private static final int MAX_READ_BYTES = 2 * 1024 * 1024;

    private static final AtomicBoolean sStarted = new AtomicBoolean(false);
    private static String sAppVersion = "?";

    private CrashReporter() {
    }

    public static void init(final Context context) {
        if (context == null) {
            return;
        }
        try {
            android.content.pm.PackageInfo pi = context.getPackageManager()
                    .getPackageInfo(context.getPackageName(), 0);
            sAppVersion = pi.versionName + " (" + pi.versionCode + ")";
        } catch (Throwable ignored) {
        }
        if (!BuildConfig.CRASH_UPLOAD_ENABLED) {
            Log.d(TAG, "GitHub crash upload disabled (no token compiled in)");
            return;
        }
        if (!sStarted.compareAndSet(false, true)) {
            return;
        }
        final Context app = context.getApplicationContext() != null
                ? context.getApplicationContext() : context;
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    uploadPending(app);
                } catch (Throwable t) {
                    Log.e(TAG, "Crash upload failed", t);
                }
            }
        }, "bcore-crash-uploader");
        t.setDaemon(true);
        t.start();
    }

    private static void uploadPending(Context context) {
        String content = readCrashLog();
        if (content == null || content.isEmpty()) {
            Log.d(TAG, "No crash log found");
            return;
        }
        List<String> blocks = splitCrashBlocks(content);
        if (blocks.isEmpty()) {
            return;
        }
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        Set<String> done = new HashSet<>(prefs.getStringSet(KEY_HASHES, new HashSet<String>()));
        int uploaded = 0;
        int failed = 0;
        for (String block : blocks) {
            String hash = sha256(block);
            if (done.contains(hash)) {
                continue;
            }
            if (uploaded >= MAX_ISSUES_PER_RUN) {
                break;
            }
            boolean ok = postIssue(block);
            if (ok) {
                done.add(hash);
                uploaded++;
            } else {
                failed++;
            }
        }
        if (uploaded > 0) {
            // Keep the dedupe set bounded.
            if (done.size() > 400) {
                done = new HashSet<>(new ArrayList<>(done).subList(done.size() - 200, done.size()));
            }
            prefs.edit().putStringSet(KEY_HASHES, done).apply();
            Log.i(TAG, "Uploaded " + uploaded + " crash report(s), failed=" + failed);
        }
    }

    private static File[] crashLogCandidates() {
        return new File[]{
                new File("/sdcard/Download/bcore_crash.txt"),
                new File("/storage/emulated/0/Download/bcore_crash.txt"),
                new File("/sdcard/bcore_crash.txt")
        };
    }

    private static String readCrashLog() {
        for (File f : crashLogCandidates()) {
            try {
                if (!f.exists() || !f.canRead() || f.length() == 0) {
                    continue;
                }
                long len = f.length();
                long skip = Math.max(0, len - MAX_READ_BYTES);
                InputStream in = new FileInputStream(f);
                try {
                    long skipped = 0;
                    while (skipped < skip) {
                        long s = in.skip(skip - skipped);
                        if (s <= 0) break;
                        skipped += s;
                    }
                    BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
                    StringBuilder sb = new StringBuilder();
                    String line;
                    while ((line = reader.readLine()) != null) {
                        sb.append(line).append('\n');
                    }
                    if (sb.length() > 0) {
                        return sb.toString();
                    }
                } finally {
                    try { in.close(); } catch (Throwable ignored) { }
                }
            } catch (Throwable t) {
                Log.w(TAG, "Unable to read " + f + ": " + t);
            }
        }
        return null;
    }

    private static List<String> splitCrashBlocks(String content) {
        List<String> blocks = new ArrayList<>();
        String[] lines = content.split("\n", -1);
        StringBuilder current = null;
        for (String line : lines) {
            if (line.startsWith("=== NATIVE CRASH")) {
                if (current != null && current.length() > 0) {
                    blocks.add(current.toString());
                }
                current = new StringBuilder();
            }
            if (current != null) {
                current.append(line).append('\n');
            }
        }
        if (current != null && current.length() > 0) {
            blocks.add(current.toString());
        }
        return blocks;
    }

    private static String field(String block, String prefix) {
        for (String line : block.split("\n")) {
            String trimmed = line.trim();
            if (trimmed.startsWith(prefix)) {
                return trimmed.substring(prefix.length()).trim();
            }
        }
        return "";
    }

    private static String deviceLabel(String block) {
        String dev = field(block, "DEVICE:");
        if (dev.isEmpty()) {
            return Build.MANUFACTURER + " " + Build.MODEL;
        }
        int pipe = dev.indexOf('|');
        return pipe > 0 ? dev.substring(0, pipe).trim() : dev;
    }

    private static String signalName(String block) {
        String sig = field(block, "=== NATIVE CRASH sig=");
        if (!sig.isEmpty()) {
            int sp = sig.indexOf(' ');
            if (sp > 0) sig = sig.substring(0, sp);
            try {
                switch (Integer.parseInt(sig)) {
                    case 4: return "SIGILL";
                    case 6: return "SIGABRT";
                    case 7: return "SIGBUS";
                    case 11: return "SIGSEGV";
                    default: return "SIG" + sig;
                }
            } catch (Throwable ignored) { }
        }
        return "NATIVE";
    }

    private static String processName(String block) {
        String p = field(block, "PROCESS:");
        if (!p.isEmpty()) {
            return p;
        }
        String header = field(block, "=== NATIVE CRASH sig=");
        int open = header.lastIndexOf('(');
        int close = header.lastIndexOf(')');
        if (open >= 0 && close > open) {
            return header.substring(open + 1, close);
        }
        return "?";
    }

    private static boolean postIssue(String block) {
        String repo = BuildConfig.CRASH_GITHUB_REPO;
        if (repo == null || repo.isEmpty()) {
            return false;
        }
        String device = deviceLabel(block);
        String signal = signalName(block);
        String process = processName(block);
        String time = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
                .format(new Date());
        String title = "[Crash] " + device + " | " + signal + " | " + process + " | " + time;

        String trimmed = block.length() > MAX_BODY_CHARS
                ? block.substring(0, MAX_BODY_CHARS) + "\n... (truncated)"
                : block;

        StringBuilder body = new StringBuilder();
        body.append("**Auto-reported by BlackBox CrashReporter**\n\n");
        body.append("| Field | Value |\n|---|---|\n");
        body.append("| Device | ").append(escapeMd(device)).append(" |\n");
        body.append("| Model | ").append(escapeMd(Build.MODEL)).append(" |\n");
        body.append("| Manufacturer | ").append(escapeMd(Build.MANUFACTURER)).append(" |\n");
        body.append("| Android | ").append(Build.VERSION.RELEASE)
                .append(" (API ").append(Build.VERSION.SDK_INT).append(") |\n");
        body.append("| ABIs | ").append(escapeMd(joinAbis())).append(" |\n");
        body.append("| Process | ").append(escapeMd(process)).append(" |\n");
        body.append("| Signal | ").append(signal).append(" |\n");
        body.append("| App version | ").append(escapeMd(sAppVersion)).append(" |\n\n");
        body.append("<details><summary>Native crash log</summary>\n\n```text\n");
        body.append(trimmed);
        body.append("\n```\n</details>\n");

        HttpURLConnection conn = null;
        try {
            URL url = new URL("https://api.github.com/repos/" + repo + "/issues");
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(30000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Authorization", "Bearer " + BuildConfig.CRASH_GITHUB_TOKEN);
            conn.setRequestProperty("Accept", "application/vnd.github+json");
            conn.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
            conn.setRequestProperty("User-Agent", "BlackBox-CrashReporter");
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");

            JSONObject payload = new JSONObject();
            payload.put("title", title);
            payload.put("body", body.toString());
            byte[] out = payload.toString().getBytes(StandardCharsets.UTF_8);

            OutputStream os = conn.getOutputStream();
            try {
                os.write(out);
                os.flush();
            } finally {
                try { os.close(); } catch (Throwable ignored) { }
            }

            int code = conn.getResponseCode();
            if (code >= 200 && code < 300) {
                Log.i(TAG, "Created issue: " + title);
                return true;
            }
            String err = readAll(code >= 400 ? conn.getErrorStream() : conn.getInputStream());
            Log.w(TAG, "GitHub responded " + code + ": " + err);
            return false;
        } catch (Throwable t) {
            Log.w(TAG, "Issue upload failed: " + t);
            return false;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static String readAll(InputStream in) {
        if (in == null) return "";
        try {
            BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            String line;
            int count = 0;
            while ((line = r.readLine()) != null && count++ < 40) {
                sb.append(line).append('\n');
            }
            r.close();
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    private static String joinAbis() {
        try {
            String[] abis = Build.SUPPORTED_ABIS;
            if (abis == null || abis.length == 0) return "?";
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < abis.length; i++) {
                if (i > 0) sb.append(", ");
                sb.append(abis[i]);
            }
            return sb.toString();
        } catch (Throwable t) {
            return "?";
        }
    }

    private static String escapeMd(String s) {
        if (s == null) return "?";
        return s.replace("|", "\\|").replace("\n", " ");
    }

    private static String sha256(String text) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 16; i++) {
                sb.append(String.format(Locale.US, "%02x", digest[i]));
            }
            return sb.toString();
        } catch (Throwable t) {
            return Integer.toHexString(text.hashCode());
        }
    }
}
