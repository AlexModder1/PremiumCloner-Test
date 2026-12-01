package top.niunaijun.blackbox.utils;

import android.Manifest;
import android.os.Build;
import android.os.Environment;

import java.io.File;

import top.niunaijun.blackbox.core.env.BEnvironment;

/**
 * Android 13-17 fix.
 *
 * Virtual apps (PUBG/BGMI etc.) ask for READ_MEDIA_* / READ_EXTERNAL_STORAGE /
 * WRITE_EXTERNAL_STORAGE. The host is a legacy (targetSdk 28) app that only holds
 * MANAGE_EXTERNAL_STORAGE ("All files access"). On newer Android builds the system
 * answers DENIED for the granular permissions (and for the virtual package name),
 * so the game shows "issue with the read/write permissions of your device".
 *
 * When the host really has file access, we report storage permissions as GRANTED.
 */
public final class StoragePermissionCompat {
    private StoragePermissionCompat() {}

    public static boolean isStoragePermission(String p) {
        if (p == null) return false;
        return Manifest.permission.READ_EXTERNAL_STORAGE.equals(p)
                || Manifest.permission.WRITE_EXTERNAL_STORAGE.equals(p)
                || "android.permission.MANAGE_EXTERNAL_STORAGE".equals(p)
                || "android.permission.READ_MEDIA_IMAGES".equals(p)
                || "android.permission.READ_MEDIA_VIDEO".equals(p)
                || "android.permission.READ_MEDIA_AUDIO".equals(p)
                || "android.permission.READ_MEDIA_VISUAL_USER_SELECTED".equals(p)
                || "android.permission.ACCESS_MEDIA_LOCATION".equals(p);
    }

    /** true if the host (not the virtual app) can really read/write shared storage. */
    public static boolean hostHasStorageAccess() {
        try {
            if (Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager()) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        try {
            File sd = BEnvironment.getExternalStorageDirectory();
            if (sd != null && sd.isDirectory() && sd.canWrite()) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** Return the first android.permission string found in args (any position). */
    public static String findPermission(Object[] args) {
        if (args == null) return null;
        for (Object arg : args) {
            if (arg instanceof String) {
                String s = (String) arg;
                if (s.startsWith("android.permission.")) return s;
            }
        }
        return null;
    }

    public static boolean shouldGrant(Object[] args) {
        String p = findPermission(args);
        return isStoragePermission(p) && hostHasStorageAccess();
    }
}
