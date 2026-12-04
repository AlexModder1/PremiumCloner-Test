package top.niunaijun.blackbox.utils;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;

import java.util.List;
import java.util.Locale;
import java.util.Set;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.proxy.TwitterLoginKeepAliveService;
import top.niunaijun.blackbox.proxy.TwitterWebLoginActivity;

/**
 * Isolates Twitter/X login handling from Facebook and WhatsApp.
 * - Forces IMSDK_TWITTER_LOGIN_USING_WEB metadata to false when present.
 * - Redirects Twitter/X OAuth VIEW intents to host com.twitter.android / com.x.android when installed.
 * - Arms TwitterCallbackBridgeActivity + keep-alive for iMSDK Twitter CustomTab flows (in-comm1.globh.com).
 */
public final class TwitterLoginCompat {
    private static final String TAG = "TwitterLoginCompat";
    private static final String PREFS = "bbox_twitter_callback_bridge";
    private static final String KEY_GUEST_PACKAGE = "guest_package";
    private static final String KEY_USER_ID = "user_id";
    private static final String KEY_TWITTER_WEB = "IMSDK_TWITTER_LOGIN_USING_WEB";
    private static final String[] TWITTER_PACKAGES = {"com.twitter.android", "com.x.android"};

    private TwitterLoginCompat() {
    }

    public static void patchApplicationInfo(ApplicationInfo info) {
        if (info == null || info.metaData == null) {
            return;
        }
        try {
            Bundle meta = info.metaData;
            if (meta.containsKey(KEY_TWITTER_WEB)) {
                Object val = meta.get(KEY_TWITTER_WEB);
                if (val instanceof Boolean) {
                    if ((Boolean) val) {
                        meta.putBoolean(KEY_TWITTER_WEB, false);
                        Slog.d(TAG, "Patched " + KEY_TWITTER_WEB + " boolean -> false");
                    }
                } else if (val instanceof String) {
                    if (!"false".equalsIgnoreCase((String) val)) {
                        meta.putString(KEY_TWITTER_WEB, "false");
                        Slog.d(TAG, "Patched " + KEY_TWITTER_WEB + " string -> false");
                    }
                }
            }
        } catch (Throwable t) {
            Slog.w(TAG, "patchApplicationInfo failed: " + t.getMessage());
        }
    }

    public static void prepareExternalLogin(Intent intent) {
        if (intent == null) {
            return;
        }
        String pkg = intent.getPackage();
        if ("com.twitter.android".equals(pkg) || "com.x.android".equals(pkg)
                || (intent.getComponent() != null
                && ("com.twitter.android".equals(intent.getComponent().getPackageName())
                || "com.x.android".equals(intent.getComponent().getPackageName())))) {
            Slog.d(TAG, "Launching host Twitter app: pkg=" + pkg
                    + " cmp=" + intent.getComponent() + " action=" + intent.getAction());
            return;
        }

        if (!Intent.ACTION_VIEW.equals(intent.getAction())) {
            return;
        }
        Uri data = intent.getData();
        if (data == null) {
            return;
        }
        String host = data.getHost();
        if (host == null) {
            return;
        }
        String lowerHost = host.toLowerCase(Locale.ROOT);

        if (lowerHost.contains("globh.com")) {
            String path = data.getPath();
            if (path != null && path.toLowerCase(Locale.ROOT).contains("twitter")) {
                String guestPackage = BActivityThread.getAppPackageName();
                int userId = BActivityThread.getUserId();
                if (guestPackage != null && guestPackage.length() > 0) {
                    saveSession(guestPackage, userId);
                    startKeepAlive();
                    String origUrl = data.toString();
                    intent.setAction(Intent.ACTION_VIEW);
                    intent.setData(null);
                    intent.setPackage(BlackBoxCore.getHostPkg());
                    intent.setComponent(new ComponentName(
                            BlackBoxCore.getHostPkg(), TwitterWebLoginActivity.class.getName()));
                    intent.putExtra(TwitterWebLoginActivity.EXTRA_URL, origUrl);
                    intent.putExtra(TwitterWebLoginActivity.EXTRA_GUEST_PKG, guestPackage);
                    intent.putExtra(TwitterWebLoginActivity.EXTRA_USER_ID, userId);
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    Slog.d(TAG, "Routed iMSDK Twitter login to host TwitterWebLoginActivity for guest="
                            + guestPackage + " queryKeys=" + safeQueryKeys(data));
                }
            }
            return;
        }

        if (!isTwitterAuthHost(lowerHost)) {
            return;
        }

        String path = data.getPath();
        String lowerPath = path != null ? path.toLowerCase(Locale.ROOT) : "";
        if (!lowerPath.contains("oauth") && !lowerPath.contains("authorize") && !lowerPath.contains("login")) {
            return;
        }

        String installedTwitter = findHandlingTwitterPackage(data);
        if (installedTwitter != null) {
            intent.setComponent(null);
            intent.setPackage(installedTwitter);
            Slog.d(TAG, "Redirected Twitter OAuth VIEW intent to host app=" + installedTwitter
                    + " host=" + host + " path=" + path);
        }
    }

