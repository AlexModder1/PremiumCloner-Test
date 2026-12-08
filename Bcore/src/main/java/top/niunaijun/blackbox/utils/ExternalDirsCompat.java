package top.niunaijun.blackbox.utils;

import android.os.Environment;
import android.util.Log;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;

import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.core.env.BEnvironment;

/**
 * Android 11-17: ContextImpl.getExternalFilesDir()/getExternalCacheDir()/getObbDir() and
 * Environment.getExternalStorageDirectory() use Environment.sCurrentUser, which is built
 * once at class-init time, i.e. BEFORE BlackBox hooks StorageManager.getVolumeList().
 * So the virtual app got the REAL /storage/emulated/0/Android/data/<pkg>/cache path, which
 * its native code (libc open/opendir, not redirected) cannot use -> game shows
 * "issue with the read/write permissions of your device".
 *
 * Here we point the cached external dirs at the sandbox (/storage/emulated/0/SdCard).
 */
public final class ExternalDirsCompat {
    private static final String TAG = "ExternalDirsCompat";

    private ExternalDirsCompat() {}

        public static void fix(String packageName) {
        File sdcard = BEnvironment.getExternalStorageDirectory();
        try {
            FileUtils.mkdirs(BEnvironment.getExternalDataDir(packageName));
            FileUtils.mkdirs(new File(BEnvironment.getExternalDataDir(packageName), "files"));
            FileUtils.mkdirs(new File(BEnvironment.getExternalDataDir(packageName), "cache"));
            FileUtils.mkdirs(BEnvironment.getExternalObbDir(packageName));
            precreateUe4Tree(packageName);
            trySetUe4WorkingDirectory(packageName);
        } catch (Throwable t) {
            Log.w(TAG, "mkdirs failed", t);
        }
        try {
            Field f = Environment.class.getDeclaredField("sCurrentUser");
            f.setAccessible(true);
            Object userEnv = f.get(null);
            if (userEnv == null) return;
            Class<?> c = userEnv.getClass();
            while (c != null && c != Object.class) {
                for (Field uf : c.getDeclaredFields()) {
                    if (Modifier.isStatic(uf.getModifiers())) continue;
                    try {
                        uf.setAccessible(true);
                        if (uf.getType() == File[].class) {
                            uf.set(userEnv, new File[]{sdcard});
                        }
                    } catch (Throwable t) {
                        Log.w(TAG, "set " + uf.getName() + " failed", t);
                    }
                }
                c = c.getSuperclass();
            }
            Log.d(TAG, "external dirs -> " + sdcard + " | Environment.getExternalStorageDirectory()=" + Environment.getExternalStorageDirectory());
        } catch (Throwable t) {
            Log.w(TAG, "fix failed", t);
        }

        // ⚡ RE-PATCH: Android 14/15/17 lazy-init resets sCurrentUser fields
        try {
            Field f2 = Environment.class.getDeclaredField("sCurrentUser");
            f2.setAccessible(true);
            Object userEnv2 = f2.get(null);
            if (userEnv2 != null) {
                Class<?> c2 = userEnv2.getClass();
                while (c2 != null && c2 != Object.class) {
                    for (Field uf : c2.getDeclaredFields()) {
                        if (Modifier.isStatic(uf.getModifiers())) continue;
                        try {
                            uf.setAccessible(true);
                            if (uf.getType() == File[].class) {
                                File[] old = (File[]) uf.get(userEnv2);
                                if (old != null && old.length > 0) {
                                    File[] fixed = new File[old.length];
                                    for (int i = 0; i < old.length; i++) fixed[i] = sdcard;
                                    uf.set(userEnv2, fixed);
                                } else {
                                    uf.set(userEnv2, new File[]{sdcard});
                                }
                            }
                        } catch (Throwable ignored) {}
                    }
                    c2 = c2.getSuperclass();
                }
            }
            Log.d(TAG, "sCurrentUser re-patched: " + Environment.getExternalStorageDirectory());
        } catch (Throwable t) {
            Log.w(TAG, "re-patch sCurrentUser failed", t);
        }
    }

