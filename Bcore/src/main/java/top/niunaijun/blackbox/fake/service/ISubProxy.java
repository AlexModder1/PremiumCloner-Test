package top.niunaijun.blackbox.fake.service;

import android.os.IBinder;
import android.util.Log;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.List;

import black.android.os.BRServiceManager;
import black.com.android.internal.telephony.BRISubStub;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.utils.MethodParameterUtils;

public class ISubProxy extends BinderInvocationStub {
    public static final String TAG = "ISubProxy";
    private static final String SERVICE_NAME = "isub";

    public ISubProxy() {
        super(BRServiceManager.get().getService(SERVICE_NAME));
    }

    @Override
    protected Object getWho() {
        IBinder binder = BRServiceManager.get().getService(SERVICE_NAME);
        return BRISubStub.get().asInterface(binder);
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        replaceSystemService(SERVICE_NAME);
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        MethodParameterUtils.replaceFirstAppPkg(args);
        try {
            return super.invoke(proxy, method, args);
        } catch (Throwable t) {
            Throwable cause = t instanceof InvocationTargetException && t.getCause() != null
                    ? t.getCause()
                    : t;
            if (cause instanceof SecurityException) {
                Log.w(TAG, "Returning fallback for " + method.getName() + ": " + cause.getMessage());
                Class<?> returnType = method.getReturnType();
                if (returnType == int[].class) {
                    return new int[0];
                }
                if (List.class.isAssignableFrom(returnType)) {
                    return Collections.emptyList();
                }
                if (returnType == boolean.class || returnType == Boolean.class) {
                    return false;
                }
                if (returnType == int.class || returnType == Integer.class) {
                    return 0;
                }
                if (returnType == long.class || returnType == Long.class) {
                    return 0L;
                }
                return null;
            }
            throw cause;
        }
    }
}