    private static boolean isTwitterAuthHost(String lowerHost) {
        return "twitter.com".equals(lowerHost)
                || lowerHost.endsWith(".twitter.com")
                || "x.com".equals(lowerHost)
                || lowerHost.endsWith(".x.com");
    }

    private static String findHandlingTwitterPackage(Uri data) {
        Context hostContext = BlackBoxCore.getContext();
        if (hostContext == null) {
            return null;
        }
        PackageManager hostPm = hostContext.getPackageManager();
        if (hostPm == null) {
            return null;
        }
        for (String twitterPkg : TWITTER_PACKAGES) {
            try {
                Intent probe = new Intent(Intent.ACTION_VIEW, data);
                probe.setPackage(twitterPkg);
                ResolveInfo ri = hostPm.resolveActivity(probe, PackageManager.MATCH_DEFAULT_ONLY);
                if (ri != null && ri.activityInfo != null) {
                    return twitterPkg;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static Uri replaceQueryParameter(Uri source, String key, String replacement) {
        Uri.Builder builder = source.buildUpon().clearQuery();
        Set<String> names = source.getQueryParameterNames();
        boolean found = false;
        for (String name : names) {
            List<String> values = source.getQueryParameters(name);
            if (key.equals(name)) {
                builder.appendQueryParameter(name, replacement);
                found = true;
            } else if (values == null || values.isEmpty()) {
                builder.appendQueryParameter(name, null);
            } else {
                for (String value : values) {
                    builder.appendQueryParameter(name, value);
                }
            }
        }
        if (!found) {
            builder.appendQueryParameter(key, replacement);
        }
        return builder.build();
    }

    private static String safeQueryKeys(Uri data) {
        try {
            return String.valueOf(data.getQueryParameterNames());
        } catch (Throwable ignored) {
            return "[]";
        }
    }

    private static void saveSession(String guestPackage, int userId) {
        try {
            Context context = BlackBoxCore.getContext();
            if (context == null) return;
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY_GUEST_PACKAGE, guestPackage)
                    .putInt(KEY_USER_ID, userId)
                    .apply();
        } catch (Throwable t) {
            Slog.w(TAG, "Unable to save Twitter callback session: " + t.getMessage());
        }
    }

    public static String getGuestPackage(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        return prefs.getString(KEY_GUEST_PACKAGE, null);
    }

    public static int getUserId(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        return prefs.getInt(KEY_USER_ID, 0);
    }

    public static void clearSession(Context context) {
        try {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply();
        } catch (Throwable ignored) {
        }
    }

    private static void startKeepAlive() {
        try {
            Context context = BlackBoxCore.getContext();
            if (context == null) return;
            Intent keepAlive = new Intent();
            keepAlive.setComponent(new ComponentName(
                    BlackBoxCore.getHostPkg(), TwitterLoginKeepAliveService.class.getName()));
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(keepAlive);
            } else {
                context.startService(keepAlive);
            }
        } catch (Throwable t) {
            Slog.w(TAG, "Unable to start Twitter keep-alive: " + t.getMessage());
        }
    }

    public static void stopKeepAlive(Context context) {
        try {
            Intent keepAlive = new Intent();
            keepAlive.setAction(TwitterLoginKeepAliveService.ACTION_STOP);
            keepAlive.setComponent(new ComponentName(
                    context.getPackageName(), TwitterLoginKeepAliveService.class.getName()));
            context.startService(keepAlive);
        } catch (Throwable ignored) {
        }
    }
}