    /**
     * Unreal's Android launcher commonly passes the project descriptor as a relative path:
     * ../../../ShadowTrackerExtra/ShadowTrackerExtra.uproject . In the clone the native
     * process may inherit the host working directory, so that relative path resolves outside
     * the virtual UE4 tree. Put the process cwd at the packaged project directory.
     */
    private static void trySetUe4WorkingDirectory(String packageName) {
        if (packageName == null) return;
        boolean ue = packageName.startsWith("com.pubg.") || packageName.equals("com.tencent.ig")
                || packageName.equals("com.vng.pubgmobile") || packageName.equals("com.rekoo.pubgm")
                || packageName.equals("com.tencent.tmgp.pubgmhd");
        if (!ue) return;
        try {
            File projectDir = new File(BEnvironment.getExternalDataDir(packageName),
                    "files/UE4Game/ShadowTrackerExtra/ShadowTrackerExtra/Binaries");
            if (!projectDir.isDirectory() && !projectDir.mkdirs()) {
                Log.w(TAG, "UE4 project dir create failed: " + projectDir);
                return;
            }
            boolean ok = top.niunaijun.blackbox.core.RNative.setWorkingDirectory(projectDir.getAbsolutePath());
            Log.d(TAG, "UE4 cwd=" + projectDir + " set=" + ok);
        } catch (Throwable t) {
            Log.w(TAG, "UE4 cwd patch failed", t);
        }
    }

