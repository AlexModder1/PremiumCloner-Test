package top.niunaijun.blackbox.fake.service;

import android.os.IInterface;
import android.os.storage.StorageVolume;

import java.lang.reflect.Method;

import black.android.os.BRServiceManager;
import black.android.os.mount.BRIMountServiceStub;
import black.android.os.storage.BRIStorageManagerStub;
import black.android.os.storage.BRStorageVolume;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.core.env.BEnvironment;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;
import top.niunaijun.blackbox.utils.MethodParameterUtils;
import top.niunaijun.blackbox.utils.Slog;
import top.niunaijun.blackbox.utils.compat.BuildCompat;

public class IStorageManagerProxy extends BinderInvocationStub {
    private static int sVolLogCount = 0;

    public IStorageManagerProxy() {
        super(BRServiceManager.get().getService("mount"));
    }

    @Override
    protected Object getWho() {
        IInterface mount;
        if (BuildCompat.isOreo()) {
            mount = BRIStorageManagerStub.get().asInterface(BRServiceManager.get().getService("mount"));
        } else {
            mount = BRIMountServiceStub.get().asInterface(BRServiceManager.get().getService("mount"));
        }
        return mount;
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        replaceSystemService("mount");
        try {
            java.lang.reflect.Field f = android.os.storage.StorageManager.class.getDeclaredField("sStorageManager");
            f.setAccessible(true);
            f.set(null, proxyInvocation);
        } catch (Throwable ignored) {
        }
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    @ProxyMethod("getVolumeList")
    public static class GetVolumeList extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            try {
                // Android 12+ compatibility
                int uid = BActivityThread.getBUid();
                int userId = BActivityThread.getUserId();
                String packageName = null;
                int flags = 0;
                if (args != null && args.length > 0) {
                    if (args.length >= 3) {
                        if (args[0] instanceof Integer) {
                            uid = (Integer) args[0];
                        }
                        if (args[1] instanceof String) {
                            packageName = (String) args[1];
                        }
                        flags = getFlags(args[2]);
                    } else if (args.length == 1 && args[0] instanceof Integer) {
                        uid = (Integer) args[0];
                    }
                }

                StorageVolume[] volumeList = null;
                try {
                    volumeList = BlackBoxCore.getBStorageManager().getVolumeList(uid, packageName, flags, userId);
                } catch (Throwable t) {
                    Slog.e("IStorageManagerProxy", "BStorageManager.getVolumeList failed: " + t.getMessage());
                }
                StorageVolume[] out;
                if (volumeList == null || volumeList.length == 0) {
                    // Never hand the app the REAL volume: ContextImpl/Environment cache the first answer
                    // for the whole process (obb/files/cache dirs), so one early miss left the game
                    // with /storage/emulated/0/Android/... for good. Build the sandbox volume locally.
                    StorageVolume[] local = localSandboxVolumes(method, who, args);
                    if (local != null) {
                        out = appendRealPrimaryVolume(local, method, who, args);
                    } else {
                        out = (StorageVolume[]) method.invoke(who, args);
                    }
                } else {
                    out = appendRealPrimaryVolume(volumeList, method, who, args);
                }
                if (sVolLogCount < 8) {
                    sVolLogCount++;
                    StringBuilder sb = new StringBuilder();
                    if (out != null) {
                        for (StorageVolume v : out) {
                            if (v != null) {
                                try {
                                    sb.append(v.getClass().getMethod("getPath").invoke(v)).append("(p=").append(v.isPrimary()).append(") ");
                                } catch (Throwable ignored) {}
                            }
                        }
                    }
                    Slog.d("IStorageManagerProxy", "getVolumeList pkg=" + packageName + " flags=" + flags + " -> [" + sb + "]");
                }
                return out;
            } catch (Throwable t) {
                Slog.e("IStorageManagerProxy", "Error in getVolumeList hook: " + t.getMessage(), t);
                try {
                    StorageVolume[] local = localSandboxVolumes(method, who, args);
                    if (local != null) return local;
                } catch (Throwable ignored) {
                }
                return method.invoke(who, args);
            }
        }
    }

    @ProxyMethod("mkdirs")
    public static class mkdirs extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            try {
           //     Slog.d("IStorageManagerProxy", "mkdirs hooked, returning 0");
                return 0;
            } catch (Throwable t) {
                return method.invoke(who, args);
            }
        }
    }

    @ProxyMethod("getVolumePaths")
    public static class GetVolumePaths extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            try {
                return method.invoke(who, args);
            } catch (Throwable t) {
                return new String[0];
            }
        }
    }

    /** Same transformation as BStorageManagerService.getVolumeList, done in the app process. */
    private static StorageVolume[] localSandboxVolumes(Method method, Object who, Object[] args) {
        try {
            Object orig = method.invoke(who, args);
            if (!(orig instanceof StorageVolume[])) return null;
            StorageVolume[] vols = (StorageVolume[]) orig;
            if (vols.length == 0) return null;
            java.io.File sandbox = BEnvironment.getExternalStorageDirectory();
            for (StorageVolume v : vols) {
                if (v == null) continue;
                BRStorageVolume.get(v)._set_mPath(sandbox);
                if (BuildCompat.isPie()) {
                    BRStorageVolume.get(v)._set_mInternalPath(sandbox);
                }
            }
            return vols;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * Android 17: Environment.getExternalStorageDirectory() still returns the REAL /storage/emulated/0,
     * but our sandboxed volume points to /storage/emulated/0/SdCard. Lookups by path
     * (Environment.getExternalStorageState / isExternalStorageEmulated, StorageManager.getStorageVolume)
     * then fail with "Failed to find storage device at /storage/emulated/0", the game decides external
     * storage is unusable and passes a blank path to its updater.
     * Append the untouched real primary volume AFTER the sandbox one so that such lookups succeed
     * while index 0 (used for app dirs) stays the sandbox volume.
     */
    private static StorageVolume[] appendRealPrimaryVolume(StorageVolume[] sandbox, Method method, Object who, Object[] args) {
        if (android.os.Build.VERSION.SDK_INT < 37) {
            return sandbox;
        }
        try {
            Object orig = method.invoke(who, args);
            if (!(orig instanceof StorageVolume[])) return sandbox;
            StorageVolume real = null;
            for (StorageVolume v : (StorageVolume[]) orig) {
                if (v != null && v.isPrimary()) {
                    real = v;
                    break;
                }
            }
            if (real == null) return sandbox;
            StorageVolume[] out = new StorageVolume[sandbox.length + 1];
            System.arraycopy(sandbox, 0, out, 0, sandbox.length);
            out[sandbox.length] = real;
            return out;
        } catch (Throwable t) {
            return sandbox;
        }
    }

    private static int getFlags(Object arg) {
        if (arg instanceof Integer) {
            return (Integer) arg;
        }
        if (arg instanceof Long) {
            return ((Long) arg).intValue();
        }
        if (arg instanceof String) {
            try {
                return Integer.parseInt((String) arg);
            } catch (NumberFormatException e) {
                return 0;
            }
        }
        return 0;
    }

    @Override
    protected void onBindMethod() {
        super.onBindMethod();
        if (BuildCompat.isS()) {
            addMethodHook(new GetVolumePaths());
        }
    }
}