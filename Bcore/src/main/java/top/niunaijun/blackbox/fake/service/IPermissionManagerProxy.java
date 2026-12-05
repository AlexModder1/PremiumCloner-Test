package top.niunaijun.blackbox.fake.service;

import android.Manifest;
import android.content.pm.PackageManager;
import android.os.IInterface;

import java.lang.reflect.Method;
import android.util.Log;
import black.android.app.BRActivityThread;
import black.android.app.BRContextImpl;
import black.android.os.BRServiceManager;
import black.android.permission.BRIPermissionManagerStub;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.fake.frameworks.BPackageManager;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;
import top.niunaijun.blackbox.fake.service.base.PkgMethodProxy;
import top.niunaijun.blackbox.fake.service.base.ValueMethodProxy;
import top.niunaijun.blackbox.utils.MethodParameterUtils;
import top.niunaijun.blackbox.utils.Reflector;
import top.niunaijun.blackbox.utils.compat.BuildCompat;

/**
 * Fixed for Android 10–15
 * No mid-game crash
 */
public class IPermissionManagerProxy extends BinderInvocationStub {
    public static final String TAG = "IPermissionManagerProxy";

    private static final String P = "permissionmgr";

    public IPermissionManagerProxy() {
        super(BRServiceManager.get().getService(P));
    }

    @Override
    protected Object getWho() {
        return BRIPermissionManagerStub.get().asInterface(BRServiceManager.get().getService(P));
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        replaceSystemService("permissionmgr");
        try {
            BRActivityThread.getWithException()._set_sPermissionManager(proxyInvocation);
        } catch (Throwable e) {
            e.printStackTrace();
        }
        try {
            Object systemContext = BRActivityThread.get(BlackBoxCore.mainThread()).getSystemContext();
            PackageManager packageManager = BRContextImpl.get(systemContext).mPackageManager();
            if (packageManager != null) {
                injectIntoHolder(packageManager, proxyInvocation);
            }
        } catch (Throwable e) {
            e.printStackTrace();
        }
        // Android 12+ : Context.getSystemService(PermissionManager) keeps its own binder copy
        try {
            Class<?> pmClass = Class.forName("android.permission.PermissionManager");
            for (java.lang.reflect.Field f : pmClass.getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(f.getModifiers())
                        && f.getType().isAssignableFrom(proxyInvocation.getClass())
                        && f.getType().isInterface()) {
                    f.setAccessible(true);
                    f.set(null, proxyInvocation);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * Android 17 changed ApplicationPackageManager.mPermissionManager from the
     * IPermissionManager interface to the android.permission.PermissionManager class,
     * so a java.lang.reflect.Proxy can no longer be assigned directly
     * ("field ... has type PermissionManager, got $Proxy21").
     * Look at the real field type and place the proxy only where it fits.
     */
    private static void injectIntoHolder(Object holder, Object proxy) {
        Class<?> cls = holder.getClass();
        while (cls != null && cls != Object.class) {
            java.lang.reflect.Field[] fields;
            try {
                fields = cls.getDeclaredFields();
            } catch (Throwable t) {
                break;
            }
            for (java.lang.reflect.Field f : fields) {
                if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                String n = f.getName();
                if (!n.equals("mPermissionManager") && !n.equals("mPermissionManagerService")) continue;
                try {
                    f.setAccessible(true);
                    Class<?> type = f.getType();
                    if (type.isInstance(proxy)) {
                        f.set(holder, proxy);
                    } else {
                        // field holds a PermissionManager wrapper: patch the IPermissionManager inside it
                        Object inner = f.get(holder);
                        if (inner != null && inner != holder) {
                            injectIntoHolder(inner, proxy);
                        }
                    }
                } catch (Throwable t) {
                    t.printStackTrace();
                }
            }
            cls = cls.getSuperclass();
        }
    }

    @Override
    protected void onBindMethod() {
        super.onBindMethod();
        addMethodHook(new ValueMethodProxy("addPermissionAsync", true));
        addMethodHook(new ValueMethodProxy("addPermission", true));
        addMethodHook(new ValueMethodProxy("performDexOpt", true));
        addMethodHook(new ValueMethodProxy("performDexOptIfNeeded", false));
        addMethodHook(new ValueMethodProxy("performDexOptSecondary", true));
        addMethodHook(new ValueMethodProxy("addOnPermissionsChangeListener", 0));
        addMethodHook(new ValueMethodProxy("removeOnPermissionsChangeListener", 0));
        addMethodHook(new ValueMethodProxy("checkDeviceIdentifierAccess", false));
        addMethodHook(new PkgMethodProxy("shouldShowRequestPermissionRationale"));
        if (BuildCompat.isOreo()) {
            addMethodHook(new ValueMethodProxy("notifyDexLoad", 0));
            addMethodHook(new ValueMethodProxy("notifyPackageUse", 0));
            addMethodHook(new ValueMethodProxy("setInstantAppCookie", false));
            addMethodHook(new ValueMethodProxy("isInstantApp", false));
        }
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }
    
    // ================= INTERNET permission fix =================
    @ProxyMethod("checkPermission")
    public static class CheckPermissionNet extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            if (isNetworkPermission(findPermission(args))
                    || top.niunaijun.blackbox.utils.StoragePermissionCompat.shouldGrant(args)) {
                return android.content.pm.PackageManager.PERMISSION_GRANTED;
            }
            Object res = method.invoke(who, args);
            if (res instanceof Integer && (Integer) res != PackageManager.PERMISSION_GRANTED
                    && top.niunaijun.blackbox.core.GmsCore.GMS_PKG.equals(top.niunaijun.blackbox.app.BActivityThread.getAppPackageName())) {
                top.niunaijun.blackbox.utils.Slog.d(TAG, "checkPermission DENIED: " + java.util.Arrays.toString(args));
            }
            return res;
        }
    }

    @ProxyMethod("checkUidPermission")
    public static class CheckUidPermissionNet extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            if (isNetworkPermission(findPermission(args))
                    || top.niunaijun.blackbox.utils.StoragePermissionCompat.shouldGrant(args)) {
                return android.content.pm.PackageManager.PERMISSION_GRANTED;
            }
            Object res = method.invoke(who, args);
            if (res instanceof Integer && (Integer) res != PackageManager.PERMISSION_GRANTED
                    && top.niunaijun.blackbox.core.GmsCore.GMS_PKG.equals(top.niunaijun.blackbox.app.BActivityThread.getAppPackageName())) {
                top.niunaijun.blackbox.utils.Slog.d(TAG, "checkUidPermission DENIED: " + java.util.Arrays.toString(args));
            }
            return res;
        }
    }

    private static String findPermission(Object[] args) {
        if (args == null) return null;
        for (Object arg : args) {
            if (arg instanceof String && ((String) arg).startsWith("android.permission.")) {
                return (String) arg;
            }
        }
        return null;
    }

    private static boolean isNetworkPermission(String permission) {
        return android.Manifest.permission.INTERNET.equals(permission)
                || android.Manifest.permission.ACCESS_NETWORK_STATE.equals(permission)
                || android.Manifest.permission.ACCESS_WIFI_STATE.equals(permission);
    }
}