    /** Create the descriptor at the exact location implied by ../../../ from the UE4 project cwd. */
    private static void ensureUe4ProjectDescriptor(String packageName) {
        try {
            String json = "{\n" +
                    "  \"FileVersion\": 3,\n" +
                    "  \"EngineAssociation\": \"\",\n" +
                    "  \"Category\": \"\",\n" +
                    "  \"Description\": \"\"\n" +
                    "}\n";
            File[] roots = new File[] {
                    new File(BEnvironment.getExternalDataDir(packageName), "files/UE4Game/ShadowTrackerExtra"),
                    new File(BEnvironment.getExternalDataDir(packageName), "files/ShadowTrackerExtra")
            };
            for (File gameRoot : roots) {
                if (!gameRoot.isDirectory()) gameRoot.mkdirs();
                File descriptor = new File(gameRoot, "ShadowTrackerExtra.uproject");
                if (!descriptor.isFile() || descriptor.length() == 0) {
                    try (java.io.FileOutputStream out = new java.io.FileOutputStream(descriptor, false)) {
                        out.write(json.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    }
                    Log.d(TAG, "UE4 descriptor ensured: " + descriptor + " len=" + descriptor.length());
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "UE4 descriptor create failed", t);
        }
    }

    /** Diagnostics: what does the virtual app really get, and is the real path usable on this Android? */
    public static void diagnose(android.content.Context ctx, String packageName) {
        if (!isUe4GamePackage(packageName)) {
            return;
        }
        try {
            Log.d(TAG, "SDK_INT=" + android.os.Build.VERSION.SDK_INT + " pkg=" + packageName);
            dumpEnvironment();
            Log.d(TAG, "ctx.getExternalCacheDir()=" + ctx.getExternalCacheDir());
            Log.d(TAG, "ctx.getExternalFilesDir(null)=" + ctx.getExternalFilesDir(null));
            Log.d(TAG, "ctx.getObbDir()=" + ctx.getObbDir());
            File[] caches = ctx.getExternalCacheDirs();
            if (caches != null) for (File f : caches) Log.d(TAG, "ctx.getExternalCacheDirs[]=" + f);
            File real = new File("/storage/emulated/0/Android/data/" + packageName + "/cache");
            boolean existed = real.exists();
            boolean made = existed || real.mkdirs();
            File probe = new File(real, ".probe");
            boolean wrote = false;
            try { wrote = probe.createNewFile(); if (wrote) probe.delete(); } catch (Throwable t) { Log.d(TAG, "real write probe: " + t); }
            Log.d(TAG, "REAL " + real + " existed=" + existed + " mkdirs=" + made + " canWrite=" + real.canWrite() + " probeWrite=" + wrote);
            File sb = new File(BEnvironment.getExternalDataDir(packageName), "cache");
            File sbProbe = new File(sb, ".probe");
            boolean sbWrote = false;
            try { sb.mkdirs(); sbWrote = sbProbe.createNewFile(); if (sbWrote) sbProbe.delete(); } catch (Throwable t) { Log.d(TAG, "sandbox write probe: " + t); }
            Log.d(TAG, "SANDBOX " + sb + " exists=" + sb.exists() + " probeWrite=" + sbWrote);
            dumpConfig(new File(sb, "RemoteConfig.config"));
            dumpConfig(new File(real, "RemoteConfig.config"));
            // NOTE: never walk the UE4 saved tree here. On Android 14-17 listing a large dir under
            // /storage/emulated/0 (FUSE) can block the calling thread forever in getdents64
            // (observed: main thread stuck in UnixFileSystem.list0 at Paks/, permanent black screen).
            File realUe = new File("/storage/emulated/0/Android/data/" + packageName + "/files/UE4Game");
            Log.d(TAG, "REAL UE4Game " + realUe + " exists=" + realUe.exists());
            Log.d(TAG, "NOW=" + new java.util.Date());
            File sbUe = new File(BEnvironment.getExternalDataDir(packageName), "files/UE4Game/ShadowTrackerExtra/ShadowTrackerExtra/Saved/UpdateInfo");
            Log.d(TAG, "SANDBOX UpdateInfo " + sbUe + " exists=" + sbUe.isDirectory() + " canWrite=" + sbUe.canWrite());
            File sbObb = BEnvironment.getExternalObbDir(packageName);
            String[] obbFiles = sbObb.list();
            Log.d(TAG, "SANDBOX OBB " + sbObb + " files=" + (obbFiles == null ? "null" : java.util.Arrays.toString(obbFiles)));
        } catch (Throwable t) {
            Log.w(TAG, "diagnose failed", t);
        }
    }

    /**
     * Force the cached external dirs of a ContextImpl (field names are stable across Android 10-17)
     * to the sandbox. Android 17 no longer goes through the hooked StorageManager.getVolumeList()
     * route, so getExternalCacheDir()/getExternalFilesDir()/getObbDir() came back as the REAL
     * /storage/emulated/0/Android/... path which native code cannot open.
     */
    public static void patchContextImpl(Object contextImpl, String packageName) {
        if (contextImpl == null) return;
        if (packageName == null || packageName.isEmpty()) {
            try {
                packageName = BActivityThread.getAppPackageName();
            } catch (Throwable ignored) {
            }
        }
        if (packageName == null || packageName.isEmpty()) return;
        try {
            File data = BEnvironment.getExternalDataDir(packageName);
            File files = new File(data, "files");
            File cache = new File(data, "cache");
            File obb = BEnvironment.getExternalObbDir(packageName);
            File media = new File(BEnvironment.getExternalStorageDirectory(), "Android/media/" + packageName);
            files.mkdirs();
            cache.mkdirs();
            obb.mkdirs();
            media.mkdirs();
            // Name-agnostic: Samsung/vivo/iQOO builds of Android 17 may rename or re-order the cached
            // fields, so scan every File[] field of ContextImpl and decide by its name.
            int n = 0;
            n += setDirs(contextImpl, "mExternalFilesDirs", files);
            n += setDirs(contextImpl, "mExternalCacheDirs", cache);
            n += setDirs(contextImpl, "mObbDirs", obb);
            n += setDirs(contextImpl, "mExternalMediaDirs", media);
            n += patchByScan(contextImpl, files, cache, obb, media);
            if (n == 0) {
                n += patchNestedHelpers(contextImpl, files, cache, obb, media);
            }
        } catch (Throwable t) {
            Log.w(TAG, "patchContextImpl failed", t);
        }
    }

    private static volatile boolean sLoggedNoField = false;

    /** Scan File[] fields by name for cached external dirs that setDirs() could not find by exact name. */
        private static int patchByScan(Object ctx, File files, File cache, File obb, File media) {
        int n = 0;
        String[][] explicit = {
            {"mExternalFilesDirs", files.getAbsolutePath()},
            {"mExternalCacheDirs", cache.getAbsolutePath()},
            {"mExternalMediaDirs", media.getAbsolutePath()},
            {"mObbDirs", obb.getAbsolutePath()},
            {"mExternalFilesDirsForUser", files.getAbsolutePath()},
            {"mExternalCacheDirsForUser", cache.getAbsolutePath()},
            {"mObbDirsForUser", obb.getAbsolutePath()},
        };
        Class<?> c = ctx.getClass();
        while (c != null && c != Object.class) {
            for (String[] pair : explicit) {
                try {
                    Field f = c.getDeclaredField(pair[0]);
                    f.setAccessible(true);
                    if (f.getType() == File[].class) {
                        f.set(ctx, new File[]{new File(pair[1])});
                        n++;
                    }
                } catch (NoSuchFieldException ignored) {
                } catch (Throwable t) {
                    Log.w(TAG, "patchByScan explicit " + pair[0] + " failed", t);
                }
            }
            for (Field f : c.getDeclaredFields()) {
                try {
                    if (Modifier.isStatic(f.getModifiers()) || f.getType() != File[].class) continue;
                    String name = f.getName().toLowerCase(java.util.Locale.ROOT);
                    File target = null;
                    if (name.contains("obb")) target = obb;
                    else if (name.contains("media")) target = media;
                    else if (name.contains("cache") && name.contains("external")) target = cache;
                    else if (name.contains("external") && (name.contains("file") || name.contains("dir"))) target = files;
                    if (target == null) continue;
                    f.setAccessible(true);
                    f.set(ctx, new File[]{target});
                    n++;
                } catch (Throwable ignored) {
                }
            }
            c = c.getSuperclass();
        }
        return n;
    }

    /** Scan 1-level nested helper objects (e.g. Samsung/Android 17 ContextImpl wrappers) for cached File[] external dirs. */
    private static int patchNestedHelpers(Object ctx, File files, File cache, File obb, File media) {
        int n = 0;
        Class<?> c = ctx.getClass();
        while (c != null && c != Object.class) {
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive() || f.getType().isArray()) continue;
                String pkg = f.getType().getName();
                if (!pkg.startsWith("android.app.") && !pkg.startsWith("com.samsung.") && !pkg.startsWith("android.content.")) continue;
                try {
                    f.setAccessible(true);
                    Object nested = f.get(ctx);
                    if (nested != null && nested != ctx) {
                        n += patchByScan(nested, files, cache, obb, media);
                    }
                } catch (Throwable ignored) {
                }
            }
            c = c.getSuperclass();
        }
        return n;
    }

