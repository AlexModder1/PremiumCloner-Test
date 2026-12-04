package top.niunaijun.blackbox.utils;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Bundle;

import java.util.Locale;

import top.niunaijun.blackbox.BlackBoxCore;

/**
 * Isolates Twitter/X login handling from Facebook and WhatsApp.
 * - Forces IMSDK_TWITTER_LOGIN_USING_WEB metadata to false when present so IMSDK prefers the host Twitter app.
 * - Redirects Twitter/X OAuth VIEW intents from Chrome/browser to the host com.twitter.android / com.x.android app when installed.
 */
public final class TwitterLoginCompat {
    private static final String TAG = "TwitterLoginCompat";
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
            String redirectUri = null;
            try {
                redirectUri = data.getQueryParameter("redirect_uri");
            } catch (Throwable ignored) {
            }
            Slog.d(TAG, "iMSDK CustomTab intent: pkg=" + pkg
                    + " host=" + host + " path=" + data.getPath()
                    + " redirect_uri=" + redirectUri);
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
}
