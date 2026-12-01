package top.niunaijun.blackbox.utils;

import android.app.Activity;
import android.app.Application;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.proxy.WhatsAppLoginKeepAliveService;

/**
 * Jab guest game WhatsApp kholta hai to guest package + userId yaad rakhta hai,
 * taaki copy kiya hua auth link virtual game ko wapas bheja ja sake. Koi token/credential read ya store nahi hota.
 */
public final class WhatsAppLoginCompat {
    private static final String TAG = "WhatsAppLoginCompat";
    private static final String PREFS = "bbox_whatsapp_callback_bridge";
    private static final String KEY_PKG = "guest_package";
    private static final String KEY_USER = "user_id";
    public static final String CALLBACK_HOST = "h5.battlegroundsmobileindia.com";

    private static final Pattern AUTH_URL = Pattern.compile(
            "https://h5\\.battlegroundsmobileindia\\.com/in/itop/whatsapp/auth[^\\s\\[\\]]*");
    private static final long ARM_TTL_MS = 10 * 60 * 1000L;
    private static volatile long sArmedAt = 0L;
    private static volatile String sLastHandled = null;
    private static boolean sWatcherInstalled = false;

    private WhatsAppLoginCompat() {}

    /**
     * Fallback: WhatsApp ka link tap Android asli BGMI ko de deta hai. Isliye user link
     * long-press karke copy kare, game me wapas aaye, aur ye watcher clipboard se link
     * nikaal kar virtual game ko bhej deta hai. Sirf WhatsApp kholne ke 10 minute tak active.
     */
    public static synchronized void installClipboardWatcher(Application app) {
        if (app == null || sWatcherInstalled) return;
        sWatcherInstalled = true;
        final Handler h = new Handler(Looper.getMainLooper());
        app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityResumed(final Activity a) {
                if (sArmedAt == 0L) return;
                // Android 10+ me clipboard tabhi padh sakte hain jab window focus me ho.
                for (long d : new long[]{300L, 900L, 2000L}) {
                    h.postDelayed(() -> checkClipboard(a), d);
                }
            }
            @Override public void onActivityCreated(Activity a, Bundle b) {}
            @Override public void onActivityStarted(Activity a) {}
            @Override public void onActivityPaused(Activity a) {}
            @Override public void onActivityStopped(Activity a) {}
            @Override public void onActivitySaveInstanceState(Activity a, Bundle b) {}
            @Override public void onActivityDestroyed(Activity a) {}
        });
        Slog.d(TAG, "Clipboard watcher installed");
    }

    private static void checkClipboard(Activity a) {
        try {
            long armed = sArmedAt;
            if (armed == 0L || System.currentTimeMillis() - armed > ARM_TTL_MS) return;
            ClipboardManager cm = (ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null || !cm.hasPrimaryClip()) return;
            ClipData clip = cm.getPrimaryClip();
            if (clip == null || clip.getItemCount() == 0) return;
            CharSequence text = clip.getItemAt(0).coerceToText(a);
            if (text == null) return;
            Matcher m = AUTH_URL.matcher(text);
            if (!m.find()) return;
            final String url = m.group();
            if (url.equals(sLastHandled)) return;
            sLastHandled = url;
            sArmedAt = 0L;
            try {
                if (Build.VERSION.SDK_INT >= 28) cm.clearPrimaryClip();
                else cm.setPrimaryClip(ClipData.newPlainText("", ""));
            } catch (Throwable ignored) {}

            Intent target = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            target.addCategory(Intent.CATEGORY_DEFAULT);
            target.addCategory(Intent.CATEGORY_BROWSABLE);
            target.setPackage(BActivityThread.getAppPackageName());
            target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            Slog.d(TAG, "Clipboard auth link found, relaying to guest=" + BActivityThread.getAppPackageName());
            // Pehle relay, toast baad me (Toast virtual env me ClassCastException de raha tha).
            try {
                BlackBoxCore.getBActivityManager().startActivity(target, BActivityThread.getUserId());
                Slog.d(TAG, "startActivity relay done: " + target.getDataString());
            } catch (Throwable t) {
                Slog.e(TAG, "relay startActivity failed", t);
            }
        } catch (Throwable t) {
            Slog.w(TAG, "clipboard check failed: " + t);
        }
    }

    /** startActivity hook se call karo. */
    public static void prepareExternalLogin(Intent intent) {
        if (intent == null || !isWhatsAppIntent(intent)) return;
        String guest = BActivityThread.getAppPackageName();
        if (guest == null || guest.isEmpty()) return;
        try {
            Context c = BlackBoxCore.getContext();
            if (c == null) return;
            c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putString(KEY_PKG, guest)
                    .putInt(KEY_USER, BActivityThread.getUserId())
                    .apply();
            sArmedAt = System.currentTimeMillis();
            // Process zinda rakhne ke liye apni keep-alive foreground service.
            startKeepAlive();
            Slog.d(TAG, "WhatsApp bridge armed for guest=" + guest);
        } catch (Throwable t) {
            Slog.w(TAG, "arm failed: " + t.getMessage());
        }
    }

    private static boolean isWhatsAppIntent(Intent intent) {
        String pkg = intent.getPackage();
        if (pkg != null && pkg.startsWith("com.whatsapp")) return true;
        if (intent.getComponent() != null
                && intent.getComponent().getPackageName().startsWith("com.whatsapp")) return true;
        Uri d = intent.getData();
        if (d == null) return false;
        String scheme = d.getScheme();
        String host = d.getHost();
        return "whatsapp".equalsIgnoreCase(scheme)
                || "wa.me".equalsIgnoreCase(host)
                || "api.whatsapp.com".equalsIgnoreCase(host);
    }

    /** Host ke :black process me temporary foreground service (WhatsApp round-trip me process kill na ho). */
    public static void startKeepAlive() {
        try {
            Context context = BlackBoxCore.getContext();
            if (context == null) return;
            Intent keepAlive = new Intent();
            keepAlive.setComponent(new ComponentName(
                    BlackBoxCore.getHostPkg(), WhatsAppLoginKeepAliveService.class.getName()));
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(keepAlive);
            } else {
                context.startService(keepAlive);
            }
        } catch (Throwable t) {
            Slog.w(TAG, "Unable to start keep-alive: " + t.getMessage());
        }
    }

    public static String getGuestPackage(Context c) {
        SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        return p.getString(KEY_PKG, null);
    }

    public static int getUserId(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_USER, 0);
    }

    public static void clear(Context c) {
        try { c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply(); }
        catch (Throwable ignored) {}
    }
}