    private static int setDirs(Object contextImpl, String name, File dir) {
        Class<?> c = contextImpl.getClass();
        while (c != null && c != Object.class) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                if (f.getType() == File[].class) {
                    f.set(contextImpl, new File[]{dir});
                    return 1;
                }
                return 0;
            } catch (NoSuchFieldException e) {
                c = c.getSuperclass();
            } catch (Throwable t) {
                Log.w(TAG, "setDirs " + name + " failed", t);
                return 0;
            }
        }
        return 0;
    }

    /**
     * Called once the Application exists: verify that what the app will really see is the sandbox,
     * and log loudly if it is not (so the next logcat shows exactly which getter is still wrong).
     */
    public static void verify(android.content.Context ctx, String packageName) {
        try {
            File sdcard = BEnvironment.getExternalStorageDirectory();
            String root = sdcard.getAbsolutePath();
            File obb = ctx.getObbDir();
            File files = ctx.getExternalFilesDir(null);
            File cache = ctx.getExternalCacheDir();
            boolean obbOk = obb != null && obb.getAbsolutePath().startsWith(root);
            boolean filesOk = files != null && files.getAbsolutePath().startsWith(root);
            boolean cacheOk = cache != null && cache.getAbsolutePath().startsWith(root);
            Log.d(TAG, "VERIFY obbOk=" + obbOk + " filesOk=" + filesOk + " cacheOk=" + cacheOk
                    + " obb=" + obb + " files=" + files + " cache=" + cache);
            if (!obbOk || !filesOk || !cacheOk) {
                Log.w(TAG, "VERIFY: external dir getter still returns a non-sandbox path, patching again");
                fix(packageName);
                patchContextImpl(unwrap(ctx), packageName);
                File obb2 = ctx.getObbDir();
                Log.d(TAG, "VERIFY after repatch obb=" + obb2 + " files=" + ctx.getExternalFilesDir(null));
            }
        } catch (Throwable t) {
            Log.w(TAG, "verify failed", t);
        }
    }

    private static Object unwrap(android.content.Context ctx) {
        int depth = 0;
        while (ctx instanceof android.content.ContextWrapper && depth++ < 10) {
            android.content.Context b = ((android.content.ContextWrapper) ctx).getBaseContext();
            if (b == null) break;
            ctx = b;
        }
        return ctx;
    }

    /** Log size/head bytes of the HDmpve config; drop it if it is empty (an empty file can never be decrypted). */
    private static void dumpConfig(File f) {
        try {
            if (!f.exists()) {
                Log.d(TAG, "CONFIG " + f + " not present");
                return;
            }
            long len = f.length();
            StringBuilder hex = new StringBuilder();
            try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
                byte[] b = new byte[16];
                int n = in.read(b);
                for (int i = 0; i < n; i++) hex.append(String.format("%02x", b[i]));
            }
            Log.d(TAG, "CONFIG " + f + " len=" + len + " head=" + hex);
            if (len == 0) {
                Log.w(TAG, "CONFIG empty -> deleting: " + f.delete());
            }
        } catch (Throwable t) {
            Log.w(TAG, "dumpConfig failed " + f, t);
        }
    }

    /** Dump what Environment/StorageManager look like on this Android build (names, types, values). */
    public static void dumpEnvironment() {
        try {
            Log.d(TAG, "ENV getExternalStorageDirectory=" + Environment.getExternalStorageDirectory()
                    + " state=" + Environment.getExternalStorageState());
            try {
                Log.d(TAG, "ENV emulated=" + Environment.isExternalStorageEmulated());
            } catch (Throwable t) {
                Log.w(TAG, "ENV isExternalStorageEmulated failed: " + t);
            }
            try {
                Log.d(TAG, "ENV isExternalStorageManager=" + Environment.isExternalStorageManager());
            } catch (Throwable ignored) {}
            Field f = Environment.class.getDeclaredField("sCurrentUser");
            f.setAccessible(true);
            Object u = f.get(null);
            Log.d(TAG, "ENV sCurrentUser=" + (u == null ? "null" : u.getClass().getName()));
            if (u != null) {
                Class<?> c = u.getClass();
                while (c != null && c != Object.class) {
                    for (Field uf : c.getDeclaredFields()) {
                        try {
                            uf.setAccessible(true);
                            Object v = Modifier.isStatic(uf.getModifiers()) ? uf.get(null) : uf.get(u);
                            String val;
                            if (v instanceof Object[]) val = java.util.Arrays.toString((Object[]) v);
                            else val = String.valueOf(v);
                            Log.d(TAG, "ENV UserEnvironment." + uf.getName() + " : " + uf.getType().getSimpleName() + " = " + val);
                        } catch (Throwable t) {
                            Log.d(TAG, "ENV field " + uf.getName() + " unreadable: " + t);
                        }
                    }
                    c = c.getSuperclass();
                }
                for (java.lang.reflect.Method m : u.getClass().getDeclaredMethods()) {
                    Log.d(TAG, "ENV UserEnvironment method " + m.getName() + "/" + m.getParameterTypes().length);
                }
            }
            try {
                Object sm = android.os.storage.StorageManager.class
                        .getMethod("getVolumeList", int.class, int.class).invoke(null, 0, 0);
                if (sm instanceof Object[]) {
                    for (Object v : (Object[]) sm) {
                        Log.d(TAG, "ENV StorageManager.getVolumeList -> " + v.getClass().getMethod("getPath").invoke(v));
                    }
                }
            } catch (Throwable t) {
                Log.d(TAG, "ENV StorageManager.getVolumeList(int,int) failed: " + t);
            }
        } catch (Throwable t) {
            Log.w(TAG, "dumpEnvironment failed", t);
        }
    }

    /** Debug: show how the previous run of the game (UE4) saw its paths. */
    private static void dumpUe4Logs(File base) {
        Log.d(TAG, "UE4SCAN begin base=" + base);
        try {
            java.util.ArrayList<File> logs = new java.util.ArrayList<>();
            int[] count = {0};
            walk(base, 0, logs, count);
            Log.d(TAG, "UE4DIR entries listed=" + count[0] + " logs=" + logs.size() + " base=" + base);
            File newest = null;
            for (File l : logs) if (newest == null || l.lastModified() > newest.lastModified()) newest = l;
            if (newest == null) return;
            Log.d(TAG, "UE4LOG newest=" + newest + " len=" + newest.length());
            java.util.ArrayList<String> lines = new java.util.ArrayList<>();
            try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(newest))) {
                String ln;
                while ((ln = r.readLine()) != null && lines.size() < 20000) lines.add(ln);
            }
            int head = Math.min(60, lines.size());
            for (int i = 0; i < head; i++) Log.d(TAG, "UE4LOG[" + i + "] " + cut(lines.get(i)));
            java.util.regex.Pattern pat = java.util.regex.Pattern.compile(
                    "(?i)(path|dir|obb|update|apollo|hdmpve|external|storage|permission|fail|cannot|unable|denied|writ)");
            int shown = 0;
            for (int i = head; i < lines.size() && shown < 150; i++) {
                if (pat.matcher(lines.get(i)).find()) {
                    Log.d(TAG, "UE4LOG[" + i + "] " + cut(lines.get(i)));
                    shown++;
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "dumpUe4Logs failed", t);
        }
    }

    private static String cut(String s) {
        return s.length() > 300 ? s.substring(0, 300) : s;
    }

    private static void walk(File d, int depth, java.util.ArrayList<File> logs, int[] count) {
        if (d == null || depth > 8 || count[0] > 120) return;
        File[] fs = d.listFiles();
        if (fs == null) return;
        for (File f : fs) {
            count[0]++;
            if (count[0] <= 120) Log.d(TAG, "UE4DIR " + f + (f.isDirectory() ? "/" : " len=" + f.length())
                    + " mtime=" + new java.util.Date(f.lastModified()));
            if (f.isDirectory()) walk(f, depth + 1, logs, count);
            else if (f.getName().endsWith(".log")) logs.add(f);
        }
    }

    /**
     * Unreal Engine (PUBG/BGMI family) passes Saved/UpdateInfo/ to its updater as "apollopath".
     * In a fresh sandbox files/ only contains Download/ and the updater received a BLANK apollopath
     * ("init dir is blank" -> "user dir not usefull!"). On a working device the tree already existed.
     * Create the standard tree up-front (harmless if it already exists).
     */
    private static boolean isUe4GamePackage(String packageName) {
        if (packageName == null) return false;
        return packageName.startsWith("com.pubg.") || packageName.equals("com.tencent.ig")
                || packageName.equals("com.vng.pubgmobile") || packageName.equals("com.rekoo.pubgm")
                || packageName.equals("com.tencent.tmgp.pubgmhd");
    }

    private static void precreateUe4Tree(String packageName) {
    if (!isUe4GamePackage(packageName)) return;
    File saved = new File(BEnvironment.getExternalDataDir(packageName),
            "files/UE4Game/ShadowTrackerExtra/ShadowTrackerExtra/Saved");
    ensureUe4ProjectDescriptor(packageName);
    for (String d : new String[]{"UpdateInfo", "UpdateInfo/download", "UpdateInfo/current",
            "UpdateInfo/pending", "Logs", "Config", "Paks", "Paks/puffer_temp",
            "SaveGames", "CachePaks", "MoviesPakDir", "PufferTmpDir",
            "PufferEifs0", "PufferEifs0/puffer_temp"}) {
        File f = new File(saved, d);
        if (!f.isDirectory() && !f.mkdirs()) {
            Log.w(TAG, "precreate failed: " + f);
        }
    }
    File apollo = new File(BEnvironment.getExternalDataDir(packageName), "files/Apollo");
    apollo.mkdirs();
    new File(apollo, "User_Data").mkdirs();
    new File(apollo, "cache").mkdirs();
    new File(apollo, "temp").mkdirs();
    new File(apollo, "downloading").mkdirs();
    cleanupApolloTestFilesAsync(new File(saved, "Paks"));
    Log.d(TAG, "precreated UE4 tree: " + saved);
}

    private static volatile boolean sApolloCleanupStarted = false;

    private static void cleanupApolloTestFilesAsync(final File paksDir) {
        if (sApolloCleanupStarted || paksDir == null || !paksDir.isDirectory()) return;
        sApolloCleanupStarted = true;
        Thread t = new Thread(() -> {
            try {
                if (!new File(paksDir, "apollo_test_dir_file.test0").exists()) {
                    return;
                }
                String[] stale = paksDir.list((dir, name) -> name != null && name.startsWith("apollo_test_dir_file.test"));
                if (stale != null && stale.length > 0) {
                    int deleted = 0;
                    for (String name : stale) {
                        if (new File(paksDir, name).delete()) deleted++;
                    }
                    Log.d(TAG, "cleaned " + deleted + "/" + stale.length + " stale apollo_test_dir_file.test* in " + paksDir);
                }
            } catch (Throwable tr) {
                Log.w(TAG, "cleanupApolloTestFilesAsync failed", tr);
            }
        }, "PC-ApolloCleanup");
        t.setDaemon(true);
        t.start();
    }
}
