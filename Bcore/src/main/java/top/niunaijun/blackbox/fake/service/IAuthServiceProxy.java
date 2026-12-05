package top.niunaijun.blackbox.fake.service;

import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

import black.android.os.BRServiceManager;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.utils.MethodParameterUtils;
import top.niunaijun.blackbox.utils.Slog;

public class IAuthServiceProxy extends BinderInvocationStub {
    public static final String TAG = "IAuthServiceProxy";
    private static final String SERVICE_NAME = "auth";

    public IAuthServiceProxy() {
        super(BRServiceManager.get().getService(SERVICE_NAME));
    }

    @Override
    protected Object getWho() {
        try {
            IBinder binder = BRServiceManager.get().getService(SERVICE_NAME);
            if (binder == null) return null;
            Class<?> stubClass = Class.forName("android.hardware.biometrics.IAuthService$Stub");
            Method asInterface = stubClass.getMethod("asInterface", IBinder.class);
            return asInterface.invoke(null, binder);
        } catch (Throwable t) {
            Slog.w(TAG, "getWho failed", t);
            return null;
        }
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        if (baseInvocation != null) {
            replaceSystemService(SERVICE_NAME);
        }
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    private static void sanitizePromptInfo(Object[] args) {
        if (args == null) return;
        for (Object arg : args) {
            if (arg != null && "android.hardware.biometrics.PromptInfo".equals(arg.getClass().getName())) {
                clearField(arg, "mLogoRes", 0);
                clearField(arg, "mLogoBitmap", null);
                clearField(arg, "mLogoDescription", null);
                clearField(arg, "mContentView", null);
                clearField(arg, "mShowEmergencyCallButton", false);
                clearField(arg, "mRealCallerForConfirmDeviceCredentialActivity", null);
            }
        }
    }

    private static void clearField(Object target, String name, Object value) {
        try {
            Field f = target.getClass().getDeclaredField(name);
            f.setAccessible(true);
            f.set(target, value);
        } catch (Throwable ignored) {}
    }

    private static void notifyReceiverError(Object[] args) {
        if (args == null) return;
        for (Object arg : args) {
            if (arg != null && arg.getClass().getName().contains("IBiometricServiceReceiver")) {
                final Object receiver = arg;
                new Handler(Looper.getMainLooper()).post(() -> {
                    try {
                        Method onError = receiver.getClass().getMethod("onError", int.class, int.class, int.class);
                        onError.invoke(receiver, 0, 11 /* BIOMETRIC_ERROR_NO_BIOMETRICS */, 0);
                    } catch (Throwable ignored) {}
                });
                return;
            }
        }
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        String name = method.getName();
        if ("asBinder".equals(name) || "getInterfaceDescriptor".equals(name)) {
            return super.invoke(proxy, method, args);
        }
        MethodParameterUtils.replaceFirstAppPkg(args);
        if (name.startsWith("authenticate")) {
            sanitizePromptInfo(args);
        }
        try {
            return super.invoke(proxy, method, args);
        } catch (Throwable t) {
            Throwable cause = t instanceof InvocationTargetException && t.getCause() != null ? t.getCause() : t;
            if (cause instanceof SecurityException) {
                Slog.w(TAG, "Swallowing SecurityException in " + name + ": " + cause.getMessage());
                if (name.startsWith("authenticate")) {
                    notifyReceiverError(args);
                }
                Class<?> ret = method.getReturnType();
                if (ret == long.class || ret == Long.class) {
                    return -1L;
                } else if (ret == int.class || ret == Integer.class) {
                    return 0;
                } else if (ret == boolean.class || ret == Boolean.class) {
                    return false;
                }
                return null;
            }
            throw cause;
        }
    }
}
